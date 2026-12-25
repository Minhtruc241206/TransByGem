package com.example.dichthuatgem.ocr

import com.example.dichthuatgem.overlay.PixelRect
import kotlin.math.max
import kotlin.math.min

data class RawOcrBlock(
    val rect: PixelRect,
    val text: String
)

data class IndexedOcrBlock(
    val id: Int,
    val rect: PixelRect,
    val text: String
)

object OcrBlockMerger {

    fun mergeAndIndex(
        rawBlocks: List<RawOcrBlock>,
        imageWidth: Int,
        imageHeight: Int
    ): List<IndexedOcrBlock> {
        val cleaned = rawBlocks
            .map { it.copy(text = it.text.trim()) }
            .filter { block ->
                block.text.isNotBlank() &&
                    block.rect.width >= 6f &&
                    block.rect.height >= 6f &&
                    hasMeaningfulContent(block.text)
            }
            .toMutableList()

        if (cleaned.isEmpty()) return emptyList()

        // Iteratively merge adjacent vertical manga columns or multi-line horizontal lines in the same bubble
        var mergedAny = true
        while (mergedAny) {
            mergedAny = false
            outer@ for (i in cleaned.indices) {
                for (j in i + 1 until cleaned.size) {
                    val a = cleaned[i]
                    val b = cleaned[j]
                    if (shouldMerge(a, b, imageWidth, imageHeight)) {
                        cleaned[i] = combineBlocks(a, b)
                        cleaned.removeAt(j)
                        mergedAny = true
                        break@outer
                    }
                }
            }
        }

        // Sort top-to-bottom in visual bands for coherent Gemini reading context
        val bandHeight = (imageHeight * 0.08f).coerceAtLeast(60f)
        val sorted = cleaned.sortedWith(
            compareBy<RawOcrBlock> { (it.rect.top / bandHeight).toInt() }
                .thenBy { it.rect.left }
        )

        return sorted.mapIndexed { index, block ->
            IndexedOcrBlock(
                id = index + 1,
                rect = block.rect,
                text = block.text
            )
        }
    }

    private fun shouldMerge(
        a: RawOcrBlock,
        b: RawOcrBlock,
        imageWidth: Int,
        imageHeight: Int
    ): Boolean {
        val unionLeft = min(a.rect.left, b.rect.left)
        val unionTop = min(a.rect.top, b.rect.top)
        val unionRight = max(a.rect.right, b.rect.right)
        val unionBottom = max(a.rect.bottom, b.rect.bottom)
        val unionW = unionRight - unionLeft
        val unionH = unionBottom - unionTop

        val overlapX = min(a.rect.right, b.rect.right) - max(a.rect.left, b.rect.left)
        val overlapY = min(a.rect.bottom, b.rect.bottom) - max(a.rect.top, b.rect.top)
        val gapX = max(0f, -overlapX)
        val gapY = max(0f, -overlapY)

        // Case 1: Adjacent vertical columns inside the same Japanese/Chinese manga speech bubble
        val minH = min(a.rect.height, b.rect.height).coerceAtLeast(1f)
        val verticalOverlapRatio = overlapY / minH
        val isVerticalColumnPair =
            (a.rect.height > a.rect.width * 1.1f && b.rect.height > b.rect.width * 1.1f) &&
                verticalOverlapRatio >= 0.45f &&
                gapX <= max(24f, min(a.rect.width, b.rect.width) * 0.75f) &&
                unionW <= imageWidth * 0.42f

        if (isVerticalColumnPair) return true

        // Case 2: Adjacent horizontal lines inside the same English/Latin paragraph or bubble
        val minW = min(a.rect.width, b.rect.width).coerceAtLeast(1f)
        val horizontalOverlapRatio = overlapX / minW
        val isHorizontalLinePair =
            horizontalOverlapRatio >= 0.50f &&
                gapY <= max(18f, minH * 0.55f) &&
                unionH <= imageHeight * 0.32f

        return isHorizontalLinePair
    }

    private fun combineBlocks(a: RawOcrBlock, b: RawOcrBlock): RawOcrBlock {
        val unionRect = PixelRect(
            left = min(a.rect.left, b.rect.left),
            top = min(a.rect.top, b.rect.top),
            right = max(a.rect.right, b.rect.right),
            bottom = max(a.rect.bottom, b.rect.bottom)
        )

        val overlapY = min(a.rect.bottom, b.rect.bottom) - max(a.rect.top, b.rect.top)
        val minH = min(a.rect.height, b.rect.height).coerceAtLeast(1f)
        val sideBySide = overlapY / minH >= 0.45f

        val combinedText = if (sideBySide) {
            // Vertical Japanese/Chinese manga reads right-to-left across columns
            val looksCjk = containsCjk(a.text) || containsCjk(b.text)
            val (first, second) = if (looksCjk) {
                if (a.rect.left >= b.rect.left) a to b else b to a
            } else {
                if (a.rect.left <= b.rect.left) a to b else b to a
            }
            if (looksCjk) "${first.text}${second.text}" else "${first.text} ${second.text}"
        } else {
            val (top, bottom) = if (a.rect.top <= b.rect.top) a to b else b to a
            "${top.text}\n${bottom.text}"
        }

        return RawOcrBlock(rect = unionRect, text = combinedText)
    }

    private fun hasMeaningfulContent(text: String): Boolean {
        return text.any { ch ->
            ch.isLetterOrDigit() || ch == '!' || ch == '?' || ch == '！' || ch == '？' || ch == '…'
        }
    }

    private fun containsCjk(text: String): Boolean {
        return text.any { ch ->
            val code = ch.code
            code in 0x3040..0x30FF || // Hiragana & Katakana
                code in 0x4E00..0x9FFF || // CJK Unified Ideographs
                code in 0xAC00..0xD7AF    // Hangul
        }
    }
}
