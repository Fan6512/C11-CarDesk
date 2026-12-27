package com.cardesk.launcher.vehicle.leap

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.lang.reflect.Method

/**
 * SOME/IP 车控直发 —— 反射调用车机自带的 `VSomeipPubNative`。
 *
 * ## 为什么会有这条路
 *
 * 这台车（零跑 C11 / SA8155）的车控除了「广播 + Settings」之外，还有一条
 * **直接往总线上发事件**的路：系统自带的 `com.leapmotor.someip.jni.VSomeipPubNative`
 * 把事件按服务号发出去，车上的执行器直接收。
 *
 * 我们的 App 没有平台签名，广播会被 receiver 的签名级权限静默丢掉（2.0.25 的
 * 全部麻烦都出在这），Settings 又要 `WRITE_SECURE_SETTINGS`；而这条路
 * **普通应用也能调**（`untrusted_app` 能加载 `libsomeip.leapmotor.so`）。
 *
 * ## 依据
 *
 * 参数（appName / serviceId / instanceId / groupId / 事件表 / 双发）逐项自
 * 开源项目 `Mariobolo/C11CarTool` 的 `SomeIpDirectControl.java`（v0.3.41），
 * 它自己注明这些 ID 来自车友 carvoice 的逆向报告。
 *
 * ## 两个必须照抄的细节
 *
 * 1. **双发**：每次先发真实值，再发一帧 `"#"` 哨兵。少发哨兵车机可能只改显示不执行。
 * 2. **事件表**：`addEvent` 只登记表里那 64 个；表外的事件发了也没人收。
 *
 * ## 现状
 *
 * 只映射了三个**语义明确**的事件（1505 座椅加热 / 1506 座椅通风 / 1703 能量回收）；
 * 其余事件连车友自己都没标定，不臆测。
 */
object SomeIpCtl {

    private const val CLASS_PUB = "com.leapmotor.someip.jni.VSomeipPubNative"
    private const val CLASS_INFO = "com.leapmotor.someip.jni.SomeipInfo"

    private const val APP_NAME = "speech_pub"
    private const val SERVICE_ID = 36899
    private const val INSTANCE_ID = 36900
    private const val GROUP_ID = 36870

    /** 车友 carvoice 的 64 个事件 ID（原样保留；未标定的不发）。 */
    private val EVENTS = intArrayOf(
        1006, 1002, 1003, 1009, 1010, 1011, 1012, 1100, 1101, 1102,
        1103, 1104, 1105, 1120, 1209, 1400, 1401, 1402, 1403, 1404,
        1405, 1407, 1409, 1410, 1412, 1413, 1415, 1417, 1419, 1420,
        1701, 1902, 1307, 1001, 1506, 1518, 1505, 1517, 1216, 1217,
        1406, 1500, 1501, 1502, 1503, 1512, 1513, 1514, 1515, 91300,
        7001, 1214, 1204, 1205, 1423, 1115, 1112, 1614, 1615, 1616,
        1617, 1618, 1619,
    )

    /** 座椅加热（`1` 开 / `0` 关）。主副驾共用（车友源码如此，未再细分）。 */
    const val EV_SEAT_HEAT = 1505

    /** 座椅通风（`1` 开 / `0` 关）。 */
    const val EV_SEAT_VENT = 1506

    /** 能量回收（`1` 低 / `2` 中 / `3` 高）。 */
    const val EV_ENERGY_RECOVERY = 1703

    /** 每次发布后紧跟的哨兵帧。 */
    private val SENTINEL = "#".toByteArray(Charsets.UTF_8)

    @Volatile
    private var pub: Any? = null

    @Volatile
    private var notifyMethod: Method? = null

    /** 车机有没有这个类、初始化成没成功。 */
    @Volatile
    var available: Boolean = false
        private set

    @Volatile
    var lastError: String = ""
        private set

    @Volatile private var initDenied = false

