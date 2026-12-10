package com.relaychat.ui

import com.relaychat.data.ChatModel
import com.relaychat.data.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ProviderEditorDraftsTest {
    @Test
    fun providerDraftKeepsEditsInMemoryUntilClosed() {
        val editors = ProviderEditorDrafts()
        val first = editors.provider(null)
        first.name.value = "Example"
        first.apiKey.value = "test-credential"

        val reopened = editors.provider(null)
        assertEquals(first.id, reopened.id)
        assertEquals("Example", reopened.name.value)
        assertEquals("test-credential", reopened.apiKey.value)

        editors.clearProvider(null)
        val next = editors.provider(null)
        assertNotEquals(first.id, next.id)
        assertEquals("", next.apiKey.value)
    }

    @Test
    fun keyDraftSurvivesEditorRecreationAndClearsOnClose() {
        val drafts = ProviderEditorDrafts()
        drafts.keyInput(Provider.OPENAI).value = "new-key"
        assertEquals("new-key", drafts.keyInput(Provider.OPENAI).value)
        assertEquals("", drafts.keyInput(Provider.ANTHROPIC).value)
        drafts.clearKey(Provider.OPENAI)
        assertEquals("", drafts.keyInput(Provider.OPENAI).value)
    }

    @Test
    fun modelDraftDoesNotReuseAnotherModelsOrADiscardedRequestBody() {
        val editors = ProviderEditorDrafts()
        val model = ChatModel(Provider.OPENAI, "first", "First")
        val other = model.copy(id = "second")
        val draft = editors.model(model, model)
        draft.body.value = "{\"example\":true}"
        draft.context.value = "32000"

        assertEquals("32000", editors.model(model, model).context.value)
        assertEquals("", editors.model(other, other).body.value)
        editors.clearModel(model)
        assertEquals("", editors.model(model, model).body.value)
    }
}
