package com.relaychat

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatTurn
import com.relaychat.data.Provider
import com.relaychat.data.Role
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import com.relaychat.network.ChatStreamEvent
import com.relaychat.network.retryBeforeReply
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ReplyRecoveryTest {
    private val model = ChatModel(Provider.OPENROUTER, "example", "Example")
    private val prompt = listOf(ChatTurn(Role.USER, "Fixture prompt"))
    private val answer = "data: {\"choices\":[{\"delta\":{\"content\":\"Answer\"}}]}\n\ndata: [DONE]\n\n"

    @Test
    fun retriesTemporaryFailureBeforeTextAndEmitsOneReply() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0"))
            server.enqueue(sse(answer))

            val result = collect(server)

            assertEquals(2, server.requestCount)
            assertEquals(1, result.retries)
            assertEquals("Answer", result.text)
            assertNull(result.failure)
        }
    }

    @Test
    fun keepsPartialTextWhenTheStreamFails() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(sse(answer.substringBefore("data: [DONE]")))
            server.enqueue(sse(answer))

            val result = collect(server)

            assertEquals(1, server.requestCount)
            assertEquals(0, result.retries)
            assertEquals("Answer", result.text)
            assertNotNull(result.failure)
        }
    }

    @Test
    fun allowsOnlyOneRetryAndSkipsAuthorizationFailuresAndLongProviderWaits() = runBlocking {
        for ((code, retryAfter, attempts) in listOf(Triple(503, "0", 2), Triple(401, "0", 1), Triple(429, "120", 1))) {
            MockWebServer().use { server ->
                repeat(attempts) { server.enqueue(MockResponse().setResponseCode(code).addHeader("Retry-After", retryAfter)) }
                server.enqueue(sse(answer))

                val result = collect(server)

                assertEquals(attempts, server.requestCount)
                assertEquals(attempts - 1, result.retries)
                assertEquals(code, (result.failure as ChatFailure).statusCode)
            }
        }
    }

    private suspend fun collect(server: MockWebServer): Result {
        val api = ChatApi(endpoints = mapOf(Provider.OPENROUTER to server.url("/v1/")))
        var retries = 0
        var failure: Throwable? = null
        val text = StringBuilder()
        api.streamEvents(model, "fixture", prompt).retryBeforeReply { retries++ }
            .catch { failure = it }
            .collect { if (it is ChatStreamEvent.TextDelta) text.append(it.text) }
        return Result(text.toString(), retries, failure)
    }

    private fun sse(body: String) = MockResponse().addHeader("Content-Type", "text/event-stream").setBody(body)

    private data class Result(val text: String, val retries: Int, val failure: Throwable?)
}
