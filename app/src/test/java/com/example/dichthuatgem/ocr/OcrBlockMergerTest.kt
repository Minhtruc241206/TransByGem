package com.example.dichthuatgem.ocr

import com.example.dichthuatgem.overlay.PixelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrBlockMergerTest {

    @Test
    fun `merges adjacent vertical Japanese columns inside the same speech bubble`() {
        val col1 = RawOcrBlock(
            rect = PixelRect(left = 550f, top = 200f, right = 590f, bottom = 380f),
            text = "好きなとこ"
        )
        val col2 = RawOcrBlock(
            rect = PixelRect(left = 505f, top = 205f, right = 545f, bottom = 385f),
            text = "100個言う"
        )
        val farBubble = RawOcrBlock(
            rect = PixelRect(left = 900f, top = 210f, right = 945f, bottom = 320f),
            text = "彩葉の"
        )

        val merged = OcrBlockMerger.mergeAndIndex(
            rawBlocks = listOf(col1, col2, farBubble),
            imageWidth = 1080,
            imageHeight = 2400
        )

        assertEquals(2, merged.size)
        val combined = merged.first { it.text.contains("好きなとこ") }
        assertTrue(combined.text.contains("100個言う"))
        assertEquals(505f, combined.rect.left, 0.5f)
        assertEquals(590f, combined.rect.right, 0.5f)
    }

    @Test
    fun `keeps distinct horizontally separated bubbles unmerged`() {
        val leftBubble = RawOcrBlock(
            rect = PixelRect(left = 520f, top = 800f, right = 600f, bottom = 960f),
            text = "最初から"
        )
        val rightBubble = RawOcrBlock(
            rect = PixelRect(left = 740f, top = 760f, right = 800f, bottom = 900f),
            text = "かっこいい!"
        )

        val merged = OcrBlockMerger.mergeAndIndex(
            rawBlocks = listOf(leftBubble, rightBubble),
            imageWidth = 1080,
            imageHeight = 2400
        )

        assertEquals(2, merged.size)
        assertEquals(listOf(1, 2), merged.map { it.id })
    }

    @Test
    fun `never merges separate stacked horizontal announcement cards or different font sizes`() {
        val card1Date = RawOcrBlock(
            rect = PixelRect(left = 180f, top = 420f, right = 420f, bottom = 452f),
            text = "2027年9月"
        )
        val card1Title = RawOcrBlock(
            rect = PixelRect(left = 180f, top = 458f, right = 920f, bottom = 512f),
            text = "リアルライブ開催決定！"
        )
        val card2Date = RawOcrBlock(
            rect = PixelRect(left = 180f, top = 540f, right = 440f, bottom = 572f),
            text = "2027年1月22日"
        )
        val card2Title = RawOcrBlock(
            rect = PixelRect(left = 180f, top = 578f, right = 900f, bottom = 632f),
            text = "1周年記念描き下ろしグッズ発売決定！"
        )

        val merged = OcrBlockMerger.mergeAndIndex(
            rawBlocks = listOf(card1Date, card1Title, card2Date, card2Title),
            imageWidth = 1080,
            imageHeight = 2400
        )

        // Each distinct date & headline line must stay cleanly separated (no giant merged wall of text!)
        assertEquals(4, merged.size)
    }

    @Test
    fun `chains spaced vertical Japanese characters in narrow strip into one vertical block`() {
        // Simulates vertical spine strip: 君 / が / 知 / ら on left edge of cover art
        val chars = listOf("君", "が", "知", "ら").mapIndexed { idx, ch ->
            RawOcrBlock(
                rect = PixelRect(
                    left = 60f,
                    top = 1200f + idx * 52f,
                    right = 88f,
                    bottom = 1230f + idx * 52f
                ),
                text = ch,
                rotationDeg = 0f
            )
        }

        val merged = OcrBlockMerger.mergeAndIndex(
            rawBlocks = chars,
            imageWidth = 1080,
            imageHeight = 2400
        )

        assertEquals(1, merged.size)
        assertEquals("君が知ら", merged[0].text)
        assertTrue("Narrow tall strip should be marked vertical", merged[0].isVertical)
    }

    @Test
    fun `preserves rotation angle from oriented ML Kit text lines`() {
        val tilted = RawOcrBlock(
            rect = PixelRect(left = 120f, top = 820f, right = 680f, bottom = 990f),
            text = "知らない",
            rotationDeg = -11.5f
        )

        val merged = OcrBlockMerger.mergeAndIndex(
            rawBlocks = listOf(tilted),
            imageWidth = 1080,
            imageHeight = 2400
        )

        assertEquals(1, merged.size)
        assertEquals(-11.5f, merged[0].rotationDeg, 0.2f)
    }
}
