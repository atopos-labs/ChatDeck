package com.relaychat

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import com.relaychat.data.ChatModel
import com.relaychat.data.ChatTurn
import com.relaychat.data.Provider
import com.relaychat.data.Role
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import com.relaychat.network.ChatStreamEvent
import com.relaychat.network.retryPrompt
import com.relaychat.network.httpRetryDelay
import com.relaychat.network.MAX_PROMPT_RETRIES
import com.relaychat.data.ReplyTool
import com.relaychat.data.ReplyUsage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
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
    fun restartsInterruptedTextWithoutAppendingItTwice() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(sse(answer.substringBefore("data: [DONE]").replace("Answer", "Answ")))
            server.enqueue(sse(answer))

            val result = collect(server)

            assertEquals(2, server.requestCount)
            assertEquals(1, result.retries)
            assertEquals("Answer", result.text)
            assertNull(result.failure)
            assertEquals(server.takeRequest().body.readUtf8(), server.takeRequest().body.readUtf8())
        }
    }

    @Test
    fun stopsAtTheRetryBudgetAndSkipsAuthorizationFailuresAndLongProviderWaits() = runBlocking {
        for ((code, retryAfter, attempts) in listOf(Triple(503, "0", 4), Triple(401, "0", 1), Triple(429, "120", 1))) {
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

    @Test
    fun savedRetryLimitControlsHowManyRequestsReachTheProvider() = runBlocking {
        assertEquals(MAX_PROMPT_RETRIES, emptyPreferences().retryLimit())
        assertEquals(MAX_PROMPT_RETRIES, preferencesOf(promptRetryKey to 50).retryLimit())
        assertEquals(0, preferencesOf(promptRetryKey to -1).retryLimit())
        for (limit in 0..2) {
            MockWebServer().use { server ->
                repeat(limit + 1) { server.enqueue(MockResponse().setResponseCode(503)) }
                server.enqueue(sse(answer))

                val result = collect(server, preferencesOf(promptRetryKey to limit).retryLimit())

                assertEquals(limit + 1, server.requestCount)
                assertEquals(limit, result.retries)
                assertEquals(503, (result.failure as ChatFailure).statusCode)
            }
        }
    }

    @Test
    fun recoversAfterMultipleTemporaryFailures() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(522))
            server.enqueue(MockResponse().setResponseCode(429))
            server.enqueue(sse(answer))
            val result = collect(server)
            assertEquals("Answer", result.text)
            assertEquals(2, result.retries)
            assertNull(result.failure)
        }
    }

    @Test
    fun transientStreamingProviderErrorRestartsTheSamePrompt() = runBlocking {
        MockWebServer().use { server ->
            val partial = answer.substringBefore("data: [DONE]").replace("Answer", "Partial")
            server.enqueue(sse(partial + """data: {"error":{"type":"overloaded_error"}}""" + "\n\n"))
            server.enqueue(sse(answer))
            val result = collect(server)
            assertNull(result.failure)
            assertEquals(1, result.retries)
            assertEquals("Answer", result.text)
        }
    }

    @Test
    fun partialReplyStaysAvailableWhileTheReplacementStartsOrFails() {
        val first = ReplyProgress().apply {
            startedAt = 5L
            consume(ChatStreamEvent.TextDelta("Original partial answer"), 10)
        }
        val replacement = first.nextAttempt()
        assertEquals(5L, replacement.startedAt)
        assertEquals(true, replacement.waitingForReplacementText)
        replacement.consume(ChatStreamEvent.ReasoningDelta("Thinking again"), 20)
        assertEquals(first, replacement.longerPartial())
        replacement.consume(ChatStreamEvent.TextDelta("New"), 25)
        assertEquals(false, replacement.waitingForReplacementText)
        assertEquals(first, replacement.longerPartial())
        // A complete replacement owns its own text even when it is shorter.
        assertEquals("New", replacement.content.toString())
        replacement.consume(ChatStreamEvent.TextDelta(" answer has progressed past the old one"), 30)
        assertEquals(replacement, replacement.longerPartial())
    }

    @Test
    fun aSecondDisconnectDuringPartialRecoveryStops() = runBlocking {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(sse(answer.substringBefore("data: [DONE]"))) }
            server.enqueue(sse(answer))
            val result = collect(server)
            assertEquals(2, server.requestCount)
            assertEquals(1, result.retries)
            assertNotNull(result.failure)
        }
    }

    @Test
    fun cancellationDuringBackoffDoesNotSendAgain() = runBlocking {
        var attempts = 0
        val backingOff = CompletableDeferred<Unit>()
        val job = launch {
            flow<ChatStreamEvent> {
                attempts++
                throw ChatFailure("Temporary", retryDelayMs = 30_000)
            }.retryPrompt { backingOff.complete(Unit) }.collect()
        }
        backingOff.await()
        job.cancelAndJoin()
        assertEquals(1, attempts)
    }

    @Test
    fun toolActionsPreventReplays() = runBlocking {
        var attempts = 0
        val failure = runCatching {
            flow {
                attempts++
                emit(ChatStreamEvent.Tool(ReplyTool("id", "Search")))
                throw ChatFailure("Temporary", retryDelayMs = 0)
            }.retryPrompt { error("Unexpected replay") }.toList()
        }.exceptionOrNull()
        assertEquals("Temporary", failure?.message)
        assertEquals(1, attempts)
    }

    @Test
    fun earlyProviderUsageIsCountedOncePerAttempt() = runBlocking {
        var attempts = 0
        val events = flow {
            attempts++
            emit(ChatStreamEvent.Usage(ReplyUsage(inputTokens = 7)))
            if (attempts == 1) throw ChatFailure("Disconnected", retryDelayMs = 0)
            emit(ChatStreamEvent.TextDelta("Answer"))
            emit(ChatStreamEvent.Usage(ReplyUsage(inputTokens = 7, outputTokens = 2)))
        }.retryPrompt { }.toList()
        assertEquals(2, attempts)
        assertEquals(ReplyUsage(inputTokens = 14, outputTokens = 2), (events.last() as ChatStreamEvent.Usage).usage)
    }

    @Test
    fun hardQuotaIsTerminalAndRetryAfterRespectsProviderTiming() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"code":"insufficient_quota"}}"""))
            server.enqueue(sse(answer))
            assertEquals(0, collect(server).retries)
            assertEquals(1, server.requestCount)
        }
        MockWebServer().use { server ->
            server.enqueue(sse("""data: {"error":{"code":"429","type":"insufficient_quota"}}""" + "\n\n"))
            server.enqueue(sse(answer))
            val result = collect(server)
            assertEquals(0, result.retries)
            assertEquals(com.relaychat.data.RequestFailure.PAYMENT, (result.failure as ChatFailure).requestFailure)
        }
        assertEquals(12_000L, httpRetryDelay(429, "12"))
        assertEquals(12_000L, httpRetryDelay(503, "Thu, 1 Jan 1970 00:00:12 GMT", nowMs = 0))
        assertNull(httpRetryDelay(503, "31"))
    }

    private suspend fun collect(server: MockWebServer, limit: Int = MAX_PROMPT_RETRIES): Result {
        val api = ChatApi(endpoints = mapOf(Provider.OPENROUTER to server.url("/v1/")))
        var retries = 0
        var failure: Throwable? = null
        val text = StringBuilder()
        api.streamEvents(model, "fixture", prompt).retryPrompt(limit) { retry -> retries = retry; text.clear() }
            .catch { failure = it }
            .collect { if (it is ChatStreamEvent.TextDelta) text.append(it.text) }
        return Result(text.toString(), retries, failure)
    }

    private fun sse(body: String) = MockResponse().addHeader("Content-Type", "text/event-stream").setBody(body)

    private data class Result(val text: String, val retries: Int, val failure: Throwable?)
}
