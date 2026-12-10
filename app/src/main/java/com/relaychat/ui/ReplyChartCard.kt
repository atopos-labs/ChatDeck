package com.relaychat.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.relaychat.data.ReplyChart
import com.relaychat.data.ReplyChartType
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun ReplyChartCard(chart: ReplyChart, animate: Boolean) {
    val colors = MaterialTheme.colorScheme
    var selected by rememberSaveable(chart) { mutableIntStateOf(-1) }
    var showData by rememberSaveable(chart) { mutableStateOf(false) }
    var hasAppeared by rememberSaveable(chart) { mutableStateOf(false) }
    val shouldAnimate = motionEnabled() && animate
    val progress = remember(chart) { Animatable(if (shouldAnimate && !hasAppeared) 0f else 1f) }
    LaunchedEffect(progress) {
        hasAppeared = true
        if (progress.value < 1f) progress.animateTo(1f, tween(380, easing = FastOutSlowInEasing))
    }

    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerLow
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(chart.title, style = MaterialTheme.typography.titleMedium)
            if (chart.unit.isNotEmpty()) {
                Text(chart.unit, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            ReplyPlot(chart, selected, progress) { selected = it }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val point = chart.points.getOrNull(selected)
                Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                    if (point != null) {
                        Text(point.label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        Text(chart.displayValue(selected), style = MaterialTheme.typography.labelLarge)
                    } else {
                        Text("Tap the chart for values", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                TextButton(onClick = { showData = true }) { Text("View data") }
            }
        }
    }
    if (showData) {
        AlertDialog(
            onDismissRequest = { showData = false },
            title = { Text(chart.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    chart.points.forEachIndexed { index, point ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(point.label, Modifier.weight(1f))
                            Text(chart.displayValue(index), Modifier.weight(1f), textAlign = TextAlign.End)
                        }
                        if (index != chart.points.lastIndex) HorizontalDivider()
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showData = false }) { Text("Done") } }
        )
    }
}

private fun ReplyChart.displayValue(index: Int): String =
    listOf(points[index].value.toPlainString(), unit).filter { it.isNotEmpty() }.joinToString(" ")

@Composable
private fun ReplyPlot(chart: ReplyChart, selected: Int, progress: Animatable<Float, *>, onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant)
    val bars = chart.type == ReplyChartType.BAR
    val scale = remember(chart) { ChartScale(chart) }
    val maxAxisLabelWidth = with(density) { 92.dp.roundToPx() }
    val ticks = remember(scale, labelStyle, measurer, maxAxisLabelWidth) {
        val labels = scale.ticks.map { (value, _) ->
            if (value.abs() >= BigDecimal.valueOf(1_000)) compactNumber(value)
            else value.toPlainString().takeIf { it.length <= 8 } ?: value.round(MathContext(4)).toString()
        }
        val occurrences = labels.groupingBy { it }.eachCount()
        scale.ticks.mapIndexed { index, (value, fraction) ->
            val label = labels[index].takeIf { occurrences[it] == 1 } ?: value.toPlainString()
            fraction to measurer.measure(label, labelStyle, overflow = TextOverflow.Ellipsis, maxLines = 1,
                constraints = Constraints(maxWidth = maxAxisLabelWidth))
        }
    }
    val inset = with(density) { 8.dp.toPx() }
    val labelHeight = ticks.first().second.size.height
    val left = ticks.maxOf { it.second.size.width } + inset
    val kind = if (bars) "Bar chart" else "Line chart"
    Canvas(
        Modifier.fillMaxWidth().height(210.dp)
            .semantics { contentDescription = "$kind, ${chart.title}" }
            .pointerInput(chart, left, inset) {
                detectTapGestures { tap ->
                    val plotWidth = size.width - left - inset
                    if (plotWidth <= 0f || tap.x < left || tap.x > size.width - inset) return@detectTapGestures
                    val fraction = (tap.x - left) / plotWidth
                    val index = if (bars) (fraction * chart.points.size).toInt()
                    else (fraction * chart.points.lastIndex).roundToInt()
                    onSelect(index.coerceIn(chart.points.indices))
                }
            }
    ) {
        val right = size.width - inset
        val top = inset + labelHeight / 2f
        val bottom = size.height - labelHeight - inset
        val width = right - left
        val height = bottom - top
        if (width <= 0f || height <= 0f) return@Canvas
        val stepWidth = width / if (bars) chart.points.size else chart.points.lastIndex
        fun x(index: Int) = left + stepWidth * (index + if (bars) 0.5f else 0f)
        fun y(fraction: Float) = bottom - height * fraction
        val fill = progress.value
        for ((fraction, label) in ticks) {
            val y = y(fraction)
            drawLine(colors.outlineVariant, Offset(left, y), Offset(right, y), 1.dp.toPx())
            drawText(label, topLeft = Offset(left - inset - label.size.width, y - label.size.height / 2f))
        }
        val labelCount = minOf(chart.points.size, (width / 64.dp.toPx()).toInt().coerceIn(2, 5))
        val labelWidth = (width / labelCount).roundToInt().coerceAtLeast(1)
        repeat(labelCount) { slot ->
            val index = (chart.points.lastIndex * slot.toFloat() / (labelCount - 1)).roundToInt()
            val label = measurer.measure(
                chart.points[index].label, labelStyle, maxLines = 1,
                overflow = TextOverflow.Ellipsis, constraints = Constraints(maxWidth = labelWidth)
            )
            val labelX = (x(index) - label.size.width / 2f).coerceIn(left, maxOf(left, right - label.size.width))
            drawText(label, topLeft = Offset(labelX, bottom + 4.dp.toPx()))
        }
        if (bars) {
            val zero = y(scale.zero)
            if (scale.zero in 0.001f..0.999f) {
                drawLine(colors.outline, Offset(left, zero), Offset(right, zero), 1.dp.toPx())
            }
            val barWidth = minOf(stepWidth * 0.64f, 44.dp.toPx())
            scale.positions.forEachIndexed { index, fraction ->
                val valueY = zero + (y(fraction) - zero) * fill
                drawRoundRect(
                    if (selected == -1 || index == selected) colors.primary else colors.primary.copy(alpha = 0.44f),
                    topLeft = Offset(x(index) - barWidth / 2, minOf(zero, valueY)),
                    size = Size(barWidth, abs(zero - valueY)),
                    cornerRadius = CornerRadius(4.dp.toPx())
                )
            }
        } else {
            val line = Path().apply {
                moveTo(left, y(scale.positions.first()))
                scale.positions.drop(1).forEachIndexed { index, point -> lineTo(x(index + 1), y(point)) }
            }
            clipRect(left = left - inset, right = left + width * fill + inset) {
                drawPath(line, colors.primary, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
                scale.positions.forEachIndexed { index, fraction ->
                    val center = Offset(x(index), y(fraction))
                    if (index == selected) drawCircle(colors.primaryContainer, 9.dp.toPx(), center)
                    drawCircle(colors.primary, if (index == selected) 5.dp.toPx() else 3.dp.toPx(), center)
                }
            }
        }
    }
}

private class ChartScale(chart: ReplyChart) {
    private val values = chart.points.map { it.value }
    private val low = values.min()
    private val high = values.max()
    private val bars = chart.type == ReplyChartType.BAR
    private val padding = if (low.signum() == 0) BigDecimal.ONE else low.abs().movePointLeft(1)
    private val lowerBound = when {
        bars -> minOf(low, BigDecimal.ZERO)
        low == high -> low - padding
        else -> low
    }
    private val upperBound = when {
        bars && low.signum() == 0 && high.signum() == 0 -> BigDecimal.ONE
        bars -> maxOf(high, BigDecimal.ZERO)
        low == high -> high + padding
        else -> high
    }
    private val step = axisStep(upperBound - lowerBound)
    private val minimum = lowerBound.divide(step, 0, RoundingMode.FLOOR) * step
    private val maximum = upperBound.divide(step, 0, RoundingMode.CEILING) * step
    private val range = maximum - minimum
    val ticks = (0..range.divide(step).intValueExact()).map { index ->
        val value = (minimum + step * BigDecimal.valueOf(index.toLong())).stripTrailingZeros()
        value to fraction(value)
    }
    val positions = values.map(::fraction)
    val zero = fraction(BigDecimal.ZERO)

    private fun fraction(value: BigDecimal) = ((value - minimum).toDouble() / range.toDouble()).toFloat()
}

private val axisMultipliers = listOf("1", "2", "2.5", "5", "10").map(::BigDecimal)

private fun axisStep(range: BigDecimal): BigDecimal {
    val target = range.divide(BigDecimal.valueOf(4))
    val power = target.precision() - target.scale() - 1
    return axisMultipliers.asSequence().map { it.scaleByPowerOfTen(power) }.first { it >= target }
}
