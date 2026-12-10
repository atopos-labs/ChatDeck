package com.relaychat

import com.relaychat.data.ChatModel
import com.relaychat.data.AttachmentInput
import com.relaychat.data.ChatCompaction
import com.relaychat.data.ChatTurn
import com.relaychat.data.CatalogFeature
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.ModelCapability
import com.relaychat.data.ModelModality
import com.relaychat.data.ModelSettings
import com.relaychat.data.Provider
import com.relaychat.data.Role
import com.relaychat.data.withModelSettings
import com.relaychat.network.ChatRequestOptions
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import com.relaychat.network.retryPrompt
import com.relaychat.network.ChatStreamEvent
import com.relaychat.data.PromptUpload
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import com.relaychat.network.ConnectionTestResult
import com.relaychat.ui.catalogDetails
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ChatApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ChatApi
    private val prompt = listOf(ChatTurn(Role.USER, "Hello"))

    @Before
    fun start() {
        server = MockWebServer().apply { start() }
        api = ChatApi(endpoints = mapOf(
            Provider.OPENAI to server.url("/v1/"),
            Provider.CHATGPT to server.url("/plan/v1/"),
            Provider.ANONROUTER to server.url("/anon/v1/"),
            Provider.ANTHROPIC to server.url("/v1/"),
            Provider.GEMINI to server.url("/v1beta/"),
            Provider.PERPLEXITY to server.url("/v1/")
        ))
    }

    @Test
    fun chatGptListsOnlyAccountVisibleModelsInServerOrder() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"models":[
          {"slug":"z","display_name":"First choice","visibility":"list","input_modalities":["text","image"]},
          {"slug":"hidden","visibility":"hide"},{"slug":"a","visibility":"list"},{"slug":"z","visibility":"list"}
        ]}"""))
        val models = api.listModels(Provider.CHATGPT, "plan-token")
        assertEquals(listOf("z", "a"), models.map { it.id })
        assertEquals("First choice", models.first().label)
        assertTrue(models.first().supportsInput(ModelModality.IMAGE))
        val request = server.takeRequest()
        assertEquals("/plan/v1/models", request.path)
        assertEquals("Bearer plan-token", request.getHeader("Authorization"))
    }

    @Test
    fun chatGptStreamsWithPlanCompatibleOptionsOnly() = runBlocking {
        events("""data: {"type":"response.output_text.delta","delta":"OK"}""" + "\n\n",
            """data: {"type":"response.completed"}""" + "\n\n")
        val options = ChatRequestOptions(body = """{"metadata":{"unused":"value"}}""",
            generation = GenerationPreferences(streaming = false, maxOutputTokens = 512, systemPrompt = "Be concise"))
        val turns = prompt + ChatTurn(Role.ASSISTANT, "Hi") + ChatTurn(Role.USER, "Continue")
        assertEquals(listOf("OK"), api.stream(ChatModel(Provider.CHATGPT, "entitled", "Plan model"), "plan-token", turns, options).toList())
        val request = server.takeRequest()
        assertEquals("/plan/v1/responses", request.path)
        assertEquals("Bearer plan-token", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals(setOf("model", "input", "instructions", "stream", "store"), body.keys().asSequence().toSet())
        assertTrue(body.getBoolean("stream"))
        assertFalse(body.getBoolean("store"))
        assertEquals("Be concise", body.getString("instructions"))
        assertEquals("assistant", body.getJSONArray("input").getJSONObject(1).getString("role"))
    }

    @Test
    fun chatGptReportsUsageLimitsBeforeOrDuringStream() = runBlocking {
        val code = "subscription_sharing_usage_limit_exceeded"
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"code":"$code"}}"""))
        events("""data: {"type":"response.failed","response":{"error":{"code":"$code"}}}""" + "\n\n")
        repeat(2) {
            val error = runCatching { api.stream(ChatModel(Provider.CHATGPT, "allowed", "Plan"), "plan-token", prompt).toList() }
                .exceptionOrNull() as ChatFailure
            assertEquals(com.relaychat.data.RequestFailure.RATE_LIMIT, error.requestFailure)
            assertTrue(error.message.orEmpty().contains("usage limit"))
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun anonRouterRetriesARejectedPhotoOnceWithANewBody() = runBlocking {
        val model = ChatModel(Provider.ANONROUTER, "vision", "Vision",
            ModelSettings(inputModalities = setOf(ModelModality.TEXT, ModelModality.IMAGE)))
        fun photo(bytes: Int) = listOf(ChatTurn(Role.USER, "hi", listOf(AttachmentInput("image/jpeg",
            java.util.Base64.getEncoder().encodeToString(ByteArray(bytes))))))
        fun send(photos: List<ChatTurn>, limit: Int = 3, reduce: suspend () -> List<ChatTurn>): Flow<ChatStreamEvent> {
            val upload = PromptUpload(model.provider, photos, reduce)
            return flow { emitAll(api.streamEvents(model, "fixture", upload.turns, ChatRequestOptions())) }
                .retryPrompt(limit, upload::reduceRejectedPhotos) {}
        }
        val original = photo(600_000)
        val smaller = photo(100_000)
        server.enqueue(MockResponse().setResponseCode(413))
        events("""data: {"choices":[{"delta":{"content":"Seen"},"finish_reason":"stop"}]}""" + "\n\n", "data: [DONE]\n\n")
        val result = send(original) { smaller }.toList()
        assertTrue(result.filterIsInstance<com.relaychat.network.ChatStreamEvent.TextDelta>().any { it.text == "Seen" })
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals(first.path, second.path)
        assertTrue(second.bodySize < first.bodySize)
        assertTrue(second.body.readUtf8().contains("hi"))
        server.enqueue(MockResponse().setResponseCode(413))
        server.enqueue(MockResponse().setResponseCode(413))
        val failure = runCatching {
            send(original) { smaller }.toList()
        }.exceptionOrNull() as ChatFailure
        assertEquals(413, failure.statusCode)
        assertEquals(4, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(413))
        val tiny = runCatching {
            send(smaller) { error("Unexpected replay") }.toList()
        }.exceptionOrNull() as ChatFailure
        assertEquals(413, tiny.statusCode)
        assertEquals(5, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(413))
        val disabled = runCatching {
            send(original, limit = 0) {
                error("Unexpected photo retry")
            }.toList()
        }.exceptionOrNull() as ChatFailure
        assertEquals(413, disabled.statusCode)
        assertEquals(6, server.requestCount)
        for ((firstError, lastError) in listOf(413 to 503, 503 to 413)) {
            server.enqueue(MockResponse().setResponseCode(firstError))
            server.enqueue(MockResponse().setResponseCode(lastError))
            val count = server.requestCount
            val exhausted = runCatching { send(original, limit = 1) { smaller }.toList() }.exceptionOrNull() as ChatFailure
            assertEquals(lastError, exhausted.statusCode)
            assertEquals(count + 2, server.requestCount)
        }
    }

    @After
    fun stop() {
        server.shutdown()
    }

    @Test
    fun connectionTestAcceptsTheSameCatalogFallbackAsConnect() = runBlocking {
        for (status in listOf(404, 405, 501)) {
            repeat(2) { server.enqueue(MockResponse().setResponseCode(status)) }
            val models = api.connect(Provider.PERPLEXITY, "fixture")
            assertEquals(Provider.PERPLEXITY.fallbackModelIds, models.map { it.id })
            assertEquals(ConnectionTestResult.STATIC_MODEL_LIST, api.testConnection(Provider.PERPLEXITY, "fixture"))
            repeat(2) { assertEquals("/v1/models", server.takeRequest().path) }
        }
        server.enqueue(MockResponse().setBody("""{"data":[]}"""))
        assertEquals(ConnectionTestResult.MODEL_LIST_REACHABLE, api.testConnection(Provider.PERPLEXITY, "fixture"))
    }

    @Test
    fun connectionTestStillReportsAuthenticationAndCatalogFailures() = runBlocking {
        for ((provider, status) in listOf(
            Provider.PERPLEXITY to 401, Provider.PERPLEXITY to 403, Provider.PERPLEXITY to 429,
            Provider.PERPLEXITY to 500, Provider.OPENAI to 404
        )) {
            server.enqueue(MockResponse().setResponseCode(status))
            val failure = runCatching { api.testConnection(provider, "fixture") }.exceptionOrNull()
            assertEquals(status, (failure as ChatFailure).statusCode)
        }
    }

    @Test
    fun imageOnlyChatRejectsTextAndSystemInstructionsBeforeMakingARequest() = runBlocking {
        val model = ChatModel(Provider.OPENAI, "fixture", "Fixture").withModelSettings(
            ModelSettings(inputModalities = setOf(ModelModality.IMAGE))
        )
        val image = AttachmentInput("image/png", "aW1hZ2U=")
        val imageTurn = ChatTurn(Role.USER, "", listOf(image))
        val cases = listOf(
            Triple(prompt, null, "Text input disabled"),
            Triple(listOf(imageTurn.copy(text = "Attached document: note.txt\nPrivate text")), null, "Text input disabled"),
            Triple(listOf(imageTurn.copy(attachments = listOf(image, AttachmentInput("text/plain", "dGV4dA==")))),
                null, "Text input disabled"),
            Triple(listOf(imageTurn.copy(text = "Earlier caption"), imageTurn), null, "Text input disabled"),
            Triple(listOf(ChatTurn(Role.USER, "Attached document: note.txt\nEarlier text"), imageTurn),
                null, "Text input disabled"),
            Triple(listOf(imageTurn, ChatTurn(Role.ASSISTANT, "Earlier answer"), imageTurn), null, "Text input disabled"),
            Triple(listOf(imageTurn), ChatRequestOptions(generation = GenerationPreferences(systemPrompt = "Private instructions")),
                "Remove the system instructions"),
            Triple(listOf(imageTurn), ChatRequestOptions(body = """{"instructions":"Private instructions"}"""),
                "Remove the system instructions")
        )
        for ((turns, options, expectedError) in cases) {
            events("data: {\"type\":\"response.completed\"}\n\n")
            val failure = runCatching { api.stream(model, "test-key", turns, options).toList() }.exceptionOrNull()
            assertTrue(failure is ChatFailure && failure.message.orEmpty().contains(expectedError))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun imageOnlyChatKeepsEarlierAndCurrentMediaWithoutEmptyTextParts() = runBlocking {
        events(
            "data: {\"type\":\"response.output_text.delta\",\"delta\":\"OK\"}\n\n",
            "data: {\"type\":\"response.completed\"}\n\n"
        )
        val model = ChatModel(Provider.OPENAI, "fixture", "Fixture").withModelSettings(
            ModelSettings(inputModalities = setOf(ModelModality.IMAGE))
        )
        val turns = listOf(
            ChatTurn(Role.USER, "", listOf(AttachmentInput("image/png", "b2xk"))),
            ChatTurn(Role.ASSISTANT, ""),
            ChatTurn(Role.USER, "", listOf(AttachmentInput("image/png", "bmV3")))
        )
        api.stream(model, "test-key", turns).toList()
        val messages = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("input")
        assertEquals(1, messages.length())
        val parts = messages.getJSONObject(0).getJSONArray("content")
        assertEquals(2, parts.length())
        for ((index, data) in listOf("b2xk", "bmV3").withIndex()) {
            val part = parts.getJSONObject(index)
            assertEquals("input_image", part.getString("type"))
            assertEquals("data:image/png;base64,$data", part.getString("image_url"))
            assertFalse(part.has("text"))
        }
    }

    @Test
    fun openAiStreamsTextAndSendsConversationWithStorageDisabled() = runBlocking {
        events(
            ": heartbeat\r\n\r\n",
            "event: response.output_text.delta\r\ndata: {\"delta\":\"Hello\"}\r\n\r\n",
            "data: {\"type\":\"response.output_text.delta\",\ndata: \"delta\":\" world\"}\n\n",
            "data: {\"type\":\"response.completed\"}"
        )
        val turns = prompt + ChatTurn(Role.ASSISTANT, "Previous answer") + ChatTurn(Role.USER, "Follow up")
        val reply = api.stream(ChatModel(Provider.OPENAI, "gpt-4.1-mini", "GPT"), "test-key", turns).toList()
        assertEquals(listOf("Hello", " world"), reply)
        val request = server.takeRequest()
        assertEquals("/v1/responses", request.path)
        assertEquals("Bearer test-key", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertTrue(body.getBoolean("stream"))
        assertFalse(body.getBoolean("store"))
        assertEquals("Previous answer", body.getJSONArray("input").getJSONObject(1).getString("content"))
    }

    @Test
    fun anthropicMergesAdjacentUserTurnsAndOnlyRendersText() = runBlocking {
        events(
            "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"hidden\"}}\n\n",
            "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Answer\"}}\n\n",
            "data: {\"type\":\"message_stop\"}\n\n"
        )
        val reply = api.stream(
            ChatModel(Provider.ANTHROPIC, "claude-sonnet-4-6", "Claude"),
            "test-key", prompt + ChatTurn(Role.USER, "Again")
        ).toList()
        assertEquals(listOf("Answer"), reply)
        val request = server.takeRequest()
        assertEquals("/v1/messages", request.path)
        assertEquals("test-key", request.getHeader("x-api-key"))
        assertEquals("2023-06-01", request.getHeader("anthropic-version"))
        val messages = JSONObject(request.body.readUtf8()).getJSONArray("messages")
        assertEquals(1, messages.length())
        assertEquals("Hello\n\nAgain", messages.getJSONObject(0).getString("content"))
    }

    @Test
    fun includesCompactedContextWithoutRewritingRecentTurns() = runBlocking {
        events(
            "data: {\"type\":\"response.output_text.delta\",\"delta\":\"OK\"}\n\n",
            "data: {\"type\":\"response.completed\"}\n\n"
        )
        val summary = ChatCompaction("chat", 5, "fingerprint", "Earlier preferences").asTurn()
        val recent = ChatTurn(Role.USER, "  Keep these spaces.\nAnd this line.")
        val turns = listOf(summary, recent, ChatTurn(Role.ASSISTANT, "Earlier reply"), ChatTurn(Role.USER, "Follow up"))
        assertEquals(listOf("OK"), api.stream(ChatModel(Provider.OPENAI, "gpt-4.1-mini", "GPT"), "test-key", turns).toList())

        val input = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("input")
        assertEquals(3, input.length())
        assertEquals("${summary.text}\n\n${recent.text}", input.getJSONObject(0).getString("content"))
        assertEquals("Earlier reply", input.getJSONObject(1).getString("content"))
        assertEquals("Follow up", input.getJSONObject(2).getString("content"))
    }

    @Test
    fun attachmentInputsAreSerializedForEachProviderProtocol() = runBlocking {
        val image = AttachmentInput("image/png", "aW1hZ2U=")
        val turns = prompt + ChatTurn(Role.USER, "", listOf(image))
        val models = listOf(
            ChatModel(Provider.OPENAI, "gpt-4.1-mini", "GPT"),
            ChatModel(Provider.ANTHROPIC, "claude-sonnet-4-6", "Claude"),
            ChatModel(Provider.GEMINI, "gemini-2.5-flash", "Gemini"),
            ChatModel(Provider.NANOGPT, "vision-test", "Vision")
        )
        val endpoint = server.url("/v1/")
        val api = ChatApi(endpoints = models.associate { it.provider as Provider to endpoint })
        val completions = listOf(
            """{"type":"response.output_text.delta","delta":"OK"}""" to """{"type":"response.completed"}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"OK"}}""" to """{"type":"message_stop"}""",
            """{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}""" to """{"candidates":[{"finishReason":"STOP"}]}""",
            """{"choices":[{"delta":{"content":"OK"}}]}""" to "[DONE]"
        )
        val bodies = models.zip(completions) { model, (delta, done) ->
            events("data: $delta\n\n", "data: $done\n\n")
            assertEquals(listOf("OK"), api.stream(model, "test-key", turns).toList())
            JSONObject(server.takeRequest().body.readUtf8())
        }
        val responses = bodies[0].getJSONArray("input").getJSONObject(0).getJSONArray("content")
        assertEquals("Hello", responses.getJSONObject(0).getString("text"))
        assertEquals("input_image", responses.getJSONObject(1).getString("type"))
        assertEquals("data:image/png;base64,aW1hZ2U=", responses.getJSONObject(1).getString("image_url"))
        val messages = bodies[1].getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals("image/png", messages.getJSONObject(1).getJSONObject("source").getString("media_type"))
        val gemini = bodies[2].getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals("aW1hZ2U=", gemini.getJSONObject(1).getJSONObject("inline_data").getString("data"))
        val compatible = bodies[3].getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals("data:image/png;base64,aW1hZ2U=", compatible.getJSONObject(1).getJSONObject("image_url").getString("url"))
    }

    @Test
    fun geminiSendsKeyAsHeaderAndHandlesTerminalText() = runBlocking {
        events(
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"thinking\",\"thought\":true}," +
                "{\"text\":\"Visible\"}]}}]}\n\n",
            "data: {\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\" reply\"}]}}]}\n\n"
        )
        val turns = prompt + ChatTurn(Role.ASSISTANT, "Earlier") + ChatTurn(Role.USER, "Follow up")
        assertEquals(listOf("Visible", " reply"), api.stream(
            ChatModel(Provider.GEMINI, "gemini-2.5-flash", "Gemini"), "test-key", turns
        ).toList())
        val request = server.takeRequest()
        assertEquals("/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse", request.path)
        assertEquals("test-key", request.getHeader("x-goog-api-key"))
        assertEquals("model", JSONObject(request.body.readUtf8()).getJSONArray("contents")
            .getJSONObject(1).getString("role"))
    }

    @Test
    fun missingTerminalEventPreservesPartialTextAsFailure() = runBlocking {
        events("data: {\"type\":\"response.output_text.delta\",\"delta\":\"Partial\"}\n\n")
        val collected = mutableListOf<String>()
        val result = runCatching {
            api.stream(ChatModel(Provider.OPENAI, "gpt-4.1-mini", "GPT"), "test-key", prompt)
                .toList(collected)
        }
        assertEquals(listOf("Partial"), collected)
        assertTrue(result.exceptionOrNull() is ChatFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("ended early"))
    }

    @Test
    fun collectorCanStopAnInFlightReplyAfterFirstDelta() = runBlocking {
        server.enqueue(MockResponse().setBody(
            "data: {\"type\":\"response.output_text.delta\",\"delta\":\"First\"}\n\n" +
                "data: {\"type\":\"response.completed\"}\n\n"
        ).throttleBody(70, 1, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(listOf("First"), api.stream(
            ChatModel(Provider.OPENAI, "gpt-4.1-mini", "GPT"), "test-key", prompt
        ).take(1).toList())
    }

    @Test
    fun providerQuotaErrorsDoNotExposeRawProviderMessages() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setBody("{\"error\":{\"message\":\"private-token\"}}"))
        val failure = runCatching {
            api.stream(ChatModel(Provider.OPENAI, "gpt-4.1-mini", "GPT"), "test-key", prompt).toList()
        }.exceptionOrNull()
        assertTrue(failure is ChatFailure)
        assertTrue(failure!!.message!!.contains("quota or billing"))
        assertFalse(failure.message!!.contains("private-token"))
    }

    @Test
    fun providerUploadAndContextErrorsGiveDifferentRecoveryAdvice() = runBlocking {
        val model = ChatModel(Provider.OPENAI, "gpt-4.1-mini", "GPT")
        val imagePrompt = listOf(ChatTurn(Role.USER, "Describe this", listOf(AttachmentInput("image/jpeg", "aW1hZ2U="))))
        val fixtures = listOf(
            Triple(413, "", "upload size limit"),
            Triple(415, "", "attachment type"),
            Triple(400, """{"error":{"code":"unsupported_input_modality","message":"private-token"}}""", "choose another model"),
            Triple(400, """{"error":{"code":"context_length_exceeded","message":"private-token"}}""", "context window"),
            Triple(422, """{"error":{"message":"No context left. private-token"}}""", "context window"),
            Triple(400, """{"error":{"message":"private-token"}}""", "rejected the request")
        )
        for ((status, body, advice) in fixtures) {
            server.enqueue(MockResponse().setResponseCode(status).setBody(body))
            val failure = runCatching { api.stream(model, "fixture", imagePrompt).toList() }.exceptionOrNull() as ChatFailure
            assertEquals(status, failure.statusCode)
            assertTrue(failure.message.orEmpty().contains(advice))
            assertFalse(failure.message.orEmpty().contains("private-token"))
        }
    }

    @Test
    fun deepSeekFlashAcceptsImagesAndRespectsExplicitModelSettings() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.DEEPSEEK to server.url("/v1/")))
        server.enqueue(MockResponse().setBody("""{"data":[
            {"id":"deepseek-flash","name":"DeepSeek Flash","context_window":1048576},
            {"id":"deepseek-v4-pro","name":"DeepSeek Pro","input_modalities":["text"]}
        ]}"""))
        val models = api.listModels(Provider.DEEPSEEK, "fixture").associateBy { it.id }
        val flash = models.getValue(requireNotNull(Provider.DEEPSEEK.preferredModelId))
        assertTrue(flash.supportsInput(ModelModality.IMAGE))
        assertEquals(1048576, flash.catalogInfo?.contextTokens)
        assertFalse(models.getValue("deepseek-v4-pro").supportsInput(ModelModality.IMAGE))
        assertFalse(flash.withModelSettings(ModelSettings()).supportsInput(ModelModality.IMAGE))
    }

    @Test
    fun modelListPaginatesAndUsesProviderDisplayNames() = runBlocking {
        server.enqueue(MockResponse().setBody(
            """{"data":[{"id":"claude-first","display_name":"First"}],"has_more":true,"last_id":"claude-first"}"""
        ))
        server.enqueue(MockResponse().setBody(
            """{"data":[{"id":"claude-second","display_name":"Second"}],"has_more":false}"""
        ))
        assertEquals(listOf("First", "Second"), api.listModels(Provider.ANTHROPIC, "test-key").map { it.label })
        assertEquals("/v1/models?limit=100", server.takeRequest().path)
        assertEquals("/v1/models?limit=100&after_id=claude-first", server.takeRequest().path)
    }

    @Test
    fun modelListFiltersOpenAiNonChatModels() = runBlocking {
        server.enqueue(MockResponse().setBody(
            """{"data":[{"id":"gpt-4.1-mini"},{"id":"gpt-image-1"},{"id":"o4-mini"},{"id":"text-embedding-3-small"}]}"""
        ))
        assertEquals(listOf("gpt-4.1-mini", "o4-mini"), api.listModels(Provider.OPENAI, "test-key").map { it.id })
        assertNull(server.takeRequest().getHeader("x-api-key"))
    }

    @Test
    fun compatiblePresetStreamsNamespacedModelWithBearerKeyAndNormalChatBody() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.NANOGPT to server.url("/api/v1/")))
        events(
            ": heartbeat\n\n",
            """data: {"choices":[{"delta":{"reasoning_content":"hidden","content":null},"finish_reason":null}]}""" + "\n\n",
            """data: {"choices":[{"delta":{"content":"Hello"},"finish_reason":null}]}""" + "\n\n",
            """data: {"choices":[{"delta":{"content":[{"type":"text","text":" world"}]},"finish_reason":"stop"}]}""" + "\n\n"
        )
        val turns = prompt + ChatTurn(Role.ASSISTANT, "Earlier") + ChatTurn(Role.USER, "Follow up")
        val model = ChatModel(Provider.NANOGPT, "z-ai/glm-test", "GLM")
        assertEquals(listOf("Hello", " world"), api.stream(model, "nano-test-key", turns).toList())

        val request = server.takeRequest()
        assertEquals("/api/v1/chat/completions", request.path)
        assertEquals("Bearer nano-test-key", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("z-ai/glm-test", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertFalse(body.has("store"))
        val messages = body.getJSONArray("messages")
        assertEquals("assistant", messages.getJSONObject(1).getString("role"))
        assertEquals("Earlier", messages.getJSONObject(1).getString("content"))
    }

    @Test
    fun compatibleStreamAcceptsDoneWithoutFinishReason() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.CHUTES to server.url("/v1/")))
        events(
            """data: {"choices":[{"delta":{"content":"The whole reply"},"finish_reason":null}]}""" + "\n\n",
            "data: [DONE]\n\n"
        )
        assertEquals(
            listOf("The whole reply"),
            api.stream(ChatModel(Provider.CHUTES, "namespace/model", "Model"), "chutes-test", prompt).toList()
        )
    }

    @Test
    fun compatibleStreamKeepsFinalTextWhenItReachesTokenLimit() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.ARLI to server.url("/v1/")))
        events("""data: {"choices":[{"delta":{"content":"Partial"},"finish_reason":"length"}]}""" + "\n\n")
        val collected = mutableListOf<String>()
        val failure = runCatching {
            api.stream(ChatModel(Provider.ARLI, "example", "Example"), "arli-test", prompt).toList(collected)
        }.exceptionOrNull()
        assertEquals(listOf("Partial"), collected)
        assertTrue(failure is ChatFailure)
        assertTrue(failure?.message.orEmpty().contains("output limit"))
    }

    @Test
    fun compatibleCatalogUsesDisplayNamesAndFiltersNonTextModels() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.VENICE to server.url("/api/v1/")))
        server.enqueue(MockResponse().setBody("""
            {"data":[
              {"id":"namespace/chat","name":"Chat","architecture":{"output_modalities":["text"]}},
              {"id":"namespace/vision","display_name":"Vision","architecture":{"modality":"text+image->text"}},
              {"id":"namespace/illustration","type":"image"},
              {"id":"namespace/cinema","architecture":{"output_modalities":["video"]}},
              {"id":"namespace/text-embedding","name":"Embedding"},
              {"id":"namespace/raw","name":null},
              {"id":"namespace/chat","name":"Duplicate"}
            ]}
        """.trimIndent()))
        val models = api.listModels(Provider.VENICE, "venice-test")
        assertEquals(listOf("Chat", "namespace/raw", "Vision"), models.map { it.label })
        val request = server.takeRequest()
        assertEquals("/api/v1/models?type=text", request.path)
        assertEquals("Bearer venice-test", request.getHeader("Authorization"))
    }

    @Test
    fun featherlessRequestsUncensoredModelsForTheUsersPlan() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.FEATHERLESS to server.url("/v1/")))
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"namespace/model","name":"Model"}]}"""))
        assertEquals(listOf("namespace/model"), api.listModels(Provider.FEATHERLESS, "test-key").map { it.id })
        val url = requireNotNull(server.takeRequest().requestUrl)
        assertEquals("/v1/models", url.encodedPath)
        assertEquals("uncensored", url.queryParameter("training"))
        assertEquals("true", url.queryParameter("available_on_current_plan"))
        assertEquals("100", url.queryParameter("per_page"))
    }

    @Test
    fun openRouterChecksTheKeyBeforeFetchingItsPublicCatalog() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.OPENROUTER to server.url("/api/v1/")))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid key"}}"""))
        val failure = runCatching { api.connect(Provider.OPENROUTER, "invalid-test-key") }.exceptionOrNull()
        assertTrue(failure is ChatFailure)
        assertEquals(1, server.requestCount)
        assertEquals("/api/v1/key", server.takeRequest().path)

        server.enqueue(MockResponse().setBody("""{"data":{"label":"test"}}"""))
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"vendor/model","name":"Model"}]}"""))
        assertEquals(listOf("vendor/model"), api.connect(Provider.OPENROUTER, "valid-test-key").map { it.id })
        assertEquals("Bearer valid-test-key", server.takeRequest().getHeader("Authorization"))
        assertEquals("/api/v1/models", server.takeRequest().path)
    }

    @Test
    fun cohereDiscoversNativeModelsAndStreamsViaCompatibilityApi() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.COHERE to server.url("/compatibility/v1/")))
        server.enqueue(MockResponse().setBody("""{"models":[{"name":"command-a"}],"next_page_token":"page-2"}"""))
        server.enqueue(MockResponse().setBody("""{"models":[{"name":"command-r"}]}"""))
        val models = api.listModels(Provider.COHERE, "cohere-test")
        assertEquals(listOf("command-a", "command-r"), models.map { it.id })
        assertEquals("/v1/models?endpoint=chat&page_size=100", server.takeRequest().path)
        assertEquals("/v1/models?endpoint=chat&page_size=100&page_token=page-2", server.takeRequest().path)

        events("""data: {"choices":[{"delta":{"content":"Reply"},"finish_reason":"stop"}]}""" + "\n\n")
        assertEquals(listOf("Reply"), api.stream(models.first(), "cohere-test", prompt).toList())
        val request = server.takeRequest()
        assertEquals("/compatibility/v1/chat/completions", request.path)
        assertEquals("Bearer cohere-test", request.getHeader("Authorization"))
    }

    @Test
    fun perplexityListsThirdPartyModelsAndStreamsResponses() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.PERPLEXITY to server.url("/v1/")))
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"openai/gpt-6-luna"},{"id":"vendor/embedding-model"}]}"""))
        val model = api.listModels(Provider.PERPLEXITY, "perplexity-test").single()
        assertEquals("openai/gpt-6-luna", model.id)
        assertEquals("/v1/models", server.takeRequest().path)

        events(
            """data: {"type":"response.output_text.delta","delta":"From Perplexity"}""" + "\n\n",
            """data: {"type":"response.completed"}""" + "\n\n"
        )
        assertEquals(listOf("From Perplexity"), api.stream(model, "perplexity-test", prompt).toList())
        val request = server.takeRequest()
        assertEquals("/v1/responses", request.path)
        assertEquals("Bearer perplexity-test", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals(model.id, body.getString("model"))
        assertEquals("Hello", body.getJSONArray("input").getJSONObject(0).getString("content"))
        assertFalse(body.getBoolean("store"))
    }

    @Test
    fun miniMaxFallsBackIfTheCatalogIsUnavailableButSurfacesInvalidKeys() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.MINIMAX to server.url("/v1/")))
        server.enqueue(MockResponse().setResponseCode(404))
        val models = api.connect(Provider.MINIMAX, "minimax-test")
        assertTrue(models.any { it.id == "MiniMax-M3.1-Flash" })
        assertEquals("/v1/models", server.takeRequest().path)

        server.enqueue(MockResponse().setResponseCode(401))
        val failure = runCatching { api.connect(Provider.MINIMAX, "invalid-test-key") }.exceptionOrNull()
        assertTrue(failure is ChatFailure)
        assertEquals(401, (failure as ChatFailure).statusCode)
        server.takeRequest()

        events(
            """data: {"choices":[{"delta":{"reasoning_content":"Hidden"},"finish_reason":null}]}""" + "\n\n",
            """data: {"choices":[{"delta":{"content":"Visible"},"finish_reason":"stop"}]}""" + "\n\n"
        )
        assertEquals(listOf("Visible"), api.stream(models.first(), "minimax-test", prompt).toList())
        val request = server.takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertTrue(JSONObject(request.body.readUtf8()).getBoolean("reasoning_split"))
    }

    @Test
    fun pollinationsCatalogLoadsTitlesAndKeepsTextToTextModels() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.POLLINATIONS to server.url("/v1/")))
        server.enqueue(MockResponse().setBody("""
            {"data":[
              {"id":"vendor/chat","title":"Chat","input_modalities":["text","image"],"output_modalities":["text"]},
              {"id":"vendor/transcriber","input_modalities":["audio"],"output_modalities":["text"]},
              {"id":"vendor/art","input_modalities":["text"],"output_modalities":["image"]},
              {"id":null}
            ]}
        """.trimIndent()))
        val models = api.listModels(Provider.POLLINATIONS, "pollinations-test")
        val model = models.single()
        assertEquals("vendor/chat", model.id)
        assertEquals("Chat", model.label)
        assertEquals(listOf("text", "image"), requireNotNull(model.catalogInfo).inputs)
        assertTrue(model.supportsInput(ModelModality.IMAGE))
    }

    @Test
    fun anonRouterChatCatalogRetainsReportedCapabilitiesAndFiltersMediaRoutes() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.ANONROUTER to server.url("/v1/")))
        server.enqueue(MockResponse().setBody("""
            {"data":[
              {"id":"vendor/chat","display_name":"Routing Fixture","model_type":"text",
               "context_window":65536,"max_output_tokens":4096,
               "capabilities":{"vision":true,"tools":true,"streaming":true,"web":true,"reasoning":{"supported":true}}},
              {"id":"vendor/art","model_type":"image"},
              {"id":"vendor/voice","model_type":"tts"}
            ]}
        """.trimIndent()))

        val model = api.listModels(Provider.ANONROUTER, "fixture").single()
        val catalog = requireNotNull(model.catalogInfo)

        assertEquals("Routing Fixture", model.label)
        assertEquals(listOf("text", "image"), catalog.inputs)
        assertEquals(listOf("text"), catalog.outputs)
        assertEquals(65536, catalog.contextTokens)
        assertEquals(4096, catalog.outputTokens)
        assertEquals(setOf(ModelCapability.TOOLS, ModelCapability.REASONING), catalog.capabilities)
        assertEquals(setOf(CatalogFeature.WEB_ACCESS, CatalogFeature.STREAMING), catalog.features)
        assertTrue(model.catalogDetails(reportedOnly = true).containsAll(listOf("Reasoning", "Tools", "Streaming", "Provider web access", "Outputs text")))
        assertTrue(model.supportsInput(ModelModality.IMAGE))
        assertEquals("/v1/models", server.takeRequest().path)
    }

    @Test
    fun anonRouterFillsMissingInputsByExactIdWithoutSendingSecretsOrAddingPublicModels() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.ANONROUTER to server.url("/v1/")),
            anonRouterCatalogUrl = server.url("/public/models"))
        val keyed = """{"data":[
            {"id":"vision","model_type":"text"},
            {"id":"explicit-text","input_modalities":["text"],"context_length":64000,"max_output_tokens":8000},
            {"id":"no-vision","capabilities":{"vision":false,"tools":false,"reasoning":{"supported":false}}},
            {"id":"unknown","model_type":"text"},
            {"id":"route-alias","canonical_slug":"explicit-text","input_modalities":["text"]}
        ]}"""
        server.enqueue(MockResponse().setBody(keyed))
        server.enqueue(MockResponse().setBody("""{"models":[
            {"id":"vision","primaryModality":"text","modalities":["text","image"],"features":["vision","tool-calling","reasoning"],"contextTokens":1000000,"maxOutputTokens":32768},
            {"id":"explicit-text","primaryModality":"text","modalities":["text","image"],"features":["vision"],"contextTokens":1000000,"maxOutputTokens":32768},
            {"id":"no-vision","primaryModality":"text","modalities":["text","image"],"features":["vision","tool-calling","reasoning"]},
            {"id":"public-only","primaryModality":"text","modalities":["text","image"]}
        ]}"""))
        val first = api.listModels(Provider.ANONROUTER, "fixture", ChatRequestOptions(headers = mapOf("X-Private" to "secret")))
        assertEquals(listOf("vision"), first.filter { it.supportsInput(ModelModality.IMAGE) }.map { it.id })
        assertEquals(setOf(ModelCapability.TOOLS, ModelCapability.REASONING), first.single { it.id == "vision" }.settings.capabilities)
        val vision = requireNotNull(first.single { it.id == "vision" }.catalogInfo)
        assertEquals(1000000, vision.contextTokens)
        assertEquals(32768, vision.outputTokens)
        val explicit = requireNotNull(first.single { it.id == "explicit-text" }.catalogInfo)
        assertEquals(64000, explicit.contextTokens)
        assertEquals(8000, explicit.outputTokens)
        assertNull(first.single { it.id == "route-alias" }.catalogInfo?.contextTokens)
        assertTrue(first.single { it.id == "no-vision" }.settings.capabilities.isEmpty())
        assertFalse(first.any { it.id == "public-only" })
        assertTrue(first.single { it.id == "unknown" }.catalogInfo!!.inputs.isEmpty())
        assertEquals("Bearer fixture", server.takeRequest().getHeader("Authorization"))
        val publicRequest = server.takeRequest()
        assertEquals("/public/models", publicRequest.path)
        assertNull(publicRequest.getHeader("Authorization"))
        assertNull(publicRequest.getHeader("X-Private"))
        server.enqueue(MockResponse().setBody(keyed))
        assertEquals(first, api.listModels(Provider.ANONROUTER, "fixture"))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun anonRouterStillListsAuthorizedModelsWhenSupplementIsUnavailable() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.ANONROUTER to server.url("/v1/")),
            anonRouterCatalogUrl = server.url("/public/models"))
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"unknown","model_type":"text"}]}"""))
        server.enqueue(MockResponse().setResponseCode(503))
        val model = api.listModels(Provider.ANONROUTER, "fixture").single()
        assertEquals("unknown", model.id)
        assertTrue(model.catalogInfo!!.inputs.isEmpty())
        assertFalse(model.supportsInput(ModelModality.IMAGE))
    }

    @Test
    fun claudeCatalogReadsNestedFlagsAndTokenLimits() = runBlocking {
        server.enqueue(MockResponse().setBody("""
            {"data":[{"id":"claude-fixture","display_name":"Claude Fixture","max_input_tokens":200000,"max_tokens":8192,
              "capabilities":{"image_input":{"supported":true},"pdf_input":{"supported":true},
               "thinking":{"supported":false},"structured_outputs":{"supported":true},
               "server_tools":{"supported":true,"web_search":{"supported":true},"code_execution":{"supported":false}}}}]}
        """.trimIndent()))

        val catalog = requireNotNull(api.listModels(Provider.ANTHROPIC, "fixture").single().catalogInfo)

        assertEquals(listOf("text", "image", "pdf"), catalog.inputs)
        assertEquals(200000, catalog.inputTokens)
        assertEquals(8192, catalog.outputTokens)
        assertEquals(setOf(ModelCapability.TOOLS), catalog.capabilities)
        assertEquals(setOf(CatalogFeature.WEB_ACCESS, CatalogFeature.STRUCTURED_OUTPUTS), catalog.features)
    }

    @Test
    fun fullProviderCatalogIncludesNonChatModelsAndReportedCapabilities() = runBlocking {
        val api = ChatApi(endpoints = mapOf(Provider.OPENROUTER to server.url("/v1/")))
        server.enqueue(MockResponse().setBody("""
            {"data":[
              {"id":"vendor/chat","name":"Vision Chat","context_length":32000,
               "architecture":{"input_modalities":["text","image"],"output_modalities":["text"]},
               "supported_parameters":["tools","reasoning"],"top_provider":{"max_completion_tokens":4096}},
              {"id":"vendor/embed","name":"Embed","input_modalities":["text"],"output_modalities":["embeddings"]}
            ]}
        """.trimIndent()))

        val models = api.listModels(Provider.OPENROUTER, "fixture", includeAll = true).associateBy { it.id }
        val chat = requireNotNull(models.getValue("vendor/chat").catalogInfo)
        val embed = requireNotNull(models.getValue("vendor/embed").catalogInfo)

        assertEquals("/v1/models?output_modalities=all", server.takeRequest().path)
        assertTrue(chat.chatCompatible)
        assertEquals(listOf("text", "image"), chat.inputs)
        assertEquals(32000, chat.contextTokens)
        assertEquals(4096, chat.outputTokens)
        assertEquals(setOf(ModelCapability.REASONING, ModelCapability.TOOLS), chat.capabilities)
        assertFalse(embed.chatCompatible)
        assertEquals(listOf("embeddings"), embed.outputs)
    }

    private fun events(vararg data: String) {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(data.joinToString("")))
    }
}
