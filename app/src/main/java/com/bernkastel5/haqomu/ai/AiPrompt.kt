package com.bernkastel5.haqomu.ai

/**
 * Запросы к провайдерам ИИ (решение заказчика, ADR-0012).
 *
 * Один сценарий: пользователь тапнул по слову на скане, приложение вырезало строку
 * с колонкой вокруг тапа и поставило красную точку в место тапа. Модель должна
 * вернуть само слово и строку целиком, без разговоров вокруг: «конечно, это слово…»
 * не нужно. Поэтому в запросе жёсткая инструкция и требование JSON, а разбор ответа
 * в [AiReply] терпимый: снимает разметку кода, берёт первый объект и проверяет, что
 * слово арабское.
 *
 * Формат картинки — PNG или JPEG, передаётся base64 в теле JSON. Всё собирается
 * чистым кодом (без Android), проверяется на JVM.
 */
object AiPrompt {

    /** Инструкция модели. Точка на картинке — место тапа; слово — то, на чьей территории точка. */
    const val INSTRUCTION: String =
        "The image is a crop of a printed Arabic text page with a red dot marking the point " +
            "the user tapped. The target word is the word whose territory contains the red dot. " +
            "Return ONLY a JSON object with two string fields: " +
            "\"word\" — the Arabic word containing the dot, written exactly as printed in the image " +
            "(keep any vowel marks that are printed); " +
            "\"line\" — the full line of text that contains the dot, from the right edge of the line " +
            "to the left edge, in reading order. " +
            "No explanations, no extra fields, no markdown fences."

    /** Максимум токенов ответа: слово и одна строка, с запасом. */
    const val MAX_TOKENS = 256

    /** Запасной лимит, когда размышления выключить нельзя: часть уйдёт на них. */
    const val FALLBACK_MAX_TOKENS = 1024

    /** Схема ответа для Gemini: объект с двумя строками. */
    private fun geminiSchema(): Map<String, Any?> {
        val props = LinkedHashMap<String, Any?>()
        val word = LinkedHashMap<String, Any?>()
        word["type"] = "STRING"
        val line = LinkedHashMap<String, Any?>()
        line["type"] = "STRING"
        props["word"] = word
        props["line"] = line
        val schema = LinkedHashMap<String, Any?>()
        schema["type"] = "OBJECT"
        schema["properties"] = props
        schema["required"] = listOf("word", "line")
        return schema
    }

    /**
     * Тело запроса Gemini (`models/{id}:generateContent`). Картинка — inline_data.
     * Температура 0, JSON с жёсткой схемой; размышления отключены, чтобы они не
     * съедали лимит ответа (у Gemini 2.5 и 3 настройка разная, но оба ключа
     * принимают: thinkingBudget = 0 у 2.5, у 3 он игнорируется).
     */
    fun geminiBody(imageBase64: String, mimeType: String, thinkingOff: Boolean = true): String {
        val root = LinkedHashMap<String, Any?>()
        val sys = LinkedHashMap<String, Any?>()
        sys["parts"] = listOf(mapOf("text" to INSTRUCTION))
        root["systemInstruction"] = sys
        val partText = mapOf("text" to "Marked crop follows.")
        val inline = LinkedHashMap<String, Any?>()
        inline["mime_type"] = mimeType
        inline["data"] = imageBase64
        val partImage = mapOf("inline_data" to inline)
        val content = LinkedHashMap<String, Any?>()
        content["role"] = "user"
        content["parts"] = listOf(partText, partImage)
        root["contents"] = listOf(content)
        val gen = LinkedHashMap<String, Any?>()
        gen["temperature"] = 0
        gen["maxOutputTokens"] = if (thinkingOff) MAX_TOKENS else FALLBACK_MAX_TOKENS
        gen["responseMimeType"] = "application/json"
        gen["responseSchema"] = geminiSchema()
        if (thinkingOff) {
            val thinking = LinkedHashMap<String, Any?>()
            thinking["thinkingBudget"] = 0
            gen["thinkingConfig"] = thinking
        }
        root["generationConfig"] = gen
        return Json.write(root)
    }