    /** 失败过一次就不再反复反射（每次都是 ClassNotFound，白费 CPU）。 */
    @Volatile
    private var initTried = false

    /**
     * 初始化（幂等）。失败返回 false 并把原因记在 [lastError]。
     *
     * 调用方不需要在启动时主动调 —— [seat] / [energyRecovery] 会自己触发。
     */
    @Synchronized
    fun init(): Boolean {
        if (available) return true
        if (initTried) return false
        initTried = true
        return try {
            val clsPub = Class.forName(CLASS_PUB)
            val clsInfo = Class.forName(CLASS_INFO)
            val pubObj = clsPub.getDeclaredConstructor().newInstance()
            val info = clsInfo.getDeclaredConstructor().newInstance()

            fun setInt(name: String, v: Int) {
                runCatching {
                    clsInfo.getMethod(name, Int::class.javaPrimitiveType).invoke(info, v)
                }
            }

            clsInfo.getMethod("setAppName", String::class.java).invoke(info, APP_NAME)
            setInt("setServiceId", SERVICE_ID)
            setInt("setInstanceId", INSTANCE_ID)
            // reliability=1（车友设置的口径；没有这个方法就算了）
            setInt("setReliability", 1)

            clsPub.getMethod("init", clsInfo).invoke(pubObj, info)
            clsPub.getMethod("addGroup", Int::class.javaPrimitiveType).invoke(pubObj, GROUP_ID)
            val addEvent = clsPub.getMethod("addEvent", Int::class.javaPrimitiveType)
            for (e in EVENTS) addEvent.invoke(pubObj, e)
            clsPub.getMethod("start").invoke(pubObj)

            notifyMethod = clsPub.getMethod(
                "notify", Int::class.javaPrimitiveType, ByteArray::class.java,
            )
            pub = pubObj
            available = true
            initDenied = false
            lastError = ""
            Logx.i(LogTags.VEHICLE, "SOME/IP 直发已就绪", "events" to EVENTS.size)
            true
        } catch (t: Throwable) {
            available = false
            initDenied = t is SecurityException || t.cause is SecurityException
            lastError = if (initDenied) "通道授权被拒绝" else t.javaClass.simpleName
            Logx.i(LogTags.VEHICLE, "SOME/IP 不可用（自动降级到广播）", "why" to lastError)
            false
        }
    }

    /** Select one existing route. A possible dispatch or permission rejection is terminal. */
    internal fun publish(eventId: Int, value: String): WriteOutcome {
        if (init()) {
            val p = pub
            val m = notifyMethod
            if (p != null && m != null) {
                return try {
                    val payload = value.toByteArray(Charsets.UTF_8)
                    m.invoke(p, eventId, payload)
                    m.invoke(p, eventId, SENTINEL)
                    WriteOutcome.ACCEPTED
                } catch (t: Throwable) {
                    val denied = t is SecurityException || t.cause is SecurityException
                    lastError = if (denied) "通道授权被拒绝" else "发布结果未确认"
                    Logx.w(LogTags.VEHICLE, "SOME/IP 发布未确认", "reason" to lastError)
                    if (denied) WriteOutcome.DENIED else WriteOutcome.UNCONFIRMED
                }
            }
            return WriteOutcome.UNCONFIRMED
        }
        if (initDenied) return WriteOutcome.DENIED
        return if (eventId in BRIDGE_SAFE_EVENTS) PrivilegeBridge.someIpPublishQuick(eventId, value)
            else WriteOutcome.NOT_DISPATCHED
    }

