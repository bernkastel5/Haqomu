package com.bernkastel5.haqomu.ai

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Клиент провайдеров ИИ: список моделей по ключу и один запрос распознавания.
 *
 * Сеть — стандартный `HttpURLConnection` (как в `pack/PackDownloader.kt`), без
 * сторонних библиотек; поэтому модуль проверяется на JVM с подменённым транспортом.
 *
 * Никаких «проверочных» запросов к модели здесь нет: список моделей — по кнопке
 * в настройках, а сама модель проверяется на первом тапе пользователем (решение
 * заказчика).
 */
object AiClient {

    /** Ответ HTTP: код и тело как строка. */
    data class HttpResult(val code: Int, val body: String)

    /** Функция транспорта: метод, адрес, заголовки, тело (null для GET). */
    fun interface Transport {
        fun call(method: String, url: String, headers: Map<String, String>, body: String?): HttpResult
    }

    /** Ошибка с человекочитаемым текстом для экрана. */
    class AiException(message: String) : Exception(message)

    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 60_000

    /** Настоящий HTTP-транспорт. @throws IOException при сетевой ошибке. */
    val defaultTransport: Transport = Transport { method, url, headers, body ->
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doInput = true
            for ((k, v) in headers) setRequestProperty(k, v)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) {
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            HttpResult(code, text)
        } finally {
            connection.disconnect()
        }
    }

    // ------------------------------------------------------------ список моделей

    /**
     * Запросить список моделей, принимающих изображения, по ключу пользователя.
     * Gemini отдаёт страницы по 1000, поэтому идём по `nextPageToken`, но не больше
     * [maxPages] страниц. Ответ без единой модели — ошибка с текстом от провайдера.
     */
    fun fetchModels(
        provider: AiProvider,
        apiKey: String,
        transport: Transport = defaultTransport,
        maxPages: Int = 5,
    ): List<AiModel> {
        val key = apiKey.trim()
        if (AiEndpoints.needsKeyForModels(provider) && key.isEmpty()) {
            throw AiException("не указан ключ API")
        }
        val base = AiEndpoints.modelsUrl(provider)
        val headers = AiEndpoints.modelsHeaders(provider, key)
        val out = ArrayList<AiModel>()
        val seen = HashSet<String>()
        var url = if (provider == AiProvider.Gemini) "$base?pageSize=1000" else base
        var pages = 0
        while (pages < maxPages) {
            pages++
            val result = call("GET", url, headers, null, transport)
            if (result.code !in 200..299) throw httpError(result)
            val (models, next) = try {
                AiModels.parsePage(provider, result.body)
            } catch (e: IllegalArgumentException) {
                throw AiException(e.message ?: "список моделей не разобран")
            }
            for (m in models) if (seen.add(m.id)) out.add(m)
            if (provider != AiProvider.Gemini || next.isNullOrEmpty()) break
            url = "$base?pageSize=1000&pageToken=${encodeToken(next)}"
        }
        // Список мог пройти, но пустым после отбора: это не ошибка сети, а честный ноль.
        out.sortWith(compareBy({ it.id.lowercase() }, { it.id }))
        return out
    }

    private fun encodeToken(token: String): String {
        val sb = StringBuilder()
        for (b in token.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch.isLetterOrDigit() && c < 128 || ch in "-_.~") sb.append(ch)
            else sb.append('%').append(c.toString(16).uppercase().padStart(2, '0'))
        }
        return sb.toString()
    }

    // ------------------------------------------------------------ распознавание

    /**
     * Распознать слово на вырезанном кадре (base64 картинки, [mimeType]).
     *
     * Возвращает слово и строку. Параметры, которые провайдер может не принять,
     * отступают по цепочке: у OpenRouter размышления (`reasoning.effort=none`)
     * выключаются, а если модель не умеет их выключать (HTTP 400) — запрос
     * повторяется без поля; `response_format` снимается, если провайдер отвечает
     * 400 на него. У NVIDIA так же с `response_format`.
     */
    fun recognize(
        provider: AiProvider,
        apiKey: String,
        model: String,
        imageBase64: String,
        mimeType: String = "image/jpeg",
        transport: Transport = defaultTransport,
    ): AiPrompt.Answer {
        val key = apiKey.trim()
        val modelId = model.trim()
        if (key.isEmpty()) throw AiException("не указан ключ API")
        if (modelId.isEmpty()) throw AiException("не выбрана модель")
        val url = AiEndpoints.generateUrl(provider, modelId)
        val headers = AiEndpoints.generateHeaders(provider, key)
        val attempts: List<String> = when (provider) {
            AiProvider.Gemini -> listOf(
                AiPrompt.geminiBody(imageBase64, mimeType, thinkingOff = true),
                AiPrompt.geminiBody(imageBase64, mimeType, thinkingOff = false),
            )
            AiProvider.OpenRouter -> listOf(
                AiPrompt.openRouterBody(modelId, imageBase64, mimeType, reasoningOff = true),
                AiPrompt.openRouterBody(modelId, imageBase64, mimeType, reasoningOff = false),
                AiPrompt.openRouterBody(
                    modelId, imageBase64, mimeType,
                    reasoningOff = false, jsonMode = false, maxTokens = AiPrompt.FALLBACK_MAX_TOKENS,
                ),
            )
            AiProvider.Nvidia -> listOf(
                AiPrompt.nvidiaBody(modelId, imageBase64, mimeType, jsonMode = true),
                AiPrompt.nvidiaBody(modelId, imageBase64, mimeType, jsonMode = false),
            )
        }
        var lastError: AiException? = null
        for ((i, body) in attempts.withIndex()) {
            val result = call("POST", url, headers, body, transport)
            if (result.code in 200..299) {
                val (text, reason) = AiPrompt.extractText(provider, result.body)
                val answer = if (text.isBlank()) null else AiPrompt.parseAnswer(text)
                if (answer != null) return answer
                val error = AiException(
                    if (text.isBlank()) {
                        reason ?: "пустой ответ модели"
                    } else {
                        "модель ответила не по схеме: ${text.trim().take(160)}"
                    },
                )
                lastError = error
                // Ответ пришёл, но слова в нём нет: следующая попытка (где модель
                // может размышлять или отвечает без строгого JSON) иногда выручает.
                if (i == attempts.lastIndex) throw error
                continue
            }
            val error = httpError(result)
            lastError = error
            // Следующая попытка (без спорного параметра запроса) имеет смысл, только
            // если провайдер отверг сам запрос (400/422), а не ключ, модель или квоту.
            if (result.code != 400 && result.code != 422) throw error
            if (looksLikeAuthOrModel(result.body)) throw error
            if (i == attempts.lastIndex) throw error
        }
        throw lastError ?: AiException("запрос не выполнен")
    }

    private fun looksLikeAuthOrModel(body: String): Boolean {
        val lower = body.lowercase()
        return lower.contains("api key") || lower.contains("api_key") || lower.contains("api-key") ||
            lower.contains("unauthorized") || lower.contains("model") && lower.contains("not found") ||
            lower.contains("does not exist") || lower.contains("invalid model") ||
            lower.contains("not a valid model") || lower.contains("unknown model") ||
            lower.contains("insufficient") || lower.contains("quota") || lower.contains("credit")
    }

    // ------------------------------------------------------------ HTTP-ошибки

    private fun call(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        transport: Transport,
    ): HttpResult = try {
        transport.call(method, url, headers, body)
    } catch (e: IOException) {
        throw AiException(networkMessage(e))
    } catch (e: Exception) {
        if (e is AiException) throw e
        throw AiException(e.message ?: e.javaClass.simpleName)
    }

    private fun networkMessage(e: IOException): String {
        val text = (e.message ?: "").lowercase()
        return when {
            text.contains("timeout") || text.contains("timed out") -> "сеть не ответила вовремя"
            text.contains("unknownhost") || text.contains("unable to resolve host") ||
                text.contains("nodename nor servname") -> "адрес провайдера не найден: проверьте интернет"
            text.contains("refused") -> "соединение отклонено"
            text.contains("ssl") || text.contains("handshake") || text.contains("certificate") ->
                "ошибка защищённого соединения"
            else -> "сеть недоступна: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Человекочитаемый текст HTTP-ошибки: код и сообщение провайдера, если есть. */
    fun httpError(result: HttpResult): AiException {
        val detail = AiPrompt.errorMessage(result.body) ?: result.body.trim().replace(Regex("\\s+"), " ").take(200)
        val hint = when (result.code) {
            400 -> "запрос отклонён"
            401 -> "ключ API не принят"
            402 -> "нет средств на счёте провайдера"
            403 -> "доступ запрещён"
            404 -> "модель или адрес не найдены"
            413 -> "картинка слишком большая"
            422 -> "параметры запроса не приняты"
            429 -> "слишком много запросов или кончилась квота"
            in 500..599 -> "ошибка на стороне провайдера"
            else -> "ошибка провайдера"
        }
        val suffix = if (detail.isNotEmpty()) ": $detail" else ""
        return AiException("HTTP ${result.code}, $hint$suffix")
    }
}
