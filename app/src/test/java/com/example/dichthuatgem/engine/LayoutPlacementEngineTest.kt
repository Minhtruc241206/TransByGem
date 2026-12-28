package com.example.dichthuatgem.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutPlacementEngineTest {

    @Test
    fun `keeps Vietnamese upright within gentle tilt and never rotates 90 degrees sideways`() {
        assertEquals(0f, LayoutPlacementEngine.sanitizeRotationDeg(90f), 0.01f)
        assertEquals(0f, LayoutPlacementEngine.sanitizeRotationDeg(-88f), 0.01f)
        assertEquals(-12f, LayoutPlacementEngine.sanitizeRotationDeg(-12f), 0.01f)
    }

    @Test
    fun `resolves overlapping boxes without pushing text outside screen bounds`() {
        val a = RenderedTranslation(
            rect = ScreenRect(100f, 100f, 340f, 220f),
            original = "A",
            translated = "Cậu không có",
            fontSizePx = 28f,
            backgroundKind = BackgroundKind.COMPLEX_ARTWORK,
            style = TypographyStyle(0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xCC000000.toInt())
        )
        val b = RenderedTranslation(
            rect = ScreenRect(110f, 200f, 350f, 320f),
            original = "B",
            translated = "tình người à~!?",
            fontSizePx = 28f,
            backgroundKind = BackgroundKind.COMPLEX_ARTWORK,
            style = TypographyStyle(0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xCC000000.toInt())
        )

        val resolved = LayoutPlacementEngine.resolveCollisions(listOf(a, b), screenWidth = 1080, screenHeight = 2400)
        assertTrue(resolved[0].rect.bottom <= resolved[1].rect.top + 0.5f)
        assertTrue(resolved[0].rect.left >= 0f && resolved[1].rect.right <= 1080f)
    }

    @Test
    fun `auto fits font size cleanly without breaking normal words mid-word`() {
        val fontSize = LayoutPlacementEngine.computeAutoFitFontPx(
            text = "Mừng cậu về nhà, Yachiyo!",
            widthPx = 260f,
            heightPx = 110f,
            isUniformBubble = false
        )
        // "Yachiyo!" (8 chars) must fit unbroken inside 260px width
        assertTrue(8 * fontSize * 0.52f <= 260f)
        assertTrue(fontSize >= 14f)
    }

    @Test
    fun `shrinks font below 12px when needed using realistic wide-glyph measurement so narrow boxes never split words mid-letter`() {
        // Simulates narrow vertical narration box [ 朝方── ] (~46px wide x 180px tall) with "Sáng sớm"
        // Using a realistic TextMeasurer where "Sáng" is 2.65 * fontSize wide:
        // At 12px -> 31.8px fits; in a tighter 30px box, font must drop below 12px so "Sáng" never splits into "Sán/g"
        val realLikeMeasurer = TextMeasurer { word, fontPx, _ -> word.length * fontPx * 0.66f }
        val fontSize = LayoutPlacementEngine.computeAutoFitFontPx(
            text = "Sáng sớm",
            widthPx = 32f,
            heightPx = 160f,
            isUniformBubble = true,
            measurer = realLikeMeasurer
        )
        val measuredSang = realLikeMeasurer.measureWordWidth("Sáng", fontSize, bold = false)
        assertTrue(
            "Expected 'Sáng' ($measuredSang px at font $fontSize) to fit inside 32px box without splitting",
            measuredSang <= 32f * 0.94f
        )
    }
}
