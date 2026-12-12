package com.relaychat

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatTurn
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.Provider
import com.relaychat.data.ReplyMetadata
import com.relaychat.data.ReplyUsage
import com.relaychat.data.RequestActivity
import com.relaychat.data.RequestSource
import com.relaychat.data.RequestStatus
import com.relaychat.data.Role
import com.relaychat.data.decodeReplyMetadata
import com.relaychat.data.encode
import com.relaychat.data.estimateSpend
import com.relaychat.data.withTokenUsage
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatRequestOptions
import com.relaychat.network.ChatStreamEvent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class ProviderUsageTest {
    @Test
    fun anonRouterRequestsAndReadsTerminalUsageAfterFinishReason() = runBlocking {
        val usage = replyUsage(Provider.ANONROUTER, true,
            """{"choices":[{"delta":{"content":"Reply"},"finish_reason":"stop"}],"usage":null}""",
            """{"choices":[],"usage":{"prompt_tokens":80,"completion_tokens":5,"total_tokens":85,"cost":0.0000375}}""",
            "[DONE]")
        assertEquals(ReplyUsage(80, 5, 85, reportedCostUsd = BigDecimal("0.0000375")), usage)
        val metadata = ReplyMetadata(usage = usage)
        assertEquals(metadata, decodeReplyMetadata(metadata.encode()))
        val entry = RequestActivity(provider = "ANONROUTER", model = "anonrouter/cheap", source = RequestSource.CHAT,
            status = RequestStatus.SUCCESS, elapsedMs = 1).withTokenUsage(usage, Provider.ANONROUTER.protocol)
        assertEquals(BigDecimal("0.0000375"), estimateSpend(listOf(entry), emptyMap()).amount)
    }

    @Test
    fun compatibleStreamsRequestUsageAndKeepCacheHits() = runBlocking {
        for (provider in listOf(Provider.DEEPSEEK, Provider.QWEN)) {
            val usage = replyUsage(provider, true,
                """{"choices":[{"delta":{"content":"Reply"},"finish_reason":"stop"}]}""",
                """{"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":4,"prompt_cache_hit_tokens":5}}""",
                "[DONE]")
            assertEquals(ReplyUsage(12, 4, cachedTokens = 5), usage)
        }
    }

    @Test
    fun acceptsRouterChargesIncludingZeroAndRejectsUntrustedOrMalformedCosts() = runBlocking {
        suspend fun complete(provider: Provider, cost: String) = replyUsage(provider, false,
            """{"choices":[{"message":{"content":"Reply"},"finish_reason":"stop"}],
                "usage":{"prompt_tokens":6,"completion_tokens":2,"cost":$cost,
                "prompt_tokens_details":{"cached_tokens":3,"cache_write_tokens":2}}}""")
        assertEquals(ReplyUsage(6, 2, cachedTokens = 3, cacheWriteTokens = 2, reportedCostUsd = BigDecimal.ZERO),
            complete(Provider.ANONROUTER, "0"))
        assertEquals(BigDecimal("0.0012"), complete(Provider.OPENROUTER, "\"0.0012\"")?.reportedCostUsd)
        assertNull(complete(Provider.GROQ, "12")?.reportedCostUsd)
        assertNull(complete(Provider.ANONROUTER, "-5")?.reportedCostUsd)
        assertNull(complete(Provider.ANONROUTER, "\"1e999999\"")?.reportedCostUsd)
    }

    @Test
    fun readsNestedGroqUsageForStreamedAndCompleteReplies() = runBlocking {
        val nested = "\"x_groq\":{\"usage\":{\"prompt_tokens\":8,\"completion_tokens\":3,\"total_tokens\":11}}"
        val streamed = replyUsage(Provider.GROQ, true,
            """{"choices":[{"delta":{"content":"Reply"}}]}""",
            """{"choices":[{"delta":{},"finish_reason":"stop"}],"usage":null,$nested}""", "[DONE]")
        val complete = replyUsage(Provider.GROQ, false,
            """{"choices":[{"message":{"content":"Reply"},"finish_reason":"stop"}],"usage":{"prompt_tokens":9,"total_tokens":12},$nested}""")

        assertEquals(ReplyUsage(8, 3, 11), streamed)
        assertEquals(ReplyUsage(9, 3, 12), complete)
    }

    @Test
    fun normalizesAnthropicCacheUsageAcrossCumulativeEventsAndCompleteReplies() = runBlocking {
        val breakdown = """"cache_creation_input_tokens":10,"cache_read_input_tokens":4,"cache_creation":{"ephemeral_5m_input_tokens":7,"ephemeral_1h_input_tokens":3}"""
        val streamed = replyUsage(Provider.ANTHROPIC, true,
            """{"type":"message_start","message":{"usage":{"input_tokens":15,$breakdown,"output_tokens":1}}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"Reply"}}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"input_tokens":17,"output_tokens":9}}""",
            """{"type":"message_stop"}""")
        val complete = replyUsage(Provider.ANTHROPIC, false,
            """{"content":[{"type":"text","text":"Reply"}],"stop_reason":"end_turn",
                "usage":{"input_tokens":17,$breakdown,"output_tokens":9}}""")
        val expected = ReplyUsage(31, 9, cachedTokens = 4, cacheWriteTokens = 10, cacheWriteOneHourTokens = 3)
        val metadata = ReplyMetadata(usage = streamed)

        assertEquals(expected, streamed)
        assertEquals(expected, complete)
        assertEquals(metadata, decodeReplyMetadata(metadata.encode()))
        assertEquals(ReplyUsage(17, 9, cachedTokens = 4),
            decodeReplyMetadata("""{"usage":{"input":17,"output":9,"cached":4}}""").usage)
    }

    private suspend fun replyUsage(provider: Provider, streaming: Boolean, vararg payloads: String): ReplyUsage? =
        MockWebServer().use { server ->
            val api = ChatApi(endpoints = mapOf(provider to server.url("/v1/")))
            server.enqueue(MockResponse()
                .setHeader("Content-Type", if (streaming) "text/event-stream" else "application/json")
                .setBody(if (streaming) payloads.joinToString("") { "data: $it\n\n" } else payloads.single()))
            val options = ChatRequestOptions().withGeneration(GenerationPreferences(streaming = streaming))
            val events = api.streamEvents(ChatModel(provider, "model", "Model"), "test", listOf(ChatTurn(Role.USER, "Hello")), options)
                .toList()
            val body = JSONObject(server.takeRequest().body.readUtf8())
            if (streaming && provider in listOf(Provider.ANONROUTER, Provider.QWEN, Provider.DEEPSEEK)) {
                assertTrue(body.getJSONObject("stream_options").getBoolean("include_usage"))
            } else assertNull(body.opt("stream_options"))
            assertEquals(listOf("Reply"), events.filterIsInstance<ChatStreamEvent.TextDelta>().map { it.text })
            events.filterIsInstance<ChatStreamEvent.Usage>().fold<ChatStreamEvent.Usage, ReplyUsage?>(null) { current, event ->
                current?.updatedWith(event.usage) ?: event.usage
            }
        }
}
