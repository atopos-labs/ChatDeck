package com.relaychat.data

import com.relaychat.network.ChatFailure
import com.relaychat.network.connectionFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class RequestActivityTest {
    @Test fun geminiAddsThinkingToActivityOutputWithoutChangingOtherProtocols() {
        val usage = ReplyUsage(inputTokens = 8, outputTokens = 3, totalTokens = 18, reasoningTokens = 7)
        assertEquals(10L, usage.activityOutputTokens(ChatProtocol.GEMINI))
        assertEquals(3L, usage.activityOutputTokens(ChatProtocol.RESPONSES))
        assertEquals(3L, usage.activityOutputTokens(ChatProtocol.CHAT_COMPLETIONS))
        assertEquals(3L, usage.copy(reasoningTokens = null).activityOutputTokens(ChatProtocol.GEMINI))
        assertNull(usage.copy(outputTokens = null).activityOutputTokens(ChatProtocol.GEMINI))
        assertEquals(7L, usage.copy(outputTokens = null, totalTokens = 15).activityOutputTokens(ChatProtocol.GEMINI))
        assertEquals(Long.MAX_VALUE, usage.copy(outputTokens = Long.MAX_VALUE).activityOutputTokens(ChatProtocol.GEMINI))
    }

    @Test fun safeModelIdentityKeepsSupportedIdsAndRedactsSensitiveValues() {
        val longestId = "acme/reasoner+preview@tenant".padEnd(256, 'x')
        listOf(longestId, "~tenant/model@preview", "Catalog", "-legacy").forEach { id ->
            assertEquals(id, safeActivityModelId(id))
        }
        listOf("${longestId}x", "https://example.com/model", "sk-fixture+secret@tenant",
            "Bearer-secret", "api_key@tenant", "free form text").forEach { id ->
            assertEquals("Unknown", safeActivityModelId(id))
        }
    }

    @Test fun failuresUseStableCategoriesInsteadOfExceptionText() {
        assertEquals(RequestFailure.AUTHENTICATION, RequestFailure.from(ChatFailure("Provider details", 401)))
        assertEquals(RequestFailure.RATE_LIMIT, RequestFailure.from(ChatFailure("Provider details", 429)))
        assertEquals(RequestFailure.PROVIDER, RequestFailure.from(ChatFailure("Provider details", 503)))
        assertEquals(RequestFailure.MODEL_NOT_FOUND, RequestFailure.from(ChatFailure("Provider details", 404)))
        assertEquals(RequestFailure.PAYLOAD_LIMIT, RequestFailure.from(ChatFailure("Provider details", 413)))
        assertEquals(RequestFailure.CONTEXT_LIMIT, RequestFailure.from(
            ChatFailure("Provider details", 400, requestFailure = RequestFailure.CONTEXT_LIMIT)))
        assertEquals(RequestFailure.TIMEOUT, RequestFailure.from(connectionFailure("Fixture", SocketTimeoutException())))
        assertEquals(RequestFailure.OTHER, RequestFailure.from(IllegalStateException("Sensitive details")))
    }

    @Test fun totalsDistinguishZeroFromUnknown() {
        val entries = listOf(
            RequestActivity(provider = "OpenAI", model = "model-a", source = RequestSource.CHAT,
                status = RequestStatus.SUCCESS, elapsedMs = 50, inputTokens = 12, outputTokens = 0),
            RequestActivity(provider = "OpenAI", model = "model-a", source = RequestSource.TEST,
                status = RequestStatus.ERROR, elapsedMs = 30, inputTokens = null, outputTokens = 3),
            RequestActivity(provider = "Other", model = "model-b", source = RequestSource.TITLE,
                status = RequestStatus.SUCCESS, elapsedMs = 20, inputTokens = 5, outputTokens = null)
        )
        assertEquals(RequestUsage(3, 17, 3, 1, 1), requestUsage(entries))
        assertEquals(RequestUsage(0, 0, 0, 0, 0), requestUsage(emptyList()))
    }

    @Test fun aSelectedDayUsesLocalMidnightAcrossAClockChange() {
        val day = LocalDate.of(2025, 3, 9)
        val window = UsageWindow(day, day)
        val zone = ZoneId.of("America/New_York")
        val entries = listOf(
            request("2025-03-09T04:59:59Z"), request("2025-03-09T05:00:00Z"),
            request("2025-03-10T03:59:59Z"), request("2025-03-10T04:00:00Z")
        )
        val filtered = window.filter(entries, zone)
        val buckets = usageTimeline(filtered, window, zone)

        assertEquals(entries.subList(1, 3), filtered)
        assertEquals(24, buckets.size)
        assertEquals(1, buckets.first().summary.usage.requests)
        assertEquals(0, buckets[2].summary.usage.requests)
        assertEquals(1, buckets.last().summary.usage.requests)
    }

    @Test fun outcomeAndFailureFiltersRespectDateModelAndSource() {
        val window = LocalDate.of(2025, 1, 1).let { UsageWindow(it, it) }
        val zone = ZoneId.of("UTC")
        val error = request("2025-01-01T12:00:00Z").copy(status = RequestStatus.ERROR, failure = RequestFailure.RATE_LIMIT)
        val uncategorized = error.copy(failure = null)
        val cancelled = uncategorized.copy(status = RequestStatus.CANCELLED)
        val entries = listOf(error, cancelled, uncategorized, error.copy(provider = "Other"),
            error.copy(source = RequestSource.TEST), error.copy(timestampMs = request("2025-01-02T00:00:00Z").timestampMs))

        assertEquals(listOf(error, uncategorized),
            window.filter(entries, zone, error.modelKey, RequestSource.CHAT, RequestStatus.ERROR))
        assertEquals(listOf(error),
            window.filter(entries, zone, error.modelKey, RequestSource.CHAT, RequestStatus.ERROR, RequestFailure.RATE_LIMIT))
        assertEquals(listOf(uncategorized),
            window.filter(entries, zone, status = RequestStatus.ERROR, failure = RequestFailure.OTHER))
        assertEquals(listOf(cancelled), window.filter(entries, zone, status = RequestStatus.CANCELLED))
        assertEquals(entries.dropLast(1), window.filter(entries, zone))
    }

    @Test fun longRangesAreBoundedAndIncludeEmptyIntervals() {
        val first = LocalDate.of(2025, 1, 1)
        val last = first.plusDays(99)
        val window = UsageWindow(first, last)
        val zone = ZoneId.of("UTC")
        val entries = listOf(request("2025-01-01T00:00:00Z"), request("2025-04-10T23:59:59Z"))
        val buckets = usageTimeline(window.filter(entries, zone), window, zone)

        assertEquals(25, buckets.size)
        assertEquals(first, buckets.first().window.start)
        assertEquals(last, buckets.last().window.end)
        assertEquals(0, buckets[1].summary.usage.requests)
        assertEquals(2, buckets.sumOf { it.summary.usage.requests })
        assertEquals(2L, buckets.sumOf { it.summary.usage.reportedTokens })
    }

    @Test fun missingCountsAndLargeReportedCountsRemainDistinct() {
        val entry = request("2025-01-01T00:00:00Z")
        val summary = summarizeUsage(listOf(
            entry.copy(inputTokens = Long.MAX_VALUE, outputTokens = 5),
            entry.copy(inputTokens = 20),
            entry.copy(inputTokens = null, status = RequestStatus.ERROR)
        ))

        assertEquals(Long.MAX_VALUE, summary.usage.reportedTokens)
        assertEquals(2, summary.incomplete)
        assertEquals(2, summary.successful)
        assertEquals(1, summary.failed)
    }

    private fun request(timestamp: String) = RequestActivity(
        timestampMs = Instant.parse(timestamp).toEpochMilli(), provider = "Fixture", model = "sample",
        source = RequestSource.CHAT, status = RequestStatus.SUCCESS, elapsedMs = 100, inputTokens = 1
    )
}
