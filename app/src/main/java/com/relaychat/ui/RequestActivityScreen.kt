package com.relaychat.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.relaychat.data.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun RequestActivityScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { RequestActivityStore.get(context) }
    val entries by store.entries.collectAsStateWithLifecycle()
    var range by rememberSaveable { mutableStateOf("Last 7 days") }
    var model by rememberSaveable { mutableStateOf("All models") }
    var source by rememberSaveable { mutableStateOf("All sources") }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val start = when (range) {
        "Today" -> today
        "Last 7 days" -> today.minusDays(6)
        "Last 30 days" -> today.minusDays(29)
        else -> null
    }
    val filtered = entries.filter {
        val day = Instant.ofEpochMilli(it.timestampMs).atZone(zone).toLocalDate()
        (start == null || (!day.isBefore(start) && !day.isAfter(today))) &&
            (model == "All models" || "${it.provider} / ${it.model}" == model) &&
            (source == "All sources" || it.source.name == source)
    }
    val usage = requestUsage(filtered)
    val days = filtered.groupBy { Instant.ofEpochMilli(it.timestampMs).atZone(zone).toLocalDate() }
        .toSortedMap(compareByDescending { it }).entries.take(14)
    Column(Modifier.fillMaxSize()) {
        PageHeader("Usage & request log", onBack)
        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text("Last ${RequestActivityStore.MAX_ENTRIES} requests retained on this device. Totals cover retained history only.",
                    style = MaterialTheme.typography.bodySmall)
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActivityFilter(range, listOf("Today", "Last 7 days", "Last 30 days", "All retained")) { range = it }
                    ActivityFilter(source, listOf("All sources") + RequestSource.entries.map { it.name }) { source = it }
                }
                ActivityFilter(model, listOf("All models") + entries.map { "${it.provider} / ${it.model}" }.distinct().sorted()) { model = it }
            }
            item {
                Text("${usage.requests} requests", style = MaterialTheme.typography.titleMedium)
                Text("Input: ${usage.inputTokens} reported · ${usage.unknownInput} unknown")
                Text("Output: ${usage.outputTokens} reported · ${usage.unknownOutput} unknown")
            }
            item {
                Text("Daily trend", style = MaterialTheme.typography.titleMedium)
                Text("Most recent 14 days with requests · reported tokens only", style = MaterialTheme.typography.bodySmall)
                if (days.isEmpty()) Text("No requests in this selection.")
                days.forEach { (day, requests) ->
                    val total = requestUsage(requests)
                    Text("$day  ·  ${total.requests} requests  ·  ${total.inputTokens} in / ${total.outputTokens} out" +
                        if (total.unknownInput + total.unknownOutput > 0) "  ·  incomplete" else "",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            item { Text("Request history", style = MaterialTheme.typography.titleMedium) }
            items(filtered) { entry ->
                HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${entry.provider} / ${entry.model}", style = MaterialTheme.typography.titleSmall)
                    val date = Instant.ofEpochMilli(entry.timestampMs).atZone(zone)
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                    Text("$date · ${entry.source.name.lowercase()} · ${entry.status.name.lowercase()} · ${entry.elapsedMs} ms",
                        style = MaterialTheme.typography.bodySmall)
                    Text("Input: ${entry.inputTokens?.toString() ?: "unknown"} · Output: ${entry.outputTokens?.toString() ?: "unknown"}",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ActivityFilter(selected: String, options: List<String>, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text(selected, maxLines = 1) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { onSelect(option); expanded = false })
            }
        }
    }
}
