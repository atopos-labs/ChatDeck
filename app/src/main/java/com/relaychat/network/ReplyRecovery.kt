package com.relaychat.network

import com.relaychat.data.RequestFailure
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException

internal const val SHORT_RETRY_DELAY_MS = 800L
private const val MAX_RETRY_DELAY_MS = 5_000L

// The flow owns retries. Prevent OkHttp from replaying a 503 with Retry-After: 0 itself.
internal fun RequestBody.singleAttempt(): RequestBody {
    val body = this
    return object : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
    }
}

internal fun Flow<ChatStreamEvent>.retryBeforeReply(onRetry: suspend () -> Unit): Flow<ChatStreamEvent> = flow {
    var committed = false
    this@retryBeforeReply.retryWhen { failure, attempt ->
        val wait = (failure as? ChatFailure)?.retryDelayMs
        if (committed || attempt != 0L || wait == null) return@retryWhen false
        onRetry()
        delay(wait)
        true
    }.collect { event ->
        if ((event is ChatStreamEvent.TextDelta && event.text.isNotEmpty()) || event is ChatStreamEvent.Tool) {
            committed = true
        }
        emit(event)
    }
}

internal fun httpRetryDelay(code: Int, retryAfter: String?, nowMs: Long = System.currentTimeMillis()): Long? {
    if (code !in setOf(408, 429, 500, 502, 503, 504, 529)) return null
    val value = retryAfter?.trim()?.takeIf(String::isNotEmpty) ?: return SHORT_RETRY_DELAY_MS
    val wait = if (value.all { it in '0'..'9' }) {
        val seconds = value.toLongOrNull() ?: return null
        if (seconds > MAX_RETRY_DELAY_MS / 1_000) return null
        seconds * 1_000
    } else {
        runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowMs }
            .getOrDefault(SHORT_RETRY_DELAY_MS)
    }
    return wait.coerceAtLeast(250).takeIf { it <= MAX_RETRY_DELAY_MS }
}

internal fun connectionFailure(service: String, cause: IOException, readingReply: Boolean = false): ChatFailure = when (cause) {
    is SSLException -> ChatFailure("Couldn’t establish a secure connection to $service. Check its endpoint and certificate.",
        requestFailure = RequestFailure.SECURE_CONNECTION)
    is SocketTimeoutException -> ChatFailure("$service took too long to respond.", retryDelayMs = SHORT_RETRY_DELAY_MS,
        requestFailure = RequestFailure.TIMEOUT)
    else -> ChatFailure(
        if (readingReply) "The connection to $service dropped during the reply."
        else "Couldn’t reach $service. Check your connection.",
        retryDelayMs = SHORT_RETRY_DELAY_MS,
        requestFailure = RequestFailure.CONNECTION
    )
}
