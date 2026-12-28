package com.example.dichthuatgem.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundInpaintEngineTest {

    @Test
    fun `rejects solid white sticker when outer perimeter ring spans anime clothing and artwork`() {
        // Simulates "おかえり、ヤチヨ!" over pink jacket + black shirt + hair + white highlights
        val outerRing = List(10) { Rgb(232, 130, 175) } + // pink jacket
            List(10) { Rgb(42, 44, 52) } +                // dark shirt
            List(8) { Rgb(245, 244, 248) } +              // white hair/collar
            List(8) { Rgb(160, 145, 210) }                // purple sleeve

        val kind = BackgroundInpaintEngine.classifyBackground(outerRing)
        assertEquals(BackgroundKind.COMPLEX_ARTWORK, kind)
    }

    @Test
    fun `detects true uniform speech bubble when outer ring is consistently solid white`() {
        val uniformWhiteRing = List(34) { Rgb(254, 254, 255) } + List(2) { Rgb(244, 244, 246) }
        val kind = BackgroundInpaintEngine.classifyBackground(uniformWhiteRing)
        assertEquals(BackgroundKind.UNIFORM_SURFACE, kind)
    }

    @Test
    fun `extracts vibrant coral-pink anime subtitle ink color over dark room background`() {
        // Simulates "人の心 / ないの〜!?" coral-pink letters over dark teal anime room
        val bg = Rgb(42, 62, 68)
        val interiorSamples = List(28) { Rgb(44, 64, 70) } +
            List(16) { Rgb(250, 148, 132) } // coral-pink text fill

        val style = BackgroundInpaintEngine.chooseTypographyStyle(
            interiorSamples = interiorSamples,
            backgroundRgb = bg,
            isComplexArt = true
        )

        val r = (style.textArgb shr 16) and 0xFF
        val g = (style.textArgb shr 8) and 0xFF
        val b = style.textArgb and 0xFF
        assertTrue("Expected warm coral/light ink over dark room, got ($r,$g,$b)", r >= 220 && g >= 130)
        assertTrue("Complex art text must include contrast halo stroke", style.haloArgb != null)
    }
}
