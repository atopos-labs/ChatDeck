package com.relaychat.network

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.ChatTurn
import com.relaychat.data.CatalogFeature
import com.relaychat.data.CustomProvider
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.ModelCapability
import com.relaychat.data.ModelCatalogInfo
import com.relaychat.data.Provider
import com.relaychat.data.ProviderProfile
import com.relaychat.data.Role
import com.relaychat.data.RequestFailure
import com.relaychat.data.normalizeModelId
import com.relaychat.data.objects
import com.relaychat.data.requestFields
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ChatFailure(
    message: String,
    val statusCode: Int? = null,
    internal val retryDelayMs: Long? = null,
    internal val requestFailure: RequestFailure? = null
) : IOException(message)

class ChatRequestOptions internal constructor(
    internal val headers: Map<String, String> = emptyMap(),
    internal val body: String = "",
    internal val generation: GenerationPreferences = GenerationPreferences()
) {
    internal fun withGeneration(preferences: GenerationPreferences) = ChatRequestOptions(headers, body, preferences)
}

class ChatApi(
    client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build(),
    private val endpoints: Map<Provider, HttpUrl> = Provider.entries.mapNotNull { provider ->
        provider.baseUrl?.let { provider to it.toHttpUrl() }
    }.toMap()
) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val imageClient by lazy {
        // Use a fresh connection for each billable image request.
        this.client.newBuilder().connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .readTimeout(4, TimeUnit.MINUTES).callTimeout(5, TimeUnit.MINUTES).build()
    }

    internal suspend fun generateImage(target: StudioModel, key: String?, image: StudioRequest, options: ChatRequestOptions?): ByteArray {
        val provider = target.model.provider
        if (!provider.enabled) throw ChatFailure("Enable ${provider.label} in Settings first.")
        if (image.references.isNotEmpty() && !target.edits) throw ChatFailure("This model does not accept reference images.")
        require(image.references.size <= MAX_IMAGE_REFERENCES && image.references.sumOf { it.bytes.size } <= MAX_IMAGE_BYTES)
        val endpoint = when (target.route) {
            ImageRoute.OPENAI -> url(Provider.OPENAI)
                .addPathSegments(if (image.references.isEmpty()) "images/generations" else "images/edits").build()
            ImageRoute.GEMINI -> url(Provider.GEMINI).addPathSegment("interactions").build()
            ImageRoute.OPENROUTER -> url(Provider.OPENROUTER).addPathSegment("images").build()
            ImageRoute.CUSTOM_CHAT -> (provider as CustomProvider).endpoint(provider.chatPath)
        }
        val call = request(provider, key, endpoint, options).apply {
            if (target.route == ImageRoute.GEMINI) header("Api-Revision", "2026-05-20")
        }.post(imageRequestBody(target, image, options?.body.orEmpty())).build()
        val json = readJson(provider, call, imageClient, MAX_IMAGE_JSON_BYTES, "image response")
        return imageFromResponse(target.route, json)
    }

    internal suspend fun routerImageModels(key: String?, options: ChatRequestOptions?): List<StudioModel> {
        val provider = Provider.OPENROUTER
        val endpoint = url(provider).addPathSegments("images/models").build()
        val json = readJson(provider, request(provider, key, endpoint, options).build(),
            maxBytes = 4L * 1024 * 1024, description = "image model list")
        return json.optJSONArray("data").objects().mapNotNull { row ->
            val id = provider.normalizeModelId(row.optString("id")) ?: return@mapNotNull null
            val params = row.optJSONArray("supported_parameters")
            val supported = if (params == null) emptySet() else (0 until params.length()).mapTo(hashSetOf()) { params.optString(it) }
            StudioModel(ChatModel(provider, id, row.optString("name").ifBlank { id }), ImageRoute.OPENROUTER,
                edits = "input_references" in supported, aspect = "aspect_ratio" in supported)
        }
    }

    suspend fun connect(provider: Provider, key: String, options: ChatRequestOptions? = null): List<ChatModel> {
        checkKey(provider, key, options)
        return listModels(provider, key, options)
    }

    suspend fun testConnection(provider: ProviderProfile, key: String?, options: ChatRequestOptions? = null) {
        checkKey(provider, key, options)
        readModelPage(provider, key, options, null)
    }

    private suspend fun checkKey(provider: ProviderProfile, key: String?, options: ChatRequestOptions?) {
        if (provider == Provider.OPENROUTER) {
            // OpenRouter's public model catalog also responds without a valid key.
            val keyUrl = url(Provider.OPENROUTER).addPathSegment("key").build()
            readJson(provider, request(provider, key, keyUrl, options).build())
        }
    }

    suspend fun listModels(
        provider: ProviderProfile, key: String?, options: ChatRequestOptions? = null, includeAll: Boolean = false
    ): List<ChatModel> {
        try {
            return fetchModels(provider, key, options, includeAll)
        } catch (failure: ChatFailure) {
            if (provider.fallbackModelIds.isEmpty() || failure.statusCode !in setOf(404, 405, 501)) throw failure
            return provider.fallbackModelIds.map { ChatModel(provider, it, it) }
        }
    }

    private suspend fun fetchModels(
        provider: ProviderProfile, key: String?, options: ChatRequestOptions?, includeAll: Boolean
    ): List<ChatModel> {
        val labelFields = when (provider.protocol) {
            ChatProtocol.GEMINI -> listOf("displayName")
            ChatProtocol.CHAT_COMPLETIONS -> listOf("display_name", "name", "title", "displayName")
            else -> listOf("display_name")
        }
        val models = mutableListOf<ChatModel>()
        val seenPages = mutableSetOf<String>()
        var nextPage: String? = null
        do {
            val (page, items) = readModelPage(provider, key, options, nextPage, includeAll)
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val gemini = provider.protocol == ChatProtocol.GEMINI
                val idField = if (gemini || provider == Provider.COHERE) "name" else "id"
                val rawId = item.opt(idField) as? String ?: continue
                val id = when {
                    provider is CustomProvider -> provider.normalizeModelId(rawId) ?: continue
                    gemini -> rawId.removePrefix("models/")
                    else -> rawId
                }
                val chat = supportsChat(provider, item, id)
                if (!includeAll && !chat) continue
                val label = labelFields.firstNotNullOfOrNull { field ->
                    (item.opt(field) as? String)?.takeIf(String::isNotBlank)
                } ?: id
                models.add(ChatModel(provider, id, label, catalogInfo = catalogInfo(item, chat)))
            }
            nextPage = when {
                provider == Provider.COHERE -> page.optString("next_page_token")
                provider.protocol == ChatProtocol.MESSAGES -> page.takeIf { it.optBoolean("has_more") }?.optString("last_id")
                provider.protocol == ChatProtocol.GEMINI -> page.optString("nextPageToken")
                else -> null
            }?.takeIf { it.isNotBlank() && seenPages.add(it) }
        } while (nextPage != null)
        return models.distinctBy { it.id }.sortedBy { it.label.lowercase() }
    }

    private suspend fun readModelPage(
        provider: ProviderProfile,
        key: String?,
        options: ChatRequestOptions?,
        nextPage: String?,
        includeAll: Boolean = false
    ): Pair<JSONObject, JSONArray> {
        val url = when (provider) {
            is CustomProvider -> provider.endpoint(provider.modelsPath).newBuilder()
            is Provider -> url(provider).addPathSegment("models")
        }.apply {
            when {
                provider == Provider.COHERE -> {
                    // Cohere lists models under its native API, on the same host as its compatibility API.
                    encodedPath("/v1/models")
                    if (!includeAll) addQueryParameter("endpoint", "chat")
                    addQueryParameter("page_size", "100")
                    nextPage?.let { addQueryParameter("page_token", it) }
                }
                provider.protocol == ChatProtocol.MESSAGES -> {
                    if (provider == Provider.ANTHROPIC) addQueryParameter("limit", "100")
                    nextPage?.let { addQueryParameter("after_id", it) }
                }
                provider.protocol == ChatProtocol.GEMINI -> {
                    if (provider == Provider.GEMINI) addQueryParameter("pageSize", "100")
                    nextPage?.let { addQueryParameter("pageToken", it) }
                }
                provider == Provider.OPENROUTER && includeAll -> addQueryParameter("output_modalities", "all")
                provider == Provider.VENICE && !includeAll -> addQueryParameter("type", "text")
                provider == Provider.FEATHERLESS -> {
                    if (!includeAll) addQueryParameter("training", "uncensored")
                    addQueryParameter("available_on_current_plan", "true")
                    addQueryParameter("sort", "-popularity")
                    addQueryParameter("per_page", "100")
                }
            }
        }.build()
        val page = readJson(provider, request(provider, key, url, options).build())
        val items = page.optJSONArray("data") ?: page.optJSONArray("models")
            ?: throw ChatFailure("${provider.label} didn’t return a model list.")
        return page to items
    }

    fun stream(model: ChatModel, key: String?, turns: List<ChatTurn>, options: ChatRequestOptions? = null): Flow<String> =
        streamEvents(model, key, turns, options, webSearch = false, readTrailingUsage = false)
            .mapNotNull { (it as? ChatStreamEvent.TextDelta)?.text }

    fun streamEvents(
        model: ChatModel, key: String?, turns: List<ChatTurn>, options: ChatRequestOptions? = null,
        webSearch: Boolean = false
    ): Flow<ChatStreamEvent> = streamEvents(model, key, turns, options, webSearch, readTrailingUsage = true)

    private fun streamEvents(
        model: ChatModel, key: String?, turns: List<ChatTurn>, options: ChatRequestOptions?,
        webSearch: Boolean, readTrailingUsage: Boolean
    ): Flow<ChatStreamEvent> {
        require(model.provider.baseUrl != null) { "Select a live model before sending a message." }
        return callbackFlow {
            val provider = model.provider
            val generation = options?.generation ?: GenerationPreferences()
            val streaming = generation.streaming != false
            val search = generation.webSearch ?: webSearch
            if (!provider.enabled) throw ChatFailure("Enable ${provider.label} in Settings to send a message.")
            if (search && !model.supportsNativeWebSearch()) throw ChatFailure("Web search is unavailable for this model.")
            val url = when (provider) {
                is CustomProvider -> provider.endpoint(provider.chatPath, model.id, streaming)
                is Provider -> url(provider).apply {
                    when (provider.protocol) {
                        ChatProtocol.RESPONSES -> addPathSegment("responses")
                        ChatProtocol.MESSAGES -> addPathSegment("messages")
                        ChatProtocol.CHAT_COMPLETIONS -> addPathSegments("chat/completions")
                        ChatProtocol.GEMINI -> {
                            val method = if (streaming) "streamGenerateContent" else "generateContent"
                            addPathSegment("models").addPathSegment("${model.id}:$method")
                            if (streaming) addQueryParameter("alt", "sse")
                        }
                    }
                }.build()
            }
            val body = payload(model, turns, options?.body.orEmpty(), generation).apply {
                if (search) addNativeWebSearch()
            }
            val call = client.newCall(
                request(provider, key, url, options)
                    .header("Accept", if (streaming) "text/event-stream" else "application/json")
                    .post(body.toString().toRequestBody(JSON).singleAttempt())
                    .build()
            )
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    close(connectionFailure(provider.label, e))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            if (!it.isSuccessful) throw httpFailure(provider, it.code, it.header("Retry-After"))
                            val source = it.body?.source() ?: throw ChatFailure("The provider sent an empty response.")
                            val events = StreamEvents(provider, readTrailingUsage)
                            val consume = consume@{ event: ServerEvent ->
                                events.consume(event).forEach { delta ->
                                    if (trySendBlocking(delta).isFailure) return@consume false
                                }
                                !events.done
                            }
                            try {
                                if (streaming) readEvents(source, consume)
                                else readCompleteReply(provider.protocol, JSONObject(source.readUtf8()), consume)
                            } catch (failure: ChatFailure) {
                                throw failure
                            } catch (failure: IOException) {
                                if (!events.finished) throw failure
                            }
                            events.checkComplete()
                        }
                        close()
                    } catch (failure: ChatFailure) {
                        close(failure)
                    } catch (failure: IOException) {
                        close(connectionFailure(provider.label, failure, readingReply = true))
                    } catch (_: Exception) {
                        close(ChatFailure("The provider returned an unreadable reply. You can retry."))
                    }
                }
            })
            awaitClose { call.cancel() }
        }
    }

    private fun url(provider: Provider) = endpoints.getValue(provider).newBuilder()

    private fun request(
        provider: ProviderProfile,
        key: String?,
        url: HttpUrl,
        options: ChatRequestOptions? = null
    ): Request.Builder =
        Request.Builder().url(url).apply {
            if (provider.requiresKey && key.isNullOrEmpty()) throw ChatFailure("Add a ${provider.label} API key in Settings.")
            if (provider is CustomProvider) {
                require(url.isHttps && url.username.isEmpty() && url.password.isEmpty())
            }
            options?.headers?.forEach { (name, value) -> header(name, value) }
            when (provider.protocol) {
                ChatProtocol.RESPONSES, ChatProtocol.CHAT_COMPLETIONS ->
                    if (key != null) header("Authorization", "Bearer $key")
                ChatProtocol.MESSAGES -> {
                    if (key != null) header("x-api-key", key)
                    header("anthropic-version", "2023-06-01")
                }
                ChatProtocol.GEMINI -> if (key != null) header("x-goog-api-key", key)
            }
        }

    private suspend fun readJson(
        provider: ProviderProfile, request: Request, http: OkHttpClient = client,
        maxBytes: Long? = null, description: String = "model list"
    ): JSONObject = suspendCancellableCoroutine { result ->
        val call = http.newCall(request)
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                result.resumeWithException(connectionFailure(provider.label, e))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val data = response.use {
                        if (!it.isSuccessful) throw httpFailure(provider, it.code)
                        val body = requireNotNull(it.body)
                        if (maxBytes == null) JSONObject(body.string()) else {
                            val source = body.source()
                            if (body.contentLength() > maxBytes || source.request(maxBytes + 1)) {
                                throw ChatFailure("The ${provider.label} $description is too large.")
                            }
                            JSONObject(source.readUtf8())
                        }
                    }
                    result.resume(data)
                } catch (failure: ChatFailure) {
                    result.resumeWithException(failure)
                } catch (_: Exception) {
                    result.resumeWithException(ChatFailure("Couldn’t read the $description from ${provider.label}."))
                }
            }
        })
    }

    private fun supportsChat(provider: ProviderProfile, item: JSONObject, id: String): Boolean {
        if (id.isBlank()) return false
        return when (provider.protocol) {
            ChatProtocol.RESPONSES -> if (provider == Provider.OPENAI) {
                (id.startsWith("gpt-") || id.matches(Regex("^o[0-9].*"))) && openAiNonChatModels.none { it in id }
            } else compatibleTextModel(item, id)
            ChatProtocol.GEMINI -> {
                val generates = item.optJSONArray("supportedGenerationMethods")?.let { methods ->
                    (0 until methods.length()).any { methods.optString(it) == "generateContent" }
                }
                if (provider is CustomProvider) generates != false && compatibleTextModel(item, id)
                else generates == true && id.startsWith("gemini-") && geminiNonChatModels.none { it in id }
            }
            ChatProtocol.CHAT_COMPLETIONS -> compatibleTextModel(item, id)
            ChatProtocol.MESSAGES -> true
        }
    }

    private fun compatibleTextModel(item: JSONObject, id: String): Boolean {
        val chatCapability = item.optJSONObject("capabilities")?.opt("completion_chat")
        if (chatCapability == false) return false

        val type = item.optString("model_type").ifBlank { item.optString("type") }.lowercase()
        if (type in nonChatTypes || type.split('-', '_').any { it in nonChatIdParts }) return false

        val architecture = item.optJSONObject("architecture")
        if (!allowsText(item.catalogModalities("input"))) return false
        if (!allowsText(item.catalogModalities("output"))) return false

        val modality = architecture?.optString("modality").orEmpty()
        if ("->" in modality && "text" !in modality.substringAfter("->").split('+')) return false
        return id.lowercase().split('/', '-', '_', '.', ':').none { it in nonChatIdParts }
    }

    private fun allowsText(modalities: JSONArray?): Boolean =
        modalities == null || modalities.length() == 0 ||
            (0 until modalities.length()).any { modalities.optString(it).equals("text", ignoreCase = true) }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val geminiNonChatModels = setOf("image", "tts", "robotics", "computer-use", "embedding")
        val openAiNonChatModels = setOf(
            "audio", "realtime", "transcribe", "tts", "embedding", "image", "moderation", "search"
        )
        val nonChatTypes = setOf(
            "embedding", "embeddings", "image", "audio", "video", "music", "speech", "tts", "stt",
            "rerank", "moderation", "upscale", "inpaint", "text-to-image", "text_to_image",
            "image-generation", "image_generation", "text-to-video", "text_to_video"
        )
        val nonChatIdParts = setOf(
            "embedding", "embeddings", "embed", "rerank", "reranker", "transcribe", "transcription",
            "moderation", "tts", "stt", "whisper", "imagine", "imagen", "embedqa"
        )
    }
}

