package com.cardesk.launcher.core.perm

import android.content.Context
import android.net.IpSecAlgorithm
import android.net.IpSecManager
import android.net.IpSecTransform
import android.os.SystemClock
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 借用已获授权的「零跑无感adb」原生补丁开启车机无线 ADB（`persist.sys.leap.wifiadb=1`）。
 *
 * ## 版权与来源
 * - `assets/adb_enabler/libdfroot.so` 原样提取自车友分享并已获授权的《零跑无感adb.apk》（包名 `df.c11`），
 *   字节未做任何修改，内置 SHA-256 校验（[EXPECTED_SHA256]）防止打包或释放损坏。
 * - 二进制只把内存页缓存中的补丁打好并把无线 ADB 开关设为 1：**不写系统分区、不停任何原车服务、不常驻 root 进程**。
 *
 * ## 调用方式
 * - 纯后台线程调用（[ensureWirelessAdbBlocking] 阻塞执行）；单飞互斥，并发调用只跑一份。
 * - 从 `assets` 释放到私有 `filesDir/adb_enabler/` 再 `ProcessBuilder` 执行（规避部分安装器不往
 *   `nativeLibraryDir` 解压 native lib 的坑；Android 9 允许 App 从私有 `filesDir` 执行 `app_data_file`）。
 * - `IpSecTransform` 必须存活到原生补丁执行及 `wifiadb` 轮询结束之后，最后统一 close 释放 XFRM 资源。
 */
object WifiAdbEnabler {

    const val ASSET_PATH = "adb_enabler/libdfroot.so"
    const val EXPECTED_SIZE_BYTES = 2_240_328L
    const val EXPECTED_SHA256 = "ae1a18e12bce6c2e4620c5f18efff0f014da775aa7dc6680d914017783e58a3c"

    const val PROP_WIFIADB = "persist.sys.leap.wifiadb"
    const val ADB_PORT = 5555

    private const val PREFS_NAME = "wifi_adb_enabler"
    private const val KEY_FAIL_COUNT = "fail_count"
    private const val NATIVE_TIMEOUT_MS = 75_000L
    private const val WIFIADB_POLL_MS = 15_000L
    private const val ADB_PORT_WAIT_MS = 8_000L

    private val runningFlag = AtomicBoolean(false)
    private val extractLock = Any()

    @Volatile
    var lastDetail: String = "未运行"
        private set

    data class Outcome(
        val ok: Boolean,
        val wifiAdbOn: Boolean,
        val portOpen: Boolean,
        val attemptedNative: Boolean,
        val message: String,
    )

