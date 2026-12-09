package com.relaychat.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

enum class PromptCadence(val label: String, private val days: Long) {
    ONCE("Once", 0), DAILY("Daily", 1), WEEKLY("Weekly", 7);

    fun next(firstAt: Long, zone: String, after: Long): Long? {
        if (this == ONCE) return null
        val timeZone = ZoneId.of(zone)
        val first = Instant.ofEpochMilli(firstAt).atZone(timeZone)
        val now = Instant.ofEpochMilli(after).atZone(timeZone)
        val elapsed = ChronoUnit.DAYS.between(first.toLocalDate(), now.toLocalDate()).coerceAtLeast(0)
        val occurrenceDays = elapsed / days * days
        val candidate = first.plusDays(occurrenceDays)
        // A daylight-saving gap can shift the candidate's local time, so anchor the next run to the first.
        val next = if (candidate.isAfter(now)) candidate else first.plusDays(occurrenceDays + days)
        return next.toInstant().toEpochMilli()
    }
}

@Entity
data class ScheduledPrompt(
    @PrimaryKey val id: String,
    val title: String,
    val prompt: String,
    val providerId: String,
    val modelId: String,
    val modelLabel: String,
    val firstAt: Long,
    val zone: String,
    val cadence: PromptCadence,
    val nextAt: Long?,
    val enabled: Boolean,
    val runningToken: String? = null,
    val lastRunAt: Long? = null,
    val lastChatId: String? = null,
    val lastError: String? = null,
    val queuedRun: String? = null
) {
    internal fun nextAfterRun(manual: Boolean, succeeded: Boolean, started: Long, finished: Long): Long? {
        val ranOccurrence = when {
            !manual -> true
            !enabled -> false
            cadence == PromptCadence.ONCE -> succeeded || nextAt?.let { it <= started } == true
            else -> nextAt?.let { it <= finished } == true
        }
        return if (ranOccurrence) cadence.next(firstAt, zone, finished) else nextAt
    }
}
