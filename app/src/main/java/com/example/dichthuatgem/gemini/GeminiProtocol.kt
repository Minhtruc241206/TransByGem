package com.example.dichthuatgem.gemini

import com.example.dichthuatgem.ocr.IndexedOcrBlock
import com.example.dichthuatgem.settings.LanguageOption
import com.example.dichthuatgem.settings.TranslationTone

data class TranslatedRegion(
    val ymin: Int,
    val xmin: Int,
    val ymax: Int,
    val xmax: Int,
    val isBubble: Boolean,
    val original: String,
    val translated: String
)

data class HybridTranslationItem(
    val id: Int,
    val translated: String,
    val isBubble: Boolean
)

data class HybridTranslationBundle(
    val matchedById: Map<Int, HybridTranslationItem>,
    val extraRegions: List<TranslatedRegion>
)

object GeminiProtocol {

    fun buildHybridTranslationPrompt(
        blocks: List<IndexedOcrBlock>,
        source: LanguageOption,
        target: LanguageOption,
        tone: TranslationTone = TranslationTone.NATURAL
    ): String {
        val numberedLines = blocks.joinToString("\n") { block ->
            "${block.id}:${block.text.replace("\n", " ").trim()}"
        }
        val sourceHint = if (source == LanguageOption.AUTO) "tự động" else source.displayName

        // Compact prompt + short JSON keys (i/v/b) + optional "e" array to rescue missed handwritten lines
        return """
Dịch các mục OCR dưới đây ($sourceHint -> ${target.displayName}), nhìn ảnh để hiểu ngữ cảnh & xưng hô tự nhiên có hồn (${tone.title}).
Quy tắc:
- Sửa lỗi OCR nếu thấy trên ảnh; trả về "" với giờ/pin/URL hoặc chữ đã là ${target.displayName}; ngắn gọn vừa khung.
- Nếu trên ảnh có chữ VIẾT TAY / chữ nghiêng bị OCR bỏ sót (chưa có trong danh sách đánh số), thêm vào mảng "e" với tọa độ "box":[ymin,xmin,ymax,xmax] (0-1000). Nếu không sót thì để "e":[].
$numberedLines
CHỈ trả về JSON rút gọn (b=1 bóng thoại, b=0 chữ thường):
{"t":[{"i":1,"v":"bản dịch","b":1}],"e":[]}
        """.trimIndent()
    }

    fun parseHybridTranslationResponse(rawApiJson: String): Map<Int, HybridTranslationItem> =
        parseHybridTranslationBundle(rawApiJson).matchedById

    fun parseHybridTranslationBundle(rawApiJson: String): HybridTranslationBundle {
        val root = SimpleJson.parse(rawApiJson) as? JsonVal.Obj
            ?: return HybridTranslationBundle(emptyMap(), emptyList())
        val candidates = root.arr("candidates")
            ?: return HybridTranslationBundle(emptyMap(), emptyList())
        val firstCandidate = candidates.firstOrNull() as? JsonVal.Obj
            ?: return HybridTranslationBundle(emptyMap(), emptyList())
        val content = firstCandidate.obj("content")
            ?: return HybridTranslationBundle(emptyMap(), emptyList())
        val parts = content.arr("parts")
            ?: return HybridTranslationBundle(emptyMap(), emptyList())

        val payloadText = parts
            .mapNotNull { it as? JsonVal.Obj }
            .filter { it.bool("thought") != true }
            .mapNotNull { it.str("text") }
            .joinToString("\n")
            .trim()

        if (payloadText.isBlank()) return HybridTranslationBundle(emptyMap(), emptyList())

        val cleanJson = extractJsonBlock(payloadText)
        val parsed = SimpleJson.parse(cleanJson)
        val nodes: List<JsonVal> = when (parsed) {
            is JsonVal.Obj -> parsed.arr("t") ?: parsed.arr("translations") ?: parsed.arr("items") ?: emptyList()
            is JsonVal.Arr -> parsed.items
            else -> emptyList()
        }

        val map = LinkedHashMap<Int, HybridTranslationItem>()
        for (node in nodes) {
            val obj = node as? JsonVal.Obj ?: continue
            val id = ((obj["i"] ?: obj["id"]) as? JsonVal.Num)?.toInt() ?: continue
            val translated = (obj.str("v") ?: obj.str("translated"))?.trim().orEmpty()
            if (translated.isBlank()) continue
            val isBubble = when (val bVal = obj["b"] ?: obj["is_bubble"]) {
                is JsonVal.Bool -> bVal.value
                is JsonVal.Num -> bVal.toInt() != 0
                else -> true
            }
            map[id] = HybridTranslationItem(id = id, translated = translated, isBubble = isBubble)
        }

        val extraNodes = (parsed as? JsonVal.Obj)?.let { it.arr("e") ?: it.arr("extra") }.orEmpty()
        val extraRegions = extraNodes.mapNotNull { node ->
            val obj = node as? JsonVal.Obj ?: return@mapNotNull null
            val coords = (obj.arr("box") ?: obj.arr("box_2d"))
                ?.mapNotNull { (it as? JsonVal.Num)?.toInt() }
                ?: return@mapNotNull null
            if (coords.size < 4) return@mapNotNull null

            val ymin = minOf(coords[0].coerceIn(0, 1000), coords[2].coerceIn(0, 1000))
            val ymax = maxOf(coords[0].coerceIn(0, 1000), coords[2].coerceIn(0, 1000))
            val xmin = minOf(coords[1].coerceIn(0, 1000), coords[3].coerceIn(0, 1000))
            val xmax = maxOf(coords[1].coerceIn(0, 1000), coords[3].coerceIn(0, 1000))
            val translated = (obj.str("v") ?: obj.str("translated"))?.trim().orEmpty()
            if (translated.isBlank() || (ymax - ymin) < 5 || (xmax - xmin) < 5) return@mapNotNull null

            val isBubble = when (val bVal = obj["b"] ?: obj["is_bubble"]) {
                is JsonVal.Bool -> bVal.value
                is JsonVal.Num -> bVal.toInt() != 0
                else -> false
            }
            TranslatedRegion(
                ymin = ymin,
                xmin = xmin,
                ymax = ymax,
                xmax = xmax,
                isBubble = isBubble,
                original = obj.str("o") ?: obj.str("original").orEmpty(),
                translated = translated
            )
        }

        return HybridTranslationBundle(matchedById = map, extraRegions = extraRegions)
    }

