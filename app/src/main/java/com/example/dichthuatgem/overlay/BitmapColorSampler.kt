package com.example.dichthuatgem.overlay

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

object BitmapColorSampler {

    fun enrichColors(bitmap: Bitmap, boxes: List<OverlayBox>): List<OverlayBox> {
        val bmpW = bitmap.width
        val bmpH = bitmap.height
        if (bmpW <= 4 || bmpH <= 4) return boxes

        return boxes.map { box ->
            val samples = sampleInteriorGrid(bitmap, box.rect)
            val (r, g, b) = BubbleLayoutCalculator.pickSeamlessBackgroundRgb(samples)
            val luminance = 0.299 * r + 0.587 * g + 0.114 * b

            val bgArgb = Color.argb(255, r, g, b)
            val textArgb = if (luminance > 140.0) {
                Color.rgb(15, 17, 22)
            } else {
                Color.rgb(248, 250, 252)
            }

            box.copy(backgroundArgb = bgArgb, textArgb = textArgb)
        }
    }

    /**
     * Expands an exact OCR bounding box slightly outward strictly inside uniform bubble background
     * (stopping immediately before any dark comic ink border or panel line), giving vertical
     * Japanese/Chinese speech bubbles comfortable horizontal width for Vietnamese text.
     */
    fun expandInsideUniformBackground(
        bitmap: Bitmap,
        rect: PixelRect,
        bgArgb: Int,
        isBubble: Boolean
    ): PixelRect {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 8 || h <= 8) return rect

        val bgR = Color.red(bgArgb)
        val bgG = Color.green(bgArgb)
        val bgB = Color.blue(bgArgb)

        val isTallVertical = rect.height > rect.width * 1.25f
        val maxExpandX = when {
            isBubble && isTallVertical -> (rect.height * 0.24f).toInt().coerceIn(16, 46)
            isBubble -> 18
            else -> 6
        }
        val maxExpandY = if (isBubble) 12 else 4

        var left = rect.left.toInt().coerceIn(0, w - 1)
        var right = rect.right.toInt().coerceIn(left + 1, w - 1)
        var top = rect.top.toInt().coerceIn(0, h - 1)
        var bottom = rect.bottom.toInt().coerceIn(top + 1, h - 1)

        // Expand left
        var moved = 0
        while (moved < maxExpandX && left > 2) {
            if (isVerticalLineUniform(bitmap, left - 2, top, bottom, bgR, bgG, bgB)) {
                left -= 2
                moved += 2
            } else break
        }
        // Expand right
        moved = 0
        while (moved < maxExpandX && right < w - 3) {
            if (isVerticalLineUniform(bitmap, right + 2, top, bottom, bgR, bgG, bgB)) {
                right += 2
                moved += 2
            } else break
        }
        // Expand top
        moved = 0
        while (moved < maxExpandY && top > 2) {
            if (isHorizontalLineUniform(bitmap, left, right, top - 2, bgR, bgG, bgB)) {
                top -= 2
                moved += 2
            } else break
        }
        // Expand bottom
        moved = 0
        while (moved < maxExpandY && bottom < h - 3) {
            if (isHorizontalLineUniform(bitmap, left, right, bottom + 2, bgR, bgG, bgB)) {
                bottom += 2
                moved += 2
            } else break
        }

        return PixelRect(
            left = left.toFloat(),
            top = top.toFloat(),
            right = right.toFloat(),
            bottom = bottom.toFloat()
        )
    }

    private fun isVerticalLineUniform(
        bitmap: Bitmap,
        x: Int,
        yStart: Int,
        yEnd: Int,
        bgR: Int,
        bgG: Int,
        bgB: Int
    ): Boolean {
        val samples = 7
        var matches = 0
        val span = (yEnd - yStart).coerceAtLeast(1)
        for (i in 0 until samples) {
            val y = (yStart + (span * (i + 1)) / (samples + 1)).coerceIn(0, bitmap.height - 1)
            val c = bitmap.getPixel(x, y)
            if (isCloseColor(c, bgR, bgG, bgB)) matches++
        }
        return matches >= samples - 1
    }

    private fun isHorizontalLineUniform(
        bitmap: Bitmap,
        xStart: Int,
        xEnd: Int,
        y: Int,
        bgR: Int,
        bgG: Int,
        bgB: Int
    ): Boolean {
        val samples = 7
        var matches = 0
        val span = (xEnd - xStart).coerceAtLeast(1)
        for (i in 0 until samples) {
            val x = (xStart + (span * (i + 1)) / (samples + 1)).coerceIn(0, bitmap.width - 1)
            val c = bitmap.getPixel(x, y)
            if (isCloseColor(c, bgR, bgG, bgB)) matches++
        }
        return matches >= samples - 1
    }

    private fun isCloseColor(pixel: Int, r: Int, g: Int, b: Int): Boolean {
        return abs(Color.red(pixel) - r) <= 30 &&
            abs(Color.green(pixel) - g) <= 30 &&
            abs(Color.blue(pixel) - b) <= 30
    }

    private fun sampleInteriorGrid(
        bitmap: Bitmap,
        rect: PixelRect
    ): List<Triple<Int, Int, Int>> {
        val w = bitmap.width
        val h = bitmap.height

        val xStart = (rect.left + rect.width * 0.08f).toInt().coerceIn(0, w - 1)
        val xEnd = (rect.right - rect.width * 0.08f).toInt().coerceIn(xStart, w - 1)
        val yStart = (rect.top + rect.height * 0.08f).toInt().coerceIn(0, h - 1)
        val yEnd = (rect.bottom - rect.height * 0.08f).toInt().coerceIn(yStart, h - 1)

        val samples = ArrayList<Triple<Int, Int, Int>>(49)
        val gridSteps = 6
        for (gx in 0..gridSteps) {
            val tx = gx.toFloat() / gridSteps
            val px = (xStart + ((xEnd - xStart) * tx)).toInt().coerceIn(0, w - 1)
            for (gy in 0..gridSteps) {
                val ty = gy.toFloat() / gridSteps
                val py = (yStart + ((yEnd - yStart) * ty)).toInt().coerceIn(0, h - 1)
                val c = bitmap.getPixel(px, py)
                samples.add(Triple(Color.red(c), Color.green(c), Color.blue(c)))
            }
        }
        return samples
    }
}
