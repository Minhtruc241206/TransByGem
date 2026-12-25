package com.example.dichthuatgem.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

class SharedPrefsKeyValueStore(context: Context) : KeyValueStore {
    private val prefs = context.applicationContext.getSharedPreferences(
        "dichthuatgem_prefs",
        Context.MODE_PRIVATE
    )

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
}

enum class LanguageOption(
    val code: String,
    val displayName: String,
    val promptName: String,
    val canBeTarget: Boolean = true
) {
    AUTO("auto", "Tự động", "Ngôn ngữ gốc trên ảnh (tự nhận diện)", canBeTarget = false),
    ENGLISH("en", "Tiếng Anh", "Tiếng Anh (English)"),
    VIETNAMESE("vi", "Tiếng Việt", "Tiếng Việt"),
    JAPANESE("ja", "Tiếng Nhật", "Tiếng Nhật (Japanese)"),
    CHINESE("zh", "Tiếng Trung", "Tiếng Trung (Chinese)"),
    KOREAN("ko", "Tiếng Hàn", "Tiếng Hàn (Korean)"),
    THAI("th", "Tiếng Thái", "Tiếng Thái (Thai)"),
    FRENCH("fr", "Tiếng Pháp", "Tiếng Pháp (French)");

    companion object {
        fun fromCode(code: String?, fallback: LanguageOption): LanguageOption =
            entries.firstOrNull { it.code == code } ?: fallback
    }
}

enum class TranslationTone(val title: String, val shortLabel: String, val instruction: String) {
    NATURAL(
        "Tự nhiên & Có hồn",
        "Tự nhiên",
        "Dịch mượt mà, tự nhiên, giàu cảm xúc và có hồn như người bản xứ nói chuyện đời thường; tuyệt đối tránh văn dịch máy word-by-word thô cứng."
    ),
    COMIC_GAME(
        "Truyện tranh & Game",
        "Truyện/Game",
        "Dịch lời thoại sống động, súc tích, xưng hô nhất quán theo ngữ cảnh nhân vật (anh/em, cậu/tớ, tao/mày, ta/ngươi...) để đọc cuốn như bản dịch truyện chuyên nghiệp."
    ),
    CLEAN_INFO(
        "Rõ ràng & Dễ hiểu",
        "Rõ ràng",
        "Dịch sáng rõ, mạch lạc, thuật ngữ chuẩn và dễ hiểu cho bài viết, tin tức hoặc giao diện ứng dụng."
    );

    companion object {
        fun fromName(name: String?): TranslationTone =
            entries.firstOrNull { it.name == name } ?: NATURAL
    }
}

data class AppSettings(
    val apiKey: String,
    val selectedModel: String,
    val availableModels: List<String>,
    val sourceLanguage: LanguageOption,
    val targetLanguage: LanguageOption,
    val tone: TranslationTone,
    val instantLaunchEnabled: Boolean = true
)

class SettingsRepository(private val store: KeyValueStore) {

    private val _settings = MutableStateFlow(loadFromStore())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun updateApiKey(rawKey: String) {
        val cleaned = rawKey.trim()
        store.putString(KEY_API_KEY, cleaned)
        _settings.value = _settings.value.copy(apiKey = cleaned)
    }

    fun selectModel(rawModelId: String) {
        val cleaned = normalizeModelId(rawModelId)
        if (cleaned.isBlank()) return
        val updatedList = (_settings.value.availableModels + cleaned).distinct()
        store.putString(KEY_SELECTED_MODEL, cleaned)
        store.putString(KEY_MODELS_LIST, updatedList.joinToString(","))
        _settings.value = _settings.value.copy(
            selectedModel = cleaned,
            availableModels = updatedList
        )
    }

    fun mergeModels(newModels: List<String>) {
        val normalized = newModels.map(::normalizeModelId).filter { it.isNotBlank() }
        if (normalized.isEmpty()) return
        val merged = (DEFAULT_MODELS + normalized + _settings.value.availableModels).distinct()
        store.putString(KEY_MODELS_LIST, merged.joinToString(","))
        _settings.value = _settings.value.copy(availableModels = merged)
    }

