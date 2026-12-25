package com.cardesk.launcher.blind

import org.junit.Assert.*
import org.junit.Test

class BlindDemoPlaneLayoutTest {
    @Test
    fun `short stride and missing actual pixels reject before reading`() {
        assertNull(BlindDemoPlaneLayout.verified(960,768,958,1,0,960*768))
        assertNull(BlindDemoPlaneLayout.verified(480,384,958,2,0,960*384))
        assertNull(BlindDemoPlaneLayout.verified(4,3,8,1,2,21)) // last real pixel at 21
        assertNull(BlindDemoPlaneLayout.verified(4,3,8,1,-1,22))
        assertNull(BlindDemoPlaneLayout.verified(4,3,8,1,22,22))
        assertNull(BlindDemoPlaneLayout.verified(Int.MAX_VALUE,Int.MAX_VALUE,Int.MAX_VALUE,2,0,Int.MAX_VALUE))
    }

    @Test
    fun `positive buffer position and padding work without trailing row padding`() {
        val p = requireNotNull(BlindDemoPlaneLayout.verified(4,3,8,1,2,22))
        assertEquals(2,p.address(0,0)); assertEquals(5,p.address(3,0))
        assertEquals(10,p.address(0,1)); assertEquals(21,p.address(3,2))
        assertNull(p.address(4,0)); assertNull(p.address(5,1)); assertNull(p.address(-1,0))
        assertNull(p.address(0,-1)); assertNull(p.address(0,3))
    }

    @Test
    fun `interleaved chroma separate positions and stride two are legal`() {
        // Shared UV memory: actual pixels U=0,2,4 and V=1,3,5 with 2 bytes row padding.
        // Last row has only the six used bytes, and each view may expose a different limit.
        val u = requireNotNull(BlindDemoPlaneLayout.verified(3,2,8,2,0,13))
        val v = requireNotNull(BlindDemoPlaneLayout.verified(3,2,8,2,1,14))
        assertEquals(4,u.address(2,0)); assertEquals(5,v.address(2,0))
        assertEquals(12,u.address(2,1)); assertEquals(13,v.address(2,1))
        assertNull(u.address(3,0)); assertNull(v.address(3,1))
        assertEquals(3,BlindDemoPlaneLayout.halfCeiling(5))
        assertEquals(2,BlindDemoPlaneLayout.halfCeiling(4))
        assertEquals(1_073_741_824,BlindDemoPlaneLayout.halfCeiling(Int.MAX_VALUE))
    }
}
