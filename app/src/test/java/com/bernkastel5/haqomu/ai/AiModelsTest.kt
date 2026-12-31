package com.bernkastel5.haqomu.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Списки моделей провайдеров: отбор моделей с приёмом изображений, пагинация
 * Gemini, сохранение каталога и фильтр по имени.
 */
class AiModelsTest {

    private val openRouterJson = """
        {"data":[
          {"id":"google/gemini-2.5-flash","name":"Gemini 2.5 Flash",
           "architecture":{"input_modalities":["image","text","file"],"output_modalities":["text"]}},
          {"id":"openai/gpt-4o-mini","name":"GPT-4o mini",
           "architecture":{"input_modalities":["file","image","text"],"output_modalities":["text"]}},
          {"id":"acme/text-only","name":"Text only",
           "architecture":{"input_modalities":["text"],"output_modalities":["text"]}},
          {"id":"acme/image-out","name":"Image out",
           "architecture":{"input_modalities":["image","text"],"output_modalities":["image"]}},
          {"id":"acme/audio-out","name":"Audio out",
           "architecture":{"input_modalities":["image","text"],"output_modalities":["audio"]}},
          {"id":"broken/row"}
        ]}
    """.trimIndent()

    @Test
    fun openRouterKeepsImageToTextModels() {
        val models = AiModels.parse(AiProvider.OpenRouter, openRouterJson)
        assertEquals(listOf("google/gemini-2.5-flash", "openai/gpt-4o-mini"), models.map { it.id }.sorted())
        val flash = models.first { it.id == "google/gemini-2.5-flash" }
        assertEquals("Gemini 2.5 Flash", flash.title)
    }

    @Test
    fun openRouterAcceptsServerFilteredShape() {
        // Ответ сервера с фильтром ?input_modalities=image имеет ту же структуру.
        val models = AiModels.parse(AiProvider.OpenRouter, openRouterJson)
        assertFalse(models.any { it.id == "acme/text-only" })
    }

    private val geminiJson = """
        {"models":[
          {"name":"models/gemini-2.5-flash","displayName":"Gemini 2.5 Flash",
           "supportedGenerationMethods":["generateContent","countTokens"]},
          {"name":"models/gemini-2.0-flash","displayName":"Gemini 2.0 Flash",
           "supportedGenerationMethods":["generateContent"]},
          {"name":"models/text-embedding-004","supportedGenerationMethods":["embedContent"]},
          {"name":"models/gemini-embedding-001","supportedGenerationMethods":["embedContent","generateContent"]},
          {"name":"models/imagen-3.0-generate-002","supportedGenerationMethods":["predict"]},
          {"name":"models/imagen-4.0-generate-001","supportedGenerationMethods":["predict"]},
          {"name":"models/veo-2.0-generate-001","supportedGenerationMethods":["predictLongRunning"]},
          {"name":"models/gemini-2.5-flash-image","displayName":"Gemini 2.5 Flash Image",
           "supportedGenerationMethods":["generateContent"]},
          {"name":"models/gemini-2.5-flash-preview-native-audio-dialog",
           "supportedGenerationMethods":["generateContent","bidiGenerateContent"]},
          {"name":"models/gemini-2.5-flash-preview-tts","supportedGenerationMethods":["generateContent"]},
          {"name":"models/gemma-3-27b-it","supportedGenerationMethods":["generateContent"]},
          {"name":"models/learnlm-1.5-pro-experimental","supportedGenerationMethods":["generateContent"]},
          {"name":"models/chat-bison-001","supportedGenerationMethods":["generateMessage"]}
        ],
        "nextPageToken":"tok-1"}
    """.trimIndent()

    @Test
    fun geminiKeepsGeminiTextModelsAndSkipsNonVisionFamilies() {
        val (models, token) = AiModels.parsePage(AiProvider.Gemini, geminiJson)
        assertEquals(listOf("gemini-2.0-flash", "gemini-2.5-flash"), models.map { it.id })
        assertEquals("Gemini 2.5 Flash", models.first { it.id == "gemini-2.5-flash" }.title)
        // у модели с displayName имя берётся из списка
        assertEquals("Gemini 2.0 Flash", models.first { it.id == "gemini-2.0-flash" }.title)
        assertEquals("tok-1", token)
    }

    private val nvidiaJson = """
        {"object":"list","data":[
          {"id":"meta/llama-3.2-11b-vision-instruct","object":"model","created":1,"owned_by":"meta"},
          {"id":"meta/llama-3.2-90b-vision-instruct","object":"model","created":1,"owned_by":"meta"},
          {"id":"meta/llama-3.1-70b-instruct","object":"model","created":1,"owned_by":"meta"},
          {"id":"meta/llama-3.1-8b-instruct","object":"model","created":1,"owned_by":"meta"},
          {"id":"qwen/qwen2.5-vl-72b-instruct","object":"model","created":1,"owned_by":"qwen"},
          {"id":"nvidia/llama-3.1-nemotron-70b-instruct","object":"model","created":1,"owned_by":"nvidia"},
          {"id":"google/gemma-3-27b-it","object":"model","created":1,"owned_by":"google"},
          {"id":"microsoft/phi-3.5-vision-instruct","object":"model","created":1,"owned_by":"microsoft"},
          {"id":"mistralai/pixtral-12b","object":"model","created":1,"owned_by":"mistral"},
          {"id":"deepseek-ai/deepseek-v3","object":"model","created":1,"owned_by":"deepseek"},
          {"id":"openai/llava-next","object":"model","created":1,"owned_by":"openai"},
          {"id":"nvidia/llama-3.1-nemotron-nano-vl-8b-v1","object":"model","created":1,"owned_by":"nvidia"}
        ]}
    """.trimIndent()

