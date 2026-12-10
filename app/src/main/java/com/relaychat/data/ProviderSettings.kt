package com.relaychat.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale

sealed interface ProviderProfile {
    val name: String
    val label: String
    val keyPage: String? get() = null
    val baseUrl: String?
    val protocol: ChatProtocol
    val enabled: Boolean get() = true
    val requiresKey: Boolean get() = true
    val offersUncensoredModels: Boolean get() = false
    val preferredModelId: String? get() = null
    val fallbackModelIds: List<String> get() = emptyList()
}

data class CustomProvider(
    override val name: String,
    override val label: String,
    override val baseUrl: String,
    override val protocol: ChatProtocol,
    val modelsPath: String,
    val chatPath: String,
    override val enabled: Boolean = true,
    override val requiresKey: Boolean = true
) : ProviderProfile {
    fun validated(): CustomProvider {
        require(isCustomProviderId(name)) { "Invalid provider ID." }
        val cleanLabel = label.trim()
        require(cleanLabel.isNotEmpty() && cleanLabel.length <= 80 && cleanLabel.none(Char::isISOControl)) {
            "Enter a provider name up to 80 characters."
        }
        val url = validatedBaseUrl(baseUrl)
        require(url != null) {
            "Enter an HTTPS base URL without credentials, query parameters, or a fragment."
        }
        val modelPath = validatePath(modelsPath, allowModel = false)
        val sendPath = validatePath(chatPath, allowModel = protocol == ChatProtocol.GEMINI)
        return copy(label = cleanLabel, baseUrl = url.toString().trimEnd('/') + "/", modelsPath = modelPath, chatPath = sendPath)
    }

    internal fun endpoint(path: String, modelId: String? = null, streaming: Boolean = true): HttpUrl {
        val base = requireNotNull(validatedBaseUrl(baseUrl))
        val builder = if (path.startsWith('/')) base.newBuilder().encodedPath("/") else base.newBuilder()
        if (protocol == ChatProtocol.GEMINI && modelId != null) require(normalizeModelId(modelId) == modelId)
        val geminiChat = modelId != null && protocol == ChatProtocol.GEMINI
        val requestPath = if (geminiChat && !streaming && path.endsWith(":streamGenerateContent")) {
            path.removeSuffix(":streamGenerateContent") + ":generateContent"
        } else path
        requestPath.removePrefix("/").split('/').forEach { segment ->
            builder.addPathSegment(if (modelId == null) segment else segment.replace("{model}", modelId))
        }
        if (geminiChat && streaming) builder.addQueryParameter("alt", "sse")
        return builder.build()
    }

    internal fun credentialScope(): String = checkNotNull(credentialScope(baseUrl, protocol))

    private fun validatePath(value: String, allowModel: Boolean): String {
        val path = value.trim()
        val segments = path.removePrefix("/").removeSuffix("/").split('/')
        require(path == "/" || path.length <= 240 && segments.all { segment ->
            segment !in setOf(".", "..") && segment.replace("{model}", "model").matches(pathSegment)
        }) { "Enter an API path with ordinary path segments and no query or fragment." }
        val placeholders = path.split("{model}").size - 1
        require(placeholders == if (allowModel) 1 else 0) {
            if (allowModel) "The Gemini chat path must contain one {model} placeholder."
            else "This path cannot contain a {model} placeholder."
        }
        return path
    }

    internal fun toJson() = JSONObject()
        .put("id", name).put("label", label).put("baseUrl", baseUrl).put("protocol", protocol.name)
        .put("modelsPath", modelsPath).put("chatPath", chatPath).put("enabled", enabled).put("requiresKey", requiresKey)

    internal companion object {
        private val pathSegment = Regex("[a-zA-Z0-9._~:-]+")

        fun fromJson(json: JSONObject): CustomProvider = CustomProvider(
            json.getString("id"), json.getString("label"), json.getString("baseUrl"),
            ChatProtocol.valueOf(json.getString("protocol")), json.getString("modelsPath"), json.getString("chatPath"),
            json.getBoolean("enabled"), json.getBoolean("requiresKey")
        ).validated()
    }
}

internal fun credentialScope(baseUrl: String, protocol: ChatProtocol): String? =
    validatedBaseUrl(baseUrl)?.let { "${it.host}:${it.port}/${protocol.name}" }

private fun validatedBaseUrl(input: String): HttpUrl? {
    val url = input.trim()
    if (url.length > 512 || !url.startsWith("https://", ignoreCase = true) ||
        url.any { it.isWhitespace() || it.isISOControl() || it == '\\' } ||
        url.substring(8).firstOrNull() == '/' || '@' in url.substring(8).substringBefore('/')
    ) return null
    return url.toHttpUrlOrNull()?.takeIf { it.isHttps && it.query == null && it.fragment == null }
}