    // Existing allowlist only: no new operations or values.
    private val BRIDGE_SAFE_EVENTS: Set<Int> = setOf(
        LeapSpec.EV_TEMP_DRIVER, LeapSpec.EV_TEMP_PASSENGER,
        LeapSpec.EV_FAN, LeapSpec.EV_CIRCULATION,
        LeapSpec.EV_MASSAGE_MODE, LeapSpec.EV_MASSAGE_LEVEL,
        LeapSpec.EV_DRIVE_MODE, LeapSpec.EV_VOLUME,
        LeapSpec.EV_SUNROOF, LeapSpec.EV_ROLLO, LeapSpec.EV_WINDOW_ALL,
        LeapSpec.EV_AC, LeapSpec.EV_AC_POWER, LeapSpec.EV_AC_MAX,
        LeapSpec.EV_AC_AUTO,
        // 第三百二十一轮：后备箱 1209（2 开 / 1 关，绝对设值，重复发不会翻转）
        LeapSpec.EV_TRUNK,
    ) + LeapSpec.EV_WINDOWS.toSet()

    /** 座椅加热开/关（主驾；副驾用 [seatHeat] 的 driver 参数）。 */
    internal fun seatHeat(on: Boolean, driver: Boolean = true): WriteOutcome = publish(
        if (driver) LeapSpec.EV_SEAT_HEAT_DRIVER else LeapSpec.EV_SEAT_HEAT_PASSENGER,
        if (on) "1" else "0",
    )

    /** 座椅通风开/关。 */
    internal fun seatVent(on: Boolean, driver: Boolean = true): WriteOutcome = publish(
        if (driver) LeapSpec.EV_SEAT_VENT_DRIVER else LeapSpec.EV_SEAT_VENT_PASSENGER,
        if (on) "1" else "0",
    )

    /** 能量回收：0 低 / 1 中 / 2 高（映射成事件的 1/2/3）。 */
    internal fun energyRecovery(level: Int): WriteOutcome {
        if (level !in 0..2) return WriteOutcome.NOT_DISPATCHED
        return publish(EV_ENERGY_RECOVERY, (level + 1).toString())
    }

    // ———————————————— 2026-12-14：按语音助手 2.48 全表补齐 ————————————————
    //
    // 每条都照 `commands.json` 的 value 口径，不再自己猜编码：
    // 空调/压缩机/除霜都是 **2 = 开、1 = 关**（不是 1/0），温度是 **℃×2**，
    // 车窗/天窗/遮阳帘是 **0..10**（不是百分比），后备箱 **2 = 开、1 = 关**。

    /** 空调总开关（`1402`，2 开 / 1 关）。 */
    internal fun acPower(on: Boolean): WriteOutcome = publish(LeapSpec.EV_AC_POWER, if (on) "2" else "1")

    /** AC 制冷 / 压缩机（`1400`，2 开 / 1 关）。 */
    internal fun acCompressor(on: Boolean): WriteOutcome = publish(LeapSpec.EV_AC, if (on) "2" else "1")

    /** 最大制冷（`1401`，只发 2 表示进入；退出走广播）。 */
    internal fun acMax(): WriteOutcome = publish(LeapSpec.EV_AC_MAX, "2")

    /**
     * 空调自动模式（`1404 MMI_HVACMODE`，`1` 自动）。
     *
     * 语音助手 2.48 全表只有「开 AUTO = 1」，关闭方向没有条目；发送无意义的 `0`
     * 可能被车机当成非法值，所以**只在开启时发 1404**，关闭走调用方的
     * `strCarAirStatus=1`（制冷）与语义兜底。
     */
    internal fun autoMode(on: Boolean): WriteOutcome =
        if (on) publish(LeapSpec.EV_AC_AUTO, "1") else WriteOutcome.NOT_DISPATCHED

    /** 风量 1..7。 */
    internal fun fan(level: Int): WriteOutcome {
        if (level !in 1..7) return WriteOutcome.NOT_DISPATCHED
        return publish(LeapSpec.EV_FAN, level.toString())
    }

    /** 温度（℃，车机编码是 ℃×2，16..32）。 */
    internal fun temp(passenger: Boolean, celsius: Int): WriteOutcome {
        val c = celsius.coerceIn(16, 32) * 2
        return publish(
            if (passenger) LeapSpec.EV_TEMP_PASSENGER else LeapSpec.EV_TEMP_DRIVER,
            c.toString(),
        )
    }

