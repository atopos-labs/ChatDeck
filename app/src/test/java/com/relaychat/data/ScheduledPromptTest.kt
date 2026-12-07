package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ScheduledPromptTest {
    private val zone = ZoneId.of("America/New_York")

    @Test
    fun dailyScheduleKeepsWallClockTimeAcrossDaylightSaving() {
        val first = time("2026-03-07T09:30")
        assertEquals(time("2026-03-08T09:30"), PromptCadence.DAILY.next(first, zone.id, first))
    }

    @Test
    fun weeklyScheduleSkipsMissedOccurrencesAndRunsOnTheSameDay() {
        val first = time("2026-03-02T09:30")
        assertEquals(time("2026-03-23T09:30"), PromptCadence.WEEKLY.next(first, zone.id, time("2026-03-16T10:00")))
        assertNull(PromptCadence.ONCE.next(first, zone.id, first))
    }

    private fun time(value: String) = LocalDateTime.parse(value).atZone(zone).toInstant().toEpochMilli()
}
