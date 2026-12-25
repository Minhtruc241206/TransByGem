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
}