    /** 内外循环（1 内 / 2 外）。 */
    internal fun circulation(inner: Boolean): WriteOutcome =
        publish(LeapSpec.EV_CIRCULATION, if (inner) "1" else "2")

    /** 前 / 后除霜（2 开 / 1 关）。 */
    internal fun defrost(front: Boolean, on: Boolean): WriteOutcome = publish(
        if (front) LeapSpec.EV_DEFROST_FRONT else LeapSpec.EV_DEFROST_REAR,
        if (on) "2" else "1",
    )

    /** 方向盘加热（1 开 / 0 关）。 */
    internal fun steerHeat(on: Boolean): WriteOutcome = publish(LeapSpec.EV_STEER_HEAT, if (on) "1" else "0")

    /** 主驾按摩：模式 1..6 / 强度 1..3 / 开关。 */
    internal fun massageMode(mode: Int): WriteOutcome =
        if (mode !in 1..6) WriteOutcome.NOT_DISPATCHED else publish(LeapSpec.EV_MASSAGE_MODE, mode.toString())

    internal fun massageLevel(level: Int): WriteOutcome =
        if (level !in 1..3) WriteOutcome.NOT_DISPATCHED else publish(LeapSpec.EV_MASSAGE_LEVEL, level.toString())

    internal fun massage(on: Boolean): WriteOutcome =
        publish(LeapSpec.EV_MASSAGE_ENABLE, if (on) "1" else "0")

    /** 单扇车窗位置（0..10，10 = 全开）。index：0 左前 / 1 右前 / 2 左后 / 3 右后。 */
    internal fun window(index: Int, pos: Int): WriteOutcome {
        val ev = LeapSpec.EV_WINDOWS.getOrNull(index) ?: return WriteOutcome.NOT_DISPATCHED
        return publish(ev, pos.coerceIn(0, LeapSpec.POSITION_MAX).toString())
    }

    /** 四窗同控（0..10）。 */
    internal fun windowAll(pos: Int): WriteOutcome =
        publish(LeapSpec.EV_WINDOW_ALL, pos.coerceIn(0, LeapSpec.POSITION_MAX).toString())

    /** 天窗 / 遮阳帘位置（0..10）。 */
    internal fun sunroof(pos: Int): WriteOutcome =
        publish(LeapSpec.EV_SUNROOF, pos.coerceIn(0, LeapSpec.POSITION_MAX).toString())

    internal fun rollo(pos: Int): WriteOutcome =
        publish(LeapSpec.EV_ROLLO, pos.coerceIn(0, LeapSpec.POSITION_MAX).toString())

    /** 后备箱（2 开 / 1 关）。 */
    internal fun trunk(open: Boolean): WriteOutcome = publish(LeapSpec.EV_TRUNK, if (open) "2" else "1")

    /** 驾驶模式（0 舒适 / 1 运动 / 2 自定义 / 3 极致 / 4 经济）。 */
    internal fun driveMode(mode: Int): WriteOutcome =
        if (mode !in 0..4) WriteOutcome.NOT_DISPATCHED else publish(LeapSpec.EV_DRIVE_MODE, mode.toString())

    /** 音量（0..30）。 */
    internal fun volume(level: Int): WriteOutcome =
        publish(LeapSpec.EV_VOLUME, level.coerceIn(0, LeapSpec.VOLUME_MAX).toString())

    /** 百分比 → 车窗位置档（0..10）。 */
    fun positionOf(percent: Int): Int =
        Math.round(percent.coerceIn(0, 100) * LeapSpec.POSITION_MAX / 100f)


    /** 诊断用一句话（设置页 / 日志）。 */
    fun statusLine(): String = when {
        available -> "SOME/IP 直发 可用"
        initTried -> "SOME/IP 不可用（" + lastError + "）"
        else -> "SOME/IP 未初始化"
    }
}
