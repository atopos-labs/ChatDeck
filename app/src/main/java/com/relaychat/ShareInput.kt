package com.relaychat

import android.content.Intent
import android.net.Uri
import android.os.Build

/** Parses only explicitly granted content URIs. Call while the activity's grant is valid. */
internal data class SharedInput(val text: String?, val uris: List<Uri>)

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
    val clipUris = (0 until minOf(clip?.itemCount ?: 0, 4)).mapNotNull { clip?.getItemAt(it)?.uri }
    val uris = (streams.take(4) + clipUris).filter { it.scheme == "content" }.distinct().take(4)
    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.take(100_000)?.takeIf { it.isNotBlank() }
    return SharedInput(text, uris).takeIf { text != null || uris.isNotEmpty() }
}
