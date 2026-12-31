package com.bernkastel5.haqomu.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Клиент провайдеров на подменённом транспорте: запросы не выходят в сеть, зато
 * проверяется вся логика — пагинация Gemini, отступление по спорным параметрам,
 * отказ от повтора при ошибке ключа или модели, тексты ошибок.
 */
class AiClientTest {

    private class Call(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

    private class Fake(private val responder: (Call) -> AiClient.HttpResult) : AiClient.Transport {
        val calls = ArrayList<Call>()
        override fun call(method: String, url: String, headers: Map<String, String>, body: String?): AiClient.HttpResult {
            val c = Call(method, url, headers, body)
            calls.add(c)
            return responder(c)
        }
    }

    private fun ok(body: String) = AiClient.HttpResult(200, body)

    // ------------------------------------------------------------ список моделей

    @Test
    fun fetchModelsFollowsGeminiPagesAndDeduplicates() {
        val page1 = """{"models":[{"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]}],"nextPageToken":"p2"}"""
        val page2 = """{"models":[{"name":"models/gemini-2.0-flash","supportedGenerationMethods":["generateContent"]},
            {"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]}]}"""
        val fake = Fake { c ->
            if (c.url.contains("pageToken=p2")) ok(page2) else ok(page1)
        }
        val models = AiClient.fetchModels(AiProvider.Gemini, "KEY", fake)
        assertEquals(listOf("gemini-2.0-flash", "gemini-2.5-flash"), models.map { it.id })
        assertEquals(2, fake.calls.size)
        assertTrue(fake.calls[0].url.startsWith("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000"))
        assertTrue(fake.calls[1].url.endsWith("&pageToken=p2"))
        assertEquals("KEY", fake.calls[0].headers["x-goog-api-key"])
        assertEquals("GET", fake.calls[0].method)
    }

    @Test
    fun fetchModelsStopsAtPageLimit() {
        val page = """{"models":[{"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]}],"nextPageToken":"again"}"""
        var n = 0
        val fake = Fake {
            n++
            ok(if (n == 1) page else page.replace("gemini-2.5-flash", "gemini-2.5-pro"))
        }
        val models = AiClient.fetchModels(AiProvider.Gemini, "KEY", fake, maxPages = 3)
        assertEquals(3, fake.calls.size)
        assertEquals(2, models.size)
    }

    @Test
    fun fetchModelsRequiresKeyWherePrivate() {
        var failed = false
        try {
            AiClient.fetchModels(AiProvider.Gemini, "  ", Fake { error("не должно звонить") })
        } catch (e: AiClient.AiException) {
            failed = true
            assertTrue(e.message!!.contains("ключ"))
        }
        assertTrue(failed)
    }

    @Test
    fun fetchModelsOpenRouterWorksWithoutKey() {
        val fake = Fake {
            ok("""{"data":[{"id":"a/vision","name":"A","architecture":{"input_modalities":["image"],"output_modalities":["text"]}}]}""")
        }
        val models = AiClient.fetchModels(AiProvider.OpenRouter, "", fake)
        assertEquals(listOf("a/vision"), models.map { it.id })
        assertFalse(fake.calls[0].headers.containsKey("Authorization"))
    }

    @Test
    fun fetchModelsHttpErrorIsReadable() {
        val fake = Fake { AiClient.HttpResult(401, """{"error":{"message":"API key not valid. Please pass a valid API key.","code":401}}""") }
        var message = ""
        try {
            AiClient.fetchModels(AiProvider.Gemini, "BAD", fake)
        } catch (e: AiClient.AiException) {
            message = e.message ?: ""
        }
        assertTrue(message.contains("401"))
        assertTrue(message.contains("API key not valid"))
    }

    @Test
    fun fetchModelsBadJsonIsExplained() {
        val fake = Fake { ok("<html>gateway</html>") }
        var message = ""
        try {
            AiClient.fetchModels(AiProvider.Nvidia, "K", fake)
        } catch (e: AiClient.AiException) {
            message = e.message ?: ""
        }
        assertTrue(message.contains("список моделей"))
    }

    @Test
    fun fetchModelsNetworkErrorIsTranslated() {
        val fake = Fake { throw java.net.UnknownHostException("Unable to resolve host \"openrouter.ai\"") }
        var message = ""
        try {
            AiClient.fetchModels(AiProvider.OpenRouter, "", fake)
        } catch (e: AiClient.AiException) {
            message = e.message ?: ""
        }
        assertTrue(message.contains("не найден"))
    }

    // ------------------------------------------------------------ распознавание

    private val geminiReply = """{"candidates":[{"content":{"parts":[{"text":"{\"word\":\"كتاب\",\"line\":\"هذا كتاب\"}"}]},"finishReason":"STOP"}]}"""
    private val openRouterReply = """{"choices":[{"message":{"content":"{\"word\":\"علم\",\"line\":\"طلب العلم\"}"},"finish_reason":"stop"}]}"""

    @Test
    fun recognizeGeminiPostsToModelUrl() {
        val fake = Fake { ok(geminiReply) }
        val a = AiClient.recognize(AiProvider.Gemini, "KEY", "models/gemini-2.5-flash", "QUJD", "image/png", fake)
        assertEquals("كتاب", a.word)
        assertEquals("هذا كتاب", a.line)
        assertEquals(1, fake.calls.size)
        val call = fake.calls[0]
        assertEquals("POST", call.method)
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            call.url,
        )
        assertEquals("KEY", call.headers["x-goog-api-key"])
        assertTrue(call.body!!.contains("\"data\":\"QUJD\""))
    }

