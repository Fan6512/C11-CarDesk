package com.cardesk.launcher.vehicle.leap

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * 零跑车控的**通道选择层**：同一件事，先试「直连」，不行再走 ADB。
 *
 * ## 为什么要分两条路
 *
 * 开源项目 `Mariobolo/c11assistant` 的做法是**完全直连**：
 * `Settings.Global` 读写 + `sendBroadcast`，一行 ADB 都没有。这台车上：
 *
 * | 通道 | 直连能不能用 | 依据 |
 * |---|---|---|
 * | 广播（空调开关 / 灯光 / 驾驶模式 / 童锁） | **能**，不需要任何权限 | c11cartool 的 `VehicleController.sendLegacy` 就是直接 `sendBroadcast`，实车验证有效 |
 * | `Settings.Global` 读 | **能**（除少数隐藏键） | 普通 App 可读 global |
 * | `Settings.Global` 写 | **不能**，要 `WRITE_SECURE_SETTINGS` | 系统签名权限；c11assistant 自己也承认"权限不足会返回失败原因" |
 * | logcat 读车辆事件 | **不能** | Android 4.1+ 只给本进程日志；c11cartool 全程用 `Sh.run("logcat …")` 借 shell |
 *
 * 所以这里不是"照抄一条路"，而是**按能力分派**：能用直连的绝不碰 ADB
 * （不弹 USB 授权、不需要每次开机点允许），必须走 shell 的（读日志、写
 * `strCar*`）才落到 [LeapLink]。
 *
 * 每条路走过一次就把"这条路能不能用"记下来（[settingsPath] / [broadcastPath] /
 * [logPath]），诊断日志里能直接看到是哪条路在干活。
 */
object LeapIo {

    enum class Path { DIRECT, ADB, FILE, NONE }

    /** 车机日志目录（[LogFileChannel] 同一份常量，诊断与探测共用）。 */
    const val LOG_DIR = LogFileChannel.DIR

    private const val TAG = "LeapIo"

    @Volatile
    private var app: Context? = null

    /** 直写 `Settings.Global` 被权限挡住以后不再反复 try/catch（异常带栈，开销不小）。 */
    @Volatile
    private var settingsBlocked = false

    /** 直发广播被权限挡住以后同样不再反复试。 */
    @Volatile
    private var broadcastBlocked = false

    /** 直接 fork `logcat` 读不到系统日志（只看到本进程那几行），试一次就够。 */
    @Volatile
    private var logcatBlocked = false

    /**
     * 直读被判定不可用后，**隔多久再试一次**（毫秒）。
     *
     * 第三百四十轮修：原来 `logcatBlocked` 是永久的开关，一旦某次判定失败，
     * 这台机器上就再也回不到直读 —— 而失败原因可能只是「那一轮恰好没有车辆事件」。
     * 现在改成时间窗，到点自动重试。
     */
    private const val LOGCAT_RETRY_MS = 60_000L

    @Volatile
    private var logcatBlockedUntil = 0L

    @Volatile
    var settingsPath: Path = Path.NONE
        private set

    @Volatile
    var broadcastPath: Path = Path.NONE
        private set

    @Volatile
    var logPath: Path = Path.NONE
        private set

    fun init(context: Context) {
        if (app == null) app = context.applicationContext
        // SOME/IP 车控（座椅/能量回收那条总线通道）在后台准备一次：
        // 反射要加载车机的 `VSomeipPubNative`（里面会 System.loadLibrary），
        // 放到主线程会卡首帧；失败也只是降级到广播，不用等它。
        runCatching {
            Thread({ SomeIpCtl.init() }, "someip-init").apply { isDaemon = true }.start()
        }
    }

    /**
     * 记录「广播实际是从哪条路出去的」（2.0.25）。
     *
     * 之前诊断里永远是「广播 未使用」：因为 `SpeechCtl` 直接 `sendBroadcast`，
     * 从不碰这里的 [broadcastPath]。查「点了没反应」时看不到广播走没走，等于瞎的。
     */
    internal fun noteBroadcast(p: Path) {
        broadcastPath = p
    }

