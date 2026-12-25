package com.cardesk.launcher.blind

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class BlindDemoClipTest {
    @Test
    fun `bundled fixed synthetic AVC groups are valid and tampering rejects`() {
        val file = sequenceOf(File("src/main/res/raw/blind_demo_avc.h264"),File("app/src/main/res/raw/blind_demo_avc.h264"))
            .first { it.isFile }
        val raw = file.readBytes()
        val clip = BlindDemoClip.parse(raw)
        assertEquals(7,clip.units.size)
        assertEquals(960,clip.config.width); assertEquals(768,clip.config.height)
        assertTrue(clip.units.all { it.isNotEmpty() })
        assertTrue(runCatching { BlindDemoClip.parse(raw.copyOf().also { it[100] = (it[100].toInt() xor 1).toByte() }) }.isFailure)
        assertTrue(runCatching { BlindDemoClip.parse(raw.copyOf(raw.size-1)) }.isFailure)
    }

    @Test
    fun `synthetic projection matches neutral math and applies mirror rotation zoom`() {
        val w = BlindPreviewSettings.Window(zoom=100,width=40,height=40)
        val p = FisheyeProjection.projectScreen(0.75,0.3)
        assertEquals(p.u.toInt() to p.v.toInt(),BlindDemoProjection.pixel(0.75,0.3,w,true))
        assertEquals(BlindDemoProjection.pixel(0.25,0.3,w,true),BlindDemoProjection.pixel(0.75,0.3,w.copy(mirror=true),true))
        assertEquals(BlindDemoProjection.pixel(0.3,0.25,w,false),BlindDemoProjection.pixel(0.75,0.3,w.copy(rotation=90),false))
        assertNotEquals(BlindDemoProjection.pixel(0.75,0.3,w,true),BlindDemoProjection.pixel(0.75,0.3,w.copy(zoom=200),true))
        assertNotEquals(BlindDemoProjection.pixel(0.75,0.3,w,true),BlindDemoProjection.pixel(0.75,0.3,w.copy(yaw=20),true))
        assertNull(BlindDemoProjection.pixel(Double.NaN,0.3,w,true))
        val map = BlindDemoProjection.mapping(w,true)
        assertEquals(240*192,map.size)
        assertTrue(map.all { it == -1 || it in 0 until 960*768 })
        assertTrue(map.any { it >= 0 })
    }
}
