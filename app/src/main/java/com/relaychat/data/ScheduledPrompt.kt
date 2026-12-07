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
        val candidate = first.plusDays(elapsed / days * days)
        return (if (candidate.isAfter(now)) candidate else candidate.plusDays(days)).toInstant().toEpochMilli()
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
)
