package com.cardesk.launcher.blind

import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * Shared bounded record decoder and session fence. This is an in-memory protocol layer, not a
 * video source or a permission broker. No socket, file, camera, device or Android API is used.
 * An independently reviewed adapter must supply a complete record, a genuine monotonic sample
 * time and source/session evidence; a receipt timestamp alone is not capture evidence.
 * Only encoded chunks emerge. A complete decoded picture and display freshness are NOT established.
 */
internal class BlindEncodedInput {
    enum class Route(val backend: BlindSourcePlan.Backend) {
        RING_GRID(BlindSourcePlan.Backend.C11_READ_ONLY_RING),
        LEFT_SIDE(BlindSourcePlan.Backend.LEGACY_PUSH_SIDES),
        RIGHT_SIDE(BlindSourcePlan.Backend.LEGACY_PUSH_SIDES),
    }

    // Identity, not an incrementing/reusable externally supplied identifier.
    class Ticket internal constructor(val route: Route)

    data class Evidence(
        val userSessionAuthorized: Boolean = false,
        val sourceLeaseConfirmed: Boolean = false,
        val originalCameraSafelyAvailable: Boolean = false,
        val captureTimeConfirmed: Boolean = false,
    ) {
        val valid: Boolean get() = userSessionAuthorized && sourceLeaseConfirmed &&
            originalCameraSafelyAvailable && captureTimeConfirmed
    }

    sealed class Result {
        // LPR1 data may span NAL boundaries; OEM payload is one NAL, not one decoded frame.
        class Encoded internal constructor(val ticket: Ticket, val bytes: ByteArray, val sampledAtMs: Long, val ordinal: Long) : Result()
        object End : Result()
        object StaleSession : Result()
        object Rejected : Result()
    }

    private companion object {
        // Conservative offline validation ceiling, not a proven vehicle/display latency target.
        const val MAX_SAMPLE_AGE_MS = 1_000L
    }

    private var active: Ticket? = null
    private var openedAtMs = 0L
    private var lastNowMs = 0L
    private var lastCheckedMs = 0L
    private var lastSampleMs = -1L
    private var lastOrdinal = -1L
    private var maxAgeMs = 0L

    /** Open a logical decoder only; this never opens or authorizes the actual vehicle source. */
    @Synchronized
    fun begin(plan: BlindSourcePlan.Plan, route: Route, evidence: Evidence, nowMs: Long, sampleAgeLimitMs: Long): Ticket? {
        active = null
        if (!plan.matched || plan.backend != route.backend || !evidence.valid ||
            nowMs < 0L || sampleAgeLimitMs !in 1L..MAX_SAMPLE_AGE_MS
        ) return null
        openedAtMs = nowMs
        lastNowMs = nowMs
        lastCheckedMs = nowMs
        lastSampleMs = -1L
        lastOrdinal = -1L
        maxAgeMs = sampleAgeLimitMs
        return Ticket(route).also { active = it }
    }

    @Synchronized
    fun close(ticket: Ticket) {
        if (active === ticket) active = null
    }

    /**
     * Do not retain decoded/encoded chunks past this session fence. The prospective UI must also
     * independently verify actual decoded frame freshness and permission; this is not a display permit.
     */
    @Synchronized
    fun current(ticket: Ticket, nowMs: Long, evidence: Evidence): Boolean =
        alive(ticket, nowMs, evidence) && lastSampleMs >= 0L

    /** An incomplete first record may remain a live session, but is never a presentable sample. */
    @Synchronized
    fun alive(ticket: Ticket, nowMs: Long, evidence: Evidence): Boolean {
        if (active !== ticket) return false
        if (!evidence.valid || nowMs < lastCheckedMs || nowMs - lastNowMs > maxAgeMs ||
            lastSampleMs >= 0L && nowMs - lastSampleMs > maxAgeMs
        ) {
            active = null
            return false
        }
        lastCheckedMs = nowMs
        return true
    }

    /** Validate the oldest byte sample of a derived unit, not only the latest transport record. */
    @Synchronized
    fun sampleCurrent(ticket: Ticket, sampledAtMs: Long, nowMs: Long, evidence: Evidence): Boolean {
        if (!current(ticket, nowMs, evidence)) return false
        if (sampledAtMs < openedAtMs || sampledAtMs > lastSampleMs || nowMs - sampledAtMs > maxAgeMs) {
            active = null
            return false
        }
        return true
    }

    /** Takes one complete in-memory transport record. The caller transfers ownership of its bytes. */
    @Synchronized
    fun accept(
        ticket: Ticket,
        route: Route,
        ordinal: Long,
        sampledAtMs: Long,
        nowMs: Long,
        evidence: Evidence,
        record: ByteArray,
    ): Result {
        if (active !== ticket) return Result.StaleSession
        if (route != ticket.route || !evidence.valid || nowMs < lastCheckedMs || nowMs - lastNowMs > maxAgeMs ||
            sampledAtMs < openedAtMs || sampledAtMs < lastSampleMs || sampledAtMs > nowMs ||
            nowMs - sampledAtMs > maxAgeMs || ordinal < 0L || ordinal <= lastOrdinal ||
            (lastOrdinal >= 0L && ordinal - lastOrdinal != 1L)
        ) return reject()
        val maxSize = when (route) {
            Route.RING_GRID -> BlindProtocol.LPR1_HEADER_BYTES + BlindProtocol.LPR1_MAX_FRAME_BYTES
            else -> BlindProtocol.OEM_ENVELOPE_HEADER_BYTES + BlindProtocol.OEM_ENVELOPE_MAX_PAYLOAD
        }
        if (record.isEmpty() || record.size > maxSize) return reject()

        val input = ByteArrayInputStream(record)
        val payload = try {
            when (route) {
                Route.RING_GRID -> when (val frame = BlindProtocol.readLpr1(input)) {
                    is BlindProtocol.Lpr1Frame.Data -> frame.payload
                    BlindProtocol.Lpr1Frame.End -> {
                        if (input.available() != 0) return reject()
                        active = null
                        return Result.End
                    }
                    else -> return reject()
                }
                else -> {
                    val nal = BlindProtocol.readOemEnvelope(input) ?: return reject()
                    val header = nal[0].toInt() and 0xff
                    // Single AVC NAL only: no forbidden bit or RTP aggregation/fragment envelope.
                    if ((header and 0x80) != 0 || (header and 0x1f) !in 1..23) return reject()
                    nal
                }
            }
        } catch (_: IOException) {
            return reject()
        }
        if (input.available() != 0) return reject()
        lastNowMs = nowMs
        lastCheckedMs = nowMs
        lastSampleMs = sampledAtMs
        lastOrdinal = ordinal
        return Result.Encoded(ticket, payload, sampledAtMs, ordinal)
    }

    private fun reject(): Result {
        active = null
        return Result.Rejected
    }
}
