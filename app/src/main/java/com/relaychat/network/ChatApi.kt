package com.relaychat.network

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.ChatTurn
import com.relaychat.data.CatalogFeature
import com.relaychat.data.CustomProvider
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.ModelCapability
import com.relaychat.data.ModelCatalogInfo
import com.relaychat.data.ModelModality
import com.relaychat.data.Provider
import com.relaychat.data.ProviderProfile
import com.relaychat.data.Role
import com.relaychat.data.RequestFailure
import com.relaychat.data.normalizeModelId
import com.relaychat.data.objects
import com.relaychat.data.string
import com.relaychat.data.supportsAttachmentInput
import com.relaychat.data.withModelSettings
import com.relaychat.data.requestFields
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
import org.json.JSONException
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

enum class ConnectionTestResult { MODEL_LIST_REACHABLE, STATIC_MODEL_LIST }

class ChatApi(
    client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build(),
    private val endpoints: Map<Provider, HttpUrl> = Provider.entries.mapNotNull { provider ->
        provider.baseUrl?.let { provider to it.toHttpUrl() }
    }.toMap(),
    private val anonRouterCatalogUrl: HttpUrl = PricingSource.ANONROUTER.url.toHttpUrl()
) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val catalogLock = Mutex()
    private data class RouteHints(
        val inputs: List<String>, val features: Set<String>, val contextTokens: Int?, val outputTokens: Int?
    )
    private var anonRoutes = emptyMap<String, RouteHints>()
    private var nextAnonRefresh = 0L
    private val catalogClient by lazy { this.client.newBuilder().callTimeout(5, TimeUnit.SECONDS).build() }

    // The public catalog supplements metadata only. The keyed endpoint controls which models appear.
    private suspend fun anonRouterRoutes(): Map<String, RouteHints> = catalogLock.withLock {
        val now = System.nanoTime()
        if (nextAnonRefresh != 0L && now - nextAnonRefresh < 0) return@withLock anonRoutes
        try {
            val request = Request.Builder().url(anonRouterCatalogUrl).build()
            val rows = readJson(Provider.ANONROUTER, request, catalogClient, 8L * 1024 * 1024,
                "public model catalog").optJSONArray("models") ?: throw ChatFailure("Missing model catalog.")
            anonRoutes = buildMap {
                for (row in rows.objects()) {
                    if (row.optString("primaryModality") != "text") continue
                    val id = row.optString("id")
                    val modalities = catalogLabels(row.optJSONArray("modalities"))
                    if (id.isNotBlank() && "text" in modalities) {
                        val features = catalogLabels(row.optJSONArray("features")).toSet()
                        val inputs = buildList {
                            add("text")
                            if ("vision" in features) add("image")
                            if ("audio-input" in features) add("audio")
                            if ("video-input" in features) add("video")
                        }
                        put(id, RouteHints(inputs, features, row.tokenLimit("contextTokens"), row.tokenLimit("maxOutputTokens")))
                    }
                }
            }
            nextAnonRefresh = now + TimeUnit.HOURS.toNanos(1)
        } catch (_: IOException) {
            nextAnonRefresh = now + TimeUnit.MINUTES.toNanos(1)
        }
        anonRoutes
    }

    private val imageClient by lazy {
        // Use a fresh connection for each billable image request.
        this.client.newBuilder().connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .readTimeout(4, TimeUnit.MINUTES).callTimeout(5, TimeUnit.MINUTES).build()
    }

    internal suspend fun generateImage(target: StudioModel, key: String?, image: StudioRequest, options: ChatRequestOptions?): ByteArray {
        val provider = target.model.provider
        if (!provider.enabled) throw ChatFailure("Enable ${provider.label} in Settings first.")
        if (!target.canGenerate) throw ChatFailure("Enable Text input and Image output for this model to create images.")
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
        }.post(imageRequestBody(target, image, options?.body.orEmpty()).singleAttempt()).build()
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
                advertisedEdits = "input_references" in supported, aspect = "aspect_ratio" in supported)
        }
    }

    suspend fun connect(provider: Provider, key: String, options: ChatRequestOptions? = null): List<ChatModel> {
        checkKey(provider, key, options)
        return listModels(provider, key, options)
    }

    suspend fun testConnection(
        provider: ProviderProfile, key: String?, options: ChatRequestOptions? = null
    ): ConnectionTestResult {
        checkKey(provider, key, options)
        return try {
            readModelPage(provider, key, options, null)
            ConnectionTestResult.MODEL_LIST_REACHABLE
        } catch (failure: ChatFailure) {
            if (!canUseCatalogFallback(provider, failure)) throw failure
            ConnectionTestResult.STATIC_MODEL_LIST
        }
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
            if (!canUseCatalogFallback(provider, failure)) throw failure
            return provider.fallbackModelIds.map { ChatModel(provider, it, it) }
        }
    }

    private fun canUseCatalogFallback(provider: ProviderProfile, failure: ChatFailure): Boolean =
        provider.fallbackModelIds.isNotEmpty() && failure.statusCode in setOf(404, 405, 501)

    private suspend fun fetchModels(
        provider: ProviderProfile, key: String?, options: ChatRequestOptions?, includeAll: Boolean
    ): List<ChatModel> {
        if (provider == Provider.CHATGPT) {
            val (page, _) = readModelPage(provider, key, null, null)
            val catalog = page.optJSONArray("models") ?: throw ChatFailure("ChatGPT did not return an account model catalog.")
            return catalog.objects().filter { it.optString("visibility") == "list" }.mapNotNull { item ->
                val slug = provider.normalizeModelId(item.optString("slug")) ?: return@mapNotNull null
                val info = catalogInfo(item, true, emptyList(), emptySet())
                ChatModel(provider, slug, item.optString("display_name").ifBlank { slug }, catalogInfo = info)
                    .withModelSettings(null)
            }.distinctBy { it.id }.toList()
        }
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
            val anonCatalog = if (provider == Provider.ANONROUTER && items.objects().any {
                    supportsChat(provider, it, it.optString("id")) &&
                        (it.needsAnonInputReport() || it.missingTools() || it.missingReasoning() ||
                            it.catalogContextLimit() == null || it.catalogOutputLimit() == null)
                }) anonRouterRoutes() else emptyMap()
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
                val route = anonCatalog[id]
                val hints = route ?: anonCatalog[item.optString("canonical_slug")]
                val extraInputs = hints?.inputs?.takeIf { item.needsAnonInputReport() }.orEmpty()
                val reported = catalogInfo(item, chat, extraInputs, hints?.features.orEmpty())
                // Alternate routes can share a canonical model but have different limits.
                val info = if (route == null) reported else reported.copy(
                    contextTokens = reported.contextTokens ?: route.contextTokens,
                    outputTokens = reported.outputTokens ?: route.outputTokens
                )
                models.add(ChatModel(provider, id, label, catalogInfo = info).withModelSettings(null))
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
        webSearch: Boolean, readTrailingUsage: Boolean, mcpRound: McpModelRound? = null
    ): Flow<ChatStreamEvent> {
        require(model.provider.baseUrl != null) { "Select a live model before sending a message." }
        return callbackFlow {
            val provider = model.provider
            val generation = options?.generation ?: GenerationPreferences()
            val streaming = model.provider == Provider.CHATGPT || generation.streaming != false
            val search = generation.webSearch ?: webSearch
            if (!provider.enabled) throw ChatFailure("Enable ${provider.label} in Settings to send a message.", requestFailure = RequestFailure.CONFIGURATION)
            if (search && !model.supportsNativeWebSearch()) throw ChatFailure("Web search is unavailable for this model.", requestFailure = RequestFailure.CONFIGURATION)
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
                mcpRound?.configure(this)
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
                            if (!it.isSuccessful) throw chatHttpFailure(provider, it)
                            val source = it.body.source()
                            if (source.exhausted()) throw ChatFailure("The provider sent an empty response.", requestFailure = RequestFailure.INVALID_RESPONSE)
                            val events = StreamEvents(provider, readTrailingUsage, mcpRound = mcpRound)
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
                        close(ChatFailure("The provider returned an unreadable reply. You can retry.", requestFailure = RequestFailure.INVALID_RESPONSE))
                    }
                }
            })
            awaitClose { call.cancel() }
        }
    }

    internal fun mcpRound(
        model: ChatModel, key: String?, turns: List<ChatTurn>, options: ChatRequestOptions,
        round: McpModelRound
    ): Flow<ChatStreamEvent> = streamEvents(model, key, turns, options, false, true, round)

    private fun url(provider: Provider) = endpoints.getValue(provider).newBuilder()

    private fun request(
        provider: ProviderProfile,
        key: String?,
        url: HttpUrl,
        options: ChatRequestOptions? = null
    ): Request.Builder =
        Request.Builder().url(url).apply {
            if (provider == Provider.CHATGPT && key.isNullOrBlank()) throw ChatFailure("Connect your ChatGPT account in Providers.", requestFailure = RequestFailure.AUTHENTICATION)
            if (provider.requiresKey && key.isNullOrEmpty()) throw ChatFailure("Add a ${provider.label} API key in Settings.", requestFailure = RequestFailure.AUTHENTICATION)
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
                        if (!it.isSuccessful) throw chatHttpFailure(provider, it)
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
            } else compatibleTextModel(item, id, provider.protocol)
            ChatProtocol.GEMINI -> {
                val generates = item.optJSONArray("supportedGenerationMethods")?.let { methods ->
                    (0 until methods.length()).any { methods.optString(it) == "generateContent" }
                }
                if (provider is CustomProvider) generates != false && compatibleTextModel(item, id, provider.protocol)
                else generates == true && id.startsWith("gemini-") && geminiNonChatModels.none { it in id }
            }
            ChatProtocol.CHAT_COMPLETIONS -> compatibleTextModel(item, id, provider.protocol)
            ChatProtocol.MESSAGES -> true
        }
    }

    private fun compatibleTextModel(item: JSONObject, id: String, protocol: ChatProtocol): Boolean {
        val chatCapability = item.optJSONObject("capabilities")?.opt("completion_chat")
        if (chatCapability == false) return false

        val type = item.optString("model_type").ifBlank { item.optString("type") }.lowercase()
        if (type in nonChatTypes || type.split('-', '_').any { it in nonChatIdParts }) return false

        val supportedInputs = if (protocol == ChatProtocol.GEMINI) setOf("text", "image", "audio", "video")
        else setOf("text", "image")
        if (!allowsModalities(item.catalogModalities("input"), supportedInputs)) return false
        if (!allowsModalities(item.catalogModalities("output"), setOf("text"))) return false

        return id.lowercase().split('/', '-', '_', '.', ':').none { it in nonChatIdParts }
    }

    private fun allowsModalities(modalities: JSONArray?, supported: Set<String>): Boolean =
        modalities == null || modalities.length() == 0 ||
            (0 until modalities.length()).any { modalities.optString(it).lowercase() in supported }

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

