package com.cardesk.launcher.core.wheel

import android.content.Context
import android.provider.Settings
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.leap.LeapIo
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * `Settings.Global.LAST_PLAY_MEDIA_TYPE` 的接管开关（P0 的根）。
 *
 * ## 这一条值 100 行代码
 *
 * 原车方控的逻辑是：读 `LAST_PLAY_MEDIA_TYPE` 判断「现在在放的是不是我自己内置的音源」。
 * 是 ⇒ 按键自己执行（上一首 / 下一首 / 播停）；
 * 不是 ⇒ 只发广播，等别人接。
 *
 * 所以把它写成 **65535**（原版的 `DEAD` 哨兵值），原车就不再自己播 ——
 * 按键全部漏成广播，落进我们手里。关接管时把**进入前的原值**写回去。
 *
 * ## 为什么不在主线程直接写
 *
 * 直写 `Settings.Global` 是 `signature|privileged` 权限，普通安装包一定 `SecurityException`；
 * 退路是走 ADB shell（`settings put global …`），那是一次**阻塞**的 socket 往返
 * （最坏 8 秒）。方控广播是在主线程回调的，绝不能在那里等 ⇒ 全部丢到单线程队列里。
 *
 * ## 谁在反复写
 *
 * 原车在某些场景（切源、开机、多媒体重启）会把值改回去。原版的做法是
 * **每收到一次方控按键就补写一次**，再加一个 1.5 秒的巡检。这里照抄：
 * [onWheelSeen] 每次按键调一次，[startGuard] 起巡检。
 */
object WheelMediaType {

    /** 「已屏蔽原车」哨兵值（原版 `Core.DEAD`）。 */
    const val DEAD = 0xffff

    private const val TAG = "WheelMediaType"

    /** 巡检周期（毫秒，原版在 `GuardService` 里是 1500）。 */
    private const val GUARD_PERIOD_MS = 1_500L

