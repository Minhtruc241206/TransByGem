package com.example.dichthuatgem.ocr

import android.graphics.Bitmap
import android.graphics.Color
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

        // If tall page (> 1150px), split into 2 overlapping horizontal bands in parallel
        // so ML Kit doesn't downscale tiny vertical manga bubbles below detection threshold!
        val rawBlocks: List<RawOcrBlock> = if (trimmedBitmap.height > 1150) {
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

        if (trimmedBitmap !== safeBitmap) {
            trimmedBitmap.recycle()
        }
        if (safeBitmap !== bitmap) {
            safeBitmap.recycle()
        }

        OcrBlockMerger.mergeAndIndex(
            rawBlocks = rawBlocks,
            imageWidth = bitmap.width,
            imageHeight = bitmap.height
        )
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
            LanguageOption.AUTO -> coroutineScope {
                val primaryDef = async { recognizeWith(japaneseRecognizer, inputImage, offsetY) }
                val koreanDef = async { recognizeWith(koreanRecognizer, inputImage, offsetY) }
                val primary = primaryDef.await()
                val koreanOnly = koreanDef.await().filter { block ->
                    containsHangul(block.text) && primary.none { overlapsSignificantly(it.rect, block.rect) }
                }
                primary + koreanOnly
            }
        }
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
        offsetY: Float
    ): List<RawOcrBlock> = suspendCancellableCoroutine { cont ->
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                if (cont.isActive) {
                    cont.resume(extractBlocks(visionText, offsetY))
                }
            }
            .addOnFailureListener {
                if (cont.isActive) {
                    cont.resume(emptyList())
                }
            }
    }

    private fun extractBlocks(visionText: Text, offsetY: Float): List<RawOcrBlock> {
        val result = ArrayList<RawOcrBlock>()
        for (block in visionText.textBlocks) {
            val rect = block.boundingBox ?: continue
            val text = block.text.trim()
            if (text.isBlank()) continue
            result.add(
                RawOcrBlock(
                    rect = PixelRect(
                        left = rect.left.toFloat(),
                        top = rect.top.toFloat() + offsetY,
                        right = rect.right.toFloat(),
                        bottom = rect.bottom.toFloat() + offsetY
                    ),
                    text = text
                )
            )
        }
        return result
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
