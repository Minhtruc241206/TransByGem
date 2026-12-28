package com.example.dichthuatgem.overlay

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.dichthuatgem.engine.BackgroundKind
import com.example.dichthuatgem.engine.RenderedTranslation
import kotlin.math.roundToInt

/**
 * Seamless Google-Translate-style overlay layer:
 * - On complex anime/artwork/video: draws ONLY the elliptically feathered blur-inpaint patch
 *   (no solid stickers, no rectangular borders) + vivid original-matched text with subtle halo & shadow.
 * - On verified flat uniform bubbles/cards: cleanly erases text strictly inside the flat surface.
 */
@Composable
fun TranslationOverlayLayer(
    items: List<RenderedTranslation>,
    onSelectItem: (RenderedTranslation) -> Unit
) {
    val density = LocalDensity.current
    val baseTextStyle = remember {
        TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false))
    }

    items.forEach { item ->
        val isComplexArt = item.backgroundKind == BackgroundKind.COMPLEX_ARTWORK
        val patch = item.inpaintPatch

        // 1. Feathered blur-inpaint patch (drawn slightly wider for soft edge bleed, zero hard clip!)
        if (isComplexArt && patch != null) {
            val patchW = item.rect.width * 1.12f
            val patchH = item.rect.height * 1.16f
            val patchOffsetX = (item.rect.centerX - patchW * 0.5f).roundToInt()
            val patchOffsetY = (item.rect.centerY - patchH * 0.5f).roundToInt()
            val patchWDp = with(density) { patchW.toDp() }
            val patchHDp = with(density) { patchH.toDp() }
            val patchImg = remember(patch) { patch.asImageBitmap() }

            Image(
                bitmap = patchImg,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .offset { IntOffset(patchOffsetX, patchOffsetY) }
                    .size(width = patchWDp, height = patchHDp)
                    .graphicsLayer { rotationZ = item.rotationDeg }
            )
        }

        // 2. Crisp Vietnamese Typography Box
        val wPx = item.rect.width
        val hPx = item.rect.height
        val offsetX = (item.rect.centerX - wPx * 0.5f).roundToInt()
        val offsetY = (item.rect.centerY - hPx * 0.5f).roundToInt()
        val wDp = with(density) { wPx.toDp() }
        val hDp = with(density) { hPx.toDp() }
        val fontSp = with(density) { item.fontSizePx.toSp() }
        val lineHeightSp = with(density) { (item.fontSizePx * 1.13f).toSp() }

        val alignCenter = isComplexArt || (wPx < 360f && !item.translated.contains('\n'))
        val hPad = if (wPx < 84f) 1.dp else 2.dp

        Box(
            modifier = Modifier
                .offset { IntOffset(offsetX, offsetY) }
                .size(width = wDp, height = hDp)
                .graphicsLayer { rotationZ = item.rotationDeg }
                .then(
                    if (!isComplexArt) {
                        Modifier
                            .clip(RoundedCornerShape(percent = 14))
                            .clipToBounds()
                            .background(Color(item.style.surfaceArgb))
                    } else {
                        Modifier.clipToBounds()
                    }
                )
                .clickable { onSelectItem(item) }
                .padding(horizontal = hPad, vertical = 0.5.dp),
            contentAlignment = if (alignCenter) Alignment.Center else Alignment.CenterStart
        ) {
            // Subtle contrasting outline halo for artwork/video legibility
            item.style.haloArgb?.let { halo ->
                Text(
                    text = item.translated,
                    style = baseTextStyle.copy(
                        drawStyle = Stroke(
                            width = (item.fontSizePx * 0.13f).coerceIn(2.0f, 5.5f),
                            join = StrokeJoin.Round,
                            cap = StrokeCap.Round
                        )
                    ),
                    color = Color(halo),
                    fontSize = fontSp,
                    lineHeight = lineHeightSp,
                    fontWeight = FontWeight.Bold,
                    textAlign = if (alignCenter) TextAlign.Center else TextAlign.Start,
                    overflow = TextOverflow.Clip
                )
            }

            val shadow = if (isComplexArt && item.style.haloArgb != null) {
                Shadow(
                    color = Color(item.style.haloArgb).copy(alpha = 0.55f),
                    offset = Offset(0f, 1.5f),
                    blurRadius = 4f
                )
            } else {
                null
            }

            Text(
                text = item.translated,
                style = if (shadow != null) baseTextStyle.copy(shadow = shadow) else baseTextStyle,
                color = Color(item.style.textArgb),
                fontSize = fontSp,
                lineHeight = lineHeightSp,
                fontWeight = if (isComplexArt) FontWeight.Bold else FontWeight.SemiBold,
                textAlign = if (alignCenter) TextAlign.Center else TextAlign.Start,
                overflow = TextOverflow.Clip
            )
        }
    }
}
