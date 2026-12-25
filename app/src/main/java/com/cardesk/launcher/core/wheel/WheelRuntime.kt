package com.cardesk.launcher.core.wheel

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.cardesk.launcher.core.KeyActionResolver
import com.cardesk.launcher.core.OemKeyProtocol
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.ui.OemKeyRuntime
import java.util.concurrent.ConcurrentHashMap

/**
 * 零跑方控的**总机**（P0 的接入点）。
 *
 * 广播进来先在这里过一遍：
 *
 * 1. 总开关关着 ⇒ 直接返回 false（接收端不中止广播，车机自己继续处理）；
 * 2. 取 `value`（取不到退 `keyCode`）；
 * 3. 350ms 同值去重；
 * 4. 顺手补写一次 `LAST_PLAY_MEDIA_TYPE = 65535`（原车会偷偷改回去）；
 * 5. 媒体键 ⇒ [WheelDeliver] 三档投递；语音键 ⇒ 交给「按键增强」的手势机。
 *
 * ## 为什么不自己做一个常驻服务
 *
 * 车机上「收到方控广播」这件事本身就是进程存活的证据：广播是清单注册的，
 * 进程被杀了系统也会把它拉起来。所以这里不需要 extra 的常驻服务，
 * 只要 [install] 幂等，谁先碰到（开机广播 / 桌面 / 方控广播）谁把它拉起来即可。
 */
object WheelRuntime {

    /** 设置页「最近按键」那行的存储键。 */
    const val KEY_DIAG_LAST = "leap_wheel_last"

    /** 保留媒体总控用的客户端标识。 */
    private const val CLIENT_TAG = "leap-wheel"

    @Volatile
    private var installed = false

    @Volatile
    private var lastValue = -1

    private var lastAt = 0L

    // ------------------------------------------------ 双击（第三百三十二轮）

    /** 每个键一台手势机（互不影响：上一曲连点两下不该把播放暂停也判成双击）。 */
    private val machines = ConcurrentHashMap<WheelProtocol.Act, LeapKeyGesture.Machine>()

    /** 挂起中的「单击投递」定时任务。 */
    private val pendingSingles = ConcurrentHashMap<WheelProtocol.Act, Runnable>()

    /** 延迟投递单击用的主线程 Handler（广播回调本来就在主线程，用主线程队列就够）。 */
    private val handler = Handler(Looper.getMainLooper())

    /** 最近一次按键的判定结果（设置页读 pref，这里只是同一份内容的内存镜像）。 */
    @Volatile
    var lastText: String = ""
        private set

    /** 最近一次投递走的哪条路（诊断用）。 */
    @Volatile
    var lastPath: String = ""
        private set

    /** 幂等安装：拉起媒体总控（会话枚举 / 切歌都要它）+ 记下 settings 通道。 */
    private var receiver: com.cardesk.launcher.ui.WheelReceiver? = null
    private var lastHandled = false

