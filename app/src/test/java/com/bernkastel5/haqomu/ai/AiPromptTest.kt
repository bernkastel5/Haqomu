package com.bernkastel5.haqomu.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Запрос к модели и разбор её ответа: инструкция про точку, JSON с двумя полями,
 * снятие разметки кода, проверка арабского слова, коды ошибок и пустых ответов.
 */
class AiPromptTest {

    // ------------------------------------------------------------ тела запросов

    private fun parsed(json: String): Map<*, *> = Json.parse(json) as Map<*, *>

    @Test
    fun instructionMentionsDotAndJson() {
        assertTrue(AiPrompt.INSTRUCTION.contains("red dot"))
        assertTrue(AiPrompt.INSTRUCTION.contains("territory"))
        assertTrue(AiPrompt.INSTRUCTION.contains("JSON"))
        assertTrue(AiPrompt.INSTRUCTION.contains("\"word\""))
        assertTrue(AiPrompt.INSTRUCTION.contains("\"line\""))
    }

    @Test
    fun geminiBodyCarriesImageAndSchema() {
        val body = parsed(AiPrompt.geminiBody("QUJD", "image/png"))
        val contents = body["contents"] as List<*>
        val parts = (contents[0] as Map<*, *>)["parts"] as List<*>
        val inline = (parts[1] as Map<*, *>)["inline_data"] as Map<*, *>
        assertEquals("image/png", inline["mime_type"])
        assertEquals("QUJD", inline["data"])
        val gen = body["generationConfig"] as Map<*, *>
        assertEquals("application/json", gen["responseMimeType"])
        assertEquals(0.0, gen["temperature"])
        val schema = gen["responseSchema"] as Map<*, *>
        assertEquals("OBJECT", schema["type"])
        val props = schema["properties"] as Map<*, *>
        assertEquals("STRING", (props["word"] as Map<*, *>)["type"])
        assertEquals("STRING", (props["line"] as Map<*, *>)["type"])
        assertEquals(listOf("word", "line"), schema["required"])
        val thinking = gen["thinkingConfig"] as Map<*, *>
        assertEquals(0.0, thinking["thinkingBudget"])
        val sys = (body["systemInstruction"] as Map<*, *>)["parts"] as List<*>
        assertEquals(AiPrompt.INSTRUCTION, (sys[0] as Map<*, *>)["text"])
    }

    @Test
    fun geminiFallbackWithoutThinkingBudgetRaisesLimit() {
        val body = parsed(AiPrompt.geminiBody("QUJD", "image/png", thinkingOff = false))
        val gen = body["generationConfig"] as Map<*, *>
        assertFalse(gen.containsKey("thinkingConfig"))
        assertEquals(AiPrompt.FALLBACK_MAX_TOKENS.toDouble(), gen["maxOutputTokens"])
    }

    @Test
    fun openRouterBodyHasDataUrlAndReasoningOff() {
        val body = parsed(AiPrompt.openRouterBody("google/gemini-2.5-flash", "QUJD", "image/png", reasoningOff = true))
        assertEquals("google/gemini-2.5-flash", body["model"])
        assertEquals(256.0, body["max_tokens"])
        val messages = body["messages"] as List<*>
        val sys = messages[0] as Map<*, *>
        assertEquals("system", sys["role"])
        assertEquals(AiPrompt.INSTRUCTION, sys["content"])
        val user = messages[1] as Map<*, *>
        val content = user["content"] as List<*>
        val image = content[1] as Map<*, *>
        assertEquals("image_url", image["type"])
        val url = (image["image_url"] as Map<*, *>)["url"]
        assertEquals("data:image/png;base64,QUJD", url)
        val reasoning = body["reasoning"] as Map<*, *>
        assertEquals("none", reasoning["effort"])
        assertEquals("json_object", (body["response_format"] as Map<*, *>)["type"])
        assertEquals(true, (body["provider"] as Map<*, *>)["require_parameters"])
    }

    @Test
    fun openRouterFallbackDropsReasoningAndRaisesLimit() {
        val body = parsed(AiPrompt.openRouterBody("m", "QUJD", "image/jpeg", reasoningOff = false))
        assertFalse(body.containsKey("reasoning"))
        assertEquals(AiPrompt.FALLBACK_MAX_TOKENS.toDouble(), body["max_tokens"])
    }

    @Test
    fun openRouterJsonModeCanBeDropped() {
        val body = parsed(
            AiPrompt.openRouterBody("m", "QUJD", "image/jpeg", reasoningOff = false, jsonMode = false),
        )
        assertFalse(body.containsKey("response_format"))
    }

