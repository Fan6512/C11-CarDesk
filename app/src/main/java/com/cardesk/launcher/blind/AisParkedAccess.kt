package com.cardesk.launcher.blind

/** Passive Android/OEM observations. NONE of these values is a hardware reservation. */
internal enum class AroundObservation {
    VISIBLE, HIDDEN, UNKNOWN;

    companion object {
        private val component = Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+")
        fun fromComponents(marker: String?, focused: String?, resumed: String?): AroundObservation {
            fun name(raw: String?): String? = raw?.trim()?.let {
                if (it.startsWith("ComponentInfo{") && it.endsWith("}")) it.substring(14, it.length - 1) else it
            }?.takeIf(component::matches)?.substringBefore('/')
            val packages = listOf(name(focused), name(resumed))
            if (marker == "1" || packages.any { it == "com.leapmotor.cameraaround" || it == "com.leapmotor.fct" })
                return VISIBLE
            return if (marker == "0" && packages.all { it != null }) HIDDEN else UNKNOWN
        }
    }
}

/** All observations use elapsed realtime; origin timestamps, not the time a cache is read.
 * Epoch must change on every veto, gap or source reset, including while a grant is in flight. */
internal data class AisParkedEvidence(
    val epoch: Long, val oldestMs: Long, val newestMs: Long,
    val confirmedGear: Char?,
    val around: AroundObservation, val recorderIdle: Boolean?,
    val parkedSinceMs: Long, val gearObservedMs: Long
) {
    companion object {
        const val MAX_AGE_MS = 500L
        const val PARK_STABLE_MS = 700L // MOD92 requires multiple stable observations
    }
    fun allows(now: Long): Boolean =
        epoch >= 0 && oldestMs >= 0 && oldestMs <= newestMs && newestMs <= now &&
            now - oldestMs <= MAX_AGE_MS && confirmedGear == 'P' &&
            parkedSinceMs >= 0 && gearObservedMs in oldestMs..newestMs &&
            gearObservedMs - parkedSinceMs >= PARK_STABLE_MS &&
            around == AroundObservation.HIDDEN && recorderIdle == true
}

/** Feed only from trusted, independently timestamped source events, never a getter that
 * restamps cached values. A watcher reset/disconnect must call invalidate(). No periodic
 * poll can prove exclusive access; this feed only supplies vetoes to a real reservation. */
internal class AisParkedObservations(private val now: () -> Long) {
    private var gear: Char? = null
    private var parkedSince = -1L
    private var around = AroundObservation.UNKNOWN
    private var recorder: Boolean? = null
    private var epoch = 0L
    private var resetAt = -1L
    private val stamps = LongArray(3) { -1L }
    private val current = BooleanArray(3)

    @Synchronized fun invalidate() {
        epoch++
        resetAt = maxOf(resetAt, now())
        current.fill(false)
        parkedSince = -1L
        // Retain high-water marks: a replay from before disconnect cannot restore evidence.
    }

    private fun update(index: Int, stamp: Long, permitted: Boolean): Boolean {
        val time = now()
        val previous = stamps[index]
        if (stamp < 0 || stamp <= resetAt || stamp > time || time - stamp > AisParkedEvidence.MAX_AGE_MS || stamp < previous) {
            epoch++
            current[index] = false
            return false
        }
        if (stamp == previous) {
            // Replays never extend lifetimes or undo a veto at the same timestamp.
            if (!permitted && current[index]) { epoch++; current[index] = false }
            return false
        }
        if (!permitted || (previous >= 0 && time - previous > AisParkedEvidence.MAX_AGE_MS)) epoch++
        stamps[index] = stamp
        current[index] = permitted
        return true
    }

    /** verified is a trusted, normalized OEM profile reading. A second available source can
     * veto it; R always vetoes. Never infer P from ACTIVE, display strings or a missing channel. */
    @Synchronized fun gear(verified: Char?, corroborating: Char?, stamp: Long) {
        val before = epoch
        val wasParked = current[0]
        val accepted = update(0, stamp, verified == 'P' && (corroborating == null || corroborating == 'P'))
        if (accepted) gear = verified
        if (!current[0]) parkedSince = -1L
        else if (accepted && (!wasParked || before != epoch)) parkedSince = stamp
    }

