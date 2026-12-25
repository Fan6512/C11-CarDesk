package com.cardesk.launcher.vehicle.powertrain

/**
 * 动力类型持久化与优先级规则（纯 JVM，可单测）。
 *
 * 优先级铁律：`MANUAL > CLOUD_AUTO > LOCAL_AUTO`。
 * - `MANUAL` 不会被后台自动识别偷偷改掉；
 * - 用户**主动点击**「重新自动识别 / 云端辅助识别」且结果明确（非 `UNKNOWN`）时，
 *   才允许用自动/云端结果覆盖当前值（含覆盖旧的手动值）；
 * - 识别结果为 `UNKNOWN` 时永远保持原值不变。
 */
class PowertrainStore(private val kv: KeyValue) {

    interface KeyValue {
        fun getString(key: String, def: String): String
        fun putString(key: String, value: String)
        fun getLong(key: String, def: Long): Long
        fun putLong(key: String, value: Long)
    }

    /** 内存态缓存，保证多次同步读取一致；[load] 从 KV 恢复。 */
    @Volatile
    private var cached: PowertrainState = loadFromKv()

    private var revision = 0L

    @Synchronized
    fun revision(): Long = revision

    @Synchronized
    fun current(): PowertrainState = cached

    @Synchronized
    fun reload(): PowertrainState {
        cached = loadFromKv()
        revision++
        return cached
    }

    private fun loadFromKv(): PowertrainState {
        val type = PowertrainType.fromStorage(kv.getString(KEY_TYPE, PowertrainType.UNKNOWN.storageId))
        var source = PowertrainSource.fromStorage(kv.getString(KEY_SOURCE, PowertrainSource.NONE.storageId))
        if (type == PowertrainType.UNKNOWN) source = PowertrainSource.NONE
        if (type != PowertrainType.UNKNOWN && source == PowertrainSource.NONE) {
            source = PowertrainSource.LOCAL_AUTO
        }
        return PowertrainState(
            type = type,
            source = source,
            decidedAtMs = kv.getLong(KEY_DECIDED_AT, 0L),
            evidenceSummary = kv.getString(KEY_EVIDENCE, ""),
        )
    }

    /** 用户手动选择纯电/增程（最高优先级，立即生效）。 */
    @Synchronized
    fun setManual(type: PowertrainType, nowMs: Long, note: String = "用户在界面手动选择"): PowertrainState? {
        if (type == PowertrainType.UNKNOWN) return null
        return save(PowertrainState(type, PowertrainSource.MANUAL, nowMs, note))
    }

    /**
     * 应用一次自动/云端识别结果。
     *
     * @param userInitiated true 表示用户明确点了「重新本地识别」或「云端辅助识别」。
     * @return 实际生效的状态（若结果被规则忽略，返回原状态）。
     */
    @Synchronized
    fun applyAuto(decision: PowertrainDecision, userInitiated: Boolean, expectedRevision: Long = revision): PowertrainState {
        val cur = cached
        if (expectedRevision != revision) return cur
        if (!decision.isDecisive) return cur
        if (decision.source != PowertrainSource.LOCAL_AUTO && decision.source != PowertrainSource.CLOUD_AUTO) {
            return cur
        }
        if (cur.source == PowertrainSource.MANUAL && !userInitiated) return cur
        if (!userInitiated) {
            // 后台自动识别不得降级已有更高优先级的结果
            if (cur.type != PowertrainType.UNKNOWN && cur.source.priority > decision.source.priority) return cur
        }
        return save(decision.toState())
    }

    /** 重置为未判定（仅设置页「清除判型」调试用；不动其它设置）。 */
    @Synchronized
    fun resetToUnknown(nowMs: Long) {
        save(PowertrainState(PowertrainType.UNKNOWN, PowertrainSource.NONE, nowMs, "已重置为未判定"))
    }

    private fun save(next: PowertrainState): PowertrainState {
        cached = next
        revision++
        kv.putString(KEY_TYPE, next.type.storageId)
        kv.putString(KEY_SOURCE, next.source.storageId)
        kv.putLong(KEY_DECIDED_AT, next.decidedAtMs)
        kv.putString(KEY_EVIDENCE, next.evidenceSummary)
        return next
    }

    companion object {
        const val KEY_TYPE = "powertrain_type"
        const val KEY_SOURCE = "powertrain_source"
        const val KEY_DECIDED_AT = "powertrain_decided_at"
        const val KEY_EVIDENCE = "powertrain_evidence"
    }
}
