package com.relaychat.network

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.McpServer
import com.relaychat.data.McpTransport
import com.relaychat.data.ModelModality
import com.relaychat.data.RequestFailure
import com.relaychat.data.objects
import com.relaychat.data.string
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun ChatModel.supportsMcp() =
    provider.protocol == ChatProtocol.CHAT_COMPLETIONS && supportsInput(ModelModality.TEXT)

internal data class McpTool(val name: String, val description: String?, val schema: JSONObject)

internal class McpClient(http: OkHttpClient = OkHttpClient()) {
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS).build()

    fun connection(server: McpServer) = McpConnection(http, server.validated())
}

internal class McpConnection(private val http: OkHttpClient, val server: McpServer) : Closeable {
    val origin = server.url.toHttpUrl()
    private val eventStream = Channel<ServerEvent>(32)
    private var eventCall: Call? = null
    private var endpoint = origin
    private var version = ""
    private var sessionId: String? = null
    private var nextId = 0
    private val legacy get() = server.transport == McpTransport.SSE

    suspend fun tools(): List<McpTool> = withServerError {
        if (version.isEmpty()) {
            if (legacy) openEventStream()
            val initialization = rpc("initialize", JSONObject()
                .put("protocolVersion", SESSION_PROTOCOLS.first())
                .put("clientInfo", CLIENT_INFO).put("capabilities", JSONObject()))
            version = initialization.string("protocolVersion").orEmpty()
            if (version !in SESSION_PROTOCOLS) throw McpProblem("uses an unsupported protocol version.")
            if (initialization.optJSONObject("capabilities")?.optJSONObject("tools") == null) {
                throw McpProblem("doesn’t advertise any tools.")
            }
            post(envelope("notifications/initialized"), null)
        }
        val tools = linkedMapOf<String, McpTool>()
        var cursor: String? = null
        repeat(MAX_TOOL_PAGES) {
            val page = rpc("tools/list", JSONObject().put("cursor", cursor))
            val entries = page.optJSONArray("tools") ?: throw McpProblem("sent an invalid tool list.")
            for (index in 0 until entries.length()) {
                val item = entries.getJSONObject(index)
                val name = item.string("name")?.takeIf { it.length <= 256 && it.none(Char::isISOControl) }
                val schema = item.optJSONObject("inputSchema")
                if (name.isNullOrBlank() || schema?.optString("type") != "object" ||
                    schema.toString().length > 24_000 || name in tools) {
                    throw McpProblem("sent an unsupported tool definition.")
                }
                if (tools.size >= MAX_MCP_TOOLS) throw McpProblem("exposes more than $MAX_MCP_TOOLS tools.")
                tools[name] = McpTool(name, item.string("description")?.take(1_200), schema)
            }
            cursor = page.string("nextCursor")?.takeIf(String::isNotBlank) ?: return@withServerError tools.values.toList()
        }
        throw McpProblem("sent too many pages of tools.")
    }

    suspend fun invoke(tool: McpTool, arguments: JSONObject): McpOutput = withServerError {
        val result = rpc("tools/call", JSONObject().put("name", tool.name).put("arguments", arguments))
        val structured = result.optJSONObject("structuredContent")?.toString()
        val content = result.optJSONArray("content").objects()
            .filter { it.optString("type") == "text" }.mapNotNull { it.string("text") }
        val output = structured ?: content.joinToString("\n").ifBlank { "The tool returned no text or structured data." }
        val text = if (output.length <= MAX_RESULT_CHARS) output else output.take(MAX_RESULT_CHARS) + "\n[Tool output truncated]"
        McpOutput(text, result.optBoolean("isError"))
    }

    private suspend fun rpc(method: String, params: JSONObject): JSONObject {
        val id = ++nextId
        val command = envelope(method).put("params", params).put("id", id)
        return withTimeoutOrNull(45_000) {
            val direct = post(command, id)
            val reply = if (legacy && direct == null) {
                var matching: JSONObject? = null
                while (matching == null) matching = responseFor(eventStream.receive().data, id)
                matching
            } else direct ?: throw McpProblem("closed the stream before replying.")
            if (!reply.isNull("error")) throw McpProblem("rejected ${method}.")
            reply.optJSONObject("result") ?: throw McpProblem("returned an empty result for $method.")
        } ?: throw McpProblem("timed out.")
    }

    private suspend fun post(command: JSONObject, id: Int?): JSONObject? {
        val request = request(endpoint).header("Accept", "application/json, text/event-stream")
            .post(command.toString().toRequestBody(JSON).singleAttempt()).build()
        return exchange(request) { response ->
            checkStatus(response)
            if (!legacy && command.optString("method") == "initialize") {
                sessionId = response.header("Mcp-Session-Id")?.also { value ->
                    if (value.isEmpty() || value.any { it !in '!'..'~' }) throw McpProblem("sent an invalid session ID.")
                }
            }
            if (id == null || response.code == 202 || response.code == 204) return@exchange null
            val source = response.body?.source()?.limited(MAX_RESPONSE_BYTES) ?: return@exchange null
            if (response.body?.contentType()?.subtype != "event-stream") return@exchange responseFor(source.readUtf8(), id)
            var reply: JSONObject? = null
            readEvents(source) { event ->
                reply = responseFor(event.data, id)
                reply == null
            }
            reply
        }
    }