    /** 写失败后的退避（毫秒）—— 没连上 ADB 时不要每 1.5 秒都弹一次授权框。 */
    private const val RETRY_BACKOFF_MS = 30_000L

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "leap-wheel-type").apply { isDaemon = true }
    }

    private val busy = AtomicBoolean(false)

    @Volatile
    private var app: Context? = null

    /** 当前系统里的实际值（-1 = 读不到）。 */
    @Volatile
    var current: Int = -1
        private set

    /** 进入接管前记录的原值（-1 = 不知道）。 */
    @Volatile
    var original: Int = -1
        private set

    /** 最近一次写入是否成功。 */
    @Volatile
    var writeOk: Boolean = false
        private set

    /** 最近一次失败原因（人话，直接显示在设置页）。 */
    @Volatile
    var lastError: String = ""
        private set

    @Volatile
    private var lastWriteAt = 0L

    @Volatile
    private var lastFailAt = 0L

    @Volatile
    private var guard: Thread? = null

    @Volatile
    private var guardOn = false

    fun install(context: Context) {
        app = context.applicationContext
    }

    /** 读系统当前值（不需要权限）。 */
    fun read(context: Context? = app): Int {
        val ctx = context ?: return -1
        val value = runCatching {
            Settings.Global.getInt(ctx.contentResolver, "LAST_PLAY_MEDIA_TYPE", -1)
        }.getOrElse {
            // 有些固件把它存成字符串 ⇒ getInt 抛 ClassCastException，退一步按字符串读。
            runCatching {
                Settings.Global.getString(ctx.contentResolver, "LAST_PLAY_MEDIA_TYPE")?.trim()?.toIntOrNull()
                    ?: -1
            }.getOrDefault(-1)
        }
        current = value
        return value
    }

    /**
     * 打开接管：记下原值 → 写 65535 → 起巡检。
     *
     * @param context 任意 context（只取 application）
     */
    fun enable(context: Context) {
        val ctx = context.applicationContext ?: context
        app = ctx
        guardOn = true
        val prefs = Prefs(ctx)
        worker.execute {
            val before = read(ctx)
            if (before >= 0 && before != DEAD) {
                original = before
                prefs.leapWheelOrigType = before
                Logx.i(LogTags.KEYS, "方控接管：记下原值", "orig" to before)
            } else if (original < 0) {
                // 上次进程已经记过就沿用，否则用 pref 里的（重启后不丢）。
                val stored = prefs.leapWheelOrigType
                if (stored >= 0) original = stored
            }
            writeDead(ctx, reason = "开启接管")
        }
        startGuard()
    }

    /** 关闭接管：把原值写回去 → 停巡检。 */
    fun disable(context: Context) {
        val ctx = context.applicationContext ?: context
        app = ctx
        guardOn = false
        stopGuard()
        val prefs = Prefs(ctx)
        worker.execute {
            val orig = if (original >= 0) original else prefs.leapWheelOrigType
            if (orig >= 0 && orig != DEAD) {
                val ok = LeapIo.putGlobal("LAST_PLAY_MEDIA_TYPE", orig)
                writeOk = ok
                Logx.i(LogTags.KEYS, "方控接管：已还原原值", "orig" to orig, "ok" to ok)
                if (ok) {
                    current = orig
                    lastError = ""
                } else {
                    lastError = "还原失败：$orig"
                }
            } else {
                Logx.w(LogTags.KEYS, "方控接管：没有记到原值，还原时跳过")
            }
        }
    }

    /**
     * 每收到一次方控按键就补写一次（原版行为）。
     *
     * 便宜：先读一次系统值，**已经等于 65535 就什么都不做**（不发 shell）。
     */
    fun onWheelSeen(context: Context) {
        val ctx = context.applicationContext ?: context
        if (!Prefs(ctx).leapWheelOn) return
        if (busy.get()) return
        if (read(ctx) == DEAD) return
        worker.execute { writeDead(ctx, reason = "按键补写") }
    }

    /** 写 65535（内部方法，必须已经在 worker 里）。 */
    private fun writeDead(context: Context, reason: String) {
        val now = System.currentTimeMillis()
        if (!writeOk && now - lastFailAt < RETRY_BACKOFF_MS) {
            return
        }
        if (!busy.compareAndSet(false, true)) return
        try {
            val before = read(context)
            if (before >= 0 && before != DEAD && original < 0) {
                original = before
                Prefs(context).leapWheelOrigType = before
            }
            val ok = LeapIo.putGlobal("LAST_PLAY_MEDIA_TYPE", DEAD)
            writeOk = ok
            lastWriteAt = now
            if (ok) {
                current = DEAD
                lastError = ""
                Logx.i(LogTags.KEYS, "方控接管：已锁定原车", "reason" to reason, "orig" to original)
            } else {
                lastFailAt = now
                lastError = "写入失败（ADB 未连或 shell 被拦）"
                Logx.w(
                    LogTags.KEYS, "方控接管：写 LAST_PLAY_MEDIA_TYPE 失败",
                    "reason" to reason, "adb" to LeapIo.statusLine(),
                )
            }
        } finally {
            busy.set(false)
        }
    }

    /** 起巡检线程（幂等）。 */
    private fun startGuard() {
        if (guard != null) return
        val t = Thread({
            while (guardOn) {
                try {
                    Thread.sleep(GUARD_PERIOD_MS)
                } catch (_: InterruptedException) {
                    break
                }
                val ctx = app ?: continue
                if (!Prefs(ctx).leapWheelOn) continue
                if (read(ctx) == DEAD) continue
                if (!busy.get()) worker.execute { writeDead(ctx, reason = "巡检") }
            }
            guard = null
        }, "leap-wheel-guard")
        t.isDaemon = true
        guard = t
        t.start()
    }

    private fun stopGuard() {
        guard?.interrupt()
        guard = null
    }

    /** 设置页那行状态。 */
    fun statusText(context: Context): String {
        val prefs = Prefs(context)
        if (!prefs.leapWheelOn) return "未开启"
        val now = read(context)
        current = now
        val orig = if (original >= 0) original.toString() else "未知"
        return when {
            now == DEAD -> "已锁定（原值 $orig）"
            lastError.isNotEmpty() -> "未生效 · $lastError"
            else -> "待生效（当前 $now）"
        }
    }

    /** 进程内复位（调试用）。 */
    fun reset() {
        guardOn = false
        stopGuard()
        writeOk = false
        lastError = ""
        original = -1
        current = -1
    }
}
