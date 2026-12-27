package com.cardesk.launcher.vehicle.signal

/**
 * 信号来源标识与梯级优先级。
 *
 * `tierRank` 只在**同为本地新鲜信号**时比较（P0-a 底座 > P0-b 本地补充）；
 * 只要本地候选过期/缺失，才轮到云端候选（P2）。
 */
enum class SignalOrigin(val label: String, val isLocal: Boolean, val tierRank: Int) {
    PRIVILEGE_LIVE("底座实时", true, 4),
    PRIVILEGE_SETTINGS("底座设置", true, 3),
    LOCAL_LOG("本地日志", true, 2),
    SETTINGS_GLOBAL("系统设置", true, 2),
    UDS_BMS("BMS诊断", true, 1),
    CLOUD("云端辅助", false, 0),
}

/** 带三元组（value, source, timestampMs）的信号值。 */
data class SignalValue<T>(
    val value: T,
    val source: SignalOrigin,
    val timestampMs: Long,
) {
    fun ageMs(nowMs: Long): Long = (nowMs - timestampMs).coerceAtLeast(0L)
}

/** 融合层维护的信号字段与各自新鲜度阈值（毫秒）。 */
enum class SignalKey(val staleMs: Long) {
    SOC_PERCENT(15_000L),
    SOC_PRECISE(15_000L),
    RANGE_EV_KM(60_000L),
    FUEL_PERCENT(60_000L),
    FUEL_RANGE_KM(60_000L),
    COMBINED_RANGE_KM(60_000L),
    AVG_OIL_L100(60_000L),
    AVG_KWH(60_000L),
    CHARGING(30_000L),
    GEAR(15_000L),
    SPEED_KMH(15_000L),
    // Read-only C11 measurements, with individual event times.
    OUTSIDE_TEMP_C(60_000L), INSIDE_TEMP_C(60_000L), ODOMETER_KM(300_000L),
    PACK_VOLT_V(15_000L), PACK_AMP_A(15_000L),
    TIRE_FL_KPA(60_000L), TIRE_FR_KPA(60_000L), TIRE_RL_KPA(60_000L), TIRE_RR_KPA(60_000L),
    TIRE_FL_TEMP_C(60_000L), TIRE_FR_TEMP_C(60_000L), TIRE_RL_TEMP_C(60_000L), TIRE_RR_TEMP_C(60_000L),
    ;

    companion object {
        val TIRE_PRESSURES = listOf(TIRE_FL_KPA, TIRE_FR_KPA, TIRE_RL_KPA, TIRE_RR_KPA)
        val TIRE_TEMPERATURES = listOf(TIRE_FL_TEMP_C, TIRE_FR_TEMP_C, TIRE_RL_TEMP_C, TIRE_RR_TEMP_C)
    }

    /** UDS SOC 60s 低频采样单独给 90s 窗口；其它本地信号仍遵守字段 TTL。 */
    fun staleMsFor(source: SignalOrigin): Long =
        if (this == SOC_PERCENT && source == SignalOrigin.UDS_BMS) 90_000L else staleMs
}

/**
 * 信号融合仲裁引擎（纯 JVM，零 Android 依赖，可单测）。
 *
 * 铁律（`docs/02` §1.3）：
 * 1. 本地新鲜值永不降级给云端旧值（哪怕云端值更「新」或刚刷新回来，只要本地未过期，本地优先）；
 * 2. 只有本地为 null / 过期超过 [SignalKey.staleMs] 时，才采用未过期云端兜底值；
 * 3. 无效值（越界 / 负数哨兵 / null）在写入时直接拒绝，绝不回填；
 * 4. 同一来源只接受时间戳不回退的写入（防异步乱序覆盖新值）。
 */
