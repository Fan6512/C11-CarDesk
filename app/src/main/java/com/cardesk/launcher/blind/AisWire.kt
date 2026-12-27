package com.cardesk.launcher.blind

internal object AisWire {
    const val START = 1
    const val STOP = 2
    const val ACK = 3
    const val READY = 4
    const val FRAME = 5
    const val FAILED = 6
    const val RELEASE = 8
    const val FINISHED = 9
    const val BOTH = 0x1aL
    const val LIMIT = 15_000L
    const val STOP_LIMIT = 4_500L

    fun remaining(deadline: Long, now: Long): Long? {
        if (now < 0 || deadline <= now) return null
        return (deadline - now).takeIf { it <= LIMIT }
    }
}

/** Main-looper-only ownership within :ais839; not an OEM resource reservation.
 * An ambiguous close quarantines this whole process, not just a Service instance. */
internal class AisWorkerSlot<T : Any> {
    var current: T? = null
        private set

    private var quarantined = false

    fun reserve(worker: T): Boolean {
        if (current != null) return false
        current = worker
        return true
    }

    fun finish(worker: T, clean: Boolean): Boolean {
        if (current !== worker || quarantined) return false
        if (clean) current = null else quarantined = true
        return true
    }
}

/** All three local cleanup steps run even when an earlier one fails.
 * Retain their individual outcomes; a successful native close is not proof of local cleanup. */
internal class AisLocalCleanup private constructor(
    safe: Boolean,
    val unmapResult: Result<Unit>,
    val nativeResult: Result<Int>,
    val memoryResult: Result<Unit>,
) {
    val releaseCode = nativeResult.getOrDefault(-1)
    val clean = safe && unmapResult.isSuccess && releaseCode == 0 && memoryResult.isSuccess

    companion object {
        fun complete(safe: Boolean, unmap: () -> Unit, nativeClose: () -> Int,
                     memoryClose: () -> Unit) = AisLocalCleanup(safe,
            runCatching(unmap), runCatching(nativeClose), runCatching(memoryClose))
    }
}

/** One instance per private reply Binder. Death or timeout cannot synthesize either receipt. */
internal class AisReceipts {
    private var released: Boolean? = null
    private var finished = false
    var confirmed = false
        private set

    fun release(code: Int) {
        check(!finished && released == null)
        released = code == 0
    }

    fun finish(clean: Int) {
        check(!finished)
        finished = true
        confirmed = released == true && clean == 1
    }
}
