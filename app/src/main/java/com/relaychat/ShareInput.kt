package com.relaychat

import android.content.Intent
import android.net.Uri
import android.os.Build
import com.relaychat.data.AttachmentStore

/** Parses only explicitly granted content URIs. Call while the activity's grant is valid. */
internal data class SharedInput(val text: String?, val uris: List<Uri>, val attachmentOverflow: Boolean = false)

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
