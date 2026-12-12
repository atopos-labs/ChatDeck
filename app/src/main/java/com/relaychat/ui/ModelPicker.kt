package com.relaychat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.relaychat.ChatViewModel
import com.relaychat.R
import com.relaychat.data.CatalogFeature
import com.relaychat.data.ChatModel
import com.relaychat.data.ChatInputRequirements
import com.relaychat.data.Provider
import com.relaychat.data.ModelCapability
import com.relaychat.data.ModelFavorites
import com.relaychat.data.ModelModality
import com.relaychat.data.ModelTokenRates
import com.relaychat.data.ProviderProfile
import com.relaychat.data.UsageSpendStore
import com.relaychat.data.modelKey
import com.relaychat.data.normalizeModelId
import com.relaychat.data.supportsAttachmentInput
import com.relaychat.data.missingChatInputs
import com.relaychat.network.ChatFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private val favoriteEditsSaver = mapSaver<Map<String, List<String>>>(
    save = { edits -> edits.mapValues { ArrayList(it.value) } },
    restore = { edits -> edits.mapValues { (_, ids) -> (ids as List<*>).filterIsInstance<String>() } }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickModelPicker(
    viewModel: ChatViewModel,
    current: ChatModel?,
    requiredInputs: Set<ModelModality>,
    branching: Boolean,
    onBrowse: () -> Unit,
    onDismiss: () -> Unit,
    onSelect: (ChatModel) -> Unit
) {
    val context = LocalContext.current
    val favoriteStore = remember(context) { ModelFavorites(context) }
    val providers = (liveProviders + viewModel.providerSettings.customProviders)
        .filter { it in viewModel.configured }
        .sortedBy { it.name != current?.provider?.name }
    val catalog = viewModel.models
    LaunchedEffect(Provider.CHATGPT in providers) {
        if (Provider.CHATGPT in providers && Provider.CHATGPT !in catalog) viewModel.refreshModels(Provider.CHATGPT)
    }
    val candidates = remember(providers, catalog, current) {
        val favoritesAndRecents = providers.flatMap { provider ->
            val known = catalog[provider].orEmpty().associateBy { it.id }
            favoriteStore.load(provider.name).map { id -> known[id] ?: ChatModel(provider, id, id) } +
                viewModel.recentModels.load(provider).map { known[it.id] ?: it }
        }
        (listOfNotNull(current?.takeIf { it.provider in providers }) + favoritesAndRecents +
            providers.flatMap { catalog[it].orEmpty() })
            .filter { model -> model.provider != Provider.CHATGPT || catalog[Provider.CHATGPT].orEmpty().any { it.id == model.id } }
            .distinctBy { it.favoriteKey() }
    }
    val catalogOnlyIds = remember(providers) { providers.associate { it.name to favoriteStore.catalogOnly(it.name) } }
    val options = candidates.asSequence().map(viewModel::resolveModel)
        .filter {
            (it.catalogInfo?.chatCompatible ?: (it.id !in catalogOnlyIds[it.provider.name].orEmpty())) &&
                it.meetsPickerInputs(requiredInputs)
        }
        .take(6).toList()
    val sheet = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            Text(if (branching) "Try another model" else "Choose a model",
                Modifier.padding(horizontal = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (requiredInputs.isNotEmpty()) {
                Text(
                    "Needs ${requiredInputs.joinToString { it.inputLabel.lowercase() }} input",
                    Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (options.isEmpty()) {
                Text(
                    if (providers.isEmpty()) "Connect a provider to choose a model." else "No compatible quick picks found.",
                    Modifier.padding(horizontal = 12.dp, vertical = 16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(options, key = { it.favoriteKey() }) { model ->
                        val selectedModel = model.favoriteKey() == current?.favoriteKey()
                        ListItem(
                            content = { Text(model.label) },
                            supportingContent = { Text(model.provider.label) },
                            leadingContent = { ProviderMark(model.provider, 28.dp) },
                            trailingContent = if (selectedModel) ({
                                Glyph(GlyphShape.CHECK, MaterialTheme.colorScheme.primary, 20.dp)
                            }) else null,
                            modifier = Modifier.semantics { selected = selectedModel }
                                .clickable(onClickLabel = if (branching) "Start branch" else "Use model") { onSelect(model) }
                        )
                    }
                }
            }
            TextButton(onClick = onBrowse, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Browse all models")
            }
        }
    }
}

@Composable
fun ModelPicker(
    viewModel: ChatViewModel,
    selected: ChatModel?,
    branching: Boolean,
    onDismiss: () -> Unit,
    onSettings: () -> Unit,
    requiredInputs: Set<ModelModality> = emptySet(),
    needsTextReply: Boolean = false,
    catalogProvider: ProviderProfile? = null,
    onSelect: ((ChatModel) -> Unit)? = null
) {
    val managing = onSelect == null
    val requirements = ChatInputRequirements(requiredInputs, mediaBytes = 0, needsTextReply = needsTextReply)
    fun acceptsReply(model: ChatModel) = requirements.acceptsReply(model)
    val colors = MaterialTheme.colorScheme
    val providers = liveProviders + viewModel.providerSettings.customProviders
    var providerName by rememberSaveable {
        val start = selected?.provider ?: providers.firstOrNull { it in viewModel.configured } ?: Provider.OPENAI
        mutableStateOf(start.name)
    }
    val provider = catalogProvider ?: providers.firstOrNull { it.name == providerName } ?: Provider.OPENAI
    var search by rememberSaveable(provider.name) { mutableStateOf("") }
    var modelFilters by rememberSaveable { mutableIntStateOf(0) }
    var lowestPrice by rememberSaveable { mutableStateOf(false) }
    var custom by rememberSaveable(provider.name) { mutableStateOf(false) }
    var choiceId by rememberSaveable(provider.name) { mutableStateOf<String?>(null) }
    var manualModelId by rememberSaveable(provider.name) { mutableStateOf<String?>(null) }
    var editingModelRef by rememberSaveable(provider.name) { mutableStateOf<List<String>?>(null) }
    fun editModel(model: ChatModel?) {
        editingModelRef = model?.let { arrayListOf(it.provider.name, it.id, it.label) }
    }
    val editingModel = editingModelRef?.let { (id, modelId, label) ->
        providers.firstOrNull { it.name == id }?.let { ChatModel(it, modelId, label) }
    }
    var viewingModel by remember(provider.name) { mutableStateOf<ChatModel?>(null) }
    var credentialProviderId by rememberSaveable { mutableStateOf<String?>(null) }
    val credentialProvider = providers.firstOrNull { it.name == credentialProviderId }
    var allFavorites by rememberSaveable { mutableStateOf(false) }
    var allFavoritesSearch by rememberSaveable { mutableStateOf("") }
    var allFavoritesFilters by rememberSaveable { mutableIntStateOf(0) }
    var allFavoritesChoice by rememberSaveable { mutableStateOf<String?>(null) }
    val providerListState = rememberLazyListState()
    val allFavoritesListState = rememberLazyListState()
    val context = LocalContext.current
    val spendStore = remember(context) { UsageSpendStore.get(context) }
    val spend by spendStore.preferences.collectAsStateWithLifecycle()
    val pricingRefresh by spendStore.refresh.collectAsStateWithLifecycle()
    val rates = spend.rates
    val includeAnonRouter = provider == Provider.ANONROUTER || Provider.ANONROUTER in viewModel.configured
    LaunchedEffect(spendStore, includeAnonRouter) { spendStore.refreshPrices(includeAnonRouter = includeAnonRouter) }
    val favoritesStore = remember { ModelFavorites(context) }
    val scope = rememberCoroutineScope()
    var pendingFavorites by rememberSaveable(stateSaver = favoriteEditsSaver) { mutableStateOf(emptyMap()) }
    var favoritesRevision by remember { mutableIntStateOf(0) }
    var savingFavorites by remember { mutableStateOf(false) }
    var favoritesError by remember { mutableStateOf(false) }
    var leaveWithPendingFavorites by remember { mutableStateOf<(() -> Unit)?>(null) }
    var manageFavorites by rememberSaveable(provider.name) { mutableStateOf(false) }
    val browsing = catalogProvider != null
    val savedFavorites = remember(providers, favoritesRevision, managing) {
        providers.associate { it.name to favoritesStore.load(it.name, includeCatalogOnly = managing) }
    }
    val storedCatalogOnly = remember(providers, favoritesRevision) {
        providers.associate { it.name to favoritesStore.catalogOnly(it.name) }
    }
    fun favoritesFor(provider: ProviderProfile) = pendingFavorites[provider.name] ?: savedFavorites[provider.name].orEmpty()
    val favoriteIds = favoritesFor(provider)
    fun updateFavorites(forProvider: ProviderProfile, ids: List<String>) {
        pendingFavorites = if (ids == savedFavorites[forProvider.name].orEmpty()) pendingFavorites - forProvider.name
        else pendingFavorites + (forProvider.name to ids)
        favoritesError = false
    }
    fun leavePicker(action: () -> Unit) {
        if (!savingFavorites) {
            if (pendingFavorites.isEmpty()) action() else leaveWithPendingFavorites = action
        }
    }
    val goBack = {
        if (!savingFavorites) {
            if (allFavorites) allFavorites = false else leavePicker(onDismiss)
        }
    }
    BackHandler(savingFavorites || pendingFavorites.isNotEmpty() || allFavorites, onBack = goBack)
    val configuredProviders = viewModel.configured
    val connected = provider in configuredProviders
    var browsedModels by remember(provider, connected, viewModel.providerCatalogRevision) { mutableStateOf(emptyList<ChatModel>()) }
    var browseLoading by remember(provider) { mutableStateOf(false) }
    var browseError by remember(provider) { mutableStateOf<String?>(null) }
    var browseRefresh by remember { mutableIntStateOf(0) }
    val loading = if (browsing) browseLoading else provider in viewModel.loadingModels
    val modelError = if (browsing) browseError else viewModel.modelErrors[provider]
    val rawCatalog = if (browsing) browsedModels else viewModel.models[provider].orEmpty()
    val catalog by remember(rawCatalog, viewModel) {
        derivedStateOf { rawCatalog.map(viewModel::resolveModel) }
    }
    fun catalogOnly(model: ChatModel): Boolean = model.catalogInfo?.chatCompatible?.not()
        ?: (model.id in storedCatalogOnly[model.provider.name].orEmpty())
    fun catalogState(forProvider: ProviderProfile): ModelCatalogState {
        if (forProvider == provider && browsing) return when {
            browseLoading -> ModelCatalogState.LOADING
            browseError != null -> ModelCatalogState.UNAVAILABLE
            else -> ModelCatalogState.LOADED
        }
        return when (forProvider) {
            in viewModel.loadingModels -> ModelCatalogState.LOADING
            in viewModel.modelErrors -> ModelCatalogState.UNAVAILABLE
            in viewModel.models -> ModelCatalogState.LOADED
            else -> ModelCatalogState.NOT_LOADED
        }
    }
    val refresh = { if (browsing) browseRefresh++ else viewModel.refreshModels(provider) }
    val current = selected?.let(viewModel::resolveModel)
    val recent = remember(provider.name) { viewModel.recentModels.load(provider) }
    val availableById = remember(catalog, current, provider, recent, favoriteIds) {
        if (provider == Provider.CHATGPT) catalog.associateBy { it.id }
        else (catalog + listOfNotNull(current?.takeIf { it.provider.name == provider.name }) + recent +
            favoriteIds.map { ChatModel(provider, it, it) }).distinctBy { it.id }.associateBy { it.id }
    }
    val query = search.trim()
    val terms = remember(query) { query.split(Regex("\\s+")).filter(String::isNotEmpty) }
    val sections = pickerSections(
        catalog, favoriteIds, recent, availableById, requiredInputs, terms,
        matchesFilters = { model ->
            acceptsReply(model) && model.matchesModelFilters(modelFilters, model.id in favoriteIds, connected, catalogOnly(model), managing)
        },
        resolve = viewModel::resolveModel
    )
    val availableModels = if (lowestPrice) (sections.favorites + sections.recent + sections.catalog).sortedByLowestPrice(rates)
    else sections.catalog
    val allFavoriteModels = if (allFavorites) providers.flatMap { candidate ->
        val ids = favoritesFor(candidate)
        if (ids.isEmpty()) emptyList() else {
            if (candidate == Provider.CHATGPT) {
                return@flatMap (if (candidate == provider) catalog else viewModel.models[candidate].orEmpty())
                    .filter { it.id in ids }.map(viewModel::resolveModel)
            }
            val known = if (candidate == provider) availableById else
                (viewModel.recentModels.load(candidate) + viewModel.models[candidate].orEmpty()).associateBy(ChatModel::id)
            ids.map { id -> viewModel.resolveModel(known[id] ?: ChatModel(candidate, id, id)) }
        }
    } else emptyList()
    val allFavoriteTerms = allFavoritesSearch.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val matchingFavorites = allFavoriteModels.filter { model ->
        val isCatalogOnly = catalogOnly(model)
        (managing || !isCatalogOnly) && acceptsReply(model) && model.meetsPickerInputs(requiredInputs) &&
            model.matchesModelFilters(allFavoritesFilters, true, model.provider in configuredProviders, isCatalogOnly, managing) &&
            allFavoriteTerms.all { term ->
                model.label.contains(term, ignoreCase = true) || model.id.contains(term, ignoreCase = true) ||
                    model.provider.label.contains(term, ignoreCase = true)
            }
    }
    val visibleFavorites = if (lowestPrice) matchingFavorites.sortedByLowestPrice(rates) else matchingFavorites
    val selectedChoice = when {
        allFavorites -> visibleFavorites.firstOrNull { it.favoriteKey() == allFavoritesChoice }
        !connected -> null
        choiceId != null -> availableById[choiceId]?.let(viewModel::resolveModel)
            ?: manualModelId?.takeIf { provider != Provider.CHATGPT && it == choiceId }?.let { viewModel.resolveModel(ChatModel(provider, it, it)) }
        current?.provider?.name == provider.name -> availableById[current.id]
        else -> null
    }
    val choice = selectedChoice?.takeIf {
        allFavorites || (modelFilters == 0 && query.isEmpty()) || sections.contains(it.id) || it.id == manualModelId
    }

    fun saveFavorites(afterSave: () -> Unit = {}) {
        val edits = pendingFavorites
        val catalogOnlyUpdates = if (managing) edits.mapValues { (name, ids) ->
            val known = if (name == provider.name) availableById else
                viewModel.models.entries.firstOrNull { it.key.name == name }?.value.orEmpty().associateBy(ChatModel::id)
            ids.filterTo(mutableSetOf()) { id -> known[id]?.let(::catalogOnly) ?: (id in storedCatalogOnly[name].orEmpty()) }
        } else emptyMap()
        savingFavorites = true
        favoritesError = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) { favoritesStore.save(edits, catalogOnlyUpdates) }
                favoritesRevision++
                pendingFavorites = emptyMap()
                afterSave()
            } catch (_: IOException) {
                favoritesError = true
            } finally {
                savingFavorites = false
            }
        }
    }

    LaunchedEffect(provider, connected, browsing, browseRefresh, viewModel.providerCatalogRevision) {
        if (connected && browsing) {
            browseLoading = true
            browseError = null
            try {
                browsedModels = viewModel.browseProviderCatalog(provider)
            } catch (failure: ChatFailure) {
                browseError = failure.message ?: "Couldn’t load the provider catalog."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                browseError = "Couldn’t load the provider catalog. Check the provider settings and try again."
            } finally {
                browseLoading = false
            }
        } else if (connected && provider !in viewModel.models) viewModel.refreshModels(provider)
    }

    val renderModel: @Composable (ChatModel) -> Unit = { model ->
        val ids = favoritesFor(model.provider)
        val favorite = model.id in ids
        ModelRow(
            model = model,
            price = rates[model.modelKey],
            loadingPrice = pricingRefresh.running,
            isSelected = model.favoriteKey() == choice?.favoriteKey(),
            favorite = favorite,
            fitsAttachments = requiredInputs.any { it != ModelModality.TEXT },
            canEditFavorites = !savingFavorites,
            showDetails = managing,
            showProvider = allFavorites,
            providerConfigured = model.provider in configuredProviders,
            catalogOnly = catalogOnly(model),
            catalogState = catalogState(model.provider),
            onDetails = { viewingModel = model },
            onFavorite = { updateFavorites(model.provider, if (favorite) ids - model.id else ids + model.id) },
            onClick = {
                if (allFavorites) {
                    allFavoritesChoice = model.favoriteKey()
                    if (model.provider in viewModel.configured && model.provider !in viewModel.models) {
                        viewModel.refreshModels(model.provider)
                    }
                } else choiceId = model.id
            }
        )
    }

    Column(Modifier.fillMaxSize()) {
        val title = when {
            allFavorites -> "All favorites"
            catalogProvider != null -> "${provider.label} models"
            managing -> "Models"
            branching -> "Try another model"
            requiredInputs.isNotEmpty() -> "Switch model"
            else -> "Choose a model"
        }
        PageHeader(title, onBack = goBack) {
            if (!managing && choice != null) {
                GlyphButton(GlyphShape.SETTINGS, "Model settings", { editModel(choice) }, enabled = !savingFavorites)
            }
        }
        LazyColumn(
            Modifier.weight(1f),
            state = if (allFavorites) allFavoritesListState else providerListState,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (allFavorites) {
                item("favorites-search") {
                    LibrarySearch(allFavoritesSearch, "Search favorites", { allFavoritesSearch = it.take(100) })
                }
                item("favorites-filters") {
                    ModelFilterChips(allFavoritesFilters, lowestPrice, { lowestPrice = it }, showFavorites = false) {
                        allFavoritesFilters = it
                    }
                }
                items(visibleFavorites, key = { it.favoriteKey() }) { renderModel(it) }
                if (visibleFavorites.isEmpty()) item("favorites-empty") {
                    ModelFilterEmptyState(
                        when {
                            allFavoriteModels.isEmpty() -> "Star a model to find it here."
                            allFavoritesFilters != 0 -> "No favorites match your filters."
                            allFavoritesSearch.isNotBlank() -> "No favorites match your search."
                            else -> "No favorites support these attachments."
                        },
                        canClear = allFavoritesFilters != 0 || allFavoritesSearch.isNotBlank(),
                        onClear = { allFavoritesFilters = 0; allFavoritesSearch = "" }
                    )
                }
                return@LazyColumn
            }
            if (!managing && current != null) {
                item("current") { CurrentModel(current, rates[current.modelKey], pricingRefresh.running) }
            }
            if (!managing && (branching || requiredInputs.isNotEmpty())) {
                item("intro") {
                    Text(
                        if (needsTextReply) "Showing models that accept and return text."
                        else if (requiredInputs.isNotEmpty()) "Showing models that accept ${requiredInputs.joinToString { it.inputLabel.lowercase() }}."
                        else stringResource(R.string.branch_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                }
            }
            if (catalogProvider == null) {
                item("provider") {
                    ProviderMenu(provider, providers, viewModel.configured, enabled = !savingFavorites) { providerName = it.name }
                    TextButton(onClick = { allFavorites = true }, enabled = !savingFavorites) {
                        ActionLabel(GlyphShape.STAR, "All favorites")
                    }
                }
            }
            when {
                !connected -> item("missingKey") {
                    Text(
                        if (provider == Provider.CHATGPT) "Connect your ChatGPT account to see models available with your plan."
                        else if (provider.enabled) "Add an API key for ${provider.label} to use its models."
                        else "Enable ${provider.label} in Settings to use its models.",
                        color = colors.onSurfaceVariant
                    )
                }
                else -> {
                    if (choice != null && choice.id == manualModelId && !sections.contains(choice.id)) {
                        item("selectedModel") {
                            Text("Selected model", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                            Text(choice.label, style = MaterialTheme.typography.titleMedium)
                            ModelPriceLabel(rates[choice.modelKey], pricingRefresh.running)
                        }
                    }
                    item("search") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            LibrarySearch(search, "Search models", { search = it.take(100) }, Modifier.weight(1f))
                            GlyphButton(GlyphShape.RETRY, "Refresh models", { refresh() }, enabled = !loading)
                        }
                    }
                    item("model-filters") {
                        ModelFilterChips(modelFilters, lowestPrice, { lowestPrice = it }) { modelFilters = it }
                    }
                    if (favoriteIds.isNotEmpty()) item("favorites") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            if (!lowestPrice) Text("Favorites", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                            else Spacer(Modifier.weight(1f))
                            TextButton(onClick = { manageFavorites = true }, enabled = !savingFavorites) { Text("Manage favorites") }
                        }
                    }
                    if (!lowestPrice) items(sections.favorites, key = { "model:" + it.id }) { renderModel(it) }
                    if (!lowestPrice && sections.recent.isNotEmpty()) {
                        item("recent") { Text("Recent models", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium) }
                        items(sections.recent, key = { "model:" + it.id }) { renderModel(it) }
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
                                Text(modelError, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.error, style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = { refresh() }) { Text("Reload models") }
                            }
                        }
                    }
                    val filteringAvailableModels = availableById.isNotEmpty() && (modelFilters != 0 || query.isNotEmpty())
                    if (!loading && sections.isEmpty() && (modelError == null || filteringAvailableModels)) {
                        item("empty") {
                            ModelFilterEmptyState(
                                when {
                                    modelFilters != 0 -> "No models match your filters."
                                    query.isNotEmpty() -> "No models match your search."
                                    requiredInputs.isNotEmpty() -> "No compatible models listed. Try another provider."
                                    provider == Provider.CHATGPT -> "No models are available for this ChatGPT account."
                                    else -> "No models are listed for this key."
                                },
                                canClear = modelFilters != 0 || query.isNotEmpty(),
                                onClear = { modelFilters = 0; search = "" }
                            )
                        }
                    }
                    if (availableModels.isNotEmpty()) {
                        item("available") { Text("Available models", style = MaterialTheme.typography.titleMedium) }
                        items(availableModels, key = { "model:" + it.id }) { renderModel(it) }
                    }
                    if (provider != Provider.CHATGPT) item("custom") {
                        TextButton(onClick = { custom = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                            ActionLabel(GlyphShape.PLUS, "Enter model ID")
                        }
                    }
                }
            }
        }
        if (pendingFavorites.isNotEmpty()) {
            TextButton(
                onClick = { saveFavorites() },
                enabled = !savingFavorites,
                modifier = Modifier.align(Alignment.End).padding(horizontal = 18.dp)
            ) { Text(if (savingFavorites) "Saving…" else "Save favorites") }
        }
        if (favoritesError) {
            Text("Could not save model favorites.", Modifier.padding(horizontal = 18.dp), color = colors.error)
        }
        val actionProvider = choice?.provider ?: provider.takeUnless { allFavorites }
        val needsKey = actionProvider != null && actionProvider !in viewModel.configured
        val incompatibility = choice?.let(requirements::failureFor)
        if (!managing && !needsKey && incompatibility != null) {
            Text(incompatibility, Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.error)
        }
        Button(
            onClick = {
                if (needsKey) {
                    credentialProviderId = viewModel.providerSettings.provider(actionProvider.name)?.name
                    if (credentialProviderId == null) leavePicker(onSettings)
                } else if (managing) editModel(choice)
                else choice?.let { model -> leavePicker { onSelect(model) } }
            },
            enabled = !savingFavorites && (needsKey || (choice != null && (managing || !catalogOnly(choice)) &&
                incompatibility == null)),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp).heightIn(min = 48.dp),
            shape = RoundedCornerShape(11.dp)
        ) {
            Text(
                when {
                    needsKey && actionProvider == Provider.CHATGPT -> "Connect ChatGPT"
                    needsKey -> if (!actionProvider.enabled) "Enable provider" else "Add API key"
                    managing && choice != null && catalogOnly(choice) -> "Model details"
                    managing -> "Edit model settings"
                    branching -> "Start branch"
                    else -> "Use model"
                }
            )
        }
    }
    if (manageFavorites) {
        ManageFavorites(favoriteIds.mapNotNull(availableById::get), onDismiss = { manageFavorites = false }) { index, direction ->
            val next = favoriteIds.toMutableList()
            val target = index + direction
            if (index in next.indices && target in next.indices) {
                val moved = next.removeAt(index)
                next.add(target, moved)
                updateFavorites(provider, next)
            }
        }
    }
    if (custom) {
        CustomModelDialog(
            provider,
            isCatalogOnly = { catalogOnly(availableById[it.id] ?: it) },
            inputFailure = { requirements.failureFor(viewModel.resolveModel(it)) },
            onDismiss = { custom = false },
            onEdit = { model ->
                custom = false
                manualModelId = model.id
                choiceId = model.id
                editModel(viewModel.resolveModel(model))
            },
            onSelect = onSelect?.let { select ->
                { model ->
                    custom = false
                    leavePicker { select(viewModel.resolveModel(model)) }
                }
            }
        )
    }
    fun latestModel(original: ChatModel): ChatModel {
        val latest = if (original.provider == provider) availableById[original.id] else
            viewModel.models[original.provider]?.firstOrNull { it.id == original.id }
        return latest ?: original
    }

    viewingModel?.let { viewing ->
        val model = latestModel(viewing)
        ModelSettingsDialog(viewModel, model, catalogState(model.provider), readOnly = true, catalogOnly = catalogOnly(model),
            onEdit = if (catalogOnly(model)) null else ({ viewingModel = null; editModel(model) })) {
            viewingModel = null
        }
    }
    editingModel?.let { editing ->
        val model = latestModel(editing)
        ModelSettingsDialog(viewModel, model, catalogState(model.provider), readOnly = catalogOnly(model)) { editModel(null) }
    }
    credentialProvider?.let { ProviderCredentialDialog(viewModel, it) { credentialProviderId = null } }
    leaveWithPendingFavorites?.let { leave ->
        UnsavedChangesDialog(
            message = "Save your favorite changes before leaving?",
            onKeepEditing = { leaveWithPendingFavorites = null },
            onDiscard = {
                leaveWithPendingFavorites = null
                pendingFavorites = emptyMap()
                favoritesError = false
                leave()
            },
            onSave = {
                leaveWithPendingFavorites = null
                saveFavorites(leave)
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelFilterChips(
    filters: Int, lowestPrice: Boolean, onPriceSort: (Boolean) -> Unit, showFavorites: Boolean = true,
    onChange: (Int) -> Unit
) {
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (filter in ModelListFilter.entries) {
                if (filter == ModelListFilter.FAVORITES && !showFavorites) continue
                FilterChip(
                    selected = filter.isActive(filters),
                    onClick = { onChange(filters xor filter.mask) },
                    label = { Text(filter.label) }
                )
            }
            FilterChip(selected = lowestPrice, onClick = { onPriceSort(!lowestPrice) }, label = { Text("Lowest price") })
        }
        if (lowestPrice) {
            Text("Input price first, then output price. Unpriced models appear last.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ModelFilterEmptyState(message: String, canClear: Boolean, onClear: () -> Unit) {
    Column {
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (canClear) TextButton(onClick = onClear) { Text("Clear search and filters") }
    }
}

@Composable
private fun ProviderMenu(
    selected: ProviderProfile,
    providers: List<ProviderProfile>,
    configured: Set<ProviderProfile>,
    enabled: Boolean,
    onSelect: (ProviderProfile) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val sortedProviders = providers.sortedByDescending { it in configured }

    Box(Modifier.fillMaxWidth()) {
        Surface(
            onClick = { expanded = true },
            enabled = enabled,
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
            expanded = expanded && enabled,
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
                                    provider == Provider.CHATGPT -> "Using ChatGPT plan"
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
    model: ChatModel, price: ModelTokenRates?, loadingPrice: Boolean, isSelected: Boolean, favorite: Boolean, fitsAttachments: Boolean,
    canEditFavorites: Boolean, showDetails: Boolean, showProvider: Boolean, providerConfigured: Boolean,
    catalogOnly: Boolean, catalogState: ModelCatalogState,
    onDetails: () -> Unit, onFavorite: () -> Unit, onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val selectionColor = colors.primary
    val favoriteColor = colors.tertiary
    val imageReady = model.isImageReady(providerConfigured, catalogOnly)
    val imageStatus = when {
        imageReady && showDetails -> "Images ready in ChatDeck"
        catalogOnly || imageReady -> null
        model.supportsAttachmentInput(ModelModality.IMAGE) -> "Images need provider setup"
        model.hasSettingsOverride && model.reportsImageInput() -> "Images disabled in model settings"
        model.reportsImageInput() -> "Images need model setup"
        else -> null
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { selected = isSelected },
        color = if (isSelected) selectionColor.copy(alpha = 0.10f).compositeOver(colors.surfaceContainerLowest)
        else colors.surfaceContainerLowest,
        shape = MaterialTheme.shapes.medium,
        border = if (isSelected) BorderStroke(1.5.dp, selectionColor) else BorderStroke(1.dp, colors.outlineVariant)
    ) {
        Column {
            Row(
                Modifier.heightIn(min = 64.dp).padding(start = 12.dp, end = 3.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(model.label, style = MaterialTheme.typography.titleMedium)
                    if (showProvider) {
                        val status = when {
                            !model.provider.enabled -> " · Disabled"
                            !providerConfigured && model.provider == Provider.CHATGPT -> " · Sign-in needed"
                            !providerConfigured -> " · API key needed"
                            else -> ""
                        }
                        Text(model.provider.label + status, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                    if (model.id != model.label) {
                        Text(
                            model.id,
                            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    ModelPriceLabel(price, loadingPrice)
                    if (!showDetails) {
                        Text(
                            model.inputSummary(showImageReadiness = imageReady),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                        )
                        ModelCapabilityBadges(model.pickerFeatureBadges())
                    }
                    if (imageStatus != null) {
                        Text(
                            imageStatus, style = MaterialTheme.typography.labelSmall,
                            color = if (imageReady) colors.tertiary else colors.onSurfaceVariant
                        )
                    }
                    if (catalogOnly) Text("Catalog only", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    if (fitsAttachments && providerConfigured && !catalogOnly) {
                        Text("Fits attachments", style = MaterialTheme.typography.labelSmall, color = colors.onTertiaryContainer)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isSelected) {
                        Box(Modifier.size(20.dp).background(selectionColor, CircleShape), contentAlignment = Alignment.Center) {
                            Glyph(GlyphShape.CHECK, colors.onPrimary, 15.dp)
                        }
                    }
                    IconToggleButton(checked = favorite, onCheckedChange = { onFavorite() }, enabled = canEditFavorites) {
                        Glyph(
                            GlyphShape.STAR, if (favorite) favoriteColor else colors.onSurfaceVariant, 24.dp,
                            if (favorite) "Remove ${model.label} from favorites" else "Add ${model.label} to favorites",
                            filled = favorite
                        )
                    }
                }
            }
            if (showDetails) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val badges = remember(model.catalogInfo, model.settings.capabilities) {
                        model.modelSummaryBadges(includePickerCapabilities = true)
                    }
                    val tokens = remember(model.catalogInfo) { model.modelTokenSummary() }
                    ModelCapabilityBadges(badges)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val summary = if (tokens.isEmpty() && badges.isEmpty()) model.reportedCapabilities(catalogState) else tokens
                        if (summary.isEmpty()) Spacer(Modifier.weight(1f))
                        else Text(summary, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        TextButton(onClick = onDetails, modifier = Modifier.semantics {
                            contentDescription = "Details for ${model.label}"
                        }) {
                            Text("Details")
                            Glyph(GlyphShape.RIGHT, colors.onSurfaceVariant, 14.dp)
                        }
                    }
                }
            }
        }
    }
}

private fun ChatModel.favoriteKey(): String = "${provider.name}\n$id"

@Composable
private fun CurrentModel(model: ChatModel, price: ModelTokenRates?, loadingPrice: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = colors.surfaceVariant) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("Current model", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            Text(model.label, style = MaterialTheme.typography.titleMedium)
            Text("${model.provider.label} · ${model.inputSummary()}", style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
            ModelPriceLabel(price, loadingPrice)
        }
    }
}

@Composable
private fun ModelPriceLabel(price: ModelTokenRates?, loading: Boolean) {
    val label = when {
        price != null -> "${price.input.usd()} input · ${price.output.usd()} output per 1M tokens"
        loading -> "Looking up price…"
        else -> "Price unavailable"
    }
    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ManageFavorites(models: List<ChatModel>, onDismiss: () -> Unit, onMove: (Int, Int) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Manage favorites") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                models.forEachIndexed { index, model ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(model.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { onMove(index, -1) }, enabled = index > 0) { Text("Up") }
                        TextButton(onClick = { onMove(index, 1) }, enabled = index < models.lastIndex) { Text("Down") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

private val ModelModality.inputLabel: String
    get() = when (this) {
        ModelModality.TEXT -> "Text"
        ModelModality.IMAGE -> "Images"
        ModelModality.AUDIO -> "Audio"
        ModelModality.VIDEO -> "Video"
        ModelModality.FILE -> "Files"
    }

internal fun ChatModel.inputSummary(showImageReadiness: Boolean = false): String {
    val media = listOf(ModelModality.IMAGE, ModelModality.AUDIO, ModelModality.VIDEO)
        .filter(::supportsAttachmentInput)
    if (media.isEmpty() && supportsInput(ModelModality.TEXT)) return when {
        hasSettingsOverride -> "Text enabled manually"
        catalogInfo?.inputs.isNullOrEmpty() -> "Text enabled · Input capabilities unreported"
        else -> "Text enabled"
    }
    val inputs = if (supportsInput(ModelModality.TEXT)) listOf(ModelModality.TEXT) + media else media
    return inputs.joinToString(" · ") {
        if (it == ModelModality.IMAGE && showImageReadiness) "Images ready in ChatDeck" else it.inputLabel
    }.ifBlank { "Input support unavailable" }
}

internal enum class ModelCatalogState { NOT_LOADED, LOADING, UNAVAILABLE, LOADED }

internal fun ChatModel.reportedCapabilities(state: ModelCatalogState): String {
    val inputs = catalogInfo?.inputs.orEmpty()
    val details = listOfNotNull(inputs.takeIf { it.isNotEmpty() }?.let { "Inputs ${it.joinToString()}" }) +
        catalogDetails(reportedOnly = true)
    if (details.isNotEmpty()) {
        val prefix = if (state == ModelCatalogState.UNAVAILABLE) "Last known · " else ""
        return prefix + details.joinToString(" · ")
    }
    return when (state) {
        ModelCatalogState.NOT_LOADED -> "Catalog not loaded"
        ModelCatalogState.LOADING -> "Loading catalog…"
        ModelCatalogState.UNAVAILABLE -> "Catalog unavailable"
        ModelCatalogState.LOADED -> "Capabilities not reported for this model"
    }
}

internal fun ChatModel.reportedFeatureLabels(
    includeConfigured: Boolean = false, includeReasoningAndTools: Boolean = true
): List<String> = buildList {
    val capabilities = catalogInfo?.capabilities.orEmpty() + settings.capabilities.takeIf { includeConfigured }.orEmpty()
    if (includeReasoningAndTools && ModelCapability.REASONING in capabilities) add("Reasoning")
    if (includeReasoningAndTools && ModelCapability.TOOLS in capabilities) add("Tools")
    val features = catalogInfo?.features.orEmpty()
    if (CatalogFeature.STREAMING in features) add("Streaming")
    if (CatalogFeature.WEB_ACCESS in features) add("Provider web access")
    if (CatalogFeature.STRUCTURED_OUTPUTS in features) add("Structured outputs")
    if (CatalogFeature.CODE_EXECUTION in features) add("Provider code execution")
}

internal fun ChatModel.catalogDetails(reportedOnly: Boolean = false): List<String> = buildList {
    val configured = settings.takeUnless { reportedOnly }
    addAll(reportedFeatureLabels(includeConfigured = !reportedOnly))
    val listedOutputs = catalogInfo?.outputs.orEmpty()
    if (listedOutputs.isNotEmpty()) {
        add("Outputs ${listedOutputs.joinToString()}")
    } else if (configured != null && configured.outputModalities.any { it != ModelModality.TEXT }) {
        add("Configured outputs ${configured.outputModalities.joinToString { it.name.lowercase() }}")
    }
    (catalogInfo?.contextTokens ?: configured?.contextTokens)?.let { add("${compactNumber(it)} context tokens") }
    catalogInfo?.inputTokens?.let { add("${compactNumber(it)} max input tokens") }
    (catalogInfo?.outputTokens ?: configured?.maxOutputTokens)?.let { add("${compactNumber(it)} max output tokens") }
}

internal fun modelHeaderLabel(name: String, fits: (String) -> Boolean): String {
    if (fits(name)) return name
    val words = Regex("[^\\s/-]+").findAll(name).toList()
    for (suffixWords in minOf(3, words.size - 2) downTo 1) {
        val suffix = name.substring(words[words.size - suffixWords].range.first)
        for (prefixWords in minOf(2, words.size - suffixWords - 1) downTo 1) {
            val prefix = name.substring(0, words[prefixWords - 1].range.last + 1)
            val candidate = "$prefix … $suffix"
            if (fits(candidate)) return candidate
        }
    }
    val last = words.lastOrNull()?.let { "… ${name.substring(it.range.first)}" }
    return last?.takeIf(fits) ?: name
}

internal data class ModelPickerSections(val favorites: List<ChatModel>, val recent: List<ChatModel>, val catalog: List<ChatModel>) {
    fun contains(id: String) = favorites.any { it.id == id } || recent.any { it.id == id } || catalog.any { it.id == id }
    fun isEmpty() = favorites.isEmpty() && recent.isEmpty() && catalog.isEmpty()
}

internal fun List<ChatModel>.sortedByLowestPrice(rates: Map<String, ModelTokenRates>): List<ChatModel> {
    val priceOrder = compareBy<ModelTokenRates> { it.input }.thenBy { it.output }
    return sortedWith(compareBy<ChatModel, ModelTokenRates?>(nullsLast(priceOrder)) { rates[it.modelKey] })
}

internal fun pickerSections(
    catalog: List<ChatModel>, favoriteIds: List<String>, recentModels: List<ChatModel>, availableById: Map<String, ChatModel>,
    required: Set<ModelModality>, terms: List<String>, matchesFilters: (ChatModel) -> Boolean = { true },
    resolve: (ChatModel) -> ChatModel
): ModelPickerSections {
    fun visible(model: ChatModel) =
        model.meetsPickerInputs(required) && matchesFilters(model) && terms.all { term ->
            model.label.contains(term, ignoreCase = true) || model.id.contains(term, ignoreCase = true)
        }

    val favorites = favoriteIds.mapNotNull(availableById::get).map(resolve).filter(::visible)
    val recent = recentModels.mapNotNull { availableById[it.id] }.map(resolve)
        .filter { it.id !in favoriteIds && visible(it) }.take(4)
    val featuredIds = (favorites + recent).mapTo(mutableSetOf()) { it.id }
    val other = catalog.filter { it.id !in featuredIds && visible(it) }
        .sortedByDescending { it.provider.offersUncensoredModels && it.isUncensoredVariant }
    return ModelPickerSections(favorites, recent, other)
}

private fun ChatModel.meetsPickerInputs(required: Set<ModelModality>): Boolean =
    missingChatInputs(required).isEmpty()

@Composable
private fun CustomModelDialog(
    provider: ProviderProfile,
    isCatalogOnly: (ChatModel) -> Boolean,
    inputFailure: (ChatModel) -> String?,
    onDismiss: () -> Unit,
    onEdit: (ChatModel) -> Unit,
    onSelect: ((ChatModel) -> Unit)?
) {
    var input by rememberSaveable { mutableStateOf("") }
    val model = provider.normalizeModelId(input)?.let { ChatModel(provider, it, it) }
    val unavailable = onSelect != null && model?.let(isCatalogOnly) == true
    val incompatibility = if (onSelect != null) model?.let(inputFailure) else null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${provider.label} model ID") },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it.take(263) },
                label = { Text("Model ID") },
                supportingText = when {
                    unavailable -> ({ Text("This catalog model cannot be used in chat.") })
                    incompatibility != null -> ({ Text(incompatibility) })
                    else -> null
                },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(onClick = { model?.let(onSelect ?: onEdit) }, enabled = model != null && !unavailable && incompatibility == null) {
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
