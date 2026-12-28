package com.example.dichthuatgem.engine

import android.graphics.Typeface
import android.text.TextPaint
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

fun interface TextMeasurer {
    fun measureWordWidth(word: String, fontSizePx: Float, bold: Boolean): Float
}

object LayoutPlacementEngine {

    /**
     * Pure-Kotlin calibrated Vietnamese glyph width estimator (used as safe fallback & in JVM unit tests).
     * Intentionally conservative for wide Vietnamese letters (m, w, M, W, Đ, Ơ, Ư, uppercase) so real
     * Compose rendering never splits a word mid-letter.
     */
    val DefaultTextMeasurer: TextMeasurer = TextMeasurer { word, fontSizePx, bold ->
        var units = 0f
        for (ch in word) {
            units += when {
                ch == ' ' -> 0.28f
                ch in "ilI1.,!|':;tfjr" -> 0.36f
                ch in "mwMW@#%" -> 0.82f
                ch.isUpperCase() -> 0.70f
                else -> 0.60f
            }
        }
        val weightFactor = if (bold) 1.07f else 1.03f
        units * fontSizePx * weightFactor
    }

    private val threadPaint = ThreadLocal.withInitial {
        TextPaint().apply { isAntiAlias = true }
    }

    /**
     * Exact Android TextPaint measurer with a 6% safety buffer for Compose SemiBold/Bold kerning.
     */
    val AndroidTextMeasurer: TextMeasurer = TextMeasurer { word, fontSizePx, bold ->
        val paint = threadPaint.get() ?: TextPaint().apply { isAntiAlias = true }
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.textSize = fontSizePx
        paint.measureText(word) * 1.06f
    }

    /**
     * Always keeps Vietnamese upright (never rotated 90° sideways so user never tilts the phone),
     * preserving only gentle natural slant (-26°..+26°) on tilted cover/anime typography.
     */
    fun sanitizeRotationDeg(rawDeg: Float): Float {
        if (abs(rawDeg) > 45f) return 0f
        val clamped = rawDeg.coerceIn(-26f, 26f)
        return if (abs(clamped) < 2f) 0f else clamped
    }

    fun mapNormalizedRegionToScreen(
        region: ExtraVisionRegion,
        screenWidth: Int,
        screenHeight: Int,
        cropRect: ScreenRect? = null
    ): ScreenRect {
        val baseLeft = cropRect?.left ?: 0f
        val baseTop = cropRect?.top ?: 0f
        val baseW = cropRect?.width ?: screenWidth.toFloat()
        val baseH = cropRect?.height ?: screenHeight.toFloat()

        val pad = 3f
        var left = baseLeft + (region.xmin / 1000f) * baseW - pad
        var top = baseTop + (region.ymin / 1000f) * baseH - pad
        var right = baseLeft + (region.xmax / 1000f) * baseW + pad
        var bottom = baseTop + (region.ymax / 1000f) * baseH + pad

        val minH = 28f
        if (bottom - top < minH) {
            val extra = (minH - (bottom - top)) * 0.5f
            top -= extra
            bottom += extra
        }

        return ScreenRect(
            left = left.coerceIn(0f, (screenWidth - 20f).coerceAtLeast(0f)),
            top = top.coerceIn(0f, (screenHeight - 20f).coerceAtLeast(0f)),
            right = right.coerceIn(20f, screenWidth.toFloat().coerceAtLeast(20f)),
            bottom = bottom.coerceIn(20f, screenHeight.toFloat().coerceAtLeast(20f))
        )
    }

