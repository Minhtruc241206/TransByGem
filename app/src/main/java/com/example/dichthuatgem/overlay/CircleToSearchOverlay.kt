package com.example.dichthuatgem.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.dichthuatgem.gemini.GeminiClient
import com.example.dichthuatgem.ocr.MlKitTextDetector
import com.example.dichthuatgem.settings.LanguageOption
import com.example.dichthuatgem.settings.SettingsRepository
import com.example.dichthuatgem.settings.TranslationTone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

sealed interface ScreenshotState {
    data object Waiting : ScreenshotState
    data class Ready(val bitmap: Bitmap) : ScreenshotState
    data object Missing : ScreenshotState
}

@Composable
fun CircleToSearchOverlay(
    sessionId: Int,
    screenshotState: ScreenshotState,
    settingsRepository: SettingsRepository,
    onOpenAppSettings: () -> Unit,
    onOpenAssistantSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val settings by settingsRepository.settings.collectAsState()

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var overlayBoxes by remember(sessionId) { mutableStateOf<List<OverlayBox>>(emptyList()) }
    var selectedBox by remember(sessionId) { mutableStateOf<OverlayBox?>(null) }
    var showOriginal by remember(sessionId) { mutableStateOf(false) }
    var handwrittenVisionMode by remember(sessionId) { mutableStateOf(false) }
    var isTranslating by remember(sessionId) { mutableStateOf(false) }
    var activeSelectionRect by remember(sessionId) { mutableStateOf<PixelRect?>(null) }
    var errorMessage by remember(sessionId) { mutableStateOf<String?>(null) }
    var translationJob by remember(sessionId) { mutableStateOf<Job?>(null) }
    var autoTriggered by remember(sessionId) { mutableStateOf(false) }

    val dragPoints = remember(sessionId) { mutableStateListOf<Pair<Float, Float>>() }

    LaunchedEffect(sessionId) {
        translationJob?.cancel()
        overlayBoxes = emptyList()
        selectedBox = null
        showOriginal = false
        isTranslating = false
        activeSelectionRect = null
        errorMessage = null
        dragPoints.clear()
    }

    fun runTranslation(bitmap: Bitmap, cropRectOnScreen: PixelRect?) {
        val w = containerSize.width.takeIf { it > 0 } ?: bitmap.width
        val h = containerSize.height.takeIf { it > 0 } ?: bitmap.height

        translationJob?.cancel()
        errorMessage = null
        selectedBox = null
        showOriginal = false
        activeSelectionRect = cropRectOnScreen
        isTranslating = true

        translationJob = scope.launch {
            try {
                val targetBitmap = withContext(Dispatchers.Default) {
                    if (cropRectOnScreen == null) {
                        bitmap
                    } else {
                        cropBitmapFromScreenRect(bitmap, cropRectOnScreen, w, h)
                    }
                }

                val currentSettings = settingsRepository.settings.value

                // 1. Pixel-exact on-device OCR (skipped when user toggles ✍ Viết tay pure AI Vision mode)
                val ocrBlocks = if (handwrittenVisionMode) {
                    emptyList()
                } else {
                    MlKitTextDetector.detectBlocks(
                        bitmap = targetBitmap,
                        sourceLanguage = currentSettings.sourceLanguage
                    )
                }

                val newBoxes = if (ocrBlocks.isNotEmpty()) {
                    // 2a. Hybrid Mode: exact ML Kit boxes + Gemini AI soulful translation + handwritten rescue
                    val bundle = GeminiClient.translateWithExactBlocks(
                        bitmap = targetBitmap,
                        blocks = ocrBlocks,
                        settings = currentSettings
                    )
                    val translations = bundle.matchedById

                    withContext(Dispatchers.Default) {
                        val baseLeft = cropRectOnScreen?.left ?: 0f
                        val baseTop = cropRectOnScreen?.top ?: 0f
                        val baseW = cropRectOnScreen?.width ?: w.toFloat()
                        val baseH = cropRectOnScreen?.height ?: h.toFloat()
                        val bmpW = targetBitmap.width.coerceAtLeast(1).toFloat()
                        val bmpH = targetBitmap.height.coerceAtLeast(1).toFloat()

                        val mappedOcr = ocrBlocks.mapNotNull { block ->
                            val tr = translations[block.id] ?: return@mapNotNull null

                            val isVert = block.isVertical ||
                                (!tr.isBubble && block.rect.height > block.rect.width * 2.5f && block.rect.width < 110f)
                            val rotDeg = if (isVert) 90f else block.rotationDeg

                            val seedBox = OverlayBox(
                                rect = block.rect,
                                isBubble = tr.isBubble,
                                original = block.text,
                                translated = tr.translated,
                                fontSizePx = 24f,
                                rotationDeg = rotDeg,
                                isVertical = isVert
                            )
                            val colored = BitmapColorSampler.enrichColors(targetBitmap, listOf(seedBox)).first()

                            val expandedBmpRect = BitmapColorSampler.expandInsideUniformBackground(
                                bitmap = targetBitmap,
                                rect = block.rect,
                                bgArgb = colored.backgroundArgb,
                                isBubble = tr.isBubble
                            )

                            val screenRect = PixelRect(
                                left = (baseLeft + (expandedBmpRect.left / bmpW) * baseW).coerceIn(0f, w - 16f),
                                top = (baseTop + (expandedBmpRect.top / bmpH) * baseH).coerceIn(0f, h - 16f),
                                right = (baseLeft + (expandedBmpRect.right / bmpW) * baseW).coerceIn(16f, w.toFloat()),
                                bottom = (baseTop + (expandedBmpRect.bottom / bmpH) * baseH).coerceIn(16f, h.toFloat())
                            )

                            val layoutW = if (isVert) screenRect.height else screenRect.width
                            val layoutH = if (isVert) screenRect.width else screenRect.height

                            OverlayBox(
                                rect = screenRect,
                                isBubble = tr.isBubble,
                                original = block.text,
                                translated = tr.translated,
                                fontSizePx = BubbleLayoutCalculator.calculateOptimalFontSizePx(
                                    text = tr.translated,
                                    boxWidthPx = layoutW,
                                    boxHeightPx = layoutH,
                                    isBubble = tr.isBubble
                                ),
                                backgroundArgb = colored.backgroundArgb,
                                textArgb = colored.textArgb,
                                rotationDeg = rotDeg,
                                isVertical = isVert,
                                blurPatch = colored.blurPatch,
                                strokeArgb = colored.strokeArgb
                            )
                        }

                        // Rescued handwritten / slanted lines that ML Kit missed!
                        val rescuedHandwritten = if (bundle.extraRegions.isNotEmpty()) {
                            val rawExtra = bundle.extraRegions.map { region ->
                                BubbleLayoutCalculator.mapRegionToScreen(
                                    region = region,
                                    screenWidth = w,
                                    screenHeight = h,
                                    cropRect = cropRectOnScreen
                                )
                            }
                            sampleColorsInScreenSpace(bitmap, rawExtra, w, h)
                                .filter { extra -> mappedOcr.none { rectsIntersect(it.rect, extra.rect) } }
                        } else {
                            emptyList()
                        }

                        val allNew = mappedOcr + rescuedHandwritten

                        val combined = if (cropRectOnScreen == null) {
                            allNew
                        } else {
                            val preserved = overlayBoxes.filter { existing ->
                                !rectsIntersect(existing.rect, cropRectOnScreen)
                            }
                            preserved + allNew
                        }
                        BubbleLayoutCalculator.resolveOverlaps(combined)
                    }
                } else {
                    // 2b. Fallback for stylized brush art / unreadable scripts: pure Gemini Vision box_2d
                    val regions = GeminiClient.translateBitmap(targetBitmap, currentSettings)
                    withContext(Dispatchers.Default) {
                        val rawMapped = regions.map { region ->
                            BubbleLayoutCalculator.mapRegionToScreen(
                                region = region,
                                screenWidth = w,
                                screenHeight = h,
                                cropRect = cropRectOnScreen
                            )
                        }
                        val colorSampled = sampleColorsInScreenSpace(bitmap, rawMapped, w, h)
                        val combined = if (cropRectOnScreen == null) {
                            colorSampled
                        } else {
                            val preserved = overlayBoxes.filter { existing ->
                                !rectsIntersect(existing.rect, cropRectOnScreen)
                            }
                            preserved + colorSampled
                        }
                        BubbleLayoutCalculator.resolveOverlaps(combined)
                    }
                }

                if (targetBitmap !== bitmap) {
                    targetBitmap.recycle()
                }

                overlayBoxes = newBoxes
                if (newBoxes.isEmpty()) {
                    errorMessage = "Không phát hiện chữ cần dịch trong vùng đã chọn."
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                errorMessage = e.message ?: "Đã xảy ra lỗi khi gọi Gemini AI."
            } finally {
                isTranslating = false
                activeSelectionRect = null
            }
        }
    }

    // Auto-trigger full-screen translation immediately once screenshot & layout are ready (zero extra tap!)
    LaunchedEffect(sessionId, screenshotState, containerSize) {
        if (!autoTriggered &&
            screenshotState is ScreenshotState.Ready &&
            containerSize.width > 0 &&
            settingsRepository.settings.value.apiKey.isNotBlank()
        ) {
            autoTriggered = true
            runTranslation(screenshotState.bitmap, cropRectOnScreen = null)
        }
    }

    val auroraBrush = remember {
        Brush.linearGradient(
            colors = listOf(
                Color(0xFF4285F4),
                Color(0xFF9B72CB),
                Color(0xFFD96570),
                Color(0xFF34A853)
            )
        )
    }

    val tightOverlayTextStyle = remember {
        TextStyle(
            platformStyle = PlatformTextStyle(includeFontPadding = false)
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xAA0A0D14))
            .onSizeChanged { containerSize = it }
    ) {
        when (screenshotState) {
            is ScreenshotState.Waiting -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = Color(0xEE161A26)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.5.dp,
                                color = Color(0xFF7CACF8)
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Text(
                                text = "Đang chụp màn hình...",
                                color = Color.White,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            is ScreenshotState.Missing -> {
                MissingScreenshotCard(
                    onOpenAssistantSettings = onOpenAssistantSettings,
                    onOpenAppSettings = onOpenAppSettings,
                    onDismiss = onDismiss,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                )
            }

            is ScreenshotState.Ready -> {
                val bitmap = screenshotState.bitmap
                val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }

                // 1. Frozen Screen Capture
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "Ảnh màn hình cần dịch",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                )

                // 2. Circle-to-Search Gesture Canvas
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(bitmap, sessionId) {
                            detectDragGestures(
                                onDragStart = { start ->
                                    selectedBox = null
                                    dragPoints.clear()
                                    dragPoints.add(start.x to start.y)
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    dragPoints.add(change.position.x to change.position.y)
                                },
                                onDragCancel = {
                                    dragPoints.clear()
                                },
                                onDragEnd = {
                                    val pointsCopy = dragPoints.toList()
                                    dragPoints.clear()
                                    val w = containerSize.width.takeIf { it > 0 } ?: bitmap.width
                                    val h = containerSize.height.takeIf { it > 0 } ?: bitmap.height
                                    val bounds = CircleSelectionGeometry.computeSelectionBounds(
                                        points = pointsCopy,
                                        screenWidth = w,
                                        screenHeight = h
                                    )
                                    if (bounds != null) {
                                        runTranslation(bitmap, bounds)
                                    }
                                }
                            )
                        }
                ) {
                    drawRect(
                        brush = auroraBrush,
                        style = Stroke(width = 5.dp.toPx()),
                        alpha = 0.6f
                    )

                    if (dragPoints.size >= 2) {
                        val path = Path().apply {
                            moveTo(dragPoints[0].first, dragPoints[0].second)
                            for (i in 1 until dragPoints.size) {
                                lineTo(dragPoints[i].first, dragPoints[i].second)
                            }
                        }
                        drawPath(
                            path = path,
                            color = Color.White.copy(alpha = 0.45f),
                            style = Stroke(
                                width = 12.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                        drawPath(
                            path = path,
                            brush = auroraBrush,
                            style = Stroke(
                                width = 5.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                    }

                    activeSelectionRect?.let { sel ->
                        drawRoundRect(
                            brush = auroraBrush,
                            topLeft = Offset(sel.left, sel.top),
                            size = Size(sel.width, sel.height),
                            cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
                            style = Stroke(width = 3.dp.toPx())
                        )
                    }
                }

                // 3. Google-Style Feathered Blur Inpainting + Rotated / Vertical / Halo Text Overlay
                if (!showOriginal) {
                    overlayBoxes.forEach { box ->
                        val layoutWidthPx = if (box.isVertical) box.rect.height else box.rect.width
                        val layoutHeightPx = if (box.isVertical) box.rect.width else box.rect.height
                        val offsetX = (box.rect.centerX - layoutWidthPx * 0.5f).roundToInt()
                        val offsetY = (box.rect.centerY - layoutHeightPx * 0.5f).roundToInt()

                        val boxWidthDp = with(density) { layoutWidthPx.toDp() }
                        val boxHeightDp = with(density) { layoutHeightPx.toDp() }
                        val fontSp = with(density) { box.fontSizePx.toSp() }
                        val lineHeightSp = with(density) { (box.fontSizePx * 1.13f).toSp() }

                        val maskShape = when {
                            box.blurPatch != null -> RoundedCornerShape(10.dp)
                            box.isBubble -> RoundedCornerShape(percent = 18)
                            else -> RoundedCornerShape(2.dp)
                        }

                        val alignCenter = box.isBubble ||
                            box.blurPatch != null ||
                            box.isVertical ||
                            (layoutWidthPx < 360f && !box.translated.contains('\n'))

                        Box(
                            modifier = Modifier
                                .offset { IntOffset(offsetX, offsetY) }
                                .size(width = boxWidthDp, height = boxHeightDp)
                                .graphicsLayer {
                                    rotationZ = box.rotationDeg
                                }
                                .clip(maskShape)
                                .clipToBounds()
                                .then(
                                    if (box.blurPatch == null) {
                                        Modifier.background(Color(box.backgroundArgb))
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable { selectedBox = box }
                        ) {
                            // Soft feathered Gaussian blur patch for complex illustration backgrounds
                            box.blurPatch?.let { patch ->
                                val patchImg = remember(patch) { patch.asImageBitmap() }
                                Image(
                                    bitmap = patchImg,
                                    contentDescription = null,
                                    contentScale = ContentScale.FillBounds,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 2.dp, vertical = 0.5.dp),
                                contentAlignment = if (alignCenter) Alignment.Center else Alignment.CenterStart
                            ) {
                                // Contrasting halo outline underlay on complex artwork backgrounds
                                box.strokeArgb?.let { haloArgb ->
                                    Text(
                                        text = box.translated,
                                        style = tightOverlayTextStyle.copy(
                                            drawStyle = Stroke(
                                                width = (box.fontSizePx * 0.14f).coerceIn(2.2f, 6.5f),
                                                join = StrokeJoin.Round,
                                                cap = StrokeCap.Round
                                            )
                                        ),
                                        color = Color(haloArgb),
                                        fontSize = fontSp,
                                        lineHeight = lineHeightSp,
                                        fontWeight = FontWeight.Bold,
                                        textAlign = if (alignCenter) TextAlign.Center else TextAlign.Start,
                                        overflow = TextOverflow.Clip
                                    )
                                }

                                Text(
                                    text = box.translated,
                                    style = tightOverlayTextStyle,
                                    color = Color(box.textArgb),
                                    fontSize = fontSp,
                                    lineHeight = lineHeightSp,
                                    fontWeight = if (box.isBubble || box.blurPatch != null) {
                                        FontWeight.Bold
                                    } else {
                                        FontWeight.SemiBold
                                    },
                                    textAlign = if (alignCenter) TextAlign.Center else TextAlign.Start,
                                    overflow = TextOverflow.Clip
                                )
                            }
                        }
                    }
                }

                // 4. Top Hint Pill
                val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                AnimatedVisibility(
                    visible = overlayBoxes.isEmpty() && !isTranslating,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = topInset + 12.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xD9141824),
                        shadowElevation = 6.dp
                    ) {
                        Text(
                            text = "✨ Khoanh vùng để dịch • hoặc bấm Dịch ngay bên dưới",
                            color = Color(0xFFE8EAED),
                            fontSize = with(density) { 12.5.dp.toSp() },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }

        // 5. Bottom Controls, Detail Sheet & Error Banner
        val bottomNavPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(
                    start = 12.dp,
                    end = 12.dp,
                    bottom = bottomNavPadding + 10.dp
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            selectedBox?.let { detail ->
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xF5181C28),
                    tonalElevation = 8.dp,
                    shadowElevation = 10.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (detail.isBubble) "💬 Lời thoại" else "📝 Bản dịch",
                                color = Color(0xFF8AB4F8),
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(
                                    onClick = { copyToClipboard(context, detail.translated) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text("Sao chép", color = Color(0xFFA8C7FA))
                                }
                                TextButton(
                                    onClick = { selectedBox = null },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text("Đóng", color = Color(0xFF9AA0A6))
                                }
                            }
                        }
                        Text(
                            text = detail.translated,
                            color = Color.White,
                            fontWeight = FontWeight.Medium
                        )
                        if (detail.original.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Gốc: ${detail.original}",
                                color = Color(0xFFBDC1C6)
                            )
                        }
                    }
                }
            }

            errorMessage?.let { err ->
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xF23B1820),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = err,
                            color = Color(0xFFFFD8DF),
                            modifier = Modifier.weight(1f)
                        )
                        if (settings.apiKey.isBlank()) {
                            TextButton(onClick = onOpenAppSettings) {
                                Text("Cài đặt", color = Color(0xFFFFB4C0), fontWeight = FontWeight.Bold)
                            }
                        } else {
                            TextButton(onClick = { errorMessage = null }) {
                                Text("Ẩn", color = Color(0xFFFFB4C0))
                            }
                        }
                    }
                }
            }

            if (screenshotState is ScreenshotState.Ready) {
                BottomTranslateDock(
                    settings = settings,
                    hasTranslations = overlayBoxes.isNotEmpty(),
                    showOriginal = showOriginal,
                    handwrittenVisionMode = handwrittenVisionMode,
                    isTranslating = isTranslating,
                    onSelectModel = { settingsRepository.selectModel(it) },
                    onSelectTone = { settingsRepository.setTone(it) },
                    onToggleHandwrittenMode = { handwrittenVisionMode = !handwrittenVisionMode },
                    onSelectSource = { src ->
                        settingsRepository.setLanguages(src, settings.targetLanguage)
                    },
                    onSelectTarget = { tgt ->
                        settingsRepository.setLanguages(settings.sourceLanguage, tgt)
                    },
                    onSwapLanguages = { settingsRepository.swapLanguages() },
                    onToggleOriginal = { showOriginal = !showOriginal },
                    onClearBoxes = {
                        overlayBoxes = emptyList()
                        selectedBox = null
                        errorMessage = null
                    },
                    onOpenSettings = onOpenAppSettings,
                    onTranslateFullScreen = {
                        if (isTranslating) {
                            translationJob?.cancel()
                            isTranslating = false
                            activeSelectionRect = null
                        } else {
                            runTranslation(screenshotState.bitmap, cropRectOnScreen = null)
                        }
                    },
                    onDismiss = onDismiss
                )
            }
        }
    }
}

