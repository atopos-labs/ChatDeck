package com.relaychat.ui

import android.graphics.Bitmap
import android.content.ActivityNotFoundException
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.relaychat.data.AttachmentStore
import com.relaychat.data.ChatAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

@Composable
internal fun AttachMenu(
    enabled: Boolean,
    onAttach: (Uri) -> Unit,
    cameraDirectory: File?,
    onPrompts: () -> Unit,
    searchAction: String?,
    onSearch: (() -> Unit)?
) {
    var menuOpen by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(onAttach) }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(onAttach) }
    CameraCapture(onAttach, onError = { error = it }, captureDirectory = cameraDirectory) { launchCamera ->
        Box {
            GlyphButton(GlyphShape.PLUS, "Add attachment", { menuOpen = true }, enabled = enabled)
            DropdownMenu(expanded = menuOpen && enabled, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Saved prompts") }, onClick = {
                    menuOpen = false
                    onPrompts()
                })
                DropdownMenuItem(text = { Text("Photo library") }, onClick = {
                    menuOpen = false
                    try {
                        photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    } catch (_: ActivityNotFoundException) {
                        error = "No photo picker is available."
                    }
                })
                DropdownMenuItem(text = { Text("Take photo") }, onClick = {
                    menuOpen = false
                    launchCamera()
                })
                DropdownMenuItem(text = { Text("Browse files") }, onClick = {
                    menuOpen = false
                    try {
                        files.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        error = "No file picker is available."
                    }
                })
                if (searchAction != null && onSearch != null) {
                    DropdownMenuItem(text = { Text(searchAction) }, onClick = {
                        menuOpen = false
                        onSearch()
                    })
                }
            }
        }
    }
    error?.let { message ->
        AlertDialog(
            onDismissRequest = { error = null },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } }
        )
    }
}

@Composable
internal fun AttachmentList(
    attachments: List<ChatAttachment>,
    onRemove: ((ChatAttachment) -> Unit)? = null,
    store: AttachmentStore? = null
) {
    var selected by remember { mutableStateOf<ChatAttachment?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (attachment in attachments) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(modifier = Modifier.weight(1f, fill = false), onClick = { selected = attachment }) {
                    Text(attachment.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (onRemove != null) {
                    GlyphButton(GlyphShape.CLOSE, "Remove ${attachment.name}", { onRemove(attachment) }, iconSize = 16.dp)
                }
            }
        }
    }
    selected?.takeIf { it in attachments }?.let { AttachmentDialog(it, store) { selected = null } }
}

@Composable
private fun AttachmentDialog(attachment: ChatAttachment, store: AttachmentStore?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val preview by produceState<Preview?>(null, attachment, store) {
        value = withContext(Dispatchers.IO) {
            val files = store ?: AttachmentStore(context.applicationContext)
            try {
                when {
                    attachment.isImage -> files.previewImage(attachment)?.let { Preview.Photo(it) } ?: Preview.Unavailable
                    attachment.isText -> Preview.TextContent(files.previewText(attachment, 12_000))
                    else -> Preview.Metadata
                }
            } catch (_: IOException) {
                Preview.Unavailable
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(attachment.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(Formatter.formatShortFileSize(context, attachment.size), style = MaterialTheme.typography.bodySmall)
                when (val content = preview) {
                    null -> Text("Loading preview…")
                    is Preview.Photo -> Image(content.image.asImageBitmap(), attachment.name, Modifier.heightIn(max = 360.dp))
                    is Preview.TextContent -> Text(content.text, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()))
                    Preview.Metadata -> Text(attachment.mediaType)
                    Preview.Unavailable -> Text("Could not load the attachment preview.")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

private sealed interface Preview {
    data class Photo(val image: Bitmap) : Preview
    data class TextContent(val text: String) : Preview
    data object Metadata : Preview
    data object Unavailable : Preview
}
