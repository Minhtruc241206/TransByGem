package com.example.dichthuatgem.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

object BackgroundInpaintEngine {

    /**
     * Classifies whether the actual outer ring around a text region is a truly flat uniform surface
     * (like a closed white manga bubble or solid UI card) or complex multi-color artwork/video.
     *
     * Requires >= 84% outer-ring color consistency to prevent ever pasting giant opaque white
     * stickers over anime characters, clothing, or multi-color backgrounds!
     */
    fun classifyBackground(outerRingSamples: List<Rgb>): BackgroundKind {
        if (outerRingSamples.size < 8) return BackgroundKind.COMPLEX_ARTWORK
        val dominant = findDominantColor(outerRingSamples)
        val matching = outerRingSamples.count { px ->
            abs(px.r - dominant.r) + abs(px.g - dominant.g) + abs(px.b - dominant.b) <= 44
        }
        return if (matching.toFloat() / outerRingSamples.size >= 0.84f) {
            BackgroundKind.UNIFORM_SURFACE
        } else {
            BackgroundKind.COMPLEX_ARTWORK
        }
    }

    /**
     * Extracts readable, original-matched typography colors (preserving vibrant anime subtitle colors
     * like coral-pink, gold, red, orange, green, blue, purple) + subtle contrast halo on artwork.
     */
    fun chooseTypographyStyle(
        interiorSamples: List<Rgb>,
        backgroundRgb: Rgb,
        isComplexArt: Boolean
    ): TypographyStyle {
        val bgLum = backgroundRgb.luminance
        val surfaceArgb = if (isComplexArt) {
            0x00000000
        } else {
            packArgb(255, backgroundRgb.r, backgroundRgb.g, backgroundRgb.b)
        }

        val fallbackText = if (bgLum >= 152.0) Rgb(22, 20, 24) else Rgb(252, 253, 255)
        val haloArgb = if (isComplexArt) {
            if (bgLum >= 165.0) packArgb(215, 255, 255, 255) else packArgb(215, 14, 18, 28)
        } else {
            null
        }

        if (interiorSamples.isEmpty()) {
            return TypographyStyle(
                textArgb = packArgb(255, fallbackText.r, fallbackText.g, fallbackText.b),
                surfaceArgb = surfaceArgb,
                haloArgb = haloArgb
            )
        }

        // Separate pixels contrasting strongly against the local background (= original letter ink)
        val inkCandidates = interiorSamples
            .map { px ->
                val dist = abs(px.r - backgroundRgb.r) + abs(px.g - backgroundRgb.g) + abs(px.b - backgroundRgb.b)
                px to dist
            }
            .filter { it.second >= 85 }
            .sortedByDescending { it.second }

        if (inkCandidates.size < 3) {
            return TypographyStyle(
                textArgb = packArgb(255, fallbackText.r, fallbackText.g, fallbackText.b),
                surfaceArgb = surfaceArgb,
                haloArgb = haloArgb
            )
        }

        // Prefer vivid chromatic ink if original text is brightly colored (e.g. coral-pink anime subtitle or colored headline)
        val vividInk = inkCandidates.map { it.first }.filter { it.saturation >= 48 }
        val chosenPool = if (vividInk.size >= 4) {
            vividInk.take((vividInk.size * 0.6f).toInt().coerceAtLeast(3))
        } else {
            inkCandidates.take((inkCandidates.size * 0.45f).toInt().coerceAtLeast(3)).map { it.first }
        }

        val avgInk = Rgb(
            r = chosenPool.sumOf { it.r } / chosenPool.size,
            g = chosenPool.sumOf { it.g } / chosenPool.size,
            b = chosenPool.sumOf { it.b } / chosenPool.size
        )

        val lumGap = abs(avgInk.luminance - bgLum)
        val finalInk = when {
            lumGap >= 58.0 -> avgInk
            avgInk.saturation >= 65 && bgLum < 120.0 -> Rgb(
                r = (avgInk.r + 55).coerceAtMost(255),
                g = (avgInk.g + 55).coerceAtMost(255),
                b = (avgInk.b + 55).coerceAtMost(255)
            )
            bgLum >= 152.0 -> Rgb(
                r = (avgInk.r * 0.58f).toInt(),
                g = (avgInk.g * 0.58f).toInt(),
                b = (avgInk.b * 0.58f).toInt()
            )
            else -> fallbackText
        }

        val finalHalo = if (isComplexArt) {
            if (finalInk.luminance >= 140.0) {
                packArgb(215, 14, 18, 28)   // Dark clean outline around light/coral text
            } else {
                packArgb(215, 255, 255, 255) // Soft bright halo around dark text
            }
        } else {
            null
        }

        return TypographyStyle(
            textArgb = packArgb(255, finalInk.r, finalInk.g, finalInk.b),
            surfaceArgb = surfaceArgb,
            haloArgb = finalHalo
        )
    }

