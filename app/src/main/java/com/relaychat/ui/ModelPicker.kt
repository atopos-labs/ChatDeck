package com.relaychat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.relaychat.ChatViewModel
import com.relaychat.R
import com.relaychat.data.ChatModel
import com.relaychat.data.Provider
import com.relaychat.data.ModelFavorites
import com.relaychat.data.ModelModality
import com.relaychat.data.ProviderProfile
import com.relaychat.data.normalizeModelId
import com.relaychat.data.supportsAttachmentInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
fun ModelPicker(
    viewModel: ChatViewModel,
    selected: ChatModel?,
    branching: Boolean,
    onDismiss: () -> Unit,
    onSettings: () -> Unit,
    requiredInputs: Set<ModelModality> = emptySet(),
    onSelect: ((ChatModel) -> Unit)? = null
) {
    val managing = onSelect == null
    val colors = MaterialTheme.colorScheme
    val providers = liveProviders + viewModel.providerSettings.customProviders
    var providerName by rememberSaveable {
        val start = selected?.provider ?: providers.firstOrNull { it in viewModel.configured } ?: Provider.OPENAI
        mutableStateOf(start.name)
    }
    val provider = providers.firstOrNull { it.name == providerName } ?: Provider.OPENAI
    var search by rememberSaveable(providerName) { mutableStateOf("") }
    var custom by rememberSaveable(providerName) { mutableStateOf(false) }
    var choiceId by rememberSaveable(providerName) { mutableStateOf<String?>(null) }
    var manualModelId by rememberSaveable(providerName) { mutableStateOf<String?>(null) }
    var editingModel by remember(providerName) { mutableStateOf<ChatModel?>(null) }
    val context = LocalContext.current
    val favoritesStore = remember { ModelFavorites(context) }
    val scope = rememberCoroutineScope()
    var pendingFavorites by remember { mutableStateOf(emptyMap<String, List<String>>()) }
    var favoritesRevision by remember { mutableIntStateOf(0) }
    var savingFavorites by remember { mutableStateOf(false) }
    var favoritesError by remember { mutableStateOf(false) }
    val savedFavorites = remember(provider.name, favoritesRevision) { favoritesStore.load(provider.name) }
    val favoriteIds = pendingFavorites[provider.name] ?: savedFavorites
    fun updateFavorites(ids: List<String>) {
        pendingFavorites = if (ids == savedFavorites) pendingFavorites - provider.name
        else pendingFavorites + (provider.name to ids)
        favoritesError = false
    }
    BackHandler(savingFavorites) {}
    val connected = provider in viewModel.configured
    val loading = provider in viewModel.loadingModels
    val modelError = viewModel.modelErrors[provider]
    val catalog = viewModel.models[provider].orEmpty().map(viewModel::resolveModel)
    val compatible = catalog.filter { model -> requiredInputs.all(model::supportsAttachmentInput) }
    val query = search.trim()
    val terms = query.split(Regex("\\s+")).filter { it.isNotEmpty() }
    val models = compatible.filter { model ->
        terms.all { term -> model.label.contains(term, ignoreCase = true) || model.id.contains(term, ignoreCase = true) }
    }.sortedWith(compareBy<ChatModel> { favoriteIds.indexOf(it.id).let { index -> if (index < 0) Int.MAX_VALUE else index } }
        .thenByDescending { provider.offersUncensoredModels && it.isUncensoredVariant })
    val visibleFavorites = models.map { it.id }.filter { it in favoriteIds }
    val choice = when {
        !connected -> null
        choiceId != null -> catalog.firstOrNull { it.id == choiceId }
            ?: manualModelId?.takeIf { it == choiceId }?.let { viewModel.resolveModel(ChatModel(provider, it, it)) }
        selected?.provider?.name == provider.name -> viewModel.resolveModel(selected)
        else -> null
    }

    LaunchedEffect(provider, connected, viewModel.providerCatalogRevision) {
        if (connected && provider !in viewModel.models) viewModel.refreshModels(provider)
    }

    Column(Modifier.fillMaxSize()) {
        val title = when {
            managing -> "Models"
            branching -> "Try another model"
            requiredInputs.isNotEmpty() -> "Switch model"
            else -> "Choose a model"
        }
        PageHeader(title, onBack = { if (!savingFavorites) onDismiss() }) {
            if (!managing && choice != null) {
                TextButton(onClick = { editingModel = choice }, enabled = !savingFavorites) { Text("Model settings") }
            }
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!managing) {
                item("intro") {
                    Text(
                        when {
                            branching -> stringResource(R.string.branch_description)
                            requiredInputs.isNotEmpty() -> "Choose a model that accepts the attachments in this chat."
                            else -> "Choose what will answer in this chat."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant
                    )
                }
            }
            item("provider") {
                ProviderMenu(provider, providers, viewModel.configured) { providerName = it.name }
            }
            when {
                !connected -> item("missingKey") {
                    Text(
                        if (provider.enabled) "Add an API key for ${provider.label} to use its models."
                        else "Enable ${provider.label} in Settings to use its models.",
                        color = colors.onSurfaceVariant
                    )
                }
                else -> {
                    if (choice != null && (managing || choice.id == manualModelId) && models.none { it.id == choice.id }) {
                        item("selectedModel") {
                            Text("Selected model", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                            Text(choice.label, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    item("search") {
                        OutlinedTextField(
                            value = search,
                            onValueChange = { search = it.take(100) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("Search models") },
                            leadingIcon = { Glyph(GlyphShape.SEARCH, colors.onSurfaceVariant, 18.dp) },
                            shape = RoundedCornerShape(11.dp)
                        )
                    }
                    item("refresh") {
                        TextButton(onClick = { viewModel.refreshModels(provider) }, enabled = !loading) { Text("Refresh models") }
                    }
                    if (loading) {
                        item("loading") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(9.dp))
                                Text("Loading models…", color = colors.onSurfaceVariant)
                            }
                        }
                    } else if (modelError != null) {
                        item("error") {
                            Column {
                                Text(modelError, color = colors.error, style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = { viewModel.refreshModels(provider) }) { Text("Reload models") }
                            }
                        }
                    } else if (models.isEmpty()) {
                        item("empty") {
                            Text(
                                when {
                                    query.isNotEmpty() -> "No models match your search."
                                    requiredInputs.isNotEmpty() -> "No compatible models listed. Try another provider."
                                    else -> "No models are listed for this key."
                                },
                                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant
                            )
                        }
                    }
                    if (models.isNotEmpty()) {
                        item("available") { Text("Available models", style = MaterialTheme.typography.titleMedium) }
                        items(models, key = { "model:" + it.id }) { model ->
                            val favoriteIndex = favoriteIds.indexOf(model.id)
                            val visibleIndex = visibleFavorites.indexOf(model.id)
                            ModelRow(
                                model, model.id == choice?.id, favoriteIndex >= 0,
                                canMoveUp = visibleIndex > 0,
                                canMoveDown = visibleIndex >= 0 && visibleIndex < visibleFavorites.lastIndex,
                                canEditFavorites = !savingFavorites,
                                onFavorite = {
                                    updateFavorites(if (favoriteIndex >= 0) favoriteIds - model.id else favoriteIds + model.id)
                                },
                                onMove = { offset ->
                                    val next = favoriteIds.toMutableList()
                                    val neighbor = visibleFavorites.getOrNull(visibleIndex + offset)
                                    val target = next.indexOf(neighbor)
                                    if (favoriteIndex in next.indices && target in next.indices) {
                                        next[favoriteIndex] = next[target]
                                        next[target] = model.id
                                        updateFavorites(next)
                                    }
                                },
                                onClick = { choiceId = model.id }
                            )
                        }
                    }
                    item("custom") {
                        TextButton(onClick = { custom = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                            ActionLabel(GlyphShape.PLUS, "Enter model ID")
                        }
                    }
                }
            }
        }
        if (pendingFavorites.isNotEmpty()) {
            TextButton(
                onClick = {
                    val edits = pendingFavorites
                    savingFavorites = true
                    favoritesError = false
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { favoritesStore.save(edits) }
                            favoritesRevision++
                            pendingFavorites = emptyMap()
                        } catch (_: IOException) {
                            favoritesError = true
                        } finally {
                            savingFavorites = false
                        }
                    }
                },
                enabled = !savingFavorites,
                modifier = Modifier.align(Alignment.End).padding(horizontal = 18.dp)
            ) { Text(if (savingFavorites) "Saving…" else "Save favorites") }
        }
        if (favoritesError) {
            Text("Could not save model favorites.", Modifier.padding(horizontal = 18.dp), color = colors.error)
        }
        val needsKey = !connected
        Button(
            onClick = {
                if (needsKey) onSettings()
                else if (managing) editingModel = choice
                else choice?.let { onSelect?.invoke(it) }
            },
            enabled = !savingFavorites && (needsKey || (choice != null && requiredInputs.all(choice::supportsAttachmentInput))),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp).heightIn(min = 48.dp),
            shape = RoundedCornerShape(11.dp)
        ) {
            Text(
                when {
                    needsKey -> "Open provider settings"
                    managing -> "Edit model settings"
                    branching -> "Start branch"
                    else -> "Use model"
                }
            )
        }
    }
    if (custom) {
        CustomModelDialog(
            provider,
            onDismiss = { custom = false },
            onEdit = { model ->
                custom = false
                manualModelId = model.id
                choiceId = model.id
                editingModel = viewModel.resolveModel(model)
            },
            onSelect = onSelect?.takeIf { requiredInputs.isEmpty() }?.let { select ->
                { model ->
                    custom = false
                    select(viewModel.resolveModel(model))
                }
            }
        )
    }
    editingModel?.let { ModelSettingsDialog(viewModel, it) { editingModel = null } }
}

