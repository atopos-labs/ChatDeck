package com.relaychat.ui

import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.relaychat.data.ChatModel
import com.relaychat.data.Provider
import com.relaychat.data.RequestActivity
import com.relaychat.data.RequestActivityStore
import com.relaychat.data.RequestFailure
import com.relaychat.data.RequestSource
import com.relaychat.data.RequestStatus
import com.relaychat.data.UsageSpendStore
import com.relaychat.data.UsageWindow
import com.relaychat.data.estimateSpend
import com.relaychat.data.hasTextSpend
import com.relaychat.data.localTime
import com.relaychat.data.modelKey
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.text.NumberFormat

private enum class UsageRange(val label: String) {
    TODAY("Today"), WEEK("7 days"), MONTH("30 days"), ALL("All retained requests"), CUSTOM("Custom")
}

private enum class UsageTab(val label: String) { OVERVIEW("Overview"), SPEND("Spend"), REQUESTS("Requests") }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RequestActivityScreen(
    onBack: () -> Unit,
    providerLabels: Map<String, String> = emptyMap(),
    conversationTitles: Map<String, String> = emptyMap(),
    scheduleTitles: Map<String, String> = emptyMap(),
    availableModels: List<ChatModel> = emptyList(),
    spendLaunch: Int = 0,
    onOpenChat: (String) -> Unit = {},
    onOpenSchedule: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val store = remember(context) { RequestActivityStore.get(context) }
    val exporter: UsageCsvExport = viewModel()
    val createCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        exporter.save(uri, context.contentResolver)
    }
    val entries by store.entries.collectAsStateWithLifecycle()
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    var range by rememberSaveable { mutableStateOf(UsageRange.WEEK) }
    var customStart by rememberSaveable { mutableLongStateOf(today.minusDays(6).toEpochDay()) }
    var customEnd by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    var filtersOpen by rememberSaveable { mutableStateOf(false) }
    var showDates by rememberSaveable { mutableStateOf(false) }
    var model by rememberSaveable { mutableStateOf<String?>(null) }
    var source by rememberSaveable { mutableStateOf<RequestSource?>(null) }
    var status by rememberSaveable { mutableStateOf<RequestStatus?>(null) }
    var failure by rememberSaveable { mutableStateOf<RequestFailure?>(null) }
    var tab by rememberSaveable(spendLaunch) {
        mutableStateOf(if (spendLaunch > 0) UsageTab.SPEND else UsageTab.OVERVIEW)
    }
    var spendGroup by rememberSaveable { mutableStateOf(SpendGroup.CHAT) }
    val listState = rememberLazyListState()

    val allStart = remember(entries, today, zone) {
        entries.minOfOrNull { it.localTime(zone).toLocalDate() }?.coerceAtMost(today) ?: today
    }
    val window = when (range) {
        UsageRange.TODAY -> UsageWindow(today, today)
        UsageRange.WEEK -> UsageWindow(today.minusDays(6), today)
        UsageRange.MONTH -> UsageWindow(today.minusDays(29), today)
        UsageRange.ALL -> UsageWindow(allStart, today)
        UsageRange.CUSTOM -> UsageWindow(LocalDate.ofEpochDay(customStart), LocalDate.ofEpochDay(customEnd))
    }
    val modelLabels = remember(entries, providerLabels) {
        entries.associate { entry -> entry.modelKey to "${entry.model} · ${entry.providerLabel(providerLabels)}" }
    }
    val models = remember(modelLabels) { modelLabels.keys.sortedBy { modelLabels.getValue(it).lowercase() } }
    val selectedModelLabel = model?.let { modelLabels[it] ?: "Unavailable model" }
    val filtered = remember(entries, window, zone, model, source, status, failure) {
        window.filter(entries, zone, model, source, status, failure)
    }
    val activeFilters = listOfNotNull(selectedModelLabel, source?.label, status?.label, failure?.label)
    val spendStore = remember(context) { UsageSpendStore.get(context) }
    val spendPreferences by spendStore.preferences.collectAsStateWithLifecycle()
    val priceRefresh by spendStore.refresh.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val includeAnonRouter = remember(entries, availableModels) {
        entries.any { it.provider == Provider.ANONROUTER.name } || availableModels.any { it.provider == Provider.ANONROUTER }
    }
    LaunchedEffect(tab, includeAnonRouter) {
        if (tab != UsageTab.OVERVIEW) spendStore.refreshPrices(includeAnonRouter = includeAnonRouter)
    }
    val spendModels = remember(availableModels, entries, modelLabels) {
        availableModels.associate { it.modelKey to "${it.id} · ${it.provider.label}" } +
            entries.asSequence().filter { it.hasTextSpend && it.provider != "Unknown" && it.model != "Unknown" }
                .associate { it.modelKey to modelLabels.getValue(it.modelKey) }
    }
    val todayEntries = remember(entries, today, zone) { UsageWindow(today, today).filter(entries, zone) }

    Column(Modifier.fillMaxSize()) {
        PageHeader("Usage & request log", onBack) {
            GlyphButton(GlyphShape.EXPORT, "Export CSV",
                { exporter.choose(filtered, window, zone) { createCsv.launch(it) } },
                enabled = filtered.isNotEmpty() && !exporter.exporting)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val tabs: @Composable () -> Unit = {
                UsageTab.entries.forEach { choice ->
                    Tab(selected = tab == choice, onClick = {
                        if (tab != choice) {
                            tab = choice
                            scope.launch { listState.scrollToItem(0) }
                        }
                    }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(choice.label, modifier = Modifier.padding(horizontal = 4.dp),
                            style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    }
                }
            }
            if (maxWidth / LocalDensity.current.fontScale < 288.dp) {
                PrimaryScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 0.dp,
                    containerColor = MaterialTheme.colorScheme.background, tabs = tabs)
            } else {
                PrimaryTabRow(selectedTabIndex = tab.ordinal, containerColor = MaterialTheme.colorScheme.background, tabs = tabs)
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).enterOnChange(tab),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item("filters") {
                Column(Modifier.animateContentSize(tween(CONTENT_MOTION_MS)), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        UsageFilter(range.label, UsageRange.entries,
                            { if (it == UsageRange.CUSTOM) "Custom dates" else it.label },
                            icon = GlyphShape.CALENDAR) {
                            if (it == UsageRange.CUSTOM) showDates = true else range = it
                        }
                        OutlinedButton(onClick = { filtersOpen = !filtersOpen },
                            modifier = Modifier.semantics { stateDescription = if (filtersOpen) "Expanded" else "Collapsed" }) {
                            ActionLabel(GlyphShape.FILTER, if (activeFilters.isEmpty()) "Filters" else "Filters (${activeFilters.size})")
                        }
                    }
                    Text("${window.dateLabel()} · ${compactNumber(filtered.size)} ${if (filtered.size == 1) "request" else "requests"}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (filtersOpen) {
                        UsageFilter(selectedModelLabel ?: "All models", listOf(null) + models,
                            { it?.let(modelLabels::getValue) ?: "All models" }, Modifier.fillMaxWidth(), GlyphShape.LAYERS) { model = it }
                        UsageFilter(source?.label ?: "All sources", listOf(null) + RequestSource.entries,
                            { it?.label ?: "All sources" }, Modifier.fillMaxWidth(), GlyphShape.ACTIVITY) { source = it }
                        UsageFilter(status?.label ?: "All outcomes", listOf(null) + RequestStatus.entries,
                            { it?.label ?: "All outcomes" }, Modifier.fillMaxWidth(), GlyphShape.CHECK) {
                            status = it
                            if (it != RequestStatus.ERROR) failure = null
                        }
                        if (status == RequestStatus.ERROR) {
                            UsageFilter(failure?.label ?: "All failure reasons", listOf(null) + RequestFailure.entries,
                                { it?.label ?: "All failure reasons" }, Modifier.fillMaxWidth(), GlyphShape.FILTER) { failure = it }
                        }
                        if (range != UsageRange.WEEK || activeFilters.isNotEmpty()) {
                            TextButton(onClick = {
                                range = UsageRange.WEEK
                                model = null
                                source = null
                                status = null
                                failure = null
                            }) {
                                ActionLabel(GlyphShape.RETRY, "Reset filters")
                            }
                        }
                    } else if (activeFilters.isNotEmpty()) {
                        Text(activeFilters.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    exporter.message?.let {
                        Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (entries.any { it.provider == Provider.CHATGPT.name }) item("chatgpt-usage") {
                ChatGptUsageLink("Manage ChatGPT plan usage")
            }
            if (tab == UsageTab.SPEND) {
                item("estimate") {
                    UsageSpendSummary(filtered, todayEntries, spendModels, spendPreferences, priceRefresh, spendStore,
                        onRefresh = { scope.launch { spendStore.refreshPrices(force = true, includeAnonRouter = true) } })
                }
                spendBreakdown(
                    filtered, spendGroup, if (spendGroup == SpendGroup.CHAT) conversationTitles else scheduleTitles,
                    spendPreferences.rates, onGroup = { spendGroup = it }
                )
            } else if (filtered.isEmpty()) {
                item("empty") {
                    UsagePanel {
                        Text(when {
                            entries.isEmpty() -> "No requests recorded yet"
                            activeFilters.isNotEmpty() -> "No matching requests"
                            else -> "No requests in this range"
                        }, style = MaterialTheme.typography.titleMedium)
                        Text(if (entries.isEmpty()) "Requests appear here after you send a message or test a provider."
                            else "Choose another date range or adjust the filters.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else if (tab == UsageTab.OVERVIEW) {
                item("overview") {
                    UsageOverview(filtered, window, zone, modelLabels, onModel = { model = it })
                }
            } else {
                items(filtered) { entry ->
                    val chatId = entry.conversationId?.takeIf(conversationTitles::containsKey)
                    val scheduleId = entry.scheduleId?.takeIf(scheduleTitles::containsKey)
                    RequestLogRow(
                        entry, zone, entry.providerLabel(providerLabels),
                        cost = if (entry.hasTextSpend) estimateSpend(listOf(entry), spendPreferences.rates).amount else null,
                        sourceTitle = scheduleId?.let(scheduleTitles::get) ?: chatId?.let(conversationTitles::get),
                        onOpenChat = chatId?.let { { onOpenChat(it) } },
                        onOpenSchedule = scheduleId?.let { { onOpenSchedule(it) } }
                    )
                }
            }
            item("retention") {
                val limit = NumberFormat.getIntegerInstance().format(RequestActivityStore.MAX_ENTRIES)
                Text("This device keeps up to $limit recent requests.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (showDates) {
        UsageDatePicker(window, today, onDismiss = { showDates = false }) { next ->
            customStart = next.start.toEpochDay()
            customEnd = next.end.toEpochDay()
            range = UsageRange.CUSTOM
            showDates = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UsageDatePicker(initial: UsageWindow, today: LocalDate, onDismiss: () -> Unit, onApply: (UsageWindow) -> Unit) {
    val todayMs = today.utcMillis()
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initial.start.utcMillis().takeIf { initial.start.year in 1900..2100 },
        initialSelectedEndDateMillis = initial.end.utcMillis().takeIf { initial.start.year in 1900..2100 && initial.end.year in 1900..2100 },
        selectableDates = remember(todayMs) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= todayMs
                override fun isSelectableYear(year: Int): Boolean = year <= today.year
            }
        }
    )
    val start = state.selectedStartDateMillis
    val end = state.selectedEndDateMillis
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = MaterialTheme.colorScheme.background) {
            Column {
                PageHeader("Custom dates", onDismiss) {
                    TextButton(enabled = start != null && end != null && end <= todayMs, onClick = {
                        if (start != null && end != null) onApply(UsageWindow(start.utcDate(), end.utcDate()))
                    }) { Text("Apply") }
                }
                DateRangePicker(state, modifier = Modifier.weight(1f), title = null)
            }
        }
    }
}

@Composable
private fun <T> UsageFilter(selected: String, options: List<T>, label: (T) -> String, modifier: Modifier = Modifier, icon: GlyphShape, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { expanded = true },
            contentPadding = PaddingValues(horizontal = 10.dp)) {
            Glyph(icon, MaterialTheme.colorScheme.primary, 18.dp)
            Text(selected, Modifier.padding(horizontal = 6.dp).weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Glyph(GlyphShape.DOWN, MaterialTheme.colorScheme.onSurfaceVariant, 14.dp)
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(label(option)) }, onClick = { expanded = false; onSelect(option) })
            }
        }
    }
}

@Composable
internal fun UsagePanel(content: @Composable () -> Unit) {
    Surface(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) { content() }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun RequestLogRow(
    entry: RequestActivity, zone: ZoneId, providerLabel: String, sourceTitle: String?,
    cost: BigDecimal?,
    onOpenChat: (() -> Unit)?, onOpenSchedule: (() -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val date = entry.localTime(zone).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(entry.model, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(entry.status.label, style = MaterialTheme.typography.labelMedium,
                color = if (entry.status == RequestStatus.ERROR) colors.error else colors.onSurfaceVariant)
        }
        Text("$providerLabel · ${entry.source.label} · $date", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        sourceTitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (entry.status == RequestStatus.ERROR) {
            Text((entry.failure ?: RequestFailure.OTHER).label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        val input = entry.inputTokens?.let(::compactNumber) ?: "unavailable"
        val output = entry.outputTokens?.let(::compactNumber) ?: "unavailable"
        val elapsed = if (entry.elapsedMs < 1000) "${entry.elapsedMs} ms"
        else String.format(LocalConfiguration.current.locales[0], "%.1f s", entry.elapsedMs / 1000.0)
        Text("Input $input · Output $output · $elapsed", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        if (cost != null) {
            val label = if (entry.reportedCostUsd != null) "Provider charge" else "Estimated cost"
            Text("$label ${cost.usd()}", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
        if (onOpenChat != null || onOpenSchedule != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                onOpenChat?.let { TextButton(onClick = it) { Text("Open chat") } }
                onOpenSchedule?.let { TextButton(onClick = it) { Text("Open schedule") } }
            }
        }
        HorizontalDivider(Modifier.padding(top = 6.dp), color = colors.outlineVariant)
    }
}

private fun RequestActivity.providerLabel(customLabels: Map<String, String>): String =
    customLabels[provider] ?: Provider.entries.firstOrNull { it.name.equals(provider, ignoreCase = true) }?.label
        ?: if (provider.startsWith("custom_") || provider.startsWith("custom-")) "Removed custom provider" else provider

private val RequestStatus.label: String
    get() = when (this) {
        RequestStatus.SUCCESS -> "Completed"
        RequestStatus.ERROR -> "Failed"
        RequestStatus.CANCELLED -> "Cancelled"
    }

private val RequestSource.label: String
    get() = when (this) {
        RequestSource.CHAT -> "Chat replies"
        RequestSource.TITLE -> "Chat titles"
        RequestSource.TEST -> "Connection tests"
        RequestSource.SCHEDULED_PROMPT -> "Scheduled prompts"
        RequestSource.IMAGE -> "Image generation"
        RequestSource.COMPACTION -> "Chat compaction"
    }

internal fun UsageWindow.dateLabel(withYear: Boolean = true): String {
    val formatter = DateTimeFormatter.ofPattern(if (withYear) "MMM d, uuuu" else "MMM d")
    if (start == end) return start.format(formatter)
    val startFormatter = if (withYear && start.year == end.year) DateTimeFormatter.ofPattern("MMM d") else formatter
    return "${start.format(startFormatter)} – ${end.format(formatter)}"
}

private fun LocalDate.utcMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun Long.utcDate(): LocalDate = Instant.ofEpochMilli(this).atOffset(ZoneOffset.UTC).toLocalDate()