private fun JSONObject.needsAnonInputReport(): Boolean {
    val flags = optJSONObject("capabilities")
    return (catalogModalities("input")?.length() ?: 0) == 0 &&
        flags?.has("vision") != true && flags?.has("image_input") != true
}

private fun JSONObject.missingTools(): Boolean {
    val flags = optJSONObject("capabilities")
    return !has("supported_parameters") && listOf("tools", "function_calling", "server_tools").none { flags?.has(it) == true }
}

private fun JSONObject.missingReasoning(): Boolean {
    val flags = optJSONObject("capabilities")
    return !has("supported_parameters") && !has("thinking") && flags?.has("reasoning") != true && flags?.has("thinking") != true
}

private fun catalogInfo(
    item: JSONObject, chatCompatible: Boolean, supplementalInputs: List<String>, supplementalFeatures: Set<String>
): ModelCatalogInfo {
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
                addAll(supplementalInputs)
                val visionReported = capabilities?.has("vision") == true || capabilities?.has("image_input") == true
                if (chatCompatible && (visionReported || pdf)) add("text")
                if (vision) add("image")
                if (pdf) add("pdf")
            }.distinct()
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
                capabilities.reportsSupport("function_calling") || capabilities.reportsSupport("server_tools") ||
                "tool-calling" in supplementalFeatures && item.missingTools()) add(ModelCapability.TOOLS)
            if ("reasoning" in flags || "reasoning_effort" in flags || capabilities.reportsSupport("reasoning") ||
                capabilities.reportsSupport("thinking") || item.opt("thinking") == true ||
                "reasoning" in supplementalFeatures && item.missingReasoning()) add(ModelCapability.REASONING)
        },
        contextTokens = item.catalogContextLimit(),
        inputTokens = item.tokenLimit("inputTokenLimit") ?: item.tokenLimit("max_input_tokens"),
        outputTokens = item.catalogOutputLimit(),
        features = buildSet {
            if (capabilities.reportsSupport("streaming")) add(CatalogFeature.STREAMING)
            if (capabilities.reportsSupport("web") || serverTools.reportsSupport("web_search")) add(CatalogFeature.WEB_ACCESS)
            if (capabilities.reportsSupport("structured_outputs")) add(CatalogFeature.STRUCTURED_OUTPUTS)
            if (serverTools.reportsSupport("code_execution")) add(CatalogFeature.CODE_EXECUTION)
        }
    )
}

