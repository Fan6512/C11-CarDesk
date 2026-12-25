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
