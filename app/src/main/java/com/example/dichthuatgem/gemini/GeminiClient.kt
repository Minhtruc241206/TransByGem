package com.example.dichthuatgem.gemini

import android.graphics.Bitmap
import android.util.Base64
import com.example.dichthuatgem.engine.TranslationPromptEngine
import com.example.dichthuatgem.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.max

class GeminiException(message: String) : Exception(message)

/**
 * Clean Gemini API transport layer preserving existing API Key, model fetching,
 * and connection testing used by MainActivity, while powering the new TranslationPipeline.
 */
object GeminiClient {

    private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
    private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"

    suspend fun generateContentWithImage(
        bitmap: Bitmap,
        maxDimension: Int,
        jpegQuality: Int,
        systemInstruction: String,
        userPrompt: String,
        settings: AppSettings
    ): String = withContext(Dispatchers.IO) {
        val apiKey = settings.apiKey.trim()
        if (apiKey.isBlank()) {
            throw GeminiException("Bạn chưa nhập Gemini API Key. Hãy bấm nút ⚙ để dán API Key trước nhé.")
        }

        val model = settings.selectedModel.trim().removePrefix("models/")
            .ifBlank { FALLBACK_MODEL }

        val jpegBase64 = encodeBitmapToBase64Jpeg(bitmap, maxDimension, jpegQuality)
        val requestBody = TranslationPromptEngine.buildRequestJson(
            prompt = userPrompt,
            jpegBase64 = jpegBase64,
            systemInstruction = systemInstruction
        )

        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val endpoint = "$BASE_URL/models/$model:generateContent?key=$encodedKey"
        executePostJson(endpoint, requestBody)
    }

    suspend fun fetchAvailableModels(apiKeyRaw: String): List<String> = withContext(Dispatchers.IO) {
        val apiKey = apiKeyRaw.trim()
        if (apiKey.isBlank()) {
            throw GeminiException("Vui lòng nhập API Key trước khi tải danh sách Model.")
        }
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val endpoint = "$BASE_URL/models?pageSize=100&key=$encodedKey"
        val responseText = executeGet(endpoint)
        val models = TranslationPromptEngine.parseModelListResponse(responseText)
        if (models.isEmpty()) {
            throw GeminiException("Không tìm thấy Model Gemini nào khả dụng cho API Key này.")
        }
        models
    }

    suspend fun testModelConnection(apiKeyRaw: String, modelRaw: String): String =
        withContext(Dispatchers.IO) {
            val apiKey = apiKeyRaw.trim()
            if (apiKey.isBlank()) {
                throw GeminiException("Vui lòng nhập API Key trước khi kiểm tra.")
            }
            val model = modelRaw.trim().removePrefix("models/").ifBlank { FALLBACK_MODEL }
            val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
            val endpoint = "$BASE_URL/models/$model:generateContent?key=$encodedKey"
            val body = """
                {
                  "contents": [
                    {
                      "parts": [
                        {"text": "Dịch sang tiếng Việt tự nhiên đời thường 1 câu ngắn này (chỉ trả về câu dịch): おっはるー！今起きたヨ〜！"}
                      ]
                    }
                  ],
                  "generationConfig": {"temperature": 0.3}
                }
            """.trimIndent()

            val raw = executePostJson(endpoint, body)
            val root = SimpleJson.parse(raw) as? JsonVal.Obj
            val sample = root?.arr("candidates")
                ?.firstOrNull()
                ?.let { it as? JsonVal.Obj }
                ?.obj("content")
                ?.arr("parts")
                ?.mapNotNull { it as? JsonVal.Obj }
                ?.filter { it.bool("thought") != true }
                ?.mapNotNull { it.str("text") }
                ?.joinToString(" ")
                ?.trim()
                .orEmpty()

            if (sample.isBlank()) "Kết nối $model thành công!" else "Kết nối $model OK — Dịch thử: \"$sample\""
        }

    private fun encodeBitmapToBase64Jpeg(
        source: Bitmap,
        maxDimension: Int,
        quality: Int
    ): String {
        val safeBitmap = if (source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            source
        }

        val maxSide = max(safeBitmap.width, safeBitmap.height)
        val scaled = if (maxSide > maxDimension) {
            val ratio = maxDimension.toFloat() / maxSide.toFloat()
            val targetW = (safeBitmap.width * ratio).toInt().coerceAtLeast(1)
            val targetH = (safeBitmap.height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(safeBitmap, targetW, targetH, true)
        } else {
            safeBitmap
        }

        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== safeBitmap && scaled !== source) scaled.recycle()
        if (safeBitmap !== source) safeBitmap.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun executePostJson(url: String, jsonBody: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 45_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }
        return try {
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            readResponseOrThrow(conn)
        } catch (e: GeminiException) {
            throw e
        } catch (e: Exception) {
            throw GeminiException("Không thể kết nối mạng tới Gemini (${e.localizedMessage ?: "Kiểm tra Wi-Fi/4G"}).")
        } finally {
            conn.disconnect()
        }
    }

    private fun executeGet(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 20_000
        }
        return try {
            readResponseOrThrow(conn)
        } catch (e: GeminiException) {
            throw e
        } catch (e: Exception) {
            throw GeminiException("Không thể kết nối mạng tới Gemini (${e.localizedMessage ?: "Kiểm tra Wi-Fi/4G"}).")
        } finally {
            conn.disconnect()
        }
    }

    private fun readResponseOrThrow(conn: HttpURLConnection): String {
        val code = conn.responseCode
        if (code in 200..299) {
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        val errBody = runCatching {
            conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        throw GeminiException(TranslationPromptEngine.parseApiErrorMessage(code, errBody))
    }
}
