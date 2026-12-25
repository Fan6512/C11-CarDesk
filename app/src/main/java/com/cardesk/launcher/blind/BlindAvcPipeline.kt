package com.cardesk.launcher.blind

import java.util.ArrayDeque

/**
 * One owned decoding-input session for either C11 protocol, with one teardown path.
 * This is the actual in-memory data path from arbitrary wire fragments to picture-delimited
 * encoded access-unit candidates; not an OEM source, Android codec, camera or display.
 * A reviewed source adapter must supply independently evidenced sample metadata, in record
 * order. A completed wire record without a corresponding sample is rejected. Terminal LPR1
 * records are control markers, not sampled media and never consume/manufacture sample proof.
 */
internal class BlindAvcPipeline private constructor(
    private val route: BlindEncodedInput.Route,
    private val input: BlindEncodedInput,
    private val ticket: BlindEncodedInput.Ticket,
) : AutoCloseable {
    data class SampleProof(val ordinal: Long, val sampledAtMs: Long)

    /** Independently evidenced producer metadata; synchronous, bounded and nonblocking. The record
     * is read-only to this adapter; take must identify its genuine sample, not timestamp receipt. */
    interface SourceProofs {
        fun take(route: BlindEncodedInput.Route, record: ByteArray): SampleProof?
        fun empty(): Boolean
    }

    sealed class Result {
        class Candidates(val units: List<BlindAvcPictureAssembler.AccessUnit>) : Result()
        object Ended : Result()
        object Rejected : Result()
    }

    private val framer = BlindWireFramer(route)
    private val nals = BlindAvcNalStream(input, ticket)
    private val aus = BlindAvcPictureAssembler(input, ticket)
    private val samples = ArrayDeque<SampleProof>()
    private var closed = false
    private var queuedMode = false
    private var trustedSource: SourceProofs? = null

    /** Offer independently sampled proofs before or alongside their data, never based on receipt time. */
    @Synchronized
    fun feed(
        bytes: ByteArray,
        nowMs: Long,
        evidence: BlindEncodedInput.Evidence,
        proofs: List<SampleProof> = emptyList(),
    ): Result = try {
        if (trustedSource != null) reject() else {
            queuedMode = true
            feedChecked(bytes, nowMs, evidence, proofs)
        }
    } catch (_: Exception) {
        reject()
    }

    /** Direct record-bound proof consumption for the owned input pump. Never mix queued/supplier modes. */
    @Synchronized
    fun feedFromSource(bytes: ByteArray, nowMs: Long, evidence: BlindEncodedInput.Evidence,
        source: SourceProofs): Result = try {
        if (closed || queuedMode || trustedSource != null && trustedSource !== source) reject() else {
            trustedSource = source
            feedChecked(bytes,nowMs,evidence,emptyList())
        }
    } catch (_: Exception) { reject() }

    private fun feedChecked(
        bytes: ByteArray,
        nowMs: Long,
        evidence: BlindEncodedInput.Evidence,
        proofs: List<SampleProof>,
    ): Result {
        if (closed || !input.alive(ticket, nowMs, evidence) ||
            proofs.size > 1024 - samples.size || proofs.any { it.ordinal < 0 || it.sampledAtMs < 0 }
        ) return reject()
        proofs.forEach(samples::addLast)
        val framed = framer.feed(bytes) as? BlindWireFramer.Result.Records ?: return reject()
        val complete = ArrayList<BlindAvcPictureAssembler.AccessUnit>()
        for (record in framed.records) {
            if (route == BlindEncodedInput.Route.RING_GRID &&
                BlindProtocol.parseLpr1Header(record)?.type == BlindProtocol.LPR1_TYPE_END
            ) {
                // Framer already validated END and absence of trailing bytes in this feed.
                if (!proofsEmpty()) return reject()
                close()
                return Result.Ended // Discard even earlier candidates in this terminal batch.
            }
            val source = trustedSource
            val sample = (if (source != null) source.take(route,record.copyOf()) else samples.pollFirst()) ?: return reject()
            val payload = input.accept(ticket, route, sample.ordinal, sample.sampledAtMs, nowMs,
                evidence, record) as? BlindEncodedInput.Result.Encoded ?: return reject()
            val units = nals.offer(payload, nowMs, evidence) as? BlindAvcNalStream.Result.Units ?: return reject()
            for (nal in units.units) {
                when (val unit = aus.offer(nal, nowMs, evidence)) {
                    is BlindAvcPictureAssembler.Result.Unit -> complete.add(unit.unit)
                    BlindAvcPictureAssembler.Result.Waiting -> Unit
                    BlindAvcPictureAssembler.Result.Rejected -> return reject()
                }
            }
        }
        return Result.Candidates(complete)
    }

    /** A candidate must be checked again at each later consumer boundary; it is not a decoded frame. */
    @Synchronized
    fun current(candidate: BlindAvcPictureAssembler.AccessUnit, nowMs: Long, evidence: BlindEncodedInput.Evidence): Boolean {
        return currentSample(candidate.ticket,candidate.sampledAtMs,nowMs,evidence)
    }

    @Synchronized
    internal fun currentSample(candidateTicket: BlindEncodedInput.Ticket, sampledAtMs: Long, nowMs: Long,
        evidence: BlindEncodedInput.Evidence): Boolean {
        if (closed || candidateTicket !== ticket) return false
        if (!input.sampleCurrent(ticket, sampledAtMs, nowMs, evidence)) {
            close()
            return false
        }
        return true
    }

    /** Poll even with no incoming bytes to revoke stale or lost authorization and incomplete data. */
    @Synchronized
    fun alive(nowMs: Long, evidence: BlindEncodedInput.Evidence): Boolean {
        if (closed || !input.alive(ticket, nowMs, evidence)) {
            close()
            return false
        }
        return true
    }

    /** EOF always revokes the ticket; incomplete bytes, missing LPR1 END or unused proofs are errors. */
    @Synchronized
    fun eof(): Result = try {
        if (closed || !proofsEmpty() || !framer.endOfInput()) reject() else {
            close(); Result.Ended
        }
    } catch (_: Exception) { reject() }

    private fun proofsEmpty() = samples.isEmpty() && (trustedSource?.empty() ?: true)

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        samples.clear()
        trustedSource = null
        framer.abort()
        nals.close()
        aus.close()
        input.close(ticket)
    }

    private fun reject(): Result {
        close()
        return Result.Rejected
    }

    companion object {
        /** Constructs only the offline logical pipeline, never starts or authorizes a vehicle source. */
        fun open(
            plan: BlindSourcePlan.Plan,
            route: BlindEncodedInput.Route,
            nowMs: Long,
            evidence: BlindEncodedInput.Evidence,
            sampleAgeLimitMs: Long,
        ): BlindAvcPipeline? {
            val input = BlindEncodedInput()
            val ticket = input.begin(plan, route, evidence, nowMs, sampleAgeLimitMs) ?: return null
            return BlindAvcPipeline(route, input, ticket)
        }
    }
}