    fun failCount(context: Context): Int =
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_FAIL_COUNT, 0)
        }.getOrDefault(0)

    fun wifiAdbEnabled(): Boolean = readProp(PROP_WIFIADB) == "1"

    private fun readProp(name: String): String {
        // 与原无感 APK 一致优先走 /system/bin/getprop：避免 targetSdk 29 下反射 SystemProperties 被 hidden API 拦截。
        runCatching {
            val p = ProcessBuilder("/system/bin/getprop", name).redirectErrorStream(true).start()
            if (!p.waitFor(2, TimeUnit.SECONDS)) {
                runCatching { p.destroy() }
                return@runCatching
            }
            val out = p.inputStream.bufferedReader().use { it.readLine() }.orEmpty().trim()
            if (out.isNotEmpty()) return out
        }
        return runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            val m = cls.getMethod("get", String::class.java, String::class.java)
            (m.invoke(null, name, "") as? String).orEmpty()
        }.getOrDefault("")
    }

    fun isLocalPortOpen(port: Int = ADB_PORT, timeoutMs: Int = 500): Boolean {
        val s = Socket()
        return try {
            s.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { s.close() }
        }
    }

    /**
     * 校验并释放 `assets` 中的原生二进制到私有目录；哈希不符立即拒绝执行（抛异常由调用方捕获）。
     */
    fun verifyAndExtract(context: Context): File {
        val app = context.applicationContext
        val dir = File(app.filesDir, "adb_enabler")
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IllegalStateException("无法创建私有释放目录: ${dir.absolutePath}")
        }
        val target = File(dir, "libdfroot.so")
        synchronized(extractLock) {
            if (target.isFile && target.length() == EXPECTED_SIZE_BYTES) {
                val existingSha = sha256OfFile(target)
                if (existingSha.equals(EXPECTED_SHA256, ignoreCase = true) && target.canExecute()) {
                    return target
                }
                Logx.w(LogTags.SETTING, "无线 ADB 原生文件校验不符，重新从 assets 释放")
            }
            val tmp = File(dir, "libdfroot.so.tmp")
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            app.assets.open(ASSET_PATH).use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        total += n
                    }
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            if (total != EXPECTED_SIZE_BYTES || !sha.equals(EXPECTED_SHA256, ignoreCase = true)) {
                runCatching { tmp.delete() }
                throw IllegalStateException("原生补丁包校验失败（size=$total, sha=$sha），已拒绝执行")
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            target.setReadable(true, true)
            target.setExecutable(true, true)
            Logx.i(LogTags.SETTING, "无线 ADB 原生补丁已释放并校验通过", "size" to total)
            return target
        }
    }

    private fun sha256OfFile(f: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /**
     * 确保无线 ADB 开启并监听 5555（后台阻塞执行）。
     * 失败只更新计数并返回说明，绝不重启 adbd、不杀系统进程、不重复硬试。
     *
     * @param shouldContinue 取消信号（返回 false 时尽快退出；自动模式下绑定权限面板存活状态，
     *        用户关闭面板后不再继续等待/执行原生补丁，避免干扰驾驶）
     */
    fun ensureWirelessAdbBlocking(
        context: Context,
        manual: Boolean,
        onProgress: (String) -> Unit = {},
        shouldContinue: () -> Boolean = { true },
    ): Outcome {
        val app = context.applicationContext
        if (android.os.Build.VERSION.SDK_INT < 28) {
            return Outcome(false, false, isLocalPortOpen(), false, "当前系统版本低于 Android 9，不支持通过 IpSec 开启无线 ADB")
        }
        if (!runningFlag.compareAndSet(false, true)) {
            return Outcome(
                ok = wifiAdbEnabled() && isLocalPortOpen(),
                wifiAdbOn = wifiAdbEnabled(),
                portOpen = isLocalPortOpen(),
                attemptedNative = false,
                message = "无线 ADB 开启流程已在后台执行中",
            )
        }
        try {
            if (wifiAdbEnabled()) {
                onProgress("无线 ADB 开关已开启，等待本机 5555 端口就绪…")
                val portReady = waitPortOpen(ADB_PORT_WAIT_MS, shouldContinue)
                return Outcome(
                    ok = portReady,
                    wifiAdbOn = true,
                    portOpen = portReady,
                    attemptedNative = false,
                    message = if (portReady) "无线 ADB 已就绪（5555 监听中）" else "wifiadb 已为 1，但 5555 暂未监听",
                )
            }

            val portNow = isLocalPortOpen()
            if (portNow) {
                // 5555 已被其他方式（车友自行开启的 ADB / 原无感 APK）拉起，不需要也不应该再打页缓存补丁。
                return Outcome(true, false, true, false, "5555 端口已在监听，无需开启无线 ADB")
            }
            val fails = failCount(app)
            if (!AdbProvisionPolicy.shouldRunNativeEnabler(
                    wifiAdbOn = false,
                    port5555Open = portNow,
                    running = false,
                    manual = manual,
                    failCount = fails,
                )
            ) {
                val msg = "无线 ADB 自动开启已触发熔断（累计失败 $fails 次），请点击重试或手动开启"
                return Outcome(false, false, false, false, msg)
            }

            val delayMs = AdbProvisionPolicy.nativeRunDelayMs(SystemClock.elapsedRealtime(), manual)
            if (delayMs > 0L) {
                val sec = (delayMs + 999) / 1000
                onProgress("等待车机启动稳定（约 ${sec}s）后自动开启无线 ADB…")
                val sleepDeadline = SystemClock.elapsedRealtime() + delayMs
                while (SystemClock.elapsedRealtime() < sleepDeadline) {
                    if (!safeContinue(shouldContinue)) {
                        return Outcome(false, false, false, false, "已取消自动开启无线 ADB")
                    }
                    val remain = sleepDeadline - SystemClock.elapsedRealtime()
                    runCatching { Thread.sleep(remain.coerceAtMost(500L)) }
                }
            }
            if (!safeContinue(shouldContinue)) {
                return Outcome(false, false, false, false, "已取消自动开启无线 ADB")
            }
            // 等待期间开关可能已被外部（例如原车无感 adb）开启
            if (wifiAdbEnabled()) {
                val portReady = waitPortOpen(ADB_PORT_WAIT_MS, shouldContinue)
                return Outcome(portReady, true, portReady, false, if (portReady) "无线 ADB 已就绪" else "等待 adbd 监听中")
            }

            onProgress("正在释放并校验无线 ADB 开启组件…")
            val binary = try {
                verifyAndExtract(app)
            } catch (t: Throwable) {
                val msg = "原生组件释放失败：" + (t.message ?: t.javaClass.simpleName)
                recordResult(app, success = false)
                lastDetail = msg
                Logx.w(LogTags.SETTING, msg)
                return Outcome(false, false, false, false, msg)
            }
            if (!safeContinue(shouldContinue)) {
                return Outcome(false, false, false, false, "已取消自动开启无线 ADB")
            }

            onProgress("正在开启本机无线 ADB（仅改内存，不写系统分区，不影响原车服务）…")
            val runRes = runNativeOnce(app, binary, onProgress, shouldContinue)
            if (runRes.cancelled) {
                lastDetail = runRes.message
                return Outcome(false, wifiAdbEnabled(), isLocalPortOpen(), true, runRes.message)
            }
            val portReady = if (runRes.wifiAdbOn) waitPortOpen(ADB_PORT_WAIT_MS, shouldContinue) else isLocalPortOpen(ADB_PORT, 400)
            if (!safeContinue(shouldContinue)) {
                // 用户取消不算失败：尤其原生已把 wifiadb 置 1 时，不能因取消等待端口而计入熔断。
                val msg = "已取消自动开启无线 ADB"
                lastDetail = msg
                return Outcome(false, wifiAdbEnabled(), isLocalPortOpen(), true, msg)
            }
            val ok = runRes.wifiAdbOn && portReady
            recordResult(app, success = ok)
            val msg = when {
                ok -> "无线 ADB 已开启并监听 5555"
                runRes.wifiAdbOn -> "wifiadb 已置 1，等待 adbd 端口监听…"
                else -> runRes.message
            }
            lastDetail = msg
            return Outcome(ok, runRes.wifiAdbOn, portReady, true, msg)
        } catch (t: Throwable) {
            Logx.w(LogTags.SETTING, "无线 ADB 开启异常", t)
            val msg = "无线 ADB 开启异常：" + (t.message ?: t.javaClass.simpleName)
            lastDetail = msg
            return Outcome(false, wifiAdbEnabled(), isLocalPortOpen(), true, msg)
        } finally {
            runningFlag.set(false)
        }
    }

    private fun safeContinue(shouldContinue: () -> Boolean): Boolean =
        runCatching { shouldContinue() }.getOrDefault(true)

    private fun recordResult(context: Context, success: Boolean) {
        runCatching {
            val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            sp.edit().putInt(KEY_FAIL_COUNT, AdbProvisionPolicy.updatedFailCount(sp.getInt(KEY_FAIL_COUNT, 0), success)).apply()
        }
    }

    private fun waitPortOpen(maxWaitMs: Long, shouldContinue: () -> Boolean = { true }): Boolean {
        if (isLocalPortOpen()) return true
        val deadline = SystemClock.elapsedRealtime() + maxWaitMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!safeContinue(shouldContinue)) return isLocalPortOpen()
            runCatching { Thread.sleep(300L) }
            if (isLocalPortOpen()) return true
        }
        return false
    }

    private data class NativeRunResult(
        val wifiAdbOn: Boolean,
        val message: String,
        val cancelled: Boolean = false,
    )

    private fun runNativeOnce(
        context: Context,
        binary: File,
        onProgress: (String) -> Unit,
        shouldContinue: () -> Boolean = { true },
    ): NativeRunResult {
        var transform: IpSecTransform? = null
        var spi: IpSecManager.SecurityParameterIndex? = null
        var encapSocket: IpSecManager.UdpEncapsulationSocket? = null
        var process: Process? = null
        try {
            val mgr = context.getSystemService("ipsec") as? IpSecManager
                ?: return NativeRunResult(false, "系统 IpSecManager 不可用")
            val loopback = InetAddress.getByName("127.0.0.1")
            val sock = mgr.openUdpEncapsulationSocket()
            encapSocket = sock
            val spiObj = mgr.allocateSecurityParameterIndex(loopback)
            spi = spiObj
            val key = ByteArray(32)
            SecureRandom().nextBytes(key)
            val keyHex = key.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            val senderPort = runCatching { DatagramSocket().use { it.localPort } }.getOrDefault(0)
            if (senderPort <= 0) {
                return NativeRunResult(false, "未能获取本地 UDP 端口")
            }
            val builder = IpSecTransform.Builder(context)
                .setEncryption(IpSecAlgorithm("cbc(aes)", key))
                .setIpv4Encapsulation(sock, senderPort)
            val tf = builder.buildTransportModeTransform(loopback, spiObj)
            transform = tf

            val cmd = listOf(
                binary.absolutePath,
                "--encap-port", sock.port.toString(),
                "--sender-port", senderPort.toString(),
                "--spi", Integer.toUnsignedString(spiObj.spi),
                "--aes-key", keyHex,
            )
            Logx.i(LogTags.SETTING, "启动无线 ADB 原生开启程序（encap=${sock.port}, sender=$senderPort）")
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            val proc = pb.start()
            process = proc
            val outTail = StringBuilder()
            val readerThread = Thread({
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { br ->
                        while (true) {
                            val line = br.readLine() ?: break
                            Logx.d(LogTags.SETTING, "wifiadb-native: $line")
                            synchronized(outTail) {
                                // 只保留末尾 800 字符（关键报错通常输出在最后）
                                outTail.append(line).append('\n')
                                if (outTail.length > 800) outTail.delete(0, outTail.length - 800)
                            }
                        }
                    }
                }
            }, "wifiadb-native-reader").apply { isDaemon = true }
            readerThread.start()

            // 不用 Process.waitFor(long, TimeUnit) 以兼容全部 API 级别：exitValue 轮询 + 硬超时上限。
            // 用单调时钟 elapsedRealtime 计超时，避免 NTP 校时导致超时被无限拉长。
            val deadline = SystemClock.elapsedRealtime() + NATIVE_TIMEOUT_MS
            var exitCode: Int? = null
            while (SystemClock.elapsedRealtime() < deadline) {
                if (!safeContinue(shouldContinue)) {
                    runCatching { proc.destroy() }
                    Logx.i(LogTags.SETTING, "用户取消，已结束原生开启程序")
                    return NativeRunResult(wifiAdbEnabled(), "已取消自动开启无线 ADB", cancelled = true)
                }
                try {
                    exitCode = proc.exitValue()
                    break
                } catch (_: IllegalThreadStateException) {
                    Thread.sleep(200L)
                }
            }
            if (exitCode == null) {
                runCatching { proc.destroy() }
                Logx.w(LogTags.SETTING, "原生开启程序超时未退出，已结束其子进程")
                return NativeRunResult(wifiAdbEnabled(), "原生开启程序执行超时，请稍后重试")
            }
            Logx.i(LogTags.SETTING, "原生开启程序退出", "code" to exitCode)

            onProgress("补丁已装载，等待系统拉起无线 ADB…")
            val pollDeadline = SystemClock.elapsedRealtime() + WIFIADB_POLL_MS
            while (SystemClock.elapsedRealtime() < pollDeadline) {
                if (wifiAdbEnabled()) return NativeRunResult(true, "wifiadb=1")
                if (!safeContinue(shouldContinue)) {
                    return NativeRunResult(wifiAdbEnabled(), "已取消等待无线 ADB 就绪", cancelled = true)
                }
                Thread.sleep(1000L)
            }
            val tail = synchronized(outTail) { outTail.toString().trim().takeLast(100) }
            val extra = if (tail.isNotEmpty()) "（$tail）" else "（exit=$exitCode，车机可能已回补内核补丁或未被触发）"
            return NativeRunResult(false, "无线 ADB 暂未开启" + extra)
        } catch (t: Throwable) {
            Logx.w(LogTags.SETTING, "原生开启执行异常", t)
            return NativeRunResult(wifiAdbEnabled(), "开启异常：" + (t.message ?: t.javaClass.simpleName))
        } finally {
            runCatching { process?.inputStream?.close() }
            runCatching { transform?.close() }
            runCatching { spi?.close() }
            runCatching { encapSocket?.close() }
        }
    }
}
