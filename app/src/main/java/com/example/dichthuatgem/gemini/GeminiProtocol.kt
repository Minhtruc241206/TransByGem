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
    val translated: String,
    val rotationDeg: Float = 0f,
    val isVertical: Boolean = false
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

    fun buildSystemInstruction(
        target: LanguageOption,
        tone: TranslationTone = TranslationTone.NATURAL
    ): String {
        val targetName = target.displayName
        return """
Bạn là người dịch tiếng Nhật (và ngoại ngữ trên màn hình) sang $targetName theo văn phong bản xứ, tự nhiên và gần gũi như cách người Việt thực sự nói chuyện với nhau hàng ngày hoặc đăng bài trên mạng xã hội.

Quy tắc bắt buộc:
1. Thoát ly hoàn toàn khỏi kiểu dịch word-by-word (Google Dịch). Ưu tiên truyền tải đúng cảm xúc, sắc thái và ngữ cảnh thay vì bám sát từng từ gốc.
2. Nhìn toàn cảnh bức ảnh và liên kết các cụm chữ thuộc cùng một câu/tựa đề trước khi dịch để không bị đứt gãy nghĩa giữa các hộp chữ (ví dụ tựa đề bìa truyện tách thành 3 cụm rời "君が" + "知らない" + "物語" phải hiểu chung là một tựa đề hoàn chỉnh như "Câu chuyện mà cậu chưa biết" rồi phân bổ các phần nghĩa tương ứng vào từng vị trí hộp chữ, tuyệt đối không dịch ngô nghê rời rạc kiểu "Tôi không biết" / "câu chuyện").
3. Tự động nhận diện ngữ cảnh để chọn từ vựng và đại từ xưng hô phù hợp (ưu tiên sắc thái: ${tone.title}):
   - Bài đăng mạng xã hội / status / lời thoại đời thường: Dùng khẩu ngữ tự nhiên, năng động, có thể thêm trợ từ cuối câu (nha, nè, á, quá trời, luôn á, cho coi...) để câu nói có hồn.
   - Thoại truyện tranh / nhân vật: Giữ đúng cá tính nhân vật, ngắn gọn, dễ đọc trong khung thoại.
   - Tựa đề / bìa sách / thông tin ngắn (ví dụ Writer, Illustrator, tên sự kiện): Dịch gọn gàng, tự nhiên, đúng văn phong tiếng Việt (không nhét thêm "nha/nè" vào tựa đề nghiêm túc hoặc credit).
   - Không dùng cấu trúc câu điều kiện cứng nhắc kiểu "Nếu... thì..." khi có thể diễn đạt gọn hơn bằng khẩu ngữ.
4. Xử lý từ lóng, từ tượng thanh và cách kéo dài chữ:
   - Chuyển các câu chào/cảm thán kéo dài (như おっはるー, やっほー) thành biểu cảm tương đương trong tiếng Việt (như "Sáng rồiii!", "Hú!").
   - Chuyển từ ngữ chuyên biệt/ẩn dụ (như 戦利品 - chiến lợi phẩm mua sắm, 二度寝 - ngủ lần hai) thành cách nói thực tế ("đống đồ mới hốt", "ngủ tiếp / ngủ bù giữa chừng").
5. Giữ nguyên định dạng, ngắt dòng và emoji/dấu câu biểu cảm của bản gốc khi phù hợp.
6. Chỉ trả về đúng cấu trúc dữ liệu (JSON ánh xạ ID từng khối chữ -> bản dịch tương ứng) mà app yêu cầu, không thêm lời giải thích ngoài luồng.

Ví dụ mẫu để bám sát văn phong đời thường/mạng xã hội:
- Bản gốc:
  おっはるー！今起きたﾖ〜！
  まだ眠眠いから多分変なタイミングで二度寝するやつだ‼️
  リプ返来なかったら多分寝てます！今日はドームシティで買った戦利品を投稿できたらいいな!!
- Bản dịch chuẩn:
  Sáng rồiii! Mới mở mắt luôn nè~
  Người vẫn còn lờ đờ quá, chắc lát nữa lại lăn ra ngủ tiếp vào mấy giờ oái oăm cho coi‼️
  Ai nhắn mà thấy im ru là hiểu rồi ha, tui lịm mất rồi đó! Nay ráng tỉnh để còn lên bài khoe đống đồ mới hốt ở Dome City nữa!!
        """.trimIndent()
    }

    fun buildHybridTranslationPrompt(
        blocks: List<IndexedOcrBlock>,
        source: LanguageOption,
        target: LanguageOption,
        tone: TranslationTone = TranslationTone.NATURAL
    ): String {
        val numberedLines = blocks.joinToString("\n") { block ->
            "${block.id}:${block.text.replace("\n", " ").trim()}"
        }
        val sourceHint = if (source == LanguageOption.AUTO) "tự nhận diện" else source.displayName

        return """
Nhìn kỹ toàn bộ ảnh đính kèm và dịch danh sách các khối chữ OCR dưới đây ($sourceHint -> ${target.displayName}, sắc thái: ${tone.title}):
$numberedLines

YÊU CẦU BẮT BUỘC:
1. Liên kết ngữ cảnh giữa các ID và chữ trên ảnh trước khi dịch. Nếu OCR đọc nhầm ký tự, nhìn ảnh để dịch đúng nghĩa gốc.
2. Trả về "v": "" đối với đồng hồ/pin thanh trạng thái điện thoại (vd 13:23, 64%), thanh URL trình duyệt, hoặc chữ đã là ${target.displayName}.
3. QUAN TRỌNG — QUÉT BỔ SUNG CHỮ BỊ OCR BỎ SÓT ("e"):
   Kiểm tra kỹ toàn bộ bức ảnh xem còn cụm chữ nào CHƯA có trong danh sách ID ở trên không — đặc biệt là:
   - Chữ nghệ thuật cỡ lớn / chữ màu có viền trên bìa truyện, poster (vd: "君が", "知らない", "物語").
   - Chữ xoay nghiêng, chữ viết tay, hoặc dải chữ dọc nhỏ nằm đè lên hình vẽ.
   Với MỌI cụm chữ bị OCR sót, hãy thêm vào mảng "e" kèm:
   - "box": [ymin, xmin, ymax, xmax] (thang 0..1000 ôm sát vùng chữ đó)
   - "angle": góc xoay nghiêng của dòng chữ theo độ (-45 đến 45, chữ ngang bình thường là 0)
   - "vert": 1 nếu là dải chữ xếp dọc từ trên xuống, 0 nếu là chữ ngang/nghiêng
   - "v": bản dịch tiếng Việt tự nhiên (liên kết mạch nghĩa với các mảnh khác nếu thuộc cùng tựa đề/câu!)
   - "b": 1 nếu nằm trong bóng thoại truyện tranh, 0 nếu nằm trên nền tranh/bìa/chữ thường.
   Nếu OCR đã bắt đủ hết không sót chữ nào thì để "e": [].

CHỈ trả về JSON hợp lệ theo mẫu:
{"t":[{"i":1,"v":"bản dịch","b":0}],"e":[{"box":[ymin,xmin,ymax,xmax],"angle":0,"vert":0,"v":"bản dịch chữ sót","b":0}]}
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
            parseRegionNode(node)
        }

        return HybridTranslationBundle(matchedById = map, extraRegions = extraRegions)
    }

    fun buildPrompt(
        source: LanguageOption,
        target: LanguageOption,
        tone: TranslationTone = TranslationTone.NATURAL
    ): String {
        val sourceRule = if (source == LanguageOption.AUTO) {
            "Nhận diện toàn bộ mọi văn bản ngoại ngữ trên ảnh (chữ nghệ thuật có viền, chữ xoay nghiêng, chữ dọc, chữ nhỏ, hội thoại Tiếng Nhật/Anh/Trung/Hàn...)"
        } else {
            "Nhận diện toàn bộ văn bản ${source.promptName} trên ảnh (kể cả chữ nghệ thuật có viền, chữ xoay nghiêng, chữ dọc, tiêu đề, credit hay hội thoại)"
        }

        return """
Nhiệm vụ: $sourceRule và dịch sang ${target.promptName} (sắc thái: ${tone.title}).

YÊU CẦU TỌA ĐỘ & LIÊN KẾT NGỮ CẢNH:
1. Liên kết các mảnh chữ rời thuộc cùng một tựa đề/câu (vd "君が" + "知らない" + "物語") thành một câu tiếng Việt tự nhiên rồi phân bổ phần dịch tương ứng vào đúng tọa độ từng mảnh.
2. Bỏ qua giờ/pin thanh trạng thái điện thoại hoặc chữ đã là ${target.promptName}.
3. Với mỗi khối chữ:
   - "box_2d": [ymin, xmin, ymax, xmax] (0..1000) bao phủ trọn vẹn 100% chữ gốc.
   - "angle": góc nghiêng của chữ từ -45 đến 45 độ (chữ ngang bình thường = 0).
   - "vert": 1 nếu là dải chữ xếp dọc từ trên xuống, 0 nếu là chữ ngang/nghiêng.
   - "is_bubble": true nếu nằm trong bóng thoại đóng khung, false nếu nằm trên nền tranh/bìa/chữ thường.

CHỈ trả về JSON hợp lệ:
{
  "items": [
    {
      "box_2d": [ymin, xmin, ymax, xmax],
      "angle": 0,
      "vert": 0,
      "is_bubble": false,
      "original": "văn bản gốc",
      "translated": "bản dịch tự nhiên"
    }
  ]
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

        return itemNodes.mapNotNull { node -> parseRegionNode(node) }
    }

    private fun parseRegionNode(node: JsonVal): TranslatedRegion? {
        val obj = node as? JsonVal.Obj ?: return null
        val coords = (obj.arr("box_2d") ?: obj.arr("box"))
            ?.mapNotNull { (it as? JsonVal.Num)?.toInt() }
            ?: return null
        if (coords.size < 4) return null

        val rawYMin = coords[0].coerceIn(0, 1000)
        val rawXMin = coords[1].coerceIn(0, 1000)
        val rawYMax = coords[2].coerceIn(0, 1000)
        val rawXMax = coords[3].coerceIn(0, 1000)

        val ymin = minOf(rawYMin, rawYMax)
        val ymax = maxOf(rawYMin, rawYMax)
        val xmin = minOf(rawXMin, rawXMax)
        val xmax = maxOf(rawXMin, rawXMax)

        val translated = (obj.str("translated") ?: obj.str("v"))?.trim().orEmpty()
        if (translated.isBlank() || (ymax - ymin) < 5 || (xmax - xmin) < 5) {
            return null
        }

        val isBubble = when (val bVal = obj["is_bubble"] ?: obj["b"]) {
            is JsonVal.Bool -> bVal.value
            is JsonVal.Num -> bVal.toInt() != 0
            else -> false
        }
        val angle = ((obj["angle"] ?: obj["rot"]) as? JsonVal.Num)
            ?.value?.toFloat()?.coerceIn(-45f, 45f) ?: 0f
        val isVertical = when (val vVal = obj["vert"] ?: obj["is_vertical"]) {
            is JsonVal.Bool -> vVal.value
            is JsonVal.Num -> vVal.toInt() != 0
            else -> false
        }

        return TranslatedRegion(
            ymin = ymin,
            xmin = xmin,
            ymax = ymax,
            xmax = xmax,
            isBubble = isBubble,
            original = (obj.str("original") ?: obj.str("o"))?.trim().orEmpty(),
            translated = translated,
            rotationDeg = angle,
            isVertical = isVertical
        )
    }

    fun buildGenerateContentRequestJson(
        prompt: String,
        jpegBase64: String,
        systemInstruction: String? = null
    ): String {
        val sysBlock = if (!systemInstruction.isNullOrBlank()) {
            """
  "system_instruction": {
    "parts": [
      {"text": ${SimpleJson.escape(systemInstruction)}}
    ]
  },
            """.trimIndent() + "\n"
        } else {
            ""
        }

        return """
{
$sysBlock  "contents": [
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
            429 -> "Đã chạm giới hạn tốc độ gọi (Quota/Rate Limit) của Model này. Hãy đợi vài giây hoặc đổi sang Model khác."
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
