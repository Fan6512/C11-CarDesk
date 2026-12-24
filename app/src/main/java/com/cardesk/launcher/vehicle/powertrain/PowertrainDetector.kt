package com.cardesk.launcher.vehicle.powertrain

import kotlin.math.min

/**
 * 首启本地判型证据汇总（一次 12~15s 窗口内的聚合结果）。
 *
 * 设计要点（见 `docs/02` §3）：
 * - `fuelPercentCount` 看的是「字段出现过且值有效（0..100）」的次数，而不是当前瞬时值；
 * - `avgOilCount` 同理：**`avgOilL100 = 0.0` 也是增程证据**（增程器没工作时油耗就是 0）；
 * - `strCar1609`（能量模式）与 `strCar1621`（强制保电）只作弱证据，单独出现不判增程；
 * - `socValid` / `rangeEvValid` 是「基线健康」证据：证明车总线/日志通道活着，
 *   只有基线健康且整个窗口零增程证据时才敢判 `BEV`。
 */
data class PowertrainEvidence(
    val fuelPercentCount: Int = 0,
    val lastFuelPercent: Int? = null,
    val avgOilCount: Int = 0,
    val lastAvgOil: Float? = null,
    val powerModeValues: Set<Int> = emptySet(),
    val forceChargeValues: Set<Int> = emptySet(),
    val engineRpmMax: Double? = null,
    val engineSignalCount: Int = 0,
    val socValid: Boolean = false,
    val rangeEvValid: Boolean = false,
    val sampleTicks: Int = 0,
    val observedKeys: List<String> = emptyList(),
) {
    val hasFuelPercent: Boolean get() = fuelPercentCount > 0
    val hasAvgOil: Boolean get() = avgOilCount > 0
    val hasEngineSignal: Boolean get() = engineSignalCount > 0 || (engineRpmMax ?: 0.0) > 0.0
    val hasStrongReevEvidence: Boolean get() = hasFuelPercent || hasAvgOil || hasEngineSignal

    val validPowerMode: Int? get() = powerModeValues.firstOrNull { it in 0..2 }
    val validForceCharge: Int? get() = forceChargeValues.firstOrNull { it == 0 || it == 1 }

    /** 汇总成一行可落盘/可显示的判型依据。 */
    fun summary(): String {
        val parts = ArrayList<String>()
        if (hasFuelPercent) parts.add("3161油量=$lastFuelPercent%×$fuelPercentCount")
        if (hasAvgOil) parts.add("油耗字段=${lastAvgOil ?: 0f}×$avgOilCount")
        if (hasEngineSignal) parts.add("发动机信号(转速=$engineRpmMax)")
        validPowerMode?.let { parts.add("strCar1609=$it") }
        validForceCharge?.let { parts.add("strCar1621=$it") }
        parts.add("基线:${if (socValid || rangeEvValid) "健康" else "无"}")
        if (observedKeys.isNotEmpty()) {
            parts.add("keys=" + observedKeys.take(8).joinToString(","))
        }
        return parts.joinToString(" ")
    }

    companion object {
        /** 单点构造（方便测试与即时判型）；默认视为一次完整观测（[sampleTicks] = [MIN_BEV_TICKS]）。 */
        fun of(
            fuelPercent: Int? = null,
            avgOilL100: Float? = null,
            powerMode: Int? = null,
            forceCharge: Int? = null,
            socPercent: Int? = null,
            rangeEvKm: Int? = null,
            engineRpm: Double? = null,
            sampleTicks: Int = PowertrainDetector.MIN_BEV_TICKS,
        ): PowertrainEvidence {
            val fuelOk = fuelPercent != null && fuelPercent in 0..100
            val oilOk = avgOilL100 != null && avgOilL100 in 0f..40f
            return PowertrainEvidence(
                fuelPercentCount = if (fuelOk) 1 else 0,
                lastFuelPercent = if (fuelOk) fuelPercent else null,
                avgOilCount = if (oilOk) 1 else 0,
                lastAvgOil = if (oilOk) avgOilL100 else null,
                powerModeValues = if (powerMode != null && powerMode in 0..2) setOf(powerMode) else emptySet(),
                forceChargeValues = if (forceCharge == 0 || forceCharge == 1) setOf(forceCharge) else emptySet(),
                engineRpmMax = engineRpm,
                socValid = socPercent != null && socPercent in 0..100,
                rangeEvValid = rangeEvKm != null && rangeEvKm in 0..1500,
                sampleTicks = sampleTicks,
            )
        }
    }

    /** 窗口累加器：多次喂样本，只累计「有效字段出现过」。 */
        class Accumulator {
            private var fuelCount = 0
            private var lastFuel: Int? = null
            private var oilCount = 0
            private var lastOil: Float? = null
            private val modes = LinkedHashSet<Int>()
            private val forceCharges = LinkedHashSet<Int>()
            private var maxRpm: Double? = null
            private var engineSignals = 0
            private var socOk = false
            private var rangeOk = false
            private var ticks = 0
            private val keys = LinkedHashSet<String>()

            @Synchronized
            fun addSample(
                fuelPercent: Int? = null,
                avgOilL100: Float? = null,
                powerMode: Int? = null,
                forceCharge: Int? = null,
                socPercent: Int? = null,
                rangeEvKm: Int? = null,
                engineRpm: Double? = null,
                hasEngineSpecificKey: Boolean = false,
                observedKeys: Collection<String> = emptyList(),
            ) {
                ticks++
                if (fuelPercent != null && fuelPercent in 0..100) {
                    fuelCount++
                    lastFuel = fuelPercent
                    keys.add("3161/fuelPercent")
                }
                if (avgOilL100 != null && avgOilL100 in 0f..40f) {
                    oilCount++
                    lastOil = avgOilL100
                    keys.add("RE_AVERAGE_OIL_CONSUME")
                }
                if (powerMode != null && powerMode in 0..2) {
                    modes.add(powerMode)
                    keys.add("strCar1609")
                }
                if (forceCharge == 0 || forceCharge == 1) {
                    forceCharges.add(forceCharge)
                    keys.add("strCar1621")
                }
                if (engineRpm != null && engineRpm >= 0.0) {
                    maxRpm = maxOf(maxRpm ?: 0.0, engineRpm)
                }
                if (hasEngineSpecificKey || (engineRpm != null && engineRpm > 0.0)) {
                    engineSignals++
                }
                if (socPercent != null && socPercent in 0..100) socOk = true
                if (rangeEvKm != null && rangeEvKm in 0..1500) rangeOk = true
                keys.addAll(observedKeys)
            }

            @Synchronized
            fun build(): PowertrainEvidence = PowertrainEvidence(
                fuelPercentCount = fuelCount,
                lastFuelPercent = lastFuel,
                avgOilCount = oilCount,
                lastAvgOil = lastOil,
                powerModeValues = modes.toSet(),
                forceChargeValues = forceCharges.toSet(),
                engineRpmMax = maxRpm,
                engineSignalCount = engineSignals,
                socValid = socOk,
                rangeEvValid = rangeOk,
                sampleTicks = ticks,
                observedKeys = keys.toList(),
            )
        }
}

