package com.relaychat

import com.relaychat.data.ChatModel
import com.relaychat.data.ModelCatalogInfo
import com.relaychat.data.ModelCapability
import com.relaychat.data.ModelModality
import com.relaychat.data.ModelSettings
import com.relaychat.data.Provider
import com.relaychat.ui.catalogDetails
import com.relaychat.ui.modelSummaryBadges
import com.relaychat.ui.inputSummary
import com.relaychat.ui.ModelCatalogState
import com.relaychat.ui.modelHeaderLabel
import com.relaychat.ui.pickerSections
import com.relaychat.ui.reportedCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun searchesAndFiltersAllSectionsUsingActualAttachmentSupport() {
        val sections = pickerSections(catalog, listOf(text.id), listOf(vision, custom), known,
            setOf(ModelModality.IMAGE), listOf("local", "vision")) { it }

        assertEquals(emptyList<ChatModel>(), sections.favorites)
        assertEquals(listOf(custom), sections.recent)
        assertEquals(emptyList<ChatModel>(), sections.catalog)
        assertEquals("Text · Images", vision.inputSummary())
        assertEquals("Text only", model("audio", "Audio flag", ModelModality.AUDIO).inputSummary())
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
        assertEquals("Text only", advertisedVision.inputSummary())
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
