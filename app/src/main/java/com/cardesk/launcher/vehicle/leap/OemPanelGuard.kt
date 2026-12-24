package com.cardesk.launcher.vehicle.leap

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * **原车空调 / 座椅面板**的开合探测（2026-12-14）。
 *
 * ## 为什么需要它
 *
 * 悬浮地图是高德自己的 `TYPE_APPLICATION_OVERLAY`（2038）窗口，**层级在所有应用窗口之上**。
 * 原车那两块面板也是 2038 —— 谁后加谁在上，于是「点原车空调键 → 面板被地图压住 →
 * 面板上的按钮点不到」，用户看到的就是「原车面板失效」。
 *
 * 第296轮加的判据是**桌面失焦**（`windowFocused`）；可这两块面板是
 * `FLAG_NOT_FOCUSABLE` 的，压根不抢焦点，所以那条路对它们**完全不生效**。
 * 这里补两条专门给它们的信号：
 *
 * 1. **`Settings.Global.strCar100006`**（原车「空调界面」状态键，车友工具就是读这个键
 *    判断面板开合的）**出现边沿**（0 → 非 0）→ 认为面板刚被顶出来；
 * 2. **窗口列表**（shell `dumpsys window`，3 秒一次）里出现原车车控窗口
 *    （包名命中 `kanzi` / `c11carcontrol`）→ 认为面板正开着。
 *
 * ## 为什么不用「键值 == 1」当常驻判据
 *
 * 那个键是**边缘触发**的请求位：车机顶出面板后不一定把它清回 0。
 * 若拿「非 0」当常驻判据，悬浮地图会**永远**不再出现。所以键只用来触发一段
 * 有上限的让位（[REQUEST_HOLD_MS]），真正的「还开着吗」交给窗口探测。
 *
 * ## 兜底
 *
 * 两条都读不到（没连 shell、固件没这个键）时 [shouldYield] 恒为 false ——
 * 行为与第296轮完全一致，不会因为探测失败把悬浮地图关掉。
 */
object OemPanelGuard {

    /** 我们自己顶出面板后的让位时长（面板动画 + 用户操作的一般时长）。 */
    private const val REQUEST_HOLD_MS = 25_000L

    /**
     * 状态键还停在非 0 时，最多按「面板开着」让位多久。
     *
     * 第326轮从 180_000 砍到 8_000：实车日志（15:57:48 贴 → 15:57:52 收，之后再无
     * 「让位结束」）证明 `strCar100006` 在这台车机上会停在非 0 不清零，
     * 3 分钟上限 = 用户看到「悬浮出现一下就没了，等很久才回来」。
     * 键只用来兜住面板弹出的头几秒，之后交给窗口探测；窗口探测命中才是真开着。
     */
    private const val KEY_ON_MAX_MS = 8_000L

    /** 窗口探测间隔（`dumpsys window` 不便宜，别跟着 200ms 的看门狗跑）。 */
    private const val WINDOW_PROBE_MS = 3_000L

    /** 快捷键探间隔（读 global 键不需要权限，但也没必要每帧读）。 */
    private const val KEY_PROBE_MS = 800L

    /**
     * 命中这些窗口名就认为原车车控面板在屏幕上。
     *
     * 第326轮删掉 `kanzi`：`kanzi` 是原车**整套 UI 的渲染引擎**，它的窗口常年挂在
     * 窗口列表里（不是「空调面板开着」的信号）。只要 window dump 里还有它，
     * `panelVisible` 就恒为 true → 悬浮地图刚贴上几秒就被收，之后一直不回来，
     * 这正是「出现又消失」的直接原因。只留真正代表车控面板的 `c11carcontrol`。
     */
    private val PANEL_HINTS = arrayOf("c11carcontrol", "carcontrol")

    @Volatile
    private var holdUntil = 0L

    @Volatile
    private var panelVisible = false

    @Volatile
    private var lastKeyProbe = 0L

    @Volatile
    private var lastWindowProbe = 0L

    @Volatile
    private var lastKeyValue = 0

    /** 状态键**刚变成非 0** 的时刻（配合 [KEY_ON_MAX_MS] 给「面板还开着」定上限）。 */
    @Volatile
    private var keyOnSince = 0L

    /** 最近一次判定的依据（诊断页显示，实车排障用）。 */
    @Volatile
    var lastDetail: String = "未探测"
        private set

