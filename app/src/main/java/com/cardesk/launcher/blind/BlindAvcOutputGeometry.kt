package com.cardesk.launcher.blind

/** Pure geometry guard for Android's decoded-buffer format (inclusive crop coordinates).
 * Missing, partial, malformed or incompatible geometry cannot establish a decoded frame. */
internal object BlindAvcOutputGeometry {
    fun matches(expectedWidth: Int, expectedHeight: Int, width: Int?, height: Int?,
        left: Int?, right: Int?, top: Int?, bottom: Int?): Boolean {
        if (expectedWidth <= 0 || expectedHeight <= 0 || width == null || height == null ||
            width <= 0 || height <= 0) return false
        if (left == null && right == null && top == null && bottom == null) {
            return width == expectedWidth && height == expectedHeight
        }
        if (left == null || right == null || top == null || bottom == null) return false
        if (left < 0 || top < 0 || right < left || bottom < top || right >= width || bottom >= height) return false
        return right.toLong() - left + 1 == expectedWidth.toLong() &&
            bottom.toLong() - top + 1 == expectedHeight.toLong()
    }
}
