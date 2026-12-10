package com.relaychat

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.CustomProvider
import com.relaychat.data.ModelCatalogInfo
import com.relaychat.data.ModelModality
import com.relaychat.data.ModelSettings
import com.relaychat.data.Provider
import com.relaychat.data.withModelSettings
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import com.relaychat.network.ChatRequestOptions
import com.relaychat.network.ImageAspect
import com.relaychat.network.ImageInput
import com.relaychat.network.ImageQuality
import com.relaychat.network.StudioRequest
import com.relaychat.network.imageRequestBody
import com.relaychat.network.toStudioModel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.Base64

class ImageGenerationTest {
    private val bytes = "example image bytes".encodeToByteArray()
    private val encoded = Base64.getEncoder().encodeToString(bytes)
    private val prompt = StudioRequest("Draw a tiny house", ImageAspect.PORTRAIT, ImageQuality.HIGH, emptyList())

    @Test
    fun customStudioModelsFollowCurrentOverridesBeforeProviderReports() {
        val provider = CustomProvider("custom_11111111-1111-4111-8111-111111111111", "Fixture",
            "https://example.org/v1/", ChatProtocol.CHAT_COMPLETIONS, "models", "chat/completions")
        val cached = ChatModel(provider, "editor", "Editor", catalogInfo = ModelCatalogInfo(
            true, listOf("text", "image"), listOf("text", "image"), emptySet(), null, null, null
        ))
        assertTrue(cached.withModelSettings(null).toStudioModel()!!.edits)
        assertNull(cached.withModelSettings(ModelSettings()).toStudioModel())
        val imageOnlyOutput = ModelSettings(outputModalities = setOf(ModelModality.IMAGE))
        val noReferences = cached.withModelSettings(imageOnlyOutput).toStudioModel()!!
        assertFalse(noReferences.edits)
        val buffer = Buffer()
        imageRequestBody(noReferences, prompt, "").writeTo(buffer)
        val modalities = JSONObject(buffer.readUtf8()).getJSONArray("modalities")
        assertEquals(1, modalities.length())
        assertEquals("image", modalities.getString(0))
        assertTrue(cached.withModelSettings(null).toStudioModel()!!.edits)
    }

    @Test
    fun customStudioHonorsReportedInputsAndOutputs() {
        val provider = CustomProvider("custom_11111111-1111-4111-8111-111111111111", "Fixture",
            "https://example.org/v1/", ChatProtocol.CHAT_COMPLETIONS, "models", "chat/completions")
        val report = ModelCatalogInfo(false, listOf("image"), listOf("image"), emptySet(), null, null, null)
        val model = ChatModel(provider, "editor", "Editor", catalogInfo = report)
        assertNull(model.withModelSettings(null).toStudioModel())
        assertTrue(model.withModelSettings(imageSettings("")).toStudioModel()!!.edits)

        val otherInput = model.copy(catalogInfo = report.copy(inputs = listOf("coordinates")))
        assertNull(otherInput.withModelSettings(null).toStudioModel())

        val noInputReport = model.copy(catalogInfo = report.copy(inputs = emptyList())).withModelSettings(null)
        assertTrue(noInputReport.toStudioModel()!!.canGenerate)
        assertFalse(noInputReport.toStudioModel()!!.edits)
        val textInput = model.copy(catalogInfo = report.copy(inputs = listOf("text")))
        val cases = listOf(
            textInput.withModelSettings(null) to """["image"]""",
            textInput.copy(catalogInfo = report.copy(inputs = listOf("text"), outputs = listOf("image", "text")))
                .withModelSettings(null) to """["image","text"]"""
        )
        for ((candidate, expected) in cases) {
            val body = Buffer()
            imageRequestBody(candidate.toStudioModel()!!, prompt, "").writeTo(body)
            assertEquals(expected, JSONObject(body.readUtf8()).getJSONArray("modalities").toString())
        }
    }

    @Test
    fun billableImagePostIsNotReplayedAfterServiceUnavailable() = runBlocking {
        MockWebServer().use { server ->
            val api = ChatApi(endpoints = mapOf(Provider.OPENAI to server.url("/v1/")))
            val target = ChatModel(Provider.OPENAI, "gpt-image-fixture", "Image").toStudioModel()!!
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            server.enqueue(base64Reply())
            val failure = runCatching { api.generateImage(target, "fixture", prompt, null) }.exceptionOrNull()
            assertEquals(1, server.requestCount)
            assertEquals(503, (failure as ChatFailure).statusCode)
        }
    }