private fun catalogInfo(item: JSONObject, chatCompatible: Boolean): ModelCatalogInfo {
    val topProvider = item.optJSONObject("top_provider")
    val capabilities = item.optJSONObject("capabilities")
    val serverTools = capabilities?.optJSONObject("server_tools")
    val flags = catalogLabels(item.optJSONArray("supported_parameters"))
    val type = item.optString("model_type").lowercase()
    val inputs = catalogLabels(item.catalogModalities("input"))
    val outputs = catalogLabels(item.catalogModalities("output"))
    val vision = capabilities.reportsSupport("vision") || capabilities.reportsSupport("image_input")
    val pdf = capabilities.reportsSupport("pdf_input")
    return ModelCatalogInfo(
        chatCompatible = chatCompatible,
        inputs = inputs.ifEmpty {
            buildList {
                if (type == "text" || chatCompatible && (vision || pdf)) add("text")
                if (vision) add("image")
                if (pdf) add("pdf")
            }
        },
        outputs = outputs.ifEmpty {
            when {
                capabilities.reportsSupport("embeddings") || type == "embedding" -> listOf("embeddings")
                type == "text" -> listOf("text")
                type == "image" -> listOf("image")
                type == "tts" -> listOf("audio")
                else -> emptyList()
            }
        },
        capabilities = buildSet {
            if ("tools" in flags || "tool_choice" in flags || capabilities.reportsSupport("tools") ||
                capabilities.reportsSupport("function_calling") || capabilities.reportsSupport("server_tools")) add(ModelCapability.TOOLS)
            if ("reasoning" in flags || "reasoning_effort" in flags || capabilities.reportsSupport("reasoning") ||
                capabilities.reportsSupport("thinking") || item.opt("thinking") == true) add(ModelCapability.REASONING)
        },
        contextTokens = item.tokenLimit("context_length") ?: item.tokenLimit("context_window") ?: topProvider?.tokenLimit("context_length"),
        inputTokens = item.tokenLimit("inputTokenLimit") ?: item.tokenLimit("max_input_tokens"),
        outputTokens = item.tokenLimit("outputTokenLimit") ?: topProvider?.tokenLimit("max_completion_tokens")
            ?: item.tokenLimit("max_completion_tokens") ?: item.tokenLimit("max_output_tokens") ?: item.tokenLimit("max_tokens"),
        features = buildSet {
            if (capabilities.reportsSupport("streaming")) add(CatalogFeature.STREAMING)
            if (capabilities.reportsSupport("web") || serverTools.reportsSupport("web_search")) add(CatalogFeature.WEB_ACCESS)
            if (capabilities.reportsSupport("structured_outputs")) add(CatalogFeature.STRUCTURED_OUTPUTS)
            if (serverTools.reportsSupport("code_execution")) add(CatalogFeature.CODE_EXECUTION)
        }
    )
}

