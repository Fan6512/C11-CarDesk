package com.cardesk.launcher.vehicle.leap

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.CarProperties
import com.cardesk.launcher.vehicle.VehicleIds
import kotlin.math.roundToInt

/**
 * 零跑车控**命令集**（2.0.23 重写）。
 *
 * ## 与 2.0.22 的区别
 *
 * 上一版把温度 / 风量 / 内循环 / 座椅 / 氛围灯都写成 `Settings.Global` 直写，
 * 那条路要 `WRITE_SECURE_SETTINGS`，普通 App 写不进去 —— 这就是「很多点了没反应」
 * 的根因。这一版按车友全功能桌面（`com.car.leaptool`）的实现，全部改走
 * [SpeechCtl] 的三条免权限通道：
 *
 * - **type/state 广播**：灯光、场景、驾驶模式、车窗锁、后视镜折叠、雨刷维护、
 *   行人警示、座椅设置页、空调开关；
 * - **语义 JSON**：空调、主副驾温度、座椅加热/通风、后窗除霜、后视镜加热、
 *   儿童锁、后备箱；
 * - **Kanzi 服务**：主驾温度直发（`MainTemp`，℃×2）。
 *
 * 只有车机确实**没有**其它通道的项（前除霜、风量、内循环、氛围灯、音量）才保留
 * 设置键写入，并且在写不进去时**如实返回 false**（界面会回滚 + 提示）。
 */
object LeapActuator {

    /**
     * 我们自己顶出原车面板后的**让位时长**。
     *
     * 比 [OemPanelGuard] 的默认 15s 长：面板是有开合动画的，而且用户点开之后
     * 往往要摸一阵（调温度 / 开关座椅），15s 一到悬浮地图就压回去，
     * 表现就是「面板刚出来又被盖」。
     */
    private const val PANEL_HOLD_MS = 25_000L

    /** 最近一次「顶出原车面板」的分步结果（诊断页一行，实车排障用）。 */
    @Volatile
    var lastPanelOpen: String = "未尝试"
        private set

    // ------------------------------------------------------------------ 空调

    /**
     * 「有状态键的开关」统一打法（2.0.25）。
     *
     * ## 为什么要多写一次状态键
     *
     * 车机把这些开关的**真值**放在 `Settings.Global.strCar*` 里（车友那版
     * `g4/l` 的构造参数就带着状态键和「算开」的取值集合，写完再回读校验）。
     * 我们只发广播不写键，就会出现「广播发了、键没变」——`CarCtlRunner` 的
     * 回读校验随即判失败，用户看到的就是「没有生效」。
     *
     * 现在：**先写键**（直写被拒就走 shell `settings put`，uid=2000 有权限），
     * 再发广播让车机界面立刻跟着动。两者任一成功即认为生效。
     */
    private fun toggleWithKey(key: String, on: Boolean, broadcast: () -> Boolean): Boolean {
        val wrote = writeSettingVerified(key, if (on) 1 else 0)
        if (wrote == WriteOutcome.DENIED || wrote == WriteOutcome.UNCONFIRMED) return false
        // Preserve the existing explicit paired signal only after verified setting readback
        // or when the setting was definitely not dispatched. Not an automatic retry.
        return broadcast() || wrote.accepted
    }

    /** At most one write, followed by read-only bounded verification. No re-dispatch on stale readback. */
    private fun writeSettingVerified(key: String, value: Int): WriteOutcome {
        if (LeapIo.readGlobalInt(key) == value) return WriteOutcome.ACCEPTED
        val result = LeapIo.putGlobalOutcome(key, value)
        if (!result.accepted) return result
        for (i in 0..2) {
            if (i > 0) runCatching { Thread.sleep(150L * i) }
            if (LeapIo.readGlobalInt(key) == value) return WriteOutcome.ACCEPTED
        }
        return WriteOutcome.UNCONFIRMED
    }

    /**
     * 空调开关（Dock 电源键）。
     *
     * ## 2.0.67 修复「按了永远没用」
     *
     * 旧实现顺序是：① SOME/IP 1402（[SomeIpCtl.publish] 走底座时恒返回 false）
     * → ② `tocarcontrol type=air state=1/0`（**不是官方通道**，车机不认，但
     * `SpeechCtl.car().delivered` 只要广播发出去就是 true）→ 于是**永远卡在 ②**，
     * 真正验证过的官方语义（`{focus: airControl, semantic: {operation:
     * OPEN/CLOSE}}`，无 name）根本没机会发。
     *
     * 现在三条都用上（全是绝对设值，重复发不会翻转）：
     * - ① SOME/IP `1402 MMI_HVACONOFFREQ`：`2` 开 / `1` 关（语音助手 2.48 全表 ✅）；
     * - ② 官方语义：`OPEN` / `CLOSE`，**不带 name**（全表 ✅）；
     * - ③ 设置键 `strCarAirSwitch` 0/1（车友 `c11cartool` 实测直控通道）。
     */
    fun acPower(on: Boolean): Boolean {
        val sip = SomeIpCtl.acPower(on)
        if (!sip.canFallback) return sip.accepted
        val key = writeSettingVerified(LeapSpec.AC_SWITCH, if (on) 1 else 0)
        if (key == WriteOutcome.UNCONFIRMED || key == WriteOutcome.DENIED) return false
        val sem = SpeechCtl.semantic(
            name = "",
            operation = if (on) LeapSpec.OP_OPEN else LeapSpec.OP_CLOSE,
            focus = LeapSpec.FOCUS_AIR,
        )
        Logx.i(
            LogTags.HVAC, "零跑空调开关下发",
            "on" to on, "sip" to sip.name, "key" to key, "sem" to sem.outcome.name,
        )
        return if (sem.canFallback) key.accepted else sem.delivered
    }