    @Test
    fun presetsAndRouterCatalogUseManualImageOverrides() = runBlocking {
        MockWebServer().use { server ->
            val api = ChatApi(endpoints = mapOf(
                Provider.OPENROUTER to server.url("/api/v1/"), Provider.OPENAI to server.url("/v1/")
            ))
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"fixture/editor","name":"Editor","supported_parameters":["input_references"]}]}"""))
            val cached = api.routerImageModels("key", null).single()
            assertTrue(cached.edits)
            val imageOnlyOutput = ModelSettings(outputModalities = setOf(ModelModality.IMAGE))
            val routerWithoutEdits = cached.copy(model = cached.model.withModelSettings(imageOnlyOutput))
            assertFalse(routerWithoutEdits.edits)
            assertTrue(routerWithoutEdits.canGenerate)
            assertFalse(cached.copy(model = cached.model.withModelSettings(ModelSettings())).canGenerate)

            val preset = ChatModel(Provider.OPENAI, "gpt-image-2.6-flare", "Flare")
            assertTrue(preset.toStudioModel()!!.edits)
            assertFalse(preset.withModelSettings(imageOnlyOutput).toStudioModel()!!.edits)
            assertNull(preset.withModelSettings(ModelSettings()).toStudioModel())

            val edit = prompt.copy(references = listOf(ImageInput("image/png", bytes)))
            server.enqueue(base64Reply())
            val failure = runCatching { api.generateImage(routerWithoutEdits, "key", edit, null) }.exceptionOrNull()
            assertTrue(failure is ChatFailure && failure.message.orEmpty().contains("reference images"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun openAiUsesTheImageEndpointsForGenerationAndReferenceEditing() = runBlocking {
        MockWebServer().use { server ->
            val api = ChatApi(endpoints = mapOf(Provider.OPENAI to server.url("/v1/")))
            val model = ChatModel(Provider.OPENAI, "gpt-image-2.6-flare", "Flare").withModelSettings(
                imageSettings("""{"background":"transparent","prompt":"override","size":"auto","quality":"low","n":2}""")
            ).toStudioModel()!!
            val options = ChatRequestOptions(body = """{"background":"opaque","moderation":"low"}""")
            server.enqueue(base64Reply())
            assertArrayEquals(bytes, api.generateImage(model, "test-key", prompt, options))
            val generation = server.takeRequest()
            assertEquals("/v1/images/generations", generation.path)
            assertEquals("Bearer test-key", generation.getHeader("Authorization"))
            val body = JSONObject(generation.body.readUtf8())
            assertEquals("transparent", body.getString("background"))
            assertEquals("low", body.getString("moderation"))
            assertEquals(model.model.id, body.getString("model"))
            assertEquals(prompt.prompt, body.getString("prompt"))
            assertEquals(1, body.getInt("n"))
            assertFalse(body.getBoolean("stream"))
            assertEquals("1024x1536", body.getString("size"))
            assertEquals("high", body.getString("quality"))

            server.enqueue(base64Reply())
            val edit = prompt.copy(references = listOf(ImageInput("image/png", bytes)))
            assertArrayEquals(bytes, api.generateImage(model, "test-key", edit, options))
            val request = server.takeRequest()
            assertEquals("/v1/images/edits", request.path)
            assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
            val multipart = request.body.readUtf8()
            assertTrue(multipart.contains("name=\"image\"; filename=\"reference-1.png\""))
            val scalarParts = Regex("Content-Disposition: form-data; name=\"([^\"]+)\"\r\n(?:[^\r\n]+\r\n)*\r\n([^\r\n]*)")
                .findAll(multipart).map { it.groupValues[1] to it.groupValues[2] }.toList()
            assertEquals(
                setOf("background" to "transparent", "moderation" to "low", "prompt" to prompt.prompt,
                    "model" to model.model.id, "quality" to "high", "size" to "1024x1536", "n" to "1"),
                scalarParts.toSet()
            )
            assertEquals(7, scalarParts.size)
        }
    }

    @Test
    fun geminiSendsInlineReferencesAndReadsTheFinalImageStep() = runBlocking {
        MockWebServer().use { server ->
            val api = ChatApi(endpoints = mapOf(Provider.GEMINI to server.url("/v1beta/")))
            val model = ChatModel(Provider.GEMINI, "gemini-nano-banana-2.1", "Nano Banana").withModelSettings(
                imageSettings("""{"temperature":0.25,"response_format":{"type":"text","aspect_ratio":"1:1"}}""")
            ).toStudioModel()!!
            server.enqueue(MockResponse().setBody("""{"steps":[{"type":"model_output","content":[{"type":"image","mime_type":"image/png","data":"$encoded"}]}]}"""))
            val edit = prompt.copy(references = listOf(ImageInput("image/jpeg", bytes)))
            assertArrayEquals(bytes, api.generateImage(model, "test-key", edit, ChatRequestOptions(body = """{"temperature":0.5}""")))
            val request = server.takeRequest()
            assertEquals("/v1beta/interactions", request.path)
            assertEquals("test-key", request.getHeader("x-goog-api-key"))
            assertEquals("2026-05-20", request.getHeader("Api-Revision"))
            val body = JSONObject(request.body.readUtf8())
            assertEquals(0.25, body.getDouble("temperature"), 0.0)
            assertFalse(body.getBoolean("store"))
            assertEquals("image", body.getJSONObject("response_format").getString("type"))
            assertEquals("2:3", body.getJSONObject("response_format").getString("aspect_ratio"))
            assertEquals(encoded, body.getJSONArray("input").getJSONObject(1).getString("data"))
        }
    }

    @Test
    fun openRouterUsesAdvertisedImageCapabilitiesAndReportsFailures() = runBlocking {
        MockWebServer().use { server ->
            val api = ChatApi(endpoints = mapOf(Provider.OPENROUTER to server.url("/api/v1/")))
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"fixture/editor","name":"Editor","supported_parameters":["input_references","aspect_ratio"]},{"id":"fixture/basic","name":"Basic","supported_parameters":[]}]}"""))
            val models = api.routerImageModels("key", null)
            assertEquals("/api/v1/images/models", server.takeRequest().path)
            assertTrue(models[0].edits)
            assertFalse(models[1].edits)
            server.enqueue(base64Reply())
            val edit = prompt.copy(references = listOf(ImageInput("image/png", bytes)))
            val target = models.first().let {
                it.copy(model = it.model.withModelSettings(imageSettings("""{"aspect_ratio":"1:1","seed":42,"n":2}""")))
            }
            assertArrayEquals(bytes, api.generateImage(target, "key", edit, ChatRequestOptions(body = """{"seed":12}""")))
            val request = server.takeRequest()
            assertEquals("/api/v1/images", request.path)
            assertEquals(0, request.sequenceNumber)
            val body = JSONObject(request.body.readUtf8())
            assertEquals(42, body.getInt("seed"))
            assertEquals("2:3", body.getString("aspect_ratio"))
            assertFalse(body.has("n"))
            assertEquals("data:image/png;base64,$encoded", body.getJSONArray("input_references").getJSONObject(0)
                .getJSONObject("image_url").getString("url"))

            server.enqueue(MockResponse().setResponseCode(429))
            val failure = runCatching { api.generateImage(models.last(), "key", prompt, null) }.exceptionOrNull() as ChatFailure
            assertEquals(429, failure.statusCode)
        }
    }

    @Test
    fun customChatSendsOneChoiceWithStudioAspectAndModalities() = runBlocking {
        MockWebServer().use { server ->
            val certificate = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
            val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
            val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
            server.protocolNegotiationEnabled = false
            server.useHttps(serverTls.sslSocketFactory(), false)
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val api = ChatApi(client = OkHttpClient.Builder()
                .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build())
            val baseUrl = server.url("/v1/").newBuilder().host("127.0.0.1").build().toString()
            val provider = CustomProvider("custom_11111111-1111-4111-8111-111111111111", "Fixture",
                baseUrl, ChatProtocol.CHAT_COMPLETIONS, "models", "chat/completions").validated()
            val model = ChatModel(provider, "editor", "Editor").withModelSettings(
                imageSettings("""{"image_config":{"aspect_ratio":"1:1","image_size":"2K"},"modalities":["text"],"n":3}""")
            ).toStudioModel()!!
            val options = ChatRequestOptions(body = """{"image_config":{"image_size":"1K","extra":true},"seed":42,"n":2}""")
            server.enqueue(MockResponse().setBody(
                """{"choices":[{"message":{"images":[{"image_url":{"url":"data:image/png;base64,$encoded"}}]}}]}"""
            ))
            assertArrayEquals(bytes, api.generateImage(model, "key", prompt, options))
            val request = server.takeRequest()
            assertEquals("/v1/chat/completions", request.path)
            val body = JSONObject(request.body.readUtf8())
            val config = body.getJSONObject("image_config")
            assertEquals("2K", config.getString("image_size"))
            assertEquals("2:3", config.getString("aspect_ratio"))
            assertFalse(config.has("extra"))
            assertEquals(42, body.getInt("seed"))
            assertFalse(body.has("n"))
            assertEquals(1, body.getJSONArray("modalities").length())
            assertEquals("image", body.getJSONArray("modalities").getString(0))
        }
    }

    private fun imageSettings(body: String) = ModelSettings(
        inputModalities = setOf(ModelModality.TEXT, ModelModality.IMAGE),
        outputModalities = setOf(ModelModality.IMAGE),
        requestBody = body
    ).validated()

    private fun base64Reply() = MockResponse().setBody("""{"data":[{"b64_json":"$encoded"}]}""")
}
