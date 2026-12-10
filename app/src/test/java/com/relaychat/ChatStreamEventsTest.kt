package com.relaychat

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatTurn
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.Provider
import com.relaychat.data.ReplyMetadata
import com.relaychat.data.ReplyUsage
import com.relaychat.data.RequestFailure
import com.relaychat.data.Role
import com.relaychat.data.decodeReplyMetadata
import com.relaychat.data.encode
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import com.relaychat.network.ChatRequestOptions
import com.relaychat.network.ChatStreamEvent
import com.relaychat.network.supportsNativeWebSearch
import com.relaychat.ui.inlineReplyCitations
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ChatStreamEventsTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ChatApi
    private val turns = listOf(ChatTurn(Role.USER, "What changed?"))
    private val openAi = ChatModel(Provider.OPENAI, "gpt-4.1-mini", "GPT")

    @Before
    fun start() {
        server = MockWebServer().apply { start() }
        api = ChatApi(endpoints = listOf(Provider.OPENAI, Provider.ANTHROPIC, Provider.GEMINI, Provider.NANOGPT)
            .associateWith { server.url("/v1/") })
    }

    @After
    fun stop() {
        server.shutdown()
    }

    @Test
    fun readsSseByteOrderMarkAndAllLineEndings() = runBlocking {
        for (newline in listOf("\n", "\r", "\r\n")) {
            val data = """{"choices":[{"delta":{"content":"Answer"},"finish_reason":"stop"}]}"""
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("\uFEFFdata: $data$newline${newline}data: [DONE]$newline$newline"))
            val model = ChatModel(Provider.NANOGPT, "fixture", "Fixture")
            assertEquals(listOf("Answer"), api.stream(model, "key", turns).toList())
        }
    }

    @Test
    fun reportsProviderContextErrorsFromTheReplyStream() = runBlocking {
        events("""{"error":{"code":null,"type":"context_window_exceeded","message":"private-token"}}""")
        val failure = runCatching { api.stream(openAi, "fixture", turns).toList() }.exceptionOrNull() as ChatFailure
        assertTrue(failure.message.orEmpty().contains("context window"))
        assertFalse(failure.message.orEmpty().contains("private-token"))
    }

    @Test
    fun responsesSearchStreamsReasoningToolLifecycleAndClickableCitations() = runBlocking {
        events(
            """{"type":"response.reasoning_summary_text.delta","item_id":"r1","summary_index":0,"delta":"Looking up the date."}""",
            """{"type":"response.web_search_call.in_progress","item_id":"ws_1"}""",
            """{"type":"response.web_search_call.searching","item_id":"ws_1"}""",
            """{"type":"response.web_search_call.completed","item_id":"ws_1"}""",
            """{"type":"response.output_text.delta","item_id":"m1","content_index":0,"delta":"😀 Today."}""",
            """{"type":"response.completed","response":{"usage":{"input_tokens":22,"output_tokens":7,"total_tokens":29,"output_tokens_details":{"reasoning_tokens":2}},"output":[
                {"type":"reasoning","id":"r1","encrypted_content":"opaque","summary":[{"type":"summary_text","text":"Looking up the date."}]},
                {"type":"web_search_call","id":"ws_1","status":"completed","action":{"type":"search","query":"announcement date","sources":[{"url":"https://other.example/page"}]}},
                {"type":"message","id":"m1","content":[{"type":"output_text","text":"😀 Today.","annotations":[{"type":"url_citation","end_index":8,"url":"https://example.org/item","title":"Announcement"},{"type":"url_citation","end_index":8,"url":"javascript:alert(1)"}]}]}
            ]}}"""
        )
        val options = ChatRequestOptions(body = """{"include":["reasoning.encrypted_content"]}""")
        val result = api.streamEvents(openAi, "test", turns, options, webSearch = true).toList()
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("web_search", body.getJSONArray("tools").getJSONObject(0).getString("type"))
        assertEquals("web_search", body.getJSONObject("tool_choice").getString("type"))
        assertEquals("web_search_call.action.sources", body.getJSONArray("include").getString(1))
        assertFalse(body.getBoolean("store"))
        assertEquals(listOf("Looking up the date."), result.filterIsInstance<ChatStreamEvent.ReasoningDelta>().map { it.text })
        assertEquals(listOf("😀 Today."), result.filterIsInstance<ChatStreamEvent.TextDelta>().map { it.text })
        assertEquals(ReplyUsage(22, 7, 29, 2), result.filterIsInstance<ChatStreamEvent.Usage>().single().usage)
        val tools = result.filterIsInstance<ChatStreamEvent.Tool>().map { it.tool }
        assertEquals(listOf("in_progress", "searching", "completed", "completed"), tools.map { it.status })
        assertEquals("announcement date", tools.last().input)
        assertTrue(requireNotNull(tools.last().elapsedMillis) >= 0)
        val sources = result.filterIsInstance<ChatStreamEvent.Source>().map { it.source }
        assertEquals(listOf("https://other.example/page", "https://example.org/item"), sources.map { it.url })
        assertEquals(9, sources.last().answerEnd)
        assertEquals("😀 Today. [2](<https://example.org/item>)", inlineReplyCitations("😀 Today.", sources))
        val metadata = ReplyMetadata("Looking up the date.", ReplyUsage(22, 7, 29, 2), listOf(tools.last()), sources, 200, 50,
            providerLabel = "Fixture provider", modelLabel = "Fixture model")
        assertEquals(metadata, decodeReplyMetadata(metadata.encode()))
        assertEquals(ReplyMetadata(), decodeReplyMetadata(null))
    }

    @Test
    fun compatibleStreamRetainsTrailingUsageAndPartialReplyOnOutputLimit() = runBlocking {
        events(
            """{"choices":[{"delta":{"reasoning_content":"Checking details"}}]}""",
            """{"choices":[{"delta":{"content":"Partial answer"},"finish_reason":"length"}]}""",
            """{"choices":[],"usage":{"prompt_tokens":9,"completion_tokens":0,"total_tokens":9}}""",
            "[DONE]"
        )
        val result = mutableListOf<ChatStreamEvent>()
        val failure = runCatching {
            api.streamEvents(ChatModel(Provider.NANOGPT, "text", "Text"), "test", turns).toList(result)
        }.exceptionOrNull()
        assertTrue(failure is ChatFailure)
        assertTrue(failure?.message.orEmpty().contains("output limit"))
        assertEquals(RequestFailure.OUTPUT_LIMIT, failure?.let { RequestFailure.from(it) })
        assertEquals(listOf(ChatStreamEvent.ReasoningDelta("Checking details"), ChatStreamEvent.TextDelta("Partial answer"),
            ChatStreamEvent.Usage(ReplyUsage(9, 0, 9))), result)
    }

    @Test
    fun messagesPreservesActualServerToolResultAndUsageFields() = runBlocking {
        events(
            """{"type":"message_start","message":{"usage":{"input_tokens":15,"cache_read_input_tokens":4}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Checking sources"}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"opaque"}}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"server_tool_use","id":"tool-1","name":"web_search","input":{}}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"query\":\"dates\"}"}}""",
            """{"type":"content_block_start","index":2,"content_block":{"type":"web_search_tool_result","tool_use_id":"tool-1","content":[{"type":"web_search_result","url":"https://example.org/","title":"Source"}]}}""",
            """{"type":"content_block_delta","index":3,"delta":{"type":"text_delta","text":"Here is the date."}}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":9}}""",
            """{"type":"message_stop"}"""
        )
        val result = api.streamEvents(ChatModel(Provider.ANTHROPIC, "claude-test", "Claude"), "test", turns).toList()
        assertEquals(listOf(ChatStreamEvent.ReasoningDelta("Checking sources")), result.filterIsInstance<ChatStreamEvent.ReasoningDelta>())
        val tool = result.filterIsInstance<ChatStreamEvent.Tool>().last().tool
        assertEquals("tool-1", tool.id)
        assertEquals("""{"query":"dates"}""", tool.input)
        assertTrue(tool.result.orEmpty().contains("https://example.org/"))
        assertEquals(listOf(ReplyUsage(inputTokens = 19, cachedTokens = 4), ReplyUsage(outputTokens = 9)),
            result.filterIsInstance<ChatStreamEvent.Usage>().map { it.usage })
    }

    @Test
    fun messagesPreservesPartialTextButReportsRefusalsAndToolRequestsInBothResponseModes() = runBlocking {
        val model = ChatModel(Provider.ANTHROPIC, "claude-test", "Claude")
        for ((reason, expectedError) in listOf("refusal" to "filtered", "tool_use" to "requested a tool")) {
            for (streaming in listOf(true, false)) {
                if (streaming) {
                    events(
                        """{"type":"content_block_delta","delta":{"type":"text_delta","text":"Partial answer"}}""",
                        """{"type":"message_delta","delta":{"stop_reason":"$reason"},"usage":{"output_tokens":9}}""",
                        """{"type":"message_stop"}"""
                    )
                } else {
                    server.enqueue(MockResponse().setBody(
                        """{"content":[{"type":"text","text":"Partial answer"}],"stop_reason":"$reason","usage":{"output_tokens":9}}"""
                    ))
                }
                val options = ChatRequestOptions(generation = GenerationPreferences(streaming = streaming))
                val result = mutableListOf<ChatStreamEvent>()
                val failure = runCatching {
                    api.streamEvents(model, "fixture", turns, options).toList(result)
                }.exceptionOrNull()
                assertTrue(failure is ChatFailure && failure.message.orEmpty().contains(expectedError))
                assertEquals(listOf(ChatStreamEvent.TextDelta("Partial answer"),
                    ChatStreamEvent.Usage(ReplyUsage(outputTokens = 9))), result)
            }
        }
    }

    @Test
    fun geminiReturnsThoughtSummaryAndUsageWithoutThoughtSignatures() = runBlocking {
        events(
            """{"candidates":[{"content":{"parts":[{"thought":true,"text":"Looking for context","thoughtSignature":"opaque"},{"text":"Reply"}]}}]}""",
            """{"candidates":[{"finishReason":"STOP"}]}""",
            """{"usageMetadata":{"promptTokenCount":8,"candidatesTokenCount":3,"thoughtsTokenCount":7,"totalTokenCount":18}}"""
        )
        val model = ChatModel(Provider.GEMINI, "gemini-3.5-flash-lite", "Gemini")
        assertEquals(listOf(ChatStreamEvent.ReasoningDelta("Looking for context"), ChatStreamEvent.TextDelta("Reply"),
            ChatStreamEvent.Usage(ReplyUsage(8, 3, 18, 7))), api.streamEvents(model, "test", turns).toList())
        assertFalse(JSONObject(server.takeRequest().body.readUtf8()).has("tools"))
    }

    @Test
    fun webSearchRejectsUnsupportedModelsBeforeSending() = runBlocking {
        val unsupported = openAi.copy(id = "gpt-4.1-nano")
        assertTrue(openAi.supportsNativeWebSearch())
        assertFalse(unsupported.supportsNativeWebSearch())
        assertFalse(ChatModel(Provider.NANOGPT, openAi.id, "GPT via NanoGPT").supportsNativeWebSearch())
        assertTrue(runCatching { api.streamEvents(unsupported, "test", turns, webSearch = true).toList() }
            .exceptionOrNull() is ChatFailure)
        assertEquals(0, server.requestCount)
    }

    private fun events(vararg payloads: String) {
        val body = payloads.joinToString("") { payload ->
            val data = if (payload == "[DONE]") payload else JSONObject(payload).toString()
            "data: $data\n\n"
        }
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body))
    }
}
