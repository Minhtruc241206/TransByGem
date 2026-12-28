package com.example.dichthuatgem.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextGroupingEngineTest {

    @Test
    fun `groups adjacent vertical manga columns in same bubble right-to-left`() {
        val rightCol = RawDetectedLine(
            rect = ScreenRect(550f, 200f, 590f, 380f),
            text = "人の心"
        )
        val leftCol = RawDetectedLine(
            rect = ScreenRect(505f, 205f, 545f, 385f),
            text = "ないの〜!?"
        )
        val farBubble = RawDetectedLine(
            rect = ScreenRect(900f, 210f, 945f, 320f),
            text = "彩葉の"
        )

        val blocks = TextGroupingEngine.groupAndIndex(
            rawLines = listOf(rightCol, leftCol, farBubble),
            imageWidth = 1080,
            imageHeight = 2400
        )

        assertEquals(2, blocks.size)
        val dialogue = blocks.first { it.text.contains("人の心") }
        assertTrue(dialogue.text.startsWith("人の心"))
        assertTrue(dialogue.text.contains("ないの〜!?"))
    }

    @Test
    fun `never merges stacked distinct horizontal announcement cards or different font heights`() {
        val lines = listOf(
            RawDetectedLine(ScreenRect(180f, 420f, 420f, 452f), "2027年9月"),
            RawDetectedLine(ScreenRect(180f, 458f, 920f, 512f), "リアルライブ開催決定！"),
            RawDetectedLine(ScreenRect(180f, 540f, 440f, 572f), "2027年1月22日"),
            RawDetectedLine(ScreenRect(180f, 578f, 900f, 632f), "1周年記念グッズ発売決定！")
        )

        val blocks = TextGroupingEngine.groupAndIndex(lines, 1080, 2400)
        assertEquals(4, blocks.size)
    }

    @Test
    fun `filters out phone status bar noise and empty punctuation`() {
        val lines = listOf(
            RawDetectedLine(ScreenRect(30f, 12f, 110f, 40f), "11:08"),
            RawDetectedLine(ScreenRect(980f, 12f, 1040f, 40f), "70"),
            RawDetectedLine(ScreenRect(200f, 600f, 500f, 680f), "おかえり、ヤチヨ!")
        )

        val blocks = TextGroupingEngine.groupAndIndex(lines, 1080, 2400)
        assertEquals(1, blocks.size)
        assertEquals("おかえり、ヤチヨ!", blocks[0].text)
    }

    @Test
    fun `merges vertical speech bubble columns even when staggered vertically or separated by 32px`() {
        // Simulates "ごめん!" (short upper-right column) + "急いでるから!!" (taller left column) in one bubble
        val shortRightCol = RawDetectedLine(
            rect = ScreenRect(548f, 920f, 578f, 1030f),
            text = "ごめん!"
        )
        val tallLeftCol = RawDetectedLine(
            rect = ScreenRect(486f, 915f, 516f, 1130f),
            text = "急いでるから!!"
        )

        val blocks = TextGroupingEngine.groupAndIndex(
            rawLines = listOf(shortRightCol, tallLeftCol),
            imageWidth = 1080,
            imageHeight = 2400
        )

        assertEquals(1, blocks.size)
        assertEquals("ごめん!急いでるから!!", blocks[0].text)
    }
}