    @Test
    fun nvidiaBodyIsOpenAiCompatible() {
        val body = parsed(AiPrompt.nvidiaBody("meta/llama-3.2-11b-vision-instruct", "QUJD", "image/png", jsonMode = true))
        assertEquals("meta/llama-3.2-11b-vision-instruct", body["model"])
        assertEquals("json_object", (body["response_format"] as Map<*, *>)["type"])
        assertEquals(false, body["stream"])
        val messages = body["messages"] as List<*>
        val sys = messages[0] as Map<*, *>
        assertEquals("system", sys["role"])
        val withoutFormat = parsed(AiPrompt.nvidiaBody("m", "QUJD", "image/png", jsonMode = false))
        assertFalse(withoutFormat.containsKey("response_format"))
    }

    // ------------------------------------------------------------ извлечение текста

    private val geminiOk = """
        {"candidates":[{"content":{"role":"model","parts":[{"text":"{\"word\":\"كتاب\",\"line\":\"هذا كتاب\"}"}]},
        "finishReason":"STOP"}],"usageMetadata":{"totalTokenCount":100}}
    """.trimIndent()

    @Test
    fun extractGeminiText() {
        val (text, reason) = AiPrompt.extractText(AiProvider.Gemini, geminiOk)
        assertNull(reason)
        assertEquals("{\"word\":\"كتاب\",\"line\":\"هذا كتاب\"}", text)
    }

    @Test
    fun extractGeminiSkipsThoughtParts() {
        val body = """
            {"candidates":[{"content":{"parts":[
              {"text":"thinking...","thought":true},
              {"text":"{\"word\":\"علم\",\"line\":\"طلب العلم\"}"}
            ]},"finishReason":"STOP"}]}
        """.trimIndent()
        val (text, _) = AiPrompt.extractText(AiProvider.Gemini, body)
        assertEquals("{\"word\":\"علم\",\"line\":\"طلب العلم\"}", text)
    }

    @Test
    fun extractGeminiExplainsEmptyAnswers() {
        val truncated = """{"candidates":[{"content":{"parts":[]},"finishReason":"MAX_TOKENS"}]}"""
        val (text1, reason1) = AiPrompt.extractText(AiProvider.Gemini, truncated)
        assertEquals("", text1)
        assertTrue(reason1!!.contains("лимит"))
        val blocked = """{"promptFeedback":{"blockReason":"SAFETY"}}"""
        val (_, reason2) = AiPrompt.extractText(AiProvider.Gemini, blocked)
        assertTrue(reason2!!.contains("SAFETY"))
        val safety = """{"candidates":[{"finishReason":"SAFETY"}]}"""
        val (_, reason3) = AiPrompt.extractText(AiProvider.Gemini, safety)
        assertTrue(reason3!!.contains("SAFETY"))
    }

    @Test
    fun extractOpenAiStringAndPartsContent() {
        val body = """
            {"choices":[{"message":{"role":"assistant","content":"{\"word\":\"بيت\",\"line\":\"في البيت\"}"},
            "finish_reason":"stop"}]}
        """.trimIndent()
        val (text, reason) = AiPrompt.extractText(AiProvider.OpenRouter, body)
        assertNull(reason)
        assertEquals("{\"word\":\"بيت\",\"line\":\"في البيت\"}", text)

        val parts = """
            {"choices":[{"message":{"content":[{"type":"text","text":"{\"word\":"},{"type":"text","text":"\"دار\"}"}]}}]}
        """.trimIndent()
        val (joined, _) = AiPrompt.extractText(AiProvider.Nvidia, parts)
        assertEquals("{\"word\":\"دار\"}", joined)
    }

    @Test
    fun extractOpenAiReasoningOnlyGivesExplanation() {
        // модель всё съела размышлениями: content null, finish_reason length
        val body = """{"choices":[{"message":{"content":null,"reasoning":"..."},"finish_reason":"length"}]}"""
        val (text, reason) = AiPrompt.extractText(AiProvider.OpenRouter, body)
        assertEquals("", text)
        assertTrue(reason!!.contains("лимит"))
    }

    @Test
    fun extractErrorFromBody() {
        val body = """{"error":{"message":"Reasoning is mandatory for this endpoint and cannot be disabled.","code":400}}"""
        val (text, reason) = AiPrompt.extractText(AiProvider.OpenRouter, body)
        assertEquals("", text)
        assertTrue(reason!!.contains("Reasoning is mandatory"))
        assertTrue(reason.contains("400"))
        assertEquals("bad key", AiPrompt.errorMessage("""{"error":"bad key"}"""))
        assertNull(AiPrompt.errorMessage("""{"ok":true}"""))
        assertNull(AiPrompt.errorMessage("not json"))
    }

    // ------------------------------------------------------------ разбор ответа

    @Test
    fun parsesPlainJsonAnswer() {
        val a = AiPrompt.parseAnswer("""{"word":"الكتاب","line":"الكتاب خير جليس"}""")
        assertEquals("الكتاب", a?.word)
        assertEquals("الكتاب خير جليس", a?.line)
    }