class SignalFusionEngine(
    /** 云端兜底值自身的最大允许年龄（超过则视为陈旧缓存，不用于实时显示）。 */
    private val cloudMaxAgeMs: Long = DEFAULT_CLOUD_MAX_AGE_MS,
) {
    private val entries = HashMap<SignalKey, MutableMap<SignalOrigin, SignalValue<Any>>>()
    private val localMotionVetoAt = HashMap<SignalKey, Long>()

    /** Explicit unknown gear outranks earlier local-log observations, not other established sources. */
    @Synchronized internal fun vetoLocalMotion(key: SignalKey, timestamp: Long) {
        if (key !in setOf(SignalKey.GEAR, SignalKey.SPEED_KMH) ||
            timestamp <= 0L || timestamp < (localMotionVetoAt[key] ?: 0L)) return
        localMotionVetoAt[key] = timestamp
        val map = entries[key] ?: return
        if ((map[SignalOrigin.LOCAL_LOG]?.timestampMs ?: 0L) <= timestamp) map.remove(SignalOrigin.LOCAL_LOG)
    }

    // Same owner/clock as the fusion engine, but never part of resolve() or historical
    // trusted display. The 839 bottom-layer gear/speed contract has not been calibrated.
    private val privilegeDisplay = HashMap<SignalKey, SignalValue<Any>>()
    private val privilegeFieldFences = HashMap<SignalKey, Long>()
    private var privilegeSnapshotAt = 0L
    private var privilegeInvalidatedAt = 0L

    /** Replace (not merge) one actual live-snapshot; absent/unknown fields are vetoes. */
    @Synchronized
    internal fun replacePrivilegeLive(snapshot: PrivilegeLiveSchema.Snapshot?, receivedAt: Long): Boolean {
        // Unversioned flat/settings responses previously entered trusted fusion without source age.
        // Neither is an authority for the known snapshot protocol; remove only these origins.
        for (map in entries.values) {
            map.remove(SignalOrigin.PRIVILEGE_LIVE)
            map.remove(SignalOrigin.PRIVILEGE_SETTINGS)
        }
        if (snapshot == null || snapshot.at <= privilegeSnapshotAt || snapshot.at <= privilegeInvalidatedAt ||
            snapshot.at > receivedAt) {
            privilegeDisplay.clear()
            privilegeInvalidatedAt = maxOf(privilegeInvalidatedAt, receivedAt, privilegeSnapshotAt)
            return false
        }
        privilegeSnapshotAt = snapshot.at
        for (key in listOf(SignalKey.GEAR, SignalKey.SPEED_KMH)) {
            val candidate = snapshot.display[key]
            val previous = privilegeDisplay[key]
            val fence = maxOf(privilegeInvalidatedAt, privilegeFieldFences[key] ?: 0L)
            if (candidate == null || candidate.timestampMs <= fence ||
                candidate.source != SignalOrigin.PRIVILEGE_LIVE ||
                candidate.timestampMs !in 1L..snapshot.at ||
                receivedAt - candidate.timestampMs > key.staleMs ||
                !isValid(key, candidate.value) ||
                (previous != null && (candidate.timestampMs < previous.timestampMs ||
                    (candidate.timestampMs == previous.timestampMs && candidate.value != previous.value)))) {
                privilegeDisplay.remove(key)
                privilegeFieldFences[key] = maxOf(fence, snapshot.at)
            } else {
                privilegeDisplay[key] = candidate
            }
        }
        return true
    }

    /** UI-only fallback, and only if every existing trusted source is unavailable. */
    @Synchronized
    internal fun resolveForDisplay(key: SignalKey, now: Long): SignalValue<Any>? =
        resolve(key, now) ?: privilegeDisplay[key]?.takeIf {
            it.timestampMs in 1L..now && now - it.timestampMs <= key.staleMs
        }


    // Only lock-free predicates here: never enter the session monitor from the engine.
    private var cloudLease: java.util.function.BooleanSupplier? = null

    @Synchronized
    internal fun bindCloud(lease: java.util.function.BooleanSupplier): Boolean {
        if (!lease.asBoolean) return false
        expireCloud()
        cloudLease = lease
        return true
    }

    private fun expireCloud() {
        if (cloudLease?.asBoolean == false) clearSource(SignalOrigin.CLOUD)
    }

    /** Display only. Never used by resolve(), automation or powertrain detection. */
    @Synchronized
    internal fun lastLocalDisplay(key: SignalKey, now: Long): Any? {
        if (key !in setOf(SignalKey.GEAR, SignalKey.SOC_PERCENT, SignalKey.AVG_OIL_L100)) return null
        return entries[key]?.values?.filter { it.source.isLocal &&
            now - it.timestampMs in (key.staleMsFor(it.source) + 1)..300_000L
        }?.maxByOrNull { it.timestampMs }?.value
    }

    /** 写入一条观测值。返回是否被接受（非法值或同来源更旧的值返回 false）。 */
    @Synchronized
    fun <T> offer(key: SignalKey, value: T?, source: SignalOrigin, timestampMs: Long): Boolean {
        if (value == null || !isValid(key, value) || timestampMs <= 0L) return false
        if (source == SignalOrigin.LOCAL_LOG && timestampMs <= (localMotionVetoAt[key] ?: 0L)) return false
        val map = entries.getOrPut(key) { HashMap() }
        @Suppress("UNCHECKED_CAST")
        val v = value as Any
        val prev = map[source]
        if (prev != null && timestampMs < prev.timestampMs) return false
        map[source] = SignalValue(v, source, timestampMs)
        return true
    }

    /** 仲裁某字段在 [nowMs] 时刻应输出的值。 */
    @Synchronized
    fun resolve(key: SignalKey, nowMs: Long): SignalValue<Any>? {
        expireCloud()
        val map = entries[key] ?: return null
        val freshLocal = map.values.filter {
            it.source.isLocal &&
                // UDS is timestamped on this device, not an external clock.
                it.timestampMs <= nowMs + (if (it.source == SignalOrigin.UDS_BMS) 0L else CLOCK_SKEW_TOLERANCE_MS) &&
                nowMs - it.timestampMs <= key.staleMsFor(it.source)
        }
        if (freshLocal.isNotEmpty()) {
            return freshLocal.maxWithOrNull(
                compareBy<SignalValue<Any>> { it.source.tierRank }.thenBy { it.timestampMs },
            )
        }
        val freshCloud = map.values.filter {
            !it.source.isLocal && nowMs - it.timestampMs <= cloudMaxAgeMs && it.timestampMs <= nowMs + CLOCK_SKEW_TOLERANCE_MS
        }
        return freshCloud.maxByOrNull { it.timestampMs }
    }

    @Suppress("UNCHECKED_CAST")
    fun resolveTyped(key: SignalKey, nowMs: Long): SignalValue<Any>? = resolve(key, nowMs)

    fun resolveInt(key: SignalKey, nowMs: Long): SignalValue<Int>? {
        val v = resolve(key, nowMs) ?: return null
        val num = v.value as? Number ?: return null
        return SignalValue(num.toInt(), v.source, v.timestampMs)
    }

    fun resolveFloat(key: SignalKey, nowMs: Long): SignalValue<Float>? {
        val v = resolve(key, nowMs) ?: return null
        val num = v.value as? Number ?: return null
        return SignalValue(num.toFloat(), v.source, v.timestampMs)
    }

    fun resolveBool(key: SignalKey, nowMs: Long): SignalValue<Boolean>? {
        val v = resolve(key, nowMs) ?: return null
        val b = v.value as? Boolean ?: return null
        return SignalValue(b, v.source, v.timestampMs)
    }

    @Synchronized
    fun clearSource(source: SignalOrigin) {
        if (source == SignalOrigin.CLOUD) cloudLease = null
        if (source == SignalOrigin.PRIVILEGE_LIVE) {
            privilegeDisplay.clear()
            privilegeInvalidatedAt = maxOf(privilegeInvalidatedAt, privilegeSnapshotAt)
        }
        for (m in entries.values) m.remove(source)
    }

    @Synchronized
    fun resetAll() {
        entries.clear()
        localMotionVetoAt.clear()
        cloudLease = null
        privilegeDisplay.clear()
        privilegeFieldFences.clear()
        privilegeSnapshotAt = 0L
        privilegeInvalidatedAt = 0L
    }

    /** 诊断摘要：列出每个字段当前仲裁结果、来源与数据年龄。 */
    @Synchronized
    fun describe(nowMs: Long): String {
        val sb = StringBuilder()
        for (key in SignalKey.values()) {
            val resolved = resolve(key, nowMs)
            if (resolved == null) {
                sb.append(key.name).append(": --\n")
            } else {
                sb.append(key.name).append(": ").append(formatValue(resolved.value))
                    .append("  source=").append(resolved.source.label)
                    .append("  age=").append(resolved.ageMs(nowMs)).append("ms")
                    .append("  staleMs=").append(if (resolved.source.isLocal) key.staleMsFor(resolved.source) else cloudMaxAgeMs).append('\n')
            }
        }
        for ((key, candidate) in privilegeDisplay) {
            if (candidate.timestampMs in 1L..nowMs && nowMs - candidate.timestampMs <= key.staleMs) {
                sb.append(key.name).append(" (仅显示候选): ").append(formatValue(candidate.value))
                    .append("  source=").append(candidate.source.label)
                    .append("  age=").append(candidate.ageMs(nowMs)).append("ms\n")
            }
        }
        return sb.toString()
    }

    private fun formatValue(v: Any): String = when (v) {
        is Float -> String.format(java.util.Locale.US, "%.2f", v)
        else -> v.toString()
    }

    companion object {
        const val DEFAULT_CLOUD_MAX_AGE_MS = 5L * 60_000L
        private const val CLOCK_SKEW_TOLERANCE_MS = 10_000L

        fun isValid(key: SignalKey, value: Any): Boolean {
            return when (key) {
                SignalKey.SOC_PERCENT, SignalKey.FUEL_PERCENT ->
                    (value as? Number)?.let { it.toDouble() in 0.0..100.0 } == true
                SignalKey.AVG_OIL_L100 ->
                    (value as? Number)?.let { it.toDouble() in 0.0..40.0 } == true
                SignalKey.SOC_PRECISE, SignalKey.AVG_KWH ->
                    (value as? Number)?.let { it.toDouble() in 0.0..100.0 } == true
                SignalKey.RANGE_EV_KM, SignalKey.FUEL_RANGE_KM, SignalKey.COMBINED_RANGE_KM ->
                    (value as? Number)?.let { it.toDouble() in 0.0..1500.0 } == true
                SignalKey.SPEED_KMH ->
                    (value as? Number)?.let { it.toDouble() in 0.0..260.0 } == true
                SignalKey.OUTSIDE_TEMP_C -> (value as? Number)?.toDouble()?.let { it in -40.0..60.0 } == true
                SignalKey.INSIDE_TEMP_C -> (value as? Number)?.toDouble()?.let { it in -40.0..80.0 } == true
                SignalKey.ODOMETER_KM -> (value as? Number)?.toDouble()?.let { it in 0.0..2_000_000.0 } == true
                SignalKey.PACK_VOLT_V -> (value as? Number)?.toDouble()?.let { it in 1.0..900.0 } == true
                SignalKey.PACK_AMP_A -> (value as? Number)?.toDouble()?.let { it in -1000.0..1000.0 } == true
                SignalKey.TIRE_FL_KPA, SignalKey.TIRE_FR_KPA, SignalKey.TIRE_RL_KPA, SignalKey.TIRE_RR_KPA ->
                    (value as? Number)?.toDouble()?.let { it in 1.0..500.0 } == true
                SignalKey.TIRE_FL_TEMP_C, SignalKey.TIRE_FR_TEMP_C, SignalKey.TIRE_RL_TEMP_C, SignalKey.TIRE_RR_TEMP_C ->
                    (value as? Number)?.toDouble()?.let { it in -40.0..120.0 } == true
                SignalKey.CHARGING -> value is Boolean
                SignalKey.GEAR -> (value as? String)?.length == 1 && value[0].uppercaseChar() in "PRND"
            }
        }
    }
}
