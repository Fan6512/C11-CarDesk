package com.cardesk.launcher.vehicle.leap

internal enum class LogReadEvidence(val label: String) {
    NOT_TESTED("实际直读未验证"),
    READABLE("最近直读按判据可用"),
    DENIED("最近实际直读被明确拒绝"),
    UNCONFIRMED("最近实际直读未确认"),
}

/** Log permission is not evidence that logd actually exposes other processes' events. */
internal class LogReadBackoff(private val retryMs: Long = 60_000L) {
    private var lastGrant: Boolean? = null
    private var retryAt = 0L
    private var inFlight = false
    private var lastFailed = false
    private var observed = LogReadEvidence.NOT_TESTED
    private var retryRequested = false

    /** A real grant-state change or a deliberate manual check permits one new bounded probe. */
    @Synchronized fun begin(now: Long, grant: Boolean, manual: Boolean = false): Boolean {
        if ((lastGrant != null && lastGrant != grant) || manual) requestRetry()
        lastGrant = grant
        if (inFlight || now < retryAt) return false
        inFlight = true
        return true
    }

    @Synchronized fun finish(now: Long, success: Boolean) =
        finish(now, if (success) LogReadEvidence.READABLE else LogReadEvidence.UNCONFIRMED)

    @Synchronized fun finish(now: Long, evidence: LogReadEvidence) {
        check(inFlight)
        inFlight = false
        val success = evidence == LogReadEvidence.READABLE
        lastFailed = !success
        observed = if (retryRequested) LogReadEvidence.NOT_TESTED else evidence
        retryAt = if (success || retryRequested) 0L else now + retryMs
        retryRequested = false
    }

    @Synchronized fun requestRetry() {
        retryAt = 0L
        observed = LogReadEvidence.NOT_TESTED
        if (inFlight) retryRequested = true
    }

    @Synchronized fun lastProbeFailed(): Boolean = lastFailed

    @Synchronized fun evidence(): LogReadEvidence = observed

    @Synchronized fun observation(): String = observed.label
}
