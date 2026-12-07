package com.relaychat

import com.relaychat.data.ChatAttachment
import com.relaychat.data.ChatModel
import com.relaychat.data.ModelModality
import com.relaychat.data.ModelSettings
import com.relaychat.data.Provider
import com.relaychat.data.inputModality
import com.relaychat.data.supportsAttachmentInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentCompatibilityTest {
    @Test
    fun photoRequiresImageInputAndExtractedTextUsesNoMediaInput() {
        val photo = ChatAttachment("photo", "test.jpg", "image/jpeg", 100)
        val document = ChatAttachment("doc", "test.pdf", "text/plain", 200)
        val textModel = ChatModel(Provider.ANONROUTER, "test", "Text", ModelSettings())
        val visionModel = textModel.copy(settings = ModelSettings(inputModalities = setOf(ModelModality.TEXT, ModelModality.IMAGE)))

        assertEquals(ModelModality.IMAGE, photo.inputModality)
        assertNull(document.inputModality)
        assertFalse(textModel.supportsAttachmentInput(ModelModality.IMAGE))
        assertTrue(visionModel.supportsAttachmentInput(ModelModality.IMAGE))
    }

    @Test
    fun audioAndVideoAlsoRequireACompatibleProtocol() {
        val inputs = setOf(ModelModality.TEXT, ModelModality.AUDIO, ModelModality.VIDEO)
        val compatible = ChatModel(Provider.GEMINI, "test", "Media", ModelSettings(inputModalities = inputs))
        val incompatible = compatible.copy(provider = Provider.ANONROUTER)

        assertTrue(compatible.supportsAttachmentInput(ModelModality.AUDIO))
        assertTrue(compatible.supportsAttachmentInput(ModelModality.VIDEO))
        assertFalse(incompatible.supportsAttachmentInput(ModelModality.AUDIO))
        assertFalse(incompatible.supportsAttachmentInput(ModelModality.VIDEO))
    }
}
