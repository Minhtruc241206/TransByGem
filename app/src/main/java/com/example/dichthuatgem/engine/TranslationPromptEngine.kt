package com.example.dichthuatgem.engine

import com.example.dichthuatgem.gemini.JsonVal
import com.example.dichthuatgem.gemini.SimpleJson
import com.example.dichthuatgem.settings.LanguageOption
import com.example.dichthuatgem.settings.TranslationTone

object TranslationPromptEngine {

    fun buildSystemInstruction(
        target: LanguageOption,
        tone: TranslationTone = TranslationTone.NATURAL
    ): String {
        val targetName = target.displayName
        return """
Bạn là biên dịch viên Nhật–Việt (và đa ngôn ngữ) chuyên dịch anime, manga, meme, video và bài đăng mạng xã hội sang $targetName theo phong cách tự nhiên, có cảm xúc, đúng ngữ cảnh và có hồn như người bản xứ nói chuyện thật.

Thứ tự ưu tiên bắt buộc:
1. Chính xác ý nghĩa gốc (không bịa thêm thông tin, không tự ý đổi nội dung hay thêm cảm xúc không có trong bản gốc).
2. Đúng ngữ cảnh toàn bức ảnh (liên kết mọi cụm chữ bị tách dòng/xoay thuộc cùng một câu hoặc tựa đề trước khi dịch).
3. Tự nhiên trong $targetName (thoát ly hoàn toàn dịch máy word-by-word kiểu Google Dịch).
4. Bảo toàn cảm xúc & sắc thái (vui vẻ, bất ngờ, cà khịa, mỉa mai, ngại ngùng, giận dỗi, thân mật, trang trọng...).
5. Ngắn gọn, dễ đọc và vừa vặn không gian hiển thị trên ảnh.

Nguyên tắc diễn đạt (ưu tiên sắc thái: ${tone.title}):
- Không lạm dụng "Tôi" / "Bạn" cứng nhắc. Chọn đại từ xưng hô (tớ/cậu, anh/em, tao/mày, mình/bạn...) theo đúng quan hệ nhân vật nhìn thấy trên ảnh; nếu không đủ căn cứ, hãy dùng cách diễn đạt trung tính tự nhiên thay vì bịa quan hệ.
- Liên kết các cụm chữ bị tách dòng trước khi dịch:
  * VD anime/meme: 「人の心」 + 「ないの〜!?」 -> hiểu chung là 1 câu cảm thán hoàn chỉnh ("Cậu không có tình người à~?!" / "Đồ không có trái tim à~?!") rồi chia tự nhiên theo từng dòng ("Cậu không có" / "tình người à~?!"), TUYỆT ĐỐI không dịch rời rạc kiểu "trái tim con người" + "Có phải không!?".
  * VD SNS: 「おっはるー！今起きたヨ〜！」 -> "Chào buổi sánggg! Tớ vừa mới ngủ dậy nè~!" (không dịch cứng "Chào buổi sáng! Tôi vừa thức dậy!").
  * VD tựa đề bìa: 「君が」 + 「知らない」 + 「物語」 -> liên kết thành tựa đề mượt ("Câu chuyện" / "mà cậu" / "chưa biết"), không nhét trợ từ "nha/nè" vào tựa đề nghiêm túc hay credit (Writer/Illustrator).
- Giữ nguyên tên riêng nhân vật/tác giả (Yachiyo, Kaguya, Iroha...) nhưng dịch phần mô tả/tiêu đề đi kèm (vd "Unofficial Fanbook" -> "Fanbook không chính thức").
- Chỉ trả về đúng JSON theo yêu cầu, không giải thích ngoài lề.
        """.trimIndent()
    }

