package com.example.dichthuatgem.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object LayoutPlacementEngine {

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
        gapPx: Float = 2f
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
                    isUniformBubble = item.backgroundKind == BackgroundKind.UNIFORM_SURFACE
                )
            )
        }
    }

    fun computeAutoFitFontPx(
        text: String,
        widthPx: Float,
        heightPx: Float,
        isUniformBubble: Boolean
    ): Float {
        val padW = if (isUniformBubble) 0.93f else 0.96f
        val padH = if (isUniformBubble) 0.93f else 0.95f
        val usableW = (widthPx * padW).coerceAtLeast(24f)
        val usableH = (heightPx * padH).coerceAtLeast(18f)

        val minFont = 12f
        val maxFont = minOf(78f, usableH * 0.86f).coerceAtLeast(minFont)

        var low = minFont
        var high = maxFont
        var best = minFont

        repeat(15) {
            val mid = (low + high) * 0.5f
            if (fitsUnbroken(text, mid, usableW, usableH)) {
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
        usableH: Float
    ): Boolean {
        val charW = fontPx * 0.52f
        val maxChars = (usableW / charW).toInt().coerceAtLeast(1)
        val lineH = fontPx * 1.15f

        var lines = 0
        for (paragraph in text.split('\n')) {
            val words = paragraph.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                lines += 1
                continue
            }
            var cur = 0
            var paraLines = 1
            for (word in words) {
                if (word.length > maxChars) {
                    if (word.length <= 14 || maxChars < 5) return false
                    val wrapped = (word.length + maxChars - 1) / maxChars
                    paraLines += wrapped - 1
                    cur = word.length % maxChars
                } else if (cur == 0) {
                    cur = word.length
                } else if (cur + 1 + word.length <= maxChars) {
                    cur += 1 + word.length
                } else {
                    paraLines++
                    cur = word.length
                }
            }
            lines += paraLines
        }

        return (lines * lineH) <= usableH
    }
}
