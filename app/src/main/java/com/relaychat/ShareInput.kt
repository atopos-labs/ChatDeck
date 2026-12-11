package com.relaychat

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.relaychat.data.AttachmentStore

/** Parses only explicitly granted content URIs. Call while the activity's grant is valid. */
internal data class SharedInput(val text: String?, val uris: List<Uri>, val attachmentOverflow: Boolean = false)

internal fun parseSelectedText(intent: Intent?): String? {
    if (intent?.action != Intent.ACTION_PROCESS_TEXT) return null
    return joinSharedText(sequenceOf(intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)))
}

internal class SelectedTextRequest(private val originalText: String, val privateChatId: String?) {
    private val limit = ChatViewModel.MAX_PROMPT_CHARS
    val clipped = originalText.length > limit
    var reviewText by mutableStateOf(
        when {
            !clipped -> originalText
            originalText[limit - 1].isHighSurrogate() && originalText[limit].isLowSurrogate() -> originalText.take(limit - 1)
            else -> originalText.take(limit)
        }
    )
    var choosingSavedAction by mutableStateOf(false)
    var skippedLaterSelection by mutableStateOf(false)
        private set
    private var appliedAction: String? = null

    fun noteLaterSelection(text: String, sessionId: String?) {
        if (text != originalText || sessionId != privateChatId) skippedLaterSelection = true
    }

    fun applyAction(action: String): Boolean {
        val previous = appliedAction
        val content = if (reviewText == previous) "" else previous?.let { reviewText.removePrefix("$it\n\n") } ?: reviewText
        val next = if (content.isBlank()) action else "$action\n\n$content"
        if (next.length > limit) return false
        reviewText = next
        appliedAction = action
        return true
    }
}

internal fun parseSharedInput(intent: Intent?): SharedInput? {
    if (intent?.action != Intent.ACTION_SEND && intent?.action != Intent.ACTION_SEND_MULTIPLE) return null
    @Suppress("DEPRECATION")
    val streams = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
    } else {
        listOfNotNull(if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
    }
    val clip = intent.clipData
    val clipUris = (0 until (clip?.itemCount ?: 0)).asSequence().mapNotNull { clip?.getItemAt(it)?.uri }
    val uris = (streams.asSequence() + clipUris).filter { it.scheme == "content" }.distinct()
        .take(AttachmentStore.MAX_FILES + 1).toList()
    val multipleTexts = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
        intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)
    } else null
    val texts = multipleTexts?.asSequence() ?: sequenceOf(intent.getCharSequenceExtra(Intent.EXTRA_TEXT))
    // Android may mirror the extras in ClipData. Use it as a fallback to avoid duplicating the draft.
    val text = joinSharedText(texts) ?: clip?.let { data ->
        joinSharedText((0 until data.itemCount).asSequence().map { data.getItemAt(it).text })
    }
    return SharedInput(text, uris.take(AttachmentStore.MAX_FILES), uris.size > AttachmentStore.MAX_FILES)
        .takeIf { text != null || uris.isNotEmpty() }
}

internal fun joinSharedText(items: Sequence<CharSequence?>): String? {
    // One extra character lets the composer flag a truncated share while keeping input bounded.
    val limit = ChatViewModel.MAX_PROMPT_CHARS + 1
    val text = buildString {
        for (item in items) {
            if (item.isNullOrBlank()) continue
            if (isNotEmpty()) append("\n\n", 0, minOf(2, limit - length))
            append(item, 0, minOf(item.length, limit - length))
            if (length == limit) break
        }
    }
    return text.ifEmpty { null }
}