    /**
     * 记录一次「我们主动顶出原车面板」。
     *
     * 我们自己的入口（快捷车控卡 / 设置页 32 键 / Dock）调完 [LeapActuator.openAcPage] /
     * [LeapActuator.openSeatPage] 就调这个 —— 面板从出现到窗口被 `dumpsys` 看到
     * 中间有一两秒空档，这段时间靠它兜住。
     */
    fun notePanelRequest(holdMs: Long = REQUEST_HOLD_MS) {
        holdUntil = SystemClock.elapsedRealtime() + holdMs
        lastDetail = "本地请求面板（让位 ${holdMs}ms）"
    }

    /** 悬浮地图现在要不要让开。 */
    fun shouldYield(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (panelVisible) return true
        if (now < holdUntil) return true
        // 2.0.62：状态键还停在非 0 就认为面板还开着 —— 用户会在面板里待上几分钟，
        // 15s 的本地请求窗口不够；关闭时车机自己会把键归零（实车日志确认）。
        // 上限 [KEY_ON_MAX_MS] 用来兜住「不清零的固件」。
        if (lastKeyValue != 0 && keyOnSince > 0 && now < keyOnSince + KEY_ON_MAX_MS) return true
        return false
    }

    /**
     * 周期探测（由 `NavMapSlot` 的让位看门狗调）。
     *
     * @param context 任意 Context（只用来读 `Settings.Global`）
     */
    fun tick(context: Context?) {
        val now = SystemClock.elapsedRealtime()

        // ① 状态键边沿（便宜，不需要权限）
        if (now - lastKeyProbe >= KEY_PROBE_MS) {
            lastKeyProbe = now
            val v = readAcPanelKey(context)
            if (v != lastKeyValue) {
                if (v != 0) {
                    keyOnSince = now
                    notePanelRequest()
                    Logx.i(LogTags.HVAC, "原车空调面板打开（strCar100006 边沿）", "value" to v)
                } else {
                    lastDetail = "strCar100006 归零（面板关闭）"
                }
                lastKeyValue = v
            }
        }

        // ② 窗口列表（贵，3 秒一次）
        if (now - lastWindowProbe >= WINDOW_PROBE_MS) {
            lastWindowProbe = now
            val hit = probeWindows()
            if (hit != panelVisible) {
                panelVisible = hit
                Logx.i(LogTags.HVAC, if (hit) "原车车控面板在屏（窗口探测命中）" else "原车车控面板已消失")
            }
            if (hit) lastDetail = "窗口命中：" + (lastWindowHit ?: "")
        }
    }

    private fun readAcPanelKey(context: Context?): Int {
        val cr = context?.contentResolver ?: return 0
        return runCatching {
            Settings.Global.getInt(cr, LeapSpec.ST_AC_PANEL, 0)
        }.getOrDefault(0)
    }

    @Volatile
    private var lastWindowHit: String? = null

    /**
     * 用 shell 查一次窗口列表，看有没有原车车控窗口。
     *
     * 只匹配**车控面板**的包名/窗口名（`c11carcontrol` / `carcontrol`）——
     * 不能按 `com.leapmotor` 前缀一把抓：系统 UI、状态栏那些窗口常驻，
     * 那样判会让悬浮地图永远不出现。
     * 第326轮去掉 `kanzi`：它是原车整套 UI 的渲染引擎、窗口常驻，
     * 之前 shell 这行一直命中它 → `panelVisible` 恒 true → 悬浮窗贴上几秒就被收。
     */
    private fun probeWindows(): Boolean {
        if (!LeapLink.connected()) return false
        val out = runCatching {
            LeapLink.shell(
                "dumpsys window windows | grep -iE 'Window\\{|mAttrs' | " +
                    "grep -iE 'c11carcontrol|carcontrol' | grep -vi cardesk | head -3",
                1_500,
            )
        }.getOrNull().orEmpty()
        val line = out.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
        lastWindowHit = line
        return PANEL_HINTS.any { out.contains(it, ignoreCase = true) }
    }

    /** 诊断一句话。 */
    fun statusLine(): String =
        "面板让位：" + (if (shouldYield()) "是" else "否") + "（" + lastDetail + "）" +
            " · 键=" + lastKeyValue + " · 窗口=" + (if (panelVisible) "命中" else "未命中")
}