private val customProviderIdPattern = Regex("custom_[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
internal fun isCustomProviderId(id: String) = id.matches(customProviderIdPattern)
private val modelIdPattern = Regex("[a-zA-Z0-9~][a-zA-Z0-9._:/+@~-]{0,255}")
internal fun isStandardModelId(id: String): Boolean = id.matches(modelIdPattern)
private val geminiIdPattern = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,199}")
private val builtInGeminiIdPattern = Regex("[a-zA-Z0-9][a-zA-Z0-9._:-]{0,199}")

fun ProviderProfile.normalizeModelId(input: String): String? {
    val id = input.trim()
    return when (protocol) {
        ChatProtocol.GEMINI -> {
            val pattern = if (this == Provider.GEMINI) builtInGeminiIdPattern else geminiIdPattern
            id.removePrefix("models/").takeIf { it.matches(pattern) }
        }
        else -> id.takeIf(::isStandardModelId)
    }
}

enum class ModelModality { TEXT, IMAGE, AUDIO, VIDEO, FILE }
enum class ModelCapability { TOOLS, REASONING }

data class ModelSettings(
    val inputModalities: Set<ModelModality> = setOf(ModelModality.TEXT),
    val outputModalities: Set<ModelModality> = setOf(ModelModality.TEXT),
    val capabilities: Set<ModelCapability> = emptySet(),
    val contextTokens: Int? = null,
    val maxOutputTokens: Int? = null,
    val requestBody: String = ""
) {
    internal fun validated(): ModelSettings {
        require(inputModalities.isNotEmpty() && outputModalities.isNotEmpty()) {
            "Select at least one input and output modality."
        }
        require(contextTokens == null || contextTokens in 1..MAX_CONTEXT_TOKENS) {
            "Enter a context limit between 1 and $MAX_CONTEXT_TOKENS tokens."
        }
        require(maxOutputTokens == null || maxOutputTokens in 1..MAX_CONTEXT_TOKENS) {
            "Enter an output limit between 1 and $MAX_CONTEXT_TOKENS tokens."
        }
        require(contextTokens == null || maxOutputTokens == null || maxOutputTokens <= contextTokens) {
            "The output limit cannot exceed the context limit."
        }
        return copy(requestBody = requestFields(requestBody).takeIf { it.length() > 0 }?.toString().orEmpty())
    }

    internal fun toJson() = JSONObject()
        .put("input", JSONArray(inputModalities.map { it.name }))
        .put("output", JSONArray(outputModalities.map { it.name }))
        .put("capabilities", JSONArray(capabilities.map { it.name }))
        .put("context", contextTokens).put("maxOutput", maxOutputTokens).put("body", requestBody)

    companion object {
        const val MAX_CONTEXT_TOKENS = 10_000_000

        internal fun fromJson(json: JSONObject): ModelSettings = ModelSettings(
            json.getJSONArray("input").enumSet(),
            json.getJSONArray("output").enumSet(),
            json.getJSONArray("capabilities").enumSet(),
            json.optInt("context").takeIf { it > 0 },
            json.optInt("maxOutput").takeIf { it > 0 },
            json.optString("body")
        ).validated()
    }
}

private inline fun <reified T : Enum<T>> JSONArray.enumSet(): Set<T> =
    (0 until length()).map { enumValueOf<T>(getString(it)) }.toSet()

internal fun defaultModelSettings(provider: ProviderProfile, id: String): ModelSettings {
    val image = when (provider) {
        Provider.OPENAI -> id.startsWith("gpt-4.1") && "nano" !in id || id.startsWith("gpt-4o") || id.startsWith("gpt-5")
        Provider.ANTHROPIC -> id.startsWith("claude-3") || id.startsWith("claude-sonnet-4") ||
            id.startsWith("claude-opus-4") || id.startsWith("claude-haiku-4")
        Provider.GEMINI -> id.startsWith("gemini-2") || id.startsWith("gemini-3")
        Provider.DEEPSEEK -> id in setOf("deepseek-flash", "deepseek-v4-flash", "deepseek-v4-flash-vision-exp")
        else -> false
    }
    return ModelSettings(inputModalities = if (image) setOf(ModelModality.TEXT, ModelModality.IMAGE) else setOf(ModelModality.TEXT))
}

