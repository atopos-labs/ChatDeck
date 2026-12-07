package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RequestActivityTest {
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
}
