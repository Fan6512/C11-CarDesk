package com.cardesk.launcher.blind

import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Actual shared InputStream read loop, not an OEM acquisition/permission adapter. Ownership is
 * transferred only from an independently authorized source with bounded reads and close-unblock.
 * Generic InputStream cannot guarantee either; the source-adapter review must prove that contract.
 * Call run on one dedicated worker, never main/UI. Proof, evidence and consumer must be synchronous,
 * bounded and nonblocking; no new thread or unbounded queue is created here. A consumer may use the
 * same existing DecodeSession to submit its candidate, never infer actual display permission. */
internal class BlindAvcInputPump private constructor(
    private val stream: InputStream,
    private val session: BlindAvcDecodeSession,
    private val source: BlindAvcPipeline.SourceProofs,
    private val clock: () -> Long,
    private val evidence: () -> BlindEncodedInput.Evidence,
    private val consume: (BlindAvcPictureAssembler.AccessUnit) -> Boolean,
) {
    enum class End { Ended, Cancelled, Rejected, CleanupUnconfirmed }
    private enum class State { New, Running, Stopped }
    private val state = AtomicReference(State.New)
    private val cancelled = AtomicBoolean(false)
    private val finished = CountDownLatch(1)
    private val closeLock = Any()
    private val deliveryLock = Any()
    private var streamCleanup: Boolean? = null
    @Volatile private var outcome: End? = null

    /** Returns a terminal result only after ownership cleanup attempt. Called once. */
    fun run(): End {
        if (!state.compareAndSet(State.New,State.Running)) return outcome ?: End.Rejected
        var end = End.Rejected
        try { end = readLoop() } catch (_: Exception) { end = if (cancelled.get()) End.Cancelled else End.Rejected }
        finally { finish(end) }
        return requireNotNull(outcome)
    }

    private fun readLoop(): End {
        if (cancelled.get()) return End.Cancelled
        // Bind supplier identity before any read, including clean EOF with unused proof metadata.
        if (session.feedFromSource(byteArrayOf(),clock(),evidence(),source) !is BlindAvcPipeline.Result.Candidates) return End.Rejected
        val buffer = ByteArray(16*1024)
        var terminal = false
        while (!cancelled.get()) {
            if (!terminal && !session.alive(clock(),evidence())) return End.Rejected
            val n = stream.read(buffer,0,buffer.size)
            if (cancelled.get()) return End.Cancelled
            // The original ring END marker must be followed by actual EOF, not merely this read boundary.
            if (terminal) return if (n == -1 && source.empty()) End.Ended else End.Rejected
            val now = clock(); val facts = evidence()
            if (!session.alive(now,facts)) return End.Rejected
            if (n == -1) return if (session.eof() === BlindAvcPipeline.Result.Ended) End.Ended else End.Rejected
            if (n !in 1..buffer.size) return End.Rejected // no busy-loop on zero/invalid reads
            when (val result = session.feedFromSource(buffer.copyOf(n),now,facts,source)) {
                BlindAvcPipeline.Result.Ended -> terminal = true
                BlindAvcPipeline.Result.Rejected -> return End.Rejected
                is BlindAvcPipeline.Result.Candidates -> for (candidate in result.units) {
                    val failure = deliver(candidate)
                    if (failure != null) return failure
                }
            }
        }
        return End.Cancelled
    }

    private fun deliver(candidate: BlindAvcPictureAssembler.AccessUnit): End? = synchronized(deliveryLock) {
        when {
            cancelled.get() -> End.Cancelled
            !session.currentEncoded(candidate,clock(),evidence()) -> End.Rejected
            cancelled.get() -> End.Cancelled
            !consume(candidate) -> End.Rejected
            else -> null
        }
    }

    /** Immediately revoke old encoded tickets, then wake a blocked read by closing the owned stream.
     * A previously admitted synchronous consumer may finish; after cancel returns no new delivery
     * can start. Native codec cleanup remains on the worker. Caller uses a non-UI thread; close and
     * consumer are required to be bounded. No new source data is valid after revoke. */
    fun cancel() {
        cancelled.set(true)
        session.invalidateInput()
        closeStream()
        synchronized(deliveryLock) { /* wait for already admitted bounded delivery only */ }
        if (state.compareAndSet(State.New,State.Stopped)) finish(End.Cancelled)
    }

    /** Null means worker/cleanup not confirmed within the wait, never successful resource release. */
    fun awaitStopped(timeoutMs: Long): End? {
        require(timeoutMs in 0..5000)
        return if (finished.await(timeoutMs,TimeUnit.MILLISECONDS)) outcome else null
    }

    private fun closeStream(): Boolean = synchronized(closeLock) {
        streamCleanup ?: (try { stream.close(); true } catch (_: Exception) { false }).also { streamCleanup = it }
    }
    private fun finish(end: End) {
        session.close()
        val released = closeStream() && session.decoderCleanupConfirmed()
        outcome = if (!released) End.CleanupUnconfirmed else if (cancelled.get()) End.Cancelled else end
        state.set(State.Stopped)
        finished.countDown()
    }

    companion object {
        /** A false/unknown bounded-read/close contract transfers no ownership and does no I/O.
         * The passed session must be a fresh, exclusively owned session using real source proof. */
        fun open(stream: InputStream, session: BlindAvcDecodeSession, source: BlindAvcPipeline.SourceProofs,
            boundedReadAndCloseConfirmed: Boolean, clock: () -> Long, evidence: () -> BlindEncodedInput.Evidence,
            consume: (BlindAvcPictureAssembler.AccessUnit) -> Boolean): BlindAvcInputPump? =
            if (!boundedReadAndCloseConfirmed) null else BlindAvcInputPump(stream,session,source,clock,evidence,consume)
    }
}
