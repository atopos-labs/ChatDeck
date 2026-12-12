package com.relaychat.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import com.relaychat.data.Message
import com.relaychat.data.decodeAttachments
import com.relaychat.data.decodeReplyMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

data class ExportMessage(val id: String, val role: String, val text: String, val timestamp: Long? = null, val reasoning: String? = null)
fun Message.toExportMessage() = ExportMessage(
    id, role.name.lowercase().replaceFirstChar { it.uppercase() }, exportBody(), createdAt,
    decodeReplyMetadata(replyMetadata).reasoning
)

private fun Message.exportBody(): String {
    if (attachmentData == "[]") return text
    val attachments = try {
        decodeAttachments(attachmentData)
    } catch (_: org.json.JSONException) {
        return listOf(text, "[Attachment details unavailable]").filter(String::isNotEmpty).joinToString("\n\n")
    }
    if (attachments.isEmpty()) return text
    return buildString {
        if (text.isNotEmpty()) append(text).append("\n\n")
        append("Attached files (names only)")
        for (attachment in attachments) append("\n").append(attachment.name)
    }
}

private enum class ExportFormat(val mime: String, val extension: String) { MARKDOWN("text/markdown", "md"), IMAGE("image/png", "png") }
private data class ExportRequest(val title: String, val messages: List<ExportMessage>, val timestamps: Boolean, val reasoning: Boolean, val format: ExportFormat)
private val selectedMessageIdsSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })
private const val MAX_CHARS = 1_000_000
private const val IMAGE_WIDTH = 1080
private const val IMAGE_HEIGHT_LIMIT = 8000

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatExportDialog(title: String, messages: List<ExportMessage>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedOnly by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable(stateSaver = selectedMessageIdsSaver) { mutableStateOf(emptySet()) }
    var timestamps by rememberSaveable { mutableStateOf(false) }
    var reasoning by rememberSaveable { mutableStateOf(false) }
    var format by rememberSaveable { mutableStateOf(ExportFormat.MARKDOWN) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingFile by rememberSaveable { mutableStateOf<String?>(null) }
    val saveResult: (Uri?) -> Unit = { uri ->
        val file = pendingFile?.let { File(context.cacheDir, it) }
        pendingFile = null
        if (uri == null) file?.delete()
        else if (file != null) {
            working = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        file.inputStream().use { input ->
                            context.contentResolver.openOutputStream(uri, "wt")?.use { input.copyTo(it) }
                                ?: error("Could not open the selected file for writing.")
                        }
                    }
                    onDismiss()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (e: Exception) { error = e.message ?: "Export failed." }
                finally { file.delete(); working = false }
            }
        }
    }
    val markdownLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.MARKDOWN.mime), saveResult)
    val imageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.IMAGE.mime), saveResult)
    fun request() = ExportRequest(title, if (selectedOnly) messages.filter { it.id in selected } else messages, timestamps, reasoning, format)
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text("Export chat") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !selectedOnly, onClick = { selectedOnly = false }, label = { Text("Entire chat") })
                    FilterChip(selected = selectedOnly, onClick = { selectedOnly = true }, label = { Text("Select messages") })
                }
                if (selectedOnly) LazyColumn(Modifier.heightIn(max = 200.dp)) {
                    items(messages, key = { it.id }) { message ->
                        ExportOption("${message.role}: ${message.text}", message.id in selected, maxLines = 2) { checked ->
                            selected = if (checked) selected + message.id else selected - message.id
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = format == ExportFormat.MARKDOWN, onClick = { format = ExportFormat.MARKDOWN }, label = { Text("Markdown") })
                    FilterChip(selected = format == ExportFormat.IMAGE, onClick = { format = ExportFormat.IMAGE }, label = { Text("Image") })
                }
                if (messages.any { it.timestamp != null }) ExportOption("Include timestamps", timestamps) { timestamps = it }
                if (messages.any { !it.reasoning.isNullOrBlank() }) ExportOption("Include reasoning", reasoning) { reasoning = it }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Row {
                TextButton(enabled = !working && (!selectedOnly || selected.isNotEmpty()) && messages.isNotEmpty(), onClick = {
                    val export = request()
                    working = true
                    error = null
                    scope.launch {
                        try {
                            val file = withContext(Dispatchers.IO) {
                                val bytes = renderExport(export)
                                File.createTempFile("pending-chat-", ".${export.format.extension}", context.cacheDir).also { it.writeBytes(bytes) }
                            }
                            pendingFile = file.name
                            if (export.format == ExportFormat.MARKDOWN) markdownLauncher.launch("chat-export.md")
                            else imageLauncher.launch("chat-export.png")
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (e: Exception) {
                            pendingFile?.let { File(context.cacheDir, it).delete() }
                            pendingFile = null
                            error = e.message ?: "Could not open the file picker."
                        } finally { working = false }
                    }
                }) { Text("Save") }
                TextButton(enabled = !working && (!selectedOnly || selected.isNotEmpty()) && messages.isNotEmpty(), onClick = {
                    val export = request(); working = true; error = null
                    scope.launch {
                        try {
                            val uri = withContext(Dispatchers.IO) {
                                val bytes = renderExport(export)
                                val dir = File(context.cacheDir, "chat_exports").apply { mkdirs() }
                                // Keep previously shared files available until Android clears the cache.
                                val file = File.createTempFile("chat-", ".${export.format.extension}", dir)
                                file.writeBytes(bytes)
                                FileProvider.getUriForFile(context, "${context.packageName}.exports", file)
                            }
                            val intent = Intent(Intent.ACTION_SEND)
                                .setType(export.format.mime)
                                .putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            context.startActivity(Intent.createChooser(intent, "Share chat"))
                            onDismiss()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (e: Exception) { error = e.message ?: "Sharing failed." }
                        finally { working = false }
                    }
                }) { Text("Share") }
            }
        },
        dismissButton = { TextButton(enabled = !working, onClick = onDismiss) { Text("Cancel") } }
    )
}
@Composable
private fun ExportOption(label: String, checked: Boolean, maxLines: Int = Int.MAX_VALUE, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Checkbox(checked, onCheckedChange = null)
        Text(label, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

private fun renderExport(request: ExportRequest): ByteArray {
    require(request.messages.isNotEmpty()) { "Choose at least one message." }
    require(request.title.length.toLong() + request.messages.sumOf { it.text.length.toLong() + (if (request.reasoning) it.reasoning?.length?.toLong() ?: 0 else 0) } <= MAX_CHARS) { "This chat is too large to export. Select fewer messages." }
    val sections = request.messages.map { message ->
        val time = if (request.timestamps) message.timestamp?.let { " · " + DateFormat.getDateTimeInstance().format(Date(it)) }.orEmpty() else ""
        val thought = if (request.reasoning && !message.reasoning.isNullOrBlank()) "\n\nReasoning:\n${message.reasoning}" else ""
        Triple(message.role + time, message.text, thought)
    }
    if (request.format == ExportFormat.MARKDOWN) {
        fun literal(value: String): String {
            val longest = Regex("`+").findAll(value).maxOfOrNull { it.value.length } ?: 0
            val fence = "`".repeat(maxOf(3, longest + 1))
            return "$fence\n$value\n$fence"
        }
        return buildString {
            append("# Chat export\n\n"); append(literal(request.title)); append("\n\n")
            sections.forEach { (header, body, thought) -> append("## "); append(header.replace(Regex("[\\r\\n]"), " ").replace("&", "&amp;").replace("<", "&lt;")); append("\n\n"); append(literal(body + thought)); append("\n\n") }
        }.toByteArray(Charsets.UTF_8)
    }
    val text = buildString { append(request.title); append("\n\n"); sections.forEach { (header, body, thought) -> append(header); append("\n"); append(body); append(thought); append("\n\n") } }
    require(text.length <= 60_000) { "This chat is too long for one image. Select fewer messages or export Markdown." }
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(25, 25, 30); textSize = 28f }
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, IMAGE_WIDTH - 96).setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(true).build()
    require(layout.height <= IMAGE_HEIGHT_LIMIT - 96) { "This chat is too long for one image. Select fewer messages or export Markdown." }
    val bitmap = createBitmap(IMAGE_WIDTH, layout.height + 96, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(bitmap); canvas.drawColor(Color.WHITE); canvas.translate(48f, 48f); layout.draw(canvas)
        return java.io.ByteArrayOutputStream().use { out -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "Could not create the image." }; out.toByteArray() }
    } finally { bitmap.recycle() }
}
