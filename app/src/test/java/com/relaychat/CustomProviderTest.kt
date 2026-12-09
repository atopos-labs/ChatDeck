package com.relaychat

import com.relaychat.data.AttachmentInput
import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.GenerationPreferences
import com.relaychat.network.applyGenerationPreferences
import com.relaychat.data.ChatTurn
import com.relaychat.data.CustomProvider
import com.relaychat.data.ModelCapability
import com.relaychat.data.ModelModality
import com.relaychat.data.ModelSettings
import com.relaychat.data.Role
import com.relaychat.data.parseHeaders
import com.relaychat.data.requestFields
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import com.relaychat.network.ChatRequestOptions
import com.relaychat.network.ConnectionTestResult
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class CustomProviderTest {
    private val server = MockWebServer()
    private lateinit var api: ChatApi
    private val turns = listOf(ChatTurn(Role.USER, "Hello"))

    @Before
    fun start() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        server.useHttps(serverTls.sslSocketFactory(), false)
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        api = ChatApi(client = OkHttpClient.Builder()
            .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager)
            .callTimeout(5, TimeUnit.SECONDS)
            .build())
    }

    @After
    fun stop() {
        server.shutdown()
    }

    @Test
    fun connectionTestReadsCatalogWithoutGeneratingOrRequiringChatModels() = runBlocking {
        val profile = profile().copy(enabled = false)
        val options = ChatRequestOptions(mapOf("X-Tenant" to "demo-tenant"), """{"temperature":0.5}""")
        server.enqueue(MockResponse().setBody("""{"data":[]}"""))
        assertEquals(ConnectionTestResult.MODEL_LIST_REACHABLE, api.testConnection(profile, "profile-key", options))

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/proxy/v1/catalog/", request.path)
        assertEquals("Bearer profile-key", request.getHeader("Authorization"))
        assertEquals("demo-tenant", request.getHeader("X-Tenant"))
        assertEquals(0L, request.bodySize)
        assertEquals(1, server.requestCount)

        server.enqueue(MockResponse().setResponseCode(404))
        val failure = runCatching { api.testConnection(profile, "profile-key", options) }.exceptionOrNull()
        assertEquals(404, (failure as ChatFailure).statusCode)
    }

    @Test
    fun chatCatalogIncludesImageToTextModelsSupportedByTheTransport() = runBlocking {
        val provider = profile()
        server.enqueue(MockResponse().setBody("""
            {"data":[
              {"id":"vision-captioner","input_modalities":["image"],"output_modalities":["text"]},
              {"id":"audio-captioner","input_modalities":["audio"],"output_modalities":["text"]},
              {"id":"image-generator","input_modalities":["image"],"output_modalities":["image"]}
            ]}
        """.trimIndent()))
        val model = api.listModels(provider, "fixture").single()
        assertEquals("vision-captioner", model.id)
        assertFalse(model.supportsInput(ModelModality.TEXT))
        assertTrue(model.supportsInput(ModelModality.IMAGE))
        assertEquals(true, model.catalogInfo?.chatCompatible)
        assertEquals("/proxy/v1/catalog/", server.takeRequest().path)

        chatCompletion()
        val mediaTurn = ChatTurn(Role.USER, "", listOf(AttachmentInput("image/png", "AA==")))
        assertEquals(listOf("Reply"), api.stream(model, "fixture", listOf(mediaTurn)).toList())
        val message = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages").getJSONObject(0)
        val content = message.getJSONArray("content")
        assertEquals(1, content.length())
        assertEquals("data:image/png;base64,AA==", content.getJSONObject(0).getJSONObject("image_url").getString("url"))
    }

    @Test
    fun discoveredModelsKeepTheirProfileAndItsRequestOptions() = runBlocking {
        val first = profile()
        val second = profile().copy(
            name = "custom_00000000-0000-0000-0000-000000000002", baseUrl = serverUrl("/secondary"),
            requiresKey = false, chatPath = "other-chat"
        ).validated()
        val firstOptions = ChatRequestOptions(mapOf("X-Workspace" to "one"), """{"temperature":0.5,"top_p":0.8}""")
        val secondOptions = ChatRequestOptions(mapOf("X-Workspace" to "two"), """{"temperature":0.9}""")
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"namespace/chat","name":"Gateway Chat"}]}"""))
        val model = api.listModels(first, "first-key", firstOptions).single()
        assertEquals(first, model.provider)
        assertEquals("Gateway Chat", model.label)
        server.takeRequest()

        chatCompletion()
        val settings = ModelSettings(
            inputModalities = setOf(ModelModality.TEXT, ModelModality.IMAGE),
            contextTokens = 8192, maxOutputTokens = 512, requestBody = """{"temperature":0.2}"""
        )
        assertEquals(listOf("Reply"), api.stream(model.copy(settings = settings), "first-key", turns, firstOptions).toList())
        val firstRequest = server.takeRequest()
        assertEquals("/gateway/send", firstRequest.path)
        assertEquals("one", firstRequest.getHeader("X-Workspace"))
        assertEquals("Bearer first-key", firstRequest.getHeader("Authorization"))
        val firstBody = JSONObject(firstRequest.body.readUtf8())
        assertEquals("namespace/chat", firstBody.getString("model"))
        assertEquals("Hello", firstBody.getJSONArray("messages").getJSONObject(0).getString("content"))
        assertEquals(0.2, firstBody.getDouble("temperature"), 0.001)
        assertEquals(0.8, firstBody.getDouble("top_p"), 0.001)
        assertEquals(512, firstBody.getInt("max_tokens"))

        chatCompletion()
        assertEquals(listOf("Reply"), api.stream(model.copy(provider = second), null, turns, secondOptions).toList())
        val secondRequest = server.takeRequest()
        assertEquals("/secondary/other-chat", secondRequest.path)
        assertEquals("two", secondRequest.getHeader("X-Workspace"))
        assertNull(secondRequest.getHeader("Authorization"))
        val secondBody = JSONObject(secondRequest.body.readUtf8())
        assertEquals(0.9, secondBody.getDouble("temperature"), 0.001)
        assertFalse(secondBody.has("max_tokens"))
    }

    @Test
    fun geminiChatUsesCustomPathAndProtocolRatherThanBuiltInIdentity() = runBlocking {
        val profile = profile().copy(protocol = ChatProtocol.GEMINI, chatPath = "generate/{model}:stream").validated()
        val model = ChatModel(profile, "deployment-1", "Gemini", ModelSettings(maxOutputTokens = 80))
        server.enqueue(MockResponse().setBody(
            """data: {"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"Reply"}]}}]}""" + "\n\n"
        ))
        val options = ChatRequestOptions(body = """{"generationConfig":{"temperature":0.25}}""")
        assertEquals(
            listOf("Reply"),
            api.stream(model, "gemini-test", turns + ChatTurn(Role.ASSISTANT, "Earlier"), options).toList()
        )
        val request = server.takeRequest()
        assertEquals("/proxy/v1/generate/deployment-1:stream?alt=sse", request.path)
        assertEquals("gemini-test", request.getHeader("x-goog-api-key"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("model", body.getJSONArray("contents").getJSONObject(1).getString("role"))
        assertEquals(80, body.getJSONObject("generationConfig").getInt("maxOutputTokens"))
        assertEquals(0.25, body.getJSONObject("generationConfig").getDouble("temperature"), 0.001)
    }

    @Test
    fun redirectsNeverForwardCredentialsFromCatalogOrChat() = runBlocking {
        val profile = profile()
        val options = ChatRequestOptions(mapOf("X-Credential" to "private-header"))
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", serverUrl("/redirected")))
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", serverUrl("/redirected")))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[]}"""))
        val catalogFailure = runCatching { api.testConnection(profile, "secret", options) }.exceptionOrNull()
        val streamFailure = runCatching {
            api.stream(ChatModel(profile, "chat", "Chat"), "secret", turns, options).toList()
        }.exceptionOrNull()
        assertEquals(307, (catalogFailure as ChatFailure).statusCode)
        assertEquals(307, (streamFailure as ChatFailure).statusCode)
        assertEquals(2, server.requestCount)
        assertEquals("/proxy/v1/catalog/", server.takeRequest().path)
        assertEquals("/gateway/send", server.takeRequest().path)
    }

    @Test
    fun settingsRoundTripPreservesModalitiesLimitsAndOverrides() {
        val profile = profile()
        val settings = ModelSettings(
            inputModalities = setOf(ModelModality.TEXT, ModelModality.IMAGE, ModelModality.FILE),
            outputModalities = setOf(ModelModality.TEXT, ModelModality.AUDIO),
            capabilities = setOf(ModelCapability.REASONING), contextTokens = 8192, maxOutputTokens = 1024,
            requestBody = """{"reasoning_effort":"low"}"""
        )
        assertEquals(profile, CustomProvider.fromJson(profile.toJson()))
        val restored = ModelSettings.fromJson(settings.toJson())
        assertEquals(settings, restored)
        assertTrue(ChatModel(profile, "id", "Label", restored).supportsInput(ModelModality.IMAGE))
        assertFalse(ChatModel(profile, "id", "Label", restored).supportsInput(ModelModality.VIDEO))
        assertThrows(IllegalArgumentException::class.java) { settings.copy(contextTokens = 100).validated() }
    }

    @Test
    fun settingsRejectUnsafeUrlsAndAppOwnedRequestFields() {
        val profile = profile()
        for (url in listOf("http://example.com", "https://user@example.com", "https://example.com/?secret=1")) {
            assertThrows(IllegalArgumentException::class.java) { profile.copy(baseUrl = url).validated() }
        }
        for (path in listOf("../catalog", "//example.com/catalog", "models?secret=1", "%2e%2e/catalog")) {
            assertThrows(IllegalArgumentException::class.java) { profile.copy(modelsPath = path).validated() }
        }
        assertThrows(IllegalArgumentException::class.java) { parseHeaders("Authorization: token", requiresKey = true) }
        assertThrows(IllegalArgumentException::class.java) { parseHeaders("Host: elsewhere", requiresKey = false) }
        assertThrows(IllegalArgumentException::class.java) { parseHeaders("X-Test: one\nx-test: two", requiresKey = true) }
        assertEquals(mapOf("Authorization" to "Token independent"), parseHeaders("Authorization: Token independent", false))
        assertThrows(IllegalArgumentException::class.java) { requestFields("""{"stream":false}""") }
        assertThrows(IllegalArgumentException::class.java) { requestFields("""{"generationConfig":{"maxOutputTokens":10}}""") }
    }

    @Test
    fun messagesProviderUsesOneSamplingControl() {
        val model = ChatModel(profile().copy(protocol = ChatProtocol.MESSAGES), "claude-sonnet-4-5", "Claude")
        val body = JSONObject().put("top_p", 0.5)
        body.applyGenerationPreferences(model, GenerationPreferences(temperature = 0.6, topP = 0.9))
        assertEquals(0.6, body.getDouble("temperature"), 0.0)
        assertFalse(body.has("top_p"))
        body.applyGenerationPreferences(model, GenerationPreferences(topP = 0.8))
        assertEquals(0.8, body.getDouble("top_p"), 0.0)
        assertFalse(body.has("temperature"))
    }

    private fun profile() = CustomProvider(
        "custom_00000000-0000-0000-0000-000000000001", "Gateway", serverUrl("/proxy/v1"),
        ChatProtocol.CHAT_COMPLETIONS, "catalog/", "/gateway/send"
    ).validated()

    private fun serverUrl(path: String) = server.url(path).newBuilder().host("127.0.0.1").build().toString()

    private fun chatCompletion() {
        server.enqueue(MockResponse().setBody(
            """data: {"choices":[{"delta":{"content":"Reply"},"finish_reason":"stop"}]}""" + "\n\n"
        ))
    }
}
