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
        // Stage 0: Crop selected region OR trim solid black/system letterbox bars on full-screen captures
        // so both OCR and Gemini Vision receive 100% pure content at maximum sharpness (up to 8x sharper
        // for handwritten fanart/comics) and Gemini's 0..1000 box_2d grid never wastes space on black bars!
        val (activeBitmap, activeScreenRect) = prepareActiveContentBitmap(
            fullScreenshot = fullScreenshot,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            cropRectOnScreen = cropRectOnScreen
        )

        try {
            // Stage 1: OCR Detection (skipped when user explicitly toggles ✍ Viết tay Vision-Only)
            val rawDetectedBlocks = if (visionOnlyMode) {
                emptyList()
            } else {
                OcrDetectionEngine.detect(activeBitmap, settings.sourceLanguage, trimLetterbox = false)
            }

            // Auto-detect handwritten / artistic full-screen pages where printed-font ML Kit failed
            // (0 blocks, or <= 2 noisy fragments totaling <= 8 chars): switch to clean Vision-First mode!
            val totalOcrChars = rawDetectedBlocks.sumOf { block ->
                block.text.count { it.isLetterOrDigit() }
            }
            val autoHandwrittenFallback = cropRectOnScreen == null &&
                rawDetectedBlocks.size <= 2 &&
                totalOcrChars <= 8
            val effectiveVisionOnly = visionOnlyMode || rawDetectedBlocks.isEmpty() || autoHandwrittenFallback
            val detectedBlocks = if (effectiveVisionOnly) emptyList() else rawDetectedBlocks

            // Stage 2: Check perceptual-hash cache to avoid redundant API calls
            val fingerprint = TranslationCache.computeImageFingerprint(activeBitmap)
            val cacheKey = CacheKey(
                imageFingerprint = fingerprint,
                sourceLang = settings.sourceLanguage,
                targetLang = settings.targetLanguage,
                tone = settings.tone,
                model = settings.selectedModel,
                visionOnly = effectiveVisionOnly
            )

            val sceneResponse = cache.get(cacheKey) ?: run {
                // Stage 3: Single unified context-aware Gemini call
                val fresh = callGeminiScene(
                    targetBitmap = activeBitmap,
                    detectedBlocks = detectedBlocks,
                    settings = settings,
                    visionOnly = effectiveVisionOnly
                )
                if (fresh.matchedById.isNotEmpty() || fresh.extraDetections.isNotEmpty()) {
                    cache.put(cacheKey, fresh)
                }
                fresh
            }

            // Stage 4 & 5: Ink-cluster refinement, perimeter-verified inpainting & collision-free layout
            buildRenderedItems(
                activeBitmap = activeBitmap,
                activeScreenRect = activeScreenRect,
                detectedBlocks = detectedBlocks,
                sceneResponse = sceneResponse,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                settings = settings
            )
        } finally {
            if (activeBitmap !== fullScreenshot) {
                activeBitmap.recycle()
            }
        }
    }

    private fun prepareActiveContentBitmap(
        fullScreenshot: Bitmap,
        screenWidth: Int,
        screenHeight: Int,
        cropRectOnScreen: ScreenRect?
    ): Pair<Bitmap, ScreenRect> {
        if (cropRectOnScreen != null) {
            return cropFromScreenRect(fullScreenshot, cropRectOnScreen, screenWidth, screenHeight) to cropRectOnScreen
        }

        val safe = if (fullScreenshot.config == Bitmap.Config.HARDWARE) {
            fullScreenshot.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            fullScreenshot
        }

        val (activeTop, activeBottom) = OcrDetectionEngine.trimLetterboxRange(safe)
        val hasLetterbox = activeTop > 40 || (safe.height - activeBottom) > 40
        if (!hasLetterbox) {
            return safe to ScreenRect(0f, 0f, screenWidth.toFloat(), screenHeight.toFloat())
        }

        val activeH = (activeBottom - activeTop).coerceAtLeast(1)
        val cropped = Bitmap.createBitmap(safe, 0, activeTop, safe.width, activeH)
        if (safe !== fullScreenshot) safe.recycle()

        val fullH = fullScreenshot.height.coerceAtLeast(1).toFloat()
        val mappedRect = ScreenRect(
            left = 0f,
            top = (activeTop / fullH) * screenHeight,
            right = screenWidth.toFloat(),
            bottom = (activeBottom / fullH) * screenHeight
        )
        return cropped to mappedRect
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
                1280,
                78
            )
        } else {
            // Always keep missed-text rescue enabled across all contexts (handwritten notes, manga bubbles
            // with ♥/symbols, small reactions, art titles, memes) with crisp resolution for sharp Kanji.
            val densePage = detectedBlocks.size >= 5
            Triple(
                TranslationPromptEngine.buildHybridScenePrompt(
                    blocks = detectedBlocks,
                    source = settings.sourceLanguage,
                    target = settings.targetLanguage,
                    tone = settings.tone,
                    scanMissedArtText = true
                ),
                if (densePage) 896 else 1280,
                if (densePage) 68 else 76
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
        activeBitmap: Bitmap,
        activeScreenRect: ScreenRect,
        detectedBlocks: List<DetectedTextBlock>,
        sceneResponse: SceneTranslationResponse,
        screenWidth: Int,
        screenHeight: Int,
        settings: AppSettings
    ): List<RenderedTranslation> {
        val baseLeft = activeScreenRect.left
        val baseTop = activeScreenRect.top
        val baseW = activeScreenRect.width.coerceAtLeast(1f)
        val baseH = activeScreenRect.height.coerceAtLeast(1f)
        val bmpW = activeBitmap.width.coerceAtLeast(1).toFloat()
        val bmpH = activeBitmap.height.coerceAtLeast(1).toFloat()

        val occupiedBmpRects = ArrayList<ScreenRect>()

        val ocrRendered = detectedBlocks.mapNotNull { block ->
            val rawTr = sceneResponse.matchedById[block.id] ?: return@mapNotNull null
            val translated = TranslationPromptEngine.sanitizeTranslation(
                original = block.text,
                translated = rawTr,
                target = settings.targetLanguage
            )
            if (translated.isBlank()) return@mapNotNull null

            val analyzed = BackgroundInpaintEngine.analyzeAndInpaint(
                bitmap = activeBitmap,
                bmpRect = block.rect,
                rotationDeg = block.rotationDeg
            )
            val r = analyzed.refinedBmpRect
            occupiedBmpRects.add(r)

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

        val extraRendered = sceneResponse.extraDetections.mapNotNull { region ->
            val translated = TranslationPromptEngine.sanitizeTranslation(
                original = region.original,
                translated = region.translated,
                target = settings.targetLanguage
            )
            if (translated.isBlank()) return@mapNotNull null

            // Map Gemini 0..1000 box_2d directly onto activeBitmap coordinates
            val rawBmpRect = LayoutPlacementEngine.mapNormalizedRegionToScreen(
                region = region,
                screenWidth = activeBitmap.width,
                screenHeight = activeBitmap.height,
                cropRect = null
            )

            // Snap drifted Vision boxes on bright/handwritten paper directly onto nearby dark ink strokes
            val snappedBmpRect = VisionBoxRefiner.refineVisionRegion(
                bitmap = activeBitmap,
                box = rawBmpRect,
                occupiedRects = occupiedBmpRects
            )

            val analyzed = BackgroundInpaintEngine.analyzeAndInpaint(
                bitmap = activeBitmap,
                bmpRect = snappedBmpRect,
                rotationDeg = region.rotationDeg
            )
            val refined = analyzed.refinedBmpRect
            val finalScreenRect = ScreenRect(
                left = (baseLeft + (refined.left / bmpW) * baseW).coerceIn(0f, screenWidth - 16f),
                top = (baseTop + (refined.top / bmpH) * baseH).coerceIn(0f, screenHeight - 16f),
                right = (baseLeft + (refined.right / bmpW) * baseW).coerceIn(16f, screenWidth.toFloat()),
                bottom = (baseTop + (refined.bottom / bmpH) * baseH).coerceIn(16f, screenHeight.toFloat())
            )

            if (ocrRendered.any { overlapsSignificantly(it.rect, finalScreenRect) }) return@mapNotNull null
            occupiedBmpRects.add(refined)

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
