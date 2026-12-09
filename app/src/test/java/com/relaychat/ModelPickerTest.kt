package com.relaychat

import com.relaychat.data.withModelSettings
import com.relaychat.data.ChatModel
import com.relaychat.data.CustomProvider
import com.relaychat.data.ModelCatalogInfo
import com.relaychat.data.ModelCapability
import com.relaychat.data.ModelModality
import com.relaychat.data.ModelSettings
import com.relaychat.data.ModelTokenRates
import com.relaychat.data.Provider
import com.relaychat.data.modelKey
import com.relaychat.ui.catalogDetails
import com.relaychat.ui.modelSummaryBadges
import com.relaychat.ui.inputSummary
import com.relaychat.ui.ModelCatalogState
import com.relaychat.ui.ModelListFilter
import com.relaychat.ui.isImageReady
import com.relaychat.ui.matchesModelFilters
import com.relaychat.ui.modelHeaderLabel
import com.relaychat.ui.pickerFeatureBadges
import com.relaychat.ui.pickerSections
import com.relaychat.ui.reportedCapabilities
import com.relaychat.ui.sortedByLowestPrice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class ModelPickerTest {
    private val text = model("text", "Everyday Text")
    private val vision = model("vision", "Everyday Vision", ModelModality.IMAGE)
    private val custom = model("custom", "Local Vision", ModelModality.IMAGE)
    private val catalog = listOf(text, vision)
    private val known = (catalog + custom).associateBy { it.id }

    @Test
    fun favoritesAndRecentsAppearFirstWithoutDuplicatingCatalogRows() {
        val sections = pickerSections(catalog, listOf(vision.id), listOf(vision, custom), known, emptySet(), emptyList()) { it }

        assertEquals(listOf(vision), sections.favorites)
        assertEquals(listOf(custom), sections.recent)
        assertEquals(listOf(text), sections.catalog)
    }

    @Test
    fun lowestPriceUsesInputThenOutputAndPlacesUnknownPricesLast() {
        val sameModelOtherProvider = text.copy(provider = Provider.OPENAI)
        val free = model("free", "Free")
        val rates = mapOf(
            free.modelKey to ModelTokenRates(BigDecimal.ZERO, BigDecimal.ZERO),
            text.modelKey to ModelTokenRates(BigDecimal.ONE, BigDecimal("10")),
            vision.modelKey to ModelTokenRates(BigDecimal.ONE, BigDecimal("2")),
            sameModelOtherProvider.modelKey to ModelTokenRates(BigDecimal("2"), BigDecimal.ONE)
        )
        val visible = listOf(custom, sameModelOtherProvider, text, vision, free)

        assertEquals(listOf(free, vision, text, sameModelOtherProvider, custom), visible.sortedByLowestPrice(rates))
        assertEquals(visible, visible.sortedByLowestPrice(emptyMap()))
    }

    @Test
    fun searchesAndFiltersAllSectionsUsingActualAttachmentSupport() {
        val sections = pickerSections(catalog, listOf(text.id), listOf(vision, custom), known,
            setOf(ModelModality.IMAGE), listOf("local", "vision")) { it }

        assertEquals(emptyList<ChatModel>(), sections.favorites)
        assertEquals(listOf(custom), sections.recent)
        assertEquals(emptyList<ChatModel>(), sections.catalog)
        assertEquals("Text · Images", vision.inputSummary())
        assertEquals("Text enabled · Input capabilities unreported", model("audio", "Audio flag", ModelModality.AUDIO).inputSummary())
    }

    @Test
    fun textRequirementsExcludeAnImageOnlyModel() {
        val imageOnly = vision.withModelSettings(ModelSettings(inputModalities = setOf(ModelModality.IMAGE)))
        val models = listOf(text, imageOnly)
        val byId = models.associateBy { it.id }
        val textChoices = pickerSections(models, listOf(imageOnly.id), emptyList(), byId,
            setOf(ModelModality.TEXT), emptyList()) { it }
        val imageChoices = pickerSections(models, emptyList(), emptyList(), byId,
            setOf(ModelModality.IMAGE), emptyList()) { it }

        assertTrue(textChoices.favorites.isEmpty())
        assertEquals(listOf(text), textChoices.catalog)
        assertEquals(listOf(imageOnly), imageChoices.catalog)
    }

    @Test
    fun compactHeaderKeepsWholeVariantWords() {
        val name = "DeepSeek V4.1 Flash 1017 Uncensored"

        assertEquals("DeepSeek … 1017 Uncensored", modelHeaderLabel(name) { it.length <= 28 })
        assertEquals(name, modelHeaderLabel(name) { it.length <= 40 })
    }

    @Test
    fun catalogDetailsUseTheSavedModelCapabilitiesAndLimits() {
        val configured = vision.copy(settings = vision.settings.copy(
            capabilities = setOf(ModelCapability.REASONING, ModelCapability.TOOLS),
            outputModalities = setOf(ModelModality.TEXT, ModelModality.IMAGE),
            contextTokens = 32_000,
            maxOutputTokens = 512
        ))

        val details = configured.catalogDetails()

        assertTrue(details.containsAll(listOf("Reasoning", "Tools", "Configured outputs text, image")))
        assertTrue(details.any { it.endsWith("context tokens") })
        assertTrue(details.any { it.endsWith("max output tokens") })
        assertTrue(text.catalogDetails().isEmpty())
        assertTrue(configured.catalogDetails(reportedOnly = true).isEmpty())
    }

    @Test
    fun reportedInputsAreSeparateFromEnabledChatInputs() {
        val advertisedVision = text.copy(catalogInfo = ModelCatalogInfo(
            chatCompatible = true,
            inputs = listOf("text", "image"),
            outputs = listOf("text"),
            capabilities = setOf(ModelCapability.TOOLS),
            contextTokens = null,
            inputTokens = null,
            outputTokens = null
        ))

        assertTrue(advertisedVision.reportedCapabilities(ModelCatalogState.LOADED).contains("Inputs text, image"))
        assertTrue(advertisedVision.modelSummaryBadges().contains("Input · Text, Image"))
        val detected = advertisedVision.withModelSettings(null)
        assertEquals("Text · Images", detected.inputSummary())
        assertTrue(detected.isImageReady(providerConfigured = true, catalogOnly = false))
        val manual = detected.withModelSettings(ModelSettings())
        assertEquals("Text enabled manually", manual.inputSummary())
        assertTrue(manual.pickerFeatureBadges().isEmpty())
        assertFalse(manual.isImageReady(providerConfigured = true, catalogOnly = false))
        assertEquals(detected, manual.withModelSettings(null))

        assertTrue(manual.matchesModelFilters(
            ModelListFilter.IMAGES.mask, favorite = false, providerConfigured = true, catalogOnly = false, managing = true
        ))
        assertFalse(manual.matchesModelFilters(
            ModelListFilter.IMAGES.mask, favorite = false, providerConfigured = true, catalogOnly = false, managing = false
        ))
    }

    @Test
    fun manualImageInputSurvivesACatalogRefreshAndCanReturnToAutomatic() {
        val route = ChatModel(Provider.ANONROUTER, "vendor/chat", "Chat")
        val manual = ModelSettings(inputModalities = setOf(ModelModality.TEXT, ModelModality.IMAGE))
        assertTrue(route.withModelSettings(manual).isImageReady(true, false))
        val refreshed = route.copy(catalogInfo = ModelCatalogInfo(true, listOf("text"), listOf("text"),
            emptySet(), null, null, null))
        assertTrue(refreshed.withModelSettings(manual).isImageReady(true, false))
        assertFalse(refreshed.withModelSettings(null).isImageReady(true, false))
    }

    @Test
    fun imageReadinessRequiresAnEnabledConfiguredChatProvider() {
        val disabled = CustomProvider(
            "custom_12345678-1234-1234-1234-123456789abc", "Disabled", "https://example.com/",
            vision.provider.protocol, "models", "chat/completions", enabled = false
        )

        assertTrue(vision.isImageReady(providerConfigured = true, catalogOnly = false))
        assertFalse(vision.isImageReady(providerConfigured = false, catalogOnly = false))
        assertFalse(vision.isImageReady(providerConfigured = true, catalogOnly = true))
        assertFalse(vision.copy(provider = disabled).isImageReady(providerConfigured = true, catalogOnly = false))
    }

    @Test
    fun capabilityAndFavoriteFiltersIntersectWithSearchAndRequiredInputs() {
        val match = vision.copy(
            catalogInfo = ModelCatalogInfo(true, listOf("image"), listOf("text"),
                setOf(ModelCapability.REASONING), null, null, null),
            settings = vision.settings.copy(capabilities = setOf(ModelCapability.TOOLS))
        )
        val nonFavorite = match.copy(id = "non-favorite")
        val wrongInput = match.copy(id = "wrong-input", settings = match.settings.copy(inputModalities = setOf(ModelModality.TEXT)))
        val wrongName = match.copy(id = "off-topic", label = "Alternate")
        val noReasoning = match.copy(id = "no-feature", catalogInfo = null)
        val models = listOf(match, nonFavorite, wrongInput, wrongName, noReasoning)
        val favorites = listOf(match.id, wrongInput.id, wrongName.id, noReasoning.id)
        val filters = ModelListFilter.REASONING.mask or ModelListFilter.TOOLS.mask or ModelListFilter.FAVORITES.mask
        val sections = pickerSections(
            models, favorites, listOf(nonFavorite), models.associateBy(ChatModel::id),
            setOf(ModelModality.IMAGE), listOf("everyday"),
            matchesFilters = {
                it.matchesModelFilters(filters, it.id in favorites, providerConfigured = true, catalogOnly = false, managing = false)
            },
            resolve = { it }
        )

        assertEquals(listOf(match), sections.favorites)
        assertTrue(sections.recent.isEmpty())
        assertTrue(sections.catalog.isEmpty())
        assertEquals(listOf("Reasoning · Reported", "Tools · Configured"), match.pickerFeatureBadges())
    }

    @Test
    fun unavailableCatalogDoesNotLookLikeUnreportedCapabilities() {
        assertEquals("Catalog unavailable", text.reportedCapabilities(ModelCatalogState.UNAVAILABLE))
        assertEquals("Capabilities not reported for this model", text.reportedCapabilities(ModelCatalogState.LOADED))
    }

    private fun model(id: String, title: String, vararg media: ModelModality) = ChatModel(
        Provider.OPENROUTER, id, title, ModelSettings(inputModalities = setOf(ModelModality.TEXT) + media)
    )
}