    /**
     * 空调 AUTO 模式（Dock 电源联动 / AUTO 键）。
     *
     * - ① SOME/IP `1404 MMI_HVACMODE`：`1` 自动（全表 ❓ 未验证；底座在线才可能通）；
     * - ② 官方语义：`{focus: airControl, service: AIR_CONTROL, semantic: {operation: SET, mode: 自动}}`；
     * - ③ 设置键 `strCarAirStatus`：0 自动 / 1 制冷（车友实测映射，退出自动时回制冷）。
     *
     * 第三百二十一轮修：
     * - 语义通道补回 `service` + 正确 action/package（见 [SpeechCtl.semantic]）——
     *   这是 v2.0.77 之前 AUTO 语义一直没被车机接受、电源开了不联动 AUTO 的主因；
     * - `strCarAirStatus` 写 0 前先回读：如果本来就是 0（开机默认 / 上一次写剩下），
     *   再写 0 不会产生值变化，车机观察者收不到通知 → 先做一次 `1→0` 边沿（各 ~160ms）；
     * - 开机级联时前面刚下过 POWER / 风量，这里先让 180ms 给车机完成上电再切模式。
     */
    fun autoMode(on: Boolean): Boolean {
        if (on) runCatching { Thread.sleep(180) }
        val sip = SomeIpCtl.autoMode(on)
        if (!sip.canFallback) return sip.accepted
        val target = if (on) 0 else 1
        val before = runCatching { LeapIo.readGlobalInt(LeapSpec.AC_STATUS) }.getOrNull()
        var pulsed = false
        if (on && before == target) {
            // 键值已经是「自动」：做一次 1 → 0 的边沿，确保车机收到变化通知。
            val reset = writeSettingVerified(LeapSpec.AC_STATUS, 1)
            if (!reset.accepted) return false
            if (reset.accepted) {
                runCatching { Thread.sleep(160) }
                pulsed = true
            }
        }
        val key = writeSettingVerified(LeapSpec.AC_STATUS, target)
        if (key == WriteOutcome.UNCONFIRMED || key == WriteOutcome.DENIED) return false
        val after = runCatching { LeapIo.readGlobalInt(LeapSpec.AC_STATUS) }.getOrNull()
        val sem = if (on) {
            SpeechCtl.semantic(
                name = "",
                operation = LeapSpec.OP_SET,
                focus = LeapSpec.FOCUS_AIR,
                semanticExtra = mapOf("mode" to "自动"),
            )
        } else null
        Logx.i(
            LogTags.HVAC, "零跑 AUTO 下发",
            "on" to on, "sip" to sip.name, "key" to key, "sem" to sem?.outcome?.name,
            "before" to before, "pulse" to pulsed, "after" to after,
        )
        return if (sem == null || sem.canFallback) key.accepted else sem.delivered
    }

    /**
     * AC 制冷 / 压缩机开关（`1400 MMI_HVACACREQ`，`2` 开 / `1` 关）。
     *
     * 零跑车机的「空调开关」与「AC 制冷」是两个独立信号：总开关走 [acPower]，
     * 这个只切压缩机。原车面板上的 A/C 键就是它。
     */
    fun acCompressor(on: Boolean): Boolean {
        // ① SOME/IP 1400（本地反射不通时 SomeIpCtl 会自动走底座快通道 + native 兜底）
        val route = SomeIpCtl.acCompressor(on)
        if (!route.canFallback) return route.accepted
        // ② 官方的语义通道（commands.json：ac_compressor_on =
        //    {focus: airControl, semantic: {operation: SET, mode: 制冷}}，原样无 name）。
        //    关闭方向全表没有语义条目，只能靠 SOME/IP 1400=1。
        if (on) {
            val sent = SpeechCtl.semantic(
                name = "",
                operation = LeapSpec.OP_SET,
                focus = LeapSpec.FOCUS_AIR,
                semanticExtra = mapOf("mode" to "制冷"),
            ).delivered
            if (sent) {
                Logx.i(LogTags.HVAC, "AC 制冷语义下发（mode=制冷）")
                return true
            }
        }
        Logx.w(LogTags.HVAC, "AC 制冷下发失败（SOME/IP 与语义通道都不可用）", "on" to on)
        return false
    }

    /** 最大制冷：先 SOME/IP `1401 = 2`，再广播 `HVACACMAXREQ`（2.0.60 起不再只押广播）。 */
    fun acMax(on: Boolean): Boolean {
        if (on) {
            val route = SomeIpCtl.acMax()
            if (!route.canFallback) return route.accepted
        }
        return SpeechCtl.send(LeapSpec.ACT_AIR, LeapSpec.EXTRA_AC_MAX, if (on) 1 else 0).delivered
    }

