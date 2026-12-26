package com.cardesk.launcher.vehicle.leap

import com.cardesk.launcher.vehicle.signal.SignalKey
import com.cardesk.launcher.vehicle.signal.SignalOrigin
import com.cardesk.launcher.vehicle.signal.SignalValue
import com.cardesk.launcher.vehicle.signal.SignalFusionEngine

/**
 * 零跑 C11 的一帧车辆快照。字段全部可空：**只填日志里真的出现过的信号**，
 * 没读到就保持 null —— 桌面据此显示 `--`，绝不回填假数据。
 */
data class LeapState(
    val gear: Char? = null,
    val speedKmh: Float? = null,
    val socPercent: Int? = null,
    /**
     * UDS 通道读到的电量（%，BMS `DID 0x01F0`，2.0.33）。
     *
     * **与 [socPercent] 分开存**，不让它写进 logcat 那一格：
     * `apply()` 里 `3165` 有「已有值就不覆盖」的守卫，
     * 一旦 UDS 先把值填进去，logcat 后续的更新就再也进不来了 —— 电量会**冻住**。
     * 这里保持两条路各存各的，取用时 `logcat 优先、UDS 兜底`（见
     * `LeapmotorGateway.socPercent()`）。
     */
    val socUds: Int? = null,
    /**
     * 剩余续航（km）——**越开越少**的那个数。
     *
     * 来源三条：SomeIP `301`、`CHARGE_REMAIN_DISTANCE ### N`、XML `rangeDynamic` /
     * `rangeStandard`。2.0.36 起**不再**接受 `updateEnergyData` 的 `EV_MILE` /
     * `RE_ELEC_MILE` —— 那两个是本次行驶的小计里程（越开越多），
     * 混进来会导致状态栏「续航」随行驶一路上涨。
     */
    val rangeKm: Int? = null,
    val outsideTempC: Float? = null,
    val insideTempC: Float? = null,
    /** 四门是否**打开**，顺序 FL / FR / RL / RR；读不到为 null。 */
    val doorsOpen: List<Boolean?>? = null,
    val trunkOpen: Boolean? = null,
    val hoodOpen: Boolean? = null,
    val locked: Boolean? = null,
    /** 四窗开度百分比，顺序 FL / FR / RL / RR；读不到为 null。 */
    val windowsPct: List<Int?>? = null,
    val acOn: Boolean? = null,
    /** 空调 AUTO 模式（`strCarAirStatus == 0`）。 */
    val acAuto: Boolean? = null,
    val fanLevel: Int? = null,
    val tempDriverC: Float? = null,
    val tempPassengerC: Float? = null,
    val innerLoop: Boolean? = null,
    /** 四轮胎压 kPa，顺序 FL / FR / RL / RR。 */
    val tiresKpa: FloatArray? = null,
    /** 四轮胎温 ℃，顺序 FL / FR / RL / RR（`TPMSBean` 的 `singleTireTemp`）。 */
    val tireTempsC: FloatArray? = null,
    /**
     * 总里程（km）。
     *
     * 第三百四十轮新增：走 `eventId 10103`（`ICU_ICU_TOTALODOMETERKM`，仪表总里程）。
     * 之前拿 `KMA` 当总里程，但那是能量页的小计/续航口径，和仪表总里程不是一回事。
     */
    val odometerKm: Int? = null,
    /** 动力电池电压（V，日志 `TCVolt`；这是**高压**包电压，不是 12V 电瓶）。 */
    val packVoltV: Float? = null,
    /** 动力电池电流（A，日志 `TCCurrent`；放电为正、充电为负，按车机原样透传）。 */
    val packAmpA: Float? = null,
    /**
     * 瞬时功率（kW）。
     *
     * 由 [packVoltV] × [packAmpA] / 1000 算出来 —— 车机日志里**没有**直接给功率，
     * 只给了高压侧电压与电流。正 = 放电（驱动），负 = 充电。
     */
    val powerKw: Float? = null,
    /** 平均油耗（L/100km，增程版 `RE_AVERAGE_OIL_CONSUME`）。 */
    val avgOilL100: Float? = null,
    /**
     * 燃油量百分比（0..100，增程版 `eventId 3161 BMS_ICEENERGYPER`）。
     *
     * 增程车「油量」和「电量」是两个值：纯电版只有 [socPercent]，增程版两个都有。
     * 之前把 SOC 当油量显示，增程车上就会把「电量 62%」写成「油量 62%」。
     */
    val fuelPercent: Int? = null,
    /** 是否在充电（日志 `ChargingInformation` / `ChargingTextState`，1 = 充电中）。 */
    val charging: Boolean? = null,
    /** 小计/累计里程（km，日志 `KMA`）。 */
    val tripKm: Float? = null,
    /** 平均电耗（kWh/100km，日志 `KWHA`）。 */
    val avgKwh: Float? = null,
    /** 近光灯（`Lights/Close` 与 eventId 9112）。 */
    val lowBeam: Boolean? = null,
    /** 示廓灯（eventId 9113）。 */
    val positionLight: Boolean? = null,
    /** 后雾灯（eventId 9117）。 */
    val rearFog: Boolean? = null,
    /**
     * 左 / 右转向灯（2.0.58，`eventId 9106 / 9107`，与车友 `c11assistant` 同一口径）。
     *
     * 车况页原来那两格是「车内 PM2.5 / AQI」——零跑没有 AdaptAPI 的空气质量服务，
     * 两格恒为 `--`；转向灯是这台车日志里真有的信号，换上去更有用。
     */
    val turnLeft: Boolean? = null,
    val turnRight: Boolean? = null,
    /** 天窗是否全开（`eventId 21201`，3=全开 / 4=全关；半开状态不覆盖）。 */
    val sunroofOpen: Boolean? = null,
    /** 遮阳帘是否全开（`eventId 21207`，`BleControlService`，3=全开 / 4=全关）。 */
    val curtainOpen: Boolean? = null,
    /** 主驾座椅加热档位 0..3（日志 `FrontSeat01`）。 */
    val seatHeatDriver: Int? = null,
    /** 副驾座椅加热档位 0..3（日志 `FrontSeat02`）。 */
    val seatHeatPassenger: Int? = null,
    val updatedAt: Long = 0L,
    // Evidence belongs to each observed value, never to an entire snapshot.
    val observations: Map<SignalKey, SignalValue<Any>> = emptyMap(),
    val udsObservedAt: Long = 0L,
    val observationRanks: Map<SignalKey, Int> = emptyMap(),
    /** The raw 839 enum is evidence, never an independent P/parked state. */
    val rawGear: Double? = null,
    val gearObservedAt: Long = 0L,
    val rawTpms: RawTpmsPositions = RawTpmsPositions(),
    val motionGapAt: Long = 0L,
    /** Latest explicit invalid/conflicting speed event; retained after valid recovery. */
    val speedVetoAt: Long = 0L,
) {
    /** A cached raw field is not evidence of a currently sampled value. */
    fun freshObservation(key: SignalKey, now: Long): SignalValue<Any>? =
        observations[key]?.takeIf {
            it.timestampMs in 1L..now && now - it.timestampMs <= key.staleMsFor(it.source) &&
                (key != SignalKey.SPEED_KMH || it.timestampMs > maxOf(speedVetoAt, motionGapAt))
        }

    fun invalidateMotion(at: Long): LeapState = copy(
        gear = null, speedKmh = null,
        motionGapAt = maxOf(motionGapAt, at),
        rawTpms = rawTpms.copy(position = null, pressures = emptyMap(), temperatures = emptyMap()),
        observations = observations - setOf(SignalKey.GEAR, SignalKey.SPEED_KMH),
        observationRanks = observationRanks - setOf(SignalKey.GEAR, SignalKey.SPEED_KMH),
    )

    fun freshNumber(key: SignalKey, now: Long): Number? = freshObservation(key, now)?.value as? Number

    /** Existing TPMSBean physical wheel values only; partial values must not disappear as a group. */
    fun freshTirePressures(now: Long): FloatArray? = SignalKey.TIRE_PRESSURES.map {
        freshNumber(it, now)?.toFloat() ?: Float.NaN
    }.toFloatArray().takeIf { values -> values.any { it.isFinite() } }

    /** Do not combine unrelated voltage/current samples across a pause in the source. */
    fun freshPowerKw(now: Long): Float? {
        val voltage = freshObservation(SignalKey.PACK_VOLT_V, now) ?: return null
        val current = freshObservation(SignalKey.PACK_AMP_A, now) ?: return null
        if (kotlin.math.abs(voltage.timestampMs - current.timestampMs) > 5_000L) return null
        return (voltage.value as Number).toFloat() * (current.value as Number).toFloat() / 1000f
    }

    /** 仅真实成功取样的 UDS 值有效；重新读取状态不改变采样时间。 */
    fun freshUdsSoc(now: Long): Int? =
        socUds?.takeIf { it in 0..100 && udsObservedAt in 1L..now &&
            now - udsObservedAt <= SignalKey.SOC_PERCENT.staleMsFor(SignalOrigin.UDS_BMS) }

    /** 有没有真的读到过东西。 */
    val known: Boolean
        get() = gear != null || speedKmh != null || !doorsOpen.isNullOrEmpty() || acOn != null ||
            socPercent != null || fuelPercent != null || rangeKm != null ||
            odometerKm != null || tiresKpa != null

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LeapState) return false
        return gear == other.gear && speedKmh == other.speedKmh && socPercent == other.socPercent &&
            socUds == other.socUds &&
            rangeKm == other.rangeKm && outsideTempC == other.outsideTempC && insideTempC == other.insideTempC &&
            doorsOpen == other.doorsOpen && trunkOpen == other.trunkOpen && hoodOpen == other.hoodOpen &&
            locked == other.locked && windowsPct == other.windowsPct && acOn == other.acOn &&
            fanLevel == other.fanLevel && tempDriverC == other.tempDriverC &&
            tempPassengerC == other.tempPassengerC && innerLoop == other.innerLoop &&
            packVoltV == other.packVoltV && packAmpA == other.packAmpA && charging == other.charging &&
            tripKm == other.tripKm && avgKwh == other.avgKwh && lowBeam == other.lowBeam &&
            positionLight == other.positionLight && rearFog == other.rearFog &&
            turnLeft == other.turnLeft && turnRight == other.turnRight &&
            sunroofOpen == other.sunroofOpen && curtainOpen == other.curtainOpen &&
            seatHeatDriver == other.seatHeatDriver && seatHeatPassenger == other.seatHeatPassenger &&
            odometerKm == other.odometerKm && powerKw == other.powerKw && avgOilL100 == other.avgOilL100 &&
            fuelPercent == other.fuelPercent &&
            (tiresKpa?.contentEquals(other.tiresKpa ?: FloatArray(0)) ?: (other.tiresKpa == null)) &&
            (tireTempsC?.contentEquals(other.tireTempsC ?: FloatArray(0)) ?: (other.tireTempsC == null))
    }

    override fun hashCode(): Int = (gear?.hashCode() ?: 0) * 31 + (rangeKm ?: 0)
}