    fun buildHybridScenePrompt(
        blocks: List<DetectedTextBlock>,
        source: LanguageOption,
        target: LanguageOption,
        tone: TranslationTone,
        scanMissedArtText: Boolean
    ): String {
        val lines = blocks.joinToString("\n") { "${it.id}:${it.text.replace("\n", " ").trim()}" }
        val src = if (source == LanguageOption.AUTO) "tự động" else source.displayName

        if (!scanMissedArtText) {
            return """
Nhìn ảnh ngữ cảnh và dịch các dòng OCR sau ($src -> ${target.displayName}, sắc thái: ${tone.title}).
Liên kết các dòng thuộc cùng 1 câu/hội thoại; sửa lỗi OCR nếu thấy trên ảnh; trả "v":"" cho đồng hồ/pin/URL hoặc chữ đã là ${target.displayName}.
$lines
CHỈ trả JSON:
{"t":[{"i":1,"v":"bản dịch"}]}
            """.trimIndent()
        }

        return """
Nhìn kỹ toàn bộ ảnh và dịch các dòng OCR sau ($src -> ${target.displayName}):
$lines

Yêu cầu:
1. Đối chiếu trực tiếp từng dòng OCR với chữ trên ảnh để sửa lỗi nhận diện và thống nhất cách đọc tên riêng xuyên suốt cả trang; liên kết các dòng thuộc cùng 1 câu/hội thoại; trả "v":"" cho đồng hồ/pin/URL hoặc chữ đã là ${target.displayName}.
2. QUÉT BỔ SUNG từ phải sang trái, trên xuống dưới MỌI vùng chữ bị OCR bỏ sót — đặc biệt là chữ viết tay (fanart/doujinshi/truyện vẽ tay), bong bóng thoại nhiều cột dọc, chữ chú thích viết tay nhỏ ngoài bong bóng, chữ có ký hiệu (♥, !, ?), chữ nghệ thuật phát sáng/có viền — vào mảng "e" với "box_2d":[ymin,xmin,ymax,xmax] (thang 0..1000 ôm sát vùng chữ), "angle":(-26..26), "o":"chữ gốc", "v":"bản dịch tự nhiên". Gom các cột trong cùng 1 bong bóng thành 1 box_2d; KHÔNG lặp lại vùng đã có ID ở trên. Nếu không sót thì để "e":[].

CHỈ trả JSON:
{"t":[{"i":1,"v":"bản dịch"}],"e":[]}
        """.trimIndent()
    }

    fun buildVisionOnlyPrompt(
        source: LanguageOption,
        target: LanguageOption,
        tone: TranslationTone
    ): String {
        val src = if (source == LanguageOption.AUTO) "mọi ngoại ngữ trên ảnh" else source.displayName
        return """
Quét TOÀN BỘ ảnh từ phải sang trái, trên xuống dưới và nhận diện ĐẦY ĐỦ tất cả chữ cần dịch ($src -> ${target.displayName}), ĐẶC BIỆT ưu tiên đọc kỹ:
- Chữ viết tay nguệch ngoạc / nét bút vẽ tay (truyện fanart, doujinshi, ghi chú viết tay, chữ dọc và chữ ngang).
- Mọi bong bóng thoại (gom toàn bộ các cột dọc trong CÙNG 1 bong bóng thành 1 mục duy nhất với box_2d ôm trọn phần chữ trong bong bóng đó).
- Chữ chú thích viết tay nhỏ nằm ngoài bong bóng (ví dụ biểu cảm ngắn, trạng thái ở góc/trên đầu nhân vật).
- Chữ nghệ thuật phát sáng/có viền, chữ nghiêng, tiêu đề, lời thoại.
Liên kết ngữ cảnh cả bức ảnh trước khi dịch để câu thoại thật tự nhiên, có hồn và đúng cảm xúc nhân vật; bỏ qua đồng hồ/pin điện thoại hoặc chữ đã là ${target.displayName}.
CHỈ trả JSON dùng chuẩn "box_2d":[ymin,xmin,ymax,xmax] (thang 0..1000 ôm sát chính xác vùng chữ gốc, angle từ -26 đến 26 độ):
{"t":[],"e":[{"box_2d":[ymin,xmin,ymax,xmax],"angle":0,"o":"chữ gốc","v":"bản dịch tự nhiên"}]}
        """.trimIndent()
    }

    fun buildRequestJson(
        prompt: String,
        jpegBase64: String,
        systemInstruction: String
    ): String {
        return """
{
  "system_instruction": {
    "parts": [{"text": ${SimpleJson.escape(systemInstruction)}}]
  },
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
    "temperature": 0.3,
    "responseMimeType": "application/json"
  }
}
        """.trimIndent()
    }

