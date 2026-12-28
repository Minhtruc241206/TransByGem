package com.example.dichthuatgem.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object TextGroupingEngine {

    private val STATUS_BAR_NOISE_REGEX = Regex(
        """^(\d{1,2}:\d{2}|\d{1,3}%?|[2345]G|LTE|Wi-?Fi|VoLTE|HD)$""",
        RegexOption.IGNORE_CASE
    )

    fun groupAndIndex(
        rawLines: List<RawDetectedLine>,
        imageWidth: Int,
        imageHeight: Int
    ): List<DetectedTextBlock> {
        val statusBarLimitY = imageHeight * 0.048f

        val cleaned = rawLines
            .map { it.copy(text = it.text.trim()) }
            .filter { line ->
                line.text.isNotBlank() &&
                    line.rect.width >= 5f &&
                    line.rect.height >= 5f &&
                    hasMeaningfulContent(line.text) &&
                    !(line.rect.bottom <= statusBarLimitY && isStatusBarNoise(line.text))
            }
            .toMutableList()

        if (cleaned.isEmpty()) return emptyList()

        var mergedAny = true
        while (mergedAny) {
            mergedAny = false
            outer@ for (i in cleaned.indices) {
                for (j in i + 1 until cleaned.size) {
                    val a = cleaned[i]
                    val b = cleaned[j]
                    val mode = classifyMerge(a, b, imageWidth)
                    if (mode != MergeMode.NONE) {
                        cleaned[i] = combine(a, b, mode)
                        cleaned.removeAt(j)
                        mergedAny = true
                        break@outer
                    }
                }
            }
        }

        val bandH = (imageHeight * 0.08f).coerceAtLeast(60f)
        val sorted = cleaned.sortedWith(
            compareBy<RawDetectedLine> { (it.rect.top / bandH).toInt() }
                .thenBy { it.rect.left }
        )

        return sorted.mapIndexed { idx, line ->
            DetectedTextBlock(
                id = idx + 1,
                rect = line.rect,
                text = line.text,
                rotationDeg = LayoutPlacementEngine.sanitizeRotationDeg(line.rotationDeg)
            )
        }
    }

    private enum class MergeMode {
        NONE,
        VERTICAL_STRIP_CHAIN,
        VERTICAL_BUBBLE_COLUMNS,
        HORIZONTAL_PARAGRAPH
    }

    private fun classifyMerge(
        a: RawDetectedLine,
        b: RawDetectedLine,
        imageWidth: Int
    ): MergeMode {
        if (abs(a.rotationDeg - b.rotationDeg) > 10f) return MergeMode.NONE

        val unionW = max(a.rect.right, b.rect.right) - min(a.rect.left, b.rect.left)
        val unionH = max(a.rect.bottom, b.rect.bottom) - min(a.rect.top, b.rect.top)
        val overlapX = min(a.rect.right, b.rect.right) - max(a.rect.left, b.rect.left)
        val overlapY = min(a.rect.bottom, b.rect.bottom) - max(a.rect.top, b.rect.top)
        val gapX = max(0f, -overlapX)
        val gapY = max(0f, -overlapY)
        val minH = min(a.rect.height, b.rect.height).coerceAtLeast(1f)
        val minW = min(a.rect.width, b.rect.width).coerceAtLeast(1f)

        // 1. Spaced vertical CJK characters stacked top-to-bottom along a narrow vertical strip
        val avgW = (a.rect.width + b.rect.width) * 0.5f
        val narrowCjk = (containsCjk(a.text) || containsCjk(b.text)) &&
            a.rect.width <= max(76f, imageWidth * 0.08f) &&
            b.rect.width <= max(76f, imageWidth * 0.08f) &&
            a.rect.height >= a.rect.width * 0.75f &&
            b.rect.height >= b.rect.width * 0.75f

        if (narrowCjk &&
            abs(a.rect.centerX - b.rect.centerX) <= max(16f, avgW * 0.55f) &&
            gapY <= max(46f, avgW * 1.65f)
        ) {
            return MergeMode.VERTICAL_STRIP_CHAIN
        }

        // 2. Adjacent vertical CJK manga/dialogue columns inside the same speech bubble
        val isCjkPair = containsCjk(a.text) || containsCjk(b.text)
        val verticalOverlap = overlapY / minH
        val maxColGap = if (isCjkPair) max(42f, minW * 1.45f) else max(24f, minW * 0.75f)
        val minVertOverlap = if (isCjkPair) 0.28f else 0.45f
        if (a.rect.height > a.rect.width * 0.95f &&
            b.rect.height > b.rect.width * 0.95f &&
            verticalOverlap >= minVertOverlap &&
            gapX <= maxColGap &&
            unionW <= imageWidth * 0.44f
        ) {
            return MergeMode.VERTICAL_BUBBLE_COLUMNS
        }

        // 3. Tight uniform horizontal paragraph lines (never merges stacked cards or different font sizes)
        val maxH = max(a.rect.height, b.rect.height).coerceAtLeast(1f)
        val heightRatio = maxH / minH
        val horizontalOverlap = overlapX / minW
        val leftDiff = abs(a.rect.left - b.rect.left)

        if (heightRatio <= 1.25f &&
            horizontalOverlap >= 0.60f &&
            leftDiff <= max(24f, minH * 0.8f) &&
            gapY <= minH * 0.25f &&
            unionH <= minH * 3.4f
        ) {
            return MergeMode.HORIZONTAL_PARAGRAPH
        }

        return MergeMode.NONE
    }

    private fun combine(a: RawDetectedLine, b: RawDetectedLine, mode: MergeMode): RawDetectedLine {
        val union = ScreenRect(
            left = min(a.rect.left, b.rect.left),
            top = min(a.rect.top, b.rect.top),
            right = max(a.rect.right, b.rect.right),
            bottom = max(a.rect.bottom, b.rect.bottom)
        )
        val avgRot = (a.rotationDeg + b.rotationDeg) * 0.5f

        return when (mode) {
            MergeMode.VERTICAL_STRIP_CHAIN -> {
                val (top, bottom) = if (a.rect.top <= b.rect.top) a to b else b to a
                RawDetectedLine(union, "${top.text}${bottom.text}", rotationDeg = 0f)
            }
            MergeMode.VERTICAL_BUBBLE_COLUMNS -> {
                val cjk = containsCjk(a.text) || containsCjk(b.text)
                val (first, second) = if (cjk) {
                    if (a.rect.left >= b.rect.left) a to b else b to a
                } else {
                    if (a.rect.left <= b.rect.left) a to b else b to a
                }
                val text = if (cjk) "${first.text}${second.text}" else "${first.text} ${second.text}"
                RawDetectedLine(union, text, rotationDeg = avgRot)
            }
            MergeMode.HORIZONTAL_PARAGRAPH, MergeMode.NONE -> {
                val (top, bottom) = if (a.rect.top <= b.rect.top) a to b else b to a
                RawDetectedLine(union, "${top.text}\n${bottom.text}", rotationDeg = avgRot)
            }
        }
    }

    private fun isStatusBarNoise(text: String): Boolean =
        STATUS_BAR_NOISE_REGEX.matches(text.trim())

    private fun hasMeaningfulContent(text: String): Boolean =
        text.any { it.isLetterOrDigit() || it in "!?！？…" }

    private fun containsCjk(text: String): Boolean =
        text.any { ch ->
            val c = ch.code
            c in 0x3040..0x30FF || c in 0x4E00..0x9FFF || c in 0xAC00..0xD7AF
        }
}
