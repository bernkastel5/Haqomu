package com.bernkastel5.haqomu.ai

/**
 * Модель провайдера: идентификатор (его и шлём в запросе) и человекочитаемое имя.
 */
data class AiModel(val id: String, val title: String)

/** Сохранённый список моделей: отпечаток ключа, для которого он получен, и модели. */
data class AiCatalog(val fingerprint: String, val models: List<AiModel>)

/**
 * Списки моделей провайдеров и отбор тех, что принимают изображения.
 *
 * Списки у провайдеров разные. OpenRouter прямо сообщает модальности
 * (`architecture.input_modalities` и `output_modalities`): берём строки, где на
 * входе есть `image`, а на выходе есть `text`. Gemini и NVIDIA модальностей в
 * списке не отдают вовсе (у Gemini только имя, отображаемое имя и методы; у NVIDIA
 * только `id`), поэтому там отбор по имени и семейству: у Gemini остаются модели
 * `gemini-*` с методом `generateContent` без заведомо не-зрячих семейств
 * (эмбеддинги, Imagen, Veo, TTS, аудио, Live и т.п.), у NVIDIA — модели с
 * признаками зрения в имени (`vision`, `vl`, `llava`, `pixtral`, `omni`, Gemma 3,
 * Llama 4 и подобные). Это эвристика, поэтому модель всегда можно ввести вручную.
 *
 * Ничего не отправляется: здесь только разбор ответа списка. Сам запрос — в
 * [AiFlow.fetchModels].
 */
object AiModels {

    // ------------------------------------------------------------ разбор списков

    /**
     * Разобрать страницу списка моделей: возвращает отфильтрованные модели и
     * токен следующей страницы (только Gemini; у остальных null).
     *
     * @throws IllegalArgumentException если ответ не JSON-объект.
     */
    fun parsePage(provider: AiProvider, body: String): Pair<List<AiModel>, String?> {
        val root = try {
            Json.parse(body)
        } catch (e: Json.ParseException) {
            throw IllegalArgumentException("список моделей не разобран: ${e.message}")
        }
        val obj = root as? Map<*, *> ?: throw IllegalArgumentException("ответ списка не объект JSON")
        return when (provider) {
            AiProvider.Gemini -> parseGemini(obj)
            AiProvider.OpenRouter -> parseOpenRouter(obj)
            AiProvider.Nvidia -> parseNvidia(obj)
        }
    }

    /** Все модели одной страницы (токен следующей отбрасывается). */
    fun parse(provider: AiProvider, body: String): List<AiModel> = parsePage(provider, body).first