private fun JSONObject?.reportsSupport(key: String): Boolean =
    this?.opt(key) == true || this?.optJSONObject(key)?.opt("supported") == true

private fun JSONObject.catalogModalities(direction: String): JSONArray? {
    val field = "${direction}_modalities"
    return optJSONObject("architecture")?.optJSONArray(field) ?: optJSONArray(field) ?: optJSONObject("modalities")?.optJSONArray(direction)
}

private fun JSONObject.tokenLimit(key: String): Int? = opt(key)?.toString()?.toIntOrNull()?.takeIf { it > 0 }

private val catalogLabelPattern = Regex("[a-z0-9_-]{1,40}")
private fun catalogLabels(values: JSONArray?): List<String> = (0 until (values?.length() ?: 0)).mapNotNull { index ->
    (values?.opt(index) as? String)?.trim()?.lowercase()?.takeIf(catalogLabelPattern::matches)
}.distinct()

private fun httpFailure(provider: ProviderProfile, code: Int, retryAfter: String? = null): ChatFailure = ChatFailure(
    when (code) {
        400, 422 -> "${provider.label} rejected the request. Try a different model or a shorter conversation."
        401, 403 -> "${provider.label} denied access. Check your API key and model permissions."
        402 -> "${provider.label} requires more credits for this request. Check your provider balance."
        404 -> "${provider.label} couldn’t find this model. Choose another model and retry."
        413 -> "This conversation is too long for the provider. Start a new chat with a shorter prompt."
        408, 504 -> "${provider.label} timed out. Try again shortly."
        429 -> "${provider.label} limited this request. Check your quota or billing, or try again shortly."
        in 300..399 -> "${provider.label} redirected the request. Check the API paths in Settings."
        in 500..599 -> "${provider.label} is temporarily unavailable. Try again shortly."
        else -> "${provider.label} returned HTTP $code. You can retry."
    },
    statusCode = code,
    retryDelayMs = httpRetryDelay(code, retryAfter)
)