@Composable
private fun BottomTranslateDock(
    settings: com.example.dichthuatgem.settings.AppSettings,
    hasTranslations: Boolean,
    showOriginal: Boolean,
    handwrittenVisionMode: Boolean,
    isTranslating: Boolean,
    onSelectModel: (String) -> Unit,
    onSelectTone: (TranslationTone) -> Unit,
    onToggleHandwrittenMode: () -> Unit,
    onSelectSource: (LanguageOption) -> Unit,
    onSelectTarget: (LanguageOption) -> Unit,
    onSwapLanguages: () -> Unit,
    onToggleOriginal: () -> Unit,
    onClearBoxes: () -> Unit,
    onOpenSettings: () -> Unit,
    onTranslateFullScreen: () -> Unit,
    onDismiss: () -> Unit
) {
    var showModelMenu by remember { mutableStateOf(false) }
    var showToneMenu by remember { mutableStateOf(false) }
    var showSourceMenu by remember { mutableStateOf(false) }
    var showTargetMenu by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = Color(0xF2131722),
        shadowElevation = 14.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top compact row: scrollable Model + Tone chips on left, Original / Clear / Gear Settings / Close on right
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState())
                ) {
                    Box {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFF22293A),
                            modifier = Modifier.clickable { showModelMenu = true }
                        ) {
                            Text(
                                text = "⚡ ${settings.selectedModel.removePrefix("gemini-")} ▾",
                                color = Color(0xFFA8C7FA),
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showModelMenu,
                            onDismissRequest = { showModelMenu = false }
                        ) {
                            settings.availableModels.forEach { modelId ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (modelId == settings.selectedModel) "✓ $modelId" else modelId,
                                            fontWeight = if (modelId == settings.selectedModel) FontWeight.Bold else FontWeight.Normal
                                        )
                                    },
                                    onClick = {
                                        onSelectModel(modelId)
                                        showModelMenu = false
                                    }
                                )
                            }
                        }
                    }

                    Box {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFF22293A),
                            modifier = Modifier.clickable { showToneMenu = true }
                        ) {
                            Text(
                                text = "🎭 ${settings.tone.shortLabel} ▾",
                                color = Color(0xFFD7AEFB),
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showToneMenu,
                            onDismissRequest = { showToneMenu = false }
                        ) {
                            TranslationTone.entries.forEach { tone ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (tone == settings.tone) "✓ ${tone.title}" else tone.title
                                        )
                                    },
                                    onClick = {
                                        onSelectTone(tone)
                                        showToneMenu = false
                                    }
                                )
                            }
                        }
                    }

                    // 1-tap toggle for handwritten / slanted fanart pages (pure Gemini Vision)
                    Surface(
                        shape = CircleShape,
                        color = if (handwrittenVisionMode) Color(0xFF4C3375) else Color(0xFF22293A),
                        modifier = Modifier.clickable { onToggleHandwrittenMode() }
                    ) {
                        Text(
                            text = if (handwrittenVisionMode) "✍ Viết tay ✓" else "✍ Viết tay",
                            color = if (handwrittenVisionMode) Color(0xFFF3D8FF) else Color(0xFFBDC1C6),
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(6.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (hasTranslations) {
                        Surface(
                            shape = CircleShape,
                            color = if (showOriginal) Color(0xFF394457) else Color(0xFF253042),
                            modifier = Modifier.clickable { onToggleOriginal() }
                        ) {
                            Text(
                                text = if (showOriginal) "Dịch" else "Gốc",
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFF253042),
                            modifier = Modifier.clickable { onClearBoxes() }
                        ) {
                            Text(
                                text = "↺",
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                            )
                        }
                    }
                    // Gear button to open MainActivity Settings anytime even when 1-tap instant launch is active!
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF253042),
                        modifier = Modifier.clickable { onOpenSettings() }
                    ) {
                        Text(
                            text = "⚙",
                            color = Color(0xFFD2E3FC),
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF2C3242),
                        modifier = Modifier.clickable { onDismiss() }
                    ) {
                        Text(
                            text = "✕",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            // Bottom main bar: [ Source ⇄ Target ] + [ ✨ Dịch ngay ]
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF1E2433),
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        Box {
                            Text(
                                text = settings.sourceLanguage.displayName,
                                color = Color.White,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { showSourceMenu = true }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                            DropdownMenu(
                                expanded = showSourceMenu,
                                onDismissRequest = { showSourceMenu = false }
                            ) {
                                LanguageOption.entries.forEach { lang ->
                                    DropdownMenuItem(
                                        text = { Text(lang.displayName) },
                                        onClick = {
                                            onSelectSource(lang)
                                            showSourceMenu = false
                                        }
                                    )
                                }
                            }
                        }

                        Text(
                            text = "⇄",
                            color = Color(0xFF8AB4F8),
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { onSwapLanguages() }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )

                        Box {
                            Text(
                                text = settings.targetLanguage.displayName,
                                color = Color(0xFF8AB4F8),
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { showTargetMenu = true }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                            DropdownMenu(
                                expanded = showTargetMenu,
                                onDismissRequest = { showTargetMenu = false }
                            ) {
                                LanguageOption.entries.filter { it.canBeTarget }.forEach { lang ->
                                    DropdownMenuItem(
                                        text = { Text(lang.displayName) },
                                        onClick = {
                                            onSelectTarget(lang)
                                            showTargetMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = onTranslateFullScreen,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isTranslating) Color(0xFF4A3348) else Color(0xFF4C8DF6),
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 11.dp)
                ) {
                    if (isTranslating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Hủy", fontWeight = FontWeight.SemiBold)
                    } else {
                        Text("✨ Dịch ngay", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun MissingScreenshotCard(
    onOpenAssistantSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color(0xF5191D2B),
        shadowElevation = 12.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Chưa nhận được ảnh màn hình",
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Hãy kiểm tra nhanh 2 mục sau:\n" +
                    "1. Trong mục Trợ lý kỹ thuật số mặc định, nhớ BẬT công tắc \"Sử dụng ảnh chụp màn hình\" (Use screenshot).\n" +
                    "2. Ứng dụng đang mở không khóa chụp màn hình bảo mật (ví dụ app ngân hàng hoặc tab ẩn danh).",
                color = Color(0xFFD2D6DC)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onOpenAppSettings) {
                    Text("⚙ Cài đặt App", color = Color(0xFFA8C7FA))
                }
                Spacer(modifier = Modifier.width(6.dp))
                OutlinedButton(onClick = onDismiss) {
                    Text("Đóng", color = Color.White)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(onClick = onOpenAssistantSettings) {
                    Text("Trợ lý")
                }
            }
        }
    }
}

private fun cropBitmapFromScreenRect(
    bitmap: Bitmap,
    screenRect: PixelRect,
    screenW: Int,
    screenH: Int
): Bitmap {
    val scaleX = bitmap.width.toFloat() / screenW.coerceAtLeast(1).toFloat()
    val scaleY = bitmap.height.toFloat() / screenH.coerceAtLeast(1).toFloat()

    val x = (screenRect.left * scaleX).toInt().coerceIn(0, bitmap.width - 1)
    val y = (screenRect.top * scaleY).toInt().coerceIn(0, bitmap.height - 1)
    val right = (screenRect.right * scaleX).toInt().coerceIn(x + 1, bitmap.width)
    val bottom = (screenRect.bottom * scaleY).toInt().coerceIn(y + 1, bitmap.height)

    return Bitmap.createBitmap(bitmap, x, y, (right - x).coerceAtLeast(1), (bottom - y).coerceAtLeast(1))
}

private fun sampleColorsInScreenSpace(
    bitmap: Bitmap,
    boxes: List<OverlayBox>,
    screenW: Int,
    screenH: Int
): List<OverlayBox> {
    val scaleX = bitmap.width.toFloat() / screenW.coerceAtLeast(1).toFloat()
    val scaleY = bitmap.height.toFloat() / screenH.coerceAtLeast(1).toFloat()

    val scaledToBitmap = boxes.map { box ->
        box.copy(
            rect = PixelRect(
                left = box.rect.left * scaleX,
                top = box.rect.top * scaleY,
                right = box.rect.right * scaleX,
                bottom = box.rect.bottom * scaleY
            )
        )
    }
    val colored = BitmapColorSampler.enrichColors(bitmap, scaledToBitmap)
    return boxes.mapIndexed { idx, originalBox ->
        originalBox.copy(
            backgroundArgb = colored[idx].backgroundArgb,
            textArgb = colored[idx].textArgb,
            blurPatch = colored[idx].blurPatch,
            strokeArgb = colored[idx].strokeArgb
        )
    }
}

private fun rectsIntersect(a: PixelRect, b: PixelRect): Boolean {
    val overlapX = min(a.right, b.right) - max(a.left, b.left)
    val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)
    return overlapX > 8f && overlapY > 8f
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("DichThuatGEM", text))
    Toast.makeText(context, "Đã sao chép bản dịch", Toast.LENGTH_SHORT).show()
}
