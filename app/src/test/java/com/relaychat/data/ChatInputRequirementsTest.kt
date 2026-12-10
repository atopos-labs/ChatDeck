package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatInputRequirementsTest {
    private val photo = ChatAttachment("photo", "image.jpg", "image/jpeg", 128)
    private val clip = ChatAttachment("clip", "clip.mp4", "video/mp4", 256)
    private val document = ChatAttachment("document", "document.txt", "text/plain", 16)

    @Test
    fun combinesDraftHistoryAndTextRequirements() {
        val requirements = chatInputRequirements("", listOf(photo, document), ChatInputHistory(listOf(clip)))
        assertEquals(setOf(ModelModality.TEXT, ModelModality.IMAGE, ModelModality.VIDEO), requirements.inputs)
        assertEquals(384L, requirements.mediaBytes)
        assertNull(requirements.failureFor(model(Provider.GEMINI, *requirements.inputs.toTypedArray())))
        assertNotNull(requirements.failureFor(model(Provider.OPENAI, *requirements.inputs.toTypedArray())))
    }

    @Test
    fun aMediaOnlyRequestCanUseAnImageOnlyModelUntilItRequiresText() {
        val model = model(Provider.OPENAI, ModelModality.IMAGE)
        assertNull(chatInputRequirements("", listOf(photo)).failureFor(model))
        assertNotNull(chatInputRequirements("Explain", listOf(photo)).failureFor(model))
        assertNotNull(chatInputRequirements("", listOf(photo), systemPrompt = "Answer in English").failureFor(model))
        assertNotNull(chatInputRequirements("", listOf(photo), hasSummary = true).failureFor(model))
        assertNotNull(scheduledPromptRequirements.failureFor(model))
    }

    @Test
    fun schedulesRequireTextInputAndTextOutput() {
        val textModel = model(Provider.OPENAI, ModelModality.TEXT)
        val imageOutput = textModel.copy(settings = textModel.settings.copy(outputModalities = setOf(ModelModality.IMAGE)))
        assertNull(scheduledPromptRequirements.failureFor(textModel))
        assertNotNull(scheduledPromptRequirements.failureFor(imageOutput))
    }

    @Test
    fun distinguishesUnsupportedInputFromAnOversizeRequest() {
        val model = model(Provider.OPENAI, ModelModality.TEXT, ModelModality.IMAGE)
        val large = photo.copy(size = AttachmentStore.MAX_INLINE_BYTES)
        assertFalse(chatInputRequirements("", listOf(large)).exceedsMediaLimit(model.provider))
        val over = chatInputRequirements("", listOf(photo), ChatInputHistory(listOf(large)))
        assertTrue(over.exceedsMediaLimit(model.provider))
        assertTrue(over.failureFor(model).orEmpty().contains("12 MB"))
    }

    @Test fun anonRouterCountsPreparedJpegsInDraftsAndRetainedHistory() {
        val jpeg = photo.copy(mediaType = JPEG_MIME_TYPE, size = 7_300_000)
        val both = chatInputRequirements("hi", listOf(jpeg), ChatInputHistory(listOf(jpeg)))
        assertFalse(both.exceedsMediaLimit(Provider.ANONROUTER))
        assertTrue(both.exceedsMediaLimit(Provider.OPENAI))
        val video = clip.copy(size = AttachmentStore.MAX_INLINE_BYTES)
        assertTrue(chatInputRequirements("hi", listOf(video, jpeg)).exceedsMediaLimit(Provider.ANONROUTER))
        assertNotNull(both.failureFor(model(Provider.ANONROUTER, ModelModality.TEXT)))
    }

    @Test
    fun compactedMediaDoesNotCountTowardTheActiveRequest() {
        val history = listOf(
            Message("older", "chat", 0, Role.USER, "Older", attachmentData = encodeAttachments(listOf(clip))),
            Message("latest", "chat", 1, Role.USER, "", attachmentData = encodeAttachments(listOf(photo)))
        )
        val summary = ChatCompaction("chat", 0, history.take(1).compactionFingerprint(), "Older details")
        assertEquals(setOf(ModelModality.TEXT, ModelModality.IMAGE, ModelModality.VIDEO), history.chatInputRequirements(null, null).inputs)
        assertEquals(setOf(ModelModality.TEXT, ModelModality.IMAGE), history.chatInputRequirements(summary, null).inputs)
        assertEquals(2, history.chatContextHistory(null).estimate("", emptyList(), null).mediaFiles)
        assertEquals(1, history.chatContextHistory(summary).estimate("", emptyList(), null).mediaFiles)
    }

    @Test
    fun retainedAssistantTextAndEarlierDocumentsRequireTextInput() {
        val model = model(Provider.OPENAI, ModelModality.IMAGE)
        val latest = Message("latest", "chat", 2, Role.USER, "", attachmentData = encodeAttachments(listOf(photo)))
        val first = Message("older", "chat", 0, Role.USER, "", attachmentData = encodeAttachments(listOf(photo)))
        val reply = Message("answer", "chat", 1, Role.ASSISTANT, "Earlier answer")
        val earlierDocument = first.copy(attachmentData = encodeAttachments(listOf(document)))

        assertNotNull(listOf(first, reply, latest).chatInputRequirements(null, null).failureFor(model))
        assertNotNull(listOf(earlierDocument, latest).chatInputRequirements(null, null).failureFor(model))
        assertNull(listOf(first, reply.copy(status = MessageStatus.FAILED), latest).chatInputRequirements(null, null).failureFor(model))
    }

    @Test
    fun unknownMediaTokensDoNotInflateTheTextEstimate() {
        val estimate = emptyList<Message>().chatContextHistory(null).estimate("test", listOf(photo, clip), null)
        assertEquals(1L, estimate.textTokens)
        assertEquals(2, estimate.mediaFiles)
        assertFalse(shouldAutoCompact(100, estimate.textTokens, 0))
        assertTrue(shouldAutoCompact(100, estimate.copy(textTokens = 86).textTokens, 0))
    }

    private fun model(provider: Provider, vararg input: ModelModality) =
        ChatModel(provider, "test", "Test", ModelSettings(inputModalities = input.toSet()))
}
