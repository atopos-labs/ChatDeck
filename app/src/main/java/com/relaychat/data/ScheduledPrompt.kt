package com.relaychat.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

enum class PromptCadence(val label: String, private val days: Long) {
    ONCE("Once", 0), DAILY("Daily", 1), WEEKLY("Weekly", 7);

    fun next(firstAt: Long, zone: String, after: Long, firstLocalDateTime: LocalDateTime? = null): Long? {
        if (this == ONCE) return null
        val timeZone = ZoneId.of(zone)
        val first = Instant.ofEpochMilli(firstAt).atZone(timeZone)
        val anchor = firstLocalDateTime ?: first.toLocalDateTime()
        val now = Instant.ofEpochMilli(after).atZone(timeZone)
        val elapsed = ChronoUnit.DAYS.between(anchor.toLocalDate(), now.toLocalDate()).coerceAtLeast(0)
        val occurrenceDays = elapsed / days * days
        // Resolve each occurrence from the chosen wall time so a DST adjustment does not carry forward.
        fun occurrence(offsetDays: Long) = ZonedDateTime.ofLocal(anchor.plusDays(offsetDays), timeZone, first.offset)
        val candidate = occurrence(occurrenceDays)
        val next = if (candidate.isAfter(now)) candidate else occurrence(occurrenceDays + days)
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
    val queuedRun: String? = null,
    val firstLocalDateTime: String? = null
) {
    private fun localAnchor() = firstLocalDateTime?.let(LocalDateTime::parse)

    internal fun nextOccurrenceAfter(after: Long): Long? = cadence.next(firstAt, zone, after, localAnchor())

    internal fun dateTimeForEditing(): LocalDateTime {
        val timeZone = ZoneId.of(zone)
        val anchor = localAnchor() ?: Instant.ofEpochMilli(firstAt).atZone(timeZone).toLocalDateTime()
        val due = nextAt ?: return anchor
        if (due == firstAt) return anchor
        return Instant.ofEpochMilli(due).atZone(timeZone).toLocalDate().atTime(anchor.toLocalTime())
    }

    internal fun oneTimeRunReplacedBySuccess(now: Long): Long? =
        nextAt?.takeIf { enabled && cadence == PromptCadence.ONCE && it > now }

    internal fun nextAfterRun(manual: Boolean, succeeded: Boolean, started: Long, finished: Long): Long? {
        val ranOccurrence = when {
            !manual -> true
            !enabled -> false
            cadence == PromptCadence.ONCE -> succeeded || nextAt?.let { it <= started } == true
            succeeded -> nextAt?.let { it <= finished } == true
            else -> nextAt?.let { it <= started } == true
        }
        return if (ranOccurrence) nextOccurrenceAfter(finished) else nextAt
    }
}