    @Synchronized
    fun install(context: Context) {
        val app = context.applicationContext ?: context
        WheelMediaType.install(app)
        // 媒体总控是「会话投递」和「歌名同步」的共同前提。
        // 用 retain 而不是 start：桌面/全局 Dock 也在 retain，谁退都不影响别人。
        runCatching { MusicController.get().retain(app, CLIENT_TAG) }
            .onFailure { Logx.w(LogTags.KEYS, "方控接管：媒体总控启动失败", it) }
        if (receiver == null && Prefs(app).leapWheelOn) {
            val filter = android.content.IntentFilter().apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                WheelProtocol.ACTIONS.forEach { addAction(it) }
                priority = 1000
            }
            val r = com.cardesk.launcher.ui.WheelReceiver()
            runCatching { app.registerReceiver(r, filter) }
                .onSuccess { receiver = r }
                .onFailure { Logx.w(LogTags.KEYS, "方控动态注册失败，保留清单接收", it) }
        }
        if (installed) return
        installed = true
        Logx.i(LogTags.KEYS, "方控接管：已安装", "on" to Prefs(app).leapWheelOn)
    }

    /** 开关变化时调用：开 ⇒ 锁 65535 + 起巡检；关 ⇒ 还原原值。 */
    fun sync(context: Context) {
        val app = context.applicationContext ?: context
        install(app)
        val prefs = Prefs(app)
        if (prefs.leapWheelOn) WheelMediaType.enable(app) else WheelMediaType.disable(app)
    }

    /**
     * 处理一条方控广播。
     *
     * @return true = 被我们吃掉了（接收端应尝试 `abortBroadcast()`）
     */
    fun onIntent(context: Context, intent: Intent): Boolean {
        val action = intent.action ?: return false
        if (!WheelProtocol.isWheelAction(action)) return false
        val app = context.applicationContext ?: context
        val prefs = Prefs(app)
        if (!prefs.leapWheelOn) return false

        val bundle: Bundle? = intent.extras
        val value = intOf(bundle?.get(WheelProtocol.EXTRA_VALUE))
        val keyCode = intOf(bundle?.get(WheelProtocol.EXTRA_KEYCODE))

        if (value < 0 && keyCode < 0) {
            // 没读出来：把 extras 的键名打出去，方便上车对固件。
            Logx.i(
                LogTags.KEYS, "方控接管：广播里没有 value/keyCode",
                "action" to action, "keys" to (bundle?.keySet()?.toString() ?: "{}"),
            )
            prefs.setStringValue(KEY_DIAG_LAST, "未识别（extras=${bundle?.keySet() ?: "{}"}）")
            return false
        }

        val raw = if (value >= 0) value else keyCode
        val act = resolveAct(prefs, value, keyCode)
        // 帧去重：车机一次按压会连发多帧（两个 action 都发的情况也常见）。
        //
        // 第三百三十二轮：窗口从 350ms 收到 [LeapKeyGesture.MIN_DOUBLE_GAP_MS]。
        // 350ms 会把人手双击的**第二下**当重复帧吃掉，双击就永远成立不了；
        // 而同一按压的重复帧是毫秒级的，130ms 足够把它们并掉。
        val now = SystemClock.uptimeMillis()
        if (raw == lastValue && now - lastAt <= LeapKeyGesture.MIN_DOUBLE_GAP_MS) {
            return lastHandled
        }
        lastValue = raw
        lastAt = now

        lastHandled = false
        lastHandled = handleAct(app, prefs, act, raw, now, selfTest = false)
        if (lastHandled && WheelProtocol.keyCodeOf(act) != 0) WheelMediaType.onWheelSeen(app)
        return lastHandled
    }

    /**
     * value → 语义（含「自定义键」的识别与学习）。
     *
     * 自定义键没法靠固定 value 认：各家固件不一样，手上没有实车抓包。
     * 所以学习态下把**下一个不认识的值**记下来，之后这个值就当自定义键。
     */
    private fun resolveAct(prefs: Prefs, value: Int, keyCode: Int): WheelProtocol.Act {
        val raw = if (value >= 0) value else keyCode
        val byTable = WheelProtocol.actOf(value, keyCode)
        if (byTable != WheelProtocol.Act.IGNORE) return byTable
        if (raw < 0) return WheelProtocol.Act.IGNORE
        if (prefs.leapCustomLearning) {
            prefs.leapCustomValue = raw
            prefs.leapCustomLearning = false
            Logx.i(LogTags.KEYS, "方控接管：自定义键已学习", "value" to raw)
            prefs.setStringValue(KEY_DIAG_LAST, "已学习自定义键 value=$raw")
            return WheelProtocol.Act.IGNORE
        }
        val bound = prefs.leapCustomValue
        return if (bound >= 0 && raw == bound) WheelProtocol.Act.CUSTOM else WheelProtocol.Act.IGNORE
    }

    /**
     * 一条按键的完整处理（广播入口与设置页自测共用）。
     *
     * @param selfTest 自测时**不看总开关**、也不写「最近按键」以外的副作用
     */
    private fun handleAct(
        app: Context,
        prefs: Prefs,
        act: WheelProtocol.Act,
        raw: Int,
        now: Long,
        selfTest: Boolean,
    ): Boolean {
        val text = WheelProtocol.describe(raw, act)
        if (!selfTest) lastText = text

        if (act == WheelProtocol.Act.IGNORE) {
            if (!selfTest) prefs.setStringValue(KEY_DIAG_LAST, text)
            return false
        }

        if (act == WheelProtocol.Act.VOICE_LONG || act == WheelProtocol.Act.VOICE_DOUBLE) {
            val handled = dispatchVoiceKey(app, prefs, act)
            if (!selfTest) {
                prefs.setStringValue(KEY_DIAG_LAST, "$text · " + if (handled) "已接管" else "放行车机")
            }
            lastPath = if (handled) "语音键" else "放行"
            return handled
        }

        // Decide bypass before holding the original ordered broadcast. Once the
        // double-click timer fires, it is too late to pass the first frame back.
        if (!selfTest && WheelProtocol.keyCodeOf(act) != 0 &&
            WheelDeliver.bypassed(WheelDeliver.bypassSet(prefs))) {
            cancelHeldSingle(act)
            machines[act]?.reset()
            lastPath = "放行"
            return false
        }

        // —— 双击槽位 ——
        val slot = doubleSlotOf(act)
        if (slot != null) {
            val dbl = KeyActionResolver.leapDouble(prefs, slot)
            val canDouble = !dbl.isNone && com.cardesk.launcher.core.BroadcastActions.allowed(dbl, prefs)
            if (!canDouble) cancelHeldSingle(act)
            val machine = machines.getOrPut(act) { LeapKeyGesture.Machine() }
            when (machine.onPress(now, hasDouble = canDouble)) {
                LeapKeyGesture.Step.PASS_SINGLE -> {
                    if (act == WheelProtocol.Act.CUSTOM) {
                        // 自定义键没配双击动作 ⇒ 单击本来就没有默认行为，什么都不做。
                        if (!selfTest) prefs.setStringValue(KEY_DIAG_LAST, "$text · 未配置双击")
                        return false
                    }
                    return deliverSingle(app, prefs, act, text, selfTest)
                }
                LeapKeyGesture.Step.HOLD_SINGLE -> {
                    scheduleHeldSingle(app, prefs, act, text, now)
                    return true
                }
                LeapKeyGesture.Step.FIRE_DOUBLE -> {
                    cancelHeldSingle(act)
                    return runDoubleAction(app, prefs, slot, dbl, text, selfTest)
                }
                LeapKeyGesture.Step.SWALLOW -> return true
            }
        }

        val result = WheelDeliver.deliver(app, act, prefs.leapWheelMode, WheelDeliver.bypassSet(prefs))
        lastPath = result.path
        val line = "$text · ${result.path}" + if (result.target.isNotEmpty()) " · ${result.target}" else ""
        if (!selfTest) prefs.setStringValue(KEY_DIAG_LAST, line)
        Logx.i(
            LogTags.KEYS, "方控接管：已投递",
            "value" to raw, "act" to WheelProtocol.nameOf(act),
            "path" to result.path, "ok" to result.ok, "pkg" to result.target,
        )
        return result.ok
    }

    /** 语义 → 双击槽位（不是可双击的键就返回 null）。 */
    private fun doubleSlotOf(act: WheelProtocol.Act): KeyActionResolver.LeapSlot? = when (act) {
        WheelProtocol.Act.PREV -> KeyActionResolver.LeapSlot.DBL_PREV
        WheelProtocol.Act.NEXT -> KeyActionResolver.LeapSlot.DBL_NEXT
        WheelProtocol.Act.TOGGLE -> KeyActionResolver.LeapSlot.DBL_TOGGLE
        WheelProtocol.Act.CUSTOM -> KeyActionResolver.LeapSlot.DBL_CUSTOM
        else -> null
    }

    /** 立刻投递一次单击（原来那条路径）。 */
    private fun deliverSingle(
        app: Context,
        prefs: Prefs,
        act: WheelProtocol.Act,
        text: String,
        selfTest: Boolean,
    ): Boolean {
        val result = WheelDeliver.deliver(app, act, prefs.leapWheelMode, WheelDeliver.bypassSet(prefs))
        lastPath = result.path
        val line = "$text · ${result.path}" + if (result.target.isNotEmpty()) " · ${result.target}" else ""
        if (!selfTest) prefs.setStringValue(KEY_DIAG_LAST, line)
        Logx.i(
            LogTags.KEYS, "方控接管：已投递",
            "act" to WheelProtocol.nameOf(act),
            "path" to result.path, "ok" to result.ok, "pkg" to result.target,
        )
        return result.ok
    }

    /** 配了双击动作 ⇒ 单击挂起，等窗口到期再投递。 */
    private fun scheduleHeldSingle(
        app: Context,
        prefs: Prefs,
        act: WheelProtocol.Act,
        text: String,
        now: Long,
    ) {
        cancelHeldSingle(act)
        val runnable = Runnable {
            pendingSingles.remove(act)
            val machine = machines[act] ?: return@Runnable
            val at = SystemClock.uptimeMillis()
            if (!machine.onTimeout(at)) return@Runnable
            if (!prefs.leapWheelOn || act == WheelProtocol.Act.CUSTOM) return@Runnable
            Logx.d(LogTags.KEYS, "方控接管：双击窗口到期，按单击投递", "act" to WheelProtocol.nameOf(act))
            deliverSingle(app, prefs, act, text, selfTest = false)
        }
        pendingSingles[act] = runnable
        handler.postDelayed(runnable, LeapKeyGesture.DOUBLE_WINDOW_MS + 20)
        Logx.d(
            LogTags.KEYS, "方控接管：单击挂起等双击窗口",
            "act" to WheelProtocol.nameOf(act), "at" to now,
        )
    }

    /** 双击成立 ⇒ 撤掉挂起的单击。 */
    private fun cancelHeldSingle(act: WheelProtocol.Act) {
        pendingSingles.remove(act)?.let { handler.removeCallbacks(it) }
    }

    /** 执行双击槽位配的动作。 */
    private fun runDoubleAction(
        app: Context,
        prefs: Prefs,
        slot: KeyActionResolver.LeapSlot,
        action: KeyActionResolver.Action,
        text: String,
        selfTest: Boolean,
    ): Boolean {
        val source = "方控" + slot.label
        Logx.event(
            LogTags.KEYS, "方控接管：双击成立",
            "slot" to slot.name,
            "action" to action.action,
            "target" to action.target,
            "selfTest" to selfTest,
        )
        val ok = OemKeyRuntime.runAction(app, action, source)
        lastPath = "双击·" + slot.label
        if (!selfTest) {
            prefs.setStringValue(
                KEY_DIAG_LAST,
                "$text · 双击 → " + if (ok) slot.label + " 已执行" else slot.label + " 未执行",
            )
        }
        return ok
    }

    /**
     * 语音键交给「按键增强」的手势机。
     *
     * - 长按 ⇒ 一次 [OemKeyProtocol.Press.LONG]；
     * - 双击 ⇒ 连喂两次「单击」，由 `OemKeyGesture` 合成双击
     *   （车机对语音键的**单击**自己就处理了，不会广播出来，所以我们只能接住这两种）。
     */
    private fun dispatchVoiceKey(context: Context, prefs: Prefs, act: WheelProtocol.Act): Boolean {
        if (!prefs.keysEnhanced) {
            // 「按键增强」没开时，语音键仍然可以叫醒本桌面的助手（P4 的开关）。
            if (prefs.leapAssistOn && prefs.leapAssistWheel) {
                return com.cardesk.launcher.core.voice.LeapAssist.start(context, "方控" + WheelProtocol.nameOf(act))
            }
            return false
        }
        fun feed(press: OemKeyProtocol.Press) = OemKeyRuntime.dispatch(
            context = context,
            event = OemKeyProtocol.OemKeyEvent(
                keyCode = OemKeyProtocol.KEY_R_VOICE_ASSIST,
                press = press,
                sourceAction = "leap-wheel",
            ),
            path = "leap-wheel",
        )
        return if (act == WheelProtocol.Act.VOICE_LONG) {
            feed(OemKeyProtocol.Press.LONG)
        } else {
            feed(OemKeyProtocol.Press.CLICK) or feed(OemKeyProtocol.Press.CLICK)
        }
    }

    /** 自测：往总机里灌一条假的按键（设置页三个 chip）。 */
    fun selfTest(context: Context, act: WheelProtocol.Act): String {
        val app = context.applicationContext ?: context
        val prefs = Prefs(app)
        if (!prefs.leapWheelOn) return "接管未开启"
        install(app)
        if (act == WheelProtocol.Act.VOICE_LONG || act == WheelProtocol.Act.VOICE_DOUBLE) {
            val handled = dispatchVoiceKey(app, prefs, act)
            return WheelProtocol.nameOf(act) + (if (handled) " · 已接管" else " · 放行")
        }
        val r = WheelDeliver.deliver(app, act, prefs.leapWheelMode, WheelDeliver.bypassSet(prefs))
        return WheelProtocol.nameOf(act) + " · " + r.path + if (r.target.isNotEmpty()) " · " + r.target else ""
    }

    /**
     * 自测：模拟**双击**（第三百三十二轮）。
     *
     * 连灌两次「按了一下」，间隔取窗口的一半 —— 走的是和实车完全相同的判定链，
     * 所以这一下能通，实车按两下就应该能通。
     */
    fun selfTestDouble(context: Context, slot: KeyActionResolver.LeapSlot): String {
        val app = context.applicationContext ?: context
        val prefs = Prefs(app)
        if (!prefs.leapWheelOn) return "先开「接管原车媒体键」"
        val action = KeyActionResolver.leapDouble(prefs, slot)
        if (action.isNone) return slot.label + " · 未配置动作"
        install(app)
        val act = when (slot) {
            KeyActionResolver.LeapSlot.DBL_PREV -> WheelProtocol.Act.PREV
            KeyActionResolver.LeapSlot.DBL_NEXT -> WheelProtocol.Act.NEXT
            KeyActionResolver.LeapSlot.DBL_TOGGLE -> WheelProtocol.Act.TOGGLE
            KeyActionResolver.LeapSlot.DBL_CUSTOM -> WheelProtocol.Act.CUSTOM
        }
        machines[act]?.reset()
        cancelHeldSingle(act)
        val now = SystemClock.uptimeMillis()
        val raw = when (act) {
            WheelProtocol.Act.PREV -> WheelProtocol.V_PREV
            WheelProtocol.Act.NEXT -> WheelProtocol.V_NEXT
            WheelProtocol.Act.TOGGLE -> WheelProtocol.V_TOGGLE
            else -> prefs.leapCustomValue
        }
        handleAct(app, prefs, act, raw, now, selfTest = true)
        handleAct(app, prefs, act, raw, now + LeapKeyGesture.MIN_DOUBLE_GAP_MS + 40, selfTest = true)
        machines[act]?.reset()
        return slot.label + " · 已模拟双击"
    }

    /** 读一个 extras（int / long / string 都认）。 */
    private fun intOf(raw: Any?): Int = when (raw) {
        null -> -1
        is Int -> raw
        is Long -> raw.toInt()
        is Float -> raw.toInt()
        is Double -> raw.toInt()
        is String -> raw.trim().toIntOrNull() ?: -1
        is Boolean -> if (raw) 1 else 0
        else -> -1
    }
}
