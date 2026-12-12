package com.relaychat.data

import android.content.Context
import androidx.core.content.edit
import com.relaychat.network.ChatFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/** Only non-content request metadata belongs here. Token counts are null when unreported. */
enum class RequestSource { CHAT, TITLE, TEST, SCHEDULED_PROMPT, IMAGE, COMPACTION }
enum class RequestStatus { SUCCESS, ERROR, CANCELLED }

enum class RequestFailure(val label: String) {
    AUTHENTICATION("Authentication failed"), PAYMENT("Billing or quota"),
    RATE_LIMIT("Rate limited"), TIMEOUT("Timed out"), CONNECTION("Connection failed"),
    SECURE_CONNECTION("Secure connection failed"), PROVIDER("Provider unavailable"),
    CONFIGURATION("Provider or model settings required"), MODEL_NOT_FOUND("Model or endpoint not found"),
    CONTEXT_LIMIT("Context limit exceeded"), OUTPUT_LIMIT("Output limit reached"),
    UNSUPPORTED_INPUT("Unsupported attachment type"), PAYLOAD_LIMIT("Upload limit exceeded"), FILTERED("Reply filtered by provider"),
    NO_REPLY("Provider returned no text"), INCOMPLETE("Reply ended early"),
    INVALID_RESPONSE("Unreadable provider response"), REDIRECT("Provider redirected the request"),
    TOOL_REQUIRED("The model requested an unsupported tool"),
    REJECTED("Request rejected"), OTHER("Reason unavailable");

    companion object {
        fun from(failure: Throwable): RequestFailure {
            val response = failure as? ChatFailure ?: return OTHER
            return response.requestFailure ?: when (response.statusCode ?: 0) {
                401, 403 -> AUTHENTICATION
                402 -> PAYMENT
                404 -> MODEL_NOT_FOUND
                413 -> PAYLOAD_LIMIT
                415 -> UNSUPPORTED_INPUT
                408, 504 -> TIMEOUT
                429 -> RATE_LIMIT
                in 300..399 -> REDIRECT
                in 500..599 -> PROVIDER
                in 400..499 -> REJECTED
                else -> OTHER
            }
        }
    }
}

data class RequestActivity(
    val timestampMs: Long = System.currentTimeMillis(),
    val provider: String,
    val model: String,
    val source: RequestSource,
    val status: RequestStatus,
    val elapsedMs: Long,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val failure: RequestFailure? = null,
    val conversationId: String? = null,
    val scheduleId: String? = null,
    val cacheReadTokens: Long? = null,
    val cacheWriteTokens: Long? = null,
    val cacheWriteOneHourTokens: Long? = null,
    val reportedCostUsd: BigDecimal? = null
)

/** App-private, bounded history. Totals derived from it cover retained entries only. */
class RequestActivityStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("request_activity", Context.MODE_PRIVATE)
    private val mutableEntries = MutableStateFlow(read())
    val entries: StateFlow<List<RequestActivity>> = mutableEntries.asStateFlow()

    @Synchronized
    fun record(activity: RequestActivity, notificationContext: Context? = null) {
        val clean = activity.copy(
            provider = safeIdentity(activity.provider), model = safeActivityModelId(activity.model),
            elapsedMs = activity.elapsedMs.coerceAtLeast(0),
            inputTokens = activity.inputTokens?.takeIf { it >= 0 },
            outputTokens = activity.outputTokens?.takeIf { it >= 0 },
            failure = activity.failure.takeIf { activity.status == RequestStatus.ERROR },
            conversationId = safeReference(activity.conversationId),
            scheduleId = safeReference(activity.scheduleId),
            cacheReadTokens = activity.cacheReadTokens?.takeIf { it >= 0 },
            cacheWriteTokens = activity.cacheWriteTokens?.takeIf { it >= 0 },
            cacheWriteOneHourTokens = activity.cacheWriteOneHourTokens?.takeIf { it >= 0 }
        )
        val next = (listOf(clean) + mutableEntries.value).take(MAX_ENTRIES)
        val array = JSONArray()
        next.forEach { entry ->
            array.put(JSONObject().apply {
                put("timestamp", entry.timestampMs); put("provider", entry.provider); put("model", entry.model)
                put("source", entry.source.name); put("status", entry.status.name); put("elapsed", entry.elapsedMs)
                entry.inputTokens?.let { put("input", it) }; entry.outputTokens?.let { put("output", it) }
                put("cacheRead", entry.cacheReadTokens)
                put("cacheWrite", entry.cacheWriteTokens)
                put("cacheWriteOneHour", entry.cacheWriteOneHourTokens)
                put("costUsd", entry.reportedCostUsd?.toPlainString())
                entry.failure?.let { put("failure", it.name) }
                put("conversationId", entry.conversationId)
                put("scheduleId", entry.scheduleId)
            })
        }
        prefs.edit { putString("entries", array.toString()) }
        mutableEntries.value = next
        if (notificationContext != null && clean.hasTextSpend) {
            runCatching { UsageSpendStore.get(notificationContext).checkBudget(notificationContext, clean, next) }
        }
    }

    private fun read(): List<RequestActivity> = try {
        val array = JSONArray(prefs.getString("entries", "[]"))
        (0 until minOf(array.length(), MAX_ENTRIES)).mapNotNull { i ->
            try {
                val item = array.getJSONObject(i)
                RequestActivity(item.getLong("timestamp"), safeIdentity(item.getString("provider")),
                    safeActivityModelId(item.getString("model")), RequestSource.valueOf(item.getString("source")),
                    RequestStatus.valueOf(item.getString("status")), item.getLong("elapsed").coerceAtLeast(0),
                    if (item.has("input")) item.getLong("input").takeIf { it >= 0 } else null,
                    if (item.has("output")) item.getLong("output").takeIf { it >= 0 } else null,
                    item.optString("failure").let { value -> RequestFailure.entries.firstOrNull { it.name == value } },
                    safeReference(item.string("conversationId")), safeReference(item.string("scheduleId")),
                    item.count("cacheRead"), item.count("cacheWrite"), item.count("cacheWriteOneHour"), item.costUsd())
            } catch (_: Exception) { null }
        }
    } catch (_: Exception) { emptyList() }

    companion object {
        const val MAX_ENTRIES = 1000
        @Volatile private var instance: RequestActivityStore? = null
        fun get(context: Context): RequestActivityStore = instance ?: synchronized(this) {
            instance ?: RequestActivityStore(context).also { instance = it }
        }

        private fun safeReference(value: String?): String? = value?.let(::safeIdentity)?.takeUnless { it == "Unknown" }
    }
}

