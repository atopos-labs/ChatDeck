package com.relaychat.network

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.ChatTurn
import com.relaychat.data.Provider
import com.relaychat.data.Role
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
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

class ChatFailure(message: String, val statusCode: Int? = null) : IOException(message)

class ChatApi(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build(),
    private val endpoints: Map<Provider, HttpUrl> = Provider.entries.mapNotNull { provider ->
        provider.baseUrl?.let { provider to it.toHttpUrl() }
    }.toMap()
) {
    suspend fun connect(provider: Provider, key: String): List<ChatModel> {
        if (provider == Provider.OPENROUTER) {
            // OpenRouter's public model catalog also responds without a valid key.
            val keyUrl = url(provider).addPathSegment("key").build()
            readJson(provider, request(provider, key, keyUrl).build())
        }
        return listModels(provider, key)
    }

    suspend fun listModels(provider: Provider, key: String): List<ChatModel> {
        try {
            return fetchModels(provider, key)
        } catch (failure: ChatFailure) {
            if (provider.fallbackModelIds.isEmpty() || failure.statusCode !in setOf(404, 405, 501)) throw failure
            return provider.fallbackModelIds.map { ChatModel(provider, it, it) }
        }
    }

    private suspend fun fetchModels(provider: Provider, key: String): List<ChatModel> {
        val labelFields = when (provider.protocol) {
            ChatProtocol.GEMINI -> listOf("displayName")
            ChatProtocol.CHAT_COMPLETIONS -> listOf("display_name", "name", "title", "displayName")
            else -> listOf("display_name")
        }
        val models = mutableListOf<ChatModel>()
        val seenPages = mutableSetOf<String>()
        var nextPage: String? = null
        do {
            val url = url(provider).addPathSegment("models").apply {
                when (provider) {
                    Provider.COHERE -> {
                        // Cohere lists models under its native API, on the same host as its compatibility API.
                        encodedPath("/v1/models")
                        addQueryParameter("endpoint", "chat")
                        addQueryParameter("page_size", "100")
                        nextPage?.let { addQueryParameter("page_token", it) }
                    }
                    Provider.ANTHROPIC -> {
                        addQueryParameter("limit", "100")
                        nextPage?.let { addQueryParameter("after_id", it) }
                    }
                    Provider.GEMINI -> {
                        addQueryParameter("pageSize", "100")
                        nextPage?.let { addQueryParameter("pageToken", it) }
                    }
                    Provider.VENICE -> addQueryParameter("type", "text")
                    Provider.FEATHERLESS -> {
                        addQueryParameter("training", "uncensored")
                        addQueryParameter("available_on_current_plan", "true")
                        addQueryParameter("sort", "-popularity")
                        addQueryParameter("per_page", "100")
                    }
                    else -> Unit
                }
            }.build()
            val page = readJson(provider, request(provider, key, url).build())
            val items = page.optJSONArray("data") ?: page.optJSONArray("models")
                ?: throw ChatFailure("${provider.label} didn’t return a model list.")
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val idField = if (provider == Provider.GEMINI || provider == Provider.COHERE) "name" else "id"
                val rawId = item.opt(idField) as? String ?: continue
                val id = if (provider == Provider.GEMINI) rawId.removePrefix("models/") else rawId
                if (!supportsChat(provider, item, id)) continue
                val label = labelFields.firstNotNullOfOrNull { field ->
                    (item.opt(field) as? String)?.takeIf(String::isNotBlank)
                } ?: id
                models.add(ChatModel(provider, id, label))
            }
            nextPage = when (provider) {
                Provider.COHERE -> page.optString("next_page_token")
                Provider.ANTHROPIC -> page.takeIf { it.optBoolean("has_more") }?.optString("last_id")
                Provider.GEMINI -> page.optString("nextPageToken")
                else -> null
            }?.takeIf { it.isNotBlank() && seenPages.add(it) }
        } while (nextPage != null)
        return models.distinctBy { it.id }.sortedBy { it.label.lowercase() }
    }

    fun stream(model: ChatModel, key: String?, turns: List<ChatTurn>): Flow<String> {
        if (model.provider == Provider.DEMO) return demoReply(turns.last().text)
        return callbackFlow {
            val provider = model.provider
            val url = url(provider).apply {
                when (provider.protocol) {
                    ChatProtocol.RESPONSES -> addPathSegment("responses")
                    ChatProtocol.MESSAGES -> addPathSegment("messages")
                    ChatProtocol.CHAT_COMPLETIONS -> addPathSegments("chat/completions")
                    ChatProtocol.GEMINI -> addPathSegment("models")
                        .addPathSegment("${model.id}:streamGenerateContent")
                        .addQueryParameter("alt", "sse")
                    ChatProtocol.LOCAL -> error("Demo uses the local reply")
                }
            }.build()
            val call = client.newCall(
                request(provider, requireNotNull(key), url)
                    .header("Accept", "text/event-stream")
                    .post(payload(model, turns).toString().toRequestBody(JSON))
                    .build()
            )
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    close(ChatFailure("Couldn’t reach ${provider.label}. Check your connection and retry."))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            if (!it.isSuccessful) throw httpFailure(provider, it.code)
                            val source = it.body?.source() ?: throw ChatFailure("The provider sent an empty response.")
                            val events = StreamEvents(provider)
                            readEvents(source) { event ->
                                events.consume(event).forEach { delta ->
                                    if (trySendBlocking(delta).isFailure) return@readEvents false
                                }
                                !events.finished
                            }
                            events.checkComplete()
                        }
                        close()
                    } catch (failure: ChatFailure) {
                        close(failure)
                    } catch (_: IOException) {
                        close(ChatFailure("The connection dropped during the reply. You can retry."))
                    } catch (_: Exception) {
                        close(ChatFailure("The provider returned an unreadable reply. You can retry."))
                    }
                }
            })
            awaitClose { call.cancel() }
        }
    }

    private fun url(provider: Provider) = endpoints.getValue(provider).newBuilder()

    private fun request(provider: Provider, key: String, url: HttpUrl): Request.Builder =
        Request.Builder().url(url).apply {
            when (provider.protocol) {
                ChatProtocol.RESPONSES, ChatProtocol.CHAT_COMPLETIONS -> header("Authorization", "Bearer $key")
                ChatProtocol.MESSAGES -> {
                    header("x-api-key", key)
                    header("anthropic-version", "2023-06-01")
                }
                ChatProtocol.GEMINI -> header("x-goog-api-key", key)
                ChatProtocol.LOCAL -> error("Demo has no API key")
            }
        }

    private suspend fun readJson(provider: Provider, request: Request): JSONObject = suspendCancellableCoroutine { result ->
        val call = client.newCall(request)
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                result.resumeWithException(ChatFailure("Couldn’t reach ${provider.label}. Check your connection and retry."))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val data = response.use {
                        if (!it.isSuccessful) throw httpFailure(provider, it.code)
                        JSONObject(requireNotNull(it.body).string())
                    }
                    result.resume(data)
                } catch (failure: ChatFailure) {
                    result.resumeWithException(failure)
                } catch (_: Exception) {
                    result.resumeWithException(ChatFailure("Couldn’t read the model list from ${provider.label}."))
                }
            }
        })
    }

    private fun supportsChat(provider: Provider, item: JSONObject, id: String): Boolean {
        if (id.isBlank()) return false
        return when (provider.protocol) {
            ChatProtocol.RESPONSES -> if (provider == Provider.OPENAI) {
                (id.startsWith("gpt-") || id.matches(Regex("^o[0-9].*"))) && openAiNonChatModels.none { it in id }
            } else compatibleTextModel(item, id)
            ChatProtocol.GEMINI -> item.optJSONArray("supportedGenerationMethods")?.let { methods ->
                (0 until methods.length()).any { methods.optString(it) == "generateContent" }
            } == true && id.startsWith("gemini-") && geminiNonChatModels.none { it in id }
            ChatProtocol.CHAT_COMPLETIONS -> compatibleTextModel(item, id)
            ChatProtocol.MESSAGES -> true
            ChatProtocol.LOCAL -> false
        }
    }

    private fun compatibleTextModel(item: JSONObject, id: String): Boolean {
        val chatCapability = item.optJSONObject("capabilities")?.opt("completion_chat")
        if (chatCapability == false) return false

        val type = item.optString("type").lowercase()
        if (type in nonChatTypes || type.split('-', '_').any { it in nonChatIdParts }) return false

        val architecture = item.optJSONObject("architecture")
        val modalities = item.optJSONObject("modalities")
        val input = architecture?.optJSONArray("input_modalities")
            ?: item.optJSONArray("input_modalities") ?: modalities?.optJSONArray("input")
        if (!allowsText(input)) return false
        val output = architecture?.optJSONArray("output_modalities")
            ?: item.optJSONArray("output_modalities") ?: modalities?.optJSONArray("output")
        if (!allowsText(output)) return false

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

private fun httpFailure(provider: Provider, code: Int): ChatFailure = ChatFailure(
    when (code) {
        400, 422 -> "${provider.label} rejected the request. Try a different model or a shorter conversation."
        401, 403 -> "${provider.label} denied access. Check your API key and model permissions."
        402 -> "${provider.label} requires more credits for this request. Check your provider balance."
        404 -> "${provider.label} couldn’t find this model. Choose another model and retry."
        413 -> "This conversation is too long for the provider. Start a new chat with a shorter prompt."
        429 -> "${provider.label} limited this request. Check your quota or billing, or try again shortly."
        in 500..599 -> "${provider.label} is temporarily unavailable. Try again shortly."
        else -> "${provider.label} returned HTTP $code. You can retry."
    },
    statusCode = code
)

private fun payload(model: ChatModel, turns: List<ChatTurn>): JSONObject {
    val messages = JSONArray()
    val body = JSONObject()
    for (turn in mergeConsecutiveTurns(turns)) {
        val role = when {
            turn.role == Role.USER -> "user"
            model.provider == Provider.GEMINI -> "model"
            else -> "assistant"
        }
        val message = JSONObject().put("role", role)
        if (model.provider == Provider.GEMINI) {
            message.put("parts", JSONArray().put(JSONObject().put("text", turn.text)))
        } else {
            message.put("content", turn.text)
        }
        messages.put(message)
    }
    return when (model.provider.protocol) {
        ChatProtocol.RESPONSES -> body.put("model", model.id).put("input", messages)
            .put("stream", true).put("store", false)
        ChatProtocol.MESSAGES -> body.put("model", model.id).put("messages", messages)
            .put("stream", true).put("max_tokens", 4096)
        ChatProtocol.CHAT_COMPLETIONS -> body.put("model", model.id).put("messages", messages).put("stream", true)
            .apply { if (model.provider == Provider.MINIMAX) put("reasoning_split", true) }
        ChatProtocol.GEMINI -> body.put("contents", messages)
        ChatProtocol.LOCAL -> error("Demo has no request body")
    }
}

private fun mergeConsecutiveTurns(turns: List<ChatTurn>): List<ChatTurn> = buildList {
    for (turn in turns) {
        val previous = lastOrNull()
        if (previous?.role == turn.role) {
            set(lastIndex, previous.copy(text = "${previous.text}\n\n${turn.text}"))
        } else {
            add(turn)
        }
    }
}

private fun demoReply(prompt: String): Flow<String> = flow {
    val reply = when {
        prompt.contains("rainy weekend", ignoreCase = true) ->
            "## A low-key rainy weekend\n\n" +
                "**Saturday:** Make a slow breakfast, then visit a museum or browse a bookstore. " +
                "In the evening, pick a film and cook something warm.\n\n" +
                "**Sunday:** Try a new recipe, put on a favorite album, and take a short walk " +
                "if the rain lets up. Set aside an hour to get ready for the week."
        prompt.contains("api", ignoreCase = true) ->
            "## What’s an API?\n\nAn API is an agreed way for one program to ask another program " +
                "for information or an action. A weather app might ask for a forecast like this:\n\n" +
                "```http\nGET /forecast?city=Oslo\n```\n\n" +
                "The weather service sends back a structured reply the app can display."
        prompt.contains("thank-you", ignoreCase = true) ->
            "Hi [Name],\n\nThanks for taking the time to help me today. I really appreciated " +
                "your advice and the care you put into walking me through it.\n\n" +
                "I hope I can return the favor sometime.\n\nBest,\n[Your name]"
        else -> "You’re chatting in **Demo**. Try one of the example prompts, or add an API key " +
            "in **Settings** to get a live answer from your chosen provider."
    }
    for (chunk in reply.chunked(13)) {
        delay(26)
        emit(chunk)
    }
}
