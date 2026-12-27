package com.cardesk.launcher.ui.pip

import android.graphics.Matrix
import android.view.MotionEvent

/** Copies every pointer, action index, downTime, all history samples, buttons and tools together. */
internal fun copyTouch(event: MotionEvent, vw: Int, vh: Int, dw: Int, dh: Int): MotionEvent? {
    val scale = TouchScale.between(vw, vh, dw, dh) ?: return null
    return MotionEvent.obtain(event).also {
        if (vw != dw || vh != dh) it.transform(Matrix().apply { setScale(scale.x, scale.y) })
    }
}
