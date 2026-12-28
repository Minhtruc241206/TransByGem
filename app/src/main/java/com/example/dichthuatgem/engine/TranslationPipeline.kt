package com.example.dichthuatgem.engine

import android.graphics.Bitmap
import com.example.dichthuatgem.gemini.GeminiClient
import com.example.dichthuatgem.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

object TranslationPipeline {

    private val cache = TranslationCache(maxEntries = 24)

    fun clearCache() = cache.clear()

    suspend fun translateRegion(
        fullScreenshot: Bitmap,
        screenWidth: Int,
        screenHeight: Int,
        cropRectOnScreen: ScreenRect?,
        settings: AppSettings,
        visionOnlyMode: Boolean
    ): List<RenderedTranslation> = withContext(Dispatchers.Default) {
        val targetBitmap = if (cropRectOnScreen == null) {
            fullScreenshot
        } else {
            cropFromScreenRect(fullScreenshot, cropRectOnScreen, screenWidth, screenHeight)
        }

        try {
            // Stage 1: OCR Detection (skipped when user explicitly toggles ✍ Viết tay Vision-Only)
            val detectedBlocks = if (visionOnlyMode) {
                emptyList()
            } else {
                OcrDetectionEngine.detect(targetBitmap, settings.sourceLanguage)
            }

            // Stage 2: Check perceptual-hash cache to avoid redundant API calls
            val fingerprint = TranslationCache.computeImageFingerprint(targetBitmap)
            val cacheKey = CacheKey(
                imageFingerprint = fingerprint,
                sourceLang = settings.sourceLanguage,
                targetLang = settings.targetLanguage,
                tone = settings.tone,
                model = settings.selectedModel,
                visionOnly = visionOnlyMode || detectedBlocks.isEmpty()
            )

            val sceneResponse = cache.get(cacheKey) ?: run {
                // Stage 3: Single unified context-aware Gemini call
                val fresh = callGeminiScene(
                    targetBitmap = targetBitmap,
                    detectedBlocks = detectedBlocks,
                    settings = settings,
                    visionOnly = visionOnlyMode || detectedBlocks.isEmpty()
                )
                if (fresh.matchedById.isNotEmpty() || fresh.extraDetections.isNotEmpty()) {
                    cache.put(cacheKey, fresh)
                }
                fresh
            }

            // Stage 4 & 5: Perimeter-verified background inpainting, ink matching & collision-free layout
            buildRenderedItems(
                fullScreenshot = fullScreenshot,
                targetBitmap = targetBitmap,
                detectedBlocks = detectedBlocks,
                sceneResponse = sceneResponse,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                cropRectOnScreen = cropRectOnScreen,
                settings = settings
            )
        } finally {
            if (targetBitmap !== fullScreenshot) {
                targetBitmap.recycle()
            }
        }
    }

    private suspend fun callGeminiScene(
        targetBitmap: Bitmap,
        detectedBlocks: List<DetectedTextBlock>,
        settings: AppSettings,
        visionOnly: Boolean
    ): SceneTranslationResponse {
        val sysPrompt = TranslationPromptEngine.buildSystemInstruction(
            target = settings.targetLanguage,
            tone = settings.tone
        )

        val (prompt, maxDim, quality) = if (visionOnly) {
            Triple(
                TranslationPromptEngine.buildVisionOnlyPrompt(
                    source = settings.sourceLanguage,
                    target = settings.targetLanguage,
                    tone = settings.tone
                ),
                1152,
                74
            )
        } else {
            // Adaptive speed vs artistic rescue:
            // >= 5 clean OCR blocks -> lightweight 448px context image (~16KB, ~1.2-1.8s!)
            // < 5 blocks (anime cover / meme glowing text) -> crisp 960px Q72 to rescue missed art text!
            val fastPrinted = detectedBlocks.size >= 5
            Triple(
                TranslationPromptEngine.buildHybridScenePrompt(
                    blocks = detectedBlocks,
                    source = settings.sourceLanguage,
                    target = settings.targetLanguage,
                    tone = settings.tone,
                    scanMissedArtText = !fastPrinted
                ),
                if (fastPrinted) 448 else 960,
                if (fastPrinted) 58 else 72
            )
        }

        val rawResponse = GeminiClient.generateContentWithImage(
            bitmap = targetBitmap,
            maxDimension = maxDim,
            jpegQuality = quality,
            systemInstruction = sysPrompt,
            userPrompt = prompt,
            settings = settings
        )
        return TranslationPromptEngine.parseSceneResponse(rawResponse)
    }

