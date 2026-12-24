package com.cardesk.launcher.vehicle.leap

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.File

/**
 * 零跑车机的车控数据链路：一条 ADB 连接（`127.0.0.1:5555`），读日志、写设置、发广播、
 * 内嵌地图搬屏都走它（快：每条命令毫秒级）。
 *
 * ## 第320轮：对齐「零跑无感adb + C11Privilege」作者的真正方案
 *
 * 车友圈的做法不是「每次开机去要授权」，而是：**第一次（且只在第一次）在车机上点一次
 * 「始终允许」**，system_server 会把本机公钥写进 `/data/misc/adb/adb_keys`；以后每次开机
 * `adbd` 直接读这份表，客户端只用私钥签 token 就能连上，**不再弹窗、也不需要权限底座**。
 *
 * 之前 CarDesk 每次开机都弹的根因不在连接流程，而在**公钥二进制格式**：
 * 旧 [AdbProtocol.buildAdbPublicKeyMaterial] 产出的是旧式「3 字节长度 + 'A' + 模数 + 指数」，
 * Android 9 的 adbd / `AdbDebuggingManager` 只认 524 字节 `RSAPublicKey` 结构 —— 所以点多少次
 * 「始终允许」写进 adb_keys 的都是解不出来的 blob，下次开机照样重新弹。
 * 现在格式已改成与作者 `AdbClient.buildAdbPublicKeyRaw()` 一致的 524 字节结构（同一把 RSA key，
 * 私钥不变，只是公钥编码换了），一次授权即可永久记住。
 *
 * 现在的流程：
 *
 * 1. **静默连接**（[start] → `connectQuiet`）：只签 token、**从不发送公钥**。adb_keys 里有
 *    本机 key 时 <1 秒连上；没有时 adbd 直接断开，**不会弹任何授权框**。
 * 2. 开机后 adbd 由「零跑无感adb」在约 20 秒时拉起，所以静默连接在后台按 3 秒间隔重试约 30 秒，
 *    不占底座命令泵、也没有常驻轮询线程。
 * 3. 还没授权过（或换新装）时，用户到 **设置 → ADB 调试 → 「连接并授权（仅首次弹框）」**
 *    点一次：走 [authorizeOnce] → `AdbLink.connect()` 发出公钥 → 车机弹「允许 USB 调试」，
 *    勾选「始终允许」后永久生效。
 *
 * 所有静默路径都**不会**触发 USB 授权弹窗；只有用户主动点「连接并授权」才会弹一次。
 */
object LeapLink {

    enum class State { IDLE, CONNECTING, READY, FAILED }

    private const val TAG = "LeapLink"
    private const val HOST = "127.0.0.1"
    private const val PORT = 5555

    /** 无弹窗握手单次超时。 */
    private const val QUIET_HANDSHAKE_MS = 2_500

    /** 后台静默准备：重试间隔与总轮数（覆盖开机后无感 adb 拉起 adbd 的 ~20 秒窗口）。 */
    private const val BASE_WAIT_MS = 3_000L
    private const val MAX_ROUNDS = 10

    /** 准备失败后的冷却，避免每次点击都重试一轮（静默尝试无弹窗，但没必要刷）。 */
    private const val RETRY_COOLDOWN_MS = 12_000L

    /** 一次性授权等待用户在车机上点「始终允许」的最长时间。 */
    private const val AUTH_WAIT_MS = 120_000L

    @Volatile
    var state: State = State.IDLE
        private set

    @Volatile
    var detail: String = "未连接"
        private set

    @Volatile
    var shellUid: String = ""
        private set

    @Volatile
    var fingerprint: String = ""
        private set

    /** 最近一次静默握手失败原因（端口未监听 / 未授权 / 其他），给诊断与界面用。 */
    @Volatile
    var lastQuietError: String = ""
        private set

    @Volatile
    private var link: AdbLink? = null

    @Volatile
    private var keys: AdbKeyStore.AdbKeys? = null

    @Volatile
    private var warming: Thread? = null

    @Volatile
    private var authorizing = false

    @Volatile
    private var lastFailAt = 0L

    @Volatile
    private var stopped = false

    @Volatile
    private var appRef: Context? = null

    /** 只保护线程句柄的创建（毫秒级），不包住 socket 握手，避免阻塞调用方。 */
    private val launchLock = Any()

    /** 串行化所有 5555 握手（adbd 对同一时刻多个连接会互相干扰）。 */
    private val handshakeLock = Any()

    /** 活着的那条连接；调用方自己开流（例如 logcat / 快速 shell）。 */
    fun link(): AdbLink? = link?.takeIf { it.isAlive }

    fun connected(): Boolean = state == State.READY && link?.isAlive == true