    @Synchronized fun around(marker: String?, focused: String?, resumed: String?, stamp: Long) {
        val observed = AroundObservation.fromComponents(marker, focused, resumed)
        if (update(1, stamp, observed == AroundObservation.HIDDEN)) around = observed
    }

    @Synchronized fun recorder(idle: Boolean?, stamp: Long) {
        if (update(2, stamp, idle == true)) recorder = idle
    }

    @Synchronized fun snapshot(): AisParkedEvidence? {
        if (!current.all { it } || parkedSince < 0 ||
            stamps[0] - parkedSince < AisParkedEvidence.PARK_STABLE_MS) return null
        return AisParkedEvidence(epoch, stamps.min(), stamps.max(), gear, around, recorder,
            parkedSince, stamps[0])
    }
}

/** Only a verified OEM coordinator for the actual camera resources may implement this port.
 * A local mutex, package signature, inactive window or READY/FINISHED is not such a coordinator. */
internal fun interface AisAuthority {
    /** Atomic OEM revocable reservation for the very resources used by the capture worker.
     * An authorized session/handle can be the grant; a second independent camera open cannot
     * inherit it without a verified OEM contract. OEM precedence must be enforced by the provider.
     * Arm and correlate loss/health notifications (or a verified equivalent) before exposing a
     * Grant, including loss in flight.
     * null = definite denial with NO claim; an ambiguous open, timeout or transport loss must throw. */
    fun reserve(): Grant?

    interface Grant {
        /** Bounded, thread safe. Loss or loss of observation is irreversible for this session,
         * even if a subsequent event reports recovery (ABA). Never infer ownership from no events. */
        fun stillOwned(): Boolean
        /** True only for positive OEM handback acknowledgement for this exact reservation.
         * Do not retry a consumed native handle or infer handback from local handle disposal. */
        fun returnConfirmed(): Boolean
    }
}

/** One lease per explicit click. Null authority means no Access is offered. No real OEM port is
 * declared on the 839 target yet. Supply nonblocking, coherent snapshots from trusted sources only. */
internal class AisParkedAccess private constructor(
    private val target: () -> Boolean, private val snapshot: () -> AisParkedEvidence?,
    private val now: () -> Long, private val authority: AisAuthority
) {
    companion object {
        fun verified(target: () -> Boolean, snapshot: () -> AisParkedEvidence?,
                     now: () -> Long, authority: AisAuthority?): AisParkedAccess? =
            authority?.let { AisParkedAccess(target, snapshot, now, it) }
    }

    fun confirmedC11() = target()
    fun newLease(): AisSession.Lease = object : AisSession.Lease {
        private var attempted = false
        private var grant: AisAuthority.Grant? = null
        private var epoch = -1L
        private var revoked = false
        private var released = false

        private fun eligible(): AisParkedEvidence? =
            if (target()) snapshot()?.takeIf { it.allows(now()) } else null

        @Synchronized override fun acquire(): Boolean {
            check(!attempted)
            attempted = true
            epoch = eligible()?.epoch ?: return false
            grant = authority.reserve() ?: return false
            // No fallible work between receiving the token and reporting a claim. Even if
            // state changed inside reserve(), the caller must now perform handback.
            return true
        }

        @Synchronized override fun parkedAndClear(): Boolean {
            val token = grant ?: return false
            if (revoked || released) return false
            val valid = try {
                eligible()?.epoch == epoch && token.stillOwned()
            } catch (_: Exception) { false }
            if (!valid) revoked = true
            return valid
        }

        @Synchronized override fun releaseConfirmed(): Boolean {
            val token = grant ?: return false
            if (released) return false
            released = true
            return token.returnConfirmed()
        }
    }
}
