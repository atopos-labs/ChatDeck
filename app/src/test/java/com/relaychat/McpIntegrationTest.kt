package com.relaychat

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatTurn
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.McpServer
import com.relaychat.data.McpTransport
import com.relaychat.data.Provider
import com.relaychat.data.Role
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import com.relaychat.network.ChatRequestOptions
import com.relaychat.network.ChatStreamEvent
import com.relaychat.network.McpClient
import com.relaychat.network.reply
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit.SECONDS

class McpIntegrationTest {
    private val model = ChatModel(Provider.GROQ, "fixture-model", "Fixture")
    private val turns = listOf(ChatTurn(Role.USER, "What’s the forecast?"))
    private val alias = "mcp_0_forecast"
    private val toolList = """{"tools":[{"name":"forecast","description":"Read weather",
        "inputSchema":{"type":"object","properties":{"city":{"type":"string"}}}}]}"""
    private val initialized = """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}}}"""

    // The fixture substitutes a local HTTP socket after the production endpoint checks.
    private val mcp = McpClient(OkHttpClient.Builder().addInterceptor { chain ->
        val local = chain.request().url.newBuilder().scheme("http").build()
        chain.proceed(chain.request().newBuilder().url(local).build())
    }.build())

    @Test
    fun streamedCallRequiresApprovalAndReturnsItsResultAndTotalUsage() = runBlocking {
        MockWebServer().use { tools ->
            MockWebServer().use { models ->
                setup(tools, sseList = true, session = true)
                models.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                    """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call1","type":"function","function":{"name":"$alias","arguments":"{\"ci"}}]}}]}""" + "\n\n" +
                        """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"ty\":\"Pune\"}"}}]},"finish_reason":"tool_calls"}]}""" + "\n\n" +
                        """data: {"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":6}}""" + "\n\n" +
                        "data: [DONE]\n\n"
                ))
                tools.enqueue(rpc(3, """{"structuredContent":{"degrees":23}}"""))
                tools.enqueue(MockResponse().setResponseCode(204))
                models.enqueue(MockResponse().setBody(
                    """data: {"choices":[{"delta":{"content":"23 degrees"},"finish_reason":"stop"}],"usage":{"prompt_tokens":20,"completion_tokens":3}}""" +
                        "\n\ndata: [DONE]\n\n"
                ))
                val waiting = CompletableDeferred<Unit>()
                val decision = CompletableDeferred<Boolean>()
                val reply = async {
                    mcp.reply(listOf(server(tools)), api(models), model, "model-secret", turns, ChatRequestOptions()) {
                        assertEquals("Pune", JSONObject(it.arguments).getString("city"))
                        assertEquals("forecast", it.tool)
                        assertFalse(it.destination.contains("private"))
                        waiting.complete(Unit)
                        decision.await()
                    }.toList()
                }
                withTimeout(5_000) { waiting.await() }
                assertEquals(3, tools.requestCount)
                assertEquals(1, models.requestCount)
                decision.complete(true)
                val events = withTimeout(5_000) { reply.await() }

                assertEquals("23 degrees", events.filterIsInstance<ChatStreamEvent.TextDelta>().single().text)
                assertEquals(listOf("awaiting approval", "running", "completed"),
                    events.filterIsInstance<ChatStreamEvent.Tool>().map { it.tool.status })
                assertEquals(32L, events.filterIsInstance<ChatStreamEvent.Usage>().last().usage.inputTokens)
                assertEquals(9L, events.filterIsInstance<ChatStreamEvent.Usage>().last().usage.outputTokens)
                assertEquals("initialize", tools.nextRequest().json().getString("method"))
                assertEquals("notifications/initialized", tools.nextRequest().json().getString("method"))
                val list = tools.nextRequest()
                assertEquals("2025-06-18", list.getHeader("MCP-Protocol-Version"))
                assertEquals("fixture-session", list.getHeader("Mcp-Session-Id"))
                val invocation = tools.nextRequest()
                assertEquals("Bearer mcp-private", invocation.getHeader("Authorization"))
                assertEquals("forecast", invocation.json().getJSONObject("params").getString("name"))
                assertEquals("DELETE", tools.nextRequest().method)
                val first = models.nextRequest()
                assertEquals("Bearer model-secret", first.getHeader("Authorization"))
                assertFalse(first.json().toString().contains("mcp-private"))
                val messages = models.nextRequest().json().getJSONArray("messages")
                val assistant = messages.getJSONObject(messages.length() - 2)
                val result = messages.getJSONObject(messages.length() - 1)
                assertEquals("call1", assistant.getJSONArray("tool_calls").getJSONObject(0).getString("id"))
                assertEquals("call1", result.getString("tool_call_id"))
                assertEquals("""{"degrees":23}""", result.getString("content"))
                assertTrue(events.filterIsInstance<ChatStreamEvent.Tool>().all { it.tool.input == null && it.tool.result == null })
            }
        }
    }

    @Test
    fun denialCompletesNonStreamedChatWithoutSendingToolArguments() = runBlocking {
        MockWebServer().use { tools ->
            MockWebServer().use { models ->
                setup(tools)
                models.enqueue(completion("""{"tool_calls":[{"id":"call1","type":"function",
                    "function":{"name":"$alias","arguments":"{\"city\":\"Pune\"}"}}]}""", "tool_calls"))
                models.enqueue(completion("""{"content":"I couldn’t verify it."}""", "stop"))
                val options = ChatRequestOptions(generation = GenerationPreferences(streaming = false))
                val events = mcp.reply(listOf(server(tools)), api(models), model, "model-secret", turns, options) { false }.toList()
                assertEquals(3, tools.requestCount)
                assertEquals("declined", events.filterIsInstance<ChatStreamEvent.Tool>().last().tool.status)
                assertEquals("I couldn’t verify it.", events.filterIsInstance<ChatStreamEvent.TextDelta>().single().text)
                assertFalse(models.nextRequest().json().getBoolean("stream"))
                val messages = models.nextRequest().json().getJSONArray("messages")
                assertTrue(messages.getJSONObject(messages.length() - 1).getString("content").contains("declined"))
            }
        }
    }

    @Test
    fun cancellationWhileWaitingDoesNotSendAToolCall() = runBlocking {
        MockWebServer().use { tools ->
            MockWebServer().use { models ->
                setup(tools)
                models.enqueue(completion("""{"tool_calls":[{"id":"call1","type":"function",
                    "function":{"name":"$alias","arguments":"{}"}}]}""", "tool_calls"))
                val waiting = CompletableDeferred<Unit>()
                val options = ChatRequestOptions(generation = GenerationPreferences(streaming = false))
                val reply = async {
                    mcp.reply(listOf(server(tools)), api(models), model, "model-secret", turns, options) {
                        waiting.complete(Unit)
                        CompletableDeferred<Boolean>().await()
                    }.toList()
                }
                withTimeout(5_000) { waiting.await() }
                reply.cancelAndJoin()
                assertEquals(3, tools.requestCount)
                assertEquals(1, models.requestCount)
            }
        }
    }

    @Test
    fun legacySseResolvesSameOriginPostEndpoint() = runBlocking {
        MockWebServer().use { tools ->
            val stream = "event: endpoint\ndata: /messages?session_id=123\n\n" +
                "event: message\ndata: ${rpcText(1, initialized)}\n\n" +
                "event: message\ndata: ${rpcText(2, toolList)}\n\n"
            tools.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(stream))
            repeat(3) { tools.enqueue(MockResponse().setResponseCode(202)) }
            mcp.connection(server(tools, McpTransport.SSE)).use {
                assertEquals("forecast", it.tools().single().name)
            }
            assertEquals("GET", tools.nextRequest().method)
            repeat(3) {
                val request = tools.nextRequest()
                assertEquals("/messages?session_id=123", request.path)
                assertEquals("Bearer mcp-private", request.getHeader("Authorization"))
            }
        }
    }

    @Test
    fun redirectsAndForeignSseEndpointsAreRejected() = runBlocking {
        MockWebServer().use { first ->
            MockWebServer().use { other ->
                val foreign = other.url("/untrusted").newBuilder().scheme("https").build()
                first.enqueue(MockResponse().setResponseCode(307).setHeader("Location", foreign))
                first.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("event: endpoint\ndata: $foreign\n\n"))
                for (transport in McpTransport.entries) {
                    val failure = runCatching { mcp.connection(server(first, transport)).use { it.tools() } }.exceptionOrNull()
                    assertTrue(failure is ChatFailure)
                }
                assertEquals(2, first.requestCount)
                assertEquals(0, other.requestCount)
            }
        }
    }

    @Test
    fun toolCallWithLostResponseIsNeverReplayed() = runBlocking {
        MockWebServer().use { tools ->
            setup(tools)
            tools.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            mcp.connection(server(tools)).use {
                val failure = runCatching { it.invoke(it.tools().single(), JSONObject()) }.exceptionOrNull()
                assertTrue(failure is ChatFailure)
            }
            assertEquals(4, tools.requestCount)
        }
    }

    private fun setup(server: MockWebServer, sseList: Boolean = false, session: Boolean = false) {
        server.enqueue(rpc(1, initialized).apply { if (session) setHeader("Mcp-Session-Id", "fixture-session") })
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(if (sseList) MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\ndata: ${rpcText(2, toolList)}\n\n"
        ) else rpc(2, toolList))
    }

    private fun server(fixture: MockWebServer, transport: McpTransport = McpTransport.HTTP) =
        McpServer("fixture", "Weather fixture", fixture.url("/mcp?private=redacted").newBuilder().scheme("https").build().toString(),
            transport, "mcp-private", true)

    private fun api(server: MockWebServer) = ChatApi(endpoints = mapOf(Provider.GROQ to server.url("/v1/")))
    private fun completion(message: String, finish: String) =
        MockResponse().setBody("""{"choices":[{"message":$message,"finish_reason":"$finish"}]}""")

    private fun rpc(id: Int, result: String) = MockResponse().setHeader("Content-Type", "application/json")
        .setBody(rpcText(id, result))

    private fun rpcText(id: Int, result: String) =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", JSONObject(result)).toString()

    private fun MockWebServer.nextRequest(): RecordedRequest = takeRequest(3, SECONDS).also { assertNotNull(it) }!!
    private fun RecordedRequest.json() = JSONObject(body.readUtf8())
}
