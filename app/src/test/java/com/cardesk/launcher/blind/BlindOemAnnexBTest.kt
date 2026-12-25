package com.cardesk.launcher.blind

import org.junit.Assert.*
import org.junit.Test

class BlindOemAnnexBTest {
    private val p3 = byteArrayOf(0,0,1)
    private val p4 = byteArrayOf(0,0,0,1)
    private val a = byteArrayOf(9,0x10)
    private val b = byteArrayOf(0x65,1,0,0,3,1,0x11) // escaped 00 00 01 is payload, not a delimiter
    @Test
    fun `single or multi NAL packets require authentic three or four byte start codes`() {
        for (prefix in listOf(p3,p4)) {
            val one = requireNotNull(BlindOemAnnexB.split(prefix+a))
            assertEquals(1,one.size); assertArrayEquals(a,one[0])
        }
        val units = requireNotNull(BlindOemAnnexB.split(p4+a+p3+b+p4+a))
        assertEquals(3,units.size)
        assertArrayEquals(a,units[0]); assertArrayEquals(b,units[1]); assertArrayEquals(a,units[2])
    }
    @Test
    fun `naked NALs and ambiguous or malformed AnnexB boundaries reject whole packet`() {
        for (bad in listOf(
            byteArrayOf(),a, b, byteArrayOf(1)+p4+a, p3,p4,p4+byteArrayOf(9),
            p3+p4+a,p4+a+p3,p4+a+p4+byteArrayOf(9),p4+a+byteArrayOf(0,0),
            p4+byteArrayOf(0x89.toByte(),0x10),p4+byteArrayOf(24,1),p4+byteArrayOf(0,1),
            p4+byteArrayOf(0x65,0,0,2,0x11),p4+byteArrayOf(0x65,0,0,3),
            p4+byteArrayOf(0x65,0,0,3,4), p4+a+byteArrayOf(0)+p4+b,
            ByteArray(BlindProtocol.OEM_ENVELOPE_MAX_PAYLOAD+1)
        )) assertNull(BlindOemAnnexB.split(bad))
    }
    @Test
    fun `max NAL count is enforced before consuming any oversized packet`() {
        val valid = ByteArray(1024*(p3.size+a.size))
        repeat(1024) { (p3+a).copyInto(valid,it*(p3.size+a.size)) }
        assertEquals(1024,BlindOemAnnexB.split(valid)?.size)
        assertNull(BlindOemAnnexB.split(valid+p3+a))
    }
}
