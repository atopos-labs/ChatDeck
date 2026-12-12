package com.relaychat.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.relaychat.ChatViewModel
import com.relaychat.ImageStudio
import com.relaychat.data.ImageCreation
import com.relaychat.data.ChatProtocol
import com.relaychat.data.CustomProvider
import com.relaychat.data.Provider
import com.relaychat.network.ImageAspect
import com.relaychat.network.ImageQuality
import com.relaychat.network.ImageRoute
import com.relaychat.network.MAX_IMAGE_REFERENCES
import com.relaychat.network.StudioModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val MAX_IMAGE_PROMPT_CHARS = 8_000

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImagesScreen(
    viewModel: ChatViewModel,
    onProviders: () -> Unit,
    onBack: () -> Unit,
    inLibrary: Boolean = false,
    startInHistory: Boolean = inLibrary
) {
    val studio = viewModel.imageStudio
    val loadedHistory by studio.history.collectAsStateWithLifecycle(initialValue = null)
    val history = loadedHistory.orEmpty()
    val models = studio.models(viewModel.configured, viewModel.models)
    val scope = rememberCoroutineScope()
    var prompt by rememberSaveable { mutableStateOf("") }
    var modelKey by rememberSaveable { mutableStateOf<String?>(null) }
    var aspect by rememberSaveable { mutableStateOf(ImageAspect.AUTO) }
    var quality by rememberSaveable { mutableStateOf(ImageQuality.AUTO) }
    var references by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var inHistory by rememberSaveable { mutableStateOf(startInHistory) }
    var historyQuery by rememberSaveable { mutableStateOf("") }
    val historyScroll = rememberLazyGridState()
    val matchingHistory = remember(history, historyQuery) {
        val term = historyQuery.trim()
        history.filter {
            it.prompt.contains(term, ignoreCase = true) ||
                it.modelLabel.contains(term, ignoreCase = true) ||
                it.modelId.contains(term, ignoreCase = true)
        }
    }
    var modelPicker by rememberSaveable { mutableStateOf(false) }
    var previewId by rememberSaveable { mutableStateOf<String?>(null) }
    var reuseEdits by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var deleteIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var deleting by remember { mutableStateOf(false) }
    var pendingExport by rememberSaveable { mutableStateOf<String?>(null) }
    var exportDestination by rememberSaveable { mutableStateOf<String?>(null) }
    var actionNotice by remember { mutableStateOf<String?>(null) }
    val target = if (modelKey == null) models.firstOrNull() else models.firstOrNull { it.key == modelKey }
    val configured = viewModel.configured
    val discoverable = configured.any { it == Provider.OPENROUTER || it is CustomProvider && it.protocol == ChatProtocol.CHAT_COMPLETIONS }
    val refresh: (() -> Unit)? = ({ studio.refreshCatalog(configured) }).takeIf { discoverable }
    LaunchedEffect(configured, viewModel.providerCatalogRevision) { studio.refreshCatalog(configured) }
    LaunchedEffect(studio.created?.id) {
        studio.created?.let { image ->
            inHistory = true
            reuseEdits = null
            previewId = image.id
            studio.acknowledgeImage()
        }
    }
    val pickReferences = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGE_REFERENCES)) { uris ->
        val combined = (references + uris.map(Uri::toString)).distinct()
        references = ArrayList(combined.take(MAX_IMAGE_REFERENCES))
        if (combined.size > MAX_IMAGE_REFERENCES) actionNotice = "Add up to $MAX_IMAGE_REFERENCES reference images."
    }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val destination = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && destination != null) {
            exportDestination = destination.toString()
        } else pendingExport = null
    }
    LaunchedEffect(exportDestination, loadedHistory != null) {
        val destination = exportDestination ?: return@LaunchedEffect
        val images = loadedHistory ?: return@LaunchedEffect
        val image = images.firstOrNull { it.id == pendingExport }
        try {
            if (image == null) {
                actionNotice = "The saved image is unavailable."
            } else {
                studio.saveCopy(image, destination.toUri())
                actionNotice = "Image saved."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            actionNotice = "Could not save the image."
        }
        pendingExport = null
        exportDestination = null
    }
    fun saveImage(image: ImageCreation) {
        pendingExport = image.id
        try {
            document.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(image.mimeType).putExtra(Intent.EXTRA_TITLE, "chatdeck-${image.fileName}"))
        } catch (_: Exception) { pendingExport = null; actionNotice = "Could not open the file picker." }
    }
    fun reuse(image: ImageCreation, edit: Boolean) {
        val source = if (edit) runCatching { studio.sourceUri(image).toString() }.getOrNull() else null
        if (edit && source == null) { actionNotice = "The saved image is unavailable."; return }
        modelKey = "${image.providerId}:${image.modelId}"
        aspect = ImageAspect.entries.firstOrNull { it.name == image.aspect } ?: ImageAspect.AUTO
        quality = ImageQuality.entries.firstOrNull { it.name == image.quality } ?: ImageQuality.AUTO
        prompt = if (edit) "" else image.prompt
        references = if (source == null) arrayListOf() else arrayListOf(source)
        if (edit && models.firstOrNull { it.key == modelKey }?.edits != true) {
            modelKey = models.firstOrNull { it.edits }?.key
        }
        inHistory = false
        previewId = null
    }

    fun requestReuse(image: ImageCreation, edit: Boolean) {
        if ((prompt.isNotBlank() && (edit || prompt != image.prompt)) || references.isNotEmpty()) {
            reuseEdits = edit
        } else reuse(image, edit)
    }

    fun leaveSelection() {
        selectionMode = false
        selected = arrayListOf()
    }
    val back = {
        if (inHistory && selectionMode) leaveSelection() else onBack()
    }
    BackHandler(inHistory && selectionMode, onBack = back)
    Column(Modifier.fillMaxSize().imePadding()) {
        if (!inLibrary) {
            PageHeader("Images", back)
            PrimaryTabRow(selectedTabIndex = if (inHistory) 1 else 0) {
                Tab(selected = !inHistory, onClick = { leaveSelection(); inHistory = false }) {
                    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { ActionLabel(GlyphShape.IMAGE, "Create") }
                }
                Tab(selected = inHistory, onClick = { inHistory = true }) {
                    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { ActionLabel(GlyphShape.CLOCK, "History") }
                }
            }
        }
        actionNotice?.takeIf { previewId == null }?.let { notice ->
            Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(notice, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
                GlyphButton(GlyphShape.CLOSE, "Dismiss image notice", { actionNotice = null })
            }
        }
        val tabMotion = Modifier.enterOnChange(inHistory)
        if (inHistory) {
            if (inLibrary || history.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    LibrarySearch(historyQuery, "Search images", {
                        historyQuery = it
                        leaveSelection()
                    }, Modifier.weight(1f))
                    if (inLibrary && history.isNotEmpty()) {
                        GlyphButton(GlyphShape.PLUS, "Create an image", { leaveSelection(); inHistory = false })
                    }
                }
            }
            if (deleting) {
                LoadingStatus("Deleting images")
            }
            if (loadedHistory == null) {
                LoadingStatus("Loading images")
            } else if (history.isEmpty()) {
                Column(tabMotion.padding(16.dp)) {
                    Text("No images yet", style = MaterialTheme.typography.titleMedium)
                    Text("Images you generate appear here.", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { leaveSelection(); inHistory = false }) { ActionLabel(GlyphShape.IMAGE, "Create an image") }
                }
            } else if (matchingHistory.isEmpty()) {
                Text("No matching images.", tabMotion.padding(18.dp), style = MaterialTheme.typography.bodyMedium)
            } else {
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { selectionMode = !selectionMode; selected = arrayListOf() }) {
                        Text(if (selectionMode) "Cancel selection" else "Select images")
                    }
                    if (selectionMode) TextButton(enabled = !deleting && selected.any { id -> history.any { it.id == id } },
                        onClick = { deleteIds = ArrayList(selected) }) {
                        Text("Delete (${compactNumber(selected.size)})")
                    }
                }
                LazyVerticalGrid(columns = GridCells.Adaptive(136.dp), state = historyScroll,
                    modifier = tabMotion.weight(1f).padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(matchingHistory, key = ImageCreation::id) { image ->
                        val marked = image.id in selected
                        Surface(onClick = {
                            if (selectionMode) selected = ArrayList(if (marked) selected.filterNot { it == image.id } else selected + image.id)
                            else {
                                reuseEdits = null
                                previewId = image.id
                            }
                        }, modifier = Modifier.animateItem(), shape = MaterialTheme.shapes.medium,
                            color = if (marked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                            Column {
                                StoredImage(studio, image, 256, Modifier.fillMaxWidth().height(132.dp), ContentScale.Crop)
                                Text(image.prompt, Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (marked) Text("Selected", Modifier.padding(start = 8.dp, bottom = 8.dp), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        } else {
            Column(tabMotion.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (inLibrary) {
                    TextButton(onClick = { inHistory = true }) { ActionLabel(GlyphShape.CLOCK, "Image history") }
                }
                if (target == null && models.isNotEmpty()) {
                    Text("The selected image model is unavailable.")
                    TextButton(enabled = !studio.running, onClick = { modelPicker = true }) {
                        Text("Choose an image model")
                    }
                } else if (target == null) {
                    if (studio.loadingCatalog) LoadingStatus("Finding image models")
                    else {
                        Text("Connect OpenAI, Gemini, OpenRouter, or a compatible image model to create images.")
                        Button(onClick = onProviders) { ActionLabel(GlyphShape.KEY, "Open providers") }
                        refresh?.let { TextButton(onClick = it) { ActionLabel(GlyphShape.RETRY, "Refresh image models") } }
                    }
                    studio.catalogError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                } else {
                    TextButton(enabled = !studio.running, onClick = { modelPicker = true }) {
                        Text("Model: ${target.model.label} · ${target.model.provider.label}")
                    }
                }
                val promptTooLong = prompt.length > MAX_IMAGE_PROMPT_CHARS
                OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), enabled = !studio.running,
                    label = { Text(if (references.isEmpty()) "Describe the image" else "Describe the edit") },
                    isError = promptTooLong, minLines = 4, maxLines = 10,
                    supportingText = if (promptTooLong) ({ Text("Shorten the prompt to 8,000 characters or fewer.") }) else null)
                if (target?.aspect == true) {
                    Text("Aspect ratio", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImageAspect.entries.forEach { choice ->
                            FilterChip(selected = choice == aspect, enabled = !studio.running,
                                onClick = { aspect = choice }, label = { Text(choice.label) })
                        }
                    }
                }
                if (target?.route == ImageRoute.OPENAI) SettingChoice("Quality", quality.label,
                    ImageQuality.entries.map { it.label to it }) { if (!studio.running) quality = it }
                if (target?.edits == true || references.isNotEmpty()) {
                    Text("Reference images", style = MaterialTheme.typography.titleSmall)
                    references.forEachIndexed { index, uri ->
                        key(uri) {
                            ReferenceImageRow(studio, uri.toUri(), index + 1, !studio.running) {
                                references = ArrayList(references.filterNot { it == uri })
                            }
                        }
                    }
                    if (references.isNotEmpty() && target?.edits == false) {
                        Text("Choose a model that supports edits or remove the reference images.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(enabled = target?.edits == true && references.size < MAX_IMAGE_REFERENCES && !studio.running, onClick = {
                        try { pickReferences.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                        catch (_: Exception) { actionNotice = "Could not open the photo library." }
                    }) { ActionLabel(GlyphShape.IMAGE, "Add reference images") }
                }
                studio.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (studio.running) {
                    LoadingStatus("Creating image")
                    TextButton(onClick = studio::cancel) { Text("Cancel generation") }
                } else Button(enabled = target != null && prompt.isNotBlank() && !promptTooLong &&
                    (references.isEmpty() || target.edits), onClick = {
                    val chosen = target ?: return@Button
                    actionNotice = null
                    studio.generate(chosen, prompt.trim(), aspect, quality, references.map(Uri::parse))
                }) { ActionLabel(if (references.isEmpty()) GlyphShape.IMAGE else GlyphShape.EDIT, if (references.isEmpty()) "Generate image" else "Edit image") }
            }
        }
    }
    if (modelPicker) StudioModelDialog(models, target?.key, studio, refresh, onDismiss = { modelPicker = false }) {
        modelKey = it.key
        modelPicker = false
    }
    val preview = history.firstOrNull { it.id == previewId }
    preview?.takeIf { deleteIds.isEmpty() && !deleting && reuseEdits == null }?.let { image ->
        AlertDialog(onDismissRequest = { previewId = null }, title = { Text("Image preview") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StoredImage(studio, image, 800, Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 340.dp), ContentScale.Fit)
                Text("${image.width} × ${image.height} · ${image.modelLabel}", style = MaterialTheme.typography.labelMedium)
                Text(image.prompt, style = MaterialTheme.typography.bodyMedium)
                val canEdit = models.any { it.edits }
                if (!canEdit) Text("Editing requires a model that supports image edits.", style = MaterialTheme.typography.bodySmall)
                actionNotice?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall) }
                FlowRow {
                    TextButton(enabled = pendingExport == null, onClick = { saveImage(image) }) { ActionLabel(GlyphShape.BACKUP, "Save image") }
                    TextButton(onClick = { runCatching { studio.share(image) }.onFailure { actionNotice = "Could not share the image." } }) { ActionLabel(GlyphShape.EXPORT, "Share") }
                    TextButton(enabled = !studio.running, onClick = { requestReuse(image, false) }) { Text("Use prompt") }
                    TextButton(enabled = !studio.running && canEdit, onClick = { requestReuse(image, true) }) { ActionLabel(GlyphShape.EDIT, "Edit this image") }
                    TextButton(enabled = !deleting, onClick = { deleteIds = arrayListOf(image.id) }) { Text("Delete") }
                }
            }
        }, confirmButton = { TextButton(onClick = { previewId = null }) { Text("Done") } })
    }
    val edit = reuseEdits
    if (preview != null && edit != null) {
        AlertDialog(onDismissRequest = { reuseEdits = null }, title = { Text("Replace your image draft?") },
            text = { Text("This replaces the prompt and reference images in Create.") },
            confirmButton = {
                TextButton(onClick = { reuseEdits = null; reuse(preview, edit) }) { Text("Replace draft") }
            },
            dismissButton = { TextButton(onClick = { reuseEdits = null }) { Text("Cancel") } })
    }
    val imagesToDelete = history.filter { it.id in deleteIds }
    if (deleteIds.isNotEmpty() && loadedHistory != null) AlertDialog(onDismissRequest = { deleteIds = arrayListOf() },
        title = {
            Text(when (imagesToDelete.size) {
                0 -> "Images unavailable"
                1 -> "Delete this image?"
                else -> "Delete ${imagesToDelete.size} images?"
            })
        },
        text = { Text(if (imagesToDelete.isEmpty()) "The selected images are no longer in History." else "This removes the selected images from History.") },
        confirmButton = {
            TextButton(enabled = !deleting && imagesToDelete.isNotEmpty(), onClick = {
                deleteIds = arrayListOf()
                deleting = true
                scope.launch {
                    try {
                        studio.delete(imagesToDelete)
                        if (imagesToDelete.any { it.id == previewId }) previewId = null
                        leaveSelection()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        actionNotice = "Could not delete the selected images."
                    } finally {
                        deleting = false
                    }
                }
            }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = { deleteIds = arrayListOf() }) { Text("Cancel") } })
}