    @Test
    fun nvidiaKeepsVisionModels() {
        val models = AiModels.parse(AiProvider.Nvidia, nvidiaJson).map { it.id }
        assertTrue(models.contains("meta/llama-3.2-11b-vision-instruct"))
        assertTrue(models.contains("qwen/qwen2.5-vl-72b-instruct"))
        assertTrue(models.contains("google/gemma-3-27b-it"))
        assertTrue(models.contains("microsoft/phi-3.5-vision-instruct"))
        assertTrue(models.contains("mistralai/pixtral-12b"))
        assertTrue(models.contains("nvidia/llama-3.1-nemotron-nano-vl-8b-v1"))
        assertFalse(models.contains("meta/llama-3.1-70b-instruct"))
        assertFalse(models.contains("meta/llama-3.1-8b-instruct"))
        assertFalse(models.contains("nvidia/llama-3.1-nemotron-70b-instruct"))
        assertFalse(models.contains("deepseek-ai/deepseek-v3"))
    }

    @Test
    fun nameRulesForGemini() {
        assertTrue(AiModels.isGeminiImageCapable("gemini-2.5-flash"))
        assertTrue(AiModels.isGeminiImageCapable("gemini-2.0-flash-lite"))
        assertTrue(AiModels.isGeminiImageCapable("gemini-2.5-pro"))
        assertTrue(AiModels.isGeminiImageCapable("gemini-3-flash-preview"))
        assertFalse(AiModels.isGeminiImageCapable("gemini-2.5-flash-image"))
        assertFalse(AiModels.isGeminiImageCapable("gemini-2.5-flash-preview-tts"))
        assertFalse(AiModels.isGeminiImageCapable("gemini-2.5-flash-preview-native-audio-dialog"))
        assertFalse(AiModels.isGeminiImageCapable("gemini-2.5-flash-live"))
        assertFalse(AiModels.isGeminiImageCapable("gemini-embedding-001"))
        assertFalse(AiModels.isGeminiImageCapable("gemma-3-27b-it"))
        assertFalse(AiModels.isGeminiImageCapable("learnlm-1.5-pro-experimental"))
        assertFalse(AiModels.isGeminiImageCapable("text-embedding-004"))
    }

    @Test
    fun nameRulesForNvidiaDoNotCatchWordsContainingVlOrVision() {
        // «village» содержит «vila»? нет: «vila» ищется как токен, а не подстрока
        assertFalse(AiModels.isNvidiaVision("acme/village-7b"))
        assertFalse(AiModels.isNvidiaVision("acme/visionary-7b"))
        assertTrue(AiModels.isNvidiaVision("acme/foo-vl-instruct"))
        assertTrue(AiModels.isNvidiaVision("acme/foo_vision"))
        assertFalse(AiModels.isNvidiaVision("meta/llama-3.1-70b-instruct"))
    }

    @Test
    fun parseErrorsAreExplained() {
        var message = ""
        try {
            AiModels.parse(AiProvider.OpenRouter, "not json")
        } catch (e: IllegalArgumentException) {
            message = e.message ?: ""
        }
        assertTrue(message.isNotEmpty())
        var failed = false
        try {
            AiModels.parse(AiProvider.OpenRouter, "[1,2]")
        } catch (e: IllegalArgumentException) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test
    fun emptyListsAreNotErrors() {
        assertEquals(0, AiModels.parse(AiProvider.OpenRouter, """{"data":[]}""").size)
        assertEquals(0, AiModels.parse(AiProvider.Gemini, """{"models":[]}""").size)
        assertEquals(0, AiModels.parse(AiProvider.Nvidia, """{"data":[]}""").size)
    }

    @Test
    fun catalogRoundTripAndFingerprint() {
        val models = listOf(AiModel("b/model", "Model B"), AiModel("a/model", "Model A"))
        val json = AiModels.encodeCatalog("fp1", models)
        val decoded = AiModels.decodeCatalog(json)
        assertNotNull(decoded)
        assertEquals("fp1", decoded!!.fingerprint)
        assertEquals(models, decoded.models)
        assertNull(AiModels.decodeCatalog(null))
        assertNull(AiModels.decodeCatalog(""))
        assertNull(AiModels.decodeCatalog("{bad"))
        assertNull(AiModels.decodeCatalog("""{"models":[]}"""))
    }

    @Test
    fun fingerprintFollowsKey() {
        val a = AiModels.fingerprint("key-one")
        val b = AiModels.fingerprint("key-two")
        assertFalse(a == b)
        assertEquals(a, AiModels.fingerprint("  key-one  "))
        assertTrue(a.endsWith("-7"))
        assertFalse(a.contains("key-one"))
    }

    @Test
    fun filterByWordsAndCaseInsensitive() {
        val models = listOf(
            AiModel("google/gemini-2.5-flash", "Gemini 2.5 Flash"),
            AiModel("openai/gpt-4o-mini", "GPT-4o mini"),
            AiModel("meta/llama-3.2-vision", "Llama 3.2 Vision"),
        )
        assertEquals(3, AiModels.filter(models, "  ").size)
        assertEquals(listOf("google/gemini-2.5-flash"), AiModels.filter(models, "GEMINI").map { it.id })
        assertEquals(listOf("meta/llama-3.2-vision"), AiModels.filter(models, "llama vision").map { it.id })
        assertEquals(0, AiModels.filter(models, "gemini vision").size)
    }
}