    /** 连接掉线后（被别的客户端挤掉 / adbd 重启）由调用方踢一下后台重连，不阻塞。 */
    fun revive() {
        if (connected() || authorizing) return
        appRef?.let { start(it) }
    }

    /** 后台静默连接（不弹授权框、不阻塞调用方；并发调用只跑一份）。 */
    fun start(context: Context) {
        val app = context.applicationContext
        appRef = app
        if (connected() || authorizing) return
        // 已确认「未授权」：静默重签名只会被 adbd 拒绝，等用户在 ADB 调试页点一次授权即可。
        if (state == State.FAILED && lastQuietError.contains("未授权")) return
        if (SystemClock.elapsedRealtime() - lastFailAt < RETRY_COOLDOWN_MS) return
        synchronized(launchLock) {
            if (connected() || authorizing) return
            if (warming?.isAlive == true) return
            stopped = false
            val t = Thread({
                var round = 0
                while (!connected() && !stopped && !authorizing && round < MAX_ROUNDS) {
                    if (connectOnce(app)) break
                    round++
                    // 已确认是「未授权」：静默重试不会弹窗但也连不上，留给用户点一次性授权；
                    // 端口未监听则继续等（开机后无感 adb 还没把 wifiadb 置 1）。
                    if (lastQuietError.contains("未授权")) break
                    if (round < MAX_ROUNDS && !stopped) runCatching { Thread.sleep(BASE_WAIT_MS) }
                }
                if (!connected()) {
                    lastFailAt = SystemClock.elapsedRealtime()
                    Logx.i(
                        LogTags.VEHICLE,
                        "静默 ADB 未连上",
                        "why" to detail,
                        "rounds" to round,
                    )
                }
            }, "leap-adb")
            t.isDaemon = true
            warming = t
            t.start()
        }
    }

