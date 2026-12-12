package com.relaychat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.relaychat.data.MessageStatus
import com.relaychat.data.ReplyMetadata
import com.relaychat.data.ReplySource
import java.text.NumberFormat

@Composable
internal fun ReplyReasoning(id: String, reasoning: String?, contentStyle: TextStyle) {
    if (reasoning.isNullOrBlank()) return
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(CONTENT_MOTION_MS), label = "Reasoning disclosure")
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Column {
        TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (expanded) "Hide reasoning" else "Show reasoning",
                    style = MaterialTheme.typography.labelSmall, color = color)
                Box(Modifier.rotate(rotation)) { Glyph(GlyphShape.DOWN, color, 12.dp) }
            }
        }
        AnimatedVisibility(visible = expanded,
            enter = expandVertically(tween(CONTENT_MOTION_MS)) + fadeIn(),
            exit = shrinkVertically(tween(CONTENT_MOTION_MS)) + fadeOut()) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                SelectionContainer {
                    Text(
                        reasoning, Modifier.fillMaxWidth().padding(12.dp),
                        style = contentStyle
                    )
                }
            }
        }
    }
}

@Composable
internal fun ReplyDetails(id: String, metadata: ReplyMetadata, status: MessageStatus) {
    val context = LocalContext.current
    val detailsColor = MaterialTheme.colorScheme.onSurfaceVariant
    var toolsExpanded by rememberSaveable(id) { mutableStateOf(false) }
    var statsExpanded by rememberSaveable(id) { mutableStateOf(false) }
    var linkError by remember { mutableStateOf(false) }
    val metrics = remember(metadata.usage, metadata.elapsedMillis, metadata.firstTextMillis, status) {
        buildList {
            metadata.usage?.inputTokens?.let { add("${number(it)} input tokens") }
            metadata.usage?.outputTokens?.let { add("${number(it)} output tokens") }
            metadata.usage?.totalTokens?.let { add("${number(it)} total tokens") }
            metadata.usage?.reasoningTokens?.let { add("${number(it)} reasoning tokens") }
            metadata.usage?.cachedTokens?.let { add("${number(it)} cached tokens") }
            metadata.usage?.cacheWriteTokens?.takeIf { it > 0 }?.let { add("${number(it)} cache write tokens") }
            metadata.usage?.reportedCostUsd?.let { add("Provider charge ${it.usd()}") }
            metadata.firstTextMillis?.let { add("First text ${duration(it)}") }
            metadata.elapsedMillis?.let { elapsed ->
                add("${duration(elapsed)} elapsed")
                if (status == MessageStatus.COMPLETE && elapsed > 0) metadata.usage?.outputTokens?.let { tokens ->
                    add("${number(tokens * 1000.0 / elapsed)} output tok/s avg")
                }
            }
        }.joinToString(" · ")
    }
    if (metadata.tools.isNotEmpty()) {
        TextButton(onClick = { toolsExpanded = !toolsExpanded }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text(if (toolsExpanded) "Hide tools" else "Tools (${metadata.tools.size})")
        }
        if (toolsExpanded) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (tool in metadata.tools) {
                val description = listOfNotNull(tool.status?.replace('_', ' '), tool.elapsedMillis?.let(::duration))
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(tool.name, style = MaterialTheme.typography.labelLarge)
                        if (description.isNotEmpty()) Text(description.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        tool.input?.let { ToolField("Input", it) }
                        tool.result?.let { ToolField("Result", it) }
                    }
                }
            }
        }
    }
    if (metadata.sources.isNotEmpty()) {
        Text("Sources", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
        for ((index, source) in metadata.sources.distinctBy { it.url }.withIndex()) {
            TextButton(
                onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, source.url.toUri()))
                        linkError = false
                    } catch (_: ActivityNotFoundException) {
                        linkError = true
                    }
                },
                contentPadding = PaddingValues(horizontal = 4.dp)
            ) {
                Text("[${index + 1}] ${source.title ?: source.url}", maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (linkError) Text("No browser is available to open this link.", color = MaterialTheme.colorScheme.error)
    }
    if (metrics.isNotEmpty() && status != MessageStatus.STREAMING) {
        val tokens = metadata.usage?.totalTokens?.let { "${compactNumber(it)} tokens" }
        val summary = listOfNotNull("Stats", tokens, metadata.usage?.reportedCostUsd?.usd(),
            metadata.elapsedMillis?.let(::duration)).joinToString(" · ")
        Column {
            Row(
                Modifier.padding(top = 2.dp)
                    .clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button, onClickLabel = if (statsExpanded) "Hide reply stats" else "Show reply stats") {
                        statsExpanded = !statsExpanded
                    }
                    .heightIn(min = 28.dp)
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    summary, Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelSmall, color = detailsColor,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Box(Modifier.rotate(if (statsExpanded) 180f else 0f)) {
                    Glyph(GlyphShape.DOWN, detailsColor, 12.dp)
                }
            }
            if (statsExpanded) {
                Text(metrics, Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelSmall, color = detailsColor)
            }
        }
    }
}

@Composable
private fun ToolField(label: String, value: String) {
    Text(label, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium)
    SelectionContainer { Text(value, style = MaterialTheme.typography.bodySmall) }
}

internal fun inlineReplyCitations(answer: String, sources: List<ReplySource>, answerOffset: Int = 0): String {
    if (sources.isEmpty()) return answer
    val numbers = sources.distinctBy { it.url }.mapIndexed { index, source -> source.url to index + 1 }.toMap()
    val anchored = sources.distinctBy { it.url to it.answerEnd }
        .filter { (it.answerEnd ?: 0) in (answerOffset + 1)..(answerOffset + answer.length) }
        .groupBy { requireNotNull(it.answerEnd) - answerOffset }
    if (anchored.isEmpty()) return answer
    return buildString {
        var offset = 0
        for ((end, citations) in anchored.toSortedMap()) {
            append(answer, offset, end)
            for (citation in citations) {
                val url = citation.url.replace("&", "&amp;").replace("<", "%3C").replace(">", "%3E")
                append(" [${numbers.getValue(citation.url)}](<$url>)")
            }
            offset = end
        }
        append(answer, offset, answer.length)
    }
}

private fun duration(millis: Long): String = if (millis < 1000) "$millis ms" else "${number(millis / 1000.0)} s"

private fun number(value: Number): String = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(value)