    private fun packArgb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    /**
     * Full pixel analysis + selective inpainting for a detected text box on [bitmap].
     * Returns (BackgroundKind, TypographyStyle, optional feathered inpaint patch, optional expanded rect).
     */
    fun analyzeAndInpaint(
        bitmap: Bitmap,
        bmpRect: ScreenRect,
        rotationDeg: Float
    ): AnalyzedRegion {
        val outerRing = sampleOuterRing(bitmap, bmpRect)
        val interior = sampleInteriorGrid(bitmap, bmpRect)
        val kind = classifyBackground(outerRing)

        if (kind == BackgroundKind.UNIFORM_SURFACE) {
            val bgRgb = snapCleanPaperRgb(outerRing)
            val expanded = expandInsideUniformSurface(bitmap, bmpRect, bgRgb)
            val style = chooseTypographyStyle(interior, bgRgb, isComplexArt = false)
            return AnalyzedRegion(
                kind = kind,
                style = style,
                refinedBmpRect = expanded,
                inpaintPatch = null
            )
        }

        // Complex artwork/anime/video: build a feathered, stroke-suppressed Gaussian inpaint patch
        val (patch, avgCoreRgb) = buildSeamlessInpaintPatch(bitmap, bmpRect, rotationDeg)
        val style = chooseTypographyStyle(interior, avgCoreRgb, isComplexArt = true)
        return AnalyzedRegion(
            kind = BackgroundKind.COMPLEX_ARTWORK,
            style = style,
            refinedBmpRect = bmpRect,
            inpaintPatch = patch
        )
    }

    data class AnalyzedRegion(
        val kind: BackgroundKind,
        val style: TypographyStyle,
        val refinedBmpRect: ScreenRect,
        val inpaintPatch: Bitmap?
    )

