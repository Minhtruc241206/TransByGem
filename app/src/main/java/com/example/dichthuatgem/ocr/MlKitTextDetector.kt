package com.example.dichthuatgem.ocr

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import com.example.dichthuatgem.overlay.PixelRect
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

object MlKitTextDetector {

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

    suspend fun detectBlocks(
        bitmap: Bitmap,
        sourceLanguage: LanguageOption
    ): List<IndexedOcrBlock> = withContext(Dispatchers.Default) {
        val safeBitmap = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            bitmap
        }

        // Trim solid black/white top & bottom letterbox bars so ML Kit never wastes DPI on empty margins
        val (activeTop, activeBottom) = findActiveVerticalRange(safeBitmap)
        val activeHeight = (activeBottom - activeTop).coerceAtLeast(1)
        val trimmedBitmap = if (activeTop > 40 || (safeBitmap.height - activeBottom) > 40) {
            Bitmap.createBitmap(safeBitmap, 0, activeTop, safeBitmap.width, activeHeight)
        } else {
            safeBitmap
        }
        val baseOffsetY = if (trimmedBitmap === safeBitmap) 0f else activeTop.toFloat()

        // Fast Path: run native bands first (~70-90ms). Only run the contrast-boosted rescue pass
        // if fewer than 4 text lines were detected (e.g., stylized anime cover art / pastel text),
        // saving ~200-300ms on every normal manga, chat, or webpage!
        val nativeBlocks = detectOnTrimmedBands(trimmedBitmap, sourceLanguage, baseOffsetY)
        val primaryBlocks: List<RawOcrBlock> = if (nativeBlocks.size < 4) {
            val contrastBmp = createContrastEnhancedBitmap(trimmedBitmap)
            val enhanced = try {
                val scaleBack = trimmedBitmap.width.toFloat() / contrastBmp.width.coerceAtLeast(1).toFloat()
                runSingleRecognizer(
                    bitmap = contrastBmp,
                    sourceLanguage = sourceLanguage,
                    offsetY = baseOffsetY,
                    coordScale = scaleBack
                )
            } finally {
                if (contrastBmp !== trimmedBitmap) contrastBmp.recycle()
            }
            deduplicateBlocks(nativeBlocks + enhanced)
        } else {
            nativeBlocks
        }

        if (trimmedBitmap !== safeBitmap) {
            trimmedBitmap.recycle()
        }
        if (safeBitmap !== bitmap) {
            safeBitmap.recycle()
        }