    private suspend fun openEventStream() {
        val call = http.newCall(request(origin).header("Accept", "text/event-stream").build())
        eventCall = call
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { eventStream.close(e) }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        checkStatus(it)
                        val body = it.body ?: throw McpProblem("sent an empty event stream.")
                        if (body.contentType()?.subtype != "event-stream") throw McpProblem("didn’t open an SSE stream.")
                        readEvents(body.source().limited(MAX_RESPONSE_BYTES * 8)) { event ->
                            eventStream.trySend(event).isSuccess
                        }
                    }
                    eventStream.close(McpProblem("closed the event stream."))
                } catch (failure: Exception) {
                    eventStream.close(failure)
                }
            }
        })
        val event = withTimeoutOrNull(15_000) { eventStream.receive() }
        val supplied = event?.takeIf { it.name == "endpoint" }?.data?.let(origin::resolve)
        endpoint = supplied?.takeIf {
            it.scheme == origin.scheme && it.host == origin.host && it.port == origin.port &&
                it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
        } ?: throw McpProblem("didn’t provide a same-origin SSE endpoint.")
    }

    private fun request(url: HttpUrl) = Request.Builder().url(url).apply {
        if (server.token.isNotEmpty()) header("Authorization", "Bearer ${server.token}")
        if (!legacy && version.isNotEmpty()) header("MCP-Protocol-Version", version)
        sessionId?.let { header("Mcp-Session-Id", it) }
    }

    private suspend fun <T> exchange(request: Request, handle: (Response) -> T): T {
        val completed = withTimeoutOrNull(45_000) {
            suspendCancellableCoroutine { result ->
                val call = http.newCall(request)
                result.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) { result.resumeWithException(e) }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            result.resume(response.use(handle))
                        } catch (failure: Exception) {
                            result.resumeWithException(failure)
                        }
                    }
                })
            }.let { Completed(it) }
        } ?: throw McpProblem("timed out.")
        return completed.result
    }

    private suspend fun <T> withServerError(block: suspend () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: McpProblem) {
        throw ChatFailure("${server.name} ${failure.message}", requestFailure = RequestFailure.TOOL_REQUIRED)
    } catch (_: IOException) {
        throw ChatFailure("Couldn’t reach ${server.name}. Check its URL and connection.", requestFailure = RequestFailure.TOOL_REQUIRED)
    } catch (_: Exception) {
        throw ChatFailure("${server.name} sent an unreadable MCP response.", requestFailure = RequestFailure.TOOL_REQUIRED)
    }

    override fun close() {
        eventCall?.cancel()
        eventStream.cancel()
        if (version in SESSION_PROTOCOLS && sessionId != null) {
            val call = http.newCall(request(origin).delete().build())
            sessionId = null
            call.timeout().timeout(3, TimeUnit.SECONDS)
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = Unit
                override fun onResponse(call: Call, response: Response) = response.close()
            })
        }
    }

    private class Completed<T>(val result: T)
}

internal data class McpOutput(val text: String, val isError: Boolean)
private class McpProblem(message: String) : IOException(message)

private fun checkStatus(response: Response) {
    if (!response.isSuccessful) {
        if (response.code == 401 || response.code == 403) throw McpProblem("denied access. Check the bearer token.")
        throw McpProblem("returned HTTP ${response.code}. Check the endpoint and transport.")
    }
}

private fun envelope(method: String) = JSONObject().put("jsonrpc", "2.0").put("method", method)

private fun responseFor(raw: String, id: Int): JSONObject? = JSONObject(raw).takeIf {
    it.optString("jsonrpc") == "2.0" && it.opt("id") == id
}

private fun okio.BufferedSource.limited(maxBytes: Long) = object : ForwardingSource(this) {
    var remaining = maxBytes
    override fun read(sink: Buffer, byteCount: Long): Long {
        val count = super.read(sink, minOf(byteCount, remaining + 1))
        remaining -= count.coerceAtLeast(0)
        if (remaining < 0) throw McpProblem("sent a response that exceeds the size limit.")
        return count
    }
}.buffer()

private val SESSION_PROTOCOLS = listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
private val CLIENT_INFO = JSONObject().put("name", "ChatDeck").put("version", "1")
private val JSON = "application/json; charset=utf-8".toMediaType()
internal const val MAX_MCP_TOOLS = 64
private const val MAX_TOOL_PAGES = 8
private const val MAX_RESULT_CHARS = 16_000
private const val MAX_RESPONSE_BYTES = 1_048_576L
