package com.cardesk.launcher.blind

import java.io.InputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class BlindAvcInputPumpTest {
    private val fixture = Base64.getDecoder().decode(
        "AAAAAQkQAAAAAWdCwArclsBEAAADAAQAAAMAKjxIngAAAAFozg/IAAABZYiEOhGKAAIxccAAQ8o4AAgFyddeAAAAAQkQAAAAAWdCwArclsBEAAADAAQAAAMAKjxIngAAAAFozg/IAAABZYiCA2hGKAAKp8cAATWo4AAg2yddeAAAAAEJEAAAAAFnQsAK3JbARAAAAwAEAAADACo8SJ4AAAABaM4PyAAAAWWIhA2hGKAAKp8cAATWo4AAg2yddeA="
    )
    private val proof = BlindEncodedInput.Evidence(true,true,true,true)
    private fun session(route: BlindEncodedInput.Route): BlindAvcDecodeSession {
        val build = if (route == BlindEncodedInput.Route.RING_GRID) "05190955" else "05191111"
        val plan = BlindSourcePlan.resolve(BlindSourcePlan.DeviceInfo(28,
            "qti/msmnile_gvmq/msmnile_gvmq:9/BUILD/$build:user/test-keys", listOf("arm64-v8a"),true))
        return BlindAvcDecodeSession.open(plan,route,0,proof,1000) { error("No native decoder in this fixture") }!!
    }
    private fun packet(route: BlindEncodedInput.Route,data: ByteArray,terminal: Boolean = false): ByteArray {
        val n = data.size
        if (route == BlindEncodedInput.Route.RING_GRID) return byteArrayOf(76,80,82,49,
            (if (terminal) 2 else 1).toByte(),(n ushr 24).toByte(),(n ushr 16).toByte(),(n ushr 8).toByte(),n.toByte())+data
        val m = BlindProtocol.OEM_ENVELOPE_MAGIC
        return byteArrayOf(m.toByte(),(m ushr 8).toByte(),(m ushr 16).toByte(),(m ushr 24).toByte(),
            n.toByte(),(n ushr 8).toByte(),(n ushr 16).toByte(),(n ushr 24).toByte())+data
    }
    private fun sidePackets(side: BlindEncodedInput.Route): List<ByteArray> = BlindProtocol.splitAnnexB(fixture).chunked(4).map {
        packet(side,it.foldIndexed(byteArrayOf()) { i,out,nal -> out+(if (i%2 == 0) byteArrayOf(0,0,1) else byteArrayOf(0,0,0,1))+nal })
    }
    private fun wire(records: List<ByteArray>) = records.fold(byteArrayOf()) { out,bytes -> out+bytes }
    private class Samples(private val route: BlindEncodedInput.Route, records: List<ByteArray>) : BlindAvcPipeline.SourceProofs {
        private val pending = ArrayDeque(records.mapIndexed { i,record -> record to BlindAvcPipeline.SampleProof(i.toLong(),i+1L) })
        override fun take(route: BlindEncodedInput.Route,record: ByteArray): BlindAvcPipeline.SampleProof? {
            val next = pending.pollFirst() ?: return null
            if (route != this.route || !next.first.contentEquals(record)) return null
            // Adapter receives a defensive copy, not bytes it can influence when subsequently parsed.
            record.fill(0)
            return next.second
        }
        override fun empty() = pending.isEmpty()
    }
    private class Fragmented(private val bytes: ByteArray,private val maximum: Int,private val badClose: Boolean = false): InputStream() {
        var at = 0; var reads = 0; var closes = 0
        override fun read(): Int = error("Bulk reads only")
        override fun read(b: ByteArray,off: Int,len: Int): Int {
            reads++
            if (at == bytes.size) return -1
            val n = minOf(maximum,len,bytes.size-at)
            bytes.copyInto(b,off,at,at+n); at+=n; return n
        }
        override fun close() { closes++; if (badClose) throw IOException("fixture") }
    }
    @Test
    fun `both OEM sides use actual fragmented and coalesced stream reads with record proofs`() {
        for (route in listOf(BlindEncodedInput.Route.LEFT_SIDE,BlindEncodedInput.Route.RIGHT_SIDE)) for (readSize in listOf(1,8192)) {
            val records = sidePackets(route); val stream = Fragmented(wire(records),readSize); val decode = session(route)
            val source = Samples(route,records); val received = mutableListOf<BlindAvcPictureAssembler.AccessUnit>()
            val pump = BlindAvcInputPump.open(stream,decode,source,true,{100L},{proof}) { u -> received.add(u) }!!
            assertEquals(BlindAvcInputPump.End.Ended,pump.run())
            assertEquals(BlindAvcInputPump.End.Ended,pump.awaitStopped(0))
            assertEquals(1,stream.closes); assertTrue(stream.reads>=2); assertTrue(source.empty())
            assertEquals(listOf(0L,1L),received.map { it.sequence }); assertEquals(listOf(1L,2L),received.map { it.sampledAtMs })
            assertFalse(decode.currentEncoded(received[0],101,proof))
            assertTrue(decode.decoderCleanupConfirmed())
        }
    }
    @Test
    fun `ring fragmented input preserves earliest sample and requires true EOF after END`() {
        val route = BlindEncodedInput.Route.RING_GRID
        val records = fixture.asList().chunked(3).map { packet(route,it.toByteArray()) }
        val terminal = packet(route,byteArrayOf(),true)
        val stream = Fragmented(wire(records)+terminal,1); val decode = session(route)
        val received = mutableListOf<BlindAvcPictureAssembler.AccessUnit>()
        val pump = BlindAvcInputPump.open(stream,decode,Samples(route,records),true,{100L},{proof}) { received.add(it) }!!
        assertEquals(BlindAvcInputPump.End.Ended,pump.run())
        assertEquals(listOf(2L,23L),received.map { it.sampledAtMs }); assertEquals(1,stream.closes)
        assertFalse(decode.currentEncoded(received[0],101,proof))
        // Trailing byte read only after a correctly framed END is still a rejection, not success.
        for (data in listOf(wire(records)+terminal+byteArrayOf(1),wire(records))) {
            val p = BlindAvcInputPump.open(Fragmented(data,1),session(route),Samples(route,records),true,{100L},{proof}) { true }!!
            assertEquals(BlindAvcInputPump.End.Rejected,p.run())
        }
        val coalesced = BlindAvcInputPump.open(Fragmented(wire(records)+terminal,8192),session(route),Samples(route,records),true,{100L},{proof}) { error("terminal batch has no candidates") }!!
        assertEquals(BlindAvcInputPump.End.Ended,coalesced.run())
    }
    @Test
    fun `missing excess proof stale and revoked evidence and truncated reads close safely`() {
        val r = BlindEncodedInput.Route.LEFT_SIDE; val records = sidePackets(r)
        val tests = listOf(
            Triple(wire(records),emptyList<ByteArray>(),proof),
            Triple(wire(records.take(1)),records,proof),
            Triple(byteArrayOf(),records,proof), // extra metadata before empty stream EOF
            Triple(wire(records).copyOf(4),records,proof),
            Triple(wire(records),records,proof.copy(sourceLeaseConfirmed=false))
        )
        for ((data,samples,facts) in tests) {
            val stream = Fragmented(data,3); val p = BlindAvcInputPump.open(stream,session(r),Samples(r,samples),true,{100L},{facts}) { true }!!
            assertEquals(BlindAvcInputPump.End.Rejected,p.run()); assertEquals(1,stream.closes)
        }
        val stale = Fragmented(wire(records),8192)
        val p = BlindAvcInputPump.open(stale,session(r),Samples(r,records),true,{1001L},{proof}) { error("stale") }!!
        assertEquals(BlindAvcInputPump.End.Rejected,p.run()); assertEquals(0,stale.reads); assertEquals(1,stale.closes)
        val rejected = Fragmented(wire(records),8192)
        val notOwned = session(r)
        assertNull(BlindAvcInputPump.open(rejected,notOwned,Samples(r,records),false,{100L},{proof}) { true })
        assertEquals(0,rejected.reads); assertEquals(0,rejected.closes); notOwned.close()
        val closeFailed = Fragmented(wire(records),8192,true)
        val unknown = BlindAvcInputPump.open(closeFailed,session(r),Samples(r,records),true,{100L},{proof}) { true }!!
        assertEquals(BlindAvcInputPump.End.CleanupUnconfirmed,unknown.run()); assertEquals(1,closeFailed.closes)
        val zero = Fragmented(wire(records),0)
        val noSpin = BlindAvcInputPump.open(zero,session(r),Samples(r,records),true,{100L},{proof}) { true }!!
        assertEquals(BlindAvcInputPump.End.Rejected,noSpin.run()); assertEquals(1,zero.reads); assertEquals(1,zero.closes)
        val closes = AtomicInteger()
        val failure = object : InputStream() {
            override fun read(): Int = throw IOException("fixture")
            override fun read(b: ByteArray,off: Int,len: Int): Int = throw IOException("fixture")
            override fun close() { closes.incrementAndGet() }
        }
        val io = BlindAvcInputPump.open(failure,session(r),Samples(r,records),true,{100L},{proof}) { true }!!
        assertEquals(BlindAvcInputPump.End.Rejected,io.run()); assertEquals(1,closes.get())
    }
    private class Blocking(private val wakeOnClose: Boolean) : InputStream() {
        val entered = CountDownLatch(1); val wake = CountDownLatch(1); val closes = AtomicInteger()
        override fun read(): Int = error("Bulk reads only")
        override fun read(b: ByteArray,off: Int,len: Int): Int {
            entered.countDown()
            check(wake.await(3,TimeUnit.SECONDS))
            throw IOException("closed fixture")
        }
        override fun close() { closes.incrementAndGet(); if (wakeOnClose) wake.countDown() }
    }
    @Test
    fun `cancel wakes an owned blocking read and waits only within declared budget`() {
        val r = BlindEncodedInput.Route.RIGHT_SIDE
        for (wakes in listOf(true,false)) {
            val stream = Blocking(wakes); val decode = session(r)
            val pump = BlindAvcInputPump.open(stream,decode,Samples(r,emptyList()),true,{100L},{proof}) { error("no frame") }!!
            val result = AtomicReference<BlindAvcInputPump.End>()
            val worker = Thread { result.set(pump.run()) }
            worker.start()
            try {
                assertTrue(stream.entered.await(1,TimeUnit.SECONDS))
                pump.cancel()
                if (!wakes) {
                    // Deliberately violated source contract: bounded wait cannot falsely certify termination.
                    assertNull(pump.awaitStopped(10)); stream.wake.countDown()
                }
                assertEquals(BlindAvcInputPump.End.Cancelled,pump.awaitStopped(2000))
                worker.join(2000); assertFalse(worker.isAlive)
                assertEquals(BlindAvcInputPump.End.Cancelled,result.get()); assertEquals(1,stream.closes.get())
                assertFalse(decode.alive(101,proof))
            } finally { stream.wake.countDown(); pump.cancel(); worker.join(2000) }
        }
        val s = Fragmented(byteArrayOf(),1); val p = BlindAvcInputPump.open(s,session(r),Samples(r,emptyList()),true,{100L},{proof}) { true }!!
        p.cancel(); assertEquals(BlindAvcInputPump.End.Cancelled,p.awaitStopped(0)); assertEquals(BlindAvcInputPump.End.Cancelled,p.run())
        assertEquals(0,s.reads); assertEquals(1,s.closes)
    }

    @Test
    fun `no delivery after rejection or cancellation and proof modes cannot be mixed`() {
        val route = BlindEncodedInput.Route.LEFT_SIDE; val records = sidePackets(route)
        val gated = session(route)
        assertTrue(gated.feed(byteArrayOf(),100,proof) is BlindAvcPipeline.Result.Candidates)
        assertSame(BlindAvcPipeline.Result.Rejected,gated.feedFromSource(byteArrayOf(),100,proof,Samples(route,records)))
        assertFalse(gated.alive(101,proof))
        val changed = session(route)
        assertTrue(changed.feedFromSource(byteArrayOf(),100,proof,Samples(route,records)) is BlindAvcPipeline.Result.Candidates)
        assertSame(BlindAvcPipeline.Result.Rejected,changed.feedFromSource(byteArrayOf(),100,proof,Samples(route,records)))
        val stream = Fragmented(wire(records),8192); val decode = session(route)
        var delivered = 0
        val holder = AtomicReference<BlindAvcInputPump>()
        val pump = BlindAvcInputPump.open(stream,decode,Samples(route,records),true,{100L},{proof}) {
            delivered++
            // Synchronous consumer may request cancellation; other AU in this coalesced read must not reach it.
            holder.get().cancel()
            true
        }!!
        holder.set(pump)
        assertEquals(BlindAvcInputPump.End.Cancelled,pump.run())
        assertEquals(1,delivered); assertEquals(1,stream.closes)
        val denied = Fragmented(wire(records),8192); var calls = 0
        val noConsumer = BlindAvcInputPump.open(denied,session(route),Samples(route,records),true,{100L},{proof}) { calls++; false }!!
        assertEquals(BlindAvcInputPump.End.Rejected,noConsumer.run()); assertEquals(1,calls); assertEquals(1,denied.closes)
    }

}