    /**
     * 温度（℃）。
     *
     * 车机温度是 0.5℃ 编码。主驾优先走 Kanzi 服务（最直接），失败退语义；
     * 副驾只有语义通道（Kanzi 那个 `MainTemp` 不分左右）。
     */
    fun setTempC(passenger: Boolean, celsius: Float): Boolean {
        val c = celsius.roundToInt().coerceIn(16, 32)
        // ① SOME/IP 1409 / 1410，值 = ℃×2（全表 verified，主副驾都通）。
        val route = SomeIpCtl.temp(passenger, c)
        if (!route.canFallback) return route.accepted
        val semantic = {
            SpeechCtl.semantic(
                if (passenger) LeapSpec.NAME_TEMP_PASSENGER else LeapSpec.NAME_TEMP_DRIVER,
                LeapSpec.OP_SET,
                LeapSpec.FOCUS_AIR,
                mapOf(
                    "temperature" to c.toString(),
                    "direction" to if (passenger) "副驾" else "主驾",
                ),
            ).delivered
        }
        if (passenger) return semantic()
        val service = SpeechCtl.mainTemp(c)
        if (!service.canFallback) return service.delivered
        return semantic()
    }

    /**
     * 风量（0..7；1..7 是有效档，0 = 关）。
     *
     * ① SOME/IP `1407 MMI_HVACSETFLFAN`，值就是档位（全表 verified）；
     * ② 0 档没有对应值，退设置键 `strCarAirWind`（车机自己读这个键）；
     * ③ SOME/IP 不可用时同样退设置键。
     */
    fun setFan(level: Int): Boolean {
        val v = level.coerceIn(0, 7)
        if (v in 1..7) {
            val route = SomeIpCtl.fan(v)
            if (!route.canFallback) return route.accepted
        }
        return LeapIo.putGlobal(LeapSpec.AC_FAN, v)
    }

    /**
     * 内外循环：① SOME/IP `1403`（`1` 内 / `2` 外）；② 设置键 `strCarAirInner`。
     *
     * 注意值域不是 1/0 —— 全表里外循环是 **2**，按 1/0 发会被当成「内循环」。
     */
    fun setInnerLoop(on: Boolean): Boolean {
        val route = SomeIpCtl.circulation(on)
        if (!route.canFallback) return route.accepted
        return LeapIo.putGlobal(LeapSpec.AC_INNER, if (on) 1 else 0)
    }

    /**
     * 前 / 后除霜。
     *
     * ① SOME/IP `1412`（前）/ `1413`（后），`2` 开 / `1` 关 —— 全表 verified；
     * ② 前除霜退设置键 `strCarFrontDefrost`；后除霜退语义「后窗除霜」。
     */
    fun setDefrost(front: Boolean, on: Boolean): Boolean {
        val route = SomeIpCtl.defrost(front, on)
        if (!route.canFallback) return route.accepted
        return if (front) {
            LeapIo.putGlobal(LeapSpec.FRONT_DEFROST, if (on) 1 else 0)
        } else {
            toggleWithKey(LeapSpec.ST_REAR_DEFROST, on) {
                // focus 必须是 **carControl**：车友那版只有「温度 / 空调开关」走 airControl，
                // 后窗除霜属于车身功能（`s5/p;->c` 只把 temperature 与 hvac.power 判成 airControl）。
                SpeechCtl.semantic(
                    LeapSpec.NAME_REAR_DEFROST,
                    if (on) LeapSpec.OP_OPEN else LeapSpec.OP_CLOSE,
                    LeapSpec.FOCUS_CAR,
                ).delivered
            }
        }
    }

    /**
     * 空调面板：**Kanzi 车控服务**才是真正的入口（2.0.62）。
     *
     * ## 2.0.61 及以前为什么「反复点都不出来、偶尔一闪而过」
     *
     * 老实现只写 `Settings.Global.strCar100006`（0 → 150ms → 1），以为那是
     * 「打开空调界面」的命令位。翻车机自己的日志才发现这条链是分开的：
     *
     * ```
     * LPSysUI.Utils      getCarControlIntent type=AirTemp state=1
     * E/C11CarControl    recv systemUIControl : AirTemp 1
     * C11CarControl202008.startAirConditioner:4432  →  startForegroundService
     * ```
     *
     * - 面板本体是 **Kanzi 那个 Service** 在 `$2.handleMessage` 里
     *   `startForegroundService` 拉起来的，靠 `type=AirTemp`；
     * - `strCar100006` 只是 **LPSysUI 自己那份 dock 空调页**的显示状态位。
     *
     * 所以我们写键 = 只让原车 dock 上的小空调页翻了一下（「一闪而过」），
     * 真正的悬浮面板从来没被拉起过（「不出现」）。
     *
     * ## 现在的顺序
     *
     * 1. 先把状态键做一次边沿（车机也有读这个键的界面元素，顺手同步）；
     * 2. **再** `startService type=AirTemp state=1` —— 必须放最后：
     *    反过来的话前面那次「归零」会把刚弹出的面板又关掉；
     * 3. 广播 `toairconditioner` 兜底（LPSysUI 用的同一条载荷）。
     *
     * `strCar100006` 读回不是 0 时才写 0：车机把面板关掉时本来就会归零，
     * 无脑写 0 只会在「面板刚被顶起来」的那一瞬间把它按回去。
     */
    fun openAcPage(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val gap = now - lastPanelAt
        if (gap in 0 until PANEL_DEBOUNCE_MS) {
            Logx.i(LogTags.HVAC, "空调面板重复点击已忽略", "gap" to gap)
            return true
        }
        lastPanelAt = now
        OemPanelGuard.notePanelRequest(PANEL_HOLD_MS)

        // 2.0.63：**只发一条**。2.0.62 是「状态键 + 服务 + 两条广播」四路齐发 ——
        // 车机那边收到多次 AirTemp，面板刚开又被按回去，用户看到的就是
        // 「打开就自动关闭，像点了一下变双击」。服务这条路 2.0.62 已被证实能把面板顶出来
        // （`打开原车空调面板 svc=true`），成功就不再叠加任何别的通道。
        val svc = SpeechCtl.kanziService(LeapSpec.TYPE_AIR_PAGE, "1")
        if (svc.delivered) {
            lastPanelOpen = "空调面板 服务=✓（单通道）"
            Logx.event(LogTags.HVAC, "打开原车空调面板", "svc" to true, "fallback" to "none")
            return true
        }
        if (!svc.canFallback) {
            lastPanelOpen = "服务投递未确认或拒绝"
            return false
        }
        // 服务不通才退广播，最后才碰状态键（都是兜底，不再并行）。
        val bcCar = SpeechCtl.carText(LeapSpec.TYPE_AIR_PAGE, "1")
        if (bcCar.delivered) {
            lastPanelOpen = "空调面板 服务=✗ 广播=✓"
            Logx.event(LogTags.HVAC, "打开原车空调面板", "svc" to false, "bcCar" to true)
            return true
        }
        if (!bcCar.canFallback) {
            lastPanelOpen = "广播投递未确认或拒绝"
            return false
        }
        val key = edgePanelKey()
        lastPanelOpen = "空调面板 服务=✗ 广播=✗ 键=" + ok(key)
        Logx.event(LogTags.HVAC, "打开原车空调面板", "svc" to false, "bcCar" to false, "key" to key)
        return key
    }

