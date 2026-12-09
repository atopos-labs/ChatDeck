package com.relaychat.ui

import android.icu.text.CompactDecimalFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.relaychat.data.RequestActivity
import com.relaychat.data.UsageBucket
import com.relaychat.data.UsageSummary
import com.relaychat.data.UsageWindow
import com.relaychat.data.modelKey
import com.relaychat.data.requestUsage
import com.relaychat.data.summarizeUsage
import com.relaychat.data.usageTimeline
import java.text.NumberFormat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

private enum class UsageMetric(val label: String) { TOKENS("Tokens"), REQUESTS("Requests") }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UsageOverview(
    entries: List<RequestActivity>,
    window: UsageWindow,
    zone: ZoneId,
    modelLabels: Map<String, String>,
    onModel: (String) -> Unit
) {
    val summary = remember(entries) { summarizeUsage(entries) }
    val buckets = remember(entries, window, zone) { usageTimeline(entries, window, zone) }
    var metricOverride by rememberSaveable { mutableStateOf<UsageMetric?>(null) }
    val metric = metricOverride ?: if (summary.hasTokenCounts) UsageMetric.TOKENS else UsageMetric.REQUESTS
    val colors = MaterialTheme.colorScheme
    val inputColor = colors.secondary
    val outputColor = colors.onTertiaryContainer

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UsageTotal("Requests", usageNumber(summary.usage.requests), "${usageNumber(summary.successful)} completed", Modifier.weight(1f))
            UsageTotal("Reported tokens", if (summary.hasTokenCounts) usageNumber(summary.usage.reportedTokens) else "—",
                if (summary.hasTokenCounts) "Input + output" else "Counts unavailable", Modifier.weight(1f))
        }
        if (summary.failed > 0 || summary.cancelled > 0) {
            Text("${usageNumber(summary.failed)} failed · ${usageNumber(summary.cancelled)} cancelled",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        UsagePanel {
            Text("Usage over time", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UsageMetric.entries.forEach { choice ->
                    FilterChip(selected = choice == metric, onClick = { metricOverride = choice }, label = { Text(choice.label) })
                }
            }
            val labels = if (metric == UsageMetric.TOKENS) listOf("Input", "Output") else listOf("Completed", "Failed", "Cancelled")
            val seriesColors = if (metric == UsageMetric.TOKENS) listOf(inputColor, outputColor)
            else listOf(outputColor, colors.error, colors.outline)
            if (metric == UsageMetric.TOKENS && !summary.hasTokenCounts) {
                Text("Token counts are unavailable. Select Requests to see activity.",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            } else {
                UsageTimelineChart(buckets, window, metric, seriesColors)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    labels.zip(seriesColors).forEach { (label, color) ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(color))
                            Text(label, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            if (metric == UsageMetric.TOKENS && summary.incomplete > 0 && summary.hasTokenCounts) {
                Text("${usageNumber(summary.incomplete)} of ${usageNumber(summary.usage.requests)} requests had missing token counts.",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        if (metric == UsageMetric.REQUESTS || summary.hasTokenCounts) {
            UsageByModel(entries, metric, inputColor, modelLabels, onModel)
        }
    }
}

@Composable
private fun UsageTotal(label: String, value: String, detail: String, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier, shape = RoundedCornerShape(14.dp), color = colors.primaryContainer) {
        Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onPrimaryContainer)
            Text(value, style = MaterialTheme.typography.titleLarge, color = colors.onPrimaryContainer,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsageTimelineChart(buckets: List<UsageBucket>, window: UsageWindow, metric: UsageMetric, seriesColors: List<Color>) {
    val colors = MaterialTheme.colorScheme
    val series = remember(buckets, metric) { buckets.map { it.values(metric) } }
    val peak = series.maxOfOrNull { it.sum() }?.coerceAtLeast(2.0) ?: 2.0
    val step = 10.0.pow(floor(log10(peak / 2)))
    val yMax = ceil(peak / (step * 2)) * step * 2
    var selectedIndex by rememberSaveable(window.start.toEpochDay(), window.end.toEpochDay()) { mutableStateOf<Int?>(null) }
    val selected = selectedIndex?.takeIf { it in buckets.indices }
        ?: buckets.indexOfLast { it.summary.usage.requests > 0 }.coerceAtLeast(0)
    val selectedBucket = buckets.getOrNull(selected) ?: return
    val chartHeight = 138.dp
    val axisLabel = MaterialTheme.typography.labelSmall
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Column(Modifier.height(chartHeight), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
                Text(compactUsageNumber(yMax.roundToLong()), style = axisLabel, color = colors.onSurfaceVariant)
                Text(compactUsageNumber((yMax / 2).roundToLong()), style = axisLabel, color = colors.onSurfaceVariant)
                Text("0", style = axisLabel, color = colors.onSurfaceVariant)
            }
            Canvas(Modifier.weight(1f).height(chartHeight)
                .semantics {
                    contentDescription = "${metric.label} over time. ${selectedBucket.label()}. ${selectedBucket.detail(metric)}"
                    customActions = listOf(
                        CustomAccessibilityAction("Previous interval") {
                            if (selected == 0) false else { selectedIndex = selected - 1; true }
                        },
                        CustomAccessibilityAction("Next interval") {
                            if (selected == buckets.lastIndex) false else { selectedIndex = selected + 1; true }
                        }
                    )
                }
                .pointerInput(buckets.size) {
                    detectTapGestures { tap -> selectedIndex = (tap.x * buckets.size / size.width).toInt().coerceIn(buckets.indices) }
                }) {
                val top = 8.dp.toPx()
                val bottom = size.height - top
                val plotHeight = bottom - top
                val slot = size.width / series.size
                val barWidth = minOf(slot * .69f, 30.dp.toPx())
                drawRect(colors.primaryContainer, Offset(slot * selected, top), Size(slot, plotHeight))
                for (line in 0..2) {
                    val y = top + plotHeight * line / 2
                    drawLine(colors.outlineVariant, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                }
                series.forEachIndexed { index, values ->
                    var y = bottom
                    values.forEachIndexed { colorIndex, value ->
                        val height = (value * plotHeight / yMax).toFloat()
                        y -= height
                        drawRect(seriesColors[colorIndex], Offset(slot * index + (slot - barWidth) / 2, y), Size(barWidth, height))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 22.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            val dayFormat = remember { DateTimeFormatter.ofPattern("MMM d") }
            val labels = if (buckets.first().hour != null) listOf("00:00", "12:00", "23:00") else listOf(
                window.start.format(dayFormat), buckets[buckets.size / 2].window.start.format(dayFormat), window.end.format(dayFormat)
            ).distinct()
            labels.forEach { label -> Text(label, style = axisLabel, color = colors.onSurfaceVariant) }
        }
        Surface(shape = RoundedCornerShape(8.dp), color = colors.surfaceVariant) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(selectedBucket.label(), style = MaterialTheme.typography.titleSmall)
                Text(selectedBucket.detail(metric), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = selected > 0, onClick = { selectedIndex = selected - 1 }) { Text("Previous interval") }
                    TextButton(enabled = selected < buckets.lastIndex, onClick = { selectedIndex = selected + 1 }) { Text("Next interval") }
                }
            }
        }
    }
}

private fun UsageBucket.values(metric: UsageMetric): List<Double> = if (metric == UsageMetric.TOKENS) {
    listOf(summary.usage.inputTokens.toDouble(), summary.usage.outputTokens.toDouble())
} else listOf(summary.successful.toDouble(), summary.failed.toDouble(), summary.cancelled.toDouble())

private fun UsageBucket.label(): String = if (hour == null) window.dateLabel(withYear = false)
else "${window.dateLabel(withYear = false)} · ${hour.toString().padStart(2, '0')}:00"

private fun UsageBucket.detail(metric: UsageMetric): String {
    val usage = summary.usage
    if (usage.requests == 0) return "No requests"
    return when (metric) {
        UsageMetric.TOKENS -> {
            val input = if (usage.unknownInput == usage.requests) "—" else usageNumber(usage.inputTokens)
            val output = if (usage.unknownOutput == usage.requests) "—" else usageNumber(usage.outputTokens)
            "Input $input · Output $output" + if (summary.incomplete > 0) " · Partial counts" else ""
        }
        UsageMetric.REQUESTS -> "${usageNumber(summary.successful)} completed · ${usageNumber(summary.failed)} failed · ${usageNumber(summary.cancelled)} cancelled"
    }
}

@Composable
private fun UsageByModel(
    entries: List<RequestActivity>,
    metric: UsageMetric,
    tint: Color,
    modelLabels: Map<String, String>,
    onModel: (String) -> Unit
) {
    val values = remember(entries, metric) {
        entries.groupBy { it.modelKey }.map { (model, requests) ->
            model to if (metric == UsageMetric.TOKENS) requestUsage(requests).reportedTokens else requests.size.toLong()
        }.filter { it.second > 0 }.sortedByDescending { it.second }
    }
    if (values.isEmpty()) return
    val peak = values.first().second.toDouble()
    val colors = MaterialTheme.colorScheme
    UsagePanel {
        Text("Top models", style = MaterialTheme.typography.titleMedium)
        Text(if (metric == UsageMetric.TOKENS) "By reported tokens" else "By request count",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        values.take(5).forEach { (model, value) ->
            val label = modelLabels.getValue(model)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable(onClickLabel = "Filter to $label") { onModel(model) }
                .padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(usageNumber(value), style = MaterialTheme.typography.labelMedium)
                }
                Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(colors.surfaceVariant)) {
                    Box(Modifier.fillMaxWidth((value / peak).toFloat()).fillMaxHeight().background(tint))
                }
            }
        }
    }
}

internal fun usageNumber(number: Number): String = NumberFormat.getIntegerInstance().format(number)

private fun compactUsageNumber(number: Long): String =
    CompactDecimalFormat.getInstance(Locale.getDefault(), CompactDecimalFormat.CompactStyle.SHORT).format(number)