        OcrBlockMerger.mergeAndIndex(
            rawBlocks = primaryBlocks,
            imageWidth = bitmap.width,
            imageHeight = bitmap.height
        )
    }

    private suspend fun detectOnTrimmedBands(
        trimmedBitmap: Bitmap,
        sourceLanguage: LanguageOption,
        baseOffsetY: Float
    ): List<RawOcrBlock> {
        return if (trimmedBitmap.height > 1150) {
            val topBandH = (trimmedBitmap.height * 0.56f).toInt().coerceAtMost(trimmedBitmap.height)
            val bottomStartY = (trimmedBitmap.height * 0.44f).toInt().coerceAtLeast(0)
            val bottomBandH = (trimmedBitmap.height - bottomStartY).coerceAtLeast(1)

            val topBand = Bitmap.createBitmap(trimmedBitmap, 0, 0, trimmedBitmap.width, topBandH)
            val bottomBand = Bitmap.createBitmap(trimmedBitmap, 0, bottomStartY, trimmedBitmap.width, bottomBandH)

            val combined = coroutineScope {
                val topDef = async { runLanguageRecognizers(topBand, sourceLanguage, offsetY = baseOffsetY) }
                val botDef = async {
                    runLanguageRecognizers(bottomBand, sourceLanguage, offsetY = baseOffsetY + bottomStartY)
                }
                deduplicateBlocks(topDef.await() + botDef.await())
            }
            topBand.recycle()
            bottomBand.recycle()
            combined
        } else {
            runLanguageRecognizers(trimmedBitmap, sourceLanguage, offsetY = baseOffsetY)
        }
    }

    private suspend fun runSingleRecognizer(
        bitmap: Bitmap,
        sourceLanguage: LanguageOption,
        offsetY: Float,
        coordScale: Float
    ): List<RawOcrBlock> {
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val recognizer = when (sourceLanguage) {
            LanguageOption.CHINESE -> chineseRecognizer
            LanguageOption.KOREAN -> koreanRecognizer
            LanguageOption.ENGLISH,
            LanguageOption.FRENCH,
            LanguageOption.VIETNAMESE,
            LanguageOption.THAI -> latinRecognizer
            LanguageOption.JAPANESE,
            LanguageOption.AUTO -> japaneseRecognizer
        }
        return recognizeWith(recognizer, inputImage, offsetY, coordScale)
    }

    private suspend fun runLanguageRecognizers(
        bitmap: Bitmap,
        sourceLanguage: LanguageOption,
        offsetY: Float
    ): List<RawOcrBlock> {
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        return when (sourceLanguage) {
            LanguageOption.JAPANESE -> recognizeWith(japaneseRecognizer, inputImage, offsetY)
            LanguageOption.CHINESE -> recognizeWith(chineseRecognizer, inputImage, offsetY)
            LanguageOption.KOREAN -> recognizeWith(koreanRecognizer, inputImage, offsetY)
            LanguageOption.ENGLISH,
            LanguageOption.FRENCH,
            LanguageOption.VIETNAMESE,
            LanguageOption.THAI -> recognizeWith(latinRecognizer, inputImage, offsetY)
            LanguageOption.AUTO -> {
                // Japanese recognizer natively detects Japanese (vertical + horizontal), Kanji, AND Latin/English.
                // Only run Korean recognizer if Japanese found < 3 blocks (saves ~50% ML Kit CPU time!).
                val primary = recognizeWith(japaneseRecognizer, inputImage, offsetY)
                if (primary.size >= 3) {
                    primary
                } else {
                    val koreanOnly = recognizeWith(koreanRecognizer, inputImage, offsetY).filter { block ->
                        containsHangul(block.text) && primary.none { overlapsSignificantly(it.rect, block.rect) }
                    }
                    primary + koreanOnly
                }
            }
        }
    }

    /**
     * Produces a high-contrast grayscale bitmap (S-curve stretch around midtones)
     * so outlined gold/pastel characters and faint vertical text strips stand out for ML Kit.
     */
    private fun createContrastEnhancedBitmap(src: Bitmap): Bitmap {
        val maxSide = max(src.width, src.height)
        val targetScale = if (maxSide > 1280) 1280f / maxSide.toFloat() else 1f
        val w = (src.width * targetScale).toInt().coerceAtLeast(16)
        val h = (src.height * targetScale).toInt().coerceAtLeast(16)
        val scaled = if (w != src.width || h != src.height) {
            Bitmap.createScaledBitmap(src, w, h, true)
        } else {
            src
        }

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
            // Darken saturated colored text fills (like gold/red/pink strokes) against white outlines
            val adjusted = (lum - (sat * 3) / 8).coerceIn(0, 255)
            // Strong S-curve contrast stretch around midpoint 145
            val stretched = (((adjusted - 145) * 19) / 10 + 145).coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (stretched shl 16) or (stretched shl 8) or stretched
        }

        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun findActiveVerticalRange(bitmap: Bitmap): Pair<Int, Int> {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 32 || h < 200) return 0 to h

        val stepY = 12
        var top = 0
        while (top < h / 2 && isUniformSolidRow(bitmap, top)) {
            top += stepY
        }
        top = (top - stepY).coerceAtLeast(0)

        var bottom = h - 1
        while (bottom > h / 2 && isUniformSolidRow(bitmap, bottom)) {
            bottom -= stepY
        }
        bottom = (bottom + stepY + 1).coerceAtMost(h)

        return if (bottom - top >= 120) top to bottom else 0 to h
    }

    private fun isUniformSolidRow(bitmap: Bitmap, y: Int): Boolean {
        val w = bitmap.width
        val first = bitmap.getPixel(w / 8, y)
        val r0 = Color.red(first)
        val g0 = Color.green(first)
        val b0 = Color.blue(first)
        val samples = 10
        for (i in 1..samples) {
            val x = (w * i) / (samples + 1)
            val c = bitmap.getPixel(x, y)
            if (abs(Color.red(c) - r0) > 14 ||
                abs(Color.green(c) - g0) > 14 ||
                abs(Color.blue(c) - b0) > 14
            ) {
                return false
            }
        }
        return true
    }

    private fun deduplicateBlocks(blocks: List<RawOcrBlock>): List<RawOcrBlock> {
        val kept = ArrayList<RawOcrBlock>(blocks.size)
        for (candidate in blocks) {
            val dupIdx = kept.indexOfFirst { overlapsSignificantly(it.rect, candidate.rect) }
            if (dupIdx < 0) {
                kept.add(candidate)
            } else if (candidate.text.length > kept[dupIdx].text.length) {
                kept[dupIdx] = candidate
            }
        }
        return kept
    }

    private suspend fun recognizeWith(
        recognizer: TextRecognizer,
        image: InputImage,
        offsetY: Float,
        coordScale: Float = 1f
    ): List<RawOcrBlock> = suspendCancellableCoroutine { cont ->
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                if (cont.isActive) {
                    cont.resume(extractBlocks(visionText, offsetY, coordScale))
                }
            }
            .addOnFailureListener {
                if (cont.isActive) {
                    cont.resume(emptyList())
                }
            }
    }

    private fun extractBlocks(
        visionText: Text,
        offsetY: Float,
        coordScale: Float
    ): List<RawOcrBlock> {
        val result = ArrayList<RawOcrBlock>()
        for (block in visionText.textBlocks) {
            val lines = block.lines
            if (lines.isNotEmpty()) {
                for (line in lines) {
                    val parsed = extractOrientedLine(line, offsetY, coordScale) ?: continue
                    result.add(parsed)
                }
            } else {
                val rect = block.boundingBox ?: continue
                val text = block.text.trim()
                if (text.isBlank()) continue
                result.add(
                    RawOcrBlock(
                        rect = PixelRect(
                            left = rect.left * coordScale,
                            top = rect.top * coordScale + offsetY,
                            right = rect.right * coordScale,
                            bottom = rect.bottom * coordScale + offsetY
                        ),
                        text = text
                    )
                )
            }
        }
        return result
    }

    private fun extractOrientedLine(
        line: Text.Line,
        offsetY: Float,
        coordScale: Float
    ): RawOcrBlock? {
        val text = line.text.trim()
        if (text.isBlank()) return null
        val corners: Array<Point>? = line.cornerPoints
        val bbox = line.boundingBox

        if (corners != null && corners.size == 4) {
            val p0 = corners[0]
            val p1 = corners[1]
            val p2 = corners[2]
            val p3 = corners[3]

            val cx = ((p0.x + p1.x + p2.x + p3.x) * 0.25f) * coordScale
            val cy = ((p0.y + p1.y + p2.y + p3.y) * 0.25f) * coordScale + offsetY

            val edgeW = hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble()).toFloat() * coordScale
            val edgeH = hypot((p3.x - p0.x).toDouble(), (p3.y - p0.y).toDouble()).toFloat() * coordScale
            val rawAngle = Math.toDegrees(atan2((p1.y - p0.y).toDouble(), (p1.x - p0.x).toDouble())).toFloat()

            // Vertical Japanese line (ML Kit often reports ~90° or -90° along vertical baseline)
            if (abs(rawAngle) in 68f..112f) {
                val verticalW = min(edgeW, edgeH).coerceAtLeast(10f)
                val verticalH = max(edgeW, edgeH).coerceAtLeast(14f)
                return RawOcrBlock(
                    rect = PixelRect(
                        left = cx - verticalW * 0.5f,
                        top = cy - verticalH * 0.5f,
                        right = cx + verticalW * 0.5f,
                        bottom = cy + verticalH * 0.5f
                    ),
                    text = text,
                    rotationDeg = 0f,
                    isVertical = verticalH > verticalW * 1.8f && text.length >= 2
                )
            }

            // Tilted horizontal/artistic line (-45° .. +45°)
            if (abs(rawAngle) <= 45f && edgeW >= 6f && edgeH >= 6f) {
                val normalizedAngle = if (abs(rawAngle) < 1.8f) 0f else rawAngle
                return RawOcrBlock(
                    rect = PixelRect(
                        left = cx - edgeW * 0.5f,
                        top = cy - edgeH * 0.5f,
                        right = cx + edgeW * 0.5f,
                        bottom = cy + edgeH * 0.5f
                    ),
                    text = text,
                    rotationDeg = normalizedAngle,
                    isVertical = edgeH > edgeW * 2.2f && text.length >= 2
                )
            }
        }

        val fallbackBox = bbox ?: return null
        val fallbackAngle = line.angle.let { if (abs(it) <= 45f && abs(it) >= 1.8f) it else 0f }
        return RawOcrBlock(
            rect = PixelRect(
                left = fallbackBox.left * coordScale,
                top = fallbackBox.top * coordScale + offsetY,
                right = fallbackBox.right * coordScale,
                bottom = fallbackBox.bottom * coordScale + offsetY
            ),
            text = text,
            rotationDeg = fallbackAngle,
            isVertical = fallbackBox.height() > fallbackBox.width() * 2.2f && text.length >= 2
        )
    }

    private fun containsHangul(text: String): Boolean =
        text.any { it.code in 0xAC00..0xD7AF }

    private fun overlapsSignificantly(a: PixelRect, b: PixelRect): Boolean {
        val ox = max(0f, min(a.right, b.right) - max(a.left, b.left))
        val oy = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val interArea = ox * oy
        val minArea = min(a.width * a.height, b.width * b.height).coerceAtLeast(1f)
        return (interArea / minArea) > 0.40f
    }
}