    /**
     * 座椅设置页（2.0.63 同 [openAcPage] 改为**单通道 + 去抖**）。
     *
     * 广播 `SEAT_SETTINGS_PAGE` 是车友那版的写法，实车只在部分版本有效；
     * 车机日志里座椅面板同样是 Kanzi 服务的 `recv systemUIControl : AirSeat 1`，
     * 所以主通道是 `startService type=AirSeat`，服务不通才退广播。
     */
    fun openSeatPage(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val gap = now - lastPanelAt
        if (gap in 0 until PANEL_DEBOUNCE_MS) {
            Logx.i(LogTags.HVAC, "座椅面板重复点击已忽略", "gap" to gap)
            return true
        }
        lastPanelAt = now
        OemPanelGuard.notePanelRequest(PANEL_HOLD_MS)
        val svc = SpeechCtl.kanziService(LeapSpec.TYPE_SEAT_PAGE, "1")
        if (svc.delivered) {
            lastPanelOpen = "座椅面板 服务=✓（单通道）"
            Logx.event(LogTags.HVAC, "打开原车座椅面板", "svc" to true, "fallback" to "none")
            return true
        }
        if (!svc.canFallback) {
            lastPanelOpen = "服务投递未确认或拒绝"
            return false
        }
        val first = SpeechCtl.carText(LeapSpec.TYPE_SEAT_PAGE, "1")
        val bc = if (first.canFallback) SpeechCtl.car(LeapSpec.EXTRA_SEAT_PAGE, 1).delivered
            else first.delivered
        lastPanelOpen = "座椅面板 服务=✗ 广播=" + ok(bc)
        Logx.event(LogTags.HVAC, "打开原车座椅面板", "svc" to false, "bc" to bc)
        return bc
    }

    /** 同一面板的重复点击去抖（Dock 两个窗口 / 触摸重复用都会一秒钟内来两次）。 */
    private const val PANEL_DEBOUNCE_MS = 700L

    @Volatile
    private var lastPanelAt = 0L

    private fun ok(v: Boolean): String = if (v) "✓" else "✗"

    /**
     * 空调面板状态键的**边沿**（车机自己在关闭面板时会把键归零，所以通常只写一次 1）。
     *
     * ## 为什么不无脑「先写 0 再写 1」
     *
     * 2.0.61 就是那么写的：面板已经开着（键 = 1）时再点一次，先写 0 等于**把面板关掉**，
     * 150ms 后写 1 想再打开 —— 只要 LPSysUI 的 `ContentObserver` 把两次通知合并成一次，
     * 它就只看到最后那个 1，等于「没有变化」，面板就停在关闭状态。
     * 用户看到的就是「一闪而过」。
     *
     * 现在：键已经是非 0 就**不碰它**（面板本来就在，或者残留值），
     * 顶面板这件事交给 [openAcPage] 里的 Kanzi 服务。
     */
    private fun edgePanelKey(): Boolean {
        if (LeapIo.readGlobalInt(LeapSpec.HVAC_PANEL) != 0) return true
        return LeapIo.putGlobal(LeapSpec.HVAC_PANEL, 1)
    }

    // ------------------------------------------------------------------ 座椅

    /** 已确认可用的座椅键（进程内缓存，换键名要重新探测）。 */
    private val seatKeyCache = HashMap<String, String>()

