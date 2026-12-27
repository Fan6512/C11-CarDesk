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
            val out = scaleMapTouch(event, 100, 200, 200, 100)
            try {
                assertSame(event, scaleMapTouch(event, 100, 200, 100, 200))
                assertSame(event, scaleMapTouch(event, 0, 200, 100, 200))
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
