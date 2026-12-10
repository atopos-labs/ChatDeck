package com.relaychat.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.buffer
import okio.source
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/** One short-lived listener per sign-in, accessible only on this device. */
internal class ChatGptCallback : Closeable {
    private val listener = ServerSocket().apply {
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        soTimeout = 400
    }
    val redirect = "http://127.0.0.1:${listener.localPort}/auth/callback".toHttpUrl()

    suspend fun await(attempt: ChatGptAttempt): ChatGptGrant {
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(4)
        while (System.nanoTime() < deadline) {
            currentCoroutineContext().ensureActive()
            val incoming = try { listener.accept() } catch (_: SocketTimeoutException) { continue }
            incoming.use { socket ->
                socket.soTimeout = 1200
                val source = socket.source().buffer()
                source.timeout().deadline(2, TimeUnit.SECONDS)
                val line = try {
                    val first = source.readUtf8LineStrict(16_384)
                    var remaining = 16_384L
                    var host: String? = null
                    while (true) {
                        val header = source.readUtf8LineStrict(remaining)
                        if (header.isEmpty()) break
                        remaining -= header.length + 2
                        if (remaining < 0) return@use
                        if (header.substringBefore(':').equals("Host", ignoreCase = true)) {
                            if (host != null) return@use
                            host = header.substringAfter(':').trim()
                        }
                    }
                    if (host != "127.0.0.1:${listener.localPort}") return@use
                    first
                } catch (_: IOException) { return@use }
                val parts = line.split(' ')
                val url = parts.getOrNull(1)?.takeIf { parts.size == 3 && parts[0] == "GET" && it.startsWith("/auth/callback?") }
                    ?.let(redirect::resolve)
                if (url == null || url.queryParameterValues("state") != listOf(attempt.state)) {
                    respond(socket, "400 Bad Request", "This request does not match the current sign-in.")
                } else {
                    try {
                        val grant = attempt.grant(url)
                        respond(socket, "200 OK", "Return to ChatDeck to finish connecting your ChatGPT plan.")
                        return grant
                    } catch (e: Exception) {
                        respond(socket, "400 Bad Request", "Sign-in did not complete. Return to ChatDeck.")
                        throw e
                    }
                }
            }
        }
        throw ChatFailure("ChatGPT sign-in timed out. Try again.")
    }

    private fun respond(socket: Socket, status: String, body: String) {
        val response = "HTTP/1.1 $status\r\nContent-Type: text/plain; charset=utf-8\r\n" +
            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\nContent-Length: ${body.length}\r\n\r\n$body"
        try { socket.getOutputStream().write(response.toByteArray()) } catch (_: IOException) { /* Browser tab closed. */ }
    }

    override fun close() = listener.close()
}
