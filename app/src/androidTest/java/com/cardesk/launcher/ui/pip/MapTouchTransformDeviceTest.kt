package com.cardesk.launcher.ui.pip

import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.runner.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MapTouchTransformDeviceTest {
    private val props = arrayOf(7, 19).map { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
    private fun coords(a: Float, b: Float) = arrayOf(a, b).map {
        MotionEvent.PointerCoords().apply { x = it; y = it + 1f; pressure = .7f; size = .3f }
    }.toTypedArray()
    private fun event(action: Int) = MotionEvent.obtain(100, 115, action, 2, props, coords(10f, 20f), 0, 0, 1f, 1f,
        4, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)

    @Test fun transformedPointerUpKeepsIdsActionIndexClockAndOriginal() {
        val e = event(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
        try {
            val out = copyTouch(e, 100, 200, 200, 100)!!
            try {
                assertEquals(e.action, out.action); assertEquals(1, out.actionIndex); assertEquals(2, out.pointerCount)
                assertEquals(7, out.getPointerId(0)); assertEquals(19, out.getPointerId(1))
                assertEquals(40f, out.getX(1), .01f); assertEquals(10.5f, out.getY(1), .01f)
                assertEquals(e.downTime, out.downTime); assertEquals(e.eventTime, out.eventTime)
                assertEquals(e.source, out.source); assertEquals(e.getToolType(1), out.getToolType(1))
                assertEquals(20f, e.getX(1), .01f); assertEquals(e.getPressure(1), out.getPressure(1), .01f)
            } finally { out.recycle() }
        } finally { e.recycle() }
    }
    @Test fun historicalPinchSamplesSurviveScaling() {
        val e = event(MotionEvent.ACTION_MOVE)
        try {
            e.addBatch(122, coords(8f, 28f), 0)
            val out = copyTouch(e, 100, 100, 200, 300)!!
            try {
                assertEquals(1, out.historySize); assertEquals(115L, out.getHistoricalEventTime(0))
                assertEquals(40f, out.getHistoricalX(1, 0), .01f); assertEquals(63f, out.getHistoricalY(1, 0), .01f)
                assertEquals(16f, out.getX(0), .01f); assertEquals(56f, out.getX(1), .01f)
                assertEquals(122L, out.eventTime)
            } finally { out.recycle() }
        } finally { e.recycle() }
    }
}
