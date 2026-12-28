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
            // Always keep missed-text rescue enabled across all contexts (manga bubbles with ♥/symbols,
            // small reactions, art titles, posters, memes) with a crisp image so Kanji/names stay sharp.
            val densePage = detectedBlocks.size >= 5
            Triple(
                TranslationPromptEngine.buildHybridScenePrompt(
                    blocks = detectedBlocks,
                    source = settings.sourceLanguage,
                    target = settings.targetLanguage,
                    tone = settings.tone,
                    scanMissedArtText = true
                ),
                if (densePage) 768 else 1024,
                if (densePage) 66 else 72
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
                    isUniformBubble = analyzed.kind == BackgroundKind.UNIFORM_SURFACE,
                    measurer = LayoutPlacementEngine.AndroidTextMeasurer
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

            val rawScreenRect = LayoutPlacementEngine.mapNormalizedRegionToScreen(
                region = region,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                cropRect = cropRectOnScreen
            )
            if (ocrRendered.any { overlapsSignificantly(it.rect, rawScreenRect) }) return@mapNotNull null

            val bmpRect = ScreenRect(
                left = rawScreenRect.left * scaleX,
                top = rawScreenRect.top * scaleY,
                right = rawScreenRect.right * scaleX,
                bottom = rawScreenRect.bottom * scaleY
            )
            val analyzed = BackgroundInpaintEngine.analyzeAndInpaint(
                bitmap = fullScreenshot,
                bmpRect = bmpRect,
                rotationDeg = region.rotationDeg
            )
            val refined = analyzed.refinedBmpRect
            val finalScreenRect = ScreenRect(
                left = (refined.left / scaleX).coerceIn(0f, screenWidth - 16f),
                top = (refined.top / scaleY).coerceIn(0f, screenHeight - 16f),
                right = (refined.right / scaleX).coerceIn(16f, screenWidth.toFloat()),
                bottom = (refined.bottom / scaleY).coerceIn(16f, screenHeight.toFloat())
            )

            RenderedTranslation(
                rect = finalScreenRect,
                original = region.original,
                translated = translated,
                fontSizePx = LayoutPlacementEngine.computeAutoFitFontPx(
                    text = translated,
                    widthPx = finalScreenRect.width,
                    heightPx = finalScreenRect.height,
                    isUniformBubble = analyzed.kind == BackgroundKind.UNIFORM_SURFACE,
                    measurer = LayoutPlacementEngine.AndroidTextMeasurer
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
            screenHeight = screenHeight,
            measurer = LayoutPlacementEngine.AndroidTextMeasurer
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

    private fun overlapsSignificantly(a: ScreenRect, b: ScreenRect): Boolean {
        val ox = max(0f, min(a.right, b.right) - max(a.left, b.left))
        val oy = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val minArea = min(a.width * a.height, b.width * b.height).coerceAtLeast(1f)
        return (ox * oy) / minArea > 0.35f
    }
}