private val activityIdentityPattern = Regex("[A-Za-z0-9_.:/-]{1,120}")

// Reject free-form strings, URLs and common credential prefixes before persisting identifiers.
private fun isSensitiveActivityIdentity(value: String): Boolean = value.contains("://") ||
    value.startsWith("sk-", ignoreCase = true) || value.startsWith("Bearer", ignoreCase = true) ||
    value.contains("api_key", ignoreCase = true)

private fun safeIdentity(value: String): String = value.trim().takeIf {
    activityIdentityPattern.matches(it) && !isSensitiveActivityIdentity(it)
} ?: "Unknown"

internal fun safeActivityModelId(value: String): String = value.trim().takeIf {
    (isStandardModelId(it) || activityIdentityPattern.matches(it)) && !isSensitiveActivityIdentity(it)
} ?: "Unknown"

internal fun RequestActivity.withTokenUsage(usage: ReplyUsage?, protocol: ChatProtocol): RequestActivity {
    if (usage == null) return this
    return copy(
        inputTokens = usage.inputTokens,
        outputTokens = usage.activityOutputTokens(protocol),
        cacheReadTokens = usage.cachedTokens,
        cacheWriteTokens = usage.cacheWriteTokens,
        cacheWriteOneHourTokens = usage.cacheWriteOneHourTokens,
        reportedCostUsd = usage.reportedCostUsd
    )
}

internal fun ReplyUsage.activityOutputTokens(protocol: ChatProtocol): Long? {
    // Gemini reports thinking separately; other protocols' output counts already include it.
    if (protocol != ChatProtocol.GEMINI) return outputTokens
    val thinking = reasoningTokens?.takeIf { it >= 0 } ?: return outputTokens
    val output = outputTokens
    if (output != null) return if (output >= 0) addTokenCounts(output, thinking) else null
    // A complete total can establish zero candidate tokens when Gemini omits the field.
    val input = inputTokens?.takeIf { it >= 0 } ?: return null
    val total = totalTokens?.takeIf { it >= input } ?: return null
    return thinking.takeIf { total - input == it }
}

data class RequestUsage(val requests: Int, val inputTokens: Long, val outputTokens: Long,
                        val unknownInput: Int, val unknownOutput: Int) {
    val reportedTokens: Long get() = addTokenCounts(inputTokens, outputTokens)
}

fun requestUsage(entries: List<RequestActivity>): RequestUsage = RequestUsage(
    entries.size, entries.fold(0L) { total, entry -> addTokenCounts(total, entry.inputTokens ?: 0L) },
    entries.fold(0L) { total, entry -> addTokenCounts(total, entry.outputTokens ?: 0L) },
    entries.count { it.inputTokens == null }, entries.count { it.outputTokens == null }
)

internal fun addTokenCounts(left: Long, right: Long): Long =
    left + right.coerceIn(0, Long.MAX_VALUE - left)
