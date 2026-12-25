package com.cardesk.launcher.blind

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException

/**
 * [BlindProtocol] 纯 JVM 单测：LPR1、OEM 封装帧、/mnt/mmap 环影头与槽数据、Annex-B 拆分。
 */
class BlindProtocolTest {

    // ------------------------------------------------------------ LPR1

    private fun lpr1(type: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf('L'.code.toByte(), 'P'.code.toByte(), 'R'.code.toByte(), '1'.code.toByte()))
        out.write(type)
        val len = payload.size
        out.write(byteArrayOf((len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte()))
        out.write(payload)
        return out.toByteArray()
    }

    @Test
    fun `lpr1 reads data frame then end marker then clean eof`() {
        val payload = byteArrayOf(0, 0, 0, 1, 0x67, 0x42.toByte())
        val stream = ByteArrayInputStream(lpr1(1, payload) + lpr1(2, ByteArray(0)))
        val first = BlindProtocol.readLpr1(stream)
        assertTrue(first is BlindProtocol.Lpr1Frame.Data)
        assertArrayEquals(payload, (first as BlindProtocol.Lpr1Frame.Data).payload)
        assertEquals(BlindProtocol.Lpr1Frame.End, BlindProtocol.readLpr1(stream))
        assertNull(BlindProtocol.readLpr1(stream))
    }

    @Test
    fun `lpr1 invalid helper state and bad type length are reported as invalid`() {
        val invalid = BlindProtocol.readLpr1(ByteArrayInputStream(lpr1(3, ByteArray(0))))
        assertTrue(invalid is BlindProtocol.Lpr1Frame.Invalid)

        // type=1 但长度为 0：非法
        val zeroLen = BlindProtocol.readLpr1(ByteArrayInputStream(lpr1(1, ByteArray(0))))
        assertTrue(zeroLen is BlindProtocol.Lpr1Frame.Invalid)

        // type=2 但长度不为 0：非法
        val endWithLen = BlindProtocol.readLpr1(ByteArrayInputStream(lpr1(2, byteArrayOf(1))))
        assertTrue(endWithLen is BlindProtocol.Lpr1Frame.Invalid)

        // 魔数不符
        val badMagic = BlindProtocol.readLpr1(ByteArrayInputStream(ByteArray(16) { 0x41 }))
        assertTrue(badMagic is BlindProtocol.Lpr1Frame.Invalid)
    }

    @Test
    fun `lpr1 rejects frame length above slot limit`() {
        val header = ByteArray(9)
        header[0] = 'L'.code.toByte()
        header[1] = 'P'.code.toByte()
        header[2] = 'R'.code.toByte()
        header[3] = '1'.code.toByte()
        header[4] = 1
        val tooBig = BlindProtocol.LPR1_MAX_FRAME_BYTES + 1
        header[5] = (tooBig ushr 24).toByte()
        header[6] = (tooBig ushr 16).toByte()
        header[7] = (tooBig ushr 8).toByte()
        header[8] = tooBig.toByte()
        val frame = BlindProtocol.readLpr1(ByteArrayInputStream(header))
        assertTrue(frame is BlindProtocol.Lpr1Frame.Invalid)
    }

    @Test
    fun `lpr1 truncated payload throws eof`() {
        val full = lpr1(1, ByteArray(10) { 1 })
        val truncated = full.copyOfRange(0, full.size - 3)
        try {
            BlindProtocol.readLpr1(ByteArrayInputStream(truncated))
            fail("expected EOFException")
        } catch (expected: EOFException) {
            // ok
        }
    }

    @Test
    fun `parseLpr1Header handles offset`() {
        val bytes = byteArrayOf(9, 9) + lpr1(1, ByteArray(5))
        val header = BlindProtocol.parseLpr1Header(bytes, 2)
        assertNotNull(header)
        assertEquals(1, header!!.type)
        assertEquals(5, header.length)
        assertNull(BlindProtocol.parseLpr1Header(bytes, 0))
    }

    @Test
    fun `bad offsets and non progressing input rejected`() {
        val bytes = lpr1(1, byteArrayOf(1))
        assertNull(BlindProtocol.parseLpr1Header(bytes, -1))
        assertNull(BlindProtocol.parseLpr1Header(bytes, Int.MAX_VALUE))
        val stalled = object : java.io.InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        try {
            BlindProtocol.readLpr1(stalled)
            fail("non progressing input must not loop")
        } catch (expected: java.io.IOException) {
            assertTrue(expected.message!!.contains("no progress"))
        }
    }

    // ------------------------------------------------------------ OEM 封装帧

    private fun oem(payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val magic = BlindProtocol.OEM_ENVELOPE_MAGIC
        out.write(byteArrayOf(magic.toByte(), (magic ushr 8).toByte(), (magic ushr 16).toByte(), (magic ushr 24).toByte()))
        val len = payload.size
        out.write(byteArrayOf(len.toByte(), (len ushr 8).toByte(), (len ushr 16).toByte(), (len ushr 24).toByte()))
        out.write(payload)
        return out.toByteArray()
    }

    @Test
    fun `oem envelope round trips two frames and clean eof`() {
        val a = byteArrayOf(0x65, 0x01, 0x02)
        val b = ByteArray(300) { it.toByte() }
        val stream = ByteArrayInputStream(oem(a) + oem(b))
        assertArrayEquals(a, BlindProtocol.readOemEnvelope(stream))
        assertArrayEquals(b, BlindProtocol.readOemEnvelope(stream))
        assertNull(BlindProtocol.readOemEnvelope(stream))
    }