/**
 * 把零跑车机的 logcat 折进 [LeapState]。
 *
 * 数据源有三类，全部来自《C11车机控制接口文档》，eventId 用同车实测的
 * `c11cartool` 信号表校正：
 *
 * - `C11CarSomeIp` / `C11AirConditioner`：`onMessage eventId: X value: Y`
 *   （锁车那条是另一套写法：`eventid: 1200 msg: Y`）；
 * - `C11CarXml`：`node_name : speed setTextContent: 42` 这种 XML 节点回填，
 *   车速 / 电量 / 续航 / 风量 / 双区温度从这里兜底；
 * - `zza`：`TPMSBean{pos=…, singleTirePress=…, singleTireTemp=…}` 四轮胎压。
 *
 * 这一层是纯函数，不碰 IO，方便单测。
 */
object LeapSignals {

    private val EVENT = Regex("""eventId\s*:?\s*(\d+)\s+value\s*:?\s*(-?\d+(?:\.\d+)?)""")

    /** 锁车那条：`eventid: 1200 msg: 1`（小写 id、字段叫 msg，和上面不是一套）。 */
    private val EVENT_MSG = Regex("""eventid\s*:?\s*(\d+)\s+msg\s*:?\s*(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    /**
     * XML 节点回填。
     *
     * **第三百二十七轮修正**：真实日志里 `C11CarXml` / `C11SmartXml` 的写法是
     * `--------node_name:TCVolt--------setTextContent:345.2`（名字和 `setTextContent`
     * 之间是**八个减号**），旧正则要求那里是空白，结果一条也匹配不上 ——
     * 车辆参数页整片 `--` 就是这个原因。
     */
    private val XML_NODE = Regex(
        """node_name\s*:[-\s]*([A-Za-z_][A-Za-z0-9_]*)[-:\s]*setTextContent\s*:?\s*(-?\d+(?:\.\d+)?)""",
    )

    private val TPMS = Regex(
        """TPMSBean\{[^}]*?pos\s*=\s*(\d+)[^}]*?singleTirePress\s*=\s*(-?\d+(?:\.\d+)?)""",
    )

    /** 胎温：和胎压同一条 `TPMSBean` 里，单独再抠一次。 */
    private val TPMS_TEMP = Regex(
        """TPMSBean\{[^}]*?pos\s*=\s*(\d+)[^}]*?singleTireTemp\s*=\s*(-?\d+(?:\.\d+)?)""",
    )

    // —— 第三百四十轮：对照车友 `q6` 里的实测正则补齐的能耗/里程来源 ——

    /**
     * 纯电版能耗：`updateEnergyData: EV_MILE:xxx EV_TIME:xxx EV_AVERAGE_CONSUME:xxx`。
     *
     * ⚠️ `EV_MILE` 是**本程纯电行驶里程**（小计），2.0.36 起**不再**当作剩余续航；
     * 这一条只用它的平均电耗。
     *
     * 车机不保证字段之间有空格（车友的正则里 `EV_TIME:(\d+)EV_AVERAGE_CONSUME`
     * 就是紧挨着的），所以每段之间统一用 `\s*`。
     */
    private val ENERGY_EV = Regex(
        """updateEnergyData:\s*EV_MILE:\s*(-?[\d.]+)\s*EV_TIME:\s*(\d+)\s*EV_AVERAGE_CONSUME:\s*(-?[\d.]+)(?![A-Za-z0-9_.+-])""",
    )

    /**
     * 增程版能耗：`RE_ELEC_MILE` / `RE_AVERAGE_OIL_CONSUME`（平均油耗）/ 平均电耗。
     *
     * ⚠️ `RE_ELEC_MILE` 同样是**本程纯电行驶里程**，2.0.36 起不再当作剩余续航。
     */
    private val ENERGY_RE = Regex(
        """updateEnergyData:\s*RE_ELEC_MILE:\s*(-?[\d.]+)\s*RE_AVERAGE_OIL_CONSUME:\s*(-?[\d.]+)\s*EV_AVERAGE_CONSUME:\s*(-?[\d.]+)(?![A-Za-z0-9_.+-])""",
    )

    /** 剩余续航：`CHARGE_REMAIN_DISTANCE ### 386`。 */
    private val CHARGE_REMAIN = Regex(
        """CHARGE_REMAIN_DISTANCE\s*#{3}\s*(-?\d+(?:\.\d+)?)(?![A-Za-z0-9_.+-])""",
    )

    /** 电池电流 / 充电状态（`mCurElectricity = 12` / `mChargingState = 1`）。 */
    private val CUR_ELEC = Regex("""mCurElectricity\s*=\s*(-?\d+(?:\.\d+)?)""")
    private val CHARGE_STATE = Regex("""mChargingState\s*=\s*(\d+)(?![A-Za-z0-9_.+-])""")

    /**
     * 整车 XML 报文里的 **标签**：`<figure type="int">68</figure>`。
     *
     * 车机的 `C11CarXml` 除了逐节点 `setTextContent`，还会整段推一份
     * `<carcontrol><Battery><figure>68</figure>…</Scene></carcontrol>`（`xmlStr:` 前缀），
     * **电量 `figure` 只在这条路上出现**，只看 `node_name` 会一直读不到 SOC。
     * 一条日志里可能连着好几个标签，所以按 `findAll` 全部取。
     */
    private val XML_TAG = Regex("""<([A-Za-z][A-Za-z0-9_]*)\s+type="[a-zA-Z]*"\s*>([^<]*)</\1>""")

    /** 一次解析：返回新快照与「这次变了吗」。 */
    fun merge(into: LeapState, lines: List<String>, now: Long, pairRawTpms: Boolean = true): Pair<LeapState, Boolean> {
        val (legacy, changed) = mergeValues(into, lines, now)
        val samples = into.observations.toMutableMap()
        val ranks = into.observationRanks.toMutableMap()
        var gearAt = into.gearObservedAt
        var rawGear = into.rawGear
        var speedVetoAt = into.speedVetoAt
        var rawTpms = into.rawTpms
        for (line in lines) {
            val timestamp = observedAt(line, now) ?: continue
            // Parse each actual event independently, including repeated equal values. A cached
            // sibling field never gets a timestamp just because this line was read.
            val (sample, _) = mergeValues(LeapState(), listOf(line), timestamp)
            val eventId = (EVENT.find(line) ?: EVENT_MSG.find(line))?.groupValues?.get(1)?.toIntOrNull()
            fun observe(key: SignalKey, value: Any?) {
                if (key == SignalKey.SPEED_KMH && timestamp <= maxOf(into.motionGapAt, speedVetoAt)) return
                if (value == null || !SignalFusionEngine.isValid(key, value)) return
                val previous = samples[key]
                if (timestamp <= (previous?.timestampMs ?: 0L)) return
                val rank = when {
                    key == SignalKey.SOC_PERCENT && eventId == 3160 -> 2
                    key == SignalKey.SPEED_KMH && eventId == 10104 -> 2
                    key == SignalKey.OUTSIDE_TEMP_C && eventId == 28110 -> 2
                    else -> 1
                }
                if (previous != null && timestamp - previous.timestampMs <= key.staleMs && rank < (ranks[key] ?: 0)) return
                samples[key] = SignalValue(value, SignalOrigin.LOCAL_LOG, timestamp)
                ranks[key] = rank
            }
            observe(SignalKey.SOC_PERCENT, sample.socPercent)
            observe(SignalKey.RANGE_EV_KM, sample.rangeKm)
            observe(SignalKey.FUEL_PERCENT, sample.fuelPercent)
            observe(SignalKey.AVG_OIL_L100, sample.avgOilL100)
            observe(SignalKey.AVG_KWH, sample.avgKwh)
            observe(SignalKey.CHARGING, sample.charging)
            // A newer explicit unknown/malformed gear observation vetoes the previous
            // gear; rereading its cached predecessor must not resurrect it.
            val gearEvent = GEAR_EVENT.containsMatchIn(line)
            val gearNode = GEAR_NODE.containsMatchIn(line)
            val gearTag = XML_TAG.findAll(line).firstOrNull { it.groupValues[1] == "gear" }
            if (timestamp > into.motionGapAt && (gearEvent || gearNode || gearTag != null)) {
                val numeric = when {
                    gearEvent -> (EVENT.find(line) ?: EVENT_MSG.find(line))?.takeIf {
                        it.groupValues[1] == "1110" && wholeNumericToken(line, it)
                    }?.groupValues?.get(2)?.toDoubleOrNull()
                    gearNode -> XML_NODE.find(line)?.takeIf {
                        it.groupValues[1] == "gear" && wholeNumericToken(line, it)
                    }?.groupValues?.get(2)?.toDoubleOrNull()
                    else -> gearTag?.groupValues?.get(2)?.trim()?.toDoubleOrNull()
                }?.takeIf { it.isFinite() }
                if (timestamp > gearAt) {
                    gearAt = timestamp
                    rawGear = numeric
                    samples.remove(SignalKey.GEAR)
                    ranks.remove(SignalKey.GEAR)
                    gearOf(numeric)?.let { samples[SignalKey.GEAR] = SignalValue(it.toString(), SignalOrigin.LOCAL_LOG, timestamp) }
                } else if (timestamp == gearAt && numeric != rawGear) {
                    rawGear = null
                    samples.remove(SignalKey.GEAR)
                    ranks.remove(SignalKey.GEAR)
                }
            }
            // A timestamped explicit malformed/invalid speed is a veto, not absence.
            // Ordinary unrelated lines still leave speed to its own TTL.
            val speedEvent = SPEED_EVENT.containsMatchIn(line)
            val speedNode = SPEED_NODE.containsMatchIn(line)
            val speedTags = XML_TAG.findAll(line).filter { it.groupValues[1] == "speed" }.toList()
            if ((speedEvent || speedNode || speedTags.isNotEmpty()) && timestamp > maxOf(into.motionGapAt, speedVetoAt)) {
                val previous = samples[SignalKey.SPEED_KMH]
                val numeric = when {
                    speedEvent -> (EVENT.find(line) ?: EVENT_MSG.find(line))?.takeIf {
                        it.groupValues[1] in setOf("10104", "11166") && wholeNumericToken(line, it)
                    }?.groupValues?.get(2)?.toDoubleOrNull()
                    speedNode -> XML_NODE.find(line)?.takeIf {
                        it.groupValues[1] == "speed" && wholeNumericToken(line, it)
                    }?.groupValues?.get(2)?.toDoubleOrNull()
                    else -> speedTags.map { it.groupValues[2].trim().toDoubleOrNull() }.distinct().singleOrNull()
                }
                val value = numeric?.takeIf { SignalFusionEngine.isValid(SignalKey.SPEED_KMH, it) }?.toFloat()
                val invalid = value == null ||
                    (previous != null && timestamp == previous.timestampMs && value != previous.value)
                if (invalid) {
                    // Mixed file/ADB batches can contain an invalid event after a later
                    // valid value. Preserve the gap even when the value has recovered.
                    speedVetoAt = timestamp
                    if ((previous?.timestampMs ?: 0L) <= speedVetoAt) {
                        samples.remove(SignalKey.SPEED_KMH)
                        ranks.remove(SignalKey.SPEED_KMH)
                    }
                } else {
                    observe(SignalKey.SPEED_KMH, value)
                }
            }
            observe(SignalKey.OUTSIDE_TEMP_C, sample.outsideTempC)
            observe(SignalKey.INSIDE_TEMP_C, sample.insideTempC)
            observe(SignalKey.ODOMETER_KM, sample.odometerKm)
            observe(SignalKey.PACK_VOLT_V, sample.packVoltV)
            // mCurElectricity is not verified as the high-voltage pack current.
            if (eventId == 3131 || XML_NODE.find(line)?.groupValues?.get(1) == "TCCurrent" ||
                XML_TAG.findAll(line).any { it.groupValues[1] == "TCCurrent" })
                observe(SignalKey.PACK_AMP_A, sample.packAmpA)
            for (i in 0..3) {
                observe(SignalKey.TIRE_PRESSURES[i], sample.tiresKpa?.getOrNull(i)?.takeIf { it.isFinite() })
                observe(SignalKey.TIRE_TEMPERATURES[i], sample.tireTempsC?.getOrNull(i)?.takeIf { it.isFinite() })
            }
            val tpmsEventId = TPMS_EVENT_ID.find(line)?.groupValues?.get(1)?.toIntOrNull()
            if (pairRawTpms && tpmsEventId != null) {
                val match = EVENT.find(line) ?: EVENT_MSG.find(line)
                val value = match?.takeIf { wholeNumericToken(line, it) }?.groupValues?.get(2)?.toDoubleOrNull()
                rawTpms = rawTpms.accept(tpmsEventId, value, timestamp)
            }
        }
        val gearValue = if (gearAt > 0L || into.motionGapAt > 0L) (samples[SignalKey.GEAR]?.value as? String)?.singleOrNull() else legacy.gear
        val speed = if (speedVetoAt > 0L || into.motionGapAt > 0L || samples[SignalKey.SPEED_KMH] != null)
            (samples[SignalKey.SPEED_KMH]?.value as? Number)?.toFloat() else legacy.speedKmh
        return legacy.copy(gear = gearValue, speedKmh = speed, speedVetoAt = speedVetoAt,
            rawGear = if (gearAt > 0L) rawGear else legacy.rawGear,
            gearObservedAt = gearAt, observations = samples.toMap(), observationRanks = ranks.toMap(), rawTpms = rawTpms) to
            (changed || samples != into.observations || gearAt != into.gearObservedAt || rawGear != into.rawGear || rawTpms != into.rawTpms || speedVetoAt != into.speedVetoAt)
    }

    private val EPOCH = Regex("""^\s*(\d{10})\.(\d{3,6})\s""")
    private val ISO_TIME = Regex("""^\s*(\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}\.\d{3}(?:Z|[+-]\d{2}:\d{2}))\s""")
    internal fun hasFreshSignal(text: String, now: Long): Boolean =
        text.lineSequence().any { line ->
            val stamp = observedAt(line, now) ?: return@any false
            now - stamp <= 60_000L && merge(LeapState(), listOf(line), now).first.let { state ->
                state.observations.keys.any { state.freshObservation(it, now) != null }
            }
        }

    private val THREAD_TIME = Regex("""^\s*(\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})\s""")
    private val LOCAL_FORMAT = java.time.format.DateTimeFormatter
        .ofPattern("uuuu-MM-dd HH:mm:ss.SSS", java.util.Locale.ROOT)
        .withResolverStyle(java.time.format.ResolverStyle.STRICT)

    internal fun observedAt(line: String, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long? {
        val local = THREAD_TIME.find(line)?.groupValues?.get(1)
        if (local != null) {
            val year = java.time.Instant.ofEpochMilli(now).atZone(zone).year
            for (candidate in year downTo year - 1) {
                val date = runCatching { java.time.LocalDateTime.parse("$candidate-$local", LOCAL_FORMAT) }
                    .getOrNull() ?: continue
                val offset = zone.rules.getValidOffsets(date).singleOrNull() ?: continue
                val stamp = date.toInstant(offset).toEpochMilli()
                if (stamp > 0 && now - stamp in 0L..300_000L) return stamp
            }
            return null
        }
        val explicit = ISO_TIME.find(line)?.groupValues?.get(1)
        if (explicit != null) {
            return runCatching { java.time.OffsetDateTime.parse(explicit.replace(' ', 'T')).toInstant().toEpochMilli() }
                .getOrNull()?.takeIf { it in 1L..now }
        }
        val match = EPOCH.find(line) ?: return null
        val seconds = match.groupValues[1].toLongOrNull() ?: return null
        val ms = match.groupValues[2].take(3).toLongOrNull() ?: return null
        return (seconds * 1000L + ms).takeIf { it > 0L && it <= now }
    }

    private fun mergeValues(into: LeapState, lines: List<String>, now: Long): Pair<LeapState, Boolean> {
        var s = into
        var touched = false
        for (raw in lines) {
            TPMS.find(raw)?.let { m ->
                if (!wholeNumericToken(raw, m)) return@let
                val pos = m.groupValues[1].toIntOrNull() ?: return@let
                val kpa = pressureToKpa(m.groupValues[2].toDoubleOrNull() ?: return@let) ?: return@let
                val arr = (s.tiresKpa ?: FloatArray(4) { Float.NaN }).copyOf(4)
                // 这台车机的 TPMS 是 **0 基**（pos=0 左前 … pos=3 右后，见实测日志）；
                // 少数固件是 1 基（pos=4 右后），两种都收。
                val idx = when (pos) {
                    in 0..3 -> pos
                    4 -> 3
                    else -> -1
                }
                if (idx >= 0) {
                    arr[idx] = kpa
                    s = s.copy(tiresKpa = arr)
                    touched = true
                }
                return@let
            }

            val byValue = EVENT.find(raw)
            if (byValue != null) {
                val id = byValue.groupValues[1].toIntOrNull()
                val v = byValue.groupValues[2].toDoubleOrNull()
                if (id != null && v != null && (id !in observedEvents || wholeNumericToken(raw, byValue))) {
                    apply(s, id, v)?.let {
                        s = it
                        touched = true
                    }
                }
                continue
            }

            // —— 非 event 形态的候选项：能耗 / 续航 / 充电 ——
            //
            // ⚠️ 2.0.36 修正：`updateEnergyData` 里的 `RE_ELEC_MILE` / `EV_MILE`
            // 是**本次行驶的纯电里程（小计，只会涨）**，不是剩余续航（只会跌）。
            // 之前拿它当 `rangeKm`，实车上就出现「状态栏里程越开越大」——
            // 看起来像续航，其实读的是小计里程。剩余续航只认三条：
            // SomeIP `301`、`CHARGE_REMAIN_DISTANCE`、XML `rangeDynamic/rangeStandard`。
            ENERGY_RE.find(raw)?.let { m ->
                val oil = m.groupValues[2].toDoubleOrNull()
                val kwh = m.groupValues[3].toDoubleOrNull()
                var next = s
                if (oil != null && oil in 0.0..40.0) next = next.copy(avgOilL100 = oil.toFloat())
                if (kwh != null && kwh in 0.0..100.0) next = next.copy(avgKwh = kwh.toFloat())
                if (next !== s) {
                    s = next
                    touched = true
                }
                return@let
            }
            ENERGY_EV.find(raw)?.let { m ->
                val kwh = m.groupValues[3].toDoubleOrNull()
                if (kwh != null && kwh in 0.0..100.0) {
                    s = s.copy(avgKwh = kwh.toFloat())
                    touched = true
                }
                return@let
            }
            CHARGE_REMAIN.find(raw)?.let { m ->
                val km = m.groupValues[1].toDoubleOrNull()
                if (km != null && validNumeric(SignalKey.RANGE_EV_KM, km)) {
                    s = s.copy(rangeKm = km.toInt())
                    touched = true
                }
                return@let
            }
            CUR_ELEC.find(raw)?.let { m ->
                val a = m.groupValues[1].toDoubleOrNull()
                if (a != null) {
                    s = s.copy(packAmpA = a.toFloat())
                    touched = true
                }
                return@let
            }
            CHARGE_STATE.find(raw)?.let { m ->
                val st = m.groupValues[1].toIntOrNull()
                if (st == 0 || st == 1) {
                    s = s.copy(charging = st == 1)
                    touched = true
                }
                return@let
            }

            // 胎温（和胎压同一条日志，独立匹配）
            TPMS_TEMP.find(raw)?.let { m ->
                if (!wholeNumericToken(raw, m)) return@let
                val pos = m.groupValues[1].toIntOrNull() ?: return@let
                val c = m.groupValues[2].toDoubleOrNull() ?: return@let
                val arr = (s.tireTempsC ?: FloatArray(4) { Float.NaN }).copyOf(4)
                val idx = when (pos) {
                    in 0..3 -> pos
                    4 -> 3
                    else -> -1
                }
                if (idx >= 0) {
                    arr[idx] = c.toFloat()
                    s = s.copy(tireTempsC = arr)
                    touched = true
                }
                return@let
            }

            val byMsg = EVENT_MSG.find(raw)
            if (byMsg != null) {
                val id = byMsg.groupValues[1].toIntOrNull()
                val v = byMsg.groupValues[2].toDoubleOrNull()
                if (id != null && v != null && (id !in observedEvents || wholeNumericToken(raw, byMsg))) {
                    apply(s, id, v)?.let {
                        s = it
                        touched = true
                    }
                }
                continue
            }

            val node = XML_NODE.find(raw)
            if (node != null) {
                val v = node.groupValues[2].toDoubleOrNull()
                if (v != null && (node.groupValues[1] !in observedXml || wholeNumericToken(raw, node))) {
                    applyXml(s, node.groupValues[1], v)?.let {
                        s = it
                        touched = true
                    }
                }
                continue
            }

            // 整车 XML 报文（`xmlStr:`）：一条里可能有多个标签，全取。
            for (tag in XML_TAG.findAll(raw)) {
                val name = tag.groupValues[1]
                val text = tag.groupValues[2].trim()
                // Values used as timestamped data must be entire numeric fields, not extracted prefixes.
                val num = (if (name in observedXml) text.toDoubleOrNull()
                    else NUM.find(text)?.value?.toDoubleOrNull()) ?: continue
                applyXml(s, name, num)?.let {
                    s = it
                    touched = true
                }
            }
        }
        return if (touched) {
            // 瞬时功率是**派生量**：日志里只有高压侧电压/电流，功率得自己乘。
            // 放在最后统一算，保证这一批里两个值都更新过之后结果是最新的。
            val kw = s.packVoltV?.let { v -> s.packAmpA?.let { a -> v * a / 1000f } }
            val out = if (kw != null && kw != s.powerKw) s.copy(powerKw = kw) else s
            out.copy(updatedAt = now) to true
        } else {
            s to false
        }
    }

    /** 从 `0%` / `0min` / `21h12min` 这类值里抠出数字。 */
    private val NUM = Regex("""-?\d+(?:\.\d+)?""")

    /** Fusion-bound scalar fields are validated as supplied, before integer rounding/conversion. */
    private fun validNumeric(key: SignalKey, v: Double): Boolean =
        v.isFinite() && SignalFusionEngine.isValid(key, v)

    private val observedEvents = setOf(1110, 10104, 11166, 3160, 3165, 3161, 301, 10103, 28110, 16106, 28158, 3130, 3131, 22100, 22107, 22109)
    private val observedXml = setOf("speed", "figure", "rangeStandard", "rangeDynamic", "gear", "KWHA",
        "ChargingInformation", "ChargingTextState", "TCVolt", "TCCurrent")

    private fun wholeNumericToken(raw: String, match: MatchResult): Boolean {
        val index = match.range.last + 1
        val next = raw.getOrNull(index) ?: return true
        return next.isWhitespace() || next in ",;])}>%" || raw.startsWith("--", index)
    }

    /** Only recent, explicit 0/1 turn events from an already isolated single-source batch.
     *  A repeated log tail cannot be reinterpreted as a new edge.
     */
    internal fun freshTurnLines(lines: List<String>, now: Long, after: Long): List<Pair<Long, String>> {
        return lines.mapNotNull { line ->
            val stamp = observedAt(line, now) ?: return@mapNotNull null
            if (stamp <= after || now - stamp !in 0L..5_000L) return@mapNotNull null
            val match = EVENT.find(line) ?: EVENT_MSG.find(line) ?: return@mapNotNull null
            val id = match.groupValues[1].toIntOrNull()
            val value = match.groupValues[2].toDoubleOrNull()
            if (id !in setOf(9106, 9107) || (value != 0.0 && value != 1.0) || !wholeNumericToken(line, match)) {
                return@mapNotNull null
            }
            stamp to line
        }.sortedBy { it.first }
    }

    private val TPMS_EVENT_ID = Regex("""\beventId\s*:?\s*(22100|22107|22109)(?:\s|$)""", RegexOption.IGNORE_CASE)
    private val SPEED_EVENT = Regex("""\beventId\s*:?\s*(10104|11166)(?:\s|$)""", RegexOption.IGNORE_CASE)
    private val SPEED_NODE = Regex("""\bnode_name\s*:[-\s]*speed[-:\s]*setTextContent""")
    private val GEAR_EVENT = Regex("""\beventId\s*:?\s*1110(?:\s|$)""", RegexOption.IGNORE_CASE)
    private val GEAR_NODE = Regex("""\bnode_name\s*:[-\s]*gear[-:\s]*setTextContent""")
    // 2026-12-25 C11CarTool on-car comparison: 1=R, 2=N, 3=D; P is separate.
    private fun gearOf(v: Double?): Char? = when (v) {
        1.0 -> 'R'
        2.0 -> 'N'
        3.0 -> 'D'
        else -> null
    }

    /** 单个 eventId → 新快照；未收录或取值越界返回 null。 */
    fun apply(s: LeapState, id: Int, v: Double): LeapState? = when (id) {
        // 0 and all uncalibrated raw values are unknown, never P or parked.
        1110 -> s.copy(gear = gearOf(v), rawGear = v.takeIf { it.isFinite() })

        // 车速有两条：10104 是**仪表车速**（ICU），11166 是 ESC 轮速。
        // 仪表口径更接近车机屏上显示的数，所以 10104 优先覆盖，11166 只在还没有值时兜底。
        10104 -> v.takeIf { validNumeric(SignalKey.SPEED_KMH, it) }?.let { s.copy(speedKmh = it.toFloat()) }
        11166 -> if (s.speedKmh == null && validNumeric(SignalKey.SPEED_KMH, v)) s.copy(speedKmh = v.toFloat()) else null

        // 总里程（ICU_ICU_TOTALODOMETERKM）：仪表口径，比能量页的 KMA 更可信
        10103 -> v.takeIf { it in 0.0..2_000_000.0 }?.let { s.copy(odometerKm = it.toInt()) }

        // Physical high-voltage BMS observations, not the 12V battery.
        3130 -> v.takeIf { validNumeric(SignalKey.PACK_VOLT_V, it) }?.let { s.copy(packVoltV = it.toFloat()) }
        3131 -> v.takeIf { validNumeric(SignalKey.PACK_AMP_A, it) }?.let { s.copy(packAmpA = it.toFloat()) }
        28158 -> v.takeIf { validNumeric(SignalKey.INSIDE_TEMP_C, it) }?.let { s.copy(insideTempC = it.toFloat()) }

        // 电量：3160 BMS_BATTSOC 是真实 SOC%；3162 是 SOE（能量状态）；3165 是剩余电量百分比。
        // 3160 优先、3165 保留已有百分比兜底；3162 是不同物理量，不用作 SOC，即使值在 0..100。
        3160 -> v.takeIf { it in 0.0..100.0 }?.let { s.copy(socPercent = it.toInt()) }
        3165 -> if (s.socPercent == null) {
            v.takeIf { it in 0.0..100.0 }?.let { s.copy(socPercent = it.toInt()) }
        } else {
            null
        }

        // 增程版油量（内燃机能量百分比）
        3161 -> v.takeIf { it in 0.0..100.0 }?.let { s.copy(fuelPercent = it.toInt()) }

        // 剩余续航：SomeIP `301`（车友 `C11CarTool` 的 `num(301, "续航", "km")`）。
        // 注意与上面的 `EV_MILE` / `RE_ELEC_MILE` 区分：那两个是**本程已行驶**里程。
        301 -> v.takeIf { validNumeric(SignalKey.RANGE_EV_KM, it) }?.let { s.copy(rangeKm = it.toInt()) }

        // 车外温度：28110 HVAC_OUTSIDETEMP / 16106 GW_OUTSIDETEMP 是环境温度；
        // 33110 是 PTC 出口温度，绝不是环境温度；缺少环境信号时保持未知。
        28110 -> v.takeIf { it in -40.0..60.0 }?.let { s.copy(outsideTempC = it.toFloat()) }
        16106 -> if (s.outsideTempC == null) {
            v.takeIf { it in -40.0..60.0 }?.let { s.copy(outsideTempC = it.toFloat()) }
        } else {
            null
        }

        9123 -> s.copy(doorsOpen = door(s.doorsOpen, 0, v))
        9124 -> s.copy(doorsOpen = door(s.doorsOpen, 1, v))
        9125 -> s.copy(doorsOpen = door(s.doorsOpen, 2, v))
        9126 -> s.copy(doorsOpen = door(s.doorsOpen, 3, v))
        9127 -> s.copy(trunkOpen = v > 0.5)
        9128 -> s.copy(hoodOpen = v > 0.5)

        // 锁车：9144 BCM_VEHLOCKSTS 是整车锁状态（真正的锁车信号）；
        // 1200 那条只是个别固件用 `eventid/msg` 写法发的兼容事件，留作兜底。
        9144 -> s.copy(locked = v > 0.5)
        1200, 21104 -> if (s.locked == null) s.copy(locked = v > 0.5) else null

        // 车窗：21180 左前 / 21181 右前 / 21182 右后 / 21183 左后（实车实测）
        21180 -> s.copy(windowsPct = window(s.windowsPct, 0, v))
        21181 -> s.copy(windowsPct = window(s.windowsPct, 1, v))
        21182 -> s.copy(windowsPct = window(s.windowsPct, 3, v))
        21183 -> s.copy(windowsPct = window(s.windowsPct, 2, v))

        28101 -> s.copy(acOn = v > 0.5)
        28103 -> s.copy(innerLoop = v > 0.5)
        28104 -> s.copy(fanLevel = v.toInt().coerceIn(0, 7))
        // 主驾设定温度已有 XML/设置回读；环境温度 28110 不可填入主驾设定。
        28111 -> s.copy(tempPassengerC = tempC(v))

        // 灯光（《C11车机控制接口文档》实测：9112 近光 / 9113 示廓 / 9117 后雾）
        9112 -> s.copy(lowBeam = v > 0.5)
        9113 -> s.copy(positionLight = v > 0.5)
        9117 -> s.copy(rearFog = v > 0.5)

        // 转向灯（2.0.58，c11assistant 的 9106 / 9107 别名表）
        9106 -> s.copy(turnLeft = v > 0.5)
        9107 -> s.copy(turnRight = v > 0.5)

        // 天窗 / 遮阳帘（2.0.58）：只认 3=全开、4=全关，半开不覆盖
        21201 -> when (v.toInt()) {
            3 -> s.copy(sunroofOpen = true)
            4 -> s.copy(sunroofOpen = false)
            else -> null
        }
        21207 -> when (v.toInt()) {
            3 -> s.copy(curtainOpen = true)
            4 -> s.copy(curtainOpen = false)
            else -> null
        }

        else -> null
    }

    /**
     * XML 节点回填（`C11CarXml` / `C11AirConditioner`）。
     *
     * 这些节点值都是直接的工程量（没有 0.5℃ 编码问题）。
     */
    fun applyXml(s: LeapState, name: String, v: Double): LeapState? = when (name) {
        "speed" -> v.takeIf { validNumeric(SignalKey.SPEED_KMH, it) }?.let { s.copy(speedKmh = it.toFloat()) }
        "figure" -> v.takeIf { validNumeric(SignalKey.SOC_PERCENT, it) }?.let { s.copy(socPercent = it.toInt()) }
        "rangeStandard", "rangeDynamic" ->
            v.takeIf { validNumeric(SignalKey.RANGE_EV_KM, it) }?.let { s.copy(rangeKm = it.toInt()) }
        // Numeric XML gear never establishes P. Do not truncate fractional enums.
        "gear" -> s.copy(gear = gearOf(v), rawGear = v.takeIf { it.isFinite() })
        // 动力电池：高压包电压 / 电流（345.2V、0.5A 这种量级，明显不是 12V 电瓶）
        "TCVolt" -> s.copy(packVoltV = v.toFloat().takeIf { it in 1f..900f })
        "TCCurrent" -> s.copy(packAmpA = v.toFloat().takeIf { it > -1000f && it < 1000f })
        // These XML fields have no verified enum contract; use the explicit mChargingState 0/1 path.
        "ChargingInformation", "ChargingTextState" -> null
        // 行程：KMA 是车机能量页那份里程（实测随行驶单调增长）
        "KMA" -> s.copy(tripKm = v.toFloat().takeIf { it in 0f..2_000_000f })
        // 平均电耗 kWh/100km
        "KWHA" -> v.takeIf { validNumeric(SignalKey.AVG_KWH, it) }?.let { s.copy(avgKwh = it.toFloat()) }
        "carLock" -> s.copy(locked = v > 0.5)
        "AirValue" -> s.copy(fanLevel = v.toInt().coerceIn(0, 7))
        "LeftTempValue" -> s.copy(tempDriverC = v.toFloat().coerceIn(16f, 32f))
        "RightTempValue" -> s.copy(tempPassengerC = v.toFloat().coerceIn(16f, 32f))
        "CarState" -> s.copy(acOn = v > 0.5)
        "AirState" -> s.copy(acOn = v > 0.5)
        // 近光灯：`Lights/Close`，0=开 / 1=关（与 eventId 9112 互补，谁先到算谁）
        "Close" -> s.copy(lowBeam = v < 0.5)
        "FrontSeat01" -> s.copy(seatHeatDriver = v.toInt().coerceIn(0, 3))
        "FrontSeat02" -> s.copy(seatHeatPassenger = v.toInt().coerceIn(0, 3))
        "CMSlfDoor" -> s.copy(doorsOpen = door(s.doorsOpen, 0, v))
        "CMSrfDoor" -> s.copy(doorsOpen = door(s.doorsOpen, 1, v))
        else -> null
    }

    private fun door(current: List<Boolean?>?, index: Int, v: Double): List<Boolean?> {
        val list = (current ?: List(4) { null }).toMutableList()
        while (list.size < 4) list.add(null)
        list[index] = v > 0.5
        return list
    }

    private fun window(current: List<Int?>?, index: Int, v: Double): List<Int?> {
        val list = (current ?: List(4) { null }).toMutableList()
        while (list.size < 4) list.add(null)
        list[index] = v.toInt().coerceIn(0, 100)
        return list
    }

    /**
     * 有的固件按 0.5℃ 编码（52 = 26℃），有的直接给 ℃。
     *
     * 第三百三十四轮：阈值从 40 降到 32 —— 车机温度是 ℃×2 编码，合法范围 32..64
     * （16..32℃）。旧阈值 40 会把 16..20℃ 的编码（32..40）误判成「直接摄氏度」，
     * 例如 20℃ 的编码 40 被当成 40℃ 再 coerce 到 32℃，DOCK 一按就跳到上限 31℃。
     * 与 [LeapStates.tempC] 的严格口径（raw 32..64 一律 /2）对齐。
     */
    fun tempC(v: Double): Float = (if (v >= 32) v / 2 else v).toFloat().coerceIn(16f, 32f)

    /** 胎压统一成 kPa：小于 10 的按 bar 处理（2.4 → 240）。 */
    fun pressureToKpa(v: Double): Float? = when {
        v <= 0.0 -> null
        v < 10.0 -> (v * 100).toFloat()
        else -> v.toFloat()
    }
}