private fun JSONObject.catalogContextLimit(): Int? = tokenLimit("context_length") ?: tokenLimit("context_window")
    ?: optJSONObject("top_provider")?.tokenLimit("context_length")

private fun JSONObject.catalogOutputLimit(): Int? = tokenLimit("outputTokenLimit")
    ?: optJSONObject("top_provider")?.tokenLimit("max_completion_tokens")
    ?: tokenLimit("max_completion_tokens") ?: tokenLimit("max_output_tokens") ?: tokenLimit("max_tokens")

private fun JSONObject?.reportsSupport(key: String): Boolean =
    this?.opt(key) == true || this?.optJSONObject(key)?.opt("supported") == true

private fun JSONObject.catalogModalities(direction: String): JSONArray? {
    val field = "${direction}_modalities"
    val architecture = optJSONObject("architecture")
    val listed = architecture?.optJSONArray(field) ?: optJSONArray(field) ?: optJSONObject("modalities")?.optJSONArray(direction)
    if (listed != null && listed.length() > 0) return listed
    val parts = architecture?.optString("modality")?.split("->") ?: return null
    if (parts.size != 2) return null
    return JSONArray(parts[if (direction == "input") 0 else 1].split('+').map(String::trim))
}

private fun JSONObject.tokenLimit(key: String): Int? = opt(key)?.toString()?.toIntOrNull()?.takeIf { it > 0 }

