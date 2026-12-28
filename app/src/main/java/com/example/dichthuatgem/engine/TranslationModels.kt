package com.example.dichthuatgem.engine

import android.graphics.Bitmap
import com.example.dichthuatgem.settings.LanguageOption
import com.example.dichthuatgem.settings.TranslationTone

data class Rgb(val r: Int, val g: Int, val b: Int) {
    val luminance: Double get() = 0.299 * r + 0.587 * g + 0.114 * b
    val saturation: Int get() = maxOf(r, g, b) - minOf(r, g, b)
}

data class ScreenRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(1f)
    val height: Float get() = (bottom - top).coerceAtLeast(1f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

data class RawDetectedLine(
    val rect: ScreenRect,
    val text: String,
    val rotationDeg: Float = 0f
)

data class DetectedTextBlock(
    val id: Int,
    val rect: ScreenRect,
    val text: String,
    val rotationDeg: Float = 0f
)

data class ExtraVisionRegion(
    val ymin: Int,
    val xmin: Int,
    val ymax: Int,
    val xmax: Int,
    val rotationDeg: Float = 0f,
    val original: String = "",
    val translated: String
)

data class SceneTranslationResponse(
    val matchedById: Map<Int, String>,
    val extraDetections: List<ExtraVisionRegion>
)

enum class BackgroundKind {
    /** Verified flat uniform outer perimeter (e.g. closed white comic speech bubble or solid card). */
    UNIFORM_SURFACE,
    /** Multi-color anime/manga artwork, video frame, gradient, or character background. */
    COMPLEX_ARTWORK
}

data class TypographyStyle(
    val textArgb: Int,
    val surfaceArgb: Int,
    val haloArgb: Int? = null
)

data class RenderedTranslation(
    val rect: ScreenRect,
    val original: String,
    val translated: String,
    val fontSizePx: Float,
    val backgroundKind: BackgroundKind,
    val style: TypographyStyle,
    val rotationDeg: Float = 0f,
    val inpaintPatch: Bitmap? = null
)

data class CacheKey(
    val imageFingerprint: Long,
    val sourceLang: LanguageOption,
    val targetLang: LanguageOption,
    val tone: TranslationTone,
    val model: String,
    val visionOnly: Boolean
)
