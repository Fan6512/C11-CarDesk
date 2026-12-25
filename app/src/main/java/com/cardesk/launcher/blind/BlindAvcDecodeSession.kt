package com.cardesk.launcher.blind

/** A single synchronous codec owner. No callbacks, no rendering or actual source access.
 * The codec timestamp is a unique session-local association token; it is not an OEM PTS,
 * frame rate, capture proof or visual readiness. Never render these results directly. */
internal class BlindAvcDecodeSession private constructor(
    private val pipeline: BlindAvcPipeline,
    private val backend: () -> Backend,
) : AutoCloseable {
    interface Backend : AutoCloseable {
        fun start(config: BlindAvcPicture.Config)
        fun queue(bytes: ByteArray, ptsUs: Long): Boolean
        fun take(): Output?
    }
    data class Output(val ptsUs: Long, val decodedBytes: Int, val invalid: Boolean = false)
    internal class Sample(val ticket: BlindEncodedInput.Ticket, val sequence: Long, val sampledAtMs: Long,
        val untrustedOemSei: BlindAvcPicture.UntrustedOemSei?)
    class Decoded internal constructor(internal val sample: Sample, val decodedBytes: Int) {
        val sequence: Long get() = sample.sequence
        val sampledAtMs: Long get() = sample.sampledAtMs
        /** Raw optional source metadata, not the verified sample clock or codec association token. */
        val untrustedOemSei: BlindAvcPicture.UntrustedOemSei? get() = sample.untrustedOemSei
    }
    enum class Enqueue { Queued, Busy, Rejected }
    sealed class Drain {
        object Waiting : Drain()
        class Frame(val value: Decoded) : Drain()
        object Rejected : Drain()
    }
    private var codec: Backend? = null
    private var config: BlindAvcPicture.Config? = null
    private var next = 0L
    private var closed = false
    private val pending = LinkedHashMap<Long,Sample>()
    private var cleanup = false

    @Synchronized
    fun feed(bytes: ByteArray, now: Long, evidence: BlindEncodedInput.Evidence,
        proofs: List<BlindAvcPipeline.SampleProof> = emptyList()): BlindAvcPipeline.Result {
        if (!alive(now,evidence)) return BlindAvcPipeline.Result.Rejected
        val result = pipeline.feed(bytes,now,evidence,proofs)
        if (result !is BlindAvcPipeline.Result.Candidates) close()
        return result
    }

    @Synchronized
    fun feedFromSource(bytes: ByteArray, now: Long, evidence: BlindEncodedInput.Evidence,
        source: BlindAvcPipeline.SourceProofs): BlindAvcPipeline.Result {
        if (!alive(now,evidence)) return BlindAvcPipeline.Result.Rejected
        val result = pipeline.feedFromSource(bytes,now,evidence,source)
        if (result !is BlindAvcPipeline.Result.Candidates) close()
        return result
    }

    /** Cancel producer input without waiting on native codec ownership; the worker closes the codec. */
    internal fun invalidateInput() { pipeline.close() }

    @Synchronized
    internal fun currentEncoded(unit: BlindAvcPictureAssembler.AccessUnit, now: Long,
        evidence: BlindEncodedInput.Evidence): Boolean = alive(now,evidence) && pipeline.current(unit,now,evidence)

    @Synchronized
    fun eof(): BlindAvcPipeline.Result {
        val result = pipeline.eof()
        close()
        return result
    }

    @Synchronized
    fun submit(unit: BlindAvcPictureAssembler.AccessUnit, now: Long, evidence: BlindEncodedInput.Evidence): Enqueue = try {
        submitChecked(unit,now,evidence)
    } catch (_: Exception) { rejectSubmit() }

    private fun submitChecked(unit: BlindAvcPictureAssembler.AccessUnit, now: Long, evidence: BlindEncodedInput.Evidence): Enqueue {
        if (!alive(now,evidence) || !pipeline.current(unit,now,evidence) || unit.sequence != next ||
            next >= Long.MAX_VALUE / 1000L || config?.same(unit.config) == false) return rejectSubmit()
        if (codec == null) {
            if (!unit.idr || next != 0L) return rejectSubmit()
            val instance = backend()
            codec = instance // close even if configure/start fails
            instance.start(unit.config)
            config = unit.config
        }
        if (pending.size >= 16) return Enqueue.Busy
        val token = (next + 1) * 1000L
        if (!requireNotNull(codec).queue(unit.annexB,token)) return Enqueue.Busy
        pending[token] = Sample(unit.ticket,unit.sequence,unit.sampledAtMs,unit.untrustedOemSei)
        next++
        return Enqueue.Queued
    }

    @Synchronized
    fun drain(now: Long, evidence: BlindEncodedInput.Evidence): Drain = try {
        drainChecked(now,evidence)
    } catch (_: Exception) { rejectDrain() }

    private fun drainChecked(now: Long, evidence: BlindEncodedInput.Evidence): Drain {
        if (!alive(now,evidence)) return rejectDrain()
        val output = codec?.take() ?: return Drain.Waiting
        val unit = pending.remove(output.ptsUs) ?: return rejectDrain()
        if (output.invalid || output.decodedBytes <= 0 || !pipeline.currentSample(unit.ticket,unit.sampledAtMs,now,evidence)) return rejectDrain()
        return Drain.Frame(Decoded(unit,output.decodedBytes))
    }

    /** Consumers must supply fresh evidence/time after any codec wait; this is not a surface permit. */
    @Synchronized
    fun current(decoded: Decoded, now: Long, evidence: BlindEncodedInput.Evidence): Boolean {
        if (!alive(now,evidence) || !pipeline.currentSample(decoded.sample.ticket,decoded.sample.sampledAtMs,now,evidence)) {
            close(); return false
        }
        return true
    }

    @Synchronized
    fun alive(now: Long, evidence: BlindEncodedInput.Evidence): Boolean {
        if (closed || !pipeline.alive(now,evidence) || pending.values.any { !pipeline.currentSample(it.ticket,it.sampledAtMs,now,evidence) }) {
            close(); return false
        }
        return true
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        pending.clear(); config = null
        pipeline.close()
        val instance = codec; codec = null
        // A codec teardown error cannot make an old session reusable. Backend must attempt release.
        cleanup = try { instance?.close(); true } catch (_: Exception) { false }
    }

    /** Only decoder cleanup; not evidence about ownership of any external/OEM resource. */
    @Synchronized
    fun decoderCleanupConfirmed(): Boolean = closed && cleanup
    companion object {
        fun open(plan: BlindSourcePlan.Plan, route: BlindEncodedInput.Route, now: Long,
            evidence: BlindEncodedInput.Evidence, maxAgeMs: Long,
            backend: () -> Backend = { BlindAndroidAvcDecoder() }): BlindAvcDecodeSession? =
            BlindAvcPipeline.open(plan,route,now,evidence,maxAgeMs)?.let { BlindAvcDecodeSession(it,backend) }
    }
    private fun rejectSubmit(): Enqueue { close(); return Enqueue.Rejected }
    private fun rejectDrain(): Drain { close(); return Drain.Rejected }
}
