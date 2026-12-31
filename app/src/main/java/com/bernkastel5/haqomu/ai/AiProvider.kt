package com.bernkastel5.haqomu.ai

/**
 * Провайдеры ИИ для распознавания слов на сканах (решение заказчика, ADR-0012).
 *
 * Три провайдера: Gemini (Google), OpenRouter (агрегатор моделей), NVIDIA (NIM).
 * У каждого свой адрес списка моделей и свой адрес запроса распознавания;
 * ключ API пользователь вводит сам, приложение не проверяет его пробным запросом:
 * список моделей запрашивается по кнопке, а сама модель проверяется на первом тапе.
 */
enum class AiProvider(val id: String) {
    Gemini("gemini"),
    OpenRouter("openrouter"),
    Nvidia("nvidia");

    companion object {
        fun fromId(id: String?): AiProvider =
            entries.firstOrNull { it.id == id } ?: Gemini
    }
}

/**
 * Адреса провайдеров и заголовки авторизации. Только адреса и правила запроса:
 * сеть здесь не трогается, чтобы модуль проверялся на обычной JVM.
 */
object AiEndpoints {

    const val GEMINI_BASE = "https://generativelanguage.googleapis.com/v1beta"
    const val OPENROUTER_BASE = "https://openrouter.ai/api/v1"
    const val NVIDIA_BASE = "https://integrate.api.nvidia.com/v1"

    const val USER_AGENT = "Haqomu-Android"

    /** Список моделей провайдера (строка запроса без параметров). */
    fun modelsUrl(provider: AiProvider): String = when (provider) {
        AiProvider.Gemini -> "$GEMINI_BASE/models"
        AiProvider.OpenRouter -> "$OPENROUTER_BASE/models"
        AiProvider.Nvidia -> "$NVIDIA_BASE/models"
    }

    /** Адрес запроса распознавания для выбранной модели. */
    fun generateUrl(provider: AiProvider, model: String): String = when (provider) {
        AiProvider.Gemini -> "$GEMINI_BASE/models/${geminiModelId(model)}:generateContent"
        AiProvider.OpenRouter -> "$OPENROUTER_BASE/chat/completions"
        AiProvider.Nvidia -> "$NVIDIA_BASE/chat/completions"
    }

    /** Имя модели Gemini в адресе: без префикса `models/` и без пробелов. */
    fun geminiModelId(model: String): String {
        val trimmed = model.trim().removePrefix("models/")
        return trimmed.replace(" ", "%20")
    }

    /**
     * Заголовки запроса списка моделей. Для OpenRouter список публичный, но если
     * ключ есть, он передаётся (видны и модели аккаунта).
     */
    fun modelsHeaders(provider: AiProvider, apiKey: String): Map<String, String> {
        val key = apiKey.trim()
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = USER_AGENT
        when (provider) {
            AiProvider.Gemini -> if (key.isNotEmpty()) headers["x-goog-api-key"] = key
            AiProvider.OpenRouter -> if (key.isNotEmpty()) headers["Authorization"] = "Bearer $key"
            AiProvider.Nvidia -> if (key.isNotEmpty()) headers["Authorization"] = "Bearer $key"
        }
        return headers
    }

    /** Заголовки запроса распознавания. */
    fun generateHeaders(provider: AiProvider, apiKey: String): Map<String, String> {
        val key = apiKey.trim()
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = USER_AGENT
        headers["Content-Type"] = "application/json; charset=utf-8"
        when (provider) {
            AiProvider.Gemini -> headers["x-goog-api-key"] = key
            AiProvider.OpenRouter -> {
                headers["Authorization"] = "Bearer $key"
                headers["X-Title"] = "Haqomu"
            }
            AiProvider.Nvidia -> headers["Authorization"] = "Bearer $key"
        }
        return headers
    }

    /** Нужен ли ключ для запроса списка моделей. */
    fun needsKeyForModels(provider: AiProvider): Boolean = provider != AiProvider.OpenRouter
}