    /**
     * 座椅键候选（按优先级）。
     *
     * 这两组全局键在文档里没有，只能从车机自己的日志里**反推**：
     * `LPSysUI.BaseSettingsObserver` 在开机时会挂这几个键的监听，说明它们就是
     * 座椅面板真正在读写的键。
     *
     * ## 第三百五十六轮：编号的**配对规则**（实车纠正）
     *
     * 2.0.32 按「1505/1506 = 加热 主/副、1517/1518 = 通风 主/副」排的，
     * 用户实测**主驾通风与副驾加热互换了** —— 说明真实分组是按**座位**成对的：
     *
     * ```
     *   1505 / 1506  →  主驾：加热 / 通风
     *   1517 / 1518  →  副驾：加热 / 通风
     * ```
     *
     * 也就是每组相邻两个编号是同一张座椅的两种功能，和 `strCarSeat` 前缀无关
     * （前缀只加在**奇数**那一号上：1505、1517 带，1506、1518 不带）。
     * 这一条与「主驾加热、副驾通风本来就对」的实测同时成立，交叉验证自洽。
     *
     * 旧的 `strCar1216/1217` 兜底**已去掉**：它们没标定过，猜错一次就是
     * 把档位写到另一张座椅上 —— 而那正是这次要修的病。宁可退回开/关语义通道。
     */
    private fun seatCandidates(driver: Boolean, heat: Boolean): List<String> = when {
        heat && driver -> listOf(LeapSpec.SEAT_HEAT_DRIVER)
        heat -> listOf(LeapSpec.SEAT_HEAT_PASSENGER)
        driver -> listOf(LeapSpec.SEAT_VENT_DRIVER)
        else -> listOf(LeapSpec.SEAT_VENT_PASSENGER)
    }

    /**
     * 座椅加热 / 通风（**档位 0..3，0 = 关**）。
     *
     * ## 第三百五十五轮：回到 2.0.18 的「档位键」通道
     *
     * 用户实车反馈：2.0.18 的座椅**三档都能控、车机自己的空调页同步跟着变**；
     * 2.0.23 ~ 2.0.28 这几版反而只剩开/关、还经常没反应。
     *
     * 2.0.18 走的是 `Settings.Global` 的 `strCarSeat*` 键（写 0/1/2/3）——
     * **车机自己是这些键的读者**，所以档位和车机界面天然同步；而且这是唯一
     * 能表达档位的通道（语音语义 / SOME/IP 只有开与关）。
     *
     * 2.0.23 把它换掉的理由是「普通 App 写 Settings.Global 没有权限」——
     * 那条判断在当时成立，但 2.0.25/2.0.28 已经把 `WRITE_SECURE_SETTINGS`
     * 补进清单、并用 shell 身份 `pm grant` 过了，所以这条路**现在又能用了**。
     *
     * 下发顺序：
     * 1. `strCarSeat*` 档位键（首选；写成功且回读到同值才算通）；
     * 2. 档位键全写不进去 → 退回 SOME/IP + 语音语义的开/关（至少能开能关）。
     */
    fun setSeat(driver: Boolean, heat: Boolean, level: Int): Boolean {
        val v = level.coerceIn(0, 3)
        val tag = (if (driver) "d" else "p") + (if (heat) "h" else "v")

        // ① 档位通道（2.0.18 原路）。
        val cached = seatKeyCache[tag]
        val cachedResult = if (cached == null) WriteOutcome.NOT_DISPATCHED else LeapIo.putGlobalOutcome(cached, v)
        if (!cachedResult.canFallback && !cachedResult.accepted) return false
        if (cached != null && cachedResult.accepted) {
            Logx.i(
                LogTags.HVAC, "座椅档位下发（已标定键）",
                "key" to cached, "driver" to driver, "heat" to heat, "level" to v,
            )
            return true
        }
        var lastKey: String? = null
        for (key in seatCandidates(driver, heat)) {
            val result = LeapIo.putGlobalOutcome(key, v)
            if (!result.canFallback && !result.accepted) return false
            if (!result.accepted) continue
            lastKey = key
            // 写成功 ≠ 车机收到：必须回读到同值才认这条键
            if (LeapIo.readGlobalInt(key) == v) {
                seatKeyCache[tag] = key
                Logx.i(
                    LogTags.HVAC, "座椅档位下发（探测成功）",
                    "key" to key, "driver" to driver, "heat" to heat, "level" to v,
                )
                return true
            }
        }

        // ② 档位键这条路走不通（没权限 / 键名不认）→ 退回开/关双通道。
        val on = v > 0
        val name = when {
            heat && driver -> LeapSpec.NAME_SEAT_HEAT_DRIVER
            heat -> LeapSpec.NAME_SEAT_HEAT_PASSENGER
            driver -> LeapSpec.NAME_SEAT_VENT_DRIVER
            else -> LeapSpec.NAME_SEAT_VENT_PASSENGER
        }
        // 2.0.60（按语音助手 2.48 全表）：1505/1506 = 主驾加热/通风、
        // 1517/1518 = 副驾加热/通风，四条都在 addEvent 白名单里，**按座位精确发**。
        // 2.0.32 那句「副驾也发会把主驾一起打开」是当时的猜测，全表已经把它否掉。
        val bus = if (heat) SomeIpCtl.seatHeat(on, driver) else SomeIpCtl.seatVent(on, driver)
        if (!bus.canFallback) return bus.accepted
        val sem = SpeechCtl.semantic(
            name = name,
            operation = if (on) LeapSpec.OP_OPEN else LeapSpec.OP_CLOSE,
            focus = LeapSpec.FOCUS_CAR,
            semanticExtra = mapOf("mode" to if (heat) "座椅加热" else "座椅通风"),
        ).delivered
        val ok = bus.accepted || sem
        Logx.w(
            LogTags.HVAC, "座椅档位键写不进去，退回开/关通道",
            "lastKey" to lastKey, "name" to name, "on" to on, "level" to v,
            "bus" to bus.name, "semantic" to sem, "io" to LeapIo.statusLine(),
        )
        return ok
    }

