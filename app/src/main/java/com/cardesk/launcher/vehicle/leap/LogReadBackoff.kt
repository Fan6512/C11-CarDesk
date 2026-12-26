package com.cardesk.launcher.vehicle.leap

/** Log permission is not evidence that logd actually exposes other processes' events. */
internal class LogReadBackoff(private val retryMs: Long = 60_000L) {
    private var lastGrant: Boolean? = null
    private var retryAt = 0L
    private var inFlight = false
    private var lastFailed = false
    private var probed = false
    private var retryRequested = false

    /** A real grant-state change or a deliberate manual check permits one new bounded probe. */
    @Synchronized fun begin(now: Long, grant: Boolean, manual: Boolean = false): Boolean {
        if ((lastGrant != null && lastGrant != grant) || manual) requestRetry()
        lastGrant = grant
        if (inFlight || now < retryAt) return false
        inFlight = true
        return true
    }

    @Synchronized fun finish(now: Long, success: Boolean) {
        check(inFlight)
        inFlight = false
        lastFailed = !success
        probed = true
        retryAt = if (success || retryRequested) 0L else now + retryMs
        retryRequested = false
    }

    @Synchronized fun requestRetry() {
        retryAt = 0L
        if (inFlight) retryRequested = true
    }

    @Synchronized fun lastProbeFailed(): Boolean = lastFailed

    @Synchronized fun observation(): String = when {
        !probed -> "未做直读验证"
        lastFailed -> "最近一次直读未确认"
        else -> "最近一次直读按现有判据可用"
    }
}