internal fun ChatModel.automaticSettings(): ModelSettings {
    val defaults = defaultModelSettings(provider, id)
    val report = catalogInfo ?: return defaults
    fun modalities(labels: List<String>): Set<ModelModality> = labels.mapNotNullTo(linkedSetOf()) { label ->
        when (label.lowercase(Locale.ROOT)) {
            "text" -> ModelModality.TEXT
            "image" -> ModelModality.IMAGE
            "audio" -> ModelModality.AUDIO
            "video" -> ModelModality.VIDEO
            "file", "pdf", "document" -> ModelModality.FILE
            else -> null
        }
    }
    return defaults.copy(
        inputModalities = modalities(report.inputs).ifEmpty { defaults.inputModalities },
        outputModalities = modalities(report.outputs).ifEmpty { defaults.outputModalities },
        capabilities = report.capabilities
    )
}

internal fun ChatModel.withModelSettings(manual: ModelSettings?): ChatModel =
    copy(settings = manual ?: automaticSettings(), hasSettingsOverride = manual != null)

internal const val MAX_REQUEST_OPTIONS_BYTES = 8192
private val ownedFields = setOf(
    "model", "input", "messages", "contents", "stream", "store", "max_tokens", "max_output_tokens",
    "max_completion_tokens", "maxOutputTokens"
)

internal fun requestFields(value: String): JSONObject {
    if (value.isBlank()) return JSONObject()
    require(value.length <= MAX_REQUEST_OPTIONS_BYTES && value.encodeToByteArray().size <= MAX_REQUEST_OPTIONS_BYTES) {
        "Request fields must fit within 8 KB."
    }
    val parsed = try {
        requireJsonDepth(value, 12)
        val parser = JSONTokener(value)
        val json = parser.nextValue()
        require(json is JSONObject && parser.nextClean() == '\u0000')
        json
    } catch (_: Exception) {
        throw IllegalArgumentException("Enter a JSON object for request fields.")
    }
    require(parsed.length() <= 32) { "Enter up to 32 request fields." }
    require(parsed.keys().asSequence().all { it.length in 1..80 && it.none(Char::isISOControl) && it !in ownedFields }) {
        "Request fields cannot replace model, messages, streaming, storage, or token limit fields."
    }
    if (parsed.has("generationConfig")) {
        val config = parsed.optJSONObject("generationConfig")
        require(config != null && !config.has("maxOutputTokens") && !config.has("max_output_tokens")) {
            "Use the model output limit to set Gemini’s max output tokens."
        }
    }
    require(parsed.toString().encodeToByteArray().size <= MAX_REQUEST_OPTIONS_BYTES) { "Request fields must fit within 8 KB." }
    return parsed
}

internal fun requireJsonDepth(value: String, maximum: Int) {
    var depth = 0
    var quote: Char? = null
    var escaped = false
    for (character in value) {
        if (quote != null) {
            when {
                escaped -> escaped = false
                character == '\\' -> escaped = true
                character == quote -> quote = null
            }
        } else when (character) {
            '"' -> quote = character
            '{', '[' -> require(++depth <= maximum)
            '}', ']' -> require(--depth >= 0)
            '\'', '/', '#', '\u0000' -> throw IllegalArgumentException()
        }
    }
    require(quote == null && depth == 0)
}

private val headerName = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,64}")
private val ownedHeaders = setOf(
    "host", "origin", "referer", "content-type", "content-length", "content-encoding", "transfer-encoding", "connection",
    "upgrade", "te", "trailer", "keep-alive", "accept", "accept-encoding", "anthropic-version"
)
private val credentialHeaders = setOf("authorization", "x-api-key", "x-goog-api-key")

internal fun parseHeaders(value: String, requiresKey: Boolean): Map<String, String> {
    require(value.length <= MAX_REQUEST_OPTIONS_BYTES && value.encodeToByteArray().size <= MAX_REQUEST_OPTIONS_BYTES) {
        "Request headers must fit within 8 KB."
    }
    val headers = linkedMapOf<String, String>()
    value.lineSequence().filter(String::isNotBlank).forEach { line ->
        val name = line.substringBefore(':').trim()
        val normalized = name.lowercase(Locale.ROOT)
        val content = line.substringAfter(':', "").trim()
        require(name.matches(headerName) && content.isNotEmpty() && content.length <= 2048 && content.all { it in ' '..'~' }) {
            "Enter each header on its own line as Name: value."
        }
        require(normalized !in ownedHeaders && !normalized.startsWith("proxy-") &&
            (!requiresKey || normalized !in credentialHeaders)) { "That header is managed by ChatDeck." }
        require(headers.keys.none { it.equals(name, ignoreCase = true) }) { "Enter each header only once." }
        headers[name] = content
    }
    require(headers.size <= 20) { "Enter up to 20 request headers." }
    return headers
}
