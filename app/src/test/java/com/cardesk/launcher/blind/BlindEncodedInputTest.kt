package com.cardesk.launcher.blind

import org.junit.Assert.*
import org.junit.Test

class BlindEncodedInputTest {
    private fun device(build: String) = BlindSourcePlan.DeviceInfo(
        28, "qti/msmnile_gvmq/msmnile_gvmq:9/BUILD/$build:user/test-keys",
        listOf("arm64-v8a"), confirmedC11 = true,
    )
    private val ring = BlindSourcePlan.resolve(device("05190955"))
    private val sides = BlindSourcePlan.resolve(device("05191111")) // synthetic build, protocol candidate only
    private val proof = BlindEncodedInput.Evidence(true, true, true, true)

    private fun lpr(payload: ByteArray, type: Int = 1): ByteArray {
        val n = payload.size
        return byteArrayOf(76, 80, 82, 49, type.toByte(), (n ushr 24).toByte(),
            (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + payload
    }

    private fun oem(payload: ByteArray): ByteArray {
        val m = BlindProtocol.OEM_ENVELOPE_MAGIC
        val n = payload.size
        return byteArrayOf(m.toByte(), (m ushr 8).toByte(), (m ushr 16).toByte(), (m ushr 24).toByte(),
            n.toByte(), (n ushr 8).toByte(), (n ushr 16).toByte(), (n ushr 24).toByte()) + payload
    }

    @Test
    fun `ring and both side routes parse encoded records not display frames`() {
        val decoder = BlindEncodedInput()
        val fragment = byteArrayOf(0, 0) // split Annex-B prefix is a legitimate ring fragment
        val r = BlindEncodedInput.Route.RING_GRID
        val ringTicket = decoder.begin(ring, r, proof, 100, 250)!!
        assertFalse(decoder.current(ringTicket, 100, proof))
        val chunk = decoder.accept(ringTicket, r, 1, 101, 102, proof, lpr(fragment)) as BlindEncodedInput.Result.Encoded
        assertArrayEquals(fragment, chunk.bytes)
        assertEquals(101L, chunk.sampledAtMs)
        assertTrue(decoder.current(ringTicket, 102, proof))
        assertSame(BlindEncodedInput.Result.End, decoder.accept(ringTicket, r, 2, 103, 104, proof, lpr(byteArrayOf(), 2)))
        assertFalse(decoder.current(ringTicket, 104, proof))
        assertSame(BlindEncodedInput.Result.StaleSession, decoder.accept(ringTicket, r, 3, 105, 105, proof, lpr(fragment)))

        for (side in listOf(BlindEncodedInput.Route.LEFT_SIDE, BlindEncodedInput.Route.RIGHT_SIDE)) {
            val ticket = decoder.begin(sides, side, proof, 200, 250)!!
            val nal = byteArrayOf(0, 0, 1, 0x65, 0x12, 0x34)
            val part = decoder.accept(ticket, side, 0, 201, 202, proof, oem(nal)) as BlindEncodedInput.Result.Encoded
            assertArrayEquals(nal, part.bytes)
            decoder.close(ticket)
            assertFalse(decoder.current(ticket, 202, proof))
        }
    }

    @Test
    fun `routes and permission facts default to rejection`() {
        val decoder = BlindEncodedInput()
        val left = BlindEncodedInput.Route.LEFT_SIDE
        assertNull(decoder.begin(ring, left, proof, 100, 250))
        assertNull(decoder.begin(sides, left, BlindEncodedInput.Evidence(), 100, 250))
        assertNull(decoder.begin(sides, left, proof, 100, Long.MAX_VALUE))
        val ticket = decoder.begin(sides, left, proof, 100, 250)!!
        assertSame(BlindEncodedInput.Result.Rejected,
            decoder.accept(ticket, BlindEncodedInput.Route.RIGHT_SIDE, 1, 101, 101, proof, oem(byteArrayOf(0x65))))
        assertFalse(decoder.current(ticket, 101, proof))
    }

    @Test
    fun `bad record truncation extra terminal bytes and bad NAL revoke current session`() {
        val decoder = BlindEncodedInput()
        val r = BlindEncodedInput.Route.RING_GRID
        val record = lpr(byteArrayOf(1, 2))
        for (bad in listOf(record.copyOf(record.size - 1), record + byteArrayOf(1),
            lpr(byteArrayOf(), 3), lpr(byteArrayOf(), 2) + record)) {
            val ticket = decoder.begin(ring, r, proof, 100, 250)!!
            assertSame(BlindEncodedInput.Result.Rejected, decoder.accept(ticket, r, 1, 101, 102, proof, bad))
            assertFalse(decoder.current(ticket, 102, proof))
        }
        val side = BlindEncodedInput.Route.LEFT_SIDE
        for (bad in listOf(oem(byteArrayOf(0)), oem(byteArrayOf(0x80.toByte())),
            oem(byteArrayOf(24)), oem(byteArrayOf(0x65)) + byteArrayOf(0))) {
            val ticket = decoder.begin(sides, side, proof, 100, 250)!!
            assertSame(BlindEncodedInput.Result.Rejected, decoder.accept(ticket, side, 1, 101, 102, proof, bad))
        }
    }

    @Test
    fun `old callbacks duplicate ordinals and stale or revoked evidence fail closed`() {
        val decoder = BlindEncodedInput()
        val route = BlindEncodedInput.Route.LEFT_SIDE
        val nal = oem(byteArrayOf(0, 0, 0, 1, 0x65, 0x12))
        val old = decoder.begin(sides, route, proof, 100, 250)!!
        val ticket = decoder.begin(sides, route, proof, 101, 250)!!
        assertSame(BlindEncodedInput.Result.StaleSession,
            decoder.accept(old, route, 1, 102, 102, proof, nal))
        decoder.close(old)
        assertTrue(decoder.accept(ticket, route, 1, 102, 102, proof, nal) is BlindEncodedInput.Result.Encoded)
        assertSame(BlindEncodedInput.Result.Rejected, decoder.accept(ticket, route, 1, 103, 103, proof, nal))
        assertFalse(decoder.current(ticket, 103, proof))

        val gap = decoder.begin(sides, route, proof, 110, 250)!!
        assertTrue(decoder.accept(gap, route, 1, 111, 111, proof, nal) is BlindEncodedInput.Result.Encoded)
        assertSame(BlindEncodedInput.Result.Rejected, decoder.accept(gap, route, 3, 112, 112, proof, nal))

        val stale = decoder.begin(sides, route, proof, 200, 250)!!
        assertTrue(decoder.accept(stale, route, 1, 201, 202, proof, nal) is BlindEncodedInput.Result.Encoded)
        assertFalse(decoder.current(stale, 452, proof))
        assertSame(BlindEncodedInput.Result.StaleSession, decoder.accept(stale, route, 2, 453, 453, proof, nal))

        val revoked = decoder.begin(sides, route, proof, 500, 250)!!
        assertTrue(decoder.accept(revoked, route, 0, 501, 501, proof, nal) is BlindEncodedInput.Result.Encoded)
        assertFalse(decoder.current(revoked, 502, proof.copy(sourceLeaseConfirmed = false)))
        val future = decoder.begin(sides, route, proof, 600, 250)!!
        assertSame(BlindEncodedInput.Result.Rejected, decoder.accept(future, route, 1, 602, 601, proof, nal))
    }
}
