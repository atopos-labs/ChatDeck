package com.relaychat.data

internal fun ChatModel.supportsChatInput(input: ModelModality): Boolean =
    if (input == ModelModality.TEXT) supportsInput(input) else supportsAttachmentInput(input)

internal fun ChatModel.missingChatInputs(required: Set<ModelModality>): Set<ModelModality> =
    required.filterNotTo(linkedSetOf(), ::supportsChatInput)

internal data class ChatInputRequirements(
    val inputs: Set<ModelModality>,
    val mediaBytes: Long,
    val needsTextReply: Boolean = false,
    val jpegBytes: Long = 0
) {
    fun exceedsMediaLimit(provider: ProviderProfile?): Boolean {
        val bytes = if (provider == Provider.ANONROUTER) mediaBytes - jpegBytes + minOf(jpegBytes, ANONROUTER_JPEG_BYTES.toLong())
            else mediaBytes
        return bytes > AttachmentStore.MAX_INLINE_BYTES
    }

    fun acceptsReply(model: ChatModel): Boolean =
        !needsTextReply || ModelModality.TEXT in model.settings.outputModalities

    fun failureFor(model: ChatModel): String? {
        if (exceedsMediaLimit(model.provider)) return "This request exceeds the 12 MB media limit. Remove a file or start a new chat."
        val missing = model.missingChatInputs(inputs)
        if (missing.isNotEmpty()) {
            val names = missing.joinToString { it.name.lowercase() }
            return "${model.label} doesn’t support $names input for this request. Choose a compatible model or change the input."
        }
        if (!acceptsReply(model)) {
            return "${model.label} can’t return a text reply. Choose a model with text output."
        }
        return null
    }
}

internal val scheduledPromptRequirements = ChatInputRequirements(setOf(ModelModality.TEXT), 0, needsTextReply = true)

internal fun chatInputRequirements(
    prompt: String,
    attachments: List<ChatAttachment> = emptyList(),
    history: ChatInputHistory = ChatInputHistory(),
    systemPrompt: String? = null,
    hasSummary: Boolean = false
): ChatInputRequirements {
    val files = history.attachments + attachments
    val inputs = buildSet {
        if (prompt.isNotBlank() || history.hasText || files.any { it.isText } || !systemPrompt.isNullOrBlank() || hasSummary) {
            add(ModelModality.TEXT)
        }
        files.mapNotNullTo(this) { it.inputModality }
    }
    return ChatInputRequirements(inputs, files.filterNot { it.isText }.sumOf { it.size },
        jpegBytes = files.filter { it.mediaType == JPEG_MIME_TYPE }.sumOf { it.size })
}

internal data class ChatInputHistory(
    val attachments: List<ChatAttachment> = emptyList(),
    val hasText: Boolean = false
)

internal fun List<Message>.chatInputHistory(compaction: ChatCompaction?): ChatInputHistory {
    val retained = recentMessages(compaction).requestMessages()
    return ChatInputHistory(
        attachments = retained.flatMap { decodeAttachments(it.attachmentData) },
        hasText = retained.any { it.text.isNotBlank() }
    )
}

internal fun List<Message>.chatInputRequirements(
    compaction: ChatCompaction?, systemPrompt: String?
): ChatInputRequirements = chatInputRequirements(
    prompt = "",
    history = chatInputHistory(compaction),
    systemPrompt = systemPrompt,
    hasSummary = compaction != null
)