    // ------------------------------------------------------------------ 整车

    /**
     * 驾驶模式：`0` 舒适 / `1` 运动 / `2` 自定义 / `3` 极致 / `4` 经济。
     *
     * 2026-12-14 按全表校正（原来用 0/1/2/4/5，「极致」和「经济」互换、5 没人收）。
     * 两条通道值域相同：
     * ① SOME/IP `1902 MMI_DRIVER_MODE_SET`；
     * ② 广播 `tocarcontrol` + `type=MMI_DRIVER_MODE_SET`（全表标 verified）。
     */
    fun driverMode(mode: Int): Boolean {
        if (!LeapSpec.isDriveMode(mode)) {
            Logx.w(LogTags.SIGNAL, "驾驶模式取值非法（车机无此档），已忽略", "mode" to mode)
            return false
        }
        val route = SomeIpCtl.driveMode(mode)
        if (!route.canFallback) return route.accepted
        return SpeechCtl.car(LeapSpec.EXTRA_DRIVER_MODE, mode).delivered
    }

    // ------------------------------------------------------------------ 能量模式 / 强制保电（增程）

    /**
     * 切能量模式（增程专属）：[LeapSpec.POWER_MODE_EV_EXTREME] /
     * [LeapSpec.POWER_MODE_FUEL] / [LeapSpec.POWER_MODE_EV]。
     *
     * `tocarcontrol` + `type=POWER_MODE`，与驾驶模式同一条免权限通道。
     */
    fun energyMode(mode: Int): Boolean {
        if (mode != LeapSpec.POWER_MODE_EV_EXTREME &&
            mode != LeapSpec.POWER_MODE_FUEL &&
            mode != LeapSpec.POWER_MODE_EV
        ) {
            Logx.w(LogTags.SIGNAL, "能量模式取值非法，已忽略", "mode" to mode)
            return false
        }
        val appCtx = LeapIo.appContext() ?: com.cardesk.launcher.vehicle.VehicleController.appContext()
        if (appCtx == null) {
            // 拿不到 Context 无法校验动力类型门控：按安全模式保守拒绝，绝不绕过门控直接下发。
            Logx.w(LogTags.SIGNAL, "车控上下文未初始化，无法校验动力类型门控，已拒绝下发能量模式", "mode" to mode)
            return false
        }
        if (!com.cardesk.launcher.vehicle.powertrain.PowertrainService.capabilities(appCtx).allowEnergyModeWrite) {
            Logx.w(
                LogTags.SIGNAL, "当前动力类型禁止下发增程能量模式",
                "mode" to mode,
                "pt" to com.cardesk.launcher.vehicle.powertrain.PowertrainService.current(appCtx).type.name,
            )
            return false
        }
        val ok = SpeechCtl.car(LeapSpec.EXTRA_POWER_MODE, mode).delivered
        Logx.i(LogTags.SIGNAL, "能量模式下发", "mode" to mode, "ok" to ok)
        return ok
    }