private val catalogLabelPattern = Regex("[a-z0-9_-]{1,40}")
private fun catalogLabels(values: JSONArray?): List<String> = (0 until (values?.length() ?: 0)).mapNotNull { index ->
    (values?.opt(index) as? String)?.trim()?.lowercase()?.takeIf(catalogLabelPattern::matches)
}.distinct()

internal const val CONTEXT_LIMIT_MESSAGE =
    "This request exceeds the model’s context window. Compact the chat, remove attachments, or lower the output limit."

private val contextErrorMessage = Regex(
    """\b(?:context (?:length|window|limit) (?:exceeded|reached)|no context (?:is )?(?:left|remaining)|maximum context length)\b""",
    RegexOption.IGNORE_CASE
)

internal fun JSONObject.exceedsContextWindow(): Boolean {
    val error = optJSONObject("error") ?: this
    val code = error.string("code")?.takeIf(String::isNotBlank) ?: error.string("type")
    return code == "context_length_exceeded" || code == "context_window_exceeded" ||
        contextErrorMessage.containsMatchIn(error.string("message").orEmpty())
}

internal fun JSONObject.inputFailure(status: Int? = null): ChatFailure? {
    if (exceedsContextWindow()) return ChatFailure(CONTEXT_LIMIT_MESSAGE, statusCode = status, requestFailure = RequestFailure.CONTEXT_LIMIT)
    val error = optJSONObject("error") ?: this
    val code = error.string("code") ?: error.string("type")
    return when (code) {
        "unsupported_image", "unsupported_media_type", "unsupported_image_format", "unsupported_input_modality" ->
            ChatFailure("The provider can’t read this attachment. Change the file or choose another model.",
                statusCode = status, requestFailure = RequestFailure.UNSUPPORTED_INPUT)
        else -> null
    }
}