private fun payload(
    model: ChatModel,
    turns: List<ChatTurn>,
    providerBody: String,
    generation: GenerationPreferences
): JSONObject {
    val messages = JSONArray()
    val body = requestFields(providerBody)
    val modelFields = requestFields(model.settings.requestBody)
    modelFields.keys().forEach { field -> body.put(field, modelFields.get(field)) }
    val maxOutput = generation.maxOutputTokens ?: model.settings.maxOutputTokens
    val protocol = model.provider.protocol
    val streaming = generation.streaming != false
    if (protocol == ChatProtocol.CHAT_COMPLETIONS && !generation.systemPrompt.isNullOrBlank()) {
        messages.put(JSONObject().put("role", "system").put("content", generation.systemPrompt))
    }
    for (turn in mergeConsecutiveTurns(turns)) {
        val role = when {
            turn.role == Role.USER -> "user"
            protocol == ChatProtocol.GEMINI -> "model"
            else -> "assistant"
        }
        val message = JSONObject().put("role", role)
        if (protocol == ChatProtocol.GEMINI) {
            message.put("parts", contentParts(protocol, turn))
        } else if (turn.attachments.isNotEmpty()) {
            message.put("content", contentParts(protocol, turn))
        } else {
            message.put("content", turn.text)
        }
        messages.put(message)
    }
    return when (protocol) {
        ChatProtocol.RESPONSES -> body.put("model", model.id).put("input", messages)
            .put("stream", streaming).put("store", false).put("max_output_tokens", maxOutput)
        ChatProtocol.MESSAGES -> body.put("model", model.id).put("messages", messages)
            .put("stream", streaming).put("max_tokens", maxOutput ?: minOf(model.settings.contextTokens ?: 4096, 4096))
        ChatProtocol.CHAT_COMPLETIONS -> body.put("model", model.id).put("messages", messages).put("stream", streaming)
            .put("max_tokens", maxOutput)
            .apply { if (model.provider == Provider.MINIMAX) put("reasoning_split", true) }
        ChatProtocol.GEMINI -> body.put("contents", messages).apply {
            if (maxOutput != null) {
                val config = optJSONObject("generationConfig") ?: JSONObject()
                put("generationConfig", config.put("maxOutputTokens", maxOutput))
            }
        }
    }.apply { applyGenerationPreferences(model, generation) }
}

