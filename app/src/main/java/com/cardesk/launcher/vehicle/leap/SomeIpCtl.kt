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
            lastError = ""
            Logx.i(LogTags.VEHICLE, "SOME/IP 直发已就绪", "events" to EVENTS.size)
            true
        } catch (t: Throwable) {
            available = false
            lastError = t.javaClass.simpleName + ": " + (t.message ?: "")
            Logx.i(LogTags.VEHICLE, "SOME/IP 不可用（自动降级到广播）", "why" to lastError)
            false
        }
    }

    /**
     * 发一帧事件（**双发**：真实值 + `"#"` 哨兵）。
     *
     * ## 2.0.63：反射不可用时，补一路「车友底座」（C11Privilege）
     *
     * 这台车上 `VSomeipPubNative` 在普通 App 的 classloader 里根本不存在
     * （诊断一直是 `ClassNotFoundException`），反射这条路 100% 走不通。
     * 车友的 `C11Privilege` 底座用 DF hook + `/dev/pubinit` 跑真 vsomeip，
     * 提供 `GET /api/someip?native=1&app=…&service=…&event=…&value=…`。
     *
     * 这里把它接成**补充通道**而不是替代：
     * - 只对**设值类**事件走底座（温度 / 风量 / 位置 / 模式 / 档位）——
     *   这类重复发不会翻转状态；
     * - **异步**发 + 返回 false，让上层继续走广播 / 语义 / 设置键兜底 ——
     *   底座 native 一次要跑 force-stop + 拷 pubinit，实测可达十几秒，
     *   不能让车控等它；
     * - 同一事件 1.2 秒内只补一次（防连点堆线程）。
     *
     * @return true = 本地反射两帧都发出去了（不代表车一定执行 —— 车端不回执）
     */
    fun publish(eventId: Int, value: String): Boolean {
        if (init()) {
            val p = pub
            val m = notifyMethod
            if (p != null && m != null) {
                try {
                    val payload = value.toByteArray(Charsets.UTF_8)
                    m.invoke(p, eventId, payload)
                    m.invoke(p, eventId, SENTINEL)
                    return true
                } catch (t: Throwable) {
                    lastError = t.javaClass.simpleName + ": " + (t.message ?: "")
                    Logx.w(LogTags.VEHICLE, "SOME/IP 发布失败", "event" to eventId, "err" to lastError)
                }
            }
        }
        if (eventId in BRIDGE_SAFE_EVENTS) {
            // 2.0.66：底座快通道（UDP Notify，毫秒级）先补一枪；
            // native 慢通道继续异步兜底（绝对设值，重复发不会翻转状态）。
            bridgeQuick(eventId, value)
            bridgeAsync(eventId, value)
        }
        return false
    }

    /**
     * 可以放心交给底座「补一帧」的事件 —— 全部是**绝对设值**语义
     * （重复发同一个值不会翻转状态）。
     *
     * 2.0.66 起把 A/C 制冷（1400）、空调总开关（1402）、最大制冷（1401）也接进来：
     * 这台车本地反射 `VSomeipPubNative` 恒 ClassNotFound，Dock 的 A/C 键
     * 之前是唯一一条只认 SOME/IP、又没有任何兜底的通道 —— 表现就是「按了没用」。
     * 其它开关类（除霜 / 后备箱 / 座椅加热开关…）暂不纳入，避免语义不明确的事件被误发。
     */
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

    private val bridgeAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    /** 每个事件只保留最新待发的值（连点时旧值直接丢掉，防止慢通道乱序翻回）。 */
    private val bridgePending = java.util.concurrent.ConcurrentHashMap<Int, String>()

    /** 底座 native 慢通道单线程串行：保证不会两个请求并发导致到达顺序错乱。 */
    private val bridgeQueue = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "someip-bridge").apply { isDaemon = true }
    }

    /**
     * 底座快通道：同步 HTTP（超时 1.5s），返回 `sent > 0` 即认为帧已发出。
     *
     * 失败/超时只记日志，不抛异常，不影响后面的 native 兜底。
     */
    private fun bridgeQuick(eventId: Int, value: String): Boolean {
        if (!PrivilegeBridge.online()) return false
        val res = PrivilegeBridge.someIpPublishQuick(eventId, value) ?: run {
            Logx.event(
                LogTags.VEHICLE, "SOME/IP 底座快发失败",
                "event" to eventId, "value" to value,
                "err" to PrivilegeBridge.lastError.take(60),
            )
            return false
        }
        val sent = res.optInt("sent", 0)
        Logx.event(
            LogTags.VEHICLE, "SOME/IP 底座快发",
            "event" to eventId, "value" to value, "sent" to sent,
        )
        return sent > 0
    }

    private fun bridgeAsync(eventId: Int, value: String) {
        if (!PrivilegeBridge.online()) return
        val now = android.os.SystemClock.elapsedRealtime()
        val last = bridgeAt[eventId] ?: 0L
        if (now - last < 1_200L) return
        bridgeAt[eventId] = now
        bridgePending[eventId] = value
        bridgeQueue.execute {
            // 排队期间用户又按了别的值：只发最新的那个。
            val v = bridgePending.remove(eventId) ?: return@execute
            val res = PrivilegeBridge.someIpPublish(eventId, v)
            Logx.event(
                LogTags.VEHICLE, "SOME/IP 底座补发",
                "event" to eventId, "value" to v,
                "ok" to (res != null),
                "err" to PrivilegeBridge.lastError.take(60),
            )
        }
    }

    /** 座椅加热开/关（主驾；副驾用 [seatHeat] 的 driver 参数）。 */
    fun seatHeat(on: Boolean, driver: Boolean = true): Boolean = publish(
        if (driver) LeapSpec.EV_SEAT_HEAT_DRIVER else LeapSpec.EV_SEAT_HEAT_PASSENGER,
        if (on) "1" else "0",
    )

    /** 座椅通风开/关。 */
    fun seatVent(on: Boolean, driver: Boolean = true): Boolean = publish(
        if (driver) LeapSpec.EV_SEAT_VENT_DRIVER else LeapSpec.EV_SEAT_VENT_PASSENGER,
        if (on) "1" else "0",
    )

    /** 能量回收：0 低 / 1 中 / 2 高（映射成事件的 1/2/3）。 */
    fun energyRecovery(level: Int): Boolean {
        if (level !in 0..2) return false
        return publish(EV_ENERGY_RECOVERY, (level + 1).toString())
    }

    // ———————————————— 2026-12-14：按语音助手 2.48 全表补齐 ————————————————
    //
    // 每条都照 `commands.json` 的 value 口径，不再自己猜编码：
    // 空调/压缩机/除霜都是 **2 = 开、1 = 关**（不是 1/0），温度是 **℃×2**，
    // 车窗/天窗/遮阳帘是 **0..10**（不是百分比），后备箱 **2 = 开、1 = 关**。

    /** 空调总开关（`1402`，2 开 / 1 关）。 */
    fun acPower(on: Boolean): Boolean = publish(LeapSpec.EV_AC_POWER, if (on) "2" else "1")

    /** AC 制冷 / 压缩机（`1400`，2 开 / 1 关）。 */
    fun acCompressor(on: Boolean): Boolean = publish(LeapSpec.EV_AC, if (on) "2" else "1")

    /** 最大制冷（`1401`，只发 2 表示进入；退出走广播）。 */
    fun acMax(): Boolean = publish(LeapSpec.EV_AC_MAX, "2")

    /**
     * 空调自动模式（`1404 MMI_HVACMODE`，`1` 自动）。
     *
     * 语音助手 2.48 全表只有「开 AUTO = 1」，关闭方向没有条目；发送无意义的 `0`
     * 可能被车机当成非法值，所以**只在开启时发 1404**，关闭走调用方的
     * `strCarAirStatus=1`（制冷）与语义兜底。
     */
    fun autoMode(on: Boolean): Boolean =
        if (on) publish(LeapSpec.EV_AC_AUTO, "1") else false

    /** 风量 1..7。 */
    fun fan(level: Int): Boolean {
        if (level !in 1..7) return false
        return publish(LeapSpec.EV_FAN, level.toString())
    }

    /** 温度（℃，车机编码是 ℃×2，16..32）。 */
    fun temp(passenger: Boolean, celsius: Int): Boolean {
        val c = celsius.coerceIn(16, 32) * 2
        return publish(
            if (passenger) LeapSpec.EV_TEMP_PASSENGER else LeapSpec.EV_TEMP_DRIVER,
            c.toString(),
        )
    }

    /** 内外循环（1 内 / 2 外）。 */
    fun circulation(inner: Boolean): Boolean =
        publish(LeapSpec.EV_CIRCULATION, if (inner) "1" else "2")

    /** 前 / 后除霜（2 开 / 1 关）。 */
    fun defrost(front: Boolean, on: Boolean): Boolean = publish(
        if (front) LeapSpec.EV_DEFROST_FRONT else LeapSpec.EV_DEFROST_REAR,
        if (on) "2" else "1",
    )

    /** 方向盘加热（1 开 / 0 关）。 */
    fun steerHeat(on: Boolean): Boolean = publish(LeapSpec.EV_STEER_HEAT, if (on) "1" else "0")

    /** 主驾按摩：模式 1..6 / 强度 1..3 / 开关。 */
    fun massageMode(mode: Int): Boolean =
        if (mode !in 1..6) false else publish(LeapSpec.EV_MASSAGE_MODE, mode.toString())

    fun massageLevel(level: Int): Boolean =
        if (level !in 1..3) false else publish(LeapSpec.EV_MASSAGE_LEVEL, level.toString())

    fun massage(on: Boolean): Boolean =
        publish(LeapSpec.EV_MASSAGE_ENABLE, if (on) "1" else "0")

    /** 单扇车窗位置（0..10，10 = 全开）。index：0 左前 / 1 右前 / 2 左后 / 3 右后。 */
    fun window(index: Int, pos: Int): Boolean {
        val ev = LeapSpec.EV_WINDOWS.getOrNull(index) ?: return false
        return publish(ev, pos.coerceIn(0, LeapSpec.POSITION_MAX).toString())
    }

    /** 四窗同控（0..10）。 */
    fun windowAll(pos: Int): Boolean =
        publish(LeapSpec.EV_WINDOW_ALL, pos.coerceIn(0, LeapSpec.POSITION_MAX).toString())

    /** 天窗 / 遮阳帘位置（0..10）。 */
    fun sunroof(pos: Int): Boolean =
        publish(LeapSpec.EV_SUNROOF, pos.coerceIn(0, LeapSpec.POSITION_MAX).toString())

    fun rollo(pos: Int): Boolean =
        publish(LeapSpec.EV_ROLLO, pos.coerceIn(0, LeapSpec.POSITION_MAX).toString())

    /** 后备箱（2 开 / 1 关）。 */
    fun trunk(open: Boolean): Boolean = publish(LeapSpec.EV_TRUNK, if (open) "2" else "1")

    /** 驾驶模式（0 舒适 / 1 运动 / 2 自定义 / 3 极致 / 4 经济）。 */
    fun driveMode(mode: Int): Boolean =
        if (mode !in 0..4) false else publish(LeapSpec.EV_DRIVE_MODE, mode.toString())

    /** 音量（0..30）。 */
    fun volume(level: Int): Boolean =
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