internal fun chatGptFailure(json: JSONObject, status: Int? = null, retryAfter: String? = null): ChatFailure? {
    val code = (json.optJSONObject("error") ?: json).optString("code")
    val message = when (code) {
        "subscription_sharing_usage_limit_exceeded" -> "ChatGPT plan usage limit reached. Review your limit in ChatGPT usage settings."
        "subscription_sharing_user_not_eligible" -> "Your ChatGPT account or workspace is not eligible to share plan usage."
        "subscription_sharing_user_unavailable", "subscription_sharing_usage_unavailable" -> "ChatGPT could not check plan usage. Try again later."
        "subscription_sharing_unsupported_capability" -> "Your ChatGPT plan does not support this request. Change the input or model."
        "subscription_sharing_route_not_supported" -> "This action is unavailable through a ChatGPT plan."
        "subscription_sharing_invalid_user", "chatpass_v2_invalid_authorization_context", "chatpass_v2_scope_not_authorized" -> "Reconnect your ChatGPT account in Providers."
        else -> when (status) {
            401 -> "Your ChatGPT authorization was rejected. Reconnect in Providers."
            403 -> "Your ChatGPT account or workspace does not allow this request."
            else -> return null
        }
    }
    val reason = when (code) {
        "subscription_sharing_usage_limit_exceeded" -> RequestFailure.RATE_LIMIT
        "subscription_sharing_user_unavailable", "subscription_sharing_usage_unavailable" -> RequestFailure.PROVIDER
        "subscription_sharing_unsupported_capability" -> RequestFailure.UNSUPPORTED_INPUT
        else -> RequestFailure.AUTHENTICATION
    }
    val delay = if (reason == RequestFailure.PROVIDER) httpRetryDelay(status ?: 503, retryAfter) else null
    return ChatFailure(message, statusCode = status, retryDelayMs = delay, requestFailure = reason)
}

private val quotaErrors = setOf("insufficient_quota", "insufficient_credits", "billing_hard_limit_reached")

internal fun JSONObject.quotaFailure(provider: ProviderProfile, status: Int? = null): ChatFailure? {
    val error = optJSONObject("error") ?: this
    if (error.optString("code") !in quotaErrors && error.optString("type") !in quotaErrors) return null
    return ChatFailure("${provider.label} has no available quota. Check your provider balance.", status, requestFailure = RequestFailure.PAYMENT)
}

