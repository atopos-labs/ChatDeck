package com.relaychat.ui

import android.graphics.Bitmap
import android.content.ActivityNotFoundException
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.relaychat.data.AttachmentStore
import com.relaychat.data.ChatAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

@Composable
internal fun AttachMenu(
    enabled: Boolean,
    chatId: String?,
    privateId: String?,
    onAttach: (uris: List<Uri>, chatId: String?, privateId: String?) -> Unit,
    cameraDirectory: File?,
    moreActions: @Composable (close: () -> Unit) -> Unit = {}
) {
    var menuOpen by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingDraft by rememberSaveable { mutableStateOf<Pair<String?, String?>?>(null) }
    val attachSelection: (List<Uri>) -> Unit = { uris ->
        val target = pendingDraft
        pendingDraft = null
        if (target != null && uris.isNotEmpty()) {
            val (targetChatId, targetPrivateId) = target
            onAttach(uris, targetChatId, targetPrivateId)
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), attachSelection)
    val photos = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(AttachmentStore.MAX_FILES), attachSelection
    )
    CameraCapture({ attachSelection(listOf(it)) }, onError = {
        pendingDraft = null
        error = it
    }, captureDirectory = cameraDirectory) { launchCamera ->
        Box {
            GlyphButton(GlyphShape.PLUS, "Add attachment", { menuOpen = true }, enabled = enabled)
            DropdownMenu(expanded = menuOpen && enabled, onDismissRequest = { menuOpen = false }) {
                ActionMenuItem(GlyphShape.IMAGE, "Photo library", onClick = {
                    menuOpen = false
                    pendingDraft = chatId to privateId
                    try {
                        photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    } catch (_: ActivityNotFoundException) {
                        pendingDraft = null
                        error = "No photo picker is available."
                    }
                })
                ActionMenuItem(GlyphShape.CAMERA, "Take photo", onClick = {
                    menuOpen = false
                    pendingDraft = chatId to privateId
                    launchCamera()
                })
                ActionMenuItem(GlyphShape.FOLDER, "Browse files", onClick = {
                    menuOpen = false
                    pendingDraft = chatId to privateId
                    try {
                        files.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        pendingDraft = null
                        error = "No file picker is available."
                    }
                })
                moreActions { menuOpen = false }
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

private val attachmentTileHeight = 88.dp

@Composable
internal fun AttachmentStrip(
    attachments: List<ChatAttachment>,
    modifier: Modifier = Modifier,
    onRemove: ((ChatAttachment) -> Unit)? = null,
    store: AttachmentStore? = null
) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (attachment in attachments) {
            key(attachment.id, store) {
                AttachmentTile(attachment, store, onOpen = { selectedId = attachment.id }, onRemove = onRemove)
            }
        }
    }
    attachments.firstOrNull { it.id == selectedId }?.let { AttachmentDialog(it, store) { selectedId = null } }
}

@Composable
private fun AttachmentTile(
    attachment: ChatAttachment, store: AttachmentStore?, onOpen: () -> Unit,
    onRemove: ((ChatAttachment) -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.width(if (attachment.isImage) attachmentTileHeight else 148.dp).height(attachmentTileHeight)) {
        Surface(
            onClick = onOpen,
            modifier = Modifier.matchParentSize().semantics {
                if (attachment.isImage) contentDescription = "Preview ${attachment.name}"
            },
            color = colors.surfaceContainerHigh,
            contentColor = colors.onSurfaceVariant,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, colors.outlineVariant)
        ) {
            if (attachment.isImage) {
                AttachmentThumbnail(attachment, store)
            } else {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.SpaceBetween) {
                    Glyph(GlyphShape.FOLDER, colors.onSurfaceVariant, 18.dp)
                    Text(attachment.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (onRemove != null) {
            IconButton(onClick = { onRemove(attachment) }, modifier = Modifier.align(Alignment.TopEnd)) {
                Box(Modifier.size(26.dp).background(colors.inverseSurface, CircleShape), contentAlignment = Alignment.Center) {
                    Glyph(GlyphShape.CLOSE, colors.inverseOnSurface, 14.dp, "Remove ${attachment.name}")
                }
            }
        }
    }
}

@Composable
internal fun AttachmentThumbnail(attachment: ChatAttachment, store: AttachmentStore? = null, size: Dp = attachmentTileHeight) {
    val context = LocalContext.current.applicationContext
    val maxSide = with(LocalDensity.current) { (size * 2).roundToPx() }
    val thumbnail by produceState<Bitmap?>(null, attachment, store, maxSide) {
        value = withContext(Dispatchers.IO) {
            try {
                (store ?: AttachmentStore(context)).previewImage(attachment, maxSide)
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
    val bitmap = thumbnail
    if (bitmap != null) {
        Image(bitmap.asImageBitmap(), contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    } else {
        Box(contentAlignment = Alignment.Center) {
            Glyph(GlyphShape.IMAGE, MaterialTheme.colorScheme.onSurfaceVariant, 22.dp)
        }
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
    if (attachment.isImage) {
        key(attachment.id, store) { PhotoViewer(attachment, store, onDismiss) }
        return
    }
    val context = LocalContext.current
    val preview by produceState<Preview?>(null, attachment, store) {
        value = withContext(Dispatchers.IO) {
            val files = store ?: AttachmentStore(context.applicationContext)
            try {
                when {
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
                    is Preview.TextContent -> Text(content.text, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()))
                    Preview.Metadata -> Text(attachment.mediaType)
                    Preview.Unavailable -> Text("Could not load the attachment preview.")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun PhotoViewer(attachment: ChatAttachment, store: AttachmentStore?, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val preview by produceState<Result<Bitmap?>?>(null, attachment, store) {
        value = withContext(Dispatchers.IO) {
            try {
                Result.success((store ?: AttachmentStore(context)).previewImage(attachment, 2048))
            } catch (failure: IOException) {
                Result.failure(failure)
            } catch (failure: IllegalArgumentException) {
                Result.failure(failure)
            }
        }
    }
    val image = preview?.getOrNull()
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    fun updateTransform(nextZoom: Float, pan: Offset = Offset.Zero) {
        val photo = image ?: return
        val scale = nextZoom.coerceIn(1f, 5f)
        val fit = minOf(viewport.width.toFloat() / photo.width, viewport.height.toFloat() / photo.height)
        val horizontalLimit = ((photo.width * fit * scale - viewport.width) / 2).coerceAtLeast(0f)
        val verticalLimit = ((photo.height * fit * scale - viewport.height) / 2).coerceAtLeast(0f)
        val position = offset * (scale / zoom) + pan
        offset = Offset(position.x.coerceIn(-horizontalLimit, horizontalLimit), position.y.coerceIn(-verticalLimit, verticalLimit))
        zoom = scale
    }
    val transform = rememberTransformableState { _, scale, pan, _ -> updateTransform(zoom * scale, pan) }
    RelayTheme(dark = true) {
        Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(attachment.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        GlyphButton(GlyphShape.CLOSE, "Close", onDismiss)
                    }
                    Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().onSizeChanged {
                        viewport = it
                        updateTransform(zoom)
                    }.transformable(transform), contentAlignment = Alignment.Center) {
                        if (image != null) {
                            Image(image.asImageBitmap(), attachment.name, Modifier.fillMaxSize().graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                                translationX = offset.x
                                translationY = offset.y
                            }, contentScale = ContentScale.Fit)
                        } else if (preview == null) {
                            LoadingStatus("Loading photo")
                        } else {
                            Text("Could not load the photo.", Modifier.padding(16.dp))
                        }
                    }
                    if (image != null) Row(
                        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GlyphButton(GlyphShape.MINUS, "Zoom out", { updateTransform(zoom / 1.5f) }, enabled = zoom > 1f)
                        TextButton(onClick = { updateTransform(1f) }, enabled = zoom > 1f) { Text("Reset zoom") }
                        GlyphButton(GlyphShape.PLUS, "Zoom in", { updateTransform(zoom * 1.5f) }, enabled = zoom < 5f)
                    }
                }
            }
        }
    }
}

private sealed interface Preview {
    data class TextContent(val text: String) : Preview
    data object Metadata : Preview
    data object Unavailable : Preview
}