/** 一次判型裁决结果；`type == UNKNOWN` 时 `reason` 说明为什么不能下结论。 */
data class PowertrainDecision(
    val type: PowertrainType,
    val source: PowertrainSource,
    val score: Int,
    val decidedAtMs: Long,
    val evidenceSummary: String,
    val reason: String = "",
) {
    val isDecisive: Boolean get() = type != PowertrainType.UNKNOWN

    fun toState(): PowertrainState = PowertrainState(type, source, decidedAtMs, evidenceSummary)
}

/**
 * 动力类型判型器（纯 JVM，零 Android 依赖）。
 */
object PowertrainDetector {

    const val REEV_THRESHOLD = 15

    /** 允许自动判 BEV 的最低采样拍数（13s 窗口每秒一拍正常 12~13 拍；拍数太少说明采集不稳定，判 UNKNOWN）。 */
    const val MIN_BEV_TICKS = 6

    private const val W_FUEL_FIRST = 15
    private const val W_OIL_FIRST = 10
    private const val OIL_BASELINE_BONUS = 5
    private const val W_ENGINE = 15
    private const val W_POWER_MODE = 3
    private const val W_FORCE_CHARGE = 4

    /** 计算窗口内的增程证据总分。 */
    fun score(ev: PowertrainEvidence): Int {
        var total = 0
        if (ev.hasFuelPercent) {
            total += W_FUEL_FIRST + min((ev.fuelPercentCount - 1).coerceAtLeast(0), 5) * 2
        }
        if (ev.hasAvgOil) {
            val baselineBonus = if (ev.socValid || ev.rangeEvValid) OIL_BASELINE_BONUS else 0
            total += W_OIL_FIRST + baselineBonus + min((ev.avgOilCount - 1).coerceAtLeast(0), 2)
        }
        if (ev.hasEngineSignal) total += W_ENGINE
        if (ev.validPowerMode != null) total += W_POWER_MODE
        if (ev.validForceCharge != null) total += W_FORCE_CHARGE
        return total
    }

