package com.relaychat.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.math.BigDecimal

data class ReplyUsage(
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val totalTokens: Long? = null,
    val reasoningTokens: Long? = null,
    val cachedTokens: Long? = null,
    val cacheWriteTokens: Long? = null,
    val cacheWriteOneHourTokens: Long? = null,
    val reportedCostUsd: BigDecimal? = null
) {
    internal fun updatedWith(new: ReplyUsage) = ReplyUsage(
        new.inputTokens ?: inputTokens,
        new.outputTokens ?: outputTokens,
        new.totalTokens ?: totalTokens,
        new.reasoningTokens ?: reasoningTokens,
        new.cachedTokens ?: cachedTokens,
        new.cacheWriteTokens ?: cacheWriteTokens,
        new.cacheWriteOneHourTokens ?: cacheWriteOneHourTokens,
        new.reportedCostUsd ?: reportedCostUsd
    )

    internal fun toJson() = JSONObject().put("input", inputTokens).put("output", outputTokens)
        .put("total", totalTokens).put("reasoning", reasoningTokens).put("cached", cachedTokens)
        .put("cacheWrite", cacheWriteTokens).put("cacheWriteOneHour", cacheWriteOneHourTokens)
        .put("costUsd", reportedCostUsd?.toPlainString())
}

/** Add the usage actually reported by separate attempts; an absent counter stays unknown. */
internal fun ReplyUsage.addAttempt(other: ReplyUsage): ReplyUsage {
    fun sum(first: Long?, second: Long?): Long? = when {
        first == null -> second
        second == null -> first
        else -> addTokenCounts(first, second)
    }
    return ReplyUsage(sum(inputTokens, other.inputTokens), sum(outputTokens, other.outputTokens),
        sum(totalTokens, other.totalTokens), sum(reasoningTokens, other.reasoningTokens),
        sum(cachedTokens, other.cachedTokens), sum(cacheWriteTokens, other.cacheWriteTokens),
        sum(cacheWriteOneHourTokens, other.cacheWriteOneHourTokens),
        // A partial charge would hide the remaining attempts from the token estimate.
        if (reportedCostUsd != null && other.reportedCostUsd != null) reportedCostUsd + other.reportedCostUsd else null)
}

data class ReplyTool(
    val id: String,
    val name: String,
    val status: String? = null,
    val input: String? = null,
    val result: String? = null,
    val elapsedMillis: Long? = null
)

data class ReplySource(val url: String, val title: String? = null, val answerEnd: Int? = null) {
    companion object {
        internal fun from(url: String?, title: String?, answerEnd: Int? = null): ReplySource? {
            val parsed = url?.toHttpUrlOrNull() ?: return null
            if (parsed.encodedUsername.isNotEmpty() || parsed.encodedPassword.isNotEmpty()) return null
            return ReplySource(parsed.toString(), title?.takeIf(String::isNotBlank), answerEnd)
        }
    }
}

data class ReplyMetadata(
    val reasoning: String? = null,
    val usage: ReplyUsage? = null,
    val tools: List<ReplyTool> = emptyList(),
    val sources: List<ReplySource> = emptyList(),
    val elapsedMillis: Long? = null,
    val firstTextMillis: Long? = null,
    val providerLabel: String? = null,
    val modelLabel: String? = null
)

internal fun ReplyMetadata.encode(): String? {
    if (this == ReplyMetadata()) return null
    return JSONObject().put("reasoning", reasoning).put("usage", usage?.toJson())
        .put("elapsedMs", elapsedMillis).put("firstTextMs", firstTextMillis)
        .put("providerLabel", providerLabel?.take(160)).put("modelLabel", modelLabel?.take(240)).apply {
            if (tools.isNotEmpty()) put("tools", JSONArray().apply {
                tools.forEach { tool ->
                    put(JSONObject().put("id", tool.id).put("name", tool.name).put("status", tool.status)
                        .put("input", tool.input).put("result", tool.result).put("elapsedMs", tool.elapsedMillis))
                }
            })
            if (sources.isNotEmpty()) put("sources", JSONArray().apply {
                sources.forEach { source ->
                    put(JSONObject().put("url", source.url).put("title", source.title).put("end", source.answerEnd))
                }
            })
        }.toString()
}

internal fun decodeReplyMetadata(data: String?): ReplyMetadata {
    if (data == null) return ReplyMetadata()
    val json = try { JSONObject(data) } catch (_: JSONException) { return ReplyMetadata() }
    return ReplyMetadata(
        reasoning = json.string("reasoning"),
        usage = json.optJSONObject("usage")?.let {
            ReplyUsage(it.count("input"), it.count("output"), it.count("total"), it.count("reasoning"), it.count("cached"),
                it.count("cacheWrite"), it.count("cacheWriteOneHour"), it.costUsd())
        },
        tools = json.optJSONArray("tools").objects().mapNotNull { tool ->
            val id = tool.string("id") ?: return@mapNotNull null
            val name = tool.string("name") ?: return@mapNotNull null
            ReplyTool(id, name, tool.string("status"), tool.string("input"), tool.string("result"), tool.count("elapsedMs"))
        },
        sources = json.optJSONArray("sources").objects().mapNotNull {
            ReplySource.from(it.string("url"), it.string("title"), it.count("end")?.takeIf { end -> end <= Int.MAX_VALUE }?.toInt())
        },
        elapsedMillis = json.count("elapsedMs"),
        firstTextMillis = json.count("firstTextMs"),
        providerLabel = json.string("providerLabel")?.take(160)?.takeIf(String::isNotBlank),
        modelLabel = json.string("modelLabel")?.take(240)?.takeIf(String::isNotBlank)
    )
}

internal fun JSONObject.string(key: String): String? = opt(key) as? String

internal fun JSONObject.costUsd(key: String = "costUsd"): BigDecimal? {
    val raw = opt(key) ?: return null
    if (raw !is Number && raw !is String) return null
    return raw.toString().takeIf { it.length in 1..48 }?.toBigDecimalOrNull()
        ?.takeIf { it.signum() >= 0 && it.scale() in -9..24 && it.precision() - it.scale() <= 12 }
}

internal fun JSONObject.count(key: String): Long? = when (val value = opt(key)) {
    is Int -> value.toLong().takeIf { it >= 0 }
    is Long -> value.takeIf { it >= 0 }
    else -> null
}

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)
