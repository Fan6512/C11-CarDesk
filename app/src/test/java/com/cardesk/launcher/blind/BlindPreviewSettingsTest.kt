package com.cardesk.launcher.blind

import org.junit.Assert.*
import org.junit.Test

class BlindPreviewSettingsTest {
    @Test
    fun `defaults and malformed legacy input remain preview only automatic source`() {
        val d = BlindPreviewSettings()
        assertEquals(BlindPreviewSettings.Source.AUTO, d.source)
        assertEquals(d, BlindPreviewSettings.decode(""))
        assertEquals(d, BlindPreviewSettings.decode("x".repeat(1025)))
        val encoded = BlindPreviewSettings.encode(d)
        assertEquals(d, BlindPreviewSettings.decode(encoded))
        assertEquals(d, BlindPreviewSettings.decode(encoded.replace("|AUTO|", "|unknown|")))
        assertEquals(d, BlindPreviewSettings.decode(encoded + "|enabled=true"))
        assertFalse(encoded.contains("enabled"))
    }

    @Test
    fun `bounds and sync preserve separate positions and other profiles`() {
        val d = BlindPreviewSettings()
        val bad = BlindPreviewSettings.Window(x = Int.MAX_VALUE, y = -5, width = 999, height = 0,
            yaw = -999, pitch = 999, zoom = 0, rotation = 720).normalized()
        assertEquals(85, bad.width)
        assertEquals(15, bad.x)
        assertEquals(15, bad.height)
        assertEquals(0, bad.y)
        assertEquals(-90, bad.yaw)
        assertEquals(45, bad.pitch)
        assertEquals(50, bad.zoom)
        assertEquals(0, bad.rotation)
        val both = d.normal.copy(syncSize = true).normalized()
        val updated = both.withWindow(false, both.right.copy(width = 51, height = 60, x = 30, mirror = true))
        assertEquals(51, updated.left.width)
        assertEquals(60, updated.left.height)
        assertEquals(51, updated.right.width)
        assertEquals(4, updated.left.x)
        assertEquals(30, updated.right.x)
        assertFalse(updated.left.mirror)
        assertTrue(updated.right.mirror)
        val config = d.withWindows(BlindPreviewSettings.Mode.RAIN, updated).copy(showDelayMs = Int.MAX_VALUE, hideDelayMs = -1)
        val readBack = BlindPreviewSettings.decode(BlindPreviewSettings.encode(config))
        assertEquals(d.normal, readBack.normal)
        assertEquals(d.narrow, readBack.narrow)
        assertEquals(updated, readBack.rain)
        assertEquals(3000, readBack.showDelayMs)
        assertEquals(0, readBack.hideDelayMs)
    }

    @Test
    fun `cancel restore and save are explicit and atomic for preview preferences`() {
        var written: BlindPreviewSettings? = null
        val saved = BlindPreviewSettings(source = BlindPreviewSettings.Source.SIDES)
        val canceled = BlindPreviewEdit(saved) { written = it }
        canceled.modify { it.copy(source = BlindPreviewSettings.Source.RING) }
        canceled.cancel()
        canceled.save()
        assertNull(written)
        val reset = BlindPreviewEdit(saved) { written = it }
        reset.modify { BlindPreviewSettings() }
        assertNull(written)
        reset.save()
        assertEquals(BlindPreviewSettings(), written)
        reset.modify { saved }
        reset.save()
        assertEquals(BlindPreviewSettings(), written)
    }
}
