package com.cardesk.launcher.blind

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

/**
 * Fixture is a generated, silent 32×32 solid-blue AVC stream (3 IDR pictures, explicit AUD).
 * Produced offline with ffmpeg/libx264; not a recording, OEM frame or runtime decode evidence.
 */
class BlindAvcPipelineTest {
    private val fixture = Base64.getDecoder().decode(
        "AAAAAQkQAAAAAWdCwArclsBEAAADAAQAAAMAKjxIngAAAAFozg/IAAABZYiEOhGKAAIxccAAQ8o4AAgFyddeAAAAAQkQAAAAAWdCwArclsBEAAADAAQAAAMAKjxIngAAAAFozg/IAAABZYiCA2hGKAAKp8cAATWo4AAg2yddeAAAAAEJEAAAAAFnQsAK3JbARAAAAwAEAAADACo8SJ4AAAABaM4PyAAAAWWIhA2hGKAAKp8cAATWo4AAg2yddeA="
    )
    private fun plan(route: BlindEncodedInput.Route): BlindSourcePlan.Plan {
        val b = if (route == BlindEncodedInput.Route.RING_GRID) "05190955" else "05191111"
        return BlindSourcePlan.resolve(BlindSourcePlan.DeviceInfo(
            28, "qti/msmnile_gvmq/msmnile_gvmq:9/BUILD/$b:user/test-keys",
            listOf("arm64-v8a"), confirmedC11 = true,
        ))
    }

    private val proof = BlindEncodedInput.Evidence(true, true, true, true)

