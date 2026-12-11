package com.relaychat.network

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatTurn
import com.relaychat.data.McpServer
import com.relaychat.data.Provider
import com.relaychat.data.ReplyTool
import com.relaychat.data.ReplyUsage
import com.relaychat.data.RequestFailure
import com.relaychat.data.addAttempt
import com.relaychat.data.objects
import com.relaychat.data.string
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import org.json.JSONArray
import org.json.JSONObject

internal data class McpApproval(
    val server: String,
    val destination: String,
    val tool: String,
    val arguments: String,
    val provider: String
)

internal fun McpClient.reply(
    servers: List<McpServer>,
    api: ChatApi,
    model: ChatModel,
    key: String?,
    turns: List<ChatTurn>,
    options: ChatRequestOptions,
    approve: suspend (McpApproval) -> Boolean
) = flow {
    check(model.supportsMcp())
    val connections = servers.map(::connection)
    try {
        val tools = linkedMapOf<String, AvailableTool>()
        for (connection in connections) {
            for (tool in connection.tools()) {
                if (tools.size == MAX_MCP_TOOLS) throw mcpFailure("The enabled MCP servers expose more than $MAX_MCP_TOOLS tools in total.")
                val safeName = tool.name.replace(UNSAFE_NAME, "_").take(48)
                tools["mcp_${tools.size}_$safeName"] = AvailableTool(connection, tool)
            }
        }
        if (tools.isEmpty()) throw mcpFailure("No tools are available. Check your enabled MCP servers in Settings.")
        val definitions = JSONArray(tools.map { (alias, entry) -> entry.definition(alias) })
        val messages = mutableListOf<JSONObject>()
        var totalUsage: ReplyUsage? = null
        var callsUsed = 0
        var emittedText = false
        for (step in 0..MAX_TOOL_ROUNDS) {
            val round = McpModelRound(definitions, messages, step < MAX_TOOL_ROUNDS && callsUsed < MAX_TOOL_CALLS)
            var roundUsage: ReplyUsage? = null
            var roundTextStarted = false
            api.mcpRound(model, key, turns, options, round).collect { event ->
                when (event) {
                    is ChatStreamEvent.Usage -> {
                        val usage = roundUsage?.updatedWith(event.usage) ?: event.usage
                        roundUsage = usage
                        emit(ChatStreamEvent.Usage(totalUsage?.addAttempt(usage) ?: usage))
                    }
                    is ChatStreamEvent.TextDelta -> {
                        if (!roundTextStarted && emittedText) emit(ChatStreamEvent.TextDelta("\n\n"))
                        roundTextStarted = true
                        emittedText = true
                        emit(event)
                    }
                    else -> emit(event)
                }
            }
            roundUsage?.let { totalUsage = totalUsage?.addAttempt(it) ?: it }
            val requested = round.calls()
            if (requested.isEmpty()) return@flow
            if (callsUsed + requested.size > MAX_TOOL_CALLS || step == MAX_TOOL_ROUNDS) {
                throw mcpFailure("The model reached the MCP tool call limit for this reply.")
            }
            val selected = requested.map { call ->
                val tool = tools[call.name] ?: throw mcpFailure("The model requested an unavailable MCP tool.")
                tool to call
            }
            messages.add(round.assistant(model.provider == Provider.DEEPSEEK))
            for ((target, call) in selected) {
                callsUsed++
                val origin = target.connection.origin
                val label = "${target.connection.server.name} / ${target.tool.name}"
                val status = ReplyTool("mcp-$callsUsed", label, "awaiting approval")
                emit(ChatStreamEvent.Tool(status))
                val approved = approve(McpApproval(
                    target.connection.server.name, origin.newBuilder().encodedPath("/").query(null).build().toString(),
                    target.tool.name, call.arguments.toString(2), model.provider.label
                ))
                val output = if (approved) {
                    emit(ChatStreamEvent.Tool(status.copy(status = "running")))
                    val start = System.nanoTime()
                    try {
                        target.connection.invoke(target.tool, call.arguments).also {
                            emit(ChatStreamEvent.Tool(status.copy(
                                status = if (it.isError) "failed" else "completed",
                                elapsedMillis = (System.nanoTime() - start) / 1_000_000
                            )))
                        }.text
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: ChatFailure) {
                        emit(ChatStreamEvent.Tool(status.copy(status = "no result")))
                        throw failure
                    }
                } else {
                    emit(ChatStreamEvent.Tool(status.copy(status = "declined")))
                    "The user declined this MCP call. Continue without running it."
                }
                messages.add(JSONObject().put("role", "tool").put("tool_call_id", call.id).put("content", output))
            }
        }
    } finally {
        connections.forEach(McpConnection::close)
    }
}