    fun buildPrompt(
        source: LanguageOption,
        target: LanguageOption,
        tone: TranslationTone = TranslationTone.NATURAL
    ): String {
        val sourceRule = if (source == LanguageOption.AUTO) {
            "Tự động nhận diện mọi văn bản ngoại ngữ trên ảnh (bao gồm Tiếng Anh, Nhật, Trung, Hàn...)"
        } else {
            "Nhận diện toàn bộ văn bản ${source.promptName} trên ảnh (kể cả câu ngắn, tiêu đề, nút bấm hay hội thoại)"
        }

        return """
Bạn là biên dịch viên truyện tranh & ngôn ngữ bản địa xuất sắc. Nhiệm vụ: $sourceRule và dịch toàn bộ sang ${target.promptName}.

YÊU CẦU DỊCH THUẬT & TỌA ĐỘ CỰC KỲ QUAN TRỌNG:
1. Văn phong: ${tone.instruction}
2. Hiểu ngữ cảnh toàn trang để chọn xưng hô và giọng điệu tự nhiên, dễ hiểu, có hồn như người thật đang nói. Tuyệt đối KHÔNG dịch thô cứng từng chữ kiểu Google Dịch.
3. BẮT BUỘC dịch đầy đủ mọi câu chữ (không bỏ sót câu Tiếng Anh ngắn hay tiêu đề). Nếu khối chữ đã là ${target.promptName} sẵn thì bỏ qua.
4. Gom tất cả các dòng nằm chung trong 1 ô bong bóng thoại hoặc chung 1 câu/đoạn thành 1 mục duy nhất.
5. QUY TẮC TỌA ĐỘ "box_2d" [ymin, xmin, ymax, xmax] ĐỂ XÓA SẠCH 100% CHỮ GỐC VÀ PHÓNG CHỮ TO VỪA KHÍT:
   - Nếu chữ nằm trong ô bong bóng thoại ("is_bubble": true): "box_2d" PHẢI BAO PHỦ TRỌN VẸN 100% TOÀN BỘ VÙNG CHỮ GỐC VÀ KHOẢNG TRẮNG LÒNG BONG BÓNG (từ mép chữ đầu tiên bên trái/trên cùng đến hết chữ cuối cùng bên phải/dưới cùng bên trong lòng bóng thoại, dừng sát mép trong đường viền đen của bóng thoại). TUYỆT ĐỐI KHÔNG vẽ khung nhỏ xíu ở giữa làm lộ chữ gốc xung quanh!
   - Nếu chữ không có bong bóng ("is_bubble": false): "box_2d" PHẢI ĐÈ TRÙM KÍN 100% LÊN TOÀN BỘ DÒNG/KHỐI CHỮ GỐC (từ đỉnh chữ cao nhất đến chân chữ thấp nhất, từ chữ đầu bên trái đến chữ cuối bên phải). Không đặt lệch xuống dưới chữ gốc và không lấn sang ô bên cạnh.

ĐỊNH DẠNG TRẢ VỀ (CHỈ trả về JSON hợp lệ, không giải thích thêm):
{
  "items": [
    {
      "box_2d": [ymin, xmin, ymax, xmax],
      "is_bubble": true,
      "original": "văn bản gốc",
      "translated": "bản dịch tự nhiên có hồn"
    }
  ]
}
Trong đó ymin, xmin, ymax, xmax là số nguyên thang 0 đến 1000. Nếu không có chữ cần dịch, trả về {"items": []}.
        """.trimIndent()
    }

    fun buildGenerateContentRequestJson(
        prompt: String,
        jpegBase64: String
    ): String {
        return """
{
  "contents": [
    {
      "parts": [
        {"text": ${SimpleJson.escape(prompt)}},
        {
          "inline_data": {
            "mime_type": "image/jpeg",
            "data": "$jpegBase64"
          }
        }
      ]
    }
  ],
  "generationConfig": {
    "temperature": 0.25,
    "responseMimeType": "application/json"
  }
}
        """.trimIndent()
    }