    /** 记录「设置实际是从哪条路写的」。 */
    internal fun noteSettings(p: Path) {
        settingsPath = p
    }

    /** shell 是否可用（已连的 ADB 或权限底座命令泵）—— 见 [LeapShell]。 */
    fun shellReady(): Boolean = LeapShell.available()

    /**
     * 借用已连上的 shell **给自己补授权**。
     *
     * `WRITE_SECURE_SETTINGS` / `READ_LOGS` 都是 `development` 级权限，
     * `adb shell pm grant` 就能授；而我们已经握着 shell（uid=2000），
     * 所以可以直接补上 —— 补上之后写 `strCar*` / 读系统日志都走**直连**，
     * 不再依赖 shell 每次都在线（车机锁车后 adbd 会断）。
     *
     * 2026-12-11：**失败要能重试**。以前 `grantTried` 一次就永久封死，
     * 开机那会儿 shell 还没连上就再也补不了授权；现在只在成功时封死，
     * 失败后隔 30 秒仍可再试（最多 5 次）。
     */
    @Volatile
    private var grantDone = false

    @Volatile
    private var grantAttempts = 0

    @Volatile
    private var grantNextTryAt = 0L

    fun trySelfGrant() {
        if (grantDone) return
        if (grantAttempts >= 5) return
        val now = System.currentTimeMillis()
        if (now < grantNextTryAt) return
        grantAttempts++
        grantNextTryAt = now + 30_000L
        if (grantNow()) grantDone = true
    }

    /**
     * 立刻借 shell 补一次授权（设置页那个按钮用）。
     *
     * @return shell 回执里看到 grant-done
     */
    fun grantNow(): Boolean {
        val ctx = app ?: return false
        if (!LeapShell.available()) return false
        val pkg = ctx.packageName
        // 顺手把两条命令的错误输出也带回来：`pm grant` 失败的原因（最常见是
        // 「Package … has not requested permission」——清单里没声明）以前是看不见的。
        val out = runCatching {
            LeapShell.run(
                "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS; " +
                    "pm grant $pkg android.permission.READ_LOGS; " +
                    // 2.0.58：`WRITE_SETTINGS` 是「特殊应用访问」，`pm grant` 授不了，
                    // 只能改 appop。授好之后快捷面板的屏幕亮度就是**直连写**
                    // （不用每次拖滑杆都等一次 shell 往返）。
                    "appops set $pkg WRITE_SETTINGS allow; " +
                    "echo grant-done",
                15_000,
            )
        }.getOrDefault("")
        settingsBlocked = false
        logcatBlocked = false
        val ok = out.contains("grant-done")
        // 立刻用「无害写入试探」回读真实结果（checkSelfPermission 对这两条系统权限不可靠）
        val secure = PermGrant.secureGranted(ctx)
        if (secure) grantDone = true
        Logx.i(
            LogTags.VEHICLE, "借 shell 自授权",
            "ok" to ok,
            "secure" to secure,
            "err" to out.lines().firstOrNull { it.contains("Error", true) || it.contains("Exception") || it.contains("not requested") }
                .orEmpty(),
        )
        return ok && secure
    }

    /** 给 [SpeechCtl] / [LeapStates] 用的上下文（同一份 applicationContext）。 */
    fun appContext(): Context? = app

    /**
     * 权限是**后来才授予**的（见 [PermGrant]）：一旦发现系统已经放行，
     * 就必须把之前记下的「这条路不通」清掉，否则会一直走 ADB 兜底 ——
     * 而那正是每次开机弹 USB 授权的原因。
     */
    fun refreshChannelLocks() {
        val ctx = app ?: return
        // shell 在线时先给自己补一次授权（只做一次，见 [trySelfGrant]）
        if (LeapLink.connected()) trySelfGrant()
        if (settingsBlocked && PermGrant.secureGranted(ctx)) {
            settingsBlocked = false
            Logx.i(LogTags.VEHICLE, "写设置已获权限，改回直连")
        }
        if (logcatBlocked && PermGrant.logGranted(ctx)) {
            logcatBlocked = false
            Logx.i(LogTags.VEHICLE, "读日志已获权限，改回直读")
        }
    }