private fun chatHttpFailure(provider: ProviderProfile, response: Response): ChatFailure {
    if (provider == Provider.CHATGPT) {
        val detail = runCatching { JSONObject(response.peekBody(16L * 1024).string()) }.getOrElse { JSONObject() }
        chatGptFailure(detail, response.code, response.header("Retry-After"))?.let { return it }
    }
    if (response.code == 429) {
        val detail = runCatching { JSONObject(response.peekBody(16L * 1024).string()) }.getOrNull()
        detail?.quotaFailure(provider, response.code)?.let { return it }
    }
    if (response.code == 400 || response.code == 422) {
        val specific = try {
            JSONObject(response.peekBody(16L * 1024).string()).inputFailure(response.code)
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
        if (specific != null) return specific
    }
    return httpFailure(provider, response.code, response.header("Retry-After"))
}

private fun httpFailure(provider: ProviderProfile, code: Int, retryAfter: String? = null): ChatFailure = ChatFailure(
    when (code) {
        400, 422 -> "${provider.label} rejected the request. Try a different model or a shorter conversation."
        401, 403 -> "${provider.label} denied access. Check your API key and model permissions."
        402 -> "${provider.label} requires more credits for this request. Check your provider balance."
        404 -> "${provider.label} couldn’t find this model. Choose another model and retry."
        415 -> "${provider.label} can’t read this attachment type. Change the file or choose another model."
        413 -> "The request exceeds ${provider.label}’s upload size limit. Try a smaller attachment or a shorter chat."
        408, 504 -> "${provider.label} timed out. Try again shortly."
        429 -> "${provider.label} limited this request. Check your quota or billing, or try again shortly."
        in 300..399 -> "${provider.label} redirected the request. Check the API paths in Settings."
        in 500..599 -> "${provider.label} is temporarily unavailable. Try again shortly."
        else -> "${provider.label} returned HTTP $code. You can retry."
    },
    statusCode = code,
    retryDelayMs = httpRetryDelay(code, retryAfter)
)

internal fun mergedRequestFields(providerBody: String, model: ChatModel): JSONObject {
    val body = requestFields(providerBody)
    val modelFields = requestFields(model.settings.requestBody)
    modelFields.keys().forEach { field -> body.put(field, modelFields.get(field)) }
    return body
}

// Some compatible endpoints reject stream_options. Opt in only on providers that support it.
private val streamingUsageProviders = setOf(Provider.ANONROUTER, Provider.DEEPSEEK, Provider.QWEN)

private fun payload(
    model: ChatModel,
    turns: List<ChatTurn>,
    providerBody: String,
    generation: GenerationPreferences
): JSONObject {
    val messages = JSONArray()
    val body = if (model.provider == Provider.CHATGPT) JSONObject() else mergedRequestFields(providerBody, model)
    val acceptsText = model.supportsInput(ModelModality.TEXT)
    if (!acceptsText && (!generation.systemPrompt.isNullOrBlank() ||
            listOf("instructions", "system", "systemInstruction", "system_instruction").any { field ->
                !body.isNull(field) && body.optString(field).isNotBlank()
            })) {
        throw ChatFailure("${model.label} has Text input disabled. Remove the system instructions or enable Text input.")
    }
    val requestTurns = if (acceptsText) turns else turns.withoutText(model)
    val maxOutput = generation.maxOutputTokens ?: model.settings.maxOutputTokens
    val protocol = model.provider.protocol
    val streaming = generation.streaming != false
    if (protocol == ChatProtocol.CHAT_COMPLETIONS && !generation.systemPrompt.isNullOrBlank()) {
        messages.put(JSONObject().put("role", "system").put("content", generation.systemPrompt))
    }
    for (turn in mergeConsecutiveTurns(requestTurns)) {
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
    if (model.provider == Provider.CHATGPT) {
        return body.put("model", model.id).put("input", messages).put("store", false).put("stream", true).apply {
            generation.systemPrompt?.takeIf(String::isNotBlank)?.let { put("instructions", it) }
            generation.reasoningEffort?.let { put("reasoning", JSONObject().put("effort", it.name.lowercase())) }
        }
    }
    return when (protocol) {
        ChatProtocol.RESPONSES -> body.put("model", model.id).put("input", messages)
            .put("stream", streaming).put("store", false).put("max_output_tokens", maxOutput)
        ChatProtocol.MESSAGES -> body.put("model", model.id).put("messages", messages)
            .put("stream", streaming).put("max_tokens", maxOutput ?: minOf(model.settings.contextTokens ?: 4096, 4096))
        ChatProtocol.CHAT_COMPLETIONS -> body.put("model", model.id).put("messages", messages).put("stream", streaming)
            .put("max_tokens", maxOutput)
            .apply {
                if (model.provider == Provider.MINIMAX) put("reasoning_split", true)
                if (streaming && model.provider in streamingUsageProviders) {
                    val options = optJSONObject("stream_options") ?: JSONObject()
                    if (!options.has("include_usage")) options.put("include_usage", true)
                    put("stream_options", options)
                }
            }
        ChatProtocol.GEMINI -> body.put("contents", messages).apply {
            if (maxOutput != null) {
                val config = optJSONObject("generationConfig") ?: JSONObject()
                put("generationConfig", config.put("maxOutputTokens", maxOutput))
            }
        }
    }.apply { applyGenerationPreferences(model, generation) }
}

private fun List<ChatTurn>.withoutText(model: ChatModel): List<ChatTurn> {
    fun supportedMedia(turn: ChatTurn) = turn.attachments.filter { attachment ->
        when (attachment.mediaType.substringBefore('/').lowercase()) {
            "image" -> model.supportsAttachmentInput(ModelModality.IMAGE)
            "audio" -> model.supportsAttachmentInput(ModelModality.AUDIO)
            "video" -> model.supportsAttachmentInput(ModelModality.VIDEO)
            else -> false
        }
    }
    val current = lastOrNull { it.role == Role.USER }
    if (current == null || current.attachments.isEmpty() ||
        any { it.text.isNotBlank() || supportedMedia(it).size != it.attachments.size }) {
        throw ChatFailure("${model.label} has Text input disabled. Choose a compatible model or start a new chat with supported media.")
    }
    return filter { it.attachments.isNotEmpty() }.map { it.copy(text = "") }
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
