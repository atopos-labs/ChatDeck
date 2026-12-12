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

    @Test
    fun dailyScheduleReturnsToConfiguredTimeAfterSpringGap() {
        val first = time("2026-03-07T02:30")
        val shifted = time("2026-03-08T03:30")
        assertEquals(shifted, PromptCadence.DAILY.next(first, zone.id, first))
        assertEquals(time("2026-03-09T02:30"), PromptCadence.DAILY.next(first, zone.id, shifted))
    }

    @Test
    fun weeklyScheduleReturnsToConfiguredTimeAfterSpringGap() {
        val first = time("2026-03-01T02:30")
        val shifted = time("2026-03-08T03:30")
        assertEquals(shifted, PromptCadence.WEEKLY.next(first, zone.id, first))
        assertEquals(time("2026-03-15T02:30"), PromptCadence.WEEKLY.next(first, zone.id, shifted + 1))
    }

    @Test
    fun recurringPromptsStartingInTheSpringGapKeepTheChosenWallTime() {
        val chosen = "2027-03-14T02:30"
        val first = time(chosen)
        assertEquals(time("2027-03-14T03:30"), first)
        val daily = oneTimePrompt(first).copy(cadence = PromptCadence.DAILY, firstLocalDateTime = chosen)
        val weekly = daily.copy(cadence = PromptCadence.WEEKLY)

        assertEquals(LocalDateTime.parse(chosen), daily.dateTimeForEditing())
        assertEquals(first, daily.nextOccurrenceAfter(first - 1))
        assertEquals(time("2027-03-15T02:30"), daily.nextAfterRun(false, true, first, first))
        assertEquals(time("2027-03-21T02:30"), weekly.copy(enabled = false).nextOccurrenceAfter(first))
    }

    @Test
    fun editingALegacyScheduleKeepsItsAnchorEvenWhenTheNextRunIsShifted() {
        val first = time("2027-03-13T02:30")
        val shifted = time("2027-03-14T03:30")
        val prompt = oneTimePrompt(first).copy(cadence = PromptCadence.DAILY, nextAt = shifted)
        assertEquals(LocalDateTime.parse("2027-03-14T02:30"), prompt.dateTimeForEditing())
        assertEquals(time("2027-03-15T02:30"), prompt.nextOccurrenceAfter(shifted))
    }

    @Test
    fun failedEarlyManualRunKeepsOneTimeOccurrenceEvenIfItFinishesAfterTheDueTime() {
        val due = time("2026-03-07T09:30")
        val prompt = oneTimePrompt(due)
        assertEquals(due, prompt.nextAfterRun(manual = true, succeeded = false, started = due - 2, finished = due - 1))
        assertEquals(due, prompt.nextAfterRun(manual = true, succeeded = false, started = due - 1, finished = due + 1))
    }

    @Test
    fun onlyFutureActiveOneTimeRunsNeedAnEarlyRunWarning() {
        val prompt = oneTimePrompt(100)
        assertEquals(100L, prompt.oneTimeRunReplacedBySuccess(99))
        assertEquals(100L, prompt.copy(lastError = "failed").oneTimeRunReplacedBySuccess(99))
        assertNull(prompt.oneTimeRunReplacedBySuccess(100))
        assertNull(prompt.copy(enabled = false).oneTimeRunReplacedBySuccess(99))
        assertNull(prompt.copy(nextAt = null).oneTimeRunReplacedBySuccess(99))
        assertNull(prompt.copy(cadence = PromptCadence.DAILY).oneTimeRunReplacedBySuccess(99))
    }

    @Test
    fun successfulManualRunAndFailedDueRunsConsumeOneTimeOccurrence() {
        val due = time("2026-03-07T09:30")
        val prompt = oneTimePrompt(due)
        assertNull(prompt.nextAfterRun(manual = true, succeeded = true, started = due - 2, finished = due - 1))
        assertNull(prompt.nextAfterRun(manual = true, succeeded = false, started = due, finished = due + 1))
        assertNull(prompt.nextAfterRun(manual = false, succeeded = false, started = due, finished = due + 1))
    }

    @Test
    fun failedManualRunKeepsRecurringOccurrenceThatBecameDueWhileRunning() {
        val due = time("2026-03-07T09:30")
        for (cadence in listOf(PromptCadence.DAILY, PromptCadence.WEEKLY)) {
            val prompt = oneTimePrompt(due).copy(cadence = cadence)
            val next = prompt.nextOccurrenceAfter(due)
            assertEquals(due, prompt.nextAfterRun(true, false, due - 1, due + 1))
            assertEquals(next, prompt.nextAfterRun(true, true, due - 1, due + 1))
            assertEquals(next, prompt.nextAfterRun(true, false, due, due + 1))
        }
    }

    private fun oneTimePrompt(due: Long) = ScheduledPrompt(
        id = "once", title = "Reminder", prompt = "Prompt", providerId = "provider", modelId = "model",
        modelLabel = "Model", firstAt = due, zone = zone.id, cadence = PromptCadence.ONCE, nextAt = due, enabled = true
    )

    private fun time(value: String) = LocalDateTime.parse(value).atZone(zone).toInstant().toEpochMilli()
}
