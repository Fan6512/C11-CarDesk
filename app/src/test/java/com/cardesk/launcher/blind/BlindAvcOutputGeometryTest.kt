package com.cardesk.launcher.blind

import org.junit.Assert.*
import org.junit.Test

class BlindAvcOutputGeometryTest {
    private fun matches(width: Int? = 64, height: Int? = 64, left: Int? = null, right: Int? = null,
        top: Int? = null, bottom: Int? = null) =
        BlindAvcOutputGeometry.matches(64,64,width,height,left,right,top,bottom)

    @Test
    fun `exact coded or bounded inclusive crop dimensions accepted`() {
        assertTrue(matches())
        assertTrue(matches(80,80,8,71,8,71))
        assertTrue(matches(64,64,0,63,0,63))
    }

    @Test
    fun `missing invalid dimensions or partial crop cannot admit output`() {
        assertFalse(matches(null,64))
        assertFalse(matches(64,null))
        assertFalse(matches(0,64))
        assertFalse(matches(64,-1))
        assertFalse(matches(80,64))
        assertFalse(matches(80,80,0,63,0,null))
        assertFalse(matches(80,80,null,63,0,63))
        assertFalse(matches(80,80,0,null,0,63))
        assertFalse(matches(80,80,0,63,null,63))
    }

    @Test
    fun `crop must be within positive coded rectangle and match SPS visible size`() {
        assertFalse(matches(64,64,-1,62,0,63))
        assertFalse(matches(64,64,0,63,-1,62))
        assertFalse(matches(64,64,1,64,0,63))
        assertFalse(matches(64,64,0,63,1,64))
        assertFalse(matches(80,80,64,1,0,63))
        assertFalse(matches(80,80,0,63,64,1))
        assertFalse(matches(80,80,0,62,0,63))
        assertFalse(matches(80,80,0,63,0,62))
        assertFalse(matches(Int.MAX_VALUE,80,Int.MAX_VALUE-63,Int.MAX_VALUE,0,63))
        assertFalse(BlindAvcOutputGeometry.matches(0,64,64,64,null,null,null,null))
    }
}