private data class AvailableTool(val connection: McpConnection, val tool: McpTool) {
    fun definition(alias: String): JSONObject {
        val description = "${tool.name} on ${connection.server.name}. ${tool.description.orEmpty()}"
        return JSONObject().put("type", "function").put("function",
            JSONObject().put("name", alias).put("description", description).put("parameters", tool.schema))
    }
}

internal class McpModelRound(
    private val definitions: JSONArray,
    private val history: List<JSONObject>,
    private val allowTools: Boolean
) {
    private val text = StringBuilder()
    private val reasoning = StringBuilder()
    private val pending = sortedMapOf<Int, ToolBuilder>()
    private var wantsTools = false

    fun configure(body: JSONObject) {
        val messages = body.getJSONArray("messages")
        history.forEach { messages.put(it) }
        body.remove("functions")
        body.remove("function_call")
        body.put("tools", definitions)
        body.put("tool_choice", if (allowTools) "auto" else "none")
    }

    fun consume(delta: JSONObject?, finishReason: String?) {
        if (finishReason == "tool_calls") wantsTools = true
        if (delta == null) return
        delta.string("reasoning_content")?.let(reasoning::append)
        val content = delta.opt("content")
        if (content is String) text.append(content)
        if (content is JSONArray) content.objects().filter { it.optString("type") in setOf("text", "output_text") }
            .forEach { text.append(it.string("text").orEmpty()) }
        for ((position, raw) in delta.optJSONArray("tool_calls").objects().withIndex()) {
            val index = raw.optInt("index", position)
            if (index !in 0 until MAX_TOOL_CALLS) throw invalidCall()
            val call = pending.getOrPut(index, ::ToolBuilder)
            if (!raw.isNull("type") && raw.optString("type") != "function") throw invalidCall()
            raw.string("id")?.let {
                if (call.id.isNotEmpty() && call.id != it) throw invalidCall()
                call.id = it
            }
            val function = raw.optJSONObject("function") ?: continue
            call.name.append(function.string("name").orEmpty())
            call.arguments.append(function.opt("arguments") as? String ?: "")
            if (call.arguments.length > MAX_ARGUMENT_CHARS || call.name.length > 64) throw invalidCall()
        }
    }

    fun checkToolCalls(): Boolean {
        if (wantsTools != pending.isNotEmpty() || wantsTools && !allowTools) throw invalidCall()
        return wantsTools
    }

    fun calls(): List<McpModelCall> = pending.values.map {
        if (it.id.isBlank() || it.id.length > 256 || it.name.isEmpty()) throw invalidCall()
        val arguments = runCatching { JSONObject(it.arguments.toString()) }.getOrElse { throw invalidCall() }
        McpModelCall(it.id, it.name.toString(), arguments)
    }.also {
        if (it.map(McpModelCall::id).distinct().size != it.size) throw invalidCall()
    }

    fun assistant(includeReasoning: Boolean) = JSONObject().put("role", "assistant")
        .put("content", text.toString().ifEmpty { null } ?: JSONObject.NULL)
        .put("tool_calls", JSONArray(pending.values.map {
            JSONObject().put("id", it.id).put("type", "function").put(
                "function", JSONObject().put("name", it.name.toString()).put("arguments", it.arguments.toString())
            )
        })).apply {
            if (includeReasoning && reasoning.isNotEmpty()) put("reasoning_content", reasoning.toString())
        }

    private class ToolBuilder {
        var id = ""
        val name = StringBuilder()
        val arguments = StringBuilder()
    }
}

internal data class McpModelCall(val id: String, val name: String, val arguments: JSONObject)
private fun invalidCall() = mcpFailure("The model returned an invalid or incomplete MCP tool call.")
private fun mcpFailure(message: String) = ChatFailure(message, requestFailure = RequestFailure.TOOL_REQUIRED)
private val UNSAFE_NAME = Regex("[^A-Za-z0-9_-]")
private const val MAX_TOOL_CALLS = 8
private const val MAX_TOOL_ROUNDS = 4
private const val MAX_ARGUMENT_CHARS = 12_000