    // ------------------------------------------------------------------ 读

    /** 读一个 `Settings.Global` 字符串（不需要权限，不需要 ADB）。 */
    fun readGlobal(key: String): String? {
        val ctx = app ?: return null
        val raw = runCatching { Settings.Global.getString(ctx.contentResolver, key) }.getOrNull()
        return raw?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun readGlobalInt(key: String): Int? = readGlobal(key)?.toIntOrNull()

    /** 读空调温度的原始值（℃ × 2），解析不出就是 null。 */
    fun readTempRaw(passenger: Boolean): Int? =
        readGlobalInt(if (passenger) LeapSpec.TEMP_PASSENGER else LeapSpec.TEMP_DRIVER)

    // ------------------------------------------------------------------ 写

    /**
     * 写一个 `Settings.Global` 键。
     *
     * 直连写成功就返回（不碰 ADB）；被 `SecurityException` 挡住才落到 shell——
     * 那时会顺手把 ADB 拉起来，因为后面不止这一个键要写。
     *
     * ## 第三百六十轮：必须看 `putString` 的**返回值**
     *
     * 原来写完直接 `return true`，只看有没有抛异常。可这台车的 `SettingsProvider`
     * 在 `WRITE_SECURE_SETTINGS` 被拒时**不抛异常、只返回 false**，于是
     * 「设置 ✓ 直连」一路绿灯、`ok=true`，而键值根本没变 ——
     * 原车面板点了不出来、又不能从日志上看出任何异常，就是这么来的。
     *
     * 现在直写返回 false 也算失败，继续落到 shell 那条路，并且**回读校验**。
     */
    fun putGlobal(key: String, value: Int): Boolean {
        val ctx = app
        refreshChannelLocks()
        if (ctx != null && !settingsBlocked) {
            try {
                val written = Settings.Global.putString(ctx.contentResolver, key, value.toString())
                if (written) {
                    settingsPath = Path.DIRECT
                    return true
                }
                Logx.w(LogTags.VEHICLE, "Settings.Global 直写被拒（返回 false），改走 ADB", "key" to key)
            } catch (e: SecurityException) {
                settingsBlocked = true
                Logx.w(
                    LogTags.VEHICLE, "Settings.Global 直写被拒，改走 ADB",
                    "key" to key, "why" to (e.message ?: "SecurityException"),
                )
            } catch (t: Throwable) {
                settingsBlocked = true
                Logx.w(LogTags.VEHICLE, "Settings.Global 直写异常，改走 ADB", "key" to key, "err" to t.message)
            }
        }
        // ADB 只有在**已经连着**的时候才借用：为了写一个键去拉 adbd，
        // 代价就是屏幕上再弹一次 USB 授权框，不能这么干。
        if (!LeapLink.connected()) {
            // 走车友权限底座（C11Privilege）的命令泵：uid=0，不需要 USB 授权框。
            if (!PrivilegeBridge.online()) {
                Logx.w(LogTags.VEHICLE, "写车控设置失败：权限/底座都不可用", "key" to key)
                return false
            }
            val out = LeapShell.run(
                "settings put global $key $value; settings get global $key", 12_000,
            )
            val last = out.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
            val ok = last == value.toString()
            if (ok) settingsPath = Path.ADB
            Logx.i(LogTags.VEHICLE, "写设置(底座 shell)", "key" to key, "ok" to ok)
            return ok
        }
        val out = LeapLink.shell("settings put global $key $value; settings get global $key", 8_000)
        val last = out.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
        val ok = last == value.toString()
        if (ok) settingsPath = Path.ADB
        return ok
    }

    /** 发一条带 int extra 的官方广播。 */
    fun broadcast(action: String, extra: String, value: Int): Boolean {
        val ctx = app
        if (ctx != null && !broadcastBlocked) {
            try {
                ctx.sendBroadcast(Intent(action).putExtra(extra, value))
                broadcastPath = Path.DIRECT
                return true
            } catch (e: SecurityException) {
                broadcastBlocked = true
                Logx.w(
                    LogTags.VEHICLE, "官方广播直发被拒，改走 ADB",
                    "action" to action, "extra" to extra, "why" to (e.message ?: "SecurityException"),
                )
            } catch (t: Throwable) {
                broadcastBlocked = true
                Logx.w(LogTags.VEHICLE, "官方广播直发异常，改走 ADB", "action" to action, "err" to t.message)
            }
        }
        if (!LeapShell.available()) return false
        val out = LeapShell.run("am broadcast -a $action --ei $extra $value", 10_000)
        return out.contains("Broadcast completed") || out.contains("result=0")
    }

    /** 发一条**无参数**的官方广播（例如 `com.leapmotor.speech.backtohome`）。 */
    fun broadcastRaw(action: String): Boolean {
        val ctx = app
        if (ctx != null && !broadcastBlocked) {
            try {
                ctx.sendBroadcast(Intent(action))
                broadcastPath = Path.DIRECT
                return true
            } catch (e: SecurityException) {
                broadcastBlocked = true
                Logx.w(LogTags.VEHICLE, "官方广播直发被拒，改走 ADB", "action" to action)
            } catch (t: Throwable) {
                broadcastBlocked = true
                Logx.w(LogTags.VEHICLE, "官方广播直发异常，改走 ADB", "action" to action, "err" to t.message)
            }
        }
        if (!LeapShell.available()) return false
        val out = LeapShell.run("am broadcast -a $action", 8_000)
        return out.contains("Broadcast completed") || out.contains("result=0")
    }

    /** 讯飞语义通道（`handMessage`）：空调开关、童锁都走它。 */
    fun handMessage(json: String): Boolean {
        val ctx = app
        if (ctx != null && !broadcastBlocked) {
            try {
                ctx.sendBroadcast(
                    Intent(LeapSpec.ACT_HAND)
                        .setPackage(LeapSpec.PKG_SPEECH)
                        .putExtra("value", json),
                )
                broadcastPath = Path.DIRECT
                return true
            } catch (e: SecurityException) {
                broadcastBlocked = true
                Logx.w(LogTags.VEHICLE, "handMessage 直发被拒，改走 ADB", "why" to (e.message ?: ""))
            } catch (t: Throwable) {
                broadcastBlocked = true
                Logx.w(LogTags.VEHICLE, "handMessage 直发异常，改走 ADB", "err" to t.message)
            }
        }
        if (!LeapShell.available()) return false
        val quoted = "'" + json.replace("'", "'\\''") + "'"
        val out = LeapShell.run(
            "am broadcast -a ${LeapSpec.ACT_HAND} -p ${LeapSpec.PKG_SPEECH} --es value $quoted",
            10_000,
        )
        return out.contains("Broadcast completed") || out.contains("result=0")
    }

    // ------------------------------------------------------------------ 日志

    /**
     * 抓一段车辆日志。
     *
     * 先自己 fork `logcat`（车机若放行就完全不需要 ADB），
     * 读到的是"只有本进程的日志"就判定不可用，转 shell。
     */
    fun logDump(): String {
        // 权限到位后这条直读是**真能看见系统日志**的（READ_LOGS 已授予），
        // 于是完全不用 ADB —— 也就不会再触发 USB 授权弹窗。
        refreshChannelLocks()
        if (!logcatBlocked || System.currentTimeMillis() >= logcatBlockedUntil) {
            val direct = directLogcat()
            if (direct != null) {
                logcatBlocked = false
                logPath = Path.DIRECT
                return direct
            }
            if (!logcatBlocked) {
                logcatBlocked = true
                logcatBlockedUntil = System.currentTimeMillis() + LOGCAT_RETRY_MS
                Logx.i(LogTags.VEHICLE, "直读 logcat 本轮不可用，60 秒后重试（期间走 ADB / 日志文件）")
            }
        }
        // ② /sdcard/leap_logcat：车机日志服务落的文件，**不需要 READ_LOGS**，
        //    只要存储权限 —— 车友那份 App 就是靠它读车辆信息的。
        val fromFile = LogFileChannel.readRecent(logcatBlocked)
        if (fromFile != null && (!LeapLink.connected() ||
                LeapSignals.hasFreshSignal(fromFile, System.currentTimeMillis()))) {
            logPath = Path.FILE
            return fromFile
        }
        // 只要 ADB 已连上就直接用 shell 读（不要求先拿到 READ_LOGS：
        // 车机不一定允许 pm grant，而 shell 的 logcat 本身就能读；
        // 之前这里被 logGranted 挡住，导致「ADB 连上了盲区仍收不到转向灯信号」）。
        if (!LeapLink.connected()) {
            // 掉线时踢一次静默重连（后台）；本轮先用直读 / 文件兜底。
            LeapLink.revive()
            logPath = Path.NONE
            return ""
        }
        val out = LeapLink.shell(
            "logcat -d -b all -v epoch -t ${LeapSpec.LOG_TAIL} -s ${LeapSpec.LOG_TAGS}",
            8_000,
        )
        if (fromFile != null) {
            logPath = if (out.isBlank()) Path.FILE else Path.ADB
            return if (out.isBlank()) fromFile else fromFile + "\n" + out
        }
        logPath = if (out.isBlank()) Path.NONE else Path.ADB
        return out
    }

    /**
     * **深度抓取**：窗口放到 [LeapSpec.LOG_TAIL_DEEP] 行，只抓低频状态的 TAG。
     *
     * ## 为什么需要它（2.0.33）
     *
     * 「电量 / 续航 / 油量」在车机上都是**只在变化时推一次**的事件。
     * 车停着、空调开着时，1 Hz 轮询用的 400 行窗口里全是电压/电流/胎压这些
     * 高频事件，低频那三条早被挤出窗口 —— 于是桌面永远显示 `--`。
     * 车友的 `C11CarTool` 之所以能看到，是因为它每次 `logcat -d` **不带 `-t`**，
     * 整段缓冲全读。
     *
     * 这里折中：只在「冷启动」和「某项仍缺值」时跑，每轮最多 8000 行，
     * 读完就进 [LeapSignals] 的状态缓存，之后靠正常轮询维持 —— 不必每秒都读整段。
     *
     * @return 原始日志文本；一条都读不到返回空串
     */
    fun logDeepDump(): String {
        refreshChannelLocks()
        directLogcat(LeapSpec.LOG_TAIL_DEEP, LeapSpec.LOG_TAGS_DEEP, 20_000)?.let {
            logPath = Path.DIRECT
            return it
        }
        if (!LeapLink.connected()) return ""
        val out = LeapLink.shell(
            "logcat -d -b all -v epoch -t ${LeapSpec.LOG_TAIL_DEEP} -s ${LeapSpec.LOG_TAGS_DEEP}",
            15_000,
        )
        return out
    }

    /** 上一次「深挖一次」的结果（设置页显示用；空串 = 还没跑过）。 */
    @Volatile
    var lastDeepScan: String = ""
        private set

    /**
     * 设置页的「深挖一次车辆信号」：抓一段**大窗口**日志，报告低频信号在不在。
     *
     * 这不是给用户看的功能，是**排障**用的 —— 当桌面还显示 `--` 时，
     * 这里能直接回答「是日志里根本没有这些字段，还是我们没解析到」，
     * 省掉一轮「改代码 → 出包 → 上车 → 还是 `--`」。
     */
    fun deepScanSummary(): String {
        val txt = logDeepDump()
        if (txt.isBlank()) {
            lastDeepScan = "抓不到日志（" + statusLine() + "）"
            return lastDeepScan
        }
        val lines = txt.lineSequence().filter { it.isNotBlank() }.toList()
        fun hit(vararg keys: String): Int = lines.count { l -> keys.any { l.contains(it) } }
        val soc = hit("eventId: 3160", "eventId: 3162", "<figure", "node_name:figure")
        val range = hit("eventId: 301 ", "<rangeStandard", "<rangeDynamic", "rangeStandard", "rangeDynamic")
        val fuel = hit("eventId: 3161", "<fuel")
        val energy = hit("updateEnergyData", "CHARGE_REMAIN_DISTANCE")
        val summary = buildString {
            append("深挖 ").append(lines.size).append(" 行：")
            append("电量 ").append(if (soc > 0) "有($soc)" else "无")
            append(" · 续航 ").append(if (range > 0) "有($range)" else "无")
            append(" · 油量 ").append(if (fuel > 0) "有($fuel)" else "无")
            append(" · 能耗 ").append(if (energy > 0) "有($energy)" else "无")
            append(" · ").append(statusLine())
        }
        lastDeepScan = summary
        Logx.i(LogTags.VEHICLE, "车辆信号深挖", "summary" to summary)
        return summary
    }

    private fun directLogcat(
        tail: Int = LeapSpec.LOG_TAIL,
        tags: String = LeapSpec.LOG_TAGS,
        maxLines: Int = 4_000,
    ): String? {
        return try {
            // 和 shell 那条用**同一个 tag 过滤器**：不滤的话每秒两万行全读进来再挑，
            // 光是字符串扫描就能把一个核吃掉（这台车机是 MSM8996）。
            val cmd = ArrayList<String>(16)
            cmd.add("logcat")
            cmd.add("-d")
            cmd.add("-b")
            cmd.add("all")
            cmd.add("-v")
            cmd.add("epoch")
            cmd.add("-t")
            cmd.add(tail.toString())
            tags.split(' ').filter { it.isNotBlank() }.forEach {
                cmd.add("-s")
                cmd.add(it)
            }
            val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val sb = StringBuilder()
            BufferedReader(InputStreamReader(p.inputStream, "UTF-8")).use { r ->
                var n = 0
                while (n < maxLines) {
                    val line = r.readLine() ?: break
                    sb.append(line).append('\n')
                    n++
                }
            }
            runCatching { p.waitFor() }
            if (seesSystemLog(sb)) sb.toString() else null
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * 判据：这段日志里有没有**别的进程**的东西。
     *
     * ## 第三百四十轮修正
     *
     * 原来只看「有没有 C11 那几个 tag / ActivityManager / zygote」，于是
     * **这一轮恰好没有车辆事件时会被误判成「没权限」**，然后把直读永久关掉 ——
     * 界面上就是车辆信息一片空白。
     *
     * 现在改成三层判定：
     * 1. 输出里明确带错误字样（`Unable to open log device` / `Permission denied`…）→ 不可用；
     * 2. 输出里出现已知车辆 tag → 可用；
     * 3. 其它情况（含**空输出**）→ 跑一次便宜的探针，看 brief 行里的 pid
     *    有没有不是本进程的（结果缓存 5 分钟，不会每轮都探）。
     */
    private fun seesSystemLog(sb: StringBuilder): Boolean {
        val s = sb.toString()
        if (s.isBlank()) return probeCanSeeSystem()
        if (LOG_ERROR_HINTS.any { s.contains(it, true) }) return false
        if (KNOWN_LOG_TAGS.any { s.contains(it) }) return true
        return probeCanSeeSystem()
    }

    private val LOG_ERROR_HINTS = arrayOf(
        "Unable to open log device", "Permission denied", "not allowed",
        "logcat: invalid option", "couldn't open",
    )

    private val KNOWN_LOG_TAGS = arrayOf(
        "C11CarSomeIp", "C11CarXml", "C11SmartXml", "C11SmartContrl", "C11AirConditioner",
        "ActivityManager", "zygote", "Zygote",
    )

    /** brief 行格式：`D/Tag( 1234): msg` —— 提取 pid。 */
    private val BRIEF_PID = Regex("""\(\s*(\d+)\)\s*:""")

    @Volatile
    private var probeResult = false

    @Volatile
    private var probeAt = 0L

    /**
     * 探针：抓 200 行**不限 tag** 的日志，看有没有任何一条不是本进程打的。
     *
     * 成本约 30~80ms，结果缓存 [PROBE_TTL_MS]，不会拖慢 900ms 的轮询。
     */
    private fun probeCanSeeSystem(): Boolean {
        val now = System.currentTimeMillis()
        if (now - probeAt < PROBE_TTL_MS) return probeResult
        probeAt = now
        val result = runCatching {
            val p = ProcessBuilder("logcat", "-d", "-v", "brief", "-t", "200")
                .redirectErrorStream(true).start()
            val myPid = android.os.Process.myPid()
            var sawOther = false
            var sawError = false
            val r = BufferedReader(InputStreamReader(p.inputStream, "UTF-8"))
            try {
                var n = 0
                while (n < 220) {
                    val line = r.readLine() ?: break
                    n++
                    if (LOG_ERROR_HINTS.any { line.contains(it, true) }) {
                        sawError = true
                        break
                    }
                    val pid = BRIEF_PID.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    if (pid != null && pid != myPid) {
                        sawOther = true
                        break
                    }
                }
            } finally {
                runCatching { r.close() }
            }
            runCatching { p.waitFor() }
            sawOther && !sawError
        }.getOrDefault(false)
        probeResult = result
        Logx.i(LogTags.VEHICLE, "logcat 直读探针", "可读系统日志" to result)
        return result
    }

    private const val PROBE_TTL_MS = 300_000L

    // ------------------------------------------------------------------ ADB

    /**
     * 按需准备静默 ADB（第319轮）：经权限底座预置公钥 + `persist.sys.leap.wifiadb=1`
     * 后直连 5555；**全程只做无弹窗握手，绝不触发「允许 USB 调试」授权框**。
     */
    fun ensureAdb() {
        app?.let { LeapLink.start(it) }
    }

    /** 诊断一行：三条路各自走得通不通。 */
    /**
     * 一句话的通道状态（给 toast 用，**别超过一屏**）。
     *
     * 原来那个 [statusLine] 有六段，车机上 toast 会糊成两行还盖住半屏 ——
     * 用户看到的全是「未使用」和 uid，反而看不出哪条不通。这里只留三条关键通道。
     */
    fun shortLine(): String {
        fun mark(p: Path): String = when (p) {
            Path.DIRECT -> "直连"
            Path.ADB -> "ADB"
            Path.FILE -> "日志"
            Path.NONE -> "✗"
        }
        val shell = when {
            LeapLink.connected() -> "shell uid=" + LeapLink.shellUid
            PrivilegeBridge.online() -> "底座shell在线"
            else -> "shell 未连"
        }
        return "设置" + mark(settingsPath) + " · 广播" + mark(broadcastPath) + " · " + shell
    }

    fun statusLine(): String {
        fun name(p: Path): String = when (p) {
            Path.DIRECT -> "直连"
            Path.ADB -> "ADB"
            Path.FILE -> "日志文件"
            Path.NONE -> "未使用"
        }
        val ctx = app
        val perm = if (ctx == null) "权限未知" else {
            "权限 " + (if (PermGrant.logGranted(ctx)) "日志✓" else "日志✗") +
                (if (PermGrant.secureGranted(ctx)) " 设置✓" else " 设置✗")
        }
        return "$perm · 日志 " + name(logPath) + " · 设置 " + name(settingsPath) +
            " · 广播 " + name(broadcastPath) +
            " · " + SomeIpCtl.statusLine() +
            " · 文件 " + LogFileChannel.statusLine() +
            when {
                LeapLink.connected() -> " · shell uid=" + LeapLink.shellUid
                PrivilegeBridge.online() -> " · 底座shell在线"
                else -> " · shell 未连"
            }
    }
}
