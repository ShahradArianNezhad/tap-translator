package com.germantranslator.overlay

/** A selected rectangle in real-display pixels, plus the display size it was drawn on. */
internal data class ScreenRegion(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val screenWidth: Int,
    val screenHeight: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun isValid(): Boolean =
        screenWidth > 0 &&
            screenHeight > 0 &&
            left >= 0 &&
            top >= 0 &&
            right > left &&
            bottom > top &&
            right <= screenWidth &&
            bottom <= screenHeight
}