    private fun buildSeamlessInpaintPatch(
        source: Bitmap,
        rect: ScreenRect,
        rotationDeg: Float
    ): Pair<Bitmap, Rgb> {
        // Add subtle 12% soft-feather halo margin around text so edge blend fades smoothly to 0
        val rawW = (rect.width * 1.12f).coerceAtLeast(20f)
        val rawH = (rect.height * 1.16f).coerceAtLeast(18f)
        val scale = (180f / max(rawW, rawH)).coerceIn(0.32f, 1f)
        val pw = (rawW * scale).toInt().coerceIn(20, 210)
        val ph = (rawH * scale).toInt().coerceIn(16, 210)

        val patch = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(patch)
        val matrix = Matrix().apply {
            postTranslate(-rect.centerX, -rect.centerY)
            if (abs(rotationDeg) > 0.5f) postRotate(-rotationDeg)
            postScale(pw / rawW, ph / rawH)
            postTranslate(pw * 0.5f, ph * 0.5f)
        }
        canvas.drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))

        val pixels = IntArray(pw * ph)
        patch.getPixels(pixels, 0, pw, 0, 0, pw, ph)

        // 1. Replace high-contrast text strokes & white glows inside the core with surrounding ring colors
        inpaintTextStrokes(pixels, pw, ph)

        // 2. Smooth 3-pass separable box blur (= Gaussian blur)
        val radius = (min(pw, ph) / 4).coerceIn(5, 18)
        val temp = IntArray(pw * ph)
        repeat(3) {
            boxBlurH(pixels, temp, pw, ph, radius)
            boxBlurV(temp, pixels, pw, ph, radius)
        }

        // Compute average core background RGB for accurate ink contrast selection
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var count = 0
        val x0 = (pw * 0.22f).toInt()
        val x1 = (pw * 0.78f).toInt().coerceAtLeast(x0 + 1)
        val y0 = (ph * 0.22f).toInt()
        val y1 = (ph * 0.78f).toInt().coerceAtLeast(y0 + 1)
        for (y in y0 until y1) {
            val row = y * pw
            for (x in x0 until x1) {
                val c = pixels[row + x]
                sumR += (c shr 16) and 0xFF
                sumG += (c shr 8) and 0xFF
                sumB += c and 0xFF
                count++
            }
        }
        val avgRgb = if (count > 0) {
            Rgb((sumR / count).toInt(), (sumG / count).toInt(), (sumB / count).toInt())
        } else {
            Rgb(128, 128, 128)
        }

        // 3. Super-ellipse feathered alpha mask: fades smoothly to 0 around all edges & corners (ZERO sticker look!)
        val halfW = (pw * 0.5f).coerceAtLeast(1f)
        val halfH = (ph * 0.5f).coerceAtLeast(1f)
        for (y in 0 until ph) {
            val ny = abs((y + 0.5f - halfH) / halfH)
            val row = y * pw
            for (x in 0 until pw) {
                val nx = abs((x + 0.5f - halfW) / halfW)
                // Super-ellipse distance (p = 3.2): flat full coverage over text core, silky soft corners & edges
                val dist = (nx.toDouble().pow(3.2) + ny.toDouble().pow(3.2)).pow(1.0 / 3.2).toFloat()
                val t = ((1.0f - dist) / 0.28f).coerceIn(0f, 1f)
                val smooth = t * t * (3f - 2f * t)
                val alpha = (242f * smooth).toInt().coerceIn(0, 242)
                pixels[row + x] = (pixels[row + x] and 0x00FFFFFF) or (alpha shl 24)
            }
        }

        patch.setPixels(pixels, 0, pw, 0, 0, pw, ph)
        return patch to avgRgb
    }

    private fun inpaintTextStrokes(pixels: IntArray, pw: Int, ph: Int) {
        if (pw < 8 || ph < 8) return
        val mY = (ph * 0.14f).toInt().coerceIn(1, ph / 3)
        val mX = (pw * 0.10f).toInt().coerceIn(1, pw / 3)

        for (y in mY until (ph - mY)) {
            val ty = (y - mY).toFloat() / (ph - 2 * mY).coerceAtLeast(1).toFloat()
            val leftPx = pixels[y * pw + (mX / 2)]
            val rightPx = pixels[y * pw + (pw - 1 - mX / 2)]

            for (x in mX until (pw - mX)) {
                val tx = (x - mX).toFloat() / (pw - 2 * mX).coerceAtLeast(1).toFloat()
                val topPx = pixels[(mY / 2) * pw + x]
                val botPx = pixels[(ph - 1 - mY / 2) * pw + x]

                val bgR = (((1f - ty) * ((topPx shr 16) and 0xFF) + ty * ((botPx shr 16) and 0xFF)) * 0.65f +
                    ((1f - tx) * ((leftPx shr 16) and 0xFF) + tx * ((rightPx shr 16) and 0xFF)) * 0.35f).toInt()
                val bgG = (((1f - ty) * ((topPx shr 8) and 0xFF) + ty * ((botPx shr 8) and 0xFF)) * 0.65f +
                    ((1f - tx) * ((leftPx shr 8) and 0xFF) + tx * ((rightPx shr 8) and 0xFF)) * 0.35f).toInt()
                val bgB = (((1f - ty) * (topPx and 0xFF) + ty * (botPx and 0xFF)) * 0.65f +
                    ((1f - tx) * (leftPx and 0xFF) + tx * (rightPx and 0xFF)) * 0.35f).toInt()

                val idx = y * pw + x
                val c = pixels[idx]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF

                val diff = abs(r - bgR) + abs(g - bgG) + abs(b - bgB)
                // Strongly suppress text strokes & glowing outlines while keeping real background intact
                if (diff > 48) {
                    val nr = (bgR * 86 + r * 14) / 100
                    val ng = (bgG * 86 + g * 14) / 100
                    val nb = (bgB * 86 + b * 14) / 100
                    pixels[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
            }
        }
    }

    private fun boxBlurH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val k = r * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) {
                val p = src[row + i.coerceIn(0, w - 1)]
                sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = (0xFF shl 24) or ((sr / k) shl 16) or ((sg / k) shl 8) or (sb / k)
                val outP = src[row + (x - r).coerceIn(0, w - 1)]
                val inP = src[row + (x + r + 1).coerceIn(0, w - 1)]
                sr += ((inP shr 16) and 0xFF) - ((outP shr 16) and 0xFF)
                sg += ((inP shr 8) and 0xFF) - ((outP shr 8) and 0xFF)
                sb += (inP and 0xFF) - (outP and 0xFF)
            }
        }
    }

    private fun boxBlurV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val k = r * 2 + 1
        for (x in 0 until w) {
            var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) {
                val p = src[i.coerceIn(0, h - 1) * w + x]
                sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = (0xFF shl 24) or ((sr / k) shl 16) or ((sg / k) shl 8) or (sb / k)
                val outP = src[(y - r).coerceIn(0, h - 1) * w + x]
                val inP = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                sr += ((inP shr 16) and 0xFF) - ((outP shr 16) and 0xFF)
                sg += ((inP shr 8) and 0xFF) - ((outP shr 8) and 0xFF)
                sb += (inP and 0xFF) - (outP and 0xFF)
            }
        }
    }

    private fun expandInsideUniformSurface(bitmap: Bitmap, rect: ScreenRect, bg: Rgb): ScreenRect {
        val w = bitmap.width
        val h = bitmap.height
        // Allow generous interior expansion for vertical/compact uniform bubbles while keeping
        // wide horizontal cards, banners & web lines tight to their original footprint.
        val isCompactBubble = rect.width <= rect.height * 1.35f && rect.width <= w * 0.36f
        val maxX = if (isCompactBubble) {
            (rect.height * 0.55f).toInt().coerceIn(20, 125)
        } else {
            10
        }
        val maxTotalW = if (isCompactBubble) {
            min((w * 0.34f).toInt(), max((rect.height * 1.05f).toInt(), (rect.width * 2.4f).toInt()))
        } else {
            rect.width.toInt() + 20
        }
        val maxY = if (isCompactBubble) (rect.height * 0.12f).toInt().coerceIn(6, 20) else 6

        var left = rect.left.toInt().coerceIn(0, w - 1)
        var right = rect.right.toInt().coerceIn(left + 1, w - 1)
        var top = rect.top.toInt().coerceIn(0, h - 1)
        var bottom = rect.bottom.toInt().coerceIn(top + 1, h - 1)

        // Probe the middle 64% vertical band so oval/curved bubble tips never stop horizontal fill early
        val spanH = (bottom - top).coerceAtLeast(1)
        val probeTop = (top + (spanH * 0.18f).toInt()).coerceIn(top, bottom)
        val probeBot = (bottom - (spanH * 0.18f).toInt()).coerceIn(probeTop, bottom)

        var movedLeft = 0
        while (movedLeft < maxX &&
            (right - left) < maxTotalW &&
            left > 2 &&
            isLineUniform(bitmap, left - 2, probeTop, probeBot, vertical = true, bg)
        ) {
            left -= 2; movedLeft += 2
        }
        var movedRight = 0
        while (movedRight < maxX &&
            (right - left) < maxTotalW &&
            right < w - 3 &&
            isLineUniform(bitmap, right + 2, probeTop, probeBot, vertical = true, bg)
        ) {
            right += 2; movedRight += 2
        }

        // Leave a clean 4px inner margin so white fill never eats into black speech-bubble outlines
        if (isCompactBubble && movedLeft >= 6) left += 4
        if (isCompactBubble && movedRight >= 6) right -= 4

        val spanW = (right - left).coerceAtLeast(1)
        val probeLeft = (left + (spanW * 0.18f).toInt()).coerceIn(left, right)
        val probeRight = (right - (spanW * 0.18f).toInt()).coerceIn(probeLeft, right)

        var movedTop = 0
        while (movedTop < maxY && top > 2 && isLineUniform(bitmap, top - 2, probeLeft, probeRight, vertical = false, bg)) {
            top -= 2; movedTop += 2
        }
        var movedBot = 0
        while (movedBot < maxY && bottom < h - 3 && isLineUniform(bitmap, bottom + 2, probeLeft, probeRight, vertical = false, bg)) {
            bottom += 2; movedBot += 2
        }
        if (isCompactBubble && movedTop >= 4) top += 2
        if (isCompactBubble && movedBot >= 4) bottom -= 2

        return ScreenRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
    }

    private fun isLineUniform(bitmap: Bitmap, fixed: Int, start: Int, end: Int, vertical: Boolean, bg: Rgb): Boolean {
        val span = (end - start).coerceAtLeast(1)
        var hits = 0
        for (i in 1..7) {
            val pos = start + (span * i) / 8
            val c = if (vertical) {
                bitmap.getPixel(fixed.coerceIn(0, bitmap.width - 1), pos.coerceIn(0, bitmap.height - 1))
            } else {
                bitmap.getPixel(pos.coerceIn(0, bitmap.width - 1), fixed.coerceIn(0, bitmap.height - 1))
            }
            if (abs(Color.red(c) - bg.r) <= 26 && abs(Color.green(c) - bg.g) <= 26 && abs(Color.blue(c) - bg.b) <= 26) {
                hits++
            }
        }
        return hits >= 6
    }

    private fun sampleOuterRing(bitmap: Bitmap, rect: ScreenRect): List<Rgb> {
        val w = bitmap.width
        val h = bitmap.height
        val pad = 4
        val x1 = (rect.left.toInt() - pad).coerceIn(0, w - 1)
        val x2 = (rect.right.toInt() + pad).coerceIn(x1, w - 1)
        val y1 = (rect.top.toInt() - pad).coerceIn(0, h - 1)
        val y2 = (rect.bottom.toInt() + pad).coerceIn(y1, h - 1)

        val out = ArrayList<Rgb>(36)
        for (i in 0..8) {
            val t = i / 8f
            val sx = (x1 + (x2 - x1) * t).toInt().coerceIn(0, w - 1)
            val sy = (y1 + (y2 - y1) * t).toInt().coerceIn(0, h - 1)
            out.add(pixelToRgb(bitmap.getPixel(sx, y1)))
            out.add(pixelToRgb(bitmap.getPixel(sx, y2)))
            out.add(pixelToRgb(bitmap.getPixel(x1, sy)))
            out.add(pixelToRgb(bitmap.getPixel(x2, sy)))
        }
        return out
    }

    private fun sampleInteriorGrid(bitmap: Bitmap, rect: ScreenRect): List<Rgb> {
        val w = bitmap.width
        val h = bitmap.height
        val x1 = (rect.left + rect.width * 0.08f).toInt().coerceIn(0, w - 1)
        val x2 = (rect.right - rect.width * 0.08f).toInt().coerceIn(x1, w - 1)
        val y1 = (rect.top + rect.height * 0.08f).toInt().coerceIn(0, h - 1)
        val y2 = (rect.bottom - rect.height * 0.08f).toInt().coerceIn(y1, h - 1)

        val out = ArrayList<Rgb>(49)
        for (gx in 0..6) {
            val px = (x1 + (x2 - x1) * (gx / 6f)).toInt().coerceIn(0, w - 1)
            for (gy in 0..6) {
                val py = (y1 + (y2 - y1) * (gy / 6f)).toInt().coerceIn(0, h - 1)
                out.add(pixelToRgb(bitmap.getPixel(px, py)))
            }
        }
        return out
    }

    private fun snapCleanPaperRgb(samples: List<Rgb>): Rgb {
        val dominant = findDominantColor(samples)
        return if (dominant.r >= 244 && dominant.g >= 244 && dominant.b >= 244) {
            Rgb(255, 255, 255)
        } else {
            dominant
        }
    }

    private fun findDominantColor(samples: List<Rgb>): Rgb {
        if (samples.isEmpty()) return Rgb(255, 255, 255)
        val buckets = HashMap<Int, MutableList<Rgb>>()
        for (px in samples) {
            val key = ((px.r / 16) shl 8) or ((px.g / 16) shl 4) or (px.b / 16)
            buckets.getOrPut(key) { ArrayList() }.add(px)
        }
        val winner = buckets.values.maxByOrNull { it.size } ?: samples
        return Rgb(
            r = winner.sumOf { it.r } / winner.size,
            g = winner.sumOf { it.g } / winner.size,
            b = winner.sumOf { it.b } / winner.size
        )
    }

    private fun pixelToRgb(c: Int): Rgb = Rgb(Color.red(c), Color.green(c), Color.blue(c))
}
