package com.cardesk.launcher.blind

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.ReadableByteChannel
import java.nio.channels.WritableByteChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.Base64
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class BlindRingChannelReaderTest {
    private val contract = BlindRingChannelReader.Contract(true,true,true) // fixture-owned temporary read channels
    private val data = byteArrayOf(0,0,0,1,9,0x10)
    private fun be(n: Int) = byteArrayOf((n ushr 24).toByte(),(n ushr 16).toByte(),(n ushr 8).toByte(),n.toByte())
    private inner class Fixture : Closeable {
        private val dir = Files.createTempDirectory("synthetic-ring-")
        private val header = dir.resolve("synthetic-head")
        private val paths = (0 until 5).map { dir.resolve("synthetic-slot-$it") }
        val opened = mutableListOf<FileChannel>()
        init { writeHead(1,0); paths.indices.forEach { writeSlot(it,data) } }
        fun writeHead(seq: Long,slot: Int,flag: Int = 0,unknown: Byte = 0) {
            Files.write(header,be(seq.toInt())+byteArrayOf(flag.toByte())+be(slot)+ByteArray(11) { unknown })
        }
        fun writeSlot(slot: Int,payload: ByteArray,padding: Int = 0,declared: Int = payload.size) {
            Files.write(paths[slot],be(declared)+payload+ByteArray(padding))
        }
        fun openHead() = FileChannel.open(header,StandardOpenOption.READ).also(opened::add)
        fun openSlot(slot: Int) = FileChannel.open(paths[slot],StandardOpenOption.READ).also(opened::add)
        fun reader(head: FileChannel = openHead(), slots: List<FileChannel> = paths.indices.map(::openSlot)) =
            requireNotNull(BlindRingChannelReader.open(head,slots,contract))
        override fun close() { opened.forEach { runCatching { it.close() } }; paths.forEach { Files.deleteIfExists(it) }; Files.deleteIfExists(header); Files.deleteIfExists(dir) }
    }
    /** Delegate true positioned I/O to the temp file; inject deterministic writer changes/short read only in tests. */
    private class Hook(private val source: FileChannel,private val maximum: Int = Int.MAX_VALUE,
        private val hook: (Long) -> Unit = {}) : FileChannel() {
        override fun read(dst: ByteBuffer, position: Long): Int {
            val limit = dst.limit()
            dst.limit(dst.position()+minOf(dst.remaining(),maximum))
            val n = try { source.read(dst,position) } finally { dst.limit(limit) }
            hook(position); return n
        }
        override fun size(): Long = source.size()
        override fun implCloseChannel() { source.close() }
        override fun read(dst: ByteBuffer): Int = error("Sequential read forbidden")
        override fun read(dsts: Array<out ByteBuffer>, offset: Int, length: Int): Long = error("Sequential read forbidden")
        override fun write(src: ByteBuffer): Int = error("Write forbidden")
        override fun write(srcs: Array<out ByteBuffer>, offset: Int, length: Int): Long = error("Write forbidden")
        override fun write(src: ByteBuffer,position: Long): Int = error("Write forbidden")
        override fun position(): Long = source.position()
        override fun position(newPosition: Long): FileChannel = error("Position change forbidden")
        override fun truncate(size: Long): FileChannel = error("Truncate forbidden")
        override fun force(metaData: Boolean) { error("Force forbidden") }
        override fun transferTo(position: Long,count: Long,target: WritableByteChannel): Long = error("Transfer forbidden")
        override fun transferFrom(src: ReadableByteChannel,position: Long,count: Long): Long = error("Transfer forbidden")
        override fun map(mode: FileChannel.MapMode,position: Long,size: Long): MappedByteBuffer = error("Map forbidden")
        override fun lock(position: Long,size: Long,shared: Boolean): FileLock = error("Lock forbidden")
        override fun tryLock(position: Long,size: Long,shared: Boolean): FileLock? = error("Lock forbidden")
    }
    private fun stable(reader: BlindRingChannelReader) = (reader.next() as BlindRingChannelReader.Result.Stable).snapshot
    @Test
    fun `positioned reads exact payload and stable current slot without guessing a new sample`() {
        Fixture().use { f ->
            f.writeHead(10,3); f.writeSlot(3,data,padding=17)
            val reader = f.reader(Hook(f.openHead(),2), (0 until 5).map { Hook(f.openSlot(it),2) })
            reader.use {
                val first = stable(reader)
                assertEquals(10L,first.sequence); assertEquals(3,first.slot); assertArrayEquals(data,first.payload())
                assertTrue(reader.retained(first)); assertSame(BlindRingChannelReader.Result.Duplicate,reader.next())
                assertTrue(f.opened.all { it.position()==0L }) // no sequential pointer changed
                f.writeHead(11,4); f.writeSlot(4,byteArrayOf(4,5,6))
                val second = stable(reader); assertEquals(11L,second.sequence); assertFalse(reader.retained(first))
                assertArrayEquals(byteArrayOf(4,5,6),(BlindProtocol.readLpr1(ByteArrayInputStream(second.lpr1Record())) as BlindProtocol.Lpr1Frame.Data).payload)
                f.writeHead(13,1)
                assertEquals(BlindRingChannelReader.Reason.SequenceGapOrReset,(reader.next() as BlindRingChannelReader.Result.Rejected).reason)
                assertFalse(reader.retained(second)); assertTrue(reader.cleanupConfirmed()); assertTrue(f.opened.none { it.isOpen })
            }
        }
        Fixture().use { f ->
            f.writeHead(0xffffffffL,4)
            f.reader().use { r ->
                assertEquals(0xffffffffL,stable(r).sequence)
                f.writeHead(0,0)
                assertEquals(BlindRingChannelReader.Reason.SequenceGapOrReset,(r.next() as BlindRingChannelReader.Result.Rejected).reason)
            }
        }
    }
    @Test
    fun `invalid sizes flag slot and duplicate mapping reject and close only transferred channels`() {
        Fixture().use { f ->
            val h = f.openHead(); val slots = (0 until 5).map(f::openSlot)
            assertNull(BlindRingChannelReader.open(h,slots,BlindRingChannelReader.Contract()))
            assertNull(BlindRingChannelReader.open(h,listOf(slots[0],slots[0],slots[2],slots[3],slots[4]),contract))
            assertTrue(f.opened.all { it.isOpen })
        }
        for (modify in listOf<(Fixture)->Unit>(
            { it.writeHead(1,5) },{it.writeHead(1,0,1)},
            {it.writeSlot(0,data,declared=0)}, {it.writeSlot(0,data,declared=data.size+1)},
            {it.writeSlot(0,data,declared=BlindProtocol.RING_MAX_SLOT_BYTES+1)}
        )) Fixture().use { f ->
            modify(f)
            f.reader().use { r -> assertTrue(r.next() is BlindRingChannelReader.Result.Rejected); assertTrue(r.cleanupConfirmed()) }
        }
        Fixture().use { f ->
            f.reader().use { r ->
                stable(r); f.writeHead(1,1)
                assertEquals(BlindRingChannelReader.Reason.ChangedDuringRead,(r.next() as BlindRingChannelReader.Result.Rejected).reason)
            }
        }
    }
    @Test
    fun `head slot length size payload changes during actual positioned reads never publish`() {
        for (modify in listOf<(Fixture)->Unit>(
            { it.writeHead(2,1) },{ it.writeHead(1,0,unknown=1) },
            {it.writeSlot(0,data,padding=8)}, {it.writeSlot(0,data.copyOf().also { it[5] = 0x20 })},
            {it.writeSlot(0,data,declared=data.size-1)}
        )) Fixture().use { f ->
            var done = false
            val slots = (0 until 5).map { i -> Hook(f.openSlot(i)) { position ->
                if (i==0 && position==4L && !done) { done=true; modify(f) }
            } }
            f.reader(slots=slots).use { r ->
                assertTrue(r.next() is BlindRingChannelReader.Result.Rejected); assertTrue(done); assertTrue(r.cleanupConfirmed())
            }
        }
        Fixture().use { f ->
            var done = false
            val h = Hook(f.openHead()) { if (!done) { done=true; f.writeHead(2,1) } }
            f.reader(head=h).use { r -> assertEquals(BlindRingChannelReader.Reason.ChangedDuringRead,(r.next() as BlindRingChannelReader.Result.Rejected).reason) }
        }
    }
    @Test
    fun `closing owned channels during a controlled read prevents late snapshot`() {
        Fixture().use { f ->
            val entered = CountDownLatch(1); val wake = CountDownLatch(1)
            val slots = (0 until 5).map { i -> Hook(f.openSlot(i)) { position ->
                if (i==0 && position==4L) { entered.countDown(); check(wake.await(3,TimeUnit.SECONDS)) }
            } }
            val reader = f.reader(slots=slots)
            val result = AtomicReference<BlindRingChannelReader.Result>()
            val worker = Thread { result.set(reader.next()) }
            worker.start()
            try {
                assertTrue(entered.await(1,TimeUnit.SECONDS)); reader.close(); wake.countDown()
                worker.join(2000); assertFalse(worker.isAlive); assertTrue(result.get() is BlindRingChannelReader.Result.Rejected)
                assertTrue(reader.cleanupConfirmed())
            } finally { wake.countDown(); reader.close(); worker.join(2000) }
        }
    }
    @Test
    fun `stable fixture snapshots serialize to existing LPR1 but proof still required by input pump`() {
        val avc = Base64.getDecoder().decode("AAAAAQkQAAAAAWdCwArclsBEAAADAAQAAAMAKjxIngAAAAFozg/IAAABZYiEOhGKAAIxccAAQ8o4AAgFyddeAAAAAQkQAAAAAWdCwArclsBEAAADAAQAAAMAKjxIngAAAAFozg/IAAABZYiCA2hGKAAKp8cAATWo4AAg2yddeAAAAAEJEAAAAAFnQsAK3JbARAAAAwAEAAADACo8SJ4AAAABaM4PyAAAAWWIhA2hGKAAKp8cAATWo4AAg2yddeA=")
        val records = Fixture().use { f ->
            f.reader().use { r -> avc.asList().chunked(3).mapIndexed { i,part ->
                f.writeHead(100L+i,i%5); f.writeSlot(i%5,part.toByteArray()); stable(r).lpr1Record()
            } }
        }
        val route = BlindEncodedInput.Route.RING_GRID
        val facts = BlindEncodedInput.Evidence(true,true,true,true) // test-only; not derived from snapshots
        val plan = BlindSourcePlan.resolve(BlindSourcePlan.DeviceInfo(28,"qti/msmnile_gvmq/msmnile_gvmq:9/BUILD/05190955:user/test-keys",listOf("arm64-v8a"),true))
        val wire = records.fold(byteArrayOf()) { all,record -> all+record }+byteArrayOf(76,80,82,49,2,0,0,0,0)
        fun stream() = object : ByteArrayInputStream(wire) {
            override fun read(b: ByteArray,off: Int,len: Int): Int = super.read(b,off,minOf(3,len))
        }
        fun session() = BlindAvcDecodeSession.open(plan,route,0,facts,1000) { error("No fixture native decoder") }!!
        val queue = ArrayDeque(records)
        var ordinal = 0L
        val source = object : BlindAvcPipeline.SourceProofs {
            override fun take(route: BlindEncodedInput.Route,record: ByteArray): BlindAvcPipeline.SampleProof? {
                if (route != BlindEncodedInput.Route.RING_GRID || queue.pollFirst()?.contentEquals(record) != true) return null
                val i = ordinal++; return BlindAvcPipeline.SampleProof(i,i+1) // synthetic only
            }
            override fun empty() = queue.isEmpty()
        }
        val received = mutableListOf<BlindAvcPictureAssembler.AccessUnit>()
        val pump = BlindAvcInputPump.open(stream(),session(),source,true,{100L},{facts}) { received.add(it) }!!
        assertEquals(BlindAvcInputPump.End.Ended,pump.run()); assertEquals(listOf(2L,23L),received.map { it.sampledAtMs })
        val missing = object : BlindAvcPipeline.SourceProofs {
            override fun take(route: BlindEncodedInput.Route,record: ByteArray): BlindAvcPipeline.SampleProof? = null
            override fun empty() = true
        }
        val blocked = BlindAvcInputPump.open(stream(),session(),missing,true,{100L},{facts}) { error("No real sample proof") }!!
        assertEquals(BlindAvcInputPump.End.Rejected,blocked.run())
    }
}
