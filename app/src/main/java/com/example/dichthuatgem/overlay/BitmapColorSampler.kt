package com.example.dichthuatgem.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object BitmapColorSampler {

    fun enrichColors(bitmap: Bitmap, boxes: List<OverlayBox>): List<OverlayBox> {
        val bmpW = bitmap.width
        val bmpH = bitmap.height
        if (bmpW <= 4 || bmpH <= 4) return boxes

        return boxes.map { box ->
            val samples = sampleInteriorGrid(bitmap, box.rect)
            val isComplexArt = !box.isBubble &&
                BubbleLayoutCalculator.isComplexIllustrationBackground(samples)

            if (isComplexArt) {
                // Google-style feathered background blur inpainting + high-contrast halo stroke!
                val (patchBitmap, avgLum) = buildFeatheredBlurPatch(
                    source = bitmap,
                    rect = box.rect,
                    rotationDeg = box.rotationDeg,
                    isVertical = box.isVertical
                )
                val textColor = if (avgLum >= 168.0) {
                    Color.rgb(38, 33, 30)      // Rich dark charcoal-brown on bright glow (like "Tôi không biết")
                } else {
                    Color.rgb(252, 253, 255)   // Crisp white on vibrant/dark glow (like "câu chuyện")
                }
                val strokeColor = if (avgLum >= 168.0) {
                    Color.argb(215, 255, 255, 255) // Soft bright halo around dark letters
                } else {
                    Color.argb(200, 18, 22, 32)    // Soft dark halo around light letters
                }

                box.copy(
                    backgroundArgb = Color.TRANSPARENT,
                    textArgb = textColor,
                    blurPatch = patchBitmap,
                    strokeArgb = strokeColor
                )
            } else {
                val bgRgb = BubbleLayoutCalculator.pickSeamlessBackgroundRgb(samples)
                val inkRgb = BubbleLayoutCalculator.pickOriginalInkRgb(samples, bgRgb)

                val bgArgb = Color.argb(255, bgRgb.first, bgRgb.second, bgRgb.third)
                val textArgb = Color.rgb(inkRgb.first, inkRgb.second, inkRgb.third)

                box.copy(
                    backgroundArgb = bgArgb,
                    textArgb = textArgb,
                    blurPatch = null,
                    strokeArgb = null
                )
            }
        }
    }

    /**
     * Builds an oriented, ink-suppressed, Gaussian-approximated blurred patch with soft
     * feathered alpha edges so original artwork text melts naturally into surrounding colors
     * just like Google Translate / Circle to Search.
     */
    private fun buildFeatheredBlurPatch(
        source: Bitmap,
        rect: PixelRect,
        rotationDeg: Float,
        isVertical: Boolean
    ): Pair<Bitmap, Double> {
        val rawW = (if (isVertical) rect.height else rect.width).coerceAtLeast(16f)
        val rawH = (if (isVertical) rect.width else rect.height).coerceAtLeast(16f)
        // Downsample large patches slightly for ultra-fast (<3ms) silky-smooth blur
        val downscale = (180f / max(rawW, rawH)).coerceIn(0.32f, 1f)
        val pw = (rawW * downscale).toInt().coerceIn(16, 220)
        val ph = (rawH * downscale).toInt().coerceIn(12, 220)

        val patch = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(patch)
        val matrix = Matrix().apply {
            postTranslate(-rect.centerX, -rect.centerY)
            if (abs(rotationDeg) > 0.5f) {
                postRotate(-rotationDeg)
            }
            postScale(pw / rawW, ph / rawH)
            postTranslate(pw * 0.5f, ph * 0.5f)
        }
        canvas.drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))

        val pixels = IntArray(pw * ph)
        patch.getPixels(pixels, 0, pw, 0, 0, pw, ph)

        // Step 1: Suppress sharp extreme white/dark text stroke outlines inside core using perimeter interpolation
        inpaintCoreStrokesFromPerimeter(pixels, pw, ph)

        // Step 2: 3-pass separable box blur (= smooth Gaussian blur)
        val radius = (min(pw, ph) / 5).coerceIn(4, 16)
        val temp = IntArray(pw * ph)
        repeat(3) {
            boxBlurHorizontal(pixels, temp, pw, ph, radius)
            boxBlurVertical(temp, pixels, pw, ph, radius)
        }

        // Compute average luminance inside core for contrast text/stroke selection
        var lumSum = 0.0
        var lumCount = 0
        val cx0 = (pw * 0.2f).toInt()
        val cx1 = (pw * 0.8f).toInt().coerceAtLeast(cx0 + 1)
        val cy0 = (ph * 0.2f).toInt()
        val cy1 = (ph * 0.8f).toInt().coerceAtLeast(cy0 + 1)
        for (y in cy0 until cy1) {
            val row = y * pw
            for (x in cx0 until cx1) {
                val c = pixels[row + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                lumSum += 0.299 * r + 0.587 * g + 0.114 * b
                lumCount++
            }
        }
        val avgLum = if (lumCount > 0) lumSum / lumCount else 180.0

        // Step 3: Smooth feathered alpha edges (outer 18% fades smoothly 0 -> 246)
        val featherX = (pw * 0.18f).coerceAtLeast(3f)
        val featherY = (ph * 0.20f).coerceAtLeast(3f)
        for (y in 0 until ph) {
            val dy = min(y.toFloat(), (ph - 1 - y).toFloat())
            val ay = (dy / featherY).coerceIn(0f, 1f)
            val smoothY = ay * ay * (3f - 2f * ay)
            val row = y * pw
            for (x in 0 until pw) {
                val dx = min(x.toFloat(), (pw - 1 - x).toFloat())
                val ax = (dx / featherX).coerceIn(0f, 1f)
                val smoothX = ax * ax * (3f - 2f * ax)
                val alpha = (246f * smoothX * smoothY).toInt().coerceIn(0, 246)
                pixels[row + x] = (pixels[row + x] and 0x00FFFFFF) or (alpha shl 24)
            }
        }

        patch.setPixels(pixels, 0, pw, 0, 0, pw, ph)
        return patch to avgLum
    }

    private fun inpaintCoreStrokesFromPerimeter(pixels: IntArray, pw: Int, ph: Int) {
        if (pw < 8 || ph < 8) return
        val marginY = (ph * 0.14f).toInt().coerceIn(1, ph / 3)
        val marginX = (pw * 0.10f).toInt().coerceIn(1, pw / 3)

        for (y in marginY until (ph - marginY)) {
            val ty = (y - marginY).toFloat() / (ph - 2 * marginY).coerceAtLeast(1).toFloat()
            val leftEdge = pixels[y * pw + (marginX / 2)]
            val rightEdge = pixels[y * pw + (pw - 1 - marginX / 2)]

            for (x in marginX until (pw - marginX)) {
                val tx = (x - marginX).toFloat() / (pw - 2 * marginX).coerceAtLeast(1).toFloat()
                val topEdge = pixels[(marginY / 2) * pw + x]
                val botEdge = pixels[(ph - 1 - marginY / 2) * pw + x]

                val bgR = (((1f - ty) * ((topEdge shr 16) and 0xFF) + ty * ((botEdge shr 16) and 0xFF)) * 0.6f +
                    ((1f - tx) * ((leftEdge shr 16) and 0xFF) + tx * ((rightEdge shr 16) and 0xFF)) * 0.4f).toInt()
                val bgG = (((1f - ty) * ((topEdge shr 8) and 0xFF) + ty * ((botEdge shr 8) and 0xFF)) * 0.6f +
                    ((1f - tx) * ((leftEdge shr 8) and 0xFF) + tx * ((rightEdge shr 8) and 0xFF)) * 0.4f).toInt()
                val bgB = (((1f - ty) * (topEdge and 0xFF) + ty * (botEdge and 0xFF)) * 0.6f +
                    ((1f - tx) * (leftEdge and 0xFF) + tx * (rightEdge and 0xFF)) * 0.4f).toInt()

                val idx = y * pw + x
                val c = pixels[idx]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF

                val diff = abs(r - bgR) + abs(g - bgG) + abs(b - bgB)
                // Blend high-contrast letter strokes/outlines strongly toward surrounding background gradient
                if (diff > 65) {
                    val nr = (bgR * 78 + r * 22) / 100
                    val ng = (bgG * 78 + g * 22) / 100
                    val nb = (bgB * 78 + b * 22) / 100
                    pixels[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
            }
        }
    }

    private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val kernel = radius * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -radius..radius) {
                val px = src[row + k.coerceIn(0, w - 1)]
                sumR += (px shr 16) and 0xFF
                sumG += (px shr 8) and 0xFF
                sumB += px and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = (0xFF shl 24) or
                    ((sumR / kernel) shl 16) or
                    ((sumG / kernel) shl 8) or
                    (sumB / kernel)
                val outPx = src[row + (x - radius).coerceIn(0, w - 1)]
                val inPx = src[row + (x + radius + 1).coerceIn(0, w - 1)]
                sumR += ((inPx shr 16) and 0xFF) - ((outPx shr 16) and 0xFF)
                sumG += ((inPx shr 8) and 0xFF) - ((outPx shr 8) and 0xFF)
                sumB += (inPx and 0xFF) - (outPx and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val kernel = radius * 2 + 1
        for (x in 0 until w) {
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -radius..radius) {
                val px = src[k.coerceIn(0, h - 1) * w + x]
                sumR += (px shr 16) and 0xFF
                sumG += (px shr 8) and 0xFF
                sumB += px and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = (0xFF shl 24) or
                    ((sumR / kernel) shl 16) or
                    ((sumG / kernel) shl 8) or
                    (sumB / kernel)
                val outPx = src[(y - radius).coerceIn(0, h - 1) * w + x]
                val inPx = src[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                sumR += ((inPx shr 16) and 0xFF) - ((outPx shr 16) and 0xFF)
                sumG += ((inPx shr 8) and 0xFF) - ((outPx shr 8) and 0xFF)
                sumB += (inPx and 0xFF) - (outPx and 0xFF)
            }
        }
    }

    fun expandInsideUniformBackground(
        bitmap: Bitmap,
        rect: PixelRect,
        bgArgb: Int,
        isBubble: Boolean
    ): PixelRect {
        if (Color.alpha(bgArgb) == 0) return rect
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 8 || h <= 8) return rect

        val bgR = Color.red(bgArgb)
        val bgG = Color.green(bgArgb)
        val bgB = Color.blue(bgArgb)

        val isTallVertical = rect.height > rect.width * 1.25f
        val maxExpandX = when {
            isBubble && isTallVertical -> (rect.height * 0.24f).toInt().coerceIn(16, 46)
            isBubble -> 14
            else -> 3
        }
        val maxExpandY = if (isBubble) 10 else 1

        var left = rect.left.toInt().coerceIn(0, w - 1)
        var right = rect.right.toInt().coerceIn(left + 1, w - 1)
        var top = rect.top.toInt().coerceIn(0, h - 1)
        var bottom = rect.bottom.toInt().coerceIn(top + 1, h - 1)

        var moved = 0
        while (moved < maxExpandX && left > 2) {
            if (isVerticalLineUniform(bitmap, left - 2, top, bottom, bgR, bgG, bgB)) {
                left -= 2
                moved += 2
            } else break
        }
        moved = 0
        while (moved < maxExpandX && right < w - 3) {
            if (isVerticalLineUniform(bitmap, right + 2, top, bottom, bgR, bgG, bgB)) {
                right += 2
                moved += 2
            } else break
        }
        moved = 0
        while (moved < maxExpandY && top > 2) {
            if (isHorizontalLineUniform(bitmap, left, right, top - 2, bgR, bgG, bgB)) {
                top -= 2
                moved += 2
            } else break
        }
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