    /**
     * Тело запроса OpenRouter (OpenAI-совместимый `chat/completions`). Картинка —
     * data-URL в `image_url`. `reasoning.effort = none` выключает размышления
     * (иначе они съедают max_tokens и ответ приходит пустым); если модель не
     * умеет выключать размышления, [AiFlow] повторит запрос без этого поля.
     * `provider.require_parameters` просит роутер не отдавать запрос провайдеру,
     * который не умеет json_object.
     */
    fun openRouterBody(
        model: String,
        imageBase64: String,
        mimeType: String,
        reasoningOff: Boolean,
        jsonMode: Boolean = true,
        maxTokens: Int = if (reasoningOff) MAX_TOKENS else FALLBACK_MAX_TOKENS,
    ): String {
        val root = LinkedHashMap<String, Any?>()
        root["model"] = model
        root["messages"] = chatMessages(imageBase64, mimeType)
        root["temperature"] = 0
        root["max_tokens"] = maxTokens
        if (jsonMode) {
            val rf = LinkedHashMap<String, Any?>()
            rf["type"] = "json_object"
            root["response_format"] = rf
        }
        if (reasoningOff) {
            val reasoning = LinkedHashMap<String, Any?>()
            reasoning["effort"] = "none"
            root["reasoning"] = reasoning
        }
        val provider = LinkedHashMap<String, Any?>()
        provider["require_parameters"] = true
        root["provider"] = provider
        return Json.write(root)
    }

    /**
     * Тело запроса NVIDIA NIM (OpenAI-совместимый `chat/completions`).
     * `response_format` json_object поддерживают не все модели, поэтому флаг
     * [jsonMode] позволяет повторить запрос без него.
     */
    fun nvidiaBody(model: String, imageBase64: String, mimeType: String, jsonMode: Boolean): String {
        val root = LinkedHashMap<String, Any?>()
        root["model"] = model
        root["messages"] = chatMessages(imageBase64, mimeType)
        root["temperature"] = 0
        root["max_tokens"] = MAX_TOKENS
        root["stream"] = false
        if (jsonMode) {
            val rf = LinkedHashMap<String, Any?>()
            rf["type"] = "json_object"
            root["response_format"] = rf
        }
        return Json.write(root)
    }

    /** Сообщения OpenAI-совместимого формата: system с инструкцией, user с текстом и картинкой. */
    private fun chatMessages(imageBase64: String, mimeType: String): List<Any?> {
        val sys = LinkedHashMap<String, Any?>()
        sys["role"] = "system"
        sys["content"] = INSTRUCTION
        val textPart = LinkedHashMap<String, Any?>()
        textPart["type"] = "text"
        textPart["text"] = "Marked crop follows."
        val imageUrl = LinkedHashMap<String, Any?>()
        imageUrl["url"] = "data:$mimeType;base64,$imageBase64"
        val imagePart = LinkedHashMap<String, Any?>()
        imagePart["type"] = "image_url"
        imagePart["image_url"] = imageUrl
        val user = LinkedHashMap<String, Any?>()
        user["role"] = "user"
        user["content"] = listOf(textPart, imagePart)
        return listOf(sys, user)
    }

    // ------------------------------------------------------------ разбор ответа

    /**
     * Достать текст ответа из тела ответа провайдера.
     * Gemini: `candidates[0].content.parts[*].text` (части с `thought: true`
     * пропускаются). OpenAI-совместимые: `choices[0].message.content` (строка или
     * массив частей с `text`). Если текста нет, возвращается пустая строка, а
     * причина (блокировка, лимит, ошибка в теле) — во втором значении.
     */
    fun extractText(provider: AiProvider, body: String): Pair<String, String?> {
        val root = try {
            Json.parse(body) as? Map<*, *>
        } catch (_: Json.ParseException) {
            return "" to "ответ не JSON"
        } ?: return "" to "ответ не объект JSON"
        val err = errorMessage(root)
        if (err != null) return "" to err
        return when (provider) {
            AiProvider.Gemini -> extractGemini(root)
            AiProvider.OpenRouter, AiProvider.Nvidia -> extractOpenAi(root)
        }
    }

