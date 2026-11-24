package com.example.posebenchmark

internal data class CameraFramePadding(val left: Float = 0f, val top: Float = 0f,
                                       val right: Float = 0f, val bottom: Float = 0f) {
    companion object {
        private const val GRID = 48
        private const val MAX_BAND = 12
        private const val SAMPLE_STEP = 3

        /** Detect solid black, paired bands around a nonblack image. */
        fun detect(width: Int, height: Int, pixel: (Int, Int) -> Int): CameraFramePadding {
            if (width < GRID || height < GRID) return CameraFramePadding()
            fun band(horizontal: Boolean, reverse: Boolean): Int {
                var shade = -1
                for (depth in 0..MAX_BAND) {
                    val level = if (reverse) GRID - 1 - depth else depth
                    for (cross in MAX_BAND until (GRID - MAX_BAND) step SAMPLE_STEP) {
                        val x = if (horizontal) cross else level
                        val y = if (horizontal) level else cross
                        val rgb = pixel(x * (width - 1) / (GRID - 1), y * (height - 1) / (GRID - 1))
                        val red = (rgb shr 16) and 255
                        val green = (rgb shr 8) and 255
                        val blue = rgb and 255
                        // Limited-range camera buffers can encode black as gray 16.
                        if (shade < 0) shade = green
                        if (maxOf(red, green, blue) > 24 ||
                            maxOf(red, green, blue) - minOf(red, green, blue) > 3 ||
                            kotlin.math.abs(green - shade) > 3) return depth
                    }
                }
                return 0
            }
            val left = band(false, false)
            val right = band(false, true)
            val top = band(true, false)
            val bottom = band(true, true)
            // The one-sample minimum also permits a slightly off-center source.
            val vertical = top >= 1 && bottom >= 1 && top + bottom >= 4
            val horizontal = left >= 1 && right >= 1 && left + right >= 4
            return CameraFramePadding(
                if (horizontal) left.toFloat() / (GRID - 1) else 0f,
                if (vertical) top.toFloat() / (GRID - 1) else 0f,
                if (horizontal) right.toFloat() / (GRID - 1) else 0f,
                if (vertical) bottom.toFloat() / (GRID - 1) else 0f
            )
        }
    }
}
