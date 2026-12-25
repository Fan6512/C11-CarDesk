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
    // 64×64 synthetic AVC: 5 pictures, I/P/P/P/P, each with TWO VCL slices, NO AUD.
    // ffmpeg/libx264 ultrafast zerolatency slices=2 aud=0 keyint=5; remove SEI; ffprobe decoded 5 pictures.
    private val multiSlice = Base64.getDecoder().decode(
        "AAAAAWdCwAraEJsBEAAAAwAQAAADAKjxImoAAAABaM4PyAAAAWWIhDoRigACMXHAAEPKOAAIBcnJyddddeAAAAFlEiIQ6EYoAAjFxwABDyjgACAXJycnXXXXgAAAAAFBmiAUoTAAAAFBEmiAUoTAAAAAAUGaQBShMAAAAUESaQBShMAAAAABQZpgFKEwAAABQRJpgFKEwAAAAAFBmoAVoTAAAAFBEmoAVoTA"
    )
    private fun plan(route: BlindEncodedInput.Route): BlindSourcePlan.Plan {
        val b = if (route == BlindEncodedInput.Route.RING_GRID) "05190955" else "05191111"
        return BlindSourcePlan.resolve(BlindSourcePlan.DeviceInfo(
            28, "qti/msmnile_gvmq/msmnile_gvmq:9/BUILD/$b:user/test-keys",
            listOf("arm64-v8a"), confirmedC11 = true,
        ))
    }

    private val proof = BlindEncodedInput.Evidence(true, true, true, true)

    // Prior synthetic bare-NAL fixtures are explicitly enveloped with an authentic 4-byte prefix.
    private fun record(route: BlindEncodedInput.Route, bytes: ByteArray, terminal: Boolean = false): ByteArray =
        wireRecord(route,if (route == BlindEncodedInput.Route.RING_GRID) bytes else byteArrayOf(0,0,0,1)+bytes,terminal)

    private fun wireRecord(route: BlindEncodedInput.Route, bytes: ByteArray, terminal: Boolean = false): ByteArray {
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
            val results = ArrayList<BlindAvcPictureAssembler.AccessUnit>()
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

    // Independent synthetic private-SEI fixture. No real image, timestamp, or authenticated source.
    private val metadataA = BlindAvcPicture.UntrustedOemSei(0x0000000102030405L,0x0000000302010000L,7L)
    private val metadataB = metadataA.copy(sourceSequence = 8L)
    private fun metadataPayload(value: BlindAvcPicture.UntrustedOemSei): ByteArray {
        val body = ByteArray(44)
        byteArrayOf(0x02,0x02,0x03,0x04,0x05,0x06,0x07,0x08,0x09,0x10,0x11,0x12,0x13,0x14,0x15,0x16)
            .copyInto(body)
        fun write(offset: Int, v: Long) {
            repeat(8) { i -> body[offset+i] = (v ushr (8*i)).toByte() }
        }
        write(17,value.captureTimestampNs); write(25,value.monotonicTimestampNs); write(33,value.sourceSequence)
        return body
    }

    private fun seiNal(vararg messages: Pair<Int,ByteArray>): ByteArray {
        val rbsp = java.io.ByteArrayOutputStream()
        fun extended(v: Int) {
            var rem = v
            while (rem >= 255) { rbsp.write(255); rem -= 255 }
            rbsp.write(rem)
        }
        for ((type,payload) in messages) {
            extended(type); extended(payload.size); rbsp.write(payload)
        }
        rbsp.write(0x80)
        val nal = java.io.ByteArrayOutputStream()
        nal.write(6)
        var zeros = 0
        for (byte in rbsp.toByteArray()) {
            val v = byte.toInt() and 255
            if (zeros == 2 && v <= 3) { nal.write(3); zeros = 0 }
            nal.write(v)
            zeros = if (v == 0) zeros+1 else 0
        }
        return nal.toByteArray()
    }

    @Test
    fun `optional OEM SEI reads exact little endian fields and escaped bytes only as observation`() {
        val payload = metadataPayload(metadataA)
        val encoded = seiNal(260 to ByteArray(260) { 0x45 },5 to payload)
        assertTrue(encoded.asList().windowed(3).any { it == listOf(0.toByte(),0.toByte(),3.toByte()) })
        assertEquals(metadataA,BlindAvcPicture.observeSei(encoded).rawOrNull())
        assertEquals(metadataA,BlindAvcPicture.observeSei(seiNal(5 to payload,5 to payload)).rawOrNull())
        val unrelated = payload.copyOf().also { it[0] = 0x7f }
        assertSame(BlindAvcPicture.SeiObservation.Absent,BlindAvcPicture.observeSei(seiNal(5 to unrelated)))
        assertSame(BlindAvcPicture.SeiObservation.Absent,BlindAvcPicture.observeSei(seiNal(1 to byteArrayOf(1))))
    }

    @Test
    fun `optional SEI malformed truncated oversized or contradictory metadata is unknown`() {
        val valid = metadataPayload(metadataA)
        val conflicting = metadataPayload(metadataB)
        val good = seiNal(5 to valid)
        val bad = listOf(
            seiNal(5 to valid,5 to conflicting,5 to valid), // conflict is sticky
            seiNal(5 to valid.copyOf(43)), // UUID matches, incomplete known layout
            seiNal(5 to metadataPayload(metadataA.copy(captureTimestampNs = -1))),
            seiNal(5 to valid.copyOf(15)),
            good.copyOf(good.size-1), // missing rbsp trailing bits
            byteArrayOf(6,5,44,1,0x80.toByte()), // truncated payload
            byteArrayOf(6,0xff.toByte()), // truncated extended type
            byteArrayOf(6,5,0xff.toByte()), // truncated extended size
            byteArrayOf(6,0,0,3,4), // invalid EP
            byteArrayOf(0x66)+good.copyOfRange(1,good.size), // invalid SEI header
            byteArrayOf(6)+ByteArray(64*1024), // observation cap
        )
        for (nal in bad) assertSame(BlindAvcPicture.SeiObservation.Unknown,BlindAvcPicture.observeSei(nal))
    }

    @Test
    fun `untrusted SEI follows only its access unit and codec token on both transports`() {
        val groups = BlindProtocol.splitAnnexB(fixture).chunked(4)
        val a = seiNal(5 to metadataPayload(metadataA))
        val b = seiNal(5 to metadataPayload(metadataB))
        val nals = groups[0].take(3)+listOf(a,a)+groups[0].last()+
            groups[1].take(3)+listOf(a,b,a)+groups[1].last()+
            groups[2]+groups[0].take(3)+b+groups[0].last()+
            groups[0].take(2) // following AUD/prefix confirms fourth AU; no EOF flush
        for (route in BlindEncodedInput.Route.values()) {
            val codec = FakeCodec()
            val session = BlindAvcDecodeSession.open(plan(route),route,0,proof,1000) { codec }!!
            val output = mutableListOf<BlindAvcPictureAssembler.AccessUnit>()
            nals.forEachIndexed { i,nal ->
                val t = 1L+i
                val bytes = if (route == BlindEncodedInput.Route.RING_GRID) byteArrayOf(0,0,0,1)+nal else nal
                val r = session.feed(record(route,bytes),100+t,proof,listOf(BlindAvcPipeline.SampleProof(t,t)))
                assertTrue("route=$route record=$i",r is BlindAvcPipeline.Result.Candidates)
                output.addAll((r as BlindAvcPipeline.Result.Candidates).units)
            }
            assertEquals(4,output.size)
            assertEquals(listOf(metadataA,null,null,metadataB),output.map { it.untrustedOemSei })
            assertEquals(listOf(1L,7L,14L,18L),output.map { it.sampledAtMs }) // independent supplied evidence
            assertEquals(BlindAvcDecodeSession.Enqueue.Queued,session.submit(output[0],150,proof))
            assertEquals(BlindAvcDecodeSession.Enqueue.Queued,session.submit(output[1],151,proof))
            assertEquals(listOf(1000L,2000L),codec.tokens)
            codec.output = BlindAvcDecodeSession.Output(2000,64)
            val second = (session.drain(152,proof) as BlindAvcDecodeSession.Drain.Frame).value
            assertNull(second.untrustedOemSei); assertEquals(7L,second.sampledAtMs)
            codec.output = BlindAvcDecodeSession.Output(1000,64)
            val first = (session.drain(153,proof) as BlindAvcDecodeSession.Drain.Frame).value
            assertEquals(metadataA,first.untrustedOemSei); assertEquals(1L,first.sampledAtMs)
            session.close()
            assertFalse(session.current(first,154,proof))
            val withoutProof = BlindAvcPipeline.open(plan(route),route,0,proof,1000)!!
            val bytes = if (route == BlindEncodedInput.Route.RING_GRID) byteArrayOf(0,0,0,1)+a else a
            assertSame(BlindAvcPipeline.Result.Rejected,withoutProof.feed(record(route,bytes),1,proof))
            assertNull(BlindAvcDecodeSession.open(plan(route),route,0,proof.copy(captureTimeConfirmed=false),1000))
        }
    }

    @Test
    fun `pipeline rejects missing extra and stale proofs then closes all input stages`() {
        val route = BlindEncodedInput.Route.LEFT_SIDE
        val bytes = record(route, byteArrayOf(9, 0x10))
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
    fun `stale buffered bytes cannot inherit a newer record timestamp and duplicate NAL rejects`() {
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
        val aus = BlindAvcPictureAssembler(input, sideTicket)
        val nalsWithoutAud = BlindProtocol.splitAnnexB(fixture).filter { it[0].toInt() and 31 != 9 }
        var lastNal: BlindAvcNalStream.Nal? = null
        nalsWithoutAud.forEachIndexed { i, nal ->
            val sample = 301 + i.toLong()
            val encoded = input.accept(sideTicket, side, i.toLong(), sample, sample, proof, record(side,nal))
                as BlindEncodedInput.Result.Encoded
            val unit = (normalizer.offer(encoded,sample,proof) as BlindAvcNalStream.Result.Units).units.single()
            assertNotSame(BlindAvcPictureAssembler.Result.Rejected, aus.offer(unit,sample,proof))
            lastNal = unit
        }
        val duplicate = requireNotNull(lastNal)
        assertSame(BlindAvcPictureAssembler.Result.Rejected, aus.offer(duplicate, duplicate.sampledAtMs, proof))
        assertFalse(input.current(sideTicket, duplicate.sampledAtMs, proof))
    }

    @Test
    fun `non AUD multislice pictures group by primary identity on all routes`() {
        val nals = BlindProtocol.splitAnnexB(multiSlice)
        assertEquals(listOf(7,8,5,5,1,1,1,1,1,1,1,1),nals.map { it[0].toInt() and 31 })
        val expected = listOf(nals.take(4)) + nals.drop(4).chunked(2).take(3)
        for (route in BlindEncodedInput.Route.values()) {
            val p = BlindAvcPipeline.open(plan(route),route,0,proof,1000)!!
            val chunks = if (route == BlindEncodedInput.Route.RING_GRID) multiSlice.asList().chunked(3).map { it.toByteArray() } else nals
            val units = chunks.flatMapIndexed { i, data ->
                val t = i+1L
                val r = p.feed(record(route,data),100+t,proof,listOf(BlindAvcPipeline.SampleProof(t,t)))
                assertTrue("route=$route record=$i result=$r",r is BlindAvcPipeline.Result.Candidates)
                (r as BlindAvcPipeline.Result.Candidates).units
            }
            assertEquals(4,units.size)
            assertEquals(listOf(0L,1L,2L,3L),units.map { it.sequence })
            assertEquals(listOf(true,false,false,false),units.map { it.idr })
            assertTrue(units.all { it.config.width==64 && it.config.height==64 })
            expected.forEachIndexed { i, group ->
                assertArrayEquals(group.fold(byteArrayOf()) { all, nal -> all + byteArrayOf(0,0,0,1) + nal },units[i].annexB)
            }
            if (route != BlindEncodedInput.Route.RING_GRID) assertEquals(listOf(1L,5L,7L,9L),units.map { it.sampledAtMs })
            p.close()
        }
    }

    @Test
    fun `invalid picture structures cannot emit or remain live`() {
        val route = BlindEncodedInput.Route.LEFT_SIDE
        val nals = BlindProtocol.splitAnnexB(multiSlice)
        val cases = listOf(
            listOf(nals[0],nals[1],nals[3]), // initial slice not macroblock zero
            listOf(nals[0],nals[1],nals[2],nals[2]), // duplicate first slice of same identity
            listOf(nals[0],nals[2]), // PPS missing
            listOf(byteArrayOf(0x67,0x42)), // truncation
            listOf(nals[0],nals[1],byteArrayOf(0x62,1)), // partitioned VCL unsupported
            listOf(nals[0],nals[1],nals[2],nals[3],nals[4],nals[5],nals[0].copyOf().also { it[3] = (it[3].toInt()+1).toByte() }) // changed SPS after first picture
        )
        for (case in cases) {
            val p = BlindAvcPipeline.open(plan(route),route,0,proof,1000)!!
            val last = case.mapIndexed { i,data ->
                p.feed(record(route,data),i+1L,proof,listOf(BlindAvcPipeline.SampleProof(i+1L,i+1L)))
            }.last()
            assertSame(BlindAvcPipeline.Result.Rejected,last)
            assertFalse(p.alive(100,proof))
        }
    }

    private class FakeCodec : BlindAvcDecodeSession.Backend {
        var starts = 0; var closes = 0; var busy = false; var startFailure = false; var closeFailure = false
        val tokens = mutableListOf<Long>()
        var output: BlindAvcDecodeSession.Output? = null
        override fun start(config: BlindAvcPicture.Config) { starts++; if (startFailure) error("fixture") }
        override fun queue(bytes: ByteArray, ptsUs: Long): Boolean {
            if (busy) return false
            assertTrue(bytes.isNotEmpty()); tokens.add(ptsUs); return true
        }
        override fun take() = output.also { output = null }
        override fun close() { closes++; if (closeFailure) error("fixture") }
    }

    @Test
    fun `codec token tracks out of order output and clears ownership on terminal or permission loss`() {
        val route = BlindEncodedInput.Route.RIGHT_SIDE
        fun open(codec: FakeCodec): Pair<BlindAvcDecodeSession,List<BlindAvcPictureAssembler.AccessUnit>> {
            val session = BlindAvcDecodeSession.open(plan(route),route,0,proof,1000) { codec }!!
            val units = BlindProtocol.splitAnnexB(multiSlice).flatMapIndexed { i,nal ->
                (session.feed(record(route,nal),i+1L,proof,listOf(BlindAvcPipeline.SampleProof(i+1L,i+1L))) as BlindAvcPipeline.Result.Candidates).units
            }
            return session to units
        }
        val codec = FakeCodec(); val (session,units) = open(codec)
        codec.busy = true
        assertEquals(BlindAvcDecodeSession.Enqueue.Busy,session.submit(units[0],20,proof))
        codec.busy = false
        assertEquals(BlindAvcDecodeSession.Enqueue.Queued,session.submit(units[0],21,proof))
        assertEquals(BlindAvcDecodeSession.Enqueue.Queued,session.submit(units[1],22,proof))
        assertEquals(1,codec.starts); assertEquals(listOf(1000L,2000L),codec.tokens)
        codec.output = BlindAvcDecodeSession.Output(2000,64)
        val second = (session.drain(23,proof) as BlindAvcDecodeSession.Drain.Frame).value
        assertEquals(1L,second.sequence); assertEquals(units[1].sampledAtMs,second.sampledAtMs)
        codec.output = BlindAvcDecodeSession.Output(1000,64)
        val first = (session.drain(24,proof) as BlindAvcDecodeSession.Drain.Frame).value
        assertEquals(0L,first.sequence); assertTrue(session.current(first,25,proof))
        assertSame(BlindAvcPipeline.Result.Ended,session.eof())
        assertFalse(session.current(first,26,proof)); assertEquals(1,codec.closes); assertTrue(session.decoderCleanupConfirmed())
        assertSame(BlindAvcDecodeSession.Drain.Rejected,session.drain(27,proof)); assertEquals(1,codec.closes)

        val other = FakeCodec(); val (foreign,_) = open(other)
        assertEquals(BlindAvcDecodeSession.Enqueue.Rejected,foreign.submit(units[0],20,proof))
        assertEquals(0,other.starts)
        val lost = FakeCodec(); val (losing,losingUnits) = open(lost)
        assertEquals(BlindAvcDecodeSession.Enqueue.Queued,losing.submit(losingUnits[0],20,proof))
        lost.output = BlindAvcDecodeSession.Output(1000,64)
        assertSame(BlindAvcDecodeSession.Drain.Rejected,losing.drain(21,proof.copy(sourceLeaseConfirmed=false)))
        assertEquals(1,lost.closes)
        val unknown = FakeCodec(); val (unmatched,unmatchedUnits) = open(unknown)
        assertEquals(BlindAvcDecodeSession.Enqueue.Queued,unmatched.submit(unmatchedUnits[0],20,proof))
        unknown.output = BlindAvcDecodeSession.Output(9999,64)
        assertSame(BlindAvcDecodeSession.Drain.Rejected,unmatched.drain(21,proof)); assertEquals(1,unknown.closes)
        val broken = FakeCodec().also { it.startFailure = true }; val (failed,failedUnits) = open(broken)
        assertEquals(BlindAvcDecodeSession.Enqueue.Rejected,failed.submit(failedUnits[0],20,proof)); assertEquals(1,broken.closes)
        val uncertain = FakeCodec().also { it.closeFailure = true }; val (closing,closingUnits) = open(uncertain)
        assertEquals(BlindAvcDecodeSession.Enqueue.Queued,closing.submit(closingUnits[0],20,proof))
        closing.close()
        assertEquals(1,uncertain.closes); assertFalse(closing.decoderCleanupConfirmed()); assertFalse(closing.alive(21,proof))
    }


    @Test
    fun `authentic OEM multi NAL envelopes preserve each packet proof and picture identity`() {
        val nals = BlindProtocol.splitAnnexB(multiSlice)
        val groups = listOf(nals.take(2),nals.subList(2,5),nals.subList(5,8),nals.drop(8))
        for (side in listOf(BlindEncodedInput.Route.LEFT_SIDE, BlindEncodedInput.Route.RIGHT_SIDE)) {
            val pipeline = BlindAvcPipeline.open(plan(side),side,0,proof,1000)!!
            val output = mutableListOf<BlindAvcPictureAssembler.AccessUnit>()
            groups.forEachIndexed { ordinal,group ->
                val sample = 10L*(ordinal+1)
                val bytes = group.foldIndexed(byteArrayOf()) { i,out,nal ->
                    out + (if (i%2 == 0) byteArrayOf(0,0,1) else byteArrayOf(0,0,0,1)) + nal
                }
                val envelope = wireRecord(side,bytes)
                envelope.asList().chunked(2).forEachIndexed { i,part ->
                    val proofs = if (i == 0) listOf(BlindAvcPipeline.SampleProof(ordinal.toLong(),sample)) else emptyList()
                    val r = pipeline.feed(part.toByteArray(),100+sample,proof,proofs)
                    assertTrue(r is BlindAvcPipeline.Result.Candidates)
                    output.addAll((r as BlindAvcPipeline.Result.Candidates).units)
                }
            }
            val expected = listOf(nals.take(4)) + nals.drop(4).chunked(2).take(3)
            assertEquals(4,output.size)
            assertEquals(listOf(0L,1L,2L,3L),output.map { it.sequence })
            assertEquals(listOf(10L,20L,30L,40L),output.map { it.sampledAtMs })
            output.forEachIndexed { i,u ->
                assertArrayEquals(expected[i].fold(byteArrayOf()) { all,nal -> all+byteArrayOf(0,0,0,1)+nal },u.annexB)
            }
            assertTrue(output.all { pipeline.current(it,150,proof) })
            // Packet ordinal, not NAL ordinal, is the wire proof: replaying packet 3 revokes all output.
            val replay = wireRecord(side,byteArrayOf(0,0,1)+byteArrayOf(9,0x10))
            assertSame(BlindAvcPipeline.Result.Rejected,pipeline.feed(replay,151,proof,listOf(BlindAvcPipeline.SampleProof(3,151))))
            assertFalse(pipeline.current(output[0],152,proof))
        }
    }

    @Test
    fun `OEM packet end is a complete NAL boundary and malformed packets cannot borrow next bytes`() {
        val side = BlindEncodedInput.Route.RIGHT_SIDE
        val input = BlindEncodedInput()
        val ticket = input.begin(plan(side),side,proof,0,1000)!!
        val normalizer = BlindAvcNalStream(input,ticket)
        val payload = byteArrayOf(0,0,1,9,0x10,0,0,0,1,0x65,0x11)
        val chunk = input.accept(ticket,side,7,10,20,proof,wireRecord(side,payload)) as BlindEncodedInput.Result.Encoded
        val units = (normalizer.offer(chunk,20,proof) as BlindAvcNalStream.Result.Units).units
        assertEquals(listOf(0L,1L),units.map { it.number })
        assertEquals(listOf(10L,10L),units.map { it.sampledAtMs })
        assertArrayEquals(byteArrayOf(0x65,0x11),units[1].bytes) // complete last NAL without later prefix
        assertSame(BlindAvcNalStream.Result.Rejected,normalizer.offer(chunk,21,proof))
        assertFalse(input.current(ticket,21,proof))

        for (bad in listOf(byteArrayOf(0,0),byteArrayOf(0,0,1,9),byteArrayOf(9,0x10),
            payload+byteArrayOf(0,0,1))) {
            val p = BlindAvcPipeline.open(plan(side),side,0,proof,1000)!!
            assertSame(BlindAvcPipeline.Result.Rejected,p.feed(wireRecord(side,bad),10,proof,listOf(BlindAvcPipeline.SampleProof(0,1))))
            assertSame(BlindAvcPipeline.Result.Rejected,p.feed(wireRecord(side,payload),11,proof,listOf(BlindAvcPipeline.SampleProof(1,2))))
            assertFalse(p.alive(11,proof))
        }
        val p = BlindAvcPipeline.open(plan(side),side,0,proof,1000)!!
        val envelope = wireRecord(side,payload)
        assertTrue(p.feed(envelope.copyOf(3),10,proof,listOf(BlindAvcPipeline.SampleProof(0,1))) is BlindAvcPipeline.Result.Candidates)
        assertSame(BlindAvcPipeline.Result.Rejected,p.feed(envelope.copyOfRange(3,envelope.size),11,
            proof.copy(sourceLeaseConfirmed=false)))
        assertFalse(p.alive(12,proof))
    }

}