@Composable
private fun ProviderMenu(
    selected: ProviderProfile,
    providers: List<ProviderProfile>,
    configured: Set<ProviderProfile>,
    onSelect: (ProviderProfile) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val sortedProviders = providers.sortedByDescending { it in configured }

    Box(Modifier.fillMaxWidth()) {
        Surface(
            onClick = { expanded = true },
            shape = RoundedCornerShape(12.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.outline)
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ProviderMark(selected)
                Text(selected.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Glyph(GlyphShape.DOWN, colors.onSurfaceVariant, 17.dp, "Change provider")
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 360.dp)
        ) {
            sortedProviders.forEach { provider ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(provider.label)
                            if (provider in configured || !provider.enabled) {
                                val status = when {
                                    !provider.enabled -> "Disabled"
                                    provider.requiresKey -> "Key saved"
                                    else -> "No API key required"
                                }
                                Text(status, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                        }
                    },
                    trailingIcon = if (provider == selected) {
                        { Glyph(GlyphShape.CHECK, colors.primary, 18.dp, "Selected") }
                    } else null,
                    onClick = { expanded = false; onSelect(provider) }
                )
            }
        }
    }
}

@Composable
private fun ModelRow(
    model: ChatModel, isSelected: Boolean, favorite: Boolean, canMoveUp: Boolean, canMoveDown: Boolean,
    canEditFavorites: Boolean, onFavorite: () -> Unit, onMove: (Int) -> Unit, onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { selected = isSelected },
        color = if (isSelected) colors.primaryContainer else colors.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (isSelected) colors.primary else colors.outline)
    ) {
        Row(
            Modifier.heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(model.label, style = MaterialTheme.typography.titleMedium)
                if (model.id != model.label) {
                    Text(
                        model.id,
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onFavorite, enabled = canEditFavorites) { Text(if (favorite) "Unfavorite" else "Favorite") }
                if (favorite) {
                    Row {
                        TextButton(onClick = { onMove(-1) }, enabled = canEditFavorites && canMoveUp) { Text("Up") }
                        TextButton(onClick = { onMove(1) }, enabled = canEditFavorites && canMoveDown) { Text("Down") }
                    }
                }
                if (isSelected) Text("Selected", style = MaterialTheme.typography.labelMedium, color = colors.primary)
            }
        }
    }
}

@Composable
private fun CustomModelDialog(
    provider: ProviderProfile,
    onDismiss: () -> Unit,
    onEdit: (ChatModel) -> Unit,
    onSelect: ((ChatModel) -> Unit)?
) {
    var input by rememberSaveable { mutableStateOf("") }
    val model = provider.normalizeModelId(input)?.let { ChatModel(provider, it, it) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${provider.label} model ID") },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it.take(263) },
                label = { Text("Model ID") },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(onClick = { model?.let(onSelect ?: onEdit) }, enabled = model != null) {
                Text(if (onSelect == null) "Edit settings" else "Use model")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                if (onSelect != null) {
                    TextButton(onClick = { model?.let(onEdit) }, enabled = model != null) { Text("Edit settings") }
                }
            }
        }
    )
}
