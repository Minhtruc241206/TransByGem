package com.example.dichthuatgem.overlay

import android.graphics.Bitmap
import com.example.dichthuatgem.gemini.TranslatedRegion
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class PixelRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(1f)
    val height: Float get() = (bottom - top).coerceAtLeast(1f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

data class OverlayBox(
    val rect: PixelRect,
    val isBubble: Boolean,
    val original: String,
    val translated: String,
    val fontSizePx: Float,
    val backgroundArgb: Int = 0xFFFFFFFF.toInt(),
    val textArgb: Int = 0xFF111318.toInt(),
    val rotationDeg: Float = 0f,
    val isVertical: Boolean = false,
    val blurPatch: Bitmap? = null,
    val strokeArgb: Int? = null
)

object BubbleLayoutCalculator {

    fun mapRegionToScreen(
        region: TranslatedRegion,
        screenWidth: Int,
        screenHeight: Int,
        cropRect: PixelRect? = null
    ): OverlayBox {
        val baseLeft = cropRect?.left ?: 0f
        val baseTop = cropRect?.top ?: 0f
        val baseW = cropRect?.width ?: screenWidth.toFloat()
        val baseH = cropRect?.height ?: screenHeight.toFloat()

        val bleedPx = 3f
        var left = baseLeft + (region.xmin / 1000f) * baseW - bleedPx
        var top = baseTop + (region.ymin / 1000f) * baseH - bleedPx
        var right = baseLeft + (region.xmax / 1000f) * baseW + bleedPx
        var bottom = baseTop + (region.ymax / 1000f) * baseH + bleedPx

        val minHeightPx = 28f
        if (bottom - top < minHeightPx) {
            val extra = (minHeightPx - (bottom - top)) / 2f
            top -= extra
            bottom += extra
        }

        val clamped = PixelRect(
            left = left.coerceIn(0f, screenWidth.toFloat() - 20f),
            top = top.coerceIn(0f, screenHeight.toFloat() - 20f),
            right = right.coerceIn(20f, screenWidth.toFloat()),
            bottom = bottom.coerceIn(20f, screenHeight.toFloat())
        )

        // Always render Vietnamese upright (never rotated 90° sideways so user never has to tilt phone!).
        // Keep only gentle tilt (-28°..+28°) for slightly slanted cover titles.
        val uprightRotation = region.rotationDeg.coerceIn(-28f, 28f).let {
            if (kotlin.math.abs(it) < 2f) 0f else it
        }

        val fontPx = calculateOptimalFontSizePx(
            text = region.translated,
            boxWidthPx = clamped.width,
            boxHeightPx = clamped.height,
            isBubble = region.isBubble
        )

        return OverlayBox(
            rect = clamped,
            isBubble = region.isBubble,
            original = region.original,
            translated = region.translated,
            fontSizePx = fontPx,
            rotationDeg = uprightRotation,
            isVertical = false
        )
    }

    fun resolveOverlaps(boxes: List<OverlayBox>, gapPx: Float = 2f): List<OverlayBox> {
        if (boxes.size <= 1) return boxes
        val rects = boxes.map { it.rect }.toMutableList()

        repeat(4) {
            for (i in rects.indices) {
                for (j in i + 1 until rects.size) {
                    // Skip axis-aligned shrinking for rotated artistic titles so tilted boxes stay full size
                    if (abs(boxes[i].rotationDeg) > 4f && !boxes[i].isVertical) continue
                    if (abs(boxes[j].rotationDeg) > 4f && !boxes[j].isVertical) continue

                    val a = rects[i]
                    val b = rects[j]
                    val overlapX = min(a.right, b.right) - max(a.left, b.left)
                    val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)

                    if (overlapX > 0f && overlapY > 0f) {
                        if (overlapX < overlapY) {
                            val shift = (overlapX + gapPx) / 2f
                            if (a.left <= b.left) {
                                rects[i] = a.copy(right = max(a.left + 24f, a.right - shift))
                                rects[j] = b.copy(left = min(b.right - 24f, b.left + shift))
                            } else {
                                rects[j] = b.copy(right = max(b.left + 24f, b.right - shift))
                                rects[i] = a.copy(left = min(a.right - 24f, a.left + shift))
                            }
                        } else {
                            val shift = (overlapY + gapPx) / 2f
                            if (a.top <= b.top) {
                                rects[i] = a.copy(bottom = max(a.top + 22f, a.bottom - shift))
                                rects[j] = b.copy(top = min(b.bottom - 22f, b.top + shift))
                            } else {
                                rects[j] = b.copy(bottom = max(b.top + 22f, b.bottom - shift))
                                rects[i] = a.copy(top = min(a.bottom - 22f, a.top + shift))
                            }
                        }
                    }
                }
            }
        }

        return boxes.mapIndexed { idx, box ->
            val r = rects[idx]
            val layoutW = if (box.isVertical) r.height else r.width
            val layoutH = if (box.isVertical) r.width else r.height
            box.copy(
                rect = r,
                fontSizePx = calculateOptimalFontSizePx(
                    text = box.translated,
                    boxWidthPx = layoutW,
                    boxHeightPx = layoutH,
                    isBubble = box.isBubble
                )
            )
        }
    }

    fun calculateOptimalFontSizePx(
        text: String,
        boxWidthPx: Float,
        boxHeightPx: Float,
        isBubble: Boolean
    ): Float {
        val padRatioW = if (isBubble) 0.94f else 0.97f
        val padRatioH = if (isBubble) 0.94f else 0.96f
        val usableW = (boxWidthPx * padRatioW).coerceAtLeast(24f)
        val usableH = (boxHeightPx * padRatioH).coerceAtLeast(18f)

        val minFont = 12f
        val maxFont = minOf(84f, usableH * 0.88f).coerceAtLeast(minFont)

        var low = minFont
        var high = maxFont
        var best = minFont

        repeat(15) {
            val mid = (low + high) / 2f
            if (fitsInBox(text, mid, usableW, usableH)) {
                best = mid
                low = mid
            } else {
                high = mid
            }
        }
        return best
    }

    /**
     * Detects whether the background behind text is complex multi-color artwork/illustration
     * (requiring Google-style feathered Gaussian blur inpainting) versus a uniform comic bubble/card.
     */
    fun isComplexIllustrationBackground(samples: List<Triple<Int, Int, Int>>): Boolean {
        if (samples.size < 9) return false
        val buckets = HashMap<Int, Int>()
        for ((r, g, b) in samples) {
            val key = ((r / 24) shl 8) or ((g / 24) shl 4) or (b / 24)
            buckets[key] = (buckets[key] ?: 0) + 1
        }
        val sortedCounts = buckets.values.sortedDescending()
        val topOne = sortedCounts.getOrElse(0) { 0 }
        val topTwo = topOne + sortedCounts.getOrElse(1) { 0 }

        // A uniform bubble/card consists almost entirely of 1 background color + 1 ink color (>= 78% combined).
        // Complex illustration artwork (ribbons, hair, sky, gradients) scatters across >= 3-4 color clusters.
        return topOne.toFloat() / samples.size < 0.56f &&
            topTwo.toFloat() / samples.size < 0.76f
    }

    fun pickSeamlessBackgroundRgb(samples: List<Triple<Int, Int, Int>>): Triple<Int, Int, Int> {
        if (samples.isEmpty()) return Triple(255, 255, 255)

        val whitePixels = samples.filter { (r, g, b) ->
            val maxC = maxOf(r, g, b)
            val minC = minOf(r, g, b)
            minC >= 228 && (maxC - minC) <= 22
        }
        if (whitePixels.size * 100 >= samples.size * 30) {
            val avgR = whitePixels.sumOf { it.first } / whitePixels.size
            val avgG = whitePixels.sumOf { it.second } / whitePixels.size
            val avgB = whitePixels.sumOf { it.third } / whitePixels.size
            return if (avgR >= 245 && avgG >= 245 && avgB >= 245) {
                Triple(255, 255, 255)
            } else {
                Triple(avgR, avgG, avgB)
            }
        }

        val buckets = HashMap<Int, MutableList<Triple<Int, Int, Int>>>()
        for (px in samples) {
            val key = ((px.first / 16) shl 8) or ((px.second / 16) shl 4) or (px.third / 16)
            buckets.getOrPut(key) { ArrayList() }.add(px)
        }
        val dominant = buckets.values.maxByOrNull { it.size } ?: samples
        val r = dominant.sumOf { it.first } / dominant.size
        val g = dominant.sumOf { it.second } / dominant.size
        val b = dominant.sumOf { it.third } / dominant.size
        return Triple(r, g, b)
    }

    fun pickOriginalInkRgb(
        samples: List<Triple<Int, Int, Int>>,
        bgRgb: Triple<Int, Int, Int>
    ): Triple<Int, Int, Int> {
        val bgLum = 0.299 * bgRgb.first + 0.587 * bgRgb.second + 0.114 * bgRgb.third
        val fallback = if (bgLum > 140.0) Triple(17, 19, 24) else Triple(248, 250, 252)
        if (samples.isEmpty()) return fallback

        val scored = samples.map { px ->
            val dist = abs(px.first - bgRgb.first) +
                abs(px.second - bgRgb.second) +
                abs(px.third - bgRgb.third)
            px to dist
        }.filter { it.second >= 95 }
            .sortedByDescending { it.second }

        if (scored.size < 3) return fallback

        val topCount = (scored.size * 0.45f).toInt().coerceAtLeast(3)
        val topInk = scored.take(topCount)
        val r = topInk.sumOf { it.first.first } / topInk.size
        val g = topInk.sumOf { it.first.second } / topInk.size
        val b = topInk.sumOf { it.first.third } / topInk.size

        val inkLum = 0.299 * r + 0.587 * g + 0.114 * b
        return if (abs(inkLum - bgLum) >= 55.0) {
            Triple(r, g, b)
        } else if (bgLum > 140.0) {
            Triple((r * 0.65f).toInt(), (g * 0.65f).toInt(), (b * 0.65f).toInt())
        } else {
            fallback
        }
    }

    private fun fitsInBox(
        text: String,
        fontSizePx: Float,
        usableWidthPx: Float,
        usableHeightPx: Float
    ): Boolean {
        val avgCharWidth = fontSizePx * 0.52f
        val maxCharsPerLine = (usableWidthPx / avgCharWidth).toInt().coerceAtLeast(1)
        val lineHeight = fontSizePx * 1.15f

        var totalLines = 0
        for (paragraph in text.split('\n')) {
            val words = paragraph.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                totalLines += 1
                continue
            }
            var currentLineChars = 0
            var linesInParagraph = 1
            for (word in words) {
                if (word.length > maxCharsPerLine) {
                    if (word.length <= 14 || maxCharsPerLine < 5) return false
                    val wrappedWordLines = (word.length + maxCharsPerLine - 1) / maxCharsPerLine
                    linesInParagraph += wrappedWordLines - 1
                    currentLineChars = word.length % maxCharsPerLine
                } else if (currentLineChars == 0) {
                    currentLineChars = word.length
                } else if (currentLineChars + 1 + word.length <= maxCharsPerLine) {
                    currentLineChars += 1 + word.length
                } else {
                    linesInParagraph++
                    currentLineChars = word.length
                }
            }
            totalLines += linesInParagraph
        }

        return (totalLines * lineHeight) <= usableHeightPx
    }
}
