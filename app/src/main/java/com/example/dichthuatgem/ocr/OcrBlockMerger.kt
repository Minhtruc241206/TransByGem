package com.example.dichthuatgem.ocr

import com.example.dichthuatgem.overlay.PixelRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class RawOcrBlock(
    val rect: PixelRect,
    val text: String,
    val rotationDeg: Float = 0f,
    val isVertical: Boolean = false
)

data class IndexedOcrBlock(
    val id: Int,
    val rect: PixelRect,
    val text: String,
    val rotationDeg: Float = 0f,
    val isVertical: Boolean = false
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
                    block.rect.width >= 5f &&
                    block.rect.height >= 5f &&
                    hasMeaningfulContent(block.text)
            }
            .toMutableList()

        if (cleaned.isEmpty()) return emptyList()

        // Iteratively merge:
        // 1) Spaced vertical Japanese/Chinese characters along a narrow vertical strip (e.g. cover spine)
        // 2) Adjacent vertical manga columns inside the same speech bubble
        // 3) Tight uniform horizontal lines inside the same paragraph
        var mergedAny = true
        while (mergedAny) {
            mergedAny = false
            outer@ for (i in cleaned.indices) {
                for (j in i + 1 until cleaned.size) {
                    val a = cleaned[i]
                    val b = cleaned[j]
                    val mode = classifyMergeMode(a, b, imageWidth)
                    if (mode != MergeMode.NONE) {
                        cleaned[i] = combineBlocks(a, b, mode)
                        cleaned.removeAt(j)
                        mergedAny = true
                        break@outer
                    }
                }
            }
        }

        val bandHeight = (imageHeight * 0.08f).coerceAtLeast(60f)
        val sorted = cleaned.sortedWith(
            compareBy<RawOcrBlock> { (it.rect.top / bandHeight).toInt() }
                .thenBy { it.rect.left }
        )

        return sorted.mapIndexed { index, block ->
            val inferredVertical = block.isVertical ||
                (block.rect.height > block.rect.width * 2.2f &&
                    containsCjk(block.text) &&
                    block.text.length >= 2 &&
                    !block.text.contains(' '))

            IndexedOcrBlock(
                id = index + 1,
                rect = block.rect,
                text = block.text,
                rotationDeg = if (inferredVertical) 0f else block.rotationDeg,
                isVertical = inferredVertical
            )
        }
    }

    private enum class MergeMode {
        NONE,
        VERTICAL_STRIP_CHAIN,
        VERTICAL_BUBBLE_COLUMNS,
        HORIZONTAL_PARAGRAPH
    }

    private fun classifyMergeMode(
        a: RawOcrBlock,
        b: RawOcrBlock,
        imageWidth: Int
    ): MergeMode {
        if (abs(a.rotationDeg - b.rotationDeg) > 10f) return MergeMode.NONE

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
        val minH = min(a.rect.height, b.rect.height).coerceAtLeast(1f)
        val minW = min(a.rect.width, b.rect.width).coerceAtLeast(1f)

        // Case 1: Spaced vertical CJK characters stacked top-to-bottom in a single narrow vertical strip
        // (e.g. "君" / "が" / "知" / "ら" / "な" / "い" / "物" / "語" on cover left edge)
        val avgW = (a.rect.width + b.rect.width) / 2f
        val centerA = (a.rect.left + a.rect.right) / 2f
        val centerB = (b.rect.left + b.rect.right) / 2f
        val bothCjkNarrow = (containsCjk(a.text) || containsCjk(b.text)) &&
            a.rect.width <= max(76f, imageWidth * 0.08f) &&
            b.rect.width <= max(76f, imageWidth * 0.08f) &&
            a.rect.height >= a.rect.width * 0.75f &&
            b.rect.height >= b.rect.width * 0.75f

        if (bothCjkNarrow &&
            abs(centerA - centerB) <= max(16f, avgW * 0.55f) &&
            gapY <= max(46f, avgW * 1.65f)
        ) {
            return MergeMode.VERTICAL_STRIP_CHAIN
        }

        // Case 2: Adjacent vertical columns side-by-side inside the same Japanese/Chinese speech bubble
        val verticalOverlapRatio = overlapY / minH
        val isVerticalColumnPair =
            (a.rect.height > a.rect.width * 1.1f && b.rect.height > b.rect.width * 1.1f) &&
                verticalOverlapRatio >= 0.45f &&
                gapX <= max(24f, minW * 0.75f) &&
                unionW <= imageWidth * 0.42f

        if (isVerticalColumnPair) return MergeMode.VERTICAL_BUBBLE_COLUMNS

        // Case 3: Adjacent horizontal lines ONLY inside the exact same uniform paragraph/bubble
        // (same font height, very tight line gap, never merging across distinct cards/dates/titles!)
        val maxH = max(a.rect.height, b.rect.height).coerceAtLeast(1f)
        val heightRatio = maxH / minH
        val horizontalOverlapRatio = overlapX / minW
        val leftDiff = abs(a.rect.left - b.rect.left)

        val isHorizontalLinePair =
            !a.isVertical && !b.isVertical &&
                heightRatio <= 1.25f &&
                horizontalOverlapRatio >= 0.60f &&
                leftDiff <= max(24f, minH * 0.8f) &&
                gapY <= minH * 0.25f &&
                unionH <= minH * 3.4f

        return if (isHorizontalLinePair) MergeMode.HORIZONTAL_PARAGRAPH else MergeMode.NONE
    }

    private fun combineBlocks(a: RawOcrBlock, b: RawOcrBlock, mode: MergeMode): RawOcrBlock {
        val unionRect = PixelRect(
            left = min(a.rect.left, b.rect.left),
            top = min(a.rect.top, b.rect.top),
            right = max(a.rect.right, b.rect.right),
            bottom = max(a.rect.bottom, b.rect.bottom)
        )
        val avgAngle = (a.rotationDeg + b.rotationDeg) / 2f

        return when (mode) {
            MergeMode.VERTICAL_STRIP_CHAIN -> {
                val (top, bottom) = if (a.rect.top <= b.rect.top) a to b else b to a
                RawOcrBlock(
                    rect = unionRect,
                    text = "${top.text}${bottom.text}",
                    rotationDeg = 0f,
                    isVertical = true
                )
            }
            MergeMode.VERTICAL_BUBBLE_COLUMNS -> {
                val looksCjk = containsCjk(a.text) || containsCjk(b.text)
                val (first, second) = if (looksCjk) {
                    if (a.rect.left >= b.rect.left) a to b else b to a
                } else {
                    if (a.rect.left <= b.rect.left) a to b else b to a
                }
                val combined = if (looksCjk) "${first.text}${second.text}" else "${first.text} ${second.text}"
                RawOcrBlock(
                    rect = unionRect,
                    text = combined,
                    rotationDeg = avgAngle,
                    isVertical = false
                )
            }
            MergeMode.HORIZONTAL_PARAGRAPH, MergeMode.NONE -> {
                val (top, bottom) = if (a.rect.top <= b.rect.top) a to b else b to a
                RawOcrBlock(
                    rect = unionRect,
                    text = "${top.text}\n${bottom.text}",
                    rotationDeg = avgAngle,
                    isVertical = false
                )
            }
        }
    }

    private fun hasMeaningfulContent(text: String): Boolean {
        return text.any { ch ->
            ch.isLetterOrDigit() || ch == '!' || ch == '?' || ch == '！' || ch == '？' || ch == '…'
        }
    }

    private fun containsCjk(text: String): Boolean {
        return text.any { ch ->
            val code = ch.code
            code in 0x3040..0x30FF ||
                code in 0x4E00..0x9FFF ||
                code in 0xAC00..0xD7AF
        }
    }
}