    @Test
    fun recognizeOpenRouterFallsBackWhenReasoningCannotBeDisabled() {
        val refusal = """{"error":{"message":"Reasoning is mandatory for this endpoint and cannot be disabled.","code":400}}"""
        val fake = Fake { c ->
            if (c.body!!.contains("\"reasoning\"")) AiClient.HttpResult(400, refusal) else ok(openRouterReply)
        }
        val a = AiClient.recognize(AiProvider.OpenRouter, "OR-KEY", "google/gemini-3.5-flash-lite", "QUJD", "image/png", fake)
        assertEquals("علم", a.word)
        assertEquals(2, fake.calls.size)
        assertTrue(fake.calls[0].body!!.contains("\"effort\":\"none\""))
        assertFalse(fake.calls[1].body!!.contains("\"reasoning\""))
        assertTrue(fake.calls[1].body!!.contains("\"max_tokens\":1024"))
        assertEquals("Bearer OR-KEY", fake.calls[1].headers["Authorization"])
    }

    @Test
    fun recognizeOpenRouterDropsJsonModeIfRejected() {
        val refusal = """{"error":{"message":"response_format json_object is not supported by this model","code":400}}"""
        val fake = Fake { c ->
            val body = c.body ?: ""
            when {
                body.contains("\"effort\":\"none\"") -> AiClient.HttpResult(400, refusal)
                body.contains("response_format") -> AiClient.HttpResult(400, refusal)
                else -> ok(openRouterReply)
            }
        }
        val a = AiClient.recognize(AiProvider.OpenRouter, "K", "m", "QUJD", "image/png", fake)
        assertEquals("علم", a.word)
        assertEquals(3, fake.calls.size)
        assertFalse(fake.calls[2].body!!.contains("response_format"))
        assertFalse(fake.calls[2].body!!.contains("reasoning"))
    }

    @Test
    fun recognizeDoesNotRetryAuthOrModelErrors() {
        val cases = listOf(
            400 to """{"error":{"message":"API key not valid","code":400}}""",
            401 to """{"error":{"message":"Unauthorized"}}""",
            403 to """{"error":"forbidden"}""",
            404 to """{"error":{"message":"model not found"}}""",
            400 to """{"error":{"message":"The model `x` does not exist","code":400}}""",
            429 to """{"error":{"message":"rate limit"}}""",
            500 to """{"error":{"message":"server exploded"}}""",
        )
        for ((code, body) in cases) {
            val fake = Fake { AiClient.HttpResult(code, body) }
            var failed = false
            try {
                AiClient.recognize(AiProvider.OpenRouter, "K", "m", "QUJD", "image/png", fake)
            } catch (_: AiClient.AiException) {
                failed = true
            }
            assertTrue("должна быть ошибка для $code", failed)
            assertEquals("повтор не нужен для $code $body", 1, fake.calls.size)
        }
    }

    @Test
    fun recognizeNvidiaFallsBackWithoutResponseFormat() {
        val textOnly = """{"choices":[{"message":{"content":"Конечно! {\"word\":\"دار\",\"line\":\"هذه دار\"}"},"finish_reason":"stop"}]}"""
        val fake = Fake { c ->
            if (c.body!!.contains("response_format")) {
                AiClient.HttpResult(400, """{"error":"response_format json_object is not supported"}""")
            } else {
                ok(textOnly)
            }
        }
        val a = AiClient.recognize(AiProvider.Nvidia, "NV-KEY", "meta/llama-3.2-11b-vision-instruct", "QUJD", "image/png", fake)
        assertEquals("دار", a.word)
        assertEquals("هذه دار", a.line)
        assertEquals(2, fake.calls.size)
        assertEquals("https://integrate.api.nvidia.com/v1/chat/completions", fake.calls[0].url)
    }