    private fun buildRenderedItems(
        fullScreenshot: Bitmap,
        targetBitmap: Bitmap,
        detectedBlocks: List<DetectedTextBlock>,
        sceneResponse: SceneTranslationResponse,
        screenWidth: Int,
        screenHeight: Int,
        cropRectOnScreen: ScreenRect?,
        settings: AppSettings
    ): List<RenderedTranslation> {
        val baseLeft = cropRectOnScreen?.left ?: 0f
        val baseTop = cropRectOnScreen?.top ?: 0f
        val baseW = cropRectOnScreen?.width ?: screenWidth.toFloat()
        val baseH = cropRectOnScreen?.height ?: screenHeight.toFloat()
        val bmpW = targetBitmap.width.coerceAtLeast(1).toFloat()
        val bmpH = targetBitmap.height.coerceAtLeast(1).toFloat()

        val ocrRendered = detectedBlocks.mapNotNull { block ->
            val rawTr = sceneResponse.matchedById[block.id] ?: return@mapNotNull null
            val translated = TranslationPromptEngine.sanitizeTranslation(
                original = block.text,
                translated = rawTr,
                target = settings.targetLanguage
            )
            if (translated.isBlank()) return@mapNotNull null

            val analyzed = BackgroundInpaintEngine.analyzeAndInpaint(
                bitmap = targetBitmap,
                bmpRect = block.rect,
                rotationDeg = block.rotationDeg
            )
            val r = analyzed.refinedBmpRect
            val screenRect = ScreenRect(
                left = (baseLeft + (r.left / bmpW) * baseW).coerceIn(0f, screenWidth - 16f),
                top = (baseTop + (r.top / bmpH) * baseH).coerceIn(0f, screenHeight - 16f),
                right = (baseLeft + (r.right / bmpW) * baseW).coerceIn(16f, screenWidth.toFloat()),
                bottom = (baseTop + (r.bottom / bmpH) * baseH).coerceIn(16f, screenHeight.toFloat())
            )

            RenderedTranslation(
                rect = screenRect,
                original = block.text,
                translated = translated,
                fontSizePx = LayoutPlacementEngine.computeAutoFitFontPx(
                    text = translated,
                    widthPx = screenRect.width,
                    heightPx = screenRect.height,
                    isUniformBubble = analyzed.kind == BackgroundKind.UNIFORM_SURFACE
                ),
                backgroundKind = analyzed.kind,
                style = analyzed.style,
                rotationDeg = block.rotationDeg,
                inpaintPatch = analyzed.inpaintPatch
            )
        }

        val scaleX = fullScreenshot.width.toFloat() / screenWidth.coerceAtLeast(1).toFloat()
        val scaleY = fullScreenshot.height.toFloat() / screenHeight.coerceAtLeast(1).toFloat()

        val extraRendered = sceneResponse.extraDetections.mapNotNull { region ->
            val translated = TranslationPromptEngine.sanitizeTranslation(
                original = region.original,
                translated = region.translated,
                target = settings.targetLanguage
            )
            if (translated.isBlank()) return@mapNotNull null

            val screenRect = LayoutPlacementEngine.mapNormalizedRegionToScreen(
                region = region,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                cropRect = cropRectOnScreen
            )
            if (ocrRendered.any { intersects(it.rect, screenRect) }) return@mapNotNull null

            val bmpRect = ScreenRect(
                left = screenRect.left * scaleX,
                top = screenRect.top * scaleY,
                right = screenRect.right * scaleX,
                bottom = screenRect.bottom * scaleY
            )
            val analyzed = BackgroundInpaintEngine.analyzeAndInpaint(
                bitmap = fullScreenshot,
                bmpRect = bmpRect,
                rotationDeg = region.rotationDeg
            )

            RenderedTranslation(
                rect = screenRect,
                original = region.original,
                translated = translated,
                fontSizePx = LayoutPlacementEngine.computeAutoFitFontPx(
                    text = translated,
                    widthPx = screenRect.width,
                    heightPx = screenRect.height,
                    isUniformBubble = analyzed.kind == BackgroundKind.UNIFORM_SURFACE
                ),
                backgroundKind = analyzed.kind,
                style = analyzed.style,
                rotationDeg = region.rotationDeg,
                inpaintPatch = analyzed.inpaintPatch
            )
        }

        return LayoutPlacementEngine.resolveCollisions(
            items = ocrRendered + extraRendered,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )
    }

    private fun cropFromScreenRect(
        bitmap: Bitmap,
        screenRect: ScreenRect,
        screenW: Int,
        screenH: Int
    ): Bitmap {
        val sx = bitmap.width.toFloat() / screenW.coerceAtLeast(1).toFloat()
        val sy = bitmap.height.toFloat() / screenH.coerceAtLeast(1).toFloat()
        val x = (screenRect.left * sx).toInt().coerceIn(0, bitmap.width - 1)
        val y = (screenRect.top * sy).toInt().coerceIn(0, bitmap.height - 1)
        val r = (screenRect.right * sx).toInt().coerceIn(x + 1, bitmap.width)
        val b = (screenRect.bottom * sy).toInt().coerceIn(y + 1, bitmap.height)
        return Bitmap.createBitmap(bitmap, x, y, (r - x).coerceAtLeast(1), (b - y).coerceAtLeast(1))
    }

    private fun intersects(a: ScreenRect, b: ScreenRect): Boolean {
        val ox = min(a.right, b.right) - max(a.left, b.left)
        val oy = min(a.bottom, b.bottom) - max(a.top, b.top)
        return ox > 12f && oy > 12f
    }
}
