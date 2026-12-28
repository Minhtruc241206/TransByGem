package com.example.dichthuatgem.engine

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Refines Gemini Vision bounding boxes (`box_2d`) on bright/paper surfaces (handwritten manga,
 * fanart comics, handwritten notes): if a box drifted onto blank white paper (< 2% ink pixels),
 * snaps it onto the nearest unclaimed dark neutral ink cluster while ignoring colored hair/skin/art.
 */
object VisionBoxRefiner {

    fun refineVisionRegion(
        bitmap: Bitmap,
        box: ScreenRect,
        occupiedRects: List<ScreenRect>
    ): ScreenRect {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 32 || h < 32) return box

        return snapEmptyBoxToInk(
            box = box,
            imageWidth = w,
            imageHeight = h,
            occupiedRects = occupiedRects,
            isDarkInk = { x, y ->
                val c = bitmap.getPixel(x, y)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val lum = (r * 77 + g * 150 + b * 29) shr 8
                val sat = maxOf(r, g, b) - minOf(r, g, b)
                // Dark neutral handwritten/printed ink (excludes colorful purple hair, red icons, peach skin)
                lum < 145 && sat < 55
            },
            isBrightBackground = { x, y ->
                val c = bitmap.getPixel(x, y)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val lum = (r * 77 + g * 150 + b * 29) shr 8
                val sat = maxOf(r, g, b) - minOf(r, g, b)
                lum > 205 && sat < 42
            }
        )
    }

    fun snapEmptyBoxToInk(
        box: ScreenRect,
        imageWidth: Int,
        imageHeight: Int,
        occupiedRects: List<ScreenRect>,
        isDarkInk: (Int, Int) -> Boolean,
        isBrightBackground: (Int, Int) -> Boolean
    ): ScreenRect {
        val isUnclaimedInk: (Int, Int) -> Boolean = { x, y ->
            isDarkInk(x, y) && occupiedRects.none { r ->
                x.toFloat() in r.left..r.right && y.toFloat() in r.top..r.bottom
            }
        }

        val (origInk, origBright) = measureRatios(box, imageWidth, imageHeight, isUnclaimedInk, isBrightBackground)

        // Only apply paper/bubble ink-snapping on bright uniform canvases (never distort colored anime artwork)
        if (origInk + origBright < 0.62f) return box

        // If box already covers real handwritten ink strokes, keep it anchored where Gemini placed it
        if (origInk >= 0.02f) return box

        val boxW = box.width.coerceAtLeast(24f)
        val boxH = box.height.coerceAtLeast(24f)
        val maxShiftX = (imageWidth * 0.30f).coerceAtLeast(boxW * 1.4f)
        val maxShiftY = (imageHeight * 0.14f).coerceAtLeast(boxH * 0.8f)

        val minX = (box.left - maxShiftX).coerceAtLeast(0f)
        val maxX = (box.left + maxShiftX).coerceAtMost((imageWidth - boxW).coerceAtLeast(0f))
        val minY = (box.top - maxShiftY).coerceAtLeast(0f)
        val maxY = (box.top + maxShiftY).coerceAtMost((imageHeight - boxH).coerceAtLeast(0f))

        val stepX = (boxW * 0.22f).coerceIn(8f, 28f)
        val stepY = (boxH * 0.22f).coerceIn(8f, 24f)
        val diagNorm = hypot(maxShiftX.toDouble(), maxShiftY.toDouble()).toFloat().coerceAtLeast(1f)

        var bestRect: ScreenRect? = null
        var bestScore = Float.NEGATIVE_INFINITY

        var cy = minY
        while (cy <= maxY + 0.5f) {
            var cx = minX
            while (cx <= maxX + 0.5f) {
                val cand = ScreenRect(cx, cy, cx + boxW, cy + boxH)
                if (occupiedRects.none { overlapRatio(it, cand) > 0.15f }) {
                    val (ink, bright) = measureRatios(cand, imageWidth, imageHeight, isUnclaimedInk, isBrightBackground)
                    // Genuine handwritten text has moderate dark-ink density on a bright paper/bubble canvas
                    if ((ink + bright) >= 0.65f && ink in 0.03f..0.48f) {
                        val dist = hypot((cand.centerX - box.centerX).toDouble(), (cand.centerY - box.centerY).toDouble()).toFloat()
                        val proximity = 1f - (dist / diagNorm).coerceIn(0f, 1f)
                        val inkQuality = min(ink, 0.20f) / 0.20f
                        val score = proximity * 0.65f + inkQuality * 0.35f
                        if (score > bestScore) {
                            bestScore = score
                            bestRect = cand
                        }
                    }
                }
                cx += stepX
            }
            cy += stepY
        }

        val winner = bestRect ?: return box
        return expandAndTightenAroundInkCluster(winner, imageWidth, imageHeight, isUnclaimedInk)
    }

    /**
     * Captures the full contiguous handwritten word/phrase around a detected ink hit (bridging small
     * character-to-character whitespace gaps up to 14px) and returns a cleanly padded tight box.
     */
    private fun expandAndTightenAroundInkCluster(
        seed: ScreenRect,
        imageWidth: Int,
        imageHeight: Int,
        isUnclaimedInk: (Int, Int) -> Boolean
    ): ScreenRect {
        val sx0 = seed.left.toInt().coerceIn(0, imageWidth - 1)
        val sx1 = seed.right.toInt().coerceIn(sx0 + 1, imageWidth - 1)
        val sy0 = seed.top.toInt().coerceIn(0, imageHeight - 1)
        val sy1 = seed.bottom.toInt().coerceIn(sy0 + 1, imageHeight - 1)

        var minIx = sx1
        var maxIx = sx0
        var minIy = sy1
        var maxIy = sy0
        var found = false

        val initStepX = max(1, (sx1 - sx0) / 28)
        val initStepY = max(1, (sy1 - sy0) / 28)
        var y = sy0
        while (y <= sy1) {
            var x = sx0
            while (x <= sx1) {
                if (isUnclaimedInk(x, y)) {
                    if (x < minIx) minIx = x
                    if (x > maxIx) maxIx = x
                    if (y < minIy) minIy = y
                    if (y > maxIy) maxIy = y
                    found = true
                }
                x += initStepX
            }
            y += initStepY
        }
        if (!found) return seed

        val maxGrowX = (seed.width * 1.5f).toInt().coerceIn(36, 160)
        val maxGrowY = (seed.height * 1.2f).toInt().coerceIn(24, 120)
        val charGap = 14

        // Grow left/right across adjacent handwritten strokes separated by <= charGap whitespace
        var gap = 0
        var cur = minIx - 2
        val leftLimit = (minIx - maxGrowX).coerceAtLeast(0)
        while (cur >= leftLimit && gap <= charGap) {
            if (columnHasInk(cur, minIy, maxIy, isUnclaimedInk)) {
                minIx = cur
                gap = 0
            } else {
                gap += 2
            }
            cur -= 2
        }

        gap = 0
        cur = maxIx + 2
        val rightLimit = (maxIx + maxGrowX).coerceAtMost(imageWidth - 1)
        while (cur <= rightLimit && gap <= charGap) {
            if (columnHasInk(cur, minIy, maxIy, isUnclaimedInk)) {
                maxIx = cur
                gap = 0
            } else {
                gap += 2
            }
            cur += 2
        }

        // Grow top/bottom across vertical handwritten strokes separated by <= charGap whitespace
        gap = 0
        cur = minIy - 2
        val topLimit = (minIy - maxGrowY).coerceAtLeast(0)
        while (cur >= topLimit && gap <= charGap) {
            if (rowHasInk(cur, minIx, maxIx, isUnclaimedInk)) {
                minIy = cur
                gap = 0
            } else {
                gap += 2
            }
            cur -= 2
        }

        gap = 0
        cur = maxIy + 2
        val botLimit = (maxIy + maxGrowY).coerceAtMost(imageHeight - 1)
        while (cur <= botLimit && gap <= charGap) {
            if (rowHasInk(cur, minIx, maxIx, isUnclaimedInk)) {
                maxIy = cur
                gap = 0
            } else {
                gap += 2
            }
            cur += 2
        }

        val pad = 8f
        val left = (minIx - pad).coerceIn(0f, (imageWidth - 20f).coerceAtLeast(0f))
        val top = (minIy - pad).coerceIn(0f, (imageHeight - 20f).coerceAtLeast(0f))
        val right = (maxIx + pad).coerceIn(left + 20f, imageWidth.toFloat())
        val bottom = (maxIy + pad).coerceIn(top + 20f, imageHeight.toFloat())
        return ScreenRect(left, top, right, bottom)
    }

    private fun columnHasInk(x: Int, y0: Int, y1: Int, isInk: (Int, Int) -> Boolean): Boolean {
        val step = max(1, (y1 - y0) / 16)
        var y = y0
        while (y <= y1) {
            if (isInk(x, y)) return true
            y += step
        }
        return false
    }

    private fun rowHasInk(y: Int, x0: Int, x1: Int, isInk: (Int, Int) -> Boolean): Boolean {
        val step = max(1, (x1 - x0) / 16)
        var x = x0
        while (x <= x1) {
            if (isInk(x, y)) return true
            x += step
        }
        return false
    }

    private fun measureRatios(
        rect: ScreenRect,
        imageWidth: Int,
        imageHeight: Int,
        isDarkInk: (Int, Int) -> Boolean,
        isBrightBackground: (Int, Int) -> Boolean
    ): Pair<Float, Float> {
        val x0 = rect.left.toInt().coerceIn(0, imageWidth - 1)
        val x1 = rect.right.toInt().coerceIn(x0, imageWidth - 1)
        val y0 = rect.top.toInt().coerceIn(0, imageHeight - 1)
        val y1 = rect.bottom.toInt().coerceIn(y0, imageHeight - 1)

        var total = 0
        var ink = 0
        var bright = 0
        val grid = 10
        for (gx in 0..grid) {
            val px = x0 + ((x1 - x0) * gx) / grid
            for (gy in 0..grid) {
                val py = y0 + ((y1 - y0) * gy) / grid
                total++
                if (isDarkInk(px, py)) ink++
                else if (isBrightBackground(px, py)) bright++
            }
        }
        val denom = total.coerceAtLeast(1).toFloat()
        return (ink / denom) to (bright / denom)
    }

    private fun overlapRatio(a: ScreenRect, b: ScreenRect): Float {
        val ox = max(0f, min(a.right, b.right) - max(a.left, b.left))
        val oy = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val minArea = min(a.width * a.height, b.width * b.height).coerceAtLeast(1f)
        return (ox * oy) / minArea
    }
}