@Composable
private fun StudioModelDialog(
    models: List<StudioModel>, selectedKey: String?, studio: ImageStudio, refresh: (() -> Unit)?,
    onDismiss: () -> Unit, onSelect: (StudioModel) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(models, query) {
        val term = query.trim()
        models.filter {
            "${it.model.label} ${it.model.id} ${it.model.provider.label}".contains(term, ignoreCase = true)
        }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Image model") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LibrarySearch(query, "Search image models", { query = it.take(120) })
            refresh?.let { TextButton(enabled = !studio.loadingCatalog, onClick = it) {
                Text(if (studio.loadingCatalog) "Loading image models…" else "Refresh image models")
            } }
            studio.catalogError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (matches.isEmpty() && !studio.loadingCatalog) {
                Text(if (query.isBlank()) "No image models available." else "No matching image models.")
            }
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(matches, key = StudioModel::key) { item ->
                    Surface(selected = item.key == selectedKey, onClick = { onSelect(item) },
                        modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small,
                        color = if (item.key == selectedKey) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface) {
                        Column(Modifier.padding(10.dp)) {
                            Text(item.model.label, style = MaterialTheme.typography.titleSmall)
                            Text("${item.model.provider.label} · ${if (item.edits) "Generates and edits" else "Generates"}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}

@Composable
private fun ReferenceImageRow(studio: ImageStudio, uri: Uri, number: Int, enabled: Boolean, onRemove: () -> Unit) {
    val size = 56.dp
    val maxSide = with(LocalDensity.current) { (size * 2).roundToPx() }
    val name by produceState<String?>(null, studio, uri) { value = studio.referenceName(uri) }
    val thumbnail by produceState<Bitmap?>(null, studio, uri, maxSide) { value = studio.referenceThumbnail(uri, maxSide) }
    val label = name?.takeIf(String::isNotBlank) ?: "Reference $number"
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Surface(Modifier.size(size), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            val image = thumbnail
            if (image == null) Box(contentAlignment = Alignment.Center) {
                Glyph(GlyphShape.IMAGE, MaterialTheme.colorScheme.onSurfaceVariant, 20.dp)
            } else Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Text(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        GlyphButton(GlyphShape.CLOSE, "Remove reference $number, $label", onRemove, enabled = enabled)
    }
}

@Composable
private fun StoredImage(studio: ImageStudio, entry: ImageCreation, maxSide: Int, modifier: Modifier, contentScale: ContentScale) {
    val image by produceState<Pair<Boolean, Bitmap?>>(false to null, entry.id, maxSide) {
        value = true to studio.preview(entry, maxSide)
    }
    val (loaded, decoded) = image
    if (decoded != null) Image(decoded.asImageBitmap(), null, modifier, contentScale = contentScale)
    else Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceVariant) {
        if (loaded) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Image unavailable", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
