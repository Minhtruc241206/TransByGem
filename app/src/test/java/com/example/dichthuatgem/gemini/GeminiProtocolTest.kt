package com.example.dichthuatgem.gemini

import com.example.dichthuatgem.settings.LanguageOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiProtocolTest {

    @Test
    fun `parses gemini 2_5 response ignoring thought parts and markdown fences`() {
        val rawApiJson = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "thought": true,
                        "text": "Thinking about translating English manga bubbles into natural Vietnamese..."
                      },
                      {
                        "text": "```json\n{\"items\":[{\"box_2d\":[100,200,300,500],\"is_bubble\":true,\"original\":\"What the hell are you doing?!\",\"translated\":\"Cậu đang làm cái quái gì thế hả?!\"},{\"box_2d\":[600,100,680,900],\"is_bubble\":false,\"original\":\"Chapter 12: The Awakening\",\"translated\":\"Chương 12: Sự thức tỉnh\"}]}\n```"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val items = GeminiProtocol.parseTranslationResponse(rawApiJson)
        assertEquals(2, items.size)

        val bubble = items[0]
        assertTrue(bubble.isBubble)
        assertEquals(100, bubble.ymin)
        assertEquals(200, bubble.xmin)
        assertEquals(300, bubble.ymax)
        assertEquals(500, bubble.xmax)
        assertEquals("Cậu đang làm cái quái gì thế hả?!", bubble.translated)

        val plain = items[1]
        assertFalse(plain.isBubble)
        assertEquals("Chương 12: Sự thức tỉnh", plain.translated)
    }

    @Test
    fun `prompt explicitly enforces natural soulful translation and English translation completeness`() {
        val prompt = GeminiProtocol.buildPrompt(
            source = LanguageOption.ENGLISH,
            target = LanguageOption.VIETNAMESE
        )

        assertTrue(prompt.contains("Tiếng Anh"))
        assertTrue(prompt.contains("Tiếng Việt"))
        assertTrue(prompt.contains("is_bubble"))
        assertTrue(prompt.contains("box_2d"))
        assertTrue(prompt.contains("có hồn") || prompt.contains("tự nhiên"))
    }

    @Test
    fun `parses available generateContent gemini models from list models endpoint`() {
        val modelsJson = """
            {
              "models": [
                {
                  "name": "models/gemini-2.5-flash",
                  "supportedGenerationMethods": ["generateContent", "countTokens"]
                },
                {
                  "name": "models/text-embedding-004",
                  "supportedGenerationMethods": ["embedContent"]
                },
                {
                  "name": "models/gemini-2.5-pro",
                  "supportedGenerationMethods": ["generateContent"]
                }
              ]
            }
        """.trimIndent()

        val models = GeminiProtocol.parseModelListResponse(modelsJson)
        assertEquals(listOf("gemini-2.5-flash", "gemini-2.5-pro"), models)
    }

    @Test
    fun `parses hybrid numbered translations ignoring thought parts`() {
        val rawApiJson = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "thought": true,
                        "text": "Translating manga bubbles naturally..."
                      },
                      {
                        "text": "{\"translations\":[{\"id\":1,\"translated\":\"Dễ thương!\",\"is_bubble\":true},{\"id\":2,\"translated\":\"Tốt bụng!\",\"is_bubble\":true},{\"id\":3,\"translated\":\"\",\"is_bubble\":false}]}"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val result = GeminiProtocol.parseHybridTranslationResponse(rawApiJson)
        assertEquals(2, result.size)
        assertEquals("Dễ thương!", result[1]?.translated)
        assertTrue(result[1]?.isBubble == true)
        assertEquals("Tốt bụng!", result[2]?.translated)
    }

    @Test
    fun `parses compact fast hybrid json format for sub-2s latency`() {
        val compactJson = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "text": "{\"t\":[{\"i\":1,\"v\":\"Cuối cùng cũng tới Giao thừa rồi nhỉ...\",\"b\":1},{\"i\":2,\"v\":\"Mấy cậu otaku biết phải làm gì rồi chứ?\",\"b\":1}]}"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val result = GeminiProtocol.parseHybridTranslationResponse(compactJson)
        assertEquals(2, result.size)
        assertEquals("Cuối cùng cũng tới Giao thừa rồi nhỉ...", result[1]?.translated)
        assertTrue(result[1]?.isBubble == true)
        assertEquals("Mấy cậu otaku biết phải làm gì rồi chứ?", result[2]?.translated)
    }

    @Test
    fun `parses hybrid response with extra handwritten vision regions missed by OCR`() {
        val mixedJson = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "text": "{\"t\":[{\"i\":1,\"v\":\"Uống vừa thôi đấy...\",\"b\":0}],\"e\":[{\"box\":[190,740,320,900],\"v\":\"Rượu nè~ Rượu nè~\",\"b\":0},{\"box\":[730,20,820,140],\"v\":\"Gửi cho Kaguya đi!\",\"b\":0}]}"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val bundle = GeminiProtocol.parseHybridTranslationBundle(mixedJson)
        assertEquals(1, bundle.matchedById.size)
        assertEquals("Uống vừa thôi đấy...", bundle.matchedById[1]?.translated)
        assertEquals(2, bundle.extraRegions.size)
        assertEquals("Rượu nè~ Rượu nè~", bundle.extraRegions[0].translated)
        assertEquals(190, bundle.extraRegions[0].ymin)
        assertEquals("Gửi cho Kaguya đi!", bundle.extraRegions[1].translated)
    }

    @Test
    fun `system instruction enforces native Vietnamese colloquial style and parses rotated extra art titles`() {
        val sysPrompt = GeminiProtocol.buildSystemInstruction(LanguageOption.VIETNAMESE)
        assertTrue(sysPrompt.contains("Dome City"))
        assertTrue(sysPrompt.contains("liên kết các cụm chữ"))

        val artCoverJson = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "text": "{\"t\":[{\"i\":1,\"v\":\"CÔNG CHÚA VŨ TRỤ KAGUYA\",\"b\":0}],\"e\":[{\"box\":[360,80,500,660],\"angle\":-11.5,\"vert\":0,\"v\":\"mà cậu chưa biết\",\"b\":0},{\"box\":[560,50,780,105],\"angle\":0,\"vert\":1,\"v\":\"Câu chuyện mà cậu chưa biết\",\"b\":0}]}"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val bundle = GeminiProtocol.parseHybridTranslationBundle(artCoverJson)
        assertEquals(2, bundle.extraRegions.size)
        assertEquals(-11.5f, bundle.extraRegions[0].rotationDeg, 0.1f)
        assertFalse(bundle.extraRegions[0].isVertical)
        assertTrue(bundle.extraRegions[1].isVertical)
    }
}
