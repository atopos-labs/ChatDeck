package com.relaychat

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.ChatTurn
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.ModelSettings
import com.relaychat.data.Provider
import com.relaychat.data.ReasoningEffort
import com.relaychat.data.Role
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import com.relaychat.network.ChatRequestOptions
import com.relaychat.network.ServerEvent
import com.relaychat.network.readCompleteReply
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantGenerationTest {
    private val turns = listOf(ChatTurn(Role.USER, "Hello"))

    @Test
    fun overridesRoundTripAndPreserveExplicitOffAndEmptyPrompt() {
        val assistant = GenerationPreferences(
            "Assistant prompt", 0.5, 0.9, 768, ReasoningEffort.HIGH, streaming = true, webSearch = true
        )
        val override = GenerationPreferences(systemPrompt = "", temperature = 0.0, streaming = false, webSearch = false)
        val decoded = GenerationPreferences.decode(override.encode())
        assertEquals(override, decoded)
        assertEquals(assistant.copy(systemPrompt = "", temperature = 0.0, streaming = false, webSearch = false), decoded.over(assistant))
        assertEquals(GenerationPreferences(), GenerationPreferences.decode(null))
        assertNull(GenerationPreferences().encode())
    }

    @Test
    fun nonStreamingRepliesUseEachProtocolAndPreserveProviderRequestOptions() = runBlocking {
        MockWebServer().use { server ->
            val models = listOf(
                ChatModel(Provider.OPENAI, "gpt-4.1-mini", "GPT", ModelSettings(maxOutputTokens = 512)),
                ChatModel(Provider.ANTHROPIC, "claude-sonnet-4-6", "Claude"),
                ChatModel(Provider.GEMINI, "gemini-2.5-flash", "Gemini"),
                ChatModel(Provider.OPENROUTER, "example/test", "Compatible")
            )
            val replies = listOf(
                """{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"Answer"}]}]}""",
                """{"stop_reason":"end_turn","content":[{"type":"text","text":"Answer"}]}""",
                """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"Answer"}]}}]}""",
                """{"choices":[{"finish_reason":"stop","message":{"content":"Answer"}}]}"""
            )
            val api = ChatApi(endpoints = models.associate { it.provider as Provider to server.url("/v1/") })
            val options = ChatRequestOptions(headers = mapOf("X-Tenant" to "one"), body = """{"temperature":0.65}""")
                .withGeneration(GenerationPreferences("Keep it short", 0.3, 0.75, 256, streaming = false))
            val requests = models.zip(replies).map { (model, reply) ->
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(reply))
                assertEquals(listOf("Answer"), api.stream(model, "key", turns, options).toList())
                server.takeRequest().also { request ->
                    assertEquals("application/json", request.getHeader("Accept"))
                    assertEquals("one", request.getHeader("X-Tenant"))
                }
            }
            val (responses, messages, gemini, compatible) = requests.map { JSONObject(it.body.readUtf8()) }
            assertFalse(responses.getBoolean("stream"))
            assertEquals("Keep it short", responses.getString("instructions"))
            assertEquals(256, responses.getInt("max_output_tokens"))
            assertEquals(0.3, responses.getDouble("temperature"), 0.0)
            assertEquals(0.75, responses.getDouble("top_p"), 0.0)

            assertFalse(messages.getBoolean("stream"))
            assertEquals("Keep it short", messages.getString("system"))
            assertEquals(256, messages.getInt("max_tokens"))
            assertEquals(0.3, messages.getDouble("temperature"), 0.0)
            assertFalse(messages.has("top_p"))

            assertEquals("/v1/models/gemini-2.5-flash:generateContent", requests[2].path)
            assertEquals("Keep it short", gemini.getJSONObject("systemInstruction").getJSONArray("parts")
                .getJSONObject(0).getString("text"))
            with(gemini.getJSONObject("generationConfig")) {
                assertEquals(256, getInt("maxOutputTokens"))
                assertEquals(0.3, getDouble("temperature"), 0.0)
                assertEquals(0.75, getDouble("topP"), 0.0)
            }

            assertFalse(compatible.getBoolean("stream"))
            assertEquals(256, compatible.getInt("max_tokens"))
            assertEquals("system", compatible.getJSONArray("messages").getJSONObject(0).getString("role"))
            assertEquals("Keep it short", compatible.getJSONArray("messages").getJSONObject(0).getString("content"))
        }
    }

    @Test
    fun reasoningEffortUsesProtocolFieldsAndKeepsSiblingOptions() = runBlocking {
        MockWebServer().use { server ->
            val models = listOf(
                ChatModel(Provider.OPENAI, "o4-mini", "GPT"),
                ChatModel(Provider.ANTHROPIC, "claude-sonnet-4-6", "Claude"),
                ChatModel(Provider.GEMINI, "gemini-2.5-flash", "Gemini"),
                ChatModel(Provider.OPENROUTER, "test", "Router"),
                ChatModel(Provider.GROQ, "openai/gpt-oss-20b", "OSS")
            )
            val api = ChatApi(endpoints = models.associate { it.provider as Provider to server.url("/v1/") })
            val events = listOf(
                """{"type":"response.output_text.delta","delta":"OK"}""" to """{"type":"response.completed"}""",
                """{"type":"content_block_delta","delta":{"type":"text_delta","text":"OK"}}""" to """{"type":"message_stop"}""",
                """{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}""" to """{"candidates":[{"finishReason":"STOP"}]}""",
                """{"choices":[{"delta":{"content":"OK"}}]}""" to "[DONE]",
                """{"choices":[{"delta":{"content":"OK"}}]}""" to "[DONE]"
            )
            val bodies = models.zip(events).map { (model, event) ->
                server.enqueue(MockResponse().setBody("data: ${event.first}\n\ndata: ${event.second}\n\n"))
                val options = ChatRequestOptions(body = if (model.provider == Provider.OPENAI) """{"reasoning":{"summary":"auto"}}""" else "")
                    .withGeneration(GenerationPreferences(reasoningEffort = ReasoningEffort.MEDIUM, temperature = 0.4))
                assertEquals(listOf("OK"), api.stream(model, "key", turns, options).toList())
                JSONObject(server.takeRequest().body.readUtf8())
            }
            assertEquals("medium", bodies[0].getJSONObject("reasoning").getString("effort"))
            assertEquals("auto", bodies[0].getJSONObject("reasoning").getString("summary"))
            assertFalse(bodies[0].has("temperature"))
            assertEquals("adaptive", bodies[1].getJSONObject("thinking").getString("type"))
            assertEquals("medium", bodies[1].getJSONObject("output_config").getString("effort"))
            assertFalse(bodies[1].has("temperature"))
            assertEquals(4096, bodies[2].getJSONObject("generationConfig").getJSONObject("thinkingConfig").getInt("thinkingBudget"))
            assertEquals("medium", bodies[3].getJSONObject("reasoning").getString("effort"))
            assertEquals("medium", bodies[4].getString("reasoning_effort"))
        }
    }

    @Test
    fun nonStreamingMaxTokensPreservesPartialReplyAndReportsFailure() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},"output":[{"type":"message","content":[{"type":"output_text","text":"Partial"}]}]}"""
            ))
            val api = ChatApi(endpoints = mapOf(Provider.OPENAI to server.url("/v1/")))
            val text = mutableListOf<String>()
            val failure = runCatching {
                api.stream(ChatModel(Provider.OPENAI, "gpt-4.1-mini", "GPT"), "key", turns,
                    ChatRequestOptions().withGeneration(GenerationPreferences(streaming = false))).toList(text)
            }.exceptionOrNull()
            assertEquals(listOf("Partial"), text)
            assertTrue(failure is ChatFailure && failure.message.orEmpty().contains("output limit"))
        }
    }

    @Test
    fun completeResponsesRetainItemAndPartIdentityForMetadata() {
        val reply = JSONObject("""{
            "status":"completed",
            "output":[
                {"id":"think-1","type":"reasoning","summary":[{"text":"Plan"}]},
                {"id":"answer-1","type":"message","content":[{"type":"output_text","text":"Answer"}]}
            ]
        }""")
        val events = mutableListOf<ServerEvent>()
        readCompleteReply(ChatProtocol.RESPONSES, reply, events::add)
        assertEquals(listOf("response.output_item.done", "response.output_text.delta", "response.output_item.done", "response.completed"),
            events.map { it.name })
        val delta = JSONObject(events[1].data)
        assertEquals("answer-1", delta.getString("item_id"))
        assertEquals(0, delta.getInt("content_index"))
        assertEquals("Plan", JSONObject(events[0].data).getJSONObject("item").getJSONArray("summary")
            .getJSONObject(0).getString("text"))
    }
}