    /**
     * 强制保电开 / 关。
     *
     * ## 为什么开之前要先切「燃油优先」
     *
     * 车机对强制保电有硬校验：**只有燃油优先模式下才允许打开**，
     * 其它模式下开关是灰的（车友那版的前置检查原话就是
     * 「强制保电仅能在燃油优先模式下开启」）。
     * 所以这里把「切燃油优先 → 开强制保电」做成一次动作，
     * 而不是让用户在自动任务里配两条 —— 少一条就一定不生效。
     *
     * 关的时候只发关闭，**不动能量模式**：用户可能就是想继续燃油优先跑。
     */
    fun forceCharge(on: Boolean): Boolean {
        if (on) {
            val appCtx = LeapIo.appContext() ?: com.cardesk.launcher.vehicle.VehicleController.appContext()
            if (appCtx == null) {
                Logx.w(LogTags.SIGNAL, "车控上下文未初始化，无法校验动力类型门控，已拒绝开启强制保电")
                return false
            }
            if (!com.cardesk.launcher.vehicle.powertrain.PowertrainService.capabilities(appCtx).allowForceChargeWrite) {
                Logx.w(
                    LogTags.SIGNAL, "当前动力类型禁止开启强制保电",
                    "pt" to com.cardesk.launcher.vehicle.powertrain.PowertrainService.current(appCtx).type.name,
                )
                return false
            }
            val modeOk = SpeechCtl.car(LeapSpec.EXTRA_POWER_MODE, LeapSpec.POWER_MODE_FUEL).delivered
            // 车机切模式要一点点时间才放开开关，隔 300ms 再发，否则会被判「当前无法开启」。
            // 只在**非主线程**等：自动任务在主线程跑，阻塞 300ms 会掉帧。
            if (!modeOk) {
                Logx.w(LogTags.SIGNAL, "强制保电：前置模式投递未确认，本次停止")
                return false
            } else if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
                runCatching { Thread.sleep(300) }
            }
        }
        val ok = toggleWithKey(LeapSpec.ST_FORCE_CHARGE, on) {
            SpeechCtl.car(LeapSpec.EXTRA_FORCE_CHARGE, if (on) 1 else 0).delivered
        }
        Logx.i(LogTags.SIGNAL, "强制保电下发", "on" to on, "ok" to ok)
        return ok
    }

    /** 场景模式：守护 / 小憩 / 体验 / 露营 / 省电 / 哨兵（state 1 开 / 0 关）。 */
    fun scene(extra: String, on: Boolean): Boolean {
        // 哨兵另有状态键，写一次让回读校验跟得上（其它场景没有可读键）。
        if (extra == LeapSpec.EXTRA_SENTINEL) {
            return toggleWithKey(LeapSpec.ST_SENTINEL, on) {
                SpeechCtl.car(extra, if (on) 1 else 0).delivered
            }
        }
        return SpeechCtl.car(extra, if (on) 1 else 0).delivered
    }

    /** 灯光：type/state 广播。自动大灯与全关是「瞬时」，发 1 即可。 */
    fun light(extra: String, on: Boolean): Boolean = when (extra) {
        LeapSpec.EXTRA_AUTO_LIGHT -> SpeechCtl.car(extra, 1).delivered
        LeapSpec.EXTRA_ALL_LIGHT_OFF -> SpeechCtl.car(extra, 1).delivered
        else -> SpeechCtl.car(extra, if (on) 1 else 0).delivered
    }

    /**
     * 童锁：语义通道（`name=儿童锁`）+ 状态键 `strCarChildLock`。
     */
    fun childLock(on: Boolean): Boolean = toggleWithKey(LeapSpec.ST_CHILD_LOCK, on) {
        SpeechCtl.semantic(
            LeapSpec.NAME_CHILD_LOCK,
            if (on) LeapSpec.OP_OPEN else LeapSpec.OP_CLOSE,
            LeapSpec.FOCUS_CAR,
        ).delivered
    }

    /**
     * 后备箱：① SOME/IP `1209 MMI_TRUNKUNLOCKLOCKCTL`（**2 = 解锁、1 = 锁止**，
     * 不是 1/0，全表 verified）；② 语义通道 `name=后备箱` 兜底（作者真机验证通道：
     * `{focus: carControl, semantic: {name: 后备箱, operation: OPEN/CLOSE, service: CAR_CONTROL}}`）。
     */
    fun trunk(open: Boolean): Boolean {
        val sip = SomeIpCtl.trunk(open)
        if (!sip.canFallback) return sip.accepted
        val sem = SpeechCtl.semantic(
            LeapSpec.NAME_TRUNK,
            if (open) LeapSpec.OP_OPEN else LeapSpec.OP_CLOSE,
            LeapSpec.FOCUS_CAR,
        ).delivered
        Logx.i(LogTags.SIGNAL, "后备箱下发", "open" to open, "sip" to sip.name, "sem" to sem)
        return sem
    }

    /**
     * 车窗锁：状态键 `strCarWindowForbit`（作者 `windowForbitOn/Off` 同款，0 关 1 开）
     * + `WINDOW_LOCK` 广播，最后才退车身属性。
     *
     * 第三百二十一轮：状态键写后做**回读校验重试**（`Settings.Global` 直写落地有延迟，
     * 失败还会自动退 shell `settings put`）；广播只是兜底，成败以键回读为准，
     * 避免 `CarCtlRunner` 500ms 后回读到旧值把按键回滚成「没有生效」。
     */
    fun windowLock(on: Boolean): Boolean {
        val v = if (on) 1 else 0
        val key = writeSettingVerified(LeapSpec.ST_WINDOW_LOCK, v)
        if (key == WriteOutcome.UNCONFIRMED || key == WriteOutcome.DENIED) return false
        val broadcast = SpeechCtl.car(LeapSpec.EXTRA_WINDOW_LOCK, v)
        if (!broadcast.canFallback && !broadcast.delivered) return false
        val bc = broadcast.delivered
        val rb = runCatching { LeapIo.readGlobalInt(LeapSpec.ST_WINDOW_LOCK) }.getOrNull()
        Logx.i(
            LogTags.SIGNAL, "车窗锁下发",
            "on" to on, "key" to key, "bc" to bc, "readback" to rb,
        )
        if (key.accepted || bc) return true
        Logx.w(LogTags.SIGNAL, "车窗锁两条免权限通道都不通，改走车身属性")
        return CarProperties.writeInt(VehicleIds.WINDOW_LOCK, 0, v)
    }

    /** 后视镜折叠（`REARVIEW_MIRROR`，1 折叠 / 0 展开）。 */
    fun mirrorFold(on: Boolean): Boolean =
        SpeechCtl.car(LeapSpec.EXTRA_MIRROR_FOLD, if (on) 1 else 0).delivered

    /** 后视镜加热：语义通道 + 状态键 `strCarMirrorHeart`。 */
    fun mirrorHeat(on: Boolean): Boolean = toggleWithKey(LeapSpec.ST_MIRROR_HEAT, on) {
        SpeechCtl.semantic(
            LeapSpec.NAME_MIRROR_HEAT,
            if (on) LeapSpec.OP_OPEN else LeapSpec.OP_CLOSE,
            LeapSpec.FOCUS_CAR,
        ).delivered
    }

    /**
     * 方向盘加热（2026-12-14）。
     *
     * ① SOME/IP `1214 MMI_STEERINGWHEELHEATCTRL`（1 开 / 0 关，在 addEvent 白名单里，
     *    全表 verified）——直达执行器，最稳；
     * ② 语义通道 `name=方向盘加热` + OPEN / CLOSE（官方语音指令原话）。
     *
     * 车机没有 `strCar*` 状态键可回读，界面亮暗只能以最后发过的值为准。
     */
    fun steerHeat(on: Boolean): Boolean {
        val route = SomeIpCtl.steerHeat(on)
        if (!route.canFallback) return route.accepted
        return SpeechCtl.semantic(
            LeapSpec.NAME_STEER_HEAT,
            if (on) LeapSpec.OP_OPEN else LeapSpec.OP_CLOSE,
            LeapSpec.FOCUS_CAR,
        ).delivered
    }

    /**
     * 座椅按摩（主驾）：`1618` 开 / 关，`1614` 模式 1..6，`1616` 强度 1..3。
     *
     * 全表三条都 verified；这三个事件也都在 addEvent 白名单里。
     */
    fun massage(on: Boolean): Boolean = SomeIpCtl.massage(on).accepted

    fun massageMode(mode: Int): Boolean = SomeIpCtl.massageMode(mode).accepted

    fun massageLevel(level: Int): Boolean = SomeIpCtl.massageLevel(level).accepted

    /**
     * 四扇车窗开度（百分比 0..100）。
     *
     * 车机口径是 **0..10**（10 = 全开），全表 1100~1103 逐窗、1120 四窗同控，
     * 全部 verified。这里按百分比四舍五入成档位，四窗同发 ——
     * 原车「一键开/关窗」就是 1120 一条，逐窗发 4 条只在需要独立开度时才用。
     */
    fun windowPercent(percent: Int): Boolean {
        val pos = SomeIpCtl.positionOf(percent)
        val route = SomeIpCtl.windowAll(pos)
        if (!route.canFallback) return route.accepted
        // 1120 不通时退逐窗（0..3 顺序与车机一致：左前 / 右前 / 左后 / 右后）。
        var any = false
        for (i in 0 until 4) {
            val item = SomeIpCtl.window(i, pos)
            if (item == WriteOutcome.UNCONFIRMED || item == WriteOutcome.DENIED) return false
            if (item.accepted) any = true
        }
        return any
    }

    /** 天窗 / 遮阳帘（百分比 → 0..10）。 */
    fun sunroofPercent(percent: Int): Boolean = SomeIpCtl.sunroof(SomeIpCtl.positionOf(percent)).accepted

    fun rolloPercent(percent: Int): Boolean = SomeIpCtl.rollo(SomeIpCtl.positionOf(percent)).accepted

    /** 雨刷维护（`WIPER_MAINTENANCE`，1 进入 / 0 退出）。 */
    fun wiperMaintenance(on: Boolean): Boolean =
        SpeechCtl.car(LeapSpec.EXTRA_WIPER_MAINTENANCE, if (on) 1 else 0).delivered

    /** 行人警示音（`PEDESTRIANS_ALERT`）。 */
    fun pedestrian(on: Boolean): Boolean =
        SpeechCtl.car(LeapSpec.EXTRA_PEDESTRIAN, if (on) 1 else 0).delivered

    /** 日夜模式：`tosettings` + `mode`，1 白天 / 0 夜间。 */
    fun dayNight(day: Boolean): Boolean =
        SpeechCtl.settings("mode", if (day) 1 else 0).delivered

    /** WiFi / 蓝牙：`tosettings`。 */
    fun wifi(on: Boolean): Boolean = SpeechCtl.settings("wifi", if (on) 1 else 0).delivered
    fun bluetooth(on: Boolean): Boolean = SpeechCtl.settings("bluetooth", if (on) 1 else 0).delivered

    // ------------------------------------------------------------------ 通用

    /**
     * 语义通道的薄封装（保留旧签名，设置页 32 键面板还在用）。
     */
    fun handMessage(focus: String, semantic: Map<String, String>): Boolean {
        val name = semantic["name"] ?: return false
        val op = semantic["operation"] ?: LeapSpec.OP_OPEN
        val extra = semantic.filterKeys { it != "name" && it != "operation" && it != "service" }
        return SpeechCtl.semantic(name, op, focus, extra).delivered
    }

    /** 诊断用：车机上所有 `strCar*` 全局键（找未标定的键名只能靠这份清单，需要 shell）。 */
    fun dumpStrCarKeys(): List<String> {
        if (!LeapShell.available()) return emptyList()
        return LeapShell.run("settings list global | grep -i strCar", 8_000)
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    /** 语音播报总开关 / 三档音量（设置键，需要写权限）。 */
    fun setVolume(which: String, value: Int): Boolean {
        val key = when (which) {
            "call" -> LeapSpec.VOL_CALL
            "navi" -> LeapSpec.VOL_NAVI
            else -> LeapSpec.VOL_MUSIC
        }
        return LeapIo.putGlobal(key, value.coerceIn(0, 100))
    }

    /**
     * 原车氛围灯开关：**只有设置键**（`strCar1800`），没有广播通道。
     *
     * 直写被拒时 [LeapIo.putGlobal] 会走 shell `settings put`。
     */
    fun setAmbient(on: Boolean): Boolean =
        LeapIo.putGlobal(LeapSpec.ST_AMBIENT_ON, if (on) 1 else 0)

    fun setAmbientColor(color: Int): Boolean = LeapIo.putGlobal(LeapSpec.AMBIENT_COLOR, color.coerceIn(0, 16))

    /** 一条命令下发失败时把"走的哪条路"记下来，排障用。 */
    fun logPathOnce() {
        Logx.d(
            LogTags.VEHICLE,
            "零跑通道状态",
            "io" to LeapIo.statusLine(),
            "state" to LeapStates.statusLine(),
        )
    }
}
