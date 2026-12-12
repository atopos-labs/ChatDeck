package com.relaychat.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel as composeViewModel
import com.relaychat.network.MAX_PROMPT_RETRIES
import com.relaychat.ChatViewModel
import com.relaychat.R
import com.relaychat.data.CustomProvider
import com.relaychat.data.Provider
import com.relaychat.data.ProviderProfile

private val uncensoredProviders = Provider.entries.filter { it.offersUncensoredModels }
private val otherProviders = listOf(Provider.ANONROUTER, Provider.OPENAI, Provider.ANTHROPIC, Provider.GEMINI)
private val popularProviders = Provider.entries.filter {
    it.keyPage != null && !it.offersUncensoredModels && it !in otherProviders
}
internal val liveProviders = uncensoredProviders + popularProviders + otherProviders + Provider.CHATGPT
private val topKeyProviders = listOf(Provider.CHATGPT, Provider.OPENAI, Provider.ANTHROPIC, Provider.GEMINI)
private val keyProviders = topKeyProviders + liveProviders.filterNot { it in topKeyProviders }

@Composable
internal fun SettingsForm(
    title: String,
    onBack: () -> Unit,
    changed: Boolean,
    saving: Boolean,
    onSave: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val leave = rememberSettingsExit(changed, saving, onBack, onSave)
    BackHandler(changed || saving, onBack = leave)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeader(title, onBack = leave) {
            TextButton(onClick = onSave, enabled = changed && !saving) {
                Text(if (saving) "Saving…" else "Save")
            }
        }
        Column(
            Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
internal fun rememberSettingsExit(
    changed: Boolean,
    saving: Boolean,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
    canSave: Boolean = true
): () -> Unit {
    var confirmExit by rememberSaveable { mutableStateOf(false) }
    if (confirmExit) {
        UnsavedChangesDialog(
            message = "Save your changes before leaving?",
            onKeepEditing = { confirmExit = false },
            onDiscard = { confirmExit = false; onDiscard() },
            onSave = if (canSave) ({ confirmExit = false; onSave() }) else null
        )
    }
    return {
        if (!saving) {
            if (changed) confirmExit = true else onDiscard()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UnsavedChangesDialog(
    message: String,
    onKeepEditing: () -> Unit,
    onDiscard: () -> Unit,
    onSave: (() -> Unit)?
) {
    AlertDialog(
        onDismissRequest = onKeepEditing,
        title = { Text("Unsaved changes") },
        text = { Text(message) },
        confirmButton = {
            FlowRow(horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onKeepEditing) { Text("Keep editing") }
                TextButton(onClick = onDiscard) { Text("Discard") }
                if (onSave != null) Button(onClick = onSave) { Text("Save") }
            }
        }
    )
}

@Composable
fun SettingsScreen(
    themeName: String,
    providerCount: Int,
    retryLimit: Int,
    onRetryLimit: (Int) -> Unit,
    onBack: () -> Unit,
    onProviders: () -> Unit,
    onModels: () -> Unit,
    onWebSearch: () -> Unit,
    onMcpServers: () -> Unit,
    onSavedPrompts: () -> Unit,
    onAppearance: () -> Unit,
    onAssistants: () -> Unit,
    onSpeech: () -> Unit,
    onBackup: () -> Unit,
    onRequestActivity: () -> Unit,
    onActiveTasks: () -> Unit,
    onAbout: () -> Unit
) {
    var editingRetries by rememberSaveable { mutableStateOf(false) }
    fun limitLabel(limit: Int) = when (limit) {
        0 -> "Off"
        1 -> "1 retry"
        else -> "$limit retries"
    }
    if (editingRetries) AlertDialog(
        onDismissRequest = { editingRetries = false },
        title = { Text("Automatic retries") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Set the maximum retries per prompt, including resending a smaller photo. Providers may charge for each attempt.")
                Column(Modifier.selectableGroup()) {
                    for (limit in 0..MAX_PROMPT_RETRIES) {
                        Row(Modifier.fillMaxWidth().selectable(
                            selected = limit == retryLimit, role = Role.RadioButton,
                            onClick = { onRetryLimit(limit); editingRetries = false }
                        ).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = limit == retryLimit, onClick = null)
                            Text(limitLabel(limit), Modifier.padding(start = 12.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { editingRetries = false }) { Text("Close") } }
    )
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeader("Settings", onBack)
        LazyColumn(
            Modifier.widthIn(max = 600.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item("connections") {
                SettingsGroup("Connections") {
                    SettingsRow(GlyphShape.KEY, "Providers", onProviders, "$providerCount connected")
                    SettingsRow(GlyphShape.LAYERS, "Models", onModels)
                    SettingsRow(GlyphShape.SEARCH, "Web search", onWebSearch)
                    SettingsRow(GlyphShape.PLUG, "MCP servers", onMcpServers)
                    if (Build.VERSION.SDK_INT >= 37) LocalNetworkAccessRow()
                }
            }
            item("chat") {
                SettingsGroup("Preferences") {
                    SettingsRow(GlyphShape.APPEARANCE, "Appearance", onAppearance, themeName)
                    SettingsRow(GlyphShape.DECK, "Assistants", onAssistants)
                    SettingsRow(GlyphShape.PROMPT, "Saved prompts", onSavedPrompts)
                    SettingsRow(GlyphShape.SPEECH, "Speech", onSpeech)
                    SettingsRow(GlyphShape.RETRY, "Automatic retries", { editingRetries = true }, limitLabel(retryLimit))
                }
            }
            item("data") {
                SettingsGroup("Data") {
                    SettingsRow(GlyphShape.BACKUP, "Back up & restore", onBackup)
                    SettingsRow(GlyphShape.ACTIVITY, "Usage & request log", onRequestActivity)
                    SettingsRow(GlyphShape.RETRY, "Chat tasks", onActiveTasks)
                }
            }
            item("about") {
                SettingsGroup("App") {
                    SettingsRow(GlyphShape.DECK, "About", onAbout)
                }
            }
        }
    }
}

@Composable
internal fun SettingsSectionTitle(title: String) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun SettingsStatus(message: String, isError: Boolean = false) {
    Text(
        message,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall
    )
}

@Composable
private fun SettingsGroup(label: String, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label, Modifier.padding(start = 5.dp).semantics { heading() },
            color = colors.primary, style = MaterialTheme.typography.titleSmall
        )
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@RequiresApi(37)
@Composable
private fun LocalNetworkAccessRow() {
    val context = LocalContext.current
    val permission = Manifest.permission.ACCESS_LOCAL_NETWORK
    fun allowed() = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = allowed() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        if (!it) showDetails = true
    }
    SettingsRow(GlyphShape.PLUG, "Local network access", { showDetails = true }, if (granted) "Allowed" else "Off")
    if (showDetails) {
        val manage = granted || requested
        AlertDialog(
            onDismissRequest = { showDetails = false },
            title = { Text("Local network access") },
            text = { Text("Allow access to use a custom provider or MCP server on your local network. Cloud services work with this permission off.") },
            confirmButton = {
                TextButton(onClick = {
                    showDetails = false
                    if (manage) {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
                    } else {
                        requested = true
                        launcher.launch(permission)
                    }
                }) { Text(if (manage) "App settings" else "Allow access") }
            },
            dismissButton = { TextButton(onClick = { showDetails = false }) { Text("Close") } }
        )
    }
}

@Composable
private fun SettingsRow(glyph: GlyphShape, label: String, onClick: () -> Unit, value: String? = null) {
    val colors = MaterialTheme.colorScheme
    val stackValue = LocalWindowInfo.current.containerDpSize.width / LocalDensity.current.fontScale < 330.dp
    ListItem(
        headlineContent = { Text(label, style = MaterialTheme.typography.titleMedium) },
        supportingContent = if (stackValue && value != null) {
            { Text(value, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        } else null,
        leadingContent = { Glyph(glyph, colors.onSurface, 22.dp) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!stackValue && value != null) Text(value, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Glyph(GlyphShape.RIGHT, colors.onSurfaceVariant, 16.dp)
            }
        },
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = colors.background)
    )
    HorizontalDivider(Modifier.padding(start = 56.dp), color = colors.outlineVariant)
}

@Composable
fun ProviderSettingsScreen(viewModel: ChatViewModel, onBack: () -> Unit, onBrowseModels: (ProviderProfile) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var editor by rememberSaveable { mutableStateOf<Provider?>(null) }
    var removal by rememberSaveable { mutableStateOf<Provider?>(null) }
    var requestOptions by rememberSaveable { mutableStateOf<Provider?>(null) }
    var addingCustom by rememberSaveable { mutableStateOf(false) }
    var customEditor by rememberSaveable { mutableStateOf<String?>(null) }
    var providerSearch by rememberSaveable { mutableStateOf("") }
    val matches = remember(providerSearch) {
        keyProviders.filter { it.label.contains(providerSearch.trim(), ignoreCase = true) }
    }
    val (saved, more) = matches.partition { it in viewModel.configured }
    val customMatches = viewModel.providerSettings.customProviders.filter {
        it.label.contains(providerSearch.trim(), ignoreCase = true)
    }
    val editKey: (Provider) -> Unit = {
        viewModel.resetKeyError()
        editor = it
    }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeader("Providers", onBack)
        LazyColumn(
            modifier = Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth(),
            contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item("search") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (viewModel.configured.isEmpty()) {
                        Text(
                            "Connect your ChatGPT plan or add a provider API key.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant
                        )
                    }
                    OutlinedTextField(
                        providerSearch, { providerSearch = it.take(80) },
                        Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Find a provider") },
                        leadingIcon = { Glyph(GlyphShape.SEARCH, colors.onSurfaceVariant, 18.dp) },
                        trailingIcon = if (providerSearch.isNotEmpty()) {
                            { GlyphButton(GlyphShape.CLOSE, "Clear provider search", { providerSearch = "" }) }
                        } else null,
                        shape = RoundedCornerShape(11.dp)
                    )
                    Text(
                        stringResource(R.string.provider_privacy),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                }
            }
            if (saved.isNotEmpty()) {
                item("saved") {
                    ProviderKeyGroup("Your providers", saved, viewModel, editKey, { removal = it }, { requestOptions = it }, onBrowseModels)
                }
            }
            item("custom") {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    SettingsSectionTitle("Custom providers")
                    customMatches.forEach { provider ->
                        ProviderRow(provider, if (provider.enabled) provider.baseUrl else "Disabled") {
                            BrowseProviderModels(provider, onBrowseModels)
                            TextButton(onClick = { customEditor = provider.name }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Edit") }
                        }
                    }
                    TextButton(onClick = { addingCustom = true }, enabled = viewModel.ready) {
                        ActionLabel(GlyphShape.PLUS, "Add custom provider")
                    }
                }
            }
            if (more.isNotEmpty()) {
                item("more") {
                    ProviderKeyGroup("More providers", more, viewModel, editKey, { removal = it }, { requestOptions = it }, onBrowseModels)
                }
            }
            if (matches.isEmpty() && customMatches.isEmpty()) {
                item("empty") {
                    SettingsStatus("No providers match your search.")
                }
            }
        }
    }

    if (addingCustom) CustomProviderDialog(viewModel, null) { addingCustom = false }
    viewModel.providerSettings.customProviders.firstOrNull { it.name == customEditor }?.let { provider ->
        CustomProviderDialog(viewModel, provider) { customEditor = null }
    }
    requestOptions?.let { provider -> BuiltInOptionsDialog(viewModel, provider) { requestOptions = null } }
    editor?.let { provider ->
        ProviderCredentialDialog(viewModel, provider) { editor = null }
    }
    removal?.let { provider ->
        AlertDialog(
            onDismissRequest = { removal = null },
            title = { Text("Remove ${provider.label} key?") },
            text = { Text("Add a key again to send new messages to this provider.") },
            confirmButton = {
                TextButton(onClick = { viewModel.removeKey(provider); removal = null }) {
                    Text("Remove key", color = colors.error)
                }
            },
            dismissButton = { TextButton(onClick = { removal = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ProviderKeyGroup(
    title: String,
    providers: List<Provider>,
    viewModel: ChatViewModel,
    onEdit: (Provider) -> Unit,
    onRemove: (Provider) -> Unit,
    onOptions: (Provider) -> Unit,
    onBrowseModels: (ProviderProfile) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        SettingsSectionTitle(title)
        Surface(
            color = colors.surface,
            border = BorderStroke(1.dp, colors.outline),
            shape = RoundedCornerShape(13.dp)
        ) {
            Column {
                providers.forEachIndexed { index, provider ->
                    ProviderKeyRow(
                        provider = provider,
                        connected = provider in viewModel.configured,
                        editing = viewModel.editingKey == provider,
                        onEdit = { onEdit(provider) },
                        onRemove = { onRemove(provider) },
                        onOptions = { onOptions(provider) },
                        onBrowseModels = onBrowseModels
                    )
                    if (index != providers.lastIndex) {
                        HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = colors.outlineVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderKeyRow(
    provider: Provider,
    connected: Boolean,
    editing: Boolean,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    onOptions: () -> Unit,
    onBrowseModels: (ProviderProfile) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember(provider) { mutableStateOf(false) }
    if (provider == Provider.CHATGPT) {
        ProviderRow(provider, if (connected) "Using ChatGPT plan" else "Use your subscription", modifier = Modifier.padding(horizontal = 12.dp)) {
            if (connected) BrowseProviderModels(provider, onBrowseModels, enabled = !editing)
            TextButton(onClick = onEdit, enabled = !editing) { Text(if (connected) "Manage" else "Connect") }
        }
        return
    }
    val status = if (!connected) null else if (provider.requiresKey) "Key saved" else "Connected"
    ProviderRow(provider, status, modifier = Modifier.padding(horizontal = 12.dp)) {
        BrowseProviderModels(provider, onBrowseModels, enabled = !editing)
        when {
            editing -> {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        Modifier.size(20.dp).semantics { contentDescription = "Connecting to ${provider.label}" },
                        strokeWidth = 2.dp
                    )
                }
            }
            !connected -> TextButton(
                onClick = onEdit,
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Add ${provider.label} key" }
            ) { ActionLabel(GlyphShape.KEY, "Add key", compact = true) }
            else -> {
                Box {
                    GlyphButton(GlyphShape.MORE, "Manage ${provider.label} key", { menu = true })
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Test or replace key") },
                            onClick = { menu = false; onEdit() }
                        )
                        DropdownMenuItem(
                            text = { Text("Remove key", color = colors.error) },
                            onClick = { menu = false; onRemove() }
                        )
                        DropdownMenuItem(
                            text = { Text("Request options") },
                            onClick = { menu = false; onOptions() }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderRow(
    provider: ProviderProfile,
    status: String?,
    modifier: Modifier = Modifier,
    actions: @Composable () -> Unit
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val compact = maxWidth / LocalDensity.current.fontScale < 320.dp
        if (compact) {
            Column(Modifier.padding(top = 8.dp)) {
                ProviderIdentity(provider, status, Modifier.fillMaxWidth())
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    actions()
                }
            }
        } else {
            Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                ProviderIdentity(provider, status, Modifier.weight(1f))
                actions()
            }
        }
    }
}

@Composable
private fun ProviderIdentity(provider: ProviderProfile, status: String?, modifier: Modifier) {
    Row(modifier.padding(end = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        ProviderMark(provider)
        Column(Modifier.weight(1f)) {
            Text(provider.label, style = MaterialTheme.typography.titleMedium)
            status?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun BrowseProviderModels(provider: ProviderProfile, onBrowse: (ProviderProfile) -> Unit, enabled: Boolean = true) {
    GlyphButton(GlyphShape.LAYERS, "Browse ${provider.label} models", { onBrowse(provider) }, enabled = enabled)
}

@Composable
internal fun ProviderCredentialDialog(viewModel: ChatViewModel, provider: ProviderProfile, onClose: () -> Unit) {
    when (provider) {
        is Provider -> {
            LaunchedEffect(provider) { viewModel.resetKeyError() }
            if (provider == Provider.CHATGPT) ChatGptAccountDialog(viewModel, onClose)
            else KeyDialog(provider, provider in viewModel.configured, viewModel, onClose)
        }
        is CustomProvider -> CustomProviderDialog(viewModel, provider, onClose)
    }
}

@Composable
private fun KeyDialog(
    provider: Provider,
    replacing: Boolean,
    viewModel: ChatViewModel,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val drafts: ProviderEditorDrafts = composeViewModel()
    var input by drafts.keyInput(provider)
    val close = { drafts.clearKey(provider); onClose() }
    var linkError by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val saving = viewModel.editingKey != null
    val loading = provider in viewModel.loadingModels
    val save = { viewModel.saveKey(provider, input, validate = true, onSaved = close) }
    val leave = rememberSettingsExit(input.isNotEmpty(), saving, close, save, canSave = input.isNotBlank() && !loading)

    AlertDialog(
        onDismissRequest = leave,
        title = { Text(if (replacing) "Manage ${provider.label} key" else "Add ${provider.label} API key") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val keyHint = when (provider) {
                    Provider.ANONROUTER -> "Paste an AnonRouter key in OpenAI-compatible mode."
                    Provider.INFERMATIC -> "Use the Core API key from your Infermatic settings."
                    Provider.INFERMATIC_CREDITS -> "Use the Credits API key from your Infermatic settings."
                    Provider.QWEN -> "Use an API key for Alibaba Model Studio’s Singapore endpoint."
                    Provider.SILICONFLOW -> "Use a SiliconFlow Global API key."
                    Provider.HUGGING_FACE -> "Use a Hugging Face token with Inference Providers permission."
                    Provider.POLLINATIONS -> "Use a Pollinations secret key with generation access."
                    else -> null
                }
                if (keyHint != null) Text(keyHint, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        if (it.length <= 4096) input = it
                        viewModel.resetKeyError()
                    },
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (replacing) "New API key (optional)" else "API key") },
                    singleLine = true,
                    isError = viewModel.keyError != null,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                )
                viewModel.keyError?.let { SettingsStatus(it, isError = true) }
                key(input) {
                    ConnectionTest(enabled = !saving && !loading && (replacing || input.isNotBlank())) {
                        viewModel.providerSettings.testBuiltIn(provider, input)
                    }
                }
                if (viewModel.keyCanSkipValidation) {
                    TextButton(
                        onClick = { viewModel.saveKey(provider, input, validate = false, onSaved = close) },
                        enabled = !saving && !loading && input.isNotBlank()
                    ) { Text("Save without checking") }
                }
                provider.keyPage?.takeIf(String::isNotBlank)?.let { keyPage ->
                    TextButton(onClick = {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, keyPage.toUri()))
                        } catch (_: ActivityNotFoundException) {
                            linkError = true
                        }
                    }) {
                        Text("Get an API key")
                        Spacer(Modifier.width(5.dp))
                        Glyph(GlyphShape.EXTERNAL, colors.primary, 14.dp)
                    }
                    if (linkError) Text(keyPage, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = save,
                enabled = input.isNotBlank() && !saving && !loading
            ) {
                if (saving) {
                    CircularProgressIndicator(Modifier.size(14.dp), color = colors.onSurfaceVariant, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (saving) "Connecting…" else "Save key")
            }
        },
        dismissButton = { TextButton(onClick = leave, enabled = !saving) { Text("Cancel") } }
    )
}

@Composable
fun ProviderMark(provider: ProviderProfile, size: Dp = 32.dp) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(size).background(colors.primaryContainer, RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            provider.label.first().uppercase(),
            color = colors.primary,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
        )
    }
}
