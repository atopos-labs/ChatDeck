package com.relaychat.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal data class UsageWindow(val start: LocalDate, val end: LocalDate) {
    fun filter(
        entries: List<RequestActivity>,
        zone: ZoneId,
        model: String? = null,
        source: RequestSource? = null,
        status: RequestStatus? = null,
        failure: RequestFailure? = null
    ): List<RequestActivity> {
        val from = start.atStartOfDay(zone).toInstant().toEpochMilli()
        val until = end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return entries.filter { entry ->
            entry.timestampMs >= from && entry.timestampMs < until &&
                (model == null || model == entry.modelKey) &&
                (source == null || source == entry.source) &&
                (status == null || status == entry.status) &&
                (failure == null || (entry.status == RequestStatus.ERROR && (entry.failure ?: RequestFailure.OTHER) == failure))
        }
    }
}

internal data class UsageSummary(
    val usage: RequestUsage,
    val successful: Int,
    val failed: Int,
    val cancelled: Int,
    val incomplete: Int
) {
    val hasTokenCounts: Boolean get() = usage.unknownInput < usage.requests || usage.unknownOutput < usage.requests
}

internal fun summarizeUsage(entries: List<RequestActivity>) = UsageSummary(
    usage = requestUsage(entries),
    successful = entries.count { it.status == RequestStatus.SUCCESS },
    failed = entries.count { it.status == RequestStatus.ERROR },
    cancelled = entries.count { it.status == RequestStatus.CANCELLED },
    incomplete = entries.count { it.inputTokens == null || it.outputTokens == null }
)

internal data class UsageBucket(val window: UsageWindow, val summary: UsageSummary, val hour: Int? = null)

private const val MAX_BUCKETS = 31L

/** Bins follow local calendar dates, including dates and hours with no recorded activity. */
internal fun usageTimeline(entries: List<RequestActivity>, window: UsageWindow, zone: ZoneId): List<UsageBucket> {
    val days = ChronoUnit.DAYS.between(window.start, window.end) + 1
    if (days <= 0) return emptyList()
    if (days == 1L) {
        // Repeated hours at a clock change belong to the same local-hour bin.
        val groups = entries.groupBy { it.localTime(zone).hour }
        return List(24) { hour -> UsageBucket(window, summarizeUsage(groups[hour].orEmpty()), hour) }
    }

    val daysPerBucket = (days + MAX_BUCKETS - 1) / MAX_BUCKETS
    val groups = entries.groupBy { ChronoUnit.DAYS.between(window.start, it.localTime(zone).toLocalDate()) / daysPerBucket }
    val bucketCount = ((days + daysPerBucket - 1) / daysPerBucket).toInt()
    return List(bucketCount) { index ->
        val start = window.start.plusDays(index * daysPerBucket)
        val end = minOf(window.end, start.plusDays(daysPerBucket - 1))
        UsageBucket(UsageWindow(start, end), summarizeUsage(groups[index.toLong()].orEmpty()))
    }
}

internal fun RequestActivity.localTime(zone: ZoneId) = Instant.ofEpochMilli(timestampMs).atZone(zone)