    private fun extractGemini(root: Map<*, *>): Pair<String, String?> {
        val feedback = root["promptFeedback"] as? Map<*, *>
        val blockReason = (feedback?.get("blockReason") as? String)?.takeIf { it.isNotEmpty() }
        val candidates = root["candidates"] as? List<*> ?: emptyList<Any?>()
        val first = candidates.firstOrNull() as? Map<*, *>
        if (first == null) {
            return "" to (blockReason?.let { "запрос отклонён: $it" } ?: "в ответе нет кандидатов")
        }
        val content = first["content"] as? Map<*, *>
        val parts = content?.get("parts") as? List<*> ?: emptyList<Any?>()
        val sb = StringBuilder()
        for (p in parts) {
            val part = p as? Map<*, *> ?: continue
            if (part["thought"] == true) continue
            val t = part["text"] as? String ?: continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(t)
        }
        if (sb.isNotEmpty()) return sb.toString() to null
        val finish = (first["finishReason"] as? String)?.takeIf { it.isNotEmpty() }
        return when {
            finish == "MAX_TOKENS" -> "" to "ответ обрезан по лимиту токенов"
            finish == "SAFETY" || finish == "PROHIBITED_CONTENT" || finish == "BLOCKLIST" ->
                "" to "ответ заблокирован фильтром: $finish"
            blockReason != null -> "" to "запрос отклонён: $blockReason"
            finish != null -> "" to "пустой ответ ($finish)"
            else -> "" to "пустой ответ"
        }
    }

    private fun extractOpenAi(root: Map<*, *>): Pair<String, String?> {
        val choices = root["choices"] as? List<*> ?: emptyList<Any?>()
        val first = choices.firstOrNull() as? Map<*, *>
            ?: return "" to "в ответе нет choices"
        val message = first["message"] as? Map<*, *>
        val content = message?.get("content")
        val text = when (content) {
            is String -> content
            is List<*> -> {
                val sb = StringBuilder()
                for (c in content) {
                    val part = c as? Map<*, *> ?: continue
                    val t = part["text"] as? String ?: continue
                    sb.append(t)
                }
                sb.toString()
            }
            else -> ""
        }
        if (text.isNotBlank()) return text to null
        val finish = (first["finish_reason"] as? String)?.takeIf { it.isNotEmpty() }
        return when (finish) {
            "length" -> "" to "ответ обрезан по лимиту токенов"
            "content_filter" -> "" to "ответ заблокирован фильтром"
            null -> "" to "пустой ответ модели"
            else -> "" to "пустой ответ ($finish)"
        }
    }

    /** Сообщение об ошибке из тела ответа, если оно там есть. */
    fun errorMessage(body: String): String? = try {
        val root = Json.parse(body) as? Map<*, *> ?: return null
        errorMessage(root)
    } catch (_: Json.ParseException) {
        null
    }

    private fun errorMessage(root: Map<*, *>): String? {
        val err = root["error"] ?: return null
        if (err is String) return err.takeIf { it.isNotBlank() }?.take(240)
        val map = err as? Map<*, *> ?: return null
        val message = (map["message"] as? String)?.trim().orEmpty()
        val code = map["code"] ?: map["status"]
        return when {
            message.isNotEmpty() && code != null -> "$message (код $code)".take(300)
            message.isNotEmpty() -> message.take(300)
            code != null -> "ошибка провайдера ($code)"
            else -> null
        }
    }

    // ------------------------------------------------------------ ответ: слово и строка

    /** Что вернула модель. [word] гарантированно арабская последовательность. */
    data class Answer(val word: String, val line: String)

