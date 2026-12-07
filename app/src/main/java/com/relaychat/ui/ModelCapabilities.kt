package com.relaychat.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.relaychat.data.ChatModel
import java.text.NumberFormat

private fun List<String>.modalities() = joinToString { value ->
    value.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelCapabilityBadges(labels: List<String>) {
    if (labels.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        labels.forEach { label ->
            Surface(
                shape = RoundedCornerShape(6.dp), color = colors.surfaceContainerLowest,
                border = BorderStroke(1.dp, colors.outlineVariant)
            ) {
                Text(label, Modifier.padding(horizontal = 7.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

internal fun ChatModel.modelSummaryBadges(): List<String> = buildList {
    val info = catalogInfo
    info?.inputs?.takeIf { it.isNotEmpty() }?.let { add("Input · ${it.modalities()}") }
    info?.outputs?.takeIf { it.isNotEmpty() }?.let { add("Output · ${it.modalities()}") }
    addAll(reportedFeatureLabels())
}

internal fun ChatModel.modelTokenSummary(): String = buildList {
    val numbers = NumberFormat.getIntegerInstance()
    catalogInfo?.contextTokens?.let { add("${numbers.format(it)} context") }
    catalogInfo?.outputTokens?.let { add("${numbers.format(it)} max output") }
}.joinToString(" · ")

@Composable
internal fun ModelProviderReport(model: ChatModel, state: ModelCatalogState, description: String?, compactDescription: Boolean) {
    val info = model.catalogInfo
    val featureLabels = model.reportedFeatureLabels()
    val numbers = NumberFormat.getIntegerInstance()
    val reported = model.modelSummaryBadges().isNotEmpty() || info?.let {
        it.contextTokens != null || it.inputTokens != null || it.outputTokens != null
    } == true
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (description != null) {
            Text("About this model", style = MaterialTheme.typography.titleSmall)
            Text(description, style = MaterialTheme.typography.bodyMedium,
                maxLines = if (compactDescription) 3 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        }
        Text("Provider capabilities", style = MaterialTheme.typography.titleSmall)
        if (!reported) {
            Text(model.reportedCapabilities(state), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            if (state == ModelCatalogState.UNAVAILABLE) {
                Text("Last known capabilities", style = MaterialTheme.typography.bodySmall)
            }
            info?.inputs?.takeIf { it.isNotEmpty() }?.let { ModelFact("Inputs", it.modalities()) }
            info?.outputs?.takeIf { it.isNotEmpty() }?.let { ModelFact("Outputs", it.modalities()) }
            if (featureLabels.isNotEmpty()) ModelCapabilityBadges(featureLabels)
            info?.contextTokens?.let { ModelFact("Context window", "${numbers.format(it)} tokens") }
            info?.inputTokens?.let { ModelFact("Max input", "${numbers.format(it)} tokens") }
            info?.outputTokens?.let { ModelFact("Max output", "${numbers.format(it)} tokens") }
        }
    }
}

@Composable
internal fun ModelFact(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(0.42f), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(0.58f), style = MaterialTheme.typography.bodyMedium)
    }
}
