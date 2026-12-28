package com.example.dichthuatgem.engine

import com.example.dichthuatgem.settings.LanguageOption
import com.example.dichthuatgem.settings.TranslationTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationPromptEngineTest {

    @Test
    fun `system instruction encodes anime colloquial Vietnamese rules and accuracy hierarchy`() {
        val sys = TranslationPromptEngine.buildSystemInstruction(
            target = LanguageOption.VIETNAMESE,
            tone = TranslationTone.NATURAL
        )

        assertTrue(sys.contains("おっはるー！今起きたヨ〜！"))
        assertTrue(sys.contains("Chính xác ý nghĩa"))
        assertTrue(sys.contains("人の心"))
        assertTrue(sys.contains("trung tính"))
    }

    @Test
    fun `parses unified scene response skipping thought parts and extracting extra stylized anime text`() {
        val raw = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "thought": true,
                        "text": "Linking 人の心 and ないの〜!? as one emotional anime line..."
                      },
                      {
                        "text": "{\"t\":[{\"i\":1,\"v\":\"Fanbook không chính thức\"}],\"e\":[{\"box\":[380,40,490,560],\"angle\":0,\"v\":\"Cậu không có\"},{\"box\":[510,20,600,570],\"angle\":0,\"v\":\"tình người à~!?\"}]}"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = TranslationPromptEngine.parseSceneResponse(raw)
        assertEquals("Fanbook không chính thức", parsed.matchedById[1])
        assertEquals(2, parsed.extraDetections.size)
        assertEquals("Cậu không có", parsed.extraDetections[0].translated)
        assertEquals("tình người à~!?", parsed.extraDetections[1].translated)
    }

    @Test
    fun `quality filter drops verbatim untranslated English noise when translating to Vietnamese`() {
        val filtered = TranslationPromptEngine.sanitizeTranslation(
            original = "Unofficial Fanbook",
            translated = "Unofficial Fanbook",
            target = LanguageOption.VIETNAMESE
        )
        assertEquals("", filtered)

        val keptProperName = TranslationPromptEngine.sanitizeTranslation(
            original = "Yachiyo",
            translated = "Yachiyo",
            target = LanguageOption.VIETNAMESE
        )
        assertEquals("Yachiyo", keptProperName)
    }

    @Test
    fun `vision and hybrid prompts use Gemini native box_2d key and scan handwritten Japanese text`() {
        val visionPrompt = TranslationPromptEngine.buildVisionOnlyPrompt(
            source = LanguageOption.AUTO,
            target = LanguageOption.VIETNAMESE,
            tone = TranslationTone.NATURAL
        )
        assertTrue(visionPrompt.contains("\"box_2d\""))
        assertTrue(visionPrompt.contains("viết tay"))

        val hybridPrompt = TranslationPromptEngine.buildHybridScenePrompt(
            blocks = listOf(DetectedTextBlock(1, ScreenRect(10f, 10f, 80f, 40f), "テスト")),
            source = LanguageOption.AUTO,
            target = LanguageOption.VIETNAMESE,
            tone = TranslationTone.NATURAL,
            scanMissedArtText = true
        )
        assertTrue(hybridPrompt.contains("\"box_2d\""))
    }
}
