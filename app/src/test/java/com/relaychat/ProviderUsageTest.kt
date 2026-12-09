package com.relaychat

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatTurn
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.Provider
import com.relaychat.data.ReplyMetadata
import com.relaychat.data.ReplyUsage
import com.relaychat.data.Role
import com.relaychat.data.decodeReplyMetadata
import com.relaychat.data.encode
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatRequestOptions
import com.relaychat.network.ChatStreamEvent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderUsageTest {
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
            assertEquals(listOf("Reply"), events.filterIsInstance<ChatStreamEvent.TextDelta>().map { it.text })
            events.filterIsInstance<ChatStreamEvent.Usage>().fold<ChatStreamEvent.Usage, ReplyUsage?>(null) { current, event ->
                current?.updatedWith(event.usage) ?: event.usage
            }
        }
}
