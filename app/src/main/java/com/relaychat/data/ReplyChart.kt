package com.relaychat.data

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.StringReader
import java.math.BigDecimal

internal const val REPLY_CHART_FENCE = "chatdeck-chart"
private const val MAX_CHART_POINTS = 24
private const val MAX_CHART_CHARS = 8_192
private val maxChartValue = BigDecimal("1e15")

private val replyChartInstructions = """
    Follow the user's requested output format. If a chart improves a Markdown answer and you have reliable data, optionally add one fenced chart on its own lines:
    ```$REPLY_CHART_FENCE
    {"type":"bar","title":"Monthly totals","unit":"USD","rows":[["Jan",12],["Feb",18]]}
    ```
    Use "bar" for comparisons or "line" for ordered trends. Use 2–$MAX_CHART_POINTS labelled numeric rows, one unit, and only values supported by the available data. Label estimates as such. Keep the main takeaway in prose.
""".trimIndent()

internal val ChatModel.replyChartHint: String?
    get() = replyChartInstructions.takeIf {
        supportsInput(ModelModality.TEXT) && ModelModality.TEXT in settings.outputModalities
    }

internal fun List<ChatTurn>.withReplyChartHint(hint: String): List<ChatTurn> {
    val index = indexOfLast { it.role == Role.USER }
    if (index < 0) return this
    val turn = this[index]
    return toMutableList().apply {
        this[index] = turn.copy(text = if (turn.text.isNotBlank()) "$hint\n\n${turn.text}" else hint)
    }
}

internal enum class ReplyChartType { BAR, LINE }

internal data class ReplyChartPoint(val label: String, val value: BigDecimal)

internal data class ReplyChart(
    val type: ReplyChartType,
    val title: String,
    val unit: String,
    val points: List<ReplyChartPoint>
)

internal fun parseReplyChart(text: String): ReplyChart? {
    if (text.length !in 1..MAX_CHART_CHARS) return null
    return try {
        JsonReader(StringReader(text)).use { input ->
            var type: ReplyChartType? = null
            var title: String? = null
            var unit = ""
            var points: List<ReplyChartPoint>? = null
            val fields = HashSet<String>()
            input.beginObject()
            while (input.hasNext()) {
                val field = input.nextName()
                if (!fields.add(field)) return null
                when (field) {
                    "type" -> type = when (input.chartLabel(4)) {
                        "bar" -> ReplyChartType.BAR
                        "line" -> ReplyChartType.LINE
                        else -> return null
                    }
                    "title" -> title = input.chartLabel(100) ?: return null
                    "unit" -> unit = input.chartLabel(32, allowBlank = true) ?: return null
                    "rows" -> points = input.chartPoints() ?: return null
                    else -> return null
                }
            }
            input.endObject()
            if (input.peek() != JsonToken.END_DOCUMENT) return null
            ReplyChart(type ?: return null, title ?: return null, unit, points ?: return null)
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalStateException) {
        null
    }
}

private fun JsonReader.chartLabel(max: Int, allowBlank: Boolean = false): String? {
    if (peek() != JsonToken.STRING) return null
    return nextString().trim().takeIf { it.length <= max && (allowBlank || it.isNotEmpty()) && it.none(Char::isISOControl) }
}

private fun JsonReader.chartPoints(): List<ReplyChartPoint>? {
    val points = ArrayList<ReplyChartPoint>()
    beginArray()
    while (hasNext()) {
        if (points.size == MAX_CHART_POINTS) return null
        beginArray()
        val label = chartLabel(48) ?: return null
        if (peek() != JsonToken.NUMBER) return null
        // Bound extreme exponents and preserve the model's exact decimal value in the table.
        val value = nextString().toBigDecimalOrNull() ?: return null
        if (value.scale() !in -24..48 || value.precision() > 48 || value.abs() > maxChartValue) return null
        endArray()
        points.add(ReplyChartPoint(label, value.stripTrailingZeros()))
    }
    endArray()
    return points.takeIf { it.size >= 2 }
}