    private fun parseGemini(root: Map<*, *>): Pair<List<AiModel>, String?> {
        val arr = root["models"] as? List<*> ?: emptyList<Any?>()
        val out = ArrayList<AiModel>()
        for (item in arr) {
            val m = item as? Map<*, *> ?: continue
            val rawName = m["name"] as? String ?: continue
            val id = rawName.trim().removePrefix("models/").trim()
            if (id.isEmpty()) continue
            val methods = strings(m["supportedGenerationMethods"])
            if ("generateContent" !in methods) continue
            if (!isGeminiImageCapable(id)) continue
            val title = (m["displayName"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: id
            out.add(AiModel(id, title))
        }
        out.sortWith(compareBy({ it.id.lowercase() }, { it.id }))
        val token = (root["nextPageToken"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        return out to token
    }

    private fun parseOpenRouter(root: Map<*, *>): Pair<List<AiModel>, String?> {
        val arr = root["data"] as? List<*> ?: emptyList<Any?>()
        val out = ArrayList<AiModel>()
        for (item in arr) {
            val m = item as? Map<*, *> ?: continue
            val id = (m["id"] as? String)?.trim() ?: continue
            if (id.isEmpty()) continue
            val arch = m["architecture"] as? Map<*, *> ?: continue
            val inputs = strings(arch["input_modalities"]).map { it.lowercase() }
            val outputs = strings(arch["output_modalities"]).map { it.lowercase() }
            if ("image" !in inputs) continue
            if (outputs.isNotEmpty() && "text" !in outputs) continue
            val title = (m["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: id
            out.add(AiModel(id, title))
        }
        out.sortWith(compareBy({ it.title.lowercase() }, { it.id }))
        return out to null
    }

    private fun parseNvidia(root: Map<*, *>): Pair<List<AiModel>, String?> {
        val arr = root["data"] as? List<*> ?: emptyList<Any?>()
        val out = ArrayList<AiModel>()
        for (item in arr) {
            val m = item as? Map<*, *> ?: continue
            val id = (m["id"] as? String)?.trim() ?: continue
            if (id.isEmpty()) continue
            if (!isNvidiaVision(id)) continue
            out.add(AiModel(id, id))
        }
        out.sortWith(compareBy({ it.id.lowercase() }, { it.id }))
        return out to null
    }

    private fun strings(value: Any?): List<String> =
        (value as? List<*>)?.mapNotNull { (it as? String)?.trim() } ?: emptyList()

    // ------------------------------------------------------------ отбор по имени

    private val GEMINI_EXCLUDED = listOf(
        "embedding",
        "aqa",
        "imagen",
        "veo",
        "tts",
        "audio",
        "live",
        "learnlm",
        "image-generation",
        "robotics",
        "computer-use",
        "deep-research",
        "native-audio",
    )

    /**
     * Принимает ли модель Gemini изображения по своему имени. В списке нет
     * модальностей, поэтому правило семейное: только `gemini-*`, без не-зрячих
     * семейств и без генераторов изображений (`...-image`).
     */
    fun isGeminiImageCapable(id: String): Boolean {
        val name = id.lowercase()
        if (!name.startsWith("gemini")) return false
        for (word in GEMINI_EXCLUDED) if (name.contains(word)) return false
        if (name.endsWith("-image") || name.contains("-image-")) return false
        return true
    }

    private val NVIDIA_VISION_TOKENS = setOf(
        "vision",
        "vl",
        "vlm",
        "llava",
        "pixtral",
        "internvl",
        "kosmos",
        "omni",
        "vila",
        "molmo",
        "idefics",
        "paligemma",
        "cogvlm",
        "maverick",
        "scout",
    )

    /**
     * Принимает ли модель NVIDIA изображения по своему имени. Список NVIDIA
     * отдаёт только `id`, поэтому смотрим на токены имени: `vision`, `vl` (Qwen-VL,
     * Nemotron VL и т.п.), `llava`, `pixtral`, `internvl`, `omni`, а также семейства
     * Gemma 3, Llama 4 (maverick/scout) и MiniCPM-V.
     */
    fun isNvidiaVision(id: String): Boolean {
        val name = id.lowercase()
        if (name.contains("gemma-3")) return true
        if (name.contains("minicpm-v")) return true
        val tokens = name.split('-', '_', '/', '.', ':')
        for (t in tokens) if (t in NVIDIA_VISION_TOKENS) return true
        return false
    }

    // ------------------------------------------------------------ отпечаток и каталог

    /**
     * Отпечаток ключа для сверки сохранённого списка: при смене ключа список
     * перестаёт считаться подходящим. Это не криптография, а метка версии.
     */
    fun fingerprint(apiKey: String): String {
        val key = apiKey.trim()
        var h1 = 1125899906842597L
        for (c in key) h1 = 31 * h1 + c.code
        var h2 = -3750763034362895579L
        for (c in key) {
            h2 = h2 xor c.code.toLong()
            h2 *= 1099511628211L
        }
        return java.lang.Long.toHexString(h1) + "-" + java.lang.Long.toHexString(h2) + "-" + key.length
    }

    /** Записать каталог в строку для настроек. */
    fun encodeCatalog(fingerprint: String, models: List<AiModel>): String {
        val root = LinkedHashMap<String, Any?>()
        root["fp"] = fingerprint
        val arr = ArrayList<Any?>()
        for (m in models) {
            val item = LinkedHashMap<String, Any?>()
            item["id"] = m.id
            item["title"] = m.title
            arr.add(item)
        }
        root["models"] = arr
        return Json.write(root)
    }

    /** Прочитать каталог из настроек; битая строка даёт null. */
    fun decodeCatalog(text: String?): AiCatalog? {
        if (text.isNullOrBlank()) return null
        val root = try {
            Json.parse(text) as? Map<*, *>
        } catch (_: Json.ParseException) {
            null
        } ?: return null
        val fp = root["fp"] as? String ?: return null
        val arr = root["models"] as? List<*> ?: return null
        val models = ArrayList<AiModel>(arr.size)
        for (item in arr) {
            val m = item as? Map<*, *> ?: continue
            val id = m["id"] as? String ?: continue
            val title = (m["title"] as? String)?.takeIf { it.isNotEmpty() } ?: id
            models.add(AiModel(id, title))
        }
        return AiCatalog(fp, models)
    }

    // ------------------------------------------------------------ поиск по списку

    /** Отфильтровать список по подстроке (без учёта регистра; слова через пробел — все). */
    fun filter(models: List<AiModel>, query: String): List<AiModel> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return models
        val parts = q.split(' ').filter { it.isNotEmpty() }
        return models.filter { m ->
            val hay = (m.id + " " + m.title).lowercase()
            parts.all { hay.contains(it) }
        }
    }
}