    /**
     * 同步等静默连接（**只能在后台线程调用**）。
     *
     * @param timeoutMs 最多等多久
     */
    fun ensure(context: Context, timeoutMs: Long = 40_000): Boolean {
        if (connected()) return true
        start(context)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!connected() && SystemClock.elapsedRealtime() < deadline) {
            if (authorizing) return false
            if (lastQuietError.contains("未授权")) return false
            if (SystemClock.elapsedRealtime() - lastFailAt >= RETRY_COOLDOWN_MS &&
                warming?.isAlive != true
            ) {
                start(context)
            }
            runCatching { Thread.sleep(300) }
        }
        return connected()
    }

    /**
     * **一次性授权**（由用户主动点击触发）：连 127.0.0.1:5555 并在需要时发出公钥，
     * 车机会弹「允许 USB 调试」；勾选「始终允许」并点允许后，公钥会写进 `/data/misc/adb/adb_keys`，
     * 以后开机静默连接即可，不再弹窗，也不依赖 C11Privilege。
     *
     * [onProgress] / [onDone] 都在后台线程回调，调用方自行 post 回主线程。
     */
    fun authorizeOnce(
        context: Context,
        onProgress: (String) -> Unit = {},
        onDone: (Boolean, String) -> Unit,
    ) {
        val app = context.applicationContext
        appRef = app
        synchronized(launchLock) {
            if (authorizing) {
                onDone(false, "正在授权中，请稍候…")
                return
            }
            if (connected()) {
                onDone(true, "静默 ADB 已连接（uid=$shellUid），无需再次授权")
                return
            }
            authorizing = true
            // 让正在跑的静默重试线程在下一轮退出。
            stopped = true
        }
        val worker = Thread({
            var ok = false
            var msg = ""
            try {
                synchronized(handshakeLock) {
                    val prepared = prepareKeys(app)
                    if (prepared == null) {
                        msg = "ADB 密钥不可用"
                    } else {
                        fingerprint = prepared.fingerprint
                        onProgress("正在连接 127.0.0.1:5555…")
                        val candidate = AdbLink(prepared, HOST, PORT)
                        var prompted = false
                        val outcome = runCatching {
                            candidate.connect(AUTH_WAIT_MS) {
                                if (!prompted) {
                                    prompted = true
                                    onProgress("已请求授权：请在车机上勾选「始终允许」并点「允许」")
                                    Logx.i(LogTags.VEHICLE, "静默 ADB 授权：已发出公钥，等待车机确认")
                                }
                            }
                        }.getOrNull()
                        if (outcome != AdbLink.Outcome.CONNECTED) {
                            val why = candidate.lastError.ifEmpty { "握手未完成（$outcome）" }
                            runCatching { candidate.close() }
                            Logx.w(LogTags.VEHICLE, "静默 ADB 授权失败", "why" to why)
                            msg = "授权未完成：$why"
                        } else {
                            var uid = ""
                            for (i in 0 until 5) {
                                uid = runCatching { candidate.shell("id -u", 5_000) }
                                    .getOrDefault("").trim()
                                if (uid.isNotEmpty()) break
                                runCatching { Thread.sleep(300) }
                            }
                            if (uid.isEmpty()) {
                                runCatching { candidate.close() }
                                msg = "ADB 已连上但 shell 无响应"
                            } else {
                                link = candidate
                                shellUid = uid
                                state = State.READY
                                detail = if (uid == "0") "已连接（root）" else "已连接（shell uid=$uid）"
                                lastFailAt = 0L
                                lastQuietError = ""
                                ok = true
                                msg = "授权成功：以后开机自动静默连接（uid $uid）"
                                Log.i(TAG, "静默 ADB 已连接 uid=$uid")
                                Logx.i(LogTags.VEHICLE, "静默 ADB 已连接", "uid" to uid, "via" to "授权")
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                msg = "授权异常：" + (t.message ?: t.javaClass.simpleName)
                Logx.w(LogTags.VEHICLE, "静默 ADB 授权异常", t)
            } finally {
                synchronized(launchLock) { authorizing = false }
            }
            if (!ok) lastFailAt = SystemClock.elapsedRealtime()
            onDone(ok, msg)
            if (ok) {
                // 顺手把 READ_LOGS / WRITE_SECURE_SETTINGS 补上（新装/换机时一次到位）。
                runCatching { LeapIo.trySelfGrant() }
                runCatching { LeapIo.refreshChannelLocks() }
            }
        }, "leap-adb-auth")
        worker.isDaemon = true
        worker.start()
    }

    fun stop() {
        stopped = true
        link?.let { runCatching { it.close() } }
        link = null
        state = State.IDLE
        detail = "已断开"
    }

    /** 执行一条 shell 命令并读回 stdout（未连上返回空串）。 */
    fun shell(command: String, timeoutMs: Long = 8_000): String =
        link?.takeIf { it.isAlive }?.shell(command, timeoutMs) ?: ""

    // ------------------------------------------------------------------ 内部

    private fun connectOnce(app: Context): Boolean {
        if (connected()) return true
        if (authorizing) return false
        synchronized(handshakeLock) {
            if (connected()) return true
            if (authorizing) return false
            val prepared = prepareKeys(app)
            if (prepared == null) {
                publish(State.FAILED, "ADB 密钥不可用")
                lastQuietError = "密钥不可用"
                return false
            }
            fingerprint = prepared.fingerprint
            if (state == State.IDLE) publish(State.CONNECTING, "正在静默连接 ADB…")
            val candidate = AdbLink(prepared, HOST, PORT)
            val ok = runCatching { candidate.connectQuiet(QUIET_HANDSHAKE_MS) }.getOrDefault(false)
            if (!ok) {
                lastQuietError = candidate.lastError.ifEmpty { "握手失败" }
                runCatching { candidate.close() }
                publish(
                    State.FAILED,
                    when {
                        lastQuietError.contains("未监听") -> "5555 端口未监听（等无感 adb 就绪）"
                        lastQuietError.contains("未授权") -> "未授权（需一次性点「始终允许」）"
                        else -> "静默 ADB 未连接：$lastQuietError"
                    },
                )
                return false
            }
            var uid = ""
            for (i in 0 until 3) {
                uid = runCatching { candidate.shell("id -u", 4_000) }.getOrDefault("").trim()
                if (uid.isNotEmpty()) break
                runCatching { Thread.sleep(300) }
            }
            if (uid.isEmpty()) {
                runCatching { candidate.close() }
                lastQuietError = "shell 无响应"
                publish(State.FAILED, "ADB 握手成功但 shell 无响应")
                return false
            }
            link = candidate
            shellUid = uid
            state = State.READY
            detail = if (uid == "0") "已连接（root）" else "已连接（shell uid=$uid）"
            lastFailAt = 0L
            lastQuietError = ""
            Log.i(TAG, "静默 ADB 已连接 uid=$uid")
            Logx.i(LogTags.VEHICLE, "静默 ADB 已连接", "uid" to uid, "via" to "静默")
            return true
        }
    }

    private fun prepareKeys(app: Context): AdbKeyStore.AdbKeys? {
        keys?.let { return it }
        return try {
            val dir = File(app.filesDir, "adb")
            AdbKeyStore(dir).loadOrGenerate().also {
                keys = it
                fingerprint = it.fingerprint
            }
        } catch (t: Throwable) {
            Log.e(TAG, "密钥准备失败", t)
            null
        }
    }

    private fun publish(next: State, why: String) {
        state = next
        detail = why
    }
}
