package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId

class UsageCsvTest {
    @Test
    fun writesSelectedMetadataWithEscapedLabelsAndBlankUnknownCounts() {
        val entry = RequestActivity(
            timestampMs = Instant.parse("2026-12-07T11:00:00Z").toEpochMilli(),
            provider = "Fixture, Inc.", model = "=TEST(\"x\")", source = RequestSource.CHAT,
            status = RequestStatus.ERROR, elapsedMs = 1200, inputTokens = 0, outputTokens = null
        )
        val csv = StringWriter()

        writeUsageCsv(listOf(entry), ZoneId.of("Asia/Kolkata"), csv)

        assertEquals(
            "timestamp,provider,model,source,status,elapsed_ms,input_tokens,output_tokens\r\n" +
                "2026-12-07T16:30:00+05:30,\"Fixture, Inc.\",\"'=TEST(\"\"x\"\")\",CHAT,ERROR,1200,0,\r\n",
            csv.toString()
        )
    }
}