    fun resolveCollisions(
        items: List<RenderedTranslation>,
        screenWidth: Int,
        screenHeight: Int,
        gapPx: Float = 2f,
        measurer: TextMeasurer = DefaultTextMeasurer
    ): List<RenderedTranslation> {
        if (items.size <= 1) return items
        val rects = items.map { it.rect }.toMutableList()

        repeat(4) {
            for (i in rects.indices) {
                for (j in i + 1 until rects.size) {
                    if (abs(items[i].rotationDeg) > 4f || abs(items[j].rotationDeg) > 4f) continue
                    val a = rects[i]
                    val b = rects[j]
                    val overlapX = min(a.right, b.right) - max(a.left, b.left)
                    val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)

                    if (overlapX > 0f && overlapY > 0f) {
                        if (overlapX < overlapY) {
                            val shift = (overlapX + gapPx) * 0.5f
                            if (a.left <= b.left) {
                                rects[i] = a.copy(right = max(a.left + 24f, a.right - shift))
                                rects[j] = b.copy(left = min(b.right - 24f, b.left + shift))
                            } else {
                                rects[j] = b.copy(right = max(b.left + 24f, b.right - shift))
                                rects[i] = a.copy(left = min(a.right - 24f, a.left + shift))
                            }
                        } else {
                            val shift = (overlapY + gapPx) * 0.5f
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

        val maxW = screenWidth.toFloat().coerceAtLeast(24f)
        val maxH = screenHeight.toFloat().coerceAtLeast(24f)

        return items.mapIndexed { idx, item ->
            val r = rects[idx]
            val clamped = ScreenRect(
                left = r.left.coerceIn(0f, maxW - 20f),
                top = r.top.coerceIn(0f, maxH - 20f),
                right = r.right.coerceIn(20f, maxW),
                bottom = r.bottom.coerceIn(20f, maxH)
            )
            item.copy(
                rect = clamped,
                fontSizePx = computeAutoFitFontPx(
                    text = item.translated,
                    widthPx = clamped.width,
                    heightPx = clamped.height,
                    isUniformBubble = item.backgroundKind == BackgroundKind.UNIFORM_SURFACE,
                    measurer = measurer
                )
            )
        }
    }

    fun computeAutoFitFontPx(
        text: String,
        widthPx: Float,
        heightPx: Float,
        isUniformBubble: Boolean,
        measurer: TextMeasurer = DefaultTextMeasurer
    ): Float {
        val padW = if (isUniformBubble) 0.92f else 0.95f
        val padH = if (isUniformBubble) 0.93f else 0.95f
        val usableW = (widthPx * padW - 3f).coerceAtLeast(widthPx * 0.82f).coerceAtLeast(14f)
        val usableH = (heightPx * padH).coerceAtLeast(14f)
        val bold = !isUniformBubble

        val minFont = 7.5f
        val maxFont = minOf(78f, usableH * 0.86f).coerceAtLeast(minFont)

        var low = minFont
        var high = maxFont
        var best = minFont

        repeat(16) {
            val mid = (low + high) * 0.5f
            if (fitsUnbroken(text, mid, usableW, usableH, bold, measurer)) {
                best = mid
                low = mid
            } else {
                high = mid
            }
        }
        return best
    }

    private fun fitsUnbroken(
        text: String,
        fontPx: Float,
        usableW: Float,
        usableH: Float,
        bold: Boolean,
        measurer: TextMeasurer
    ): Boolean {
        val lineH = fontPx * 1.15f
        val spaceW = measurer.measureWordWidth(" ", fontPx, bold).coerceAtLeast(fontPx * 0.25f)

        var lines = 0
        for (paragraph in text.split('\n')) {
            val words = paragraph.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                lines += 1
                continue
            }
            var curW = 0f
            var paraLines = 1
            for (word in words) {
                val wordW = measurer.measureWordWidth(word, fontPx, bold)
                if (wordW > usableW) {
                    // Never split normal words mid-letter; only allow breaking ultra-long unbroken tokens/URLs
                    if (word.length <= 16 || usableW < fontPx * 3.5f) return false
                    val wrapped = ceil((wordW / usableW).toDouble()).toInt().coerceAtLeast(2)
                    paraLines += if (curW > 0f) wrapped else wrapped - 1
                    curW = wordW - (wrapped - 1) * usableW
                } else if (curW == 0f) {
                    curW = wordW
                } else if (curW + spaceW + wordW <= usableW) {
                    curW += spaceW + wordW
                } else {
                    paraLines++
                    curW = wordW
                }
            }
            lines += paraLines
        }

        return (lines * lineH) <= usableH
    }
}