    fun setLanguages(source: LanguageOption, target: LanguageOption) {
        val validTarget = if (target.canBeTarget) target else LanguageOption.VIETNAMESE
        store.putString(KEY_SOURCE_LANG, source.code)
        store.putString(KEY_TARGET_LANG, validTarget.code)
        _settings.value = _settings.value.copy(
            sourceLanguage = source,
            targetLanguage = validTarget
        )
    }

    fun swapLanguages() {
        val current = _settings.value
        val newSource = current.targetLanguage
        val newTarget = when {
            current.sourceLanguage.canBeTarget && current.sourceLanguage != current.targetLanguage ->
                current.sourceLanguage
            current.targetLanguage == LanguageOption.VIETNAMESE -> LanguageOption.ENGLISH
            else -> LanguageOption.VIETNAMESE
        }
        setLanguages(source = newSource, target = newTarget)
    }

    fun setTone(tone: TranslationTone) {
        store.putString(KEY_TONE, tone.name)
        _settings.value = _settings.value.copy(tone = tone)
    }

    fun setInstantLaunchEnabled(enabled: Boolean) {
        store.putString(KEY_INSTANT_LAUNCH, if (enabled) "true" else "false")
        _settings.value = _settings.value.copy(instantLaunchEnabled = enabled)
    }

    fun shouldAutoTriggerOnLaunch(
        forceSettings: Boolean,
        isAssistantActive: Boolean
    ): Boolean {
        val s = _settings.value
        return !forceSettings &&
            isAssistantActive &&
            s.instantLaunchEnabled &&
            s.apiKey.isNotBlank()
    }

    private fun loadFromStore(): AppSettings {
        val apiKey = store.getString(KEY_API_KEY)?.trim().orEmpty()
        val storedModels = store.getString(KEY_MODELS_LIST)
            ?.split(",")
            ?.map(::normalizeModelId)
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val models = (DEFAULT_MODELS + storedModels).distinct()
        val selected = normalizeModelId(store.getString(KEY_SELECTED_MODEL).orEmpty())
            .ifBlank { DEFAULT_MODELS.first() }
        val finalModels = (models + selected).distinct()
        val source = LanguageOption.fromCode(store.getString(KEY_SOURCE_LANG), LanguageOption.AUTO)
        val target = LanguageOption.fromCode(store.getString(KEY_TARGET_LANG), LanguageOption.VIETNAMESE)
            .let { if (it.canBeTarget) it else LanguageOption.VIETNAMESE }
        val tone = TranslationTone.fromName(store.getString(KEY_TONE))
        val instantLaunch = store.getString(KEY_INSTANT_LAUNCH)?.let { it != "false" } ?: true

        return AppSettings(
            apiKey = apiKey,
            selectedModel = selected,
            availableModels = finalModels,
            sourceLanguage = source,
            targetLanguage = target,
            tone = tone,
            instantLaunchEnabled = instantLaunch
        )
    }

    companion object {
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_SELECTED_MODEL = "selected_model"
        private const val KEY_MODELS_LIST = "available_models"
        private const val KEY_SOURCE_LANG = "source_lang"
        private const val KEY_TARGET_LANG = "target_lang"
        private const val KEY_TONE = "translation_tone"
        private const val KEY_INSTANT_LAUNCH = "instant_launch_enabled"

        val DEFAULT_MODELS = listOf(
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-2.5-pro",
            "gemini-2.0-flash"
        )

        fun normalizeModelId(raw: String): String =
            raw.trim().removePrefix("models/")

        @Volatile
        private var instance: SettingsRepository? = null

        fun getInstance(context: Context): SettingsRepository {
            return instance ?: synchronized(this) {
                instance ?: SettingsRepository(SharedPrefsKeyValueStore(context)).also {
                    instance = it
                }
            }
        }
    }
}
