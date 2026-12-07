package com.relaychat.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImagesScreen(viewModel: ChatViewModel, onProviders: () -> Unit, onBack: () -> Unit) {
    val studio = viewModel.imageStudio
    val history by studio.history.collectAsStateWithLifecycle(initialValue = emptyList())
    val models = studio.models(viewModel.configured, viewModel.models)
    val scope = rememberCoroutineScope()
    var prompt by rememberSaveable { mutableStateOf("") }
    var modelKey by rememberSaveable { mutableStateOf<String?>(null) }
    var aspect by rememberSaveable { mutableStateOf(ImageAspect.AUTO) }
    var quality by rememberSaveable { mutableStateOf(ImageQuality.AUTO) }
    var references by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var inHistory by rememberSaveable { mutableStateOf(false) }
    var modelPicker by rememberSaveable { mutableStateOf(false) }
    var previewId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var deleting by remember { mutableStateOf(emptyList<ImageCreation>()) }
    var pendingExport by rememberSaveable { mutableStateOf<String?>(null) }
    var actionNotice by remember { mutableStateOf<String?>(null) }
    val target = models.firstOrNull { it.key == modelKey } ?: models.firstOrNull()
    val configured = viewModel.configured
    val discoverable = configured.any { it == Provider.OPENROUTER || it is CustomProvider && it.protocol == ChatProtocol.CHAT_COMPLETIONS }
    val refresh: (() -> Unit)? = ({ studio.refreshCatalog(configured) }).takeIf { discoverable }
    LaunchedEffect(configured) { refresh?.invoke() }
    LaunchedEffect(studio.created?.id) {
        studio.created?.let { image ->
            inHistory = true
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
        val image = history.firstOrNull { it.id == pendingExport }
        val destination = result.data?.data
        pendingExport = null
        if (result.resultCode == Activity.RESULT_OK && image != null && destination != null) scope.launch {
            try {
                studio.saveCopy(image, destination)
                actionNotice = "Image saved."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { actionNotice = "Could not save the image." }
        }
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

    Column(Modifier.fillMaxSize().imePadding()) {
        PageHeader("Images", onBack)
        TabRow(selectedTabIndex = if (inHistory) 1 else 0) {
            Tab(selected = !inHistory, onClick = { inHistory = false }, text = { Text("Create") })
            Tab(selected = inHistory, onClick = { inHistory = true }, text = { Text("History") })
        }
        actionNotice?.takeIf { previewId == null }?.let { notice ->
            Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(notice, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                GlyphButton(GlyphShape.CLOSE, "Dismiss image notice", { actionNotice = null })
            }
        }
        if (inHistory) {
            if (history.isEmpty()) Text("No images yet.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            else {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { selectionMode = !selectionMode; selected = arrayListOf() }) {
                        Text(if (selectionMode) "Cancel selection" else "Select images")
                    }
                    if (selectionMode) TextButton(enabled = selected.isNotEmpty(), onClick = { deleting = history.filter { it.id in selected } }) {
                        Text("Delete (${selected.size})")
                    }
                }
                LazyVerticalGrid(columns = GridCells.Adaptive(136.dp), modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(history, key = ImageCreation::id) { image ->
                        val marked = image.id in selected
                        Surface(onClick = {
                            if (selectionMode) selected = ArrayList(if (marked) selected.filterNot { it == image.id } else selected + image.id)
                            else previewId = image.id
                        }, shape = MaterialTheme.shapes.medium,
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
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (target == null) {
                    if (studio.loadingCatalog) ReplyDots("Finding image models")
                    else {
                        Text("Connect OpenAI, Gemini, OpenRouter, or a compatible image model to create images.")
                        Button(onClick = onProviders) { Text("Open providers") }
                        refresh?.let { TextButton(onClick = it) { Text("Refresh image models") } }
                    }
                    studio.catalogError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                } else {
                    TextButton(enabled = !studio.running, onClick = { modelPicker = true }) {
                        Text("${target.model.label} · ${target.model.provider.label}")
                    }
                }
                OutlinedTextField(prompt, { prompt = it.take(8000) }, Modifier.fillMaxWidth(), enabled = !studio.running,
                    label = { Text(if (references.isEmpty()) "Describe the image" else "Describe the edit") }, minLines = 4)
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
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            val name by produceState<String?>(null, uri) { value = studio.referenceName(Uri.parse(uri)) }
                            Text(name ?: "Reference ${index + 1}", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            GlyphButton(GlyphShape.CLOSE, "Remove reference ${index + 1}",
                                { references = ArrayList(references.filterNot { it == uri }) }, enabled = !studio.running)
                        }
                    }
                    TextButton(enabled = target?.edits == true && references.size < MAX_IMAGE_REFERENCES && !studio.running, onClick = {
                        try { pickReferences.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                        catch (_: Exception) { actionNotice = "Could not open the photo library." }
                    }) { Text("Add reference images") }
                }
                studio.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (studio.running) {
                    ReplyDots("Creating image")
                    TextButton(onClick = studio::cancel) { Text("Cancel generation") }
                } else Button(enabled = target != null && prompt.isNotBlank() && (references.isEmpty() || target.edits), onClick = {
                    val chosen = target ?: return@Button
                    actionNotice = null
                    studio.generate(chosen, prompt.trim(), aspect, quality, references.map(Uri::parse))
                }) { Text(if (references.isEmpty()) "Generate image" else "Edit image") }
            }
        }
    }
    if (modelPicker) StudioModelDialog(models, target?.key, studio, refresh, onDismiss = { modelPicker = false }) {
        modelKey = it.key
        modelPicker = false
    }
    history.firstOrNull { it.id == previewId }?.let { image ->
        AlertDialog(onDismissRequest = { previewId = null }, title = { Text("Image preview") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StoredImage(studio, image, 800, Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 340.dp), ContentScale.Fit)
                Text("${image.width} × ${image.height} · ${image.modelLabel}", style = MaterialTheme.typography.labelMedium)
                Text(image.prompt, style = MaterialTheme.typography.bodyMedium)
                actionNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                FlowRow {
                    TextButton(onClick = { saveImage(image) }) { Text("Save image") }
                    TextButton(onClick = { runCatching { studio.share(image) }.onFailure { actionNotice = "Could not share the image." } }) { Text("Share") }
                    TextButton(onClick = { reuse(image, false) }) { Text("Use prompt") }
                    TextButton(onClick = { reuse(image, true) }) { Text("Edit this image") }
                    TextButton(onClick = { previewId = null; deleting = listOf(image) }) { Text("Delete") }
                }
            }
        }, confirmButton = { TextButton(onClick = { previewId = null }) { Text("Done") } })
    }
    if (deleting.isNotEmpty()) AlertDialog(onDismissRequest = { deleting = emptyList() },
        title = { Text(if (deleting.size == 1) "Delete this image?" else "Delete ${deleting.size} images?") },
        confirmButton = { TextButton(onClick = {
            val images = deleting
            deleting = emptyList()
            scope.launch {
                try {
                    studio.delete(images)
                    selectionMode = false
                    selected = arrayListOf()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { actionNotice = "Could not delete the selected images." }
            }
        }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { deleting = emptyList() }) { Text("Cancel") } })
}

@Composable
private fun StudioModelDialog(
    models: List<StudioModel>, selectedKey: String?, studio: ImageStudio, refresh: (() -> Unit)?,
    onDismiss: () -> Unit, onSelect: (StudioModel) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Image model") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LibrarySearch(query, "Search image models", { query = it.take(120) })
            refresh?.let { TextButton(enabled = !studio.loadingCatalog, onClick = it) {
                Text(if (studio.loadingCatalog) "Loading image models…" else "Refresh image models")
            } }
            studio.catalogError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(models.filter { query.isBlank() || "${it.model.label} ${it.model.id} ${it.model.provider.label}".contains(query.trim(), true) },
                    key = StudioModel::key) { item ->
                    Surface(onClick = { onSelect(item) }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small,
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
private fun StoredImage(studio: ImageStudio, entry: ImageCreation, maxSide: Int, modifier: Modifier, contentScale: ContentScale) {
    val bitmap by produceState<Bitmap?>(null, entry.id, maxSide) { value = studio.preview(entry, maxSide) }
    val decoded = bitmap
    if (decoded != null) Image(decoded.asImageBitmap(), "Generated image", modifier, contentScale = contentScale)
    else Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceVariant) {}
}