    /**
     * Разобрать ответ модели в слово и строку.
     *
     * Терпимость к обёрткам: модель может прислать ```json … ```, текст до и после
     * объекта, `line` массивом или полем с другим регистром. Слово обязательно
     * проверяется на арабские буквы: если арабского не нашлось ни в `word`, ни в
     * ответе целиком, разбор честно возвращает null (и [AiFlow] скажет об этом).
     */
    fun parseAnswer(reply: String, fallbackLine: String = ""): Answer? {
        val raw = reply.trim()
        if (raw.isEmpty()) return null
        val jsonText = stripFences(raw)
        val obj = findFirstObject(jsonText)
        var word: String? = null
        var line: String? = null
        var sawObject = false
        if (obj != null) {
            sawObject = true
            val map = obj as? Map<*, *>
            if (map != null) {
                word = stringField(map, "word")
                line = stringField(map, "line") ?: stringField(map, "sentence") ?: stringField(map, "text") ?: stringField(map, "full_line")
            } else if (obj is String) {
                word = obj
            }
        }
        if (sawObject && obj is Map<*, *> && word.isNullOrBlank()) {
            // Объект есть, а слова в нём нет: подставлять вместо слова строку из
            // того же JSON нельзя — это было бы угадывание не того слова.
            return null
        }
        // Не JSON: модель могла ответить просто словом или «слово: …» / «word: …».
        if (word.isNullOrBlank()) {
            val labelled = Regex("(?i)(?:word|слово|كلمة|answer)\\s*[:：]\\s*\\**([^\\n]*)").find(jsonText)
            val candidate = labelled?.groupValues?.get(1) ?: jsonText
            word = candidate
        }
        val cleanedWord = cleanWord(word.orEmpty())
        val cleanedLine = cleanLine(line ?: fallbackLine)
        if (cleanedWord.isEmpty()) return null
        return Answer(cleanedWord, cleanedLine)
    }

    /** Снять обёртку разметки кода: ```json … ``` или ``` … ```. */
    fun stripFences(text: String): String {
        val t = text.trim()
        if (!t.startsWith("```")) return t
        val firstLineEnd = t.indexOf('\n')
        val body = if (firstLineEnd >= 0) t.substring(firstLineEnd + 1) else t.removePrefix("```")
        val close = body.lastIndexOf("```")
        return (if (close >= 0) body.substring(0, close) else body).trim()
    }

    /**
     * Найти первый JSON-объект в тексте (модель может насыпать вокруг него слов
     * или второго объекта). Возвращает разобранное значение или null.
     */
    fun findFirstObject(text: String): Any? {
        var start = text.indexOf('{')
        while (start >= 0) {
            val end = matchingBrace(text, start)
            if (end > start) {
                val candidate = text.substring(start, end + 1)
                try {
                    return Json.parse(candidate)
                } catch (_: Json.ParseException) {
                    // пробуем следующий объект
                }
            }
            start = text.indexOf('{', start + 1)
        }
        return null
    }

    private fun matchingBrace(text: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
        }
        return -1
    }

    private fun stringField(map: Map<*, *>, name: String): String? {
        for ((k, v) in map) {
            val key = k?.toString() ?: continue
            if (!key.equals(name, ignoreCase = true)) continue
            when (v) {
                is String -> return v
                is List<*> -> return v.mapNotNull { it as? String }.joinToString(" ")
                null -> continue
                else -> return v.toString()
            }
        }
        return null
    }

    private val ARABIC_RUN = Regex(
        "(?:[\\u0620-\\u063F\\u0641-\\u064A\\u066E-\\u066F\\u0671-\\u06D3\\u06D5\\u06EE-\\u06EF]" +
            "|[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u0640])+"
    )

    /**
     * Привести `word` к арабскому слову: взять первую арабскую последовательность,
     * снять балласт (кавычки, звёздочки, двоеточия). Пусто — арабского нет.
     */
    fun cleanWord(text: String): String {
        val t = text.replace("*", " ").replace("`", " ").trim()
        val match = ARABIC_RUN.find(t)?.value ?: return ""
        // Огласовка на конце слова — часть слова (её просили сохранить), поэтому
        // снимаем только татвиль (черту-удлинение), который в словарь не идёт.
        return match.trim { it == '\u0640' }.trim()
    }

    /** Строка ответа: убрать переводы строк и лишние пробелы. */
    fun cleanLine(text: String): String =
        text.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()

    /** Разбор текста: слово и строка; null, если слово не арабское. */
    fun answer(reply: String, fallbackLine: String = ""): Answer? = parseAnswer(reply, fallbackLine)
}
