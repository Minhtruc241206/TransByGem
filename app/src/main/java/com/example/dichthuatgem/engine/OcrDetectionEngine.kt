package com.example.dichthuatgem.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import com.example.dichthuatgem.settings.LanguageOption
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

object OcrDetectionEngine {

    private val latinRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val japaneseRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }
    private val chineseRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private val koreanRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    }

    suspend fun detect(
        bitmap: Bitmap,
        sourceLanguage: LanguageOption,
        trimLetterbox: Boolean = true
    ): List<DetectedTextBlock> = withContext(Dispatchers.Default) {
        val safe = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            bitmap
        }

        val (activeTop, activeBottom) = if (trimLetterbox) trimLetterboxRange(safe) else 0 to safe.height
        val activeH = (activeBottom - activeTop).coerceAtLeast(1)
        val trimmed = if (trimLetterbox && (activeTop > 40 || (safe.height - activeBottom) > 40)) {
            Bitmap.createBitmap(safe, 0, activeTop, safe.width, activeH)
        } else {
            safe
        }
        val offsetY = if (trimmed === safe) 0f else activeTop.toFloat()

        // Fast native pass first; run contrast-boosted rescue only when few lines detected (< 4)
        val nativeLines = detectOnBands(trimmed, sourceLanguage, offsetY)
        val allLines = if (nativeLines.size < 4) {
            val boosted = buildContrastBoostedBitmap(trimmed)
            val rescued = try {
                val scale = trimmed.width.toFloat() / boosted.width.coerceAtLeast(1).toFloat()
                recognizeSingle(boosted, sourceLanguage, offsetY, scale)
            } finally {
                if (boosted !== trimmed) boosted.recycle()
            }
            deduplicate(nativeLines + rescued)
        } else {
            nativeLines
        }

        if (trimmed !== safe) trimmed.recycle()
        if (safe !== bitmap) safe.recycle()

        TextGroupingEngine.groupAndIndex(allLines, bitmap.width, bitmap.height)
    }

    private suspend fun detectOnBands(
        trimmed: Bitmap,
        sourceLanguage: LanguageOption,
        baseOffsetY: Float
    ): List<RawDetectedLine> {
        return if (trimmed.height > 1150) {
            val topH = (trimmed.height * 0.56f).toInt().coerceAtMost(trimmed.height)
            val botStart = (trimmed.height * 0.44f).toInt().coerceAtLeast(0)
            val botH = (trimmed.height - botStart).coerceAtLeast(1)

            val topBand = Bitmap.createBitmap(trimmed, 0, 0, trimmed.width, topH)
            val botBand = Bitmap.createBitmap(trimmed, 0, botStart, trimmed.width, botH)

            val merged = coroutineScope {
                val t = async { runRecognizers(topBand, sourceLanguage, baseOffsetY) }
                val b = async { runRecognizers(botBand, sourceLanguage, baseOffsetY + botStart) }
                deduplicate(t.await() + b.await())
            }
            topBand.recycle()
            botBand.recycle()
            merged
        } else {
            runRecognizers(trimmed, sourceLanguage, baseOffsetY)
        }
    }

    private suspend fun runRecognizers(
        bitmap: Bitmap,
        sourceLanguage: LanguageOption,
        offsetY: Float
    ): List<RawDetectedLine> {
        val image = InputImage.fromBitmap(bitmap, 0)
        return when (sourceLanguage) {
            LanguageOption.JAPANESE -> recognizeWith(japaneseRecognizer, image, offsetY)
            LanguageOption.CHINESE -> recognizeWith(chineseRecognizer, image, offsetY)
            LanguageOption.KOREAN -> recognizeWith(koreanRecognizer, image, offsetY)
            LanguageOption.ENGLISH,
            LanguageOption.FRENCH,
            LanguageOption.VIETNAMESE,
            LanguageOption.THAI -> recognizeWith(latinRecognizer, image, offsetY)
            LanguageOption.AUTO -> {
                val primary = recognizeWith(japaneseRecognizer, image, offsetY)
                if (primary.size >= 3) {
                    primary
                } else {
                    val koreanOnly = recognizeWith(koreanRecognizer, image, offsetY).filter { line ->
                        line.text.any { it.code in 0xAC00..0xD7AF } &&
                            primary.none { overlaps(it.rect, line.rect) }
                    }
                    primary + koreanOnly
                }
            }
        }
    }

    private suspend fun recognizeSingle(
        bitmap: Bitmap,
        sourceLanguage: LanguageOption,
        offsetY: Float,
        scale: Float
    ): List<RawDetectedLine> {
        val image = InputImage.fromBitmap(bitmap, 0)
        val rec = when (sourceLanguage) {
            LanguageOption.CHINESE -> chineseRecognizer
            LanguageOption.KOREAN -> koreanRecognizer
            LanguageOption.ENGLISH,
            LanguageOption.FRENCH,
            LanguageOption.VIETNAMESE,
            LanguageOption.THAI -> latinRecognizer
            LanguageOption.JAPANESE,
            LanguageOption.AUTO -> japaneseRecognizer
        }
        return recognizeWith(rec, image, offsetY, scale)
    }

    private suspend fun recognizeWith(
        recognizer: TextRecognizer,
        image: InputImage,
        offsetY: Float,
        scale: Float = 1f
    ): List<RawDetectedLine> = suspendCancellableCoroutine { cont ->
        recognizer.process(image)
            .addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(extractOrientedLines(result, offsetY, scale))
            }
            .addOnFailureListener {
                if (cont.isActive) cont.resume(emptyList())
            }
    }

    private fun extractOrientedLines(
        visionText: Text,
        offsetY: Float,
        scale: Float
    ): List<RawDetectedLine> {
        val out = ArrayList<RawDetectedLine>()
        for (block in visionText.textBlocks) {
            val lines = block.lines
            if (lines.isNotEmpty()) {
                val parsed = lines.mapNotNull { parseLine(it, offsetY, scale) }
                if (parsed.isEmpty()) continue
                val unifiedVertical = tryMergeVerticalCjkBlock(parsed)
                if (unifiedVertical != null) {
                    out.add(unifiedVertical)
                } else {
                    out.addAll(parsed)
                }
            } else {
                val box = block.boundingBox ?: continue
                val text = block.text.trim()
                if (text.isBlank()) continue
                out.add(
                    RawDetectedLine(
                        rect = ScreenRect(
                            box.left * scale,
                            box.top * scale + offsetY,
                            box.right * scale,
                            box.bottom * scale + offsetY
                        ),
                        text = text
                    )
                )
            }
        }
        return out
    }

    /**
     * Preserves ML Kit's own vertical multi-column CJK speech-bubble TextBlocks as one unified
     * region (reading right-to-left) while still splitting horizontal TextBlocks line-by-line
     * so stacked cards/webpages never glue together.
     */
    private fun tryMergeVerticalCjkBlock(lines: List<RawDetectedLine>): RawDetectedLine? {
        if (lines.size < 2) return null
        val hasCjk = lines.any { line ->
            line.text.any { ch ->
                val c = ch.code
                c in 0x3040..0x30FF || c in 0x4E00..0x9FFF || c in 0xAC00..0xD7AF
            }
        }
        if (!hasCjk) return null
        if (lines.any { abs(it.rotationDeg) > 10f }) return null
        if (lines.any { it.rect.height < it.rect.width * 0.85f }) return null

        val sortedRtl = lines.sortedByDescending { it.rect.centerX }
        val avgW = (sortedRtl.sumOf { it.rect.width.toDouble() } / sortedRtl.size).toFloat().coerceAtLeast(12f)
        val maxColGap = max(42f, avgW * 1.5f)

        for (i in 0 until sortedRtl.lastIndex) {
            val rightCol = sortedRtl[i].rect
            val leftCol = sortedRtl[i + 1].rect
            val gapX = max(0f, rightCol.left - leftCol.right)
            val overlapY = min(rightCol.bottom, leftCol.bottom) - max(rightCol.top, leftCol.top)
            val minH = min(rightCol.height, leftCol.height).coerceAtLeast(1f)
            if (gapX > maxColGap || (overlapY / minH) < 0.25f) {
                return null
            }
        }

        val union = ScreenRect(
            left = sortedRtl.minOf { it.rect.left },
            top = sortedRtl.minOf { it.rect.top },
            right = sortedRtl.maxOf { it.rect.right },
            bottom = sortedRtl.maxOf { it.rect.bottom }
        )
        return RawDetectedLine(
            rect = union,
            text = sortedRtl.joinToString("") { it.text },
            rotationDeg = 0f
        )
    }

    private fun parseLine(line: Text.Line, offsetY: Float, scale: Float): RawDetectedLine? {
        val text = line.text.trim()
        if (text.isBlank()) return null
        val corners: Array<Point>? = line.cornerPoints

        if (corners != null && corners.size == 4) {
            val p0 = corners[0]
            val p1 = corners[1]
            val p2 = corners[2]
            val p3 = corners[3]

            val cx = ((p0.x + p1.x + p2.x + p3.x) * 0.25f) * scale
            val cy = ((p0.y + p1.y + p2.y + p3.y) * 0.25f) * scale + offsetY
            val edgeW = hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble()).toFloat() * scale
            val edgeH = hypot((p3.x - p0.x).toDouble(), (p3.y - p0.y).toDouble()).toFloat() * scale
            val rawAngle = Math.toDegrees(atan2((p1.y - p0.y).toDouble(), (p1.x - p0.x).toDouble())).toFloat()

            if (abs(rawAngle) in 68f..112f) {
                val vw = min(edgeW, edgeH).coerceAtLeast(10f)
                val vh = max(edgeW, edgeH).coerceAtLeast(14f)
                return RawDetectedLine(
                    rect = ScreenRect(cx - vw * 0.5f, cy - vh * 0.5f, cx + vw * 0.5f, cy + vh * 0.5f),
                    text = text,
                    rotationDeg = 0f
                )
            }

            if (abs(rawAngle) <= 45f && edgeW >= 6f && edgeH >= 6f) {
                return RawDetectedLine(
                    rect = ScreenRect(cx - edgeW * 0.5f, cy - edgeH * 0.5f, cx + edgeW * 0.5f, cy + edgeH * 0.5f),
                    text = text,
                    rotationDeg = LayoutPlacementEngine.sanitizeRotationDeg(rawAngle)
                )
            }
        }

        val box = line.boundingBox ?: return null
        return RawDetectedLine(
            rect = ScreenRect(
                box.left * scale,
                box.top * scale + offsetY,
                box.right * scale,
                box.bottom * scale + offsetY
            ),
            text = text,
            rotationDeg = LayoutPlacementEngine.sanitizeRotationDeg(line.angle)
        )
    }

    private fun buildContrastBoostedBitmap(src: Bitmap): Bitmap {
        val maxSide = max(src.width, src.height)
        val scale = if (maxSide > 1200) 1200f / maxSide.toFloat() else 1f
        val w = (src.width * scale).toInt().coerceAtLeast(16)
        val h = (src.height * scale).toInt().coerceAtLeast(16)
        val scaled = if (w != src.width || h != src.height) Bitmap.createScaledBitmap(src, w, h, true) else src

        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== src) scaled.recycle()

        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val lum = (r * 77 + g * 150 + b * 29) shr 8
            val sat = maxOf(r, g, b) - minOf(r, g, b)
            val adj = (lum - (sat * 3) / 8).coerceIn(0, 255)
            val stretched = (((adj - 140) * 19) / 10 + 140).coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (stretched shl 16) or (stretched shl 8) or stretched
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    internal fun trimLetterboxRange(bitmap: Bitmap): Pair<Int, Int> {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 32 || h < 200) return 0 to h

        val topRef = bitmap.getPixel(w / 2, 2)
        val botRef = bitmap.getPixel(w / 2, h - 3)

        val step = 12
        var top = 0
        while (top < h / 2 && matchesBorderRow(bitmap, top, topRef)) top += step
        top = (top - step).coerceAtLeast(0)

        var bottom = h - 1
        while (bottom > h / 2 && matchesBorderRow(bitmap, bottom, botRef)) bottom -= step
        bottom = (bottom + step + 1).coerceAtMost(h)

        return if (bottom - top >= 120) top to bottom else 0 to h
    }

    private fun matchesBorderRow(bitmap: Bitmap, y: Int, refPixel: Int): Boolean {
        val w = bitmap.width
        val r0 = Color.red(refPixel)
        val g0 = Color.green(refPixel)
        val b0 = Color.blue(refPixel)
        for (i in 1..10) {
            val c = bitmap.getPixel((w * i) / 11, y)
            if (abs(Color.red(c) - r0) > 16 || abs(Color.green(c) - g0) > 16 || abs(Color.blue(c) - b0) > 16) {
                return false
            }
        }
        return true
    }

    private fun deduplicate(lines: List<RawDetectedLine>): List<RawDetectedLine> {
        val kept = ArrayList<RawDetectedLine>(lines.size)
        for (cand in lines) {
            val idx = kept.indexOfFirst { overlaps(it.rect, cand.rect) }
            if (idx < 0) kept.add(cand)
            else if (cand.text.length > kept[idx].text.length) kept[idx] = cand
        }
        return kept
    }

    private fun overlaps(a: ScreenRect, b: ScreenRect): Boolean {
        val ox = max(0f, min(a.right, b.right) - max(a.left, b.left))
        val oy = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val minArea = min(a.width * a.height, b.width * b.height).coerceAtLeast(1f)
        return (ox * oy) / minArea > 0.40f
    }
}
