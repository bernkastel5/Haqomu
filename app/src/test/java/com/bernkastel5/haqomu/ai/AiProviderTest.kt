package com.bernkastel5.haqomu.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Адреса и заголовки провайдеров: ключ уходит в заголовке, а не в адресе;
 * модель Gemini в адресе без префикса `models/`; списку OpenRouter ключ не нужен.
 */
class AiProviderTest {

    @Test
    fun providerIdsRoundTrip() {
        for (p in AiProvider.entries) assertEquals(p, AiProvider.fromId(p.id))
        assertEquals(AiProvider.Gemini, AiProvider.fromId(null))
        assertEquals(AiProvider.Gemini, AiProvider.fromId("unknown"))
    }

    @Test
    fun modelListUrls() {
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models",
            AiEndpoints.modelsUrl(AiProvider.Gemini),
        )
        assertEquals("https://openrouter.ai/api/v1/models", AiEndpoints.modelsUrl(AiProvider.OpenRouter))
        assertEquals("https://integrate.api.nvidia.com/v1/models", AiEndpoints.modelsUrl(AiProvider.Nvidia))
    }

    @Test
    fun generateUrls() {
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            AiEndpoints.generateUrl(AiProvider.Gemini, "models/gemini-2.5-flash"),
        )
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            AiEndpoints.generateUrl(AiProvider.OpenRouter, "google/gemini-2.5-flash"),
        )
        assertEquals(
            "https://integrate.api.nvidia.com/v1/chat/completions",
            AiEndpoints.generateUrl(AiProvider.Nvidia, "meta/llama-3.2-11b-vision-instruct"),
        )
    }

    @Test
    fun geminiModelIdIsCleaned() {
        assertEquals("gemini-2.5-flash", AiEndpoints.geminiModelId("  models/gemini-2.5-flash "))
        assertEquals("gemini-2.5-pro", AiEndpoints.geminiModelId("gemini-2.5-pro"))
        assertEquals("a%20b", AiEndpoints.geminiModelId("a b"))
    }

    @Test
    fun apiKeyGoesToHeaderNeverToUrl() {
        for (p in AiProvider.entries) {
            val headers = AiEndpoints.generateHeaders(p, "SECRET")
            assertEquals("SECRET", headers["x-goog-api-key"] ?: headers["Authorization"]?.removePrefix("Bearer "))
            val url = AiEndpoints.generateUrl(p, "m")
            assertFalse(url.contains("SECRET"))
            assertFalse(url.contains("key="))
        }
    }

    @Test
    fun modelsHeadersUseKeyOnlyWhereNeeded() {
        val gemini = AiEndpoints.modelsHeaders(AiProvider.Gemini, "K")
        assertEquals("K", gemini["x-goog-api-key"])
        val openRouterEmpty = AiEndpoints.modelsHeaders(AiProvider.OpenRouter, "")
        assertTrue(openRouterEmpty.containsKey("User-Agent"))
        assertFalse(openRouterEmpty.containsKey("Authorization"))
        val openRouter = AiEndpoints.modelsHeaders(AiProvider.OpenRouter, "K")
        assertEquals("Bearer K", openRouter["Authorization"])
        val nvidia = AiEndpoints.modelsHeaders(AiProvider.Nvidia, "K")
        assertEquals("Bearer K", nvidia["Authorization"])
    }

    @Test
    fun keyNeededForModelsOnlyWhereListIsPrivate() {
        assertTrue(AiEndpoints.needsKeyForModels(AiProvider.Gemini))
        assertTrue(AiEndpoints.needsKeyForModels(AiProvider.Nvidia))
        assertFalse(AiEndpoints.needsKeyForModels(AiProvider.OpenRouter))
    }

    @Test
    fun generateAndModelsHeadersAreSeparate() {
        val generate = AiEndpoints.generateHeaders(AiProvider.Gemini, "K")
        assertTrue(generate["Content-Type"]!!.startsWith("application/json"))
        val models = AiEndpoints.modelsHeaders(AiProvider.Gemini, "K")
        assertFalse(models.containsKey("Content-Type"))
    }
}