    fun parseSceneResponse(rawApiJson: String): SceneTranslationResponse {
        val root = SimpleJson.parse(rawApiJson) as? JsonVal.Obj
            ?: return SceneTranslationResponse(emptyMap(), emptyList())
        val firstCand = root.arr("candidates")?.firstOrNull() as? JsonVal.Obj
            ?: return SceneTranslationResponse(emptyMap(), emptyList())
        val parts = firstCand.obj("content")?.arr("parts")
            ?: return SceneTranslationResponse(emptyMap(), emptyList())

        val payloadText = parts
            .mapNotNull { it as? JsonVal.Obj }
            .filter { it.bool("thought") != true }
            .mapNotNull { it.str("text") }
            .joinToString("\n")
            .trim()
        if (payloadText.isBlank()) return SceneTranslationResponse(emptyMap(), emptyList())

        val parsed = SimpleJson.parse(extractJsonBlock(payloadText))
        val objRoot = parsed as? JsonVal.Obj

        val matched = LinkedHashMap<Int, String>()
        val tNodes = objRoot?.let { it.arr("t") ?: it.arr("translations") }
            ?: (parsed as? JsonVal.Arr)?.items
            ?: emptyList()
        for (node in tNodes) {
            val o = node as? JsonVal.Obj ?: continue
            val id = ((o["i"] ?: o["id"]) as? JsonVal.Num)?.toInt() ?: continue
            val text = (o.str("v") ?: o.str("translated"))?.trim().orEmpty()
            if (text.isNotBlank()) matched[id] = text
        }

        val eNodes = objRoot?.let { it.arr("e") ?: it.arr("extra") ?: it.arr("items") }.orEmpty()
        val extras = eNodes.mapNotNull { node ->
            val o = node as? JsonVal.Obj ?: return@mapNotNull null
            val coords = (o.arr("box") ?: o.arr("box_2d"))
                ?.mapNotNull { (it as? JsonVal.Num)?.toInt() }
                ?: return@mapNotNull null
            if (coords.size < 4) return@mapNotNull null

            val ymin = minOf(coords[0].coerceIn(0, 1000), coords[2].coerceIn(0, 1000))
            val ymax = maxOf(coords[0].coerceIn(0, 1000), coords[2].coerceIn(0, 1000))
            val xmin = minOf(coords[1].coerceIn(0, 1000), coords[3].coerceIn(0, 1000))
            val xmax = maxOf(coords[1].coerceIn(0, 1000), coords[3].coerceIn(0, 1000))
            val text = (o.str("v") ?: o.str("translated"))?.trim().orEmpty()
            if (text.isBlank() || (ymax - ymin) < 5 || (xmax - xmin) < 5) return@mapNotNull null

            val angle = ((o["angle"] ?: o["rot"]) as? JsonVal.Num)?.value?.toFloat() ?: 0f
            ExtraVisionRegion(
                ymin = ymin,
                xmin = xmin,
                ymax = ymax,
                xmax = xmax,
                rotationDeg = LayoutPlacementEngine.sanitizeRotationDeg(angle),
                original = (o.str("o") ?: o.str("original"))?.trim().orEmpty(),
                translated = text
            )
        }

        return SceneTranslationResponse(matchedById = matched, extraDetections = extras)
    }

    /**
     * Quality-control filter: drops verbatim untranslated multi-word foreign echoes
     * (like echoing "Unofficial Fanbook" untouched when target is Vietnamese) while keeping proper names.
     */
    fun sanitizeTranslation(
        original: String,
        translated: String,
        target: LanguageOption
    ): String {
        val cleanOrig = original.trim()
        val cleanTr = translated.trim()
        if (cleanTr.isBlank()) return ""

        if (target == LanguageOption.VIETNAMESE && cleanOrig.equals(cleanTr, ignoreCase = true)) {
            val words = cleanTr.split(Regex("\\s+")).filter { it.isNotBlank() }
            val hasVietnameseDiacritics = cleanTr.any { it.code > 127 && it !in '　'..'龯' }
            // Keep single proper names (e.g. "Yachiyo", "HIRO"), drop untranslated multi-word English/CJK echoes
            if (!hasVietnameseDiacritics && (words.size >= 2 || cleanTr.any { it.code in 0x3040..0x9FFF })) {
                return ""
            }
        }
        return cleanTr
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
            ) name else null
        }.distinct()
    }

    fun parseApiErrorMessage(httpCode: Int, rawErrorBody: String?): String {
        val detail = runCatching {
            (SimpleJson.parse(rawErrorBody.orEmpty()) as? JsonVal.Obj)?.obj("error")?.str("message")
        }.getOrNull()
        return when (httpCode) {
            400 -> "Yêu cầu không hợp lệ hoặc API Key sai định dạng.${detail?.let { " ($it)" }.orEmpty()}"
            401, 403 -> "API Key không hợp lệ hoặc chưa được cấp quyền truy cập Gemini API."
            404 -> "Model bạn chọn hiện không khả dụng. Hãy chọn Model khác trên thanh công cụ."
            429 -> "Đã chạm giới hạn lượt gọi (Quota/Rate Limit) của Model này. Đợi vài giây hoặc chọn Model khác."
            in 500..599 -> "Máy chủ Gemini đang bận tạm thời ($httpCode). Vui lòng thử lại."
            else -> "Lỗi kết nối Gemini ($httpCode)${detail?.let { ": $it" }.orEmpty()}"
        }
    }

    private fun extractJsonBlock(text: String): String {
        val stripped = text
            .removePrefix("```json").removePrefix("```JSON").removePrefix("```")
            .removeSuffix("```").trim()
        val firstBrace = stripped.indexOf('{')
        val firstBracket = stripped.indexOf('[')
        val start = listOf(firstBrace, firstBracket).filter { it >= 0 }.minOrNull() ?: return stripped
        val endChar = if (stripped[start] == '{') '}' else ']'
        val end = stripped.lastIndexOf(endChar)
        return if (end >= start) stripped.substring(start, end + 1) else stripped
    }
}