    @Test
    fun parsesFencedJson() {
        val raw = "```json\n{\"word\": \"ذَهَبَ\", \"line\": \"ذَهَبَ الطالب إلى المدرسة\"}\n```"
        val a = AiPrompt.parseAnswer(raw)
        assertEquals("ذَهَبَ", a?.word)
        assertEquals("ذَهَبَ الطالب إلى المدرسة", a?.line)
    }

    @Test
    fun parsesJsonInsideChatter() {
        val raw = "Конечно! Вот ответ: {\"word\":\"دار\",\"line\":\"هذه دار كبيرة\"} — надеюсь, помог."
        val a = AiPrompt.parseAnswer(raw)
        assertEquals("دار", a?.word)
        assertEquals("هذه دار كبيرة", a?.line)
    }

    @Test
    fun keyCaseAndAliasesAreTolerated() {
        val a = AiPrompt.parseAnswer("""{"Word":"علم","LINE":"طلب العلم"}""")
        assertEquals("علم", a?.word)
        assertEquals("طلب العلم", a?.line)
        val alias = AiPrompt.parseAnswer("""{"word":"علم","sentence":"طلب العلم فريضة"}""")
        assertEquals("طلب العلم فريضة", alias?.line)
        val arrayLine = AiPrompt.parseAnswer("""{"word":"علم","line":["طلب العلم","فريضة"]}""")
        assertEquals("طلب العلم فريضة", arrayLine?.line)
    }

    @Test
    fun bracesInsideStringsDoNotBreakScan() {
        val a = AiPrompt.parseAnswer("""{"word":"بيت","line":"قال {هو} بيتا"}""")
        assertEquals("بيت", a?.word)
        assertEquals("قال {هو} بيتا", a?.line)
    }

    @Test
    fun plainWordAnswerIsAccepted() {
        val a = AiPrompt.parseAnswer("الكتاب")
        assertEquals("الكتاب", a?.word)
        val labelled = AiPrompt.parseAnswer("слово: الكتاب\nстрока: الكتاب خير")
        assertEquals("الكتاب", labelled?.word)
    }

    @Test
    fun nonArabicAnswerIsRejected() {
        assertNull(AiPrompt.parseAnswer("""{"word":"hello","line":"hello world"}"""))
        assertNull(AiPrompt.parseAnswer("sorry, I cannot read this"))
        assertNull(AiPrompt.parseAnswer(""))
        assertNull(AiPrompt.parseAnswer("   "))
    }

    @Test
    fun jsonWithoutWordIsRejectedNotGuessed() {
        // строка есть, слова нет: подставлять первое слово строки нельзя
        assertNull(AiPrompt.parseAnswer("""{"line":"الكتاب خير جليس"}"""))
        assertNull(AiPrompt.parseAnswer("""{"word":"","line":"الكتاب خير جليس"}"""))
    }

    @Test
    fun wordIsTrimmedToArabicRunKeepingDiacritics() {
        // звёздочки и пояснение отрезаются, огласовка на конце слова остаётся
        val a = AiPrompt.parseAnswer("""{"word":"**الكتابُ** (book)","line":"الكتاب خير"}""")
        assertEquals("الكتابُ", a?.word)
        val withHarakat = AiPrompt.parseAnswer("""{"word":"الْكِتَابُ","line":"x"}""")
        assertEquals("الْكِتَابُ", withHarakat?.word)
        // татвиль-удлинение на конце в слово не идёт
        assertEquals("كتاب", AiPrompt.cleanWord("كتابــــ"))
        assertEquals("", AiPrompt.cleanWord("... --- ..."))
    }

    @Test
    fun lineIsCleanedToSingleLine() {
        val a = AiPrompt.parseAnswer("""{"word":"كتاب","line":"  هذا   كتاب\u00A0جديد\nثاني سطر  "}""")
        assertEquals("هذا كتاب جديد ثاني سطر", a?.line)
    }

    @Test
    fun missingLineFallsBackToGivenLine() {
        val a = AiPrompt.parseAnswer("""{"word":"كتاب"}""", fallbackLine = "هذا كتاب")
        assertEquals("كتاب", a?.word)
        assertEquals("هذا كتاب", a?.line)
    }

    @Test
    fun stripFencesWithoutLanguage() {
        assertEquals("abc", AiPrompt.stripFences("```\nabc\n```"))
        assertEquals("abc", AiPrompt.stripFences("abc"))
        assertEquals("{\"a\":1}", AiPrompt.stripFences("```json\n{\"a\":1}\n```"))
    }

    @Test
    fun jsonWithBraceInFirstBrokenObjectFindsSecond() {
        // первый «объект» битый (не закрыт по правилам строк), второй корректный
        val text = """{broken "x" {"word":"قلم","line":"قلم جميل"}"""
        val a = AiPrompt.parseAnswer(text)
        assertEquals("قلم", a?.word)
        assertEquals("قلم جميل", a?.line)
    }

    @Test
    fun answerEqualsParseAnswer() {
        val a = AiPrompt.answer("""{"word":"قلم","line":"قلم جميل"}""")
        assertNotNull(a)
    }
}