    @Test
    fun `oem envelope rejects bad magic and invalid length`() {
        val badMagic = ByteArray(8 + 4)
        badMagic[0] = 0x11
        try {
            BlindProtocol.readOemEnvelope(ByteArrayInputStream(badMagic))
            fail("expected IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message!!.contains("magic"))
        }

        val zeroLen = ByteArray(8)
        val magic = BlindProtocol.OEM_ENVELOPE_MAGIC
        zeroLen[0] = magic.toByte()
        zeroLen[1] = (magic ushr 8).toByte()
        zeroLen[2] = (magic ushr 16).toByte()
        zeroLen[3] = (magic ushr 24).toByte()
        try {
            BlindProtocol.readOemEnvelope(ByteArrayInputStream(zeroLen))
            fail("expected IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message!!.contains("length"))
        }
    }

    @Test
    fun `oem envelope truncated payload throws eof`() {
        val full = oem(ByteArray(20) { 7 })
        val truncated = full.copyOfRange(0, full.size - 5)
        try {
            BlindProtocol.readOemEnvelope(ByteArrayInputStream(truncated))
            fail("expected EOFException")
        } catch (expected: EOFException) {
            // ok
        }
    }

    // ------------------------------------------------------------ /mnt/mmap 环影缓冲

    private fun ringHead(seq: Long, flag: Int, slot: Int): ByteArray {
        val b = ByteArray(BlindProtocol.RING_HEAD_BYTES)
        b[0] = (seq ushr 24).toByte()
        b[1] = (seq ushr 16).toByte()
        b[2] = (seq ushr 8).toByte()
        b[3] = seq.toByte()
        b[4] = flag.toByte()
        b[5] = (slot ushr 24).toByte()
        b[6] = (slot ushr 16).toByte()
        b[7] = (slot ushr 8).toByte()
        b[8] = slot.toByte()
        return b
    }

    @Test
    fun `ring head parses big endian sequence flag and slot`() {
        val head = BlindProtocol.parseRingHead(ringHead(0x01020304L, 0, 3))
        assertNotNull(head)
        assertEquals(0x01020304L, head!!.sequence)
        assertEquals(0, head.flag)
        assertEquals(3, head.slot)
        assertTrue(head.valid)

        val flagged = BlindProtocol.parseRingHead(ringHead(7L, 1, 0))!!
        assertFalse(flagged.valid)
        assertFalse(BlindProtocol.parseRingHead(ringHead(7L, 0, -1))!!.valid)
        assertFalse(BlindProtocol.parseRingHead(ringHead(7L, 0, BlindProtocol.RING_SLOTS_AROUND))!!.valid)
    }

    @Test
    fun `ring head sequence is treated as unsigned 32 bit`() {
        val head = BlindProtocol.parseRingHead(ringHead(0xFFFFFFFFL, 0, 4))!!
        assertEquals(0xFFFFFFFFL, head.sequence)
    }

    @Test
    fun `ring head rejects short buffer`() {
        assertNull(BlindProtocol.parseRingHead(ByteArray(19)))
    }

    private fun ringSlot(payload: ByteArray): ByteArray {
        val len = payload.size
        val head = byteArrayOf((len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte())
        return head + payload
    }

    @Test
    fun `ring slot parses length prefixed payload and tolerates trailing bytes`() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        assertArrayEquals(payload, BlindProtocol.parseRingSlot(ringSlot(payload) + byteArrayOf(9, 9)))
        assertNull(BlindProtocol.parseRingSlot(byteArrayOf(1, 2, 3)))
        // 声明长度超过实际数据
        assertNull(BlindProtocol.parseRingSlot(ringSlot(payload).copyOfRange(0, 8)))
        // 长度 0 / 超上限
        assertNull(BlindProtocol.parseRingSlot(byteArrayOf(0, 0, 0, 0)))
        val tooBig = BlindProtocol.RING_MAX_SLOT_BYTES + 1
        assertNull(
            BlindProtocol.parseRingSlot(
                byteArrayOf((tooBig ushr 24).toByte(), (tooBig ushr 16).toByte(), (tooBig ushr 8).toByte(), tooBig.toByte()),
            ),
        )
    }

    // ------------------------------------------------------------ Annex-B

    @Test
    fun `splitAnnexB handles three and four byte start codes and leading garbage`() {
        val data = byteArrayOf(
            0x55, 0x66, // 垃圾前缀
            0, 0, 0, 1, 0x67, 0x42, // NAL1（4 字节起始码）
            0, 0, 1, 0x68, 0x01, // NAL2（3 字节起始码）
            0, 0, 0, 1, // 空 NAL
            0, 0, 1, 0x65, 0x02, 0x03, // NAL3
        )
        val nals = BlindProtocol.splitAnnexB(data)
        assertEquals(3, nals.size)
        assertArrayEquals(byteArrayOf(0x67, 0x42), nals[0])
        assertArrayEquals(byteArrayOf(0x68, 0x01), nals[1])
        assertArrayEquals(byteArrayOf(0x65, 0x02, 0x03), nals[2])
    }

    @Test
    fun `splitAnnexB returns empty for data without start code`() {
        assertTrue(BlindProtocol.splitAnnexB(byteArrayOf(1, 2, 3, 4, 5)).isEmpty())
        assertTrue(BlindProtocol.splitAnnexB(ByteArray(0)).isEmpty())
    }
}