    fun parseTranslationResponse(rawApiJson: String): List<TranslatedRegion> {
        val root = SimpleJson.parse(rawApiJson) as? JsonVal.Obj ?: return emptyList()
        val candidates = root.arr("candidates") ?: return emptyList()
        val firstCandidate = candidates.firstOrNull() as? JsonVal.Obj ?: return emptyList()
        val content = firstCandidate.obj("content") ?: return emptyList()
        val parts = content.arr("parts") ?: return emptyList()

        val payloadText = parts
            .mapNotNull { it as? JsonVal.Obj }
            .filter { it.bool("thought") != true }
            .mapNotNull { it.str("text") }
            .joinToString("\n")
            .trim()

        if (payloadText.isBlank()) return emptyList()

        val cleanJson = extractJsonBlock(payloadText)
        val parsedPayload = SimpleJson.parse(cleanJson)
        val itemNodes: List<JsonVal> = when (parsedPayload) {
            is JsonVal.Obj -> parsedPayload.arr("items") ?: emptyList()
            is JsonVal.Arr -> parsedPayload.items
            else -> emptyList()
        }

        return itemNodes.mapNotNull { node ->
            val obj = node as? JsonVal.Obj ?: return@mapNotNull null
            val coords = obj.arr("box_2d")
                ?.mapNotNull { (it as? JsonVal.Num)?.toInt() }
                ?: return@mapNotNull null
            if (coords.size < 4) return@mapNotNull null

            val rawYMin = coords[0].coerceIn(0, 1000)
            val rawXMin = coords[1].coerceIn(0, 1000)
            val rawYMax = coords[2].coerceIn(0, 1000)
            val rawXMax = coords[3].coerceIn(0, 1000)

            val ymin = minOf(rawYMin, rawYMax)
            val ymax = maxOf(rawYMin, rawYMax)
            val xmin = minOf(rawXMin, rawXMax)
            val xmax = maxOf(rawXMin, rawXMax)

            val translated = obj.str("translated")?.trim().orEmpty()
            if (translated.isBlank() || (ymax - ymin) < 5 || (xmax - xmin) < 5) {
                return@mapNotNull null
            }

            TranslatedRegion(
                ymin = ymin,
                xmin = xmin,
                ymax = ymax,
                xmax = xmax,
                isBubble = obj.bool("is_bubble") ?: false,
                original = obj.str("original")?.trim().orEmpty(),
                translated = translated
            )
        }
    }

    fun parseModelListResponse(rawModelsJson: String): List<String> {
        val root = SimpleJson.parse(rawModelsJson) as? JsonVal.Obj ?: return emptyList()
        val models = root.arr("models") ?: return emptyList()

        return models.mapNotNull { node ->
            val obj = node as? JsonVal.Obj ?: return@mapNotNull null
            val name = obj.str("name")?.removePrefix("models/")?.trim().orEmpty()
            val methods = obj.arr("supportedGenerationMethods")
                ?.mapNotNull { (it as? JsonVal.Str)?.value }
                .orEmpty()
            if (name.startsWith("gemini-") &&
                "generateContent" in methods &&
                !name.contains("tts") &&
                !name.contains("transcribe") &&
                !name.contains("robotics") &&
                !name.contains("computer-use") &&
                !name.contains("image")
            ) {
                name
            } else {
                null
            }
        }.distinct()
    }

    fun parseApiErrorMessage(httpCode: Int, rawErrorBody: String?): String {
        val detail = runCatching {
            val root = SimpleJson.parse(rawErrorBody.orEmpty()) as? JsonVal.Obj
            root?.obj("error")?.str("message")
        }.getOrNull()

        return when (httpCode) {
            400 -> "Yêu cầu không hợp lệ hoặc API Key sai định dạng.${detail?.let { " ($it)" }.orEmpty()}"
            401, 403 -> "API Key không hợp lệ hoặc chưa được cấp quyền truy cập Gemini API."
            404 -> "Model bạn chọn hiện không khả dụng. Hãy chọn Model khác ngay trên thanh công cụ."
            429 -> "Đã chạm giới hạn tốc độ gọi (Quota/Rate Limit) của Model này. Hãy đợi vài giây hoặc đổi sang Model Flash khác."
            in 500..599 -> "Máy chủ Gemini đang bận tạm thời ($httpCode). Vui lòng bấm dịch lại."
            else -> "Lỗi kết nối Gemini ($httpCode)${detail?.let { ": $it" }.orEmpty()}"
        }
    }

    private fun extractJsonBlock(text: String): String {
        val stripped = text
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val firstBrace = stripped.indexOf('{')
        val firstBracket = stripped.indexOf('[')
        val start = listOf(firstBrace, firstBracket).filter { it >= 0 }.minOrNull() ?: return stripped
        val endChar = if (stripped[start] == '{') '}' else ']'
        val end = stripped.lastIndexOf(endChar)
        return if (end >= start) stripped.substring(start, end + 1) else stripped
    }
}