private fun contentParts(protocol: ChatProtocol, turn: ChatTurn): JSONArray = JSONArray().apply {
    if (turn.text.isNotEmpty() || turn.attachments.isEmpty()) {
        put(JSONObject().put("text", turn.text).apply {
            when (protocol) {
                ChatProtocol.RESPONSES -> put("type", "input_text")
                ChatProtocol.GEMINI -> Unit
                else -> put("type", "text")
            }
        })
    }
    for (attachment in turn.attachments) {
        val mediaType = attachment.mediaType
        put(when (protocol) {
            ChatProtocol.RESPONSES -> JSONObject().put("type", "input_image")
                .put("image_url", "data:$mediaType;base64,${attachment.base64}")
            ChatProtocol.CHAT_COMPLETIONS -> JSONObject().put("type", "image_url")
                .put("image_url", JSONObject().put("url", "data:$mediaType;base64,${attachment.base64}"))
            ChatProtocol.MESSAGES -> JSONObject().put("type", "image").put("source", JSONObject()
                .put("type", "base64").put("media_type", mediaType).put("data", attachment.base64))
            ChatProtocol.GEMINI -> JSONObject().put("inline_data", JSONObject()
                .put("mime_type", mediaType).put("data", attachment.base64))
        })
    }
}

private fun mergeConsecutiveTurns(turns: List<ChatTurn>): List<ChatTurn> = buildList {
    for (turn in turns) {
        val previous = lastOrNull()
        if (previous?.role == turn.role) {
            val text = listOf(previous.text, turn.text).filter(String::isNotEmpty).joinToString("\n\n")
            set(lastIndex, previous.copy(text = text, attachments = previous.attachments + turn.attachments))
        } else {
            add(turn)
        }
    }
}
