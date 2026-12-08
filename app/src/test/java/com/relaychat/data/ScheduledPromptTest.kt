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
    fun dailyScheduleReturnsToItsWallClockTimeAfterSpringForward() {
        val first = time("2026-03-07T02:30")
        val shifted = time("2026-03-08T03:30")
        assertEquals(shifted, PromptCadence.DAILY.next(first, zone.id, first))
        assertEquals(time("2026-03-09T02:30"), PromptCadence.DAILY.next(first, zone.id, shifted))
    }

    @Test
    fun weeklyScheduleReturnsToItsWallClockTimeAfterSpringForward() {
        val first = time("2026-03-01T02:30")
        val shifted = time("2026-03-08T03:30")
        assertEquals(shifted, PromptCadence.WEEKLY.next(first, zone.id, first))
        assertEquals(time("2026-03-15T02:30"), PromptCadence.WEEKLY.next(first, zone.id, shifted))
    }

    @Test
    fun weeklyScheduleSkipsMissedOccurrencesAndRunsOnTheSameDay() {
        val first = time("2026-03-02T09:30")
        assertEquals(time("2026-03-23T09:30"), PromptCadence.WEEKLY.next(first, zone.id, time("2026-03-16T10:00")))
        assertNull(PromptCadence.ONCE.next(first, zone.id, first))
    }

    private fun time(value: String) = LocalDateTime.parse(value).atZone(zone).toInstant().toEpochMilli()
}
