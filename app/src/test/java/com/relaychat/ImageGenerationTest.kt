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
import com.relaychat.network.ImageAspect
import com.relaychat.network.ImageInput
import com.relaychat.network.ImageQuality
import com.relaychat.network.ImageRoute
import com.relaychat.network.StudioModel
import com.relaychat.network.StudioRequest
import com.relaychat.network.imageRequestBody
import com.relaychat.network.toStudioModel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
            val model = StudioModel(ChatModel(Provider.OPENAI, "gpt-image-2.6-flare", "Flare"), ImageRoute.OPENAI)
            server.enqueue(base64Reply())
            assertArrayEquals(bytes, api.generateImage(model, "test-key", prompt, null))
            val generation = server.takeRequest()
            assertEquals("/v1/images/generations", generation.path)
            assertEquals("Bearer test-key", generation.getHeader("Authorization"))
            val body = JSONObject(generation.body.readUtf8())
            assertEquals("1024x1536", body.getString("size"))
            assertEquals("high", body.getString("quality"))

            server.enqueue(base64Reply())
            val edit = prompt.copy(references = listOf(ImageInput("image/png", bytes)))
            assertArrayEquals(bytes, api.generateImage(model, "test-key", edit, null))
            val request = server.takeRequest()
            assertEquals("/v1/images/edits", request.path)
            assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
            assertTrue(request.body.readUtf8().contains("name=\"image\"; filename=\"reference-1.png\""))
        }
    }

    @Test
    fun geminiSendsInlineReferencesAndReadsTheFinalImageStep() = runBlocking {
        MockWebServer().use { server ->
            val api = ChatApi(endpoints = mapOf(Provider.GEMINI to server.url("/v1beta/")))
            val model = StudioModel(ChatModel(Provider.GEMINI, "gemini-nano-banana-2.1", "Nano Banana"), ImageRoute.GEMINI)
            server.enqueue(MockResponse().setBody("""{"steps":[{"type":"model_output","content":[{"type":"image","mime_type":"image/png","data":"$encoded"}]}]}"""))
            val edit = prompt.copy(references = listOf(ImageInput("image/jpeg", bytes)))
            assertArrayEquals(bytes, api.generateImage(model, "test-key", edit, null))
            val request = server.takeRequest()
            assertEquals("/v1beta/interactions", request.path)
            assertEquals("test-key", request.getHeader("x-goog-api-key"))
            assertEquals("2026-05-20", request.getHeader("Api-Revision"))
            val body = JSONObject(request.body.readUtf8())
            assertFalse(body.getBoolean("store"))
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
            assertArrayEquals(bytes, api.generateImage(models.first(), "key", edit, null))
            val request = server.takeRequest()
            assertEquals("/api/v1/images", request.path)
            assertEquals(0, request.sequenceNumber)
            val body = JSONObject(request.body.readUtf8())
            assertEquals("data:image/png;base64,$encoded", body.getJSONArray("input_references").getJSONObject(0)
                .getJSONObject("image_url").getString("url"))

            server.enqueue(MockResponse().setResponseCode(429))
            val failure = runCatching { api.generateImage(models.last(), "key", prompt, null) }.exceptionOrNull() as ChatFailure
            assertEquals(429, failure.statusCode)
        }
    }

    private fun base64Reply() = MockResponse().setBody("""{"data":[{"b64_json":"$encoded"}]}""")
}
