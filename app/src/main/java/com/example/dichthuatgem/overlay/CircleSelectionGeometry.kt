package com.example.dichthuatgem.overlay

object CircleSelectionGeometry {

    private const val MIN_SELECTION_SPAN_PX = 28f
    private const val CONTEXT_PADDING_PX = 24f

    fun computeSelectionBounds(
        points: List<Pair<Float, Float>>,
        screenWidth: Int,
        screenHeight: Int
    ): PixelRect? {
        if (points.size < 2 || screenWidth <= 0 || screenHeight <= 0) return null

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        for ((x, y) in points) {
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }

        val rawW = maxX - minX
        val rawH = maxY - minY
        if (rawW < MIN_SELECTION_SPAN_PX && rawH < MIN_SELECTION_SPAN_PX) {
            return null
        }

        // Expand slightly if user drew a flat horizontal strike/underline over a single line of text
        val extraVertical = if (rawH < 48f) (48f - rawH) / 2f + CONTEXT_PADDING_PX else CONTEXT_PADDING_PX
        val extraHorizontal = if (rawW < 48f) (48f - rawW) / 2f + CONTEXT_PADDING_PX else CONTEXT_PADDING_PX

        val left = (minX - extraHorizontal).coerceIn(0f, screenWidth.toFloat() - 1f)
        val top = (minY - extraVertical).coerceIn(0f, screenHeight.toFloat() - 1f)
        val right = (maxX + extraHorizontal).coerceIn(left + 1f, screenWidth.toFloat())
        val bottom = (maxY + extraVertical).coerceIn(top + 1f, screenHeight.toFloat())

        return PixelRect(left = left, top = top, right = right, bottom = bottom)
    }
}