    private fun record(route: BlindEncodedInput.Route, bytes: ByteArray, terminal: Boolean = false): ByteArray {
        val n = bytes.size
        if (route == BlindEncodedInput.Route.RING_GRID) {
            return byteArrayOf(76, 80, 82, 49, (if (terminal) 2 else 1).toByte(),
                (n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + bytes
        }
        val m = BlindProtocol.OEM_ENVELOPE_MAGIC
        return byteArrayOf(m.toByte(), (m ushr 8).toByte(), (m ushr 16).toByte(), (m ushr 24).toByte(),
            n.toByte(), (n ushr 8).toByte(), (n ushr 16).toByte(), (n ushr 24).toByte()) + bytes
    }

    @Test
    fun `incremental transport framing accepts partial headers partial bodies concatenation and strict EOF`() {
        for (route in BlindEncodedInput.Route.values()) {
            val a = record(route, byteArrayOf(1, 2))
            val b = record(route, byteArrayOf(3))
            val end = if (route == BlindEncodedInput.Route.RING_GRID) record(route, byteArrayOf(), true) else byteArrayOf()
            val wire = a + b + end
            for (chunkSize in listOf(1, 2, 7, wire.size)) {
                val framer = BlindWireFramer(route)
                val decoded = ArrayList<ByteArray>()
                wire.asList().chunked(chunkSize).forEach {
                    decoded.addAll((framer.feed(it.toByteArray()) as BlindWireFramer.Result.Records).records)
                }
                assertEquals(if (end.isEmpty()) 2 else 3, decoded.size)
                assertArrayEquals(a, decoded[0])
                assertArrayEquals(b, decoded[1])
                assertTrue(framer.endOfInput())
                assertSame(BlindWireFramer.Result.Rejected, framer.feed(byteArrayOf(1)))
            }
            val truncated = BlindWireFramer(route)
            truncated.feed(a.copyOf(a.size - 1))
            assertFalse(truncated.endOfInput())
            val oversized = a.copyOf().also {
                val lengthOffset = if (route == BlindEncodedInput.Route.RING_GRID) 5 else 4
                for (i in 0 until 4) it[lengthOffset + i] = 0xff.toByte()
            }
            assertSame(BlindWireFramer.Result.Rejected, BlindWireFramer(route).feed(oversized))
            val malformed = BlindWireFramer(route)
            assertSame(BlindWireFramer.Result.Rejected, malformed.feed(a.copyOf().also { it[0] = 0 }))
            assertSame(BlindWireFramer.Result.Rejected, malformed.feed(a))
            if (end.isNotEmpty()) {
                assertSame(BlindWireFramer.Result.Rejected, BlindWireFramer(route).feed(end + a))
                val missingEnd = BlindWireFramer(route)
                missingEnd.feed(a)
                assertFalse(missingEnd.endOfInput())
            }
        }
    }

    @Test
    fun `both protocols produce identical explicit AUD units on generated AVC bytes`() {
        val acceptedNals = BlindProtocol.splitAnnexB(fixture)
        assertEquals(listOf(9, 7, 8, 5, 9, 7, 8, 5, 9, 7, 8, 5), acceptedNals.map { it[0].toInt() and 31 })
        val expected = acceptedNals.chunked(4).take(2).map { it.fold(byteArrayOf()) { all, nal -> all + byteArrayOf(0,0,0,1) + nal } }
        for (route in BlindEncodedInput.Route.values()) {
            val pipeline = BlindAvcPipeline.open(plan(route), route, 0, proof, 1000)!!
            val payloads = if (route == BlindEncodedInput.Route.RING_GRID) fixture.asList().chunked(3).map { it.toByteArray() }
                else acceptedNals
            val records = payloads.map { record(route, it) }
            val results = ArrayList<BlindAvcAudAssembler.AccessUnit>()
            var ordinal = 0L
            for (rec in records) {
                val sample = ++ordinal
                // Proof belongs to the source sample, deliberately differs from the arrival time.
                // The fixture provides its own metadata before sending each fragmented record.
                rec.asList().chunked(2).forEachIndexed { index, part ->
                    val proofs = if (index == 0) listOf(BlindAvcPipeline.SampleProof(ordinal, sample)) else emptyList()
                    val batch = pipeline.feed(part.toByteArray(), 100 + sample, proof, proofs)
                        as BlindAvcPipeline.Result.Candidates
                    results.addAll(batch.units)
                }
            }
            // Last picture still lacks the next explicit AUD; no terminal flush pretending it is complete.
            assertEquals(2, results.size)
            expected.forEachIndexed { i, bytes -> assertArrayEquals(bytes, results[i].annexB) }
            assertEquals(if (route == BlindEncodedInput.Route.RING_GRID) listOf(2L, 23L) else listOf(1L, 5L),
                results.map { it.sampledAtMs })
            assertTrue(results.all { it.idr && pipeline.current(it, 100 + ordinal, proof) })

            if (route == BlindEncodedInput.Route.RING_GRID) {
                val end = record(route, byteArrayOf(), terminal = true)
                assertSame(BlindAvcPipeline.Result.Ended, pipeline.feed(end, 101 + ordinal, proof))
            } else {
                assertSame(BlindAvcPipeline.Result.Ended, pipeline.eof())
            }
            assertFalse(pipeline.alive(101 + ordinal, proof))
            assertFalse(pipeline.current(results.first(), 101 + ordinal, proof))
            assertSame(BlindAvcPipeline.Result.Rejected, pipeline.feed(records.first(), 102 + ordinal, proof))
        }
    }

    @Test
    fun `pipeline rejects missing extra and stale proofs then closes all input stages`() {
        val route = BlindEncodedInput.Route.LEFT_SIDE
        val bytes = record(route, byteArrayOf(0x65, 1))
        fun open() = BlindAvcPipeline.open(plan(route), route, 100, proof, 100)!!

        val missing = open()
        assertSame(BlindAvcPipeline.Result.Rejected, missing.feed(bytes, 101, proof))
        assertFalse(missing.alive(101, proof))
        assertSame(BlindAvcPipeline.Result.Rejected, missing.feed(bytes, 102, proof,
            listOf(BlindAvcPipeline.SampleProof(0, 101))))

        val partial = open()
        val first = listOf(BlindAvcPipeline.SampleProof(0, 100))
        assertTrue((partial.feed(bytes.copyOf(2), 101, proof, first) as BlindAvcPipeline.Result.Candidates).units.isEmpty())
        assertSame(BlindAvcPipeline.Result.Rejected, partial.eof())
        assertFalse(partial.alive(101, proof))

        val extra = open()
        assertTrue((extra.feed(bytes, 101, proof, first + BlindAvcPipeline.SampleProof(1, 101))
            as BlindAvcPipeline.Result.Candidates).units.isEmpty())
        assertSame(BlindAvcPipeline.Result.Rejected, extra.eof())

        val lost = open()
        lost.feed(bytes.copyOf(1), 101, proof, first)
        assertFalse(lost.alive(102, proof.copy(sourceLeaseConfirmed = false)))
        assertSame(BlindAvcPipeline.Result.Rejected, lost.feed(bytes, 103, proof, first))

        val expired = open()
        expired.feed(bytes.copyOf(1), 101, proof, first)
        assertFalse(expired.alive(201, proof))
        assertSame(BlindAvcPipeline.Result.Rejected, expired.feed(bytes, 202, proof, first))

        val ring = BlindEncodedInput.Route.RING_GRID
        val terminalBatch = BlindAvcPipeline.open(plan(ring), ring, 100, proof, 100)!!
        // This data would yield AUD-delimited candidates, but terminal in the same batch discards them.
        val ringData = record(ring, fixture)
        val end = record(ring, byteArrayOf(), terminal = true)
        assertSame(BlindAvcPipeline.Result.Ended, terminalBatch.feed(ringData + end, 101, proof, first))
        assertFalse(terminalBatch.alive(101, proof))

        val noEnd = BlindAvcPipeline.open(plan(ring), ring, 100, proof, 100)!!
        noEnd.feed(record(ring, byteArrayOf(0, 0, 1, 0x65)), 101, proof, first)
        assertSame(BlindAvcPipeline.Result.Rejected, noEnd.eof())
    }

    @Test
    fun `stale buffered bytes cannot inherit a newer record timestamp and no AUD cannot emit`() {
        val route = BlindEncodedInput.Route.RING_GRID
        val input = BlindEncodedInput()
        val ticket = input.begin(plan(route), route, proof, 100, 100)!!
        val nals = BlindAvcNalStream(input, ticket)
        val a = input.accept(ticket, route, 1, 100, 100, proof, record(route, byteArrayOf(0,0,1,0x65,0x01)))
            as BlindEncodedInput.Result.Encoded
        assertTrue((nals.offer(a,100,proof) as BlindAvcNalStream.Result.Units).units.isEmpty())
        val b = input.accept(ticket, route, 2, 195, 195, proof, record(route, byteArrayOf(0x02)))
            as BlindEncodedInput.Result.Encoded
        assertTrue((nals.offer(b,195,proof) as BlindAvcNalStream.Result.Units).units.isEmpty())
        val c = input.accept(ticket, route, 3, 205, 205, proof, record(route, byteArrayOf(0,0,1,0x67)))
            as BlindEncodedInput.Result.Encoded
        assertSame(BlindAvcNalStream.Result.Rejected, nals.offer(c,205,proof))
        assertFalse(input.current(ticket,205,proof))

        val side = BlindEncodedInput.Route.LEFT_SIDE
        val sideTicket = input.begin(plan(side), side, proof, 300, 100)!!
        val normalizer = BlindAvcNalStream(input, sideTicket)
        val aus = BlindAvcAudAssembler(input, sideTicket)
        val nalsWithoutAud = BlindProtocol.splitAnnexB(fixture).filter { it[0].toInt() and 31 != 9 }
        var lastNal: BlindAvcNalStream.Nal? = null
        nalsWithoutAud.forEachIndexed { i, nal ->
            val sample = 301 + i.toLong()
            val encoded = input.accept(sideTicket, side, i.toLong(), sample, sample, proof, record(side,nal))
                as BlindEncodedInput.Result.Encoded
            val unit = (normalizer.offer(encoded,sample,proof) as BlindAvcNalStream.Result.Units).units.single()
            assertSame(BlindAvcAudAssembler.Result.Waiting, aus.offer(unit,sample,proof))
            lastNal = unit
        }
        val duplicate = requireNotNull(lastNal)
        assertSame(BlindAvcAudAssembler.Result.Rejected, aus.offer(duplicate, duplicate.sampledAtMs, proof))
        assertFalse(input.current(sideTicket, duplicate.sampledAtMs, proof))
    }
}
