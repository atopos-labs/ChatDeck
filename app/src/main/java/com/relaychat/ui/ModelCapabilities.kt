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
import androidx.compose.ui.unit.dp
import com.relaychat.data.ChatModel
import com.relaychat.data.ModelCapability
import com.relaychat.data.ModelModality
import com.relaychat.data.supportsAttachmentInput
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

internal enum class ModelListFilter(val label: String, val capability: ModelCapability? = null) {
    IMAGES("Images"),
    REASONING("Reasoning", ModelCapability.REASONING),
    TOOLS("Tools", ModelCapability.TOOLS),
    FAVORITES("Favorites");

    val mask: Int get() = 1 shl ordinal

    fun isActive(filters: Int): Boolean = filters and mask != 0
}

internal fun ChatModel.isImageReady(providerConfigured: Boolean, catalogOnly: Boolean): Boolean =
    provider.enabled && providerConfigured && !catalogOnly && supportsAttachmentInput(ModelModality.IMAGE)

internal fun ChatModel.reportsImageInput(): Boolean =
    catalogInfo?.inputs.orEmpty().any { it.equals("image", ignoreCase = true) }

internal fun ChatModel.matchesModelFilters(
    filters: Int, favorite: Boolean, providerConfigured: Boolean, catalogOnly: Boolean, managing: Boolean
): Boolean = ModelListFilter.entries.all { filter ->
    !filter.isActive(filters) || when (filter) {
        ModelListFilter.IMAGES -> isImageReady(providerConfigured, catalogOnly) ||
            managing && (reportsImageInput() || !catalogOnly && supportsAttachmentInput(ModelModality.IMAGE))
        ModelListFilter.FAVORITES -> favorite
        ModelListFilter.REASONING, ModelListFilter.TOOLS -> capabilitySource(filter.capability) != null
    }
}

internal fun ChatModel.pickerFeatureBadges(): List<String> = ModelListFilter.entries.mapNotNull { filter ->
    capabilitySource(filter.capability)?.let { source -> "${filter.label} · $source" }
}

private fun ChatModel.capabilitySource(capability: ModelCapability?): String? = when {
    capability == null -> null
    hasSettingsOverride && capability !in settings.capabilities -> null
    capability in catalogInfo?.capabilities.orEmpty() -> "Reported"
    capability in settings.capabilities -> "Configured"
    else -> null
}

internal fun ChatModel.modelSummaryBadges(includePickerCapabilities: Boolean = false): List<String> = buildList {
    val info = catalogInfo
    info?.inputs?.takeIf { it.isNotEmpty() }?.let { add("Input · ${it.modalities()}") }
    info?.outputs?.takeIf { it.isNotEmpty() }?.let { add("Output · ${it.modalities()}") }
    addAll(reportedFeatureLabels(includeReasoningAndTools = !includePickerCapabilities))
    if (includePickerCapabilities) addAll(pickerFeatureBadges())
}

internal fun ChatModel.modelTokenSummary(): String = buildList {
    val numbers = NumberFormat.getIntegerInstance()
    catalogInfo?.contextTokens?.let { add("${numbers.format(it)} context") }
    catalogInfo?.outputTokens?.let { add("${numbers.format(it)} max output") }
}.joinToString(" · ")

@Composable
internal fun ModelProviderReport(model: ChatModel, state: ModelCatalogState) {
    val info = model.catalogInfo
    val featureLabels = model.reportedFeatureLabels()
    val numbers = NumberFormat.getIntegerInstance()
    val reported = model.modelSummaryBadges().isNotEmpty() || info?.let {
        it.contextTokens != null || it.inputTokens != null || it.outputTokens != null
    } == true
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