    @Test
    fun recognizeGeminiRetriesWithoutThinkingBudgetOn400() {
        val fake = Fake { c ->
            if (c.body!!.contains("thinkingBudget")) {
                AiClient.HttpResult(400, """{"error":{"message":"thinkingBudget is not supported for this model","code":400}}""")
            } else {
                ok(geminiReply)
            }
        }
        val a = AiClient.recognize(AiProvider.Gemini, "K", "gemini-4-example", "QUJD", "image/png", fake)
        assertEquals("كتاب", a.word)
        assertEquals(2, fake.calls.size)
        assertFalse(fake.calls[1].body!!.contains("thinkingConfig"))
    }

    @Test
    fun recognizeRetriesNextAttemptWhenAnswerIsEmpty() {
        // первая попытка (без размышлений) вернула пустой content, вторая — слово
        val fake = Fake { c ->
            if (c.body!!.contains("\"reasoning\"")) {
                ok("""{"choices":[{"message":{"content":null},"finish_reason":"length"}]}""")
            } else {
                ok(openRouterReply)
            }
        }
        val a = AiClient.recognize(AiProvider.OpenRouter, "K", "m", "QUJD", "image/png", fake)
        assertEquals("علم", a.word)
        assertEquals(2, fake.calls.size)
    }

    @Test
    fun recognizeStopsAfterAllAttemptsAreEmpty() {
        val fake = Fake { ok("""{"choices":[{"message":{"content":null},"finish_reason":"length"}]}""") }
        var message = ""
        try {
            AiClient.recognize(AiProvider.OpenRouter, "K", "m", "QUJD", "image/png", fake)
        } catch (e: AiClient.AiException) {
            message = e.message ?: ""
        }
        assertEquals(3, fake.calls.size)
        assertTrue(message.contains("лимит"))
    }

    @Test
    fun recognizeBlankKeyOrModelFailsBeforeNetwork() {
        val fake = Fake { error("сеть не должна вызываться") }
        var failed = 0
        try {
            AiClient.recognize(AiProvider.Gemini, "", "m", "QUJD", "image/png", fake)
        } catch (_: AiClient.AiException) {
            failed++
        }
        try {
            AiClient.recognize(AiProvider.Gemini, "K", "  ", "QUJD", "image/png", fake)
        } catch (_: AiClient.AiException) {
            failed++
        }
        assertEquals(2, failed)
        assertEquals(0, fake.calls.size)
    }

    @Test
    fun recognizeRejectsNonSchemaAnswer() {
        val fake = Fake { ok("""{"choices":[{"message":{"content":"I cannot see any Arabic text."}}]}""") }
        var message = ""
        try {
            AiClient.recognize(AiProvider.OpenRouter, "K", "m", "QUJD", "image/png", fake)
        } catch (e: AiClient.AiException) {
            message = e.message ?: ""
        }
        assertTrue(message.contains("не по схеме"))
    }

    @Test
    fun recognizeReportsTruncatedAnswer() {
        val fake = Fake { ok("""{"choices":[{"message":{"content":null},"finish_reason":"length"}]}""") }
        var message = ""
        try {
            AiClient.recognize(AiProvider.OpenRouter, "K", "m", "QUJD", "image/png", fake)
        } catch (e: AiClient.AiException) {
            message = e.message ?: ""
        }
        assertTrue(message.contains("лимит"))
    }

    @Test
    fun httpErrorTexts() {
        assertTrue(AiClient.httpError(AiClient.HttpResult(401, "")).message!!.contains("ключ API"))
        assertTrue(AiClient.httpError(AiClient.HttpResult(402, "")).message!!.contains("средств"))
        assertTrue(AiClient.httpError(AiClient.HttpResult(404, "")).message!!.contains("не найдены"))
        assertTrue(AiClient.httpError(AiClient.HttpResult(429, "")).message!!.contains("429"))
        assertTrue(AiClient.httpError(AiClient.HttpResult(502, "Bad gateway")).message!!.contains("Bad gateway"))
        assertTrue(AiClient.httpError(AiClient.HttpResult(418, "")).message!!.contains("418"))
    }

    @Test
    fun tokenEncodingKeepsUrlSafeCharacters() {
        val fake = Fake { ok("""{"models":[]}""") }
        AiClient.fetchModels(AiProvider.Gemini, "K", fake)
        // nextPageToken из ответа пуст — вторых вызовов нет; проверим кодирование на готовом токене
        val page = """{"models":[],"nextPageToken":"a b/c+d"}"""
        val fake2 = Fake { c -> if (c.url.contains("pageToken")) ok("""{"models":[]}""") else ok(page) }
        AiClient.fetchModels(AiProvider.Gemini, "K", fake2)
        assertTrue(fake2.calls[1].url.endsWith("pageToken=a%20b%2Fc%2Bd"))
    }
}
