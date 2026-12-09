package com.relaychat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.relaychat.UsageBudgetNotifications
import com.relaychat.data.ModelTokenRates
import com.relaychat.data.RequestActivity
import com.relaychat.data.RequestSource
import com.relaychat.data.SpendEstimate
import com.relaychat.data.UsageSpendPreferences
import com.relaychat.data.UsageSpendStore
import com.relaychat.data.estimateSpend
import com.relaychat.data.hasTextSpend
import com.relaychat.data.parseSpendDecimal
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Currency

internal enum class SpendGroup(val label: String, val singular: String) {
    CHAT("Chats", "Chat"), SCHEDULE("Schedules", "Schedule");

    fun includes(entry: RequestActivity): Boolean = entry.hasTextSpend &&
        ((entry.source == RequestSource.SCHEDULED_PROMPT) == (this == SCHEDULE))

    fun id(entry: RequestActivity): String? = when (this) {
        CHAT -> entry.conversationId
        SCHEDULE -> entry.scheduleId
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UsageSpendSummary(
    entries: List<RequestActivity>,
    todayEntries: List<RequestActivity>,
    models: Map<String, String>,
    preferences: UsageSpendPreferences,
    store: UsageSpendStore
) {
    val context = LocalContext.current
    val estimate = remember(entries, preferences.rates) { estimateSpend(entries, preferences.rates) }
    val today = remember(todayEntries, preferences.rates) { estimateSpend(todayEntries, preferences.rates) }
    var choosingRate by rememberSaveable { mutableStateOf(false) }
    var editingModel by rememberSaveable { mutableStateOf<String?>(null) }
    var editingBudget by rememberSaveable { mutableStateOf(false) }
    var notifications by remember(context) { mutableStateOf(UsageBudgetNotifications.enabled(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { notifications = UsageBudgetNotifications.enabled(context) }

    UsagePanel {
        Text("Estimated API spend", style = MaterialTheme.typography.titleMedium)
        Text(estimate.amount?.usd() ?: if (entries.any { it.hasTextSpend }) "Unavailable" else "No text requests",
            style = MaterialTheme.typography.headlineSmall)
        Text("USD estimates use current rates for retained chat replies, titles, and scheduled prompts.",
            style = MaterialTheme.typography.bodySmall)
        SpendCoverage(estimate)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { choosingRate = true }) { Text("Model rates") }
            TextButton(onClick = { editingBudget = true }) { Text("Daily budget") }
        }
        preferences.dailyBudget?.let { budget ->
            val amount = today.amount
            val reached = amount != null && amount >= budget
            val progress = amount?.let { "${it.usd()} of ${budget.usd()}" } ?: "Estimate unavailable · ${budget.usd()} budget"
            Text("Today across all text requests · $progress", style = MaterialTheme.typography.bodyMedium,
                color = if (reached) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            if (reached) Text("Daily budget reached", color = MaterialTheme.colorScheme.error)
            SpendCoverage(today)
            if (!notifications) {
                Text("Enable notifications for budget alerts outside ChatDeck.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { context.startActivity(UsageBudgetNotifications.settingsIntent(context)) }) {
                    Text("Notification settings")
                }
            }
        }
    }

    if (choosingRate) {
        ModelRatesPicker(models, preferences.rates, onDismiss = { choosingRate = false }) {
            choosingRate = false
            editingModel = it
        }
    }
    editingModel?.let { key ->
        ModelRatesEditor(models[key] ?: key, preferences.rates[key], onDismiss = { editingModel = null }) { rate ->
            store.setRates(key, rate)
            editingModel = null
        }
    }
    if (editingBudget) {
        BudgetEditor(preferences.dailyBudget, onDismiss = { editingBudget = false }) { budget ->
            store.setDailyBudget(budget)
            editingBudget = false
        }
    }
}

private data class SpendGroupRow(val id: String, val title: String, val estimate: SpendEstimate)

internal fun LazyListScope.spendBreakdown(
    entries: List<RequestActivity>,
    group: SpendGroup,
    titles: Map<String, String>,
    rates: Map<String, ModelTokenRates>,
    onGroup: (SpendGroup) -> Unit
) {
    val byId = entries.filter(group::includes).groupBy(group::id)
    val rows = byId.mapNotNull { (id, requests) ->
        id?.let { SpendGroupRow(it, titles[it] ?: "${group.singular} ${it.take(8)}", estimateSpend(requests, rates)) }
    }.sortedWith(compareByDescending<SpendGroupRow> { it.estimate.amount }.thenBy { it.title })
    item("spend-breakdown") {
        Column {
            Text("Spend by chat or schedule", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SpendGroup.entries.forEach { choice ->
                    FilterChip(group == choice, { onGroup(choice) }, label = { Text(choice.label) })
                }
            }
            if (rows.isEmpty()) {
                Text("No linked ${group.label.lowercase()} in this range.", style = MaterialTheme.typography.bodySmall)
            }
            val unlinked = byId[null].orEmpty().size
            if (unlinked > 0) {
                Text("${usageNumber(unlinked)} without a saved ${group.singular.lowercase()} link",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    items(rows, key = { "spend-${group.name}-${it.id}" }) { row ->
        UsagePanel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(row.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(row.estimate.amount?.usd() ?: "Unavailable", style = MaterialTheme.typography.labelMedium)
            }
            SpendCoverage(row.estimate)
        }
    }
}

@Composable
private fun SpendCoverage(estimate: SpendEstimate) {
    val missing = buildList {
        if (estimate.missingRates > 0) add("${usageNumber(estimate.missingRates)} without rates")
        if (estimate.missingTokens > 0) add("${usageNumber(estimate.missingTokens)} without full token counts")
    }
    if (missing.isNotEmpty()) {
        Text(missing.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ModelRatesPicker(
    models: Map<String, String>,
    rates: Map<String, ModelTokenRates>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    var search by rememberSaveable { mutableStateOf("") }
    val choices = remember(models, rates, search) {
        (rates.keys.associateWith { it } + models).entries
            .filter { it.value.contains(search.trim(), ignoreCase = true) }
            .sortedWith(compareByDescending<Map.Entry<String, String>> { it.key in rates }.thenBy { it.value.lowercase() })
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Model rates") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Search models") })
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(choices, key = { it.key }) { (key, label) ->
                        TextButton({ onSelect(key) }, Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(label)
                                rates[key]?.let {
                                    Text("${it.input.usd()} input · ${it.output.usd()} output per million tokens",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                if (choices.isEmpty()) {
                    Text(if (models.isEmpty() && rates.isEmpty()) "Choose a model in chat or load a provider’s catalog."
                        else "No matching models.")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun ModelRatesEditor(
    label: String,
    existing: ModelTokenRates?,
    onDismiss: () -> Unit,
    onSave: (ModelTokenRates?) -> Unit
) {
    var input by rememberSaveable { mutableStateOf(existing?.input?.toPlainString().orEmpty()) }
    var output by rememberSaveable { mutableStateOf(existing?.output?.toPlainString().orEmpty()) }
    val inputRate = parseSpendDecimal(input)
    val outputRate = parseSpendDecimal(output)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit model rates") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label)
                Text("USD per million tokens. Enter 0 for a free rate.")
                SpendField("Input tokens", input, { input = it })
                SpendField("Output tokens", output, { output = it })
                if (existing != null) TextButton(onClick = { onSave(null) }) { Text("Remove rates") }
            }
        },
        confirmButton = {
            TextButton(enabled = inputRate != null && outputRate != null, onClick = {
                if (inputRate != null && outputRate != null) onSave(ModelTokenRates(inputRate, outputRate))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun BudgetEditor(existing: BigDecimal?, onDismiss: () -> Unit, onSave: (BigDecimal?) -> Unit) {
    var amount by rememberSaveable { mutableStateOf(existing?.toPlainString().orEmpty()) }
    val budget = parseSpendDecimal(amount)?.takeIf { it.signum() > 0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Daily budget alert") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Get one alert per day when estimated spend reaches this amount. Requests continue normally.")
                SpendField("Daily budget (USD)", amount, { amount = it }, isBudget = true)
                if (existing != null) TextButton(onClick = { onSave(null) }) { Text("Turn off") }
            }
        },
        confirmButton = { TextButton(enabled = budget != null, onClick = { onSave(budget) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SpendField(label: String, value: String, onChange: (String) -> Unit, isBudget: Boolean = false) {
    val parsed = parseSpendDecimal(value)
    val invalid = value.isNotBlank() && (parsed == null || (isBudget && parsed.signum() <= 0))
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = invalid,
        supportingText = if (invalid) {
            { Text(if (isBudget) "Enter a positive amount." else "Enter a nonnegative decimal rate.") }
        } else null)
}

private val smallestDisplayedAmount = BigDecimal("0.000001")

private fun BigDecimal.usd(): String {
    val formatter = NumberFormat.getCurrencyInstance().apply {
        currency = Currency.getInstance("USD")
        maximumFractionDigits = 6
        minimumFractionDigits = 2
    }
    return if (signum() > 0 && this < smallestDisplayedAmount) "< ${formatter.format(smallestDisplayedAmount)}"
    else formatter.format(this)
}
