package com.example.dichthuatgem.engine

import com.example.dichthuatgem.settings.LanguageOption
import com.example.dichthuatgem.settings.TranslationTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslationCacheTest {

    @Test
    fun `returns cached translations for identical screen fingerprint and settings`() {
        val cache = TranslationCache(maxEntries = 4)
        val key = CacheKey(
            imageFingerprint = 0x123456789ABCDEF0L,
            sourceLang = LanguageOption.AUTO,
            targetLang = LanguageOption.VIETNAMESE,
            tone = TranslationTone.NATURAL,
            model = "gemini-3.5-flash-lite",
            visionOnly = false
        )
        val response = SceneTranslationResponse(
            matchedById = mapOf(1 to "Mừng cậu về nhà, Yachiyo!"),
            extraDetections = emptyList()
        )

        cache.put(key, response)

        assertEquals("Mừng cậu về nhà, Yachiyo!", cache.get(key)?.matchedById?.get(1))
        assertNull(cache.get(key.copy(targetLang = LanguageOption.ENGLISH)))
    }

    @Test
    fun `evicts oldest entry when exceeding max capacity`() {
        val cache = TranslationCache(maxEntries = 2)
        val base = CacheKey(1L, LanguageOption.AUTO, LanguageOption.VIETNAMESE, TranslationTone.NATURAL, "m", false)
        val emptyResp = SceneTranslationResponse(emptyMap(), emptyList())

        cache.put(base.copy(imageFingerprint = 1L), emptyResp)
        cache.put(base.copy(imageFingerprint = 2L), emptyResp)
        cache.put(base.copy(imageFingerprint = 3L), emptyResp)

        assertNull(cache.get(base.copy(imageFingerprint = 1L)))
        assertEquals(emptyResp, cache.get(base.copy(imageFingerprint = 2L)))
        assertEquals(emptyResp, cache.get(base.copy(imageFingerprint = 3L)))
    }
}
