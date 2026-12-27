package com.example.dichthuatgem.overlay

import com.example.dichthuatgem.gemini.TranslatedRegion
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleLayoutCalculatorTest {

    @Test
    fun `maps crop coordinates back into full screen pixel bounds accurately`() {
        val item = TranslatedRegion(
            ymin = 100,
            xmin = 200,
            ymax = 500,
            xmax = 700,
            isBubble = true,
            original = "Hello there!",
            translated = "Chào đằng ấy nhé!"
        )
        val cropBounds = PixelRect(left = 100f, top = 400f, right = 600f, bottom = 900f)

        val mapped = BubbleLayoutCalculator.mapRegionToScreen(
            region = item,
            screenWidth = 1080,
            screenHeight = 2400,
            cropRect = cropBounds
        )

        // Inside 500x500 crop starting at (100, 400):
        // x: 100 + 0.2*500 = 200 .. 100 + 0.7*500 = 450 (must cover full original text bounds, not shrink inward!)
        assertTrue(mapped.rect.left <= 200f)
        assertTrue(mapped.rect.right >= 450f)
        assertTrue(mapped.rect.top <= 450f)
        assertTrue(mapped.rect.bottom >= 650f)
    }

    @Test
    fun `resolves overlapping boxes so adjacent bubbles never encroach on each other`() {
        val boxA = OverlayBox(
            rect = PixelRect(100f, 100f, 320f, 260f),
            isBubble = true,
            original = "Hey!",
            translated = "Này!",
            fontSizePx = 28f
        )
        val boxB = OverlayBox(
            rect = PixelRect(290f, 110f, 520f, 260f),
            isBubble = true,
            original = "Wait up!",
            translated = "Đợi tớ với!",
            fontSizePx = 28f
        )

        val resolved = BubbleLayoutCalculator.resolveOverlaps(listOf(boxA, boxB))
        val first = resolved[0].rect
        val second = resolved[1].rect

        assertFalseOverlap(first, second)
    }

    @Test
    fun `auto fits font size smaller for longer dialogue inside tight speech bubble`() {
        val shortSize = BubbleLayoutCalculator.calculateOptimalFontSizePx(
            text = "Ừ, đi thôi!",
            boxWidthPx = 180f,
            boxHeightPx = 120f,
            isBubble = true
        )
        val longSize = BubbleLayoutCalculator.calculateOptimalFontSizePx(
            text = "Khoan đã, nếu chúng ta cứ thế xông vào bây giờ thì chắc chắn sẽ rơi vào bẫy của bọn chúng mất!",
            boxWidthPx = 180f,
            boxHeightPx = 120f,
            isBubble = true
        )

        assertTrue("Long text ($longSize) should shrink below short text ($shortSize)", longSize < shortSize)
        assertTrue("Font size stays legible and fills bubble nicely", longSize >= 15f)
    }

    @Test
    fun `dominant background picker snaps white comic bubble instead of orange table edge or black ink`() {
        val pixels = buildList {
            // 14 white bubble interior pixels
            repeat(14) { add(Triple(253, 252, 254)) }
            // 5 black text ink pixels
            repeat(5) { add(Triple(18, 20, 22)) }
            // 4 orange kotatsu table pixels near edge
            repeat(4) { add(Triple(235, 175, 110)) }
        }

        val (r, g, b) = BubbleLayoutCalculator.pickSeamlessBackgroundRgb(pixels)
        assertTrue("Expected clean white background, got ($r,$g,$b)", r >= 248 && g >= 248 && b >= 248)
    }

    @Test
    fun `never picks font size so large that normal words like Tsukuyomi split mid-word`() {
        // Inside a 130px wide box, "Tsukuyomi" (9 chars) must fit on a single unbroken line:
        // 9 * 0.49 * fontSize <= 130 * 0.94 => fontSize <= ~27.7px
        val fontSize = BubbleLayoutCalculator.calculateOptimalFontSizePx(
            text = "Cấm cười Tsukuyomi",
            boxWidthPx = 130f,
            boxHeightPx = 220f,
            isBubble = true
        )
        val estimatedWordWidth = 9 * fontSize * 0.49f
        assertTrue(
            "Expected 'Tsukuyomi' ($estimatedWordWidth px at font $fontSize) to fit within 130px box without mid-word split",
            estimatedWordWidth <= 130f * 0.95f
        )
    }

    @Test
    fun `extracts original colored ink like Google Translate on colored text banners`() {
        val samples = buildList {
            // 32 white background pixels
            repeat(32) { add(Triple(254, 253, 254)) }
            // 12 vivid red text ink pixels (like Card 1)
            repeat(12) { add(Triple(215, 58, 52)) }
        }
        val bg = BubbleLayoutCalculator.pickSeamlessBackgroundRgb(samples)
        val (r, g, b) = BubbleLayoutCalculator.pickOriginalInkRgb(samples, bg)

        assertTrue("Expected red ink color, got ($r,$g,$b)", r > 170 && g < 95 && b < 95)
    }

    @Test
    fun `detects complex multi-color illustration background for Google-style blur inpainting`() {
        val uniformBubble = List(36) { Triple(253, 253, 254) } + List(8) { Triple(20, 20, 22) }
        val animeCoverArt = List(12) { Triple(235, 110, 145) } + // pink ribbon
            List(12) { Triple(95, 165, 225) } +                  // blue sky/ocean
            List(12) { Triple(242, 215, 185) } +                 // skin/hair highlight
            List(8) { Triple(185, 135, 55) }                     // gold kanji fill

        assertTrue(
            "Anime cover art must trigger feathered blur inpainting",
            BubbleLayoutCalculator.isComplexIllustrationBackground(animeCoverArt)
        )
        assertTrue(
            "Clean white manga bubble must keep crisp solid fill without blur",
            !BubbleLayoutCalculator.isComplexIllustrationBackground(uniformBubble)
        )
    }

    @Test
    fun `vertical Japanese speech bubbles always render upright horizontally without 90 degree sideways rotation`() {
        val tallBubble = TranslatedRegion(
            ymin = 200,
            xmin = 700,
            ymax = 520,
            xmax = 790,
            isBubble = true,
            original = "おやすみ",
            translated = "Ngủ ngon",
            rotationDeg = 0f,
            isVertical = true
        )

        val mapped = BubbleLayoutCalculator.mapRegionToScreen(
            region = tallBubble,
            screenWidth = 1080,
            screenHeight = 2400
        )

        assertTrue("Expected upright 0 deg text, got ${mapped.rotationDeg}", mapped.rotationDeg == 0f)
    }
    private fun assertFalseOverlap(a: PixelRect, b: PixelRect) {
        val overlapsHorizontally = a.left < b.right && a.right > b.left
        val overlapsVertically = a.top < b.bottom && a.bottom > b.top
        assertTrue("Expected boxes not to overlap: $a vs $b", !(overlapsHorizontally && overlapsVertically))
    }
}
