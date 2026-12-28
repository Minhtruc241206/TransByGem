package com.example.dichthuatgem.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeKeyValueStore : KeyValueStore {
    private val map = mutableMapOf<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) {
        map[key] = value
    }
}

class SettingsRepositoryTest {

    @Test
    fun `switching model preserves saved api key without restart`() {
        val store = FakeKeyValueStore()
        val repo = SettingsRepository(store)

        repo.updateApiKey("  AIzaSyTestKey12345  ")
        repo.selectModel("gemini-2.5-pro")

        assertEquals("AIzaSyTestKey12345", repo.settings.value.apiKey)
        assertEquals("gemini-2.5-pro", repo.settings.value.selectedModel)

        // Simulate creating a brand new instance reading persisted storage
        val reloaded = SettingsRepository(store)
        assertEquals("AIzaSyTestKey12345", reloaded.settings.value.apiKey)
        assertEquals("gemini-2.5-pro", reloaded.settings.value.selectedModel)
    }

    @Test
    fun `adding custom or fetched models updates list and keeps current api key`() {
        val store = FakeKeyValueStore()
        val repo = SettingsRepository(store)

        repo.updateApiKey("AIzaKey999")
        repo.mergeModels(listOf("gemini-3-flash-preview", "gemini-2.5-flash"))
        repo.selectModel("gemini-3-flash-preview")

        assertTrue(repo.settings.value.availableModels.contains("gemini-3-flash-preview"))
        assertEquals("gemini-3-flash-preview", repo.settings.value.selectedModel)
        assertEquals("AIzaKey999", repo.settings.value.apiKey)
    }

    @Test
    fun `swapping source and target languages handles auto source cleanly`() {
        val store = FakeKeyValueStore()
        val repo = SettingsRepository(store)

        repo.setLanguages(source = LanguageOption.ENGLISH, target = LanguageOption.VIETNAMESE)
        repo.swapLanguages()

        assertEquals(LanguageOption.VIETNAMESE, repo.settings.value.sourceLanguage)
        assertEquals(LanguageOption.ENGLISH, repo.settings.value.targetLanguage)
    }

    @Test
    fun `auto trigger on launch activates only when api key and assistant are ready and not forced to settings`() {
        val store = FakeKeyValueStore()
        val repo = SettingsRepository(store)

        // Initially no API key -> must open settings screen
        assertEquals(false, repo.shouldAutoTriggerOnLaunch(forceSettings = false, isAssistantActive = true))

        // After saving API key and assistant active -> 1-tap launch goes straight to translate overlay
        repo.updateApiKey("AIzaValidKey")
        assertEquals(true, repo.shouldAutoTriggerOnLaunch(forceSettings = false, isAssistantActive = true))

        // Tapping gear icon (forceSettings = true) opens settings screen instead of auto-hiding
        assertEquals(false, repo.shouldAutoTriggerOnLaunch(forceSettings = true, isAssistantActive = true))

        // User can also toggle instant launch off if desired
        repo.setInstantLaunchEnabled(false)
        assertEquals(false, repo.shouldAutoTriggerOnLaunch(forceSettings = false, isAssistantActive = true))
    }

    @Test
    fun `only natural translation tone exists and legacy saved tones fall back safely`() {
        assertEquals(listOf(TranslationTone.NATURAL), TranslationTone.entries)
        assertEquals(TranslationTone.NATURAL, TranslationTone.fromName("COMIC_GAME"))
        assertEquals(TranslationTone.NATURAL, TranslationTone.fromName("CLEAN_INFO"))
        assertEquals(TranslationTone.NATURAL, TranslationTone.fromName(null))
    }
}