    /**
     * 本地窗口裁决：
     * - `score >= 15` 且至少一条强增程证据 → `REEV`
     * - `score == 0`（完全没有任何有效增程证据，连孤立的弱键都没有）、基线健康且采样拍数达标 → `BEV`
     * - 其余（孤立弱证据、疑似休眠/通道没通、拍数不足）→ `UNKNOWN`
     */
    fun decideLocal(ev: PowertrainEvidence, nowMs: Long, requestedSource: PowertrainSource = PowertrainSource.LOCAL_AUTO): PowertrainDecision {
        val s = score(ev)
        val summary = "score=$s " + ev.summary()
        val healthyBaseline = ev.socValid || ev.rangeEvValid
        val type = when {
            ev.hasStrongReevEvidence && s >= REEV_THRESHOLD -> PowertrainType.REEV
            s == 0 && healthyBaseline && ev.sampleTicks >= MIN_BEV_TICKS -> PowertrainType.BEV
            else -> PowertrainType.UNKNOWN
        }
        val reason = when (type) {
            PowertrainType.REEV -> "检测到明确燃油/发动机证据（$s 分）"
            PowertrainType.BEV -> "完整窗口无燃油/保电/模式证据，且 SOC/续航读数健康"
            else -> when {
                !ev.hasStrongReevEvidence && s > 0 -> "只有孤立弱证据（strCar1609/1621，共 $s 分），不足以判增程"
                !healthyBaseline -> "窗口内未采到有效 SOC 或续航（车辆可能休眠或信号通道未就绪）"
                s == 0 && ev.sampleTicks < MIN_BEV_TICKS -> "有效采样拍数不足（${ev.sampleTicks}/$MIN_BEV_TICKS 拍），不足以判纯电"
                else -> "增程证据分数不足（$s 分）"
            }
        }
        return PowertrainDecision(type, requestedSource, s, nowMs, summary, reason)
    }

