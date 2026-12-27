package com.cardesk.launcher.ui.pip

internal data class TouchScale(val x: Float, val y: Float) {
    companion object {
        fun between(vw: Int, vh: Int, dw: Int, dh: Int): TouchScale? =
            if (minOf(vw, vh, dw, dh) <= 0) null else TouchScale(dw.toFloat() / vw, dh.toFloat() / vh)
    }
}
