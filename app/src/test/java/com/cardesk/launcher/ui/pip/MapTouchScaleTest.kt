package com.cardesk.launcher.ui.pip

import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE, application = android.app.Application::class)
class MapTouchScaleTest {
    @Test
    fun sizeLossCancelsOnlyOnceAndRequiresFreshDown() {
        val stream = MapTouchStream()
        fun next(action: Int, width: Int): Int? {
            val event = MotionEvent.obtain(10, 20, action, 2f, 3f, 0)
            val result = stream.next(event, 100, 100, width, 100)
            assertEquals(action, event.action)
            val sent = result?.action
            if (result !== event) result?.recycle()
            event.recycle()
            return sent
        }
        assertNull(next(MotionEvent.ACTION_DOWN, 0))
        assertNull(next(MotionEvent.ACTION_MOVE, 100))
        assertEquals(MotionEvent.ACTION_DOWN, next(MotionEvent.ACTION_DOWN, 200))
        assertEquals(MotionEvent.ACTION_CANCEL, next(MotionEvent.ACTION_MOVE, 0))
        assertNull(next(MotionEvent.ACTION_MOVE, 100))
        assertNull(next(MotionEvent.ACTION_UP, 100))
        assertEquals(MotionEvent.ACTION_DOWN, next(MotionEvent.ACTION_DOWN, 100))
        assertEquals(MotionEvent.ACTION_CANCEL, next(MotionEvent.ACTION_UP, 0))
        assertNull(next(MotionEvent.ACTION_CANCEL, 0))
    }

    @Test
    fun moveRetainsHistoryAndCancelEndsGesture() {
        val event = MotionEvent.obtain(10, 20, MotionEvent.ACTION_MOVE, 5f, 4f, 0)
        event.addBatch(30, 8f, 7f, 1f, 1f, 0)
        val out = requireNotNull(scaleMapTouch(event, 100, 100, 200, 300))
        try {
            assertEquals(1, out.historySize)
            assertEquals(20L, out.getHistoricalEventTime(0))
            assertEquals(10f, out.getHistoricalX(0), 0.01f)
            assertEquals(12f, out.getHistoricalY(0), 0.01f)
            assertEquals(16f, out.x, 0.01f)
            assertEquals(21f, out.y, 0.01f)
            assertEquals(8f, event.x, 0.01f)
        } finally {
            out.recycle()
            event.recycle()
        }
        val cancel = MotionEvent.obtain(10, 40, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        val copy = requireNotNull(scaleMapTouch(cancel, 100, 100, 200, 300))
        assertEquals(MotionEvent.ACTION_CANCEL, copy.action)
        copy.recycle()
        cancel.recycle()
    }

    @Test
    fun scalesBothPointersWithoutChangingInputOrLosingActionIndex() {
        val ids = Array(2) { MotionEvent.PointerProperties().apply { id = it + 3 } }
        val points = Array(2) { MotionEvent.PointerCoords().apply {
            x = 10f + it * 20f
            y = 50f + it * 10f
            pressure = 0.75f
        } }
        for (kind in listOf(MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP)) {
            val action = kind or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            val event = MotionEvent.obtain(10, 20, action, 2, ids, points, 0, 0, 1f, 1f,
                1, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            val out = requireNotNull(scaleMapTouch(event, 100, 200, 200, 100))
            try {
                assertSame(event, scaleMapTouch(event, 100, 200, 100, 200))
                assertNull(scaleMapTouch(event, 0, 200, 100, 200))
                assertNotSame(event, out)
                assertEquals(action, out.action)
                assertEquals(1, out.actionIndex)
                assertEquals(2, out.pointerCount)
                assertEquals(event.source, out.source)
                for (i in 0..1) {
                    assertEquals(i + 3, out.getPointerId(i))
                    assertEquals(points[i].x * 2, out.getX(i), 0.01f)
                    assertEquals(points[i].y / 2, out.getY(i), 0.01f)
                    assertEquals(points[i].x, event.getX(i), 0.01f)
                    assertEquals(0.75f, out.getPressure(i), 0.01f)
                }
            } finally {
                out.recycle()
                event.recycle()
            }
        }
    }
}