    /**
     * 本地窗口判出 BEV 后的云端原始 key 交叉校验（纯 JVM 可单测）。
     *
     * 静止的增程车在 13s 窗口内可能没有任何燃油/油耗低频事件推送，
     * 仅靠「本地窗口零增程证据 + 基线健康」会误判纯电。
     * 若此时云端原始 signalMap 已明确含有效燃油字段（3235/3256/3259），
     * 说明这台车实际是增程，**撤销 BEV 结论转为 UNKNOWN**（不直接判增程，
     * 因为云端可能是旧缓存，交给确认卡 / 云端辅助让用户确认更稳）。
     */
    fun crossCheckBevWithCloud(local: PowertrainDecision, rawCloud: Map<String, Any?>?): PowertrainDecision {
        if (local.type != PowertrainType.BEV) return local
        if (rawCloud.isNullOrEmpty()) return local
        fun num(key: String): Double? = rawCloud[key]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()
        val fuelPct = num("3235")
        val fuelKm1 = num("3256")
        val fuelKm2 = num("3259")
        val fuelEvidence = (fuelPct != null && fuelPct in 0.0..100.0) ||
            (fuelKm1 != null && fuelKm1 >= 0) ||
            (fuelKm2 != null && fuelKm2 >= 0)
        if (fuelEvidence) {
            return local.copy(
                type = PowertrainType.UNKNOWN,
                evidenceSummary = local.evidenceSummary + " | 云端原始信号含燃油字段(3235/3256/3259)",
                reason = "本地窗口未见燃油证据，但云端原始信号含油量/燃油续航字段，疑似增程，已转为未判定以免误判纯电",
            )
        }
        val evKm1 = num("3257")
        val evKm2 = num("3260")
        val evEvidence = (evKm1 != null && evKm1 >= 0) || (evKm2 != null && evKm2 >= 0)
        if (!rawCloud.keys.any { it in CLOUD_FUEL_KEYS } && evEvidence) {
            return local.copy(
                evidenceSummary = local.evidenceSummary + " | 云端原始信号交叉确认纯电",
                reason = local.reason + "（云端原始信号交叉确认）",
            )
        }
        return local
    }

    /**
     * 云端原始 `signalMap` 辅助判型。
     *
     * **铁律**：只看原始 key `3235` / `3256` / `3259` 是否存在，**绝不使用 `Snap.fuel`**
     * （`EnergyCloud` 内部在 `3235` 缺失时会按 `fuelKm / 649` 反推 `fuel`，拿它判型会误判）。
     * 网络失败 / 空 map / 未登录 → `UNKNOWN`，绝不把失败当成纯电。
     */
    fun decideFromCloudRaw(raw: Map<String, Any?>?, nowMs: Long): PowertrainDecision {
        if (raw.isNullOrEmpty()) {
            return PowertrainDecision(PowertrainType.UNKNOWN, PowertrainSource.CLOUD_AUTO, 0, nowMs, "", "云端返回为空或未登录/网络失败")
        }
        fun num(key: String): Double? = raw[key]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()

        val fuelPct = num("3235")
        val fuelKm1 = num("3256")
        val fuelKm2 = num("3259")
        val evKm1 = num("3257")
        val evKm2 = num("3260")

        val fuelPctOk = fuelPct != null && fuelPct in 0.0..100.0
        val fuelKmOk = (fuelKm1 != null && fuelKm1 >= 0) || (fuelKm2 != null && fuelKm2 >= 0)
        val evKmPresent = (evKm1 != null && evKm1 >= 0) || (evKm2 != null && evKm2 >= 0)

        val summary = buildString {
            append("云端原始key: ")
            append("3235=${raw["3235"] ?: "无"} ")
            append("3256=${raw["3256"] ?: "无"} ")
            append("3259=${raw["3259"] ?: "无"} ")
            append("3257=${raw["3257"] ?: "无"} ")
            append("3260=${raw["3260"] ?: "无"}")
        }

        val type = when {
            fuelPctOk || fuelKmOk -> PowertrainType.REEV
            !raw.keys.any { it in CLOUD_FUEL_KEYS } && evKmPresent -> PowertrainType.BEV
            else -> PowertrainType.UNKNOWN
        }
        val reason = when (type) {
            PowertrainType.REEV -> "云端原始信号含油量/燃油续航字段（3235/3256/3259）"
            PowertrainType.BEV -> "云端无 3235/3256/3259，且存在纯电续航（3257/3260）"
            else -> "云端未返回可判型的能量信号（不含纯电续航 3257/3260）"
        }
        return PowertrainDecision(type, PowertrainSource.CLOUD_AUTO, if (type != PowertrainType.UNKNOWN) REEV_THRESHOLD else 0, nowMs, summary, reason)
    }

    private val CLOUD_FUEL_KEYS = setOf("3235", "3256", "3259")
}
