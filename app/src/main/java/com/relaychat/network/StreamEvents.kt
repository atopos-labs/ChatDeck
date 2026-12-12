package com.relaychat.network

import com.relaychat.data.ChatProtocol
import com.relaychat.data.Provider
import com.relaychat.data.ProviderProfile
import com.relaychat.data.ReplySource
import com.relaychat.data.ReplyTool
import com.relaychat.data.ReplyUsage
import com.relaychat.data.RequestFailure
import com.relaychat.data.addTokenCounts
import com.relaychat.data.count
import com.relaychat.data.costUsd
import com.relaychat.data.objects
import com.relaychat.data.string
import com.relaychat.network.ChatStreamEvent.*
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject

internal data class ServerEvent(val name: String, val data: String)

private val lineEndBytes = "\r\n".encodeUtf8()

internal fun readEvents(source: BufferedSource, consume: (ServerEvent) -> Boolean) {
    val data = mutableListOf<String>()
    var name = ""

    fun dispatch(): Boolean {
        val keepReading = data.isEmpty() || consume(ServerEvent(name, data.joinToString("\n")))
        data.clear()
        name = ""
        return keepReading
    }

    var firstLine = true
    var afterCarriageReturn = false
    while (!source.exhausted()) {
        if (afterCarriageReturn && source.buffer[0] == '\n'.code.toByte()) {
            source.skip(1)
            afterCarriageReturn = false
            continue
        }
        val end = source.indexOfElement(lineEndBytes)
        val rawLine = if (end < 0) source.readUtf8() else source.readUtf8(end)
        afterCarriageReturn = end >= 0 && source.readByte() == '\r'.code.toByte()
        val line = if (firstLine) rawLine.removePrefix("\uFEFF") else rawLine
        firstLine = false
        if (line.isEmpty()) {
            if (!dispatch()) return
            continue
        }
        val field = line.substringBefore(':')
        val value = line.substringAfter(':', "").removePrefix(" ")
        when (field) {
            "data" -> data.add(value)
            "event" -> name = value
        }
    }
    dispatch()
}

internal class StreamEvents(
    private val provider: ProviderProfile,
    private val readTrailingUsage: Boolean = true,
    private val mcpRound: McpModelRound? = null,
    private val nanoTime: () -> Long = System::nanoTime
) {
    var finished: Boolean = false
        private set
    var done: Boolean = false
        private set
    private var emittedText = false
    private var tokenLimit = false
    private var terminalError: ChatFailure? = null
    private val tools = mutableMapOf<String, ReplyTool>()
    private val toolStarts = mutableMapOf<String, Long>()
    private val sources = mutableSetOf<ReplySource>()
    private val streamedReasoning = mutableSetOf<Pair<String, Int>>()
    private val textPartStarts = mutableMapOf<Pair<String, Int>, Int>()
    private var answerLength = 0
    private var anthropicUsageTotals = ReplyUsage()

    fun consume(event: ServerEvent): List<ChatStreamEvent> {
        if (event.data.trim() == "[DONE]") {
            if (provider.protocol == ChatProtocol.CHAT_COMPLETIONS) finish()
            return emptyList()
        }
        val output = buildList {
            val json = JSONObject(event.data)
            if (event.name == "error" || !json.isNull("error")) throw providerError(json)
            when (provider.protocol) {
                ChatProtocol.RESPONSES -> openAi(json, event.name)
                ChatProtocol.MESSAGES -> anthropic(json, event.name)
                ChatProtocol.GEMINI -> gemini(json)
                ChatProtocol.CHAT_COMPLETIONS -> chatCompletions(json)
            }
        }
        emittedText = emittedText || output.any { it is TextDelta }
        return output
    }

    fun checkComplete() {
        terminalError?.let { throw it }
        if (tokenLimit) throw ChatFailure("The model reached its output limit. The partial reply was saved.", requestFailure = RequestFailure.OUTPUT_LIMIT)
        if (!finished) throw ChatFailure("The reply ended early. You can retry.", retryDelayMs = SHORT_RETRY_DELAY_MS, requestFailure = RequestFailure.INCOMPLETE)
        if (mcpRound?.checkToolCalls() == true) return
        if (!emittedText) throw ChatFailure("The model returned no text. Try a different prompt or model.", requestFailure = RequestFailure.NO_REPLY)
    }

    private fun MutableList<ChatStreamEvent>.chatCompletions(json: JSONObject) {
        fun usageOf(usage: JSONObject?) = usage?.let {
            val details = it.optJSONObject("prompt_tokens_details")
            ReplyUsage(it.count("prompt_tokens"), it.count("completion_tokens"), it.count("total_tokens"),
                it.optJSONObject("completion_tokens_details")?.count("reasoning_tokens"),
                cachedTokens = details?.count("cached_tokens") ?: it.count("prompt_cache_hit_tokens"),
                cacheWriteTokens = details?.count("cache_write_tokens"),
                reportedCostUsd = when (provider) {
                    Provider.ANONROUTER, Provider.OPENROUTER -> it.costUsd("cost")
                    else -> null
                })
        }
        val nested = usageOf(json.optJSONObject("x_groq")?.optJSONObject("usage"))
        val standard = usageOf(json.optJSONObject("usage"))
        reportUsage(if (standard == null) nested else nested?.updatedWith(standard) ?: standard)
        if (finished) return
        val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: return
        val reason = choice.opt("finish_reason") as? String
        mcpRound?.consume(choice.optJSONObject("delta"), reason)
        when (reason) {
            null, "" -> Unit
            "stop" -> finish(mayHaveTrailingUsage = true)
            "length" -> {
                tokenLimit = true
                finish(mayHaveTrailingUsage = true)
            }
            "content_filter", "safety" -> {
                terminalError = ChatFailure("${provider.label} filtered this reply.", requestFailure = RequestFailure.FILTERED)
                finish(mayHaveTrailingUsage = true)
            }
            "tool_calls", "function_call" -> {
                if (mcpRound == null || reason == "function_call") {
                    terminalError = ChatFailure("The model requested a tool. Try a different model or prompt.", requestFailure = RequestFailure.TOOL_REQUIRED)
                }
                finish(mayHaveTrailingUsage = true)
            }
            else -> {
                terminalError = providerError(choice)
                finish(mayHaveTrailingUsage = true)
            }
        }

        val delta = choice.optJSONObject("delta") ?: return
        reasoning(delta.string("reasoning_content") ?: delta.string("reasoning"))
        if (mcpRound == null) for ((index, call) in delta.optJSONArray("tool_calls").objects().withIndex()) {
            val function = call.optJSONObject("function") ?: continue
            val key = "tool:${call.count("index") ?: index.toLong()}"
            tool(key, function.string("name"), input = function.string("arguments"), appendInput = true)
        }
        delta.optJSONObject("function_call")?.let {
            tool("function", it.string("name"), input = it.string("arguments"), appendInput = true)
        }
        when (val content = delta.opt("content")) {
            is String -> text(content)
            is JSONArray -> for (part in content.objects()) {
                if (part.optString("type") in setOf("text", "output_text")) text(part.string("text"))
            }
            else -> text(delta.string("refusal"))
        }
    }

    private fun MutableList<ChatStreamEvent>.openAi(json: JSONObject, eventName: String) {
        val itemId = json.optString("item_id")
        val partKey = itemId to json.optInt("content_index")
        when (json.optString("type", eventName)) {
            "response.output_text.delta", "response.refusal.delta" -> {
                textPartStarts.putIfAbsent(partKey, answerLength)
                text(json.string("delta"))
            }
            "response.reasoning_summary_text.delta", "response.reasoning_text.delta" -> {
                val index = json.optInt("summary_index", json.optInt("content_index"))
                if (streamedReasoning.add(itemId to index) && streamedReasoning.size > 1) reasoning("\n\n")
                reasoning(json.string("delta"))
            }
            "response.output_text.annotation.added" -> citation(json.optJSONObject("annotation"))
            "response.output_item.added", "response.output_item.done" -> {
                val isDone = json.optString("type", eventName) == "response.output_item.done"
                json.optJSONObject("item")?.let { responseItem(it, isDone) }
            }
            "response.web_search_call.in_progress", "response.web_search_call.searching" ->
                tool(itemId, "Web search", json.optString("type", eventName).substringAfterLast('.'), start = true)
            "response.web_search_call.completed" -> tool(itemId, "Web search", "completed", stop = true)
            "response.function_call_arguments.delta" ->
                tool(itemId, input = json.string("delta"), appendInput = true)
            "response.function_call_arguments.done" -> tool(itemId, input = json.string("arguments"))
            "response.completed" -> {
                responseMetadata(json.optJSONObject("response"))
                finish()
            }
            "response.incomplete" -> {
                val response = json.optJSONObject("response")
                responseMetadata(response)
                tokenLimit = response?.optJSONObject("incomplete_details")
                    ?.optString("reason") == "max_output_tokens"
                if (!tokenLimit) terminalError = ChatFailure("${provider.label} ended this reply before completion.", requestFailure = RequestFailure.INCOMPLETE)
                finish()
            }
            "response.failed", "error" -> {
                val response = json.optJSONObject("response")
                responseMetadata(response)
                terminalError = providerError(response ?: json)
                finish()
            }
        }
    }

    private fun MutableList<ChatStreamEvent>.responseMetadata(response: JSONObject?) {
        reportUsage(response?.optJSONObject("usage")?.let {
            ReplyUsage(it.count("input_tokens"), it.count("output_tokens"), it.count("total_tokens"),
                it.optJSONObject("output_tokens_details")?.count("reasoning_tokens"),
                cachedTokens = it.optJSONObject("input_tokens_details")?.count("cached_tokens"),
                cacheWriteTokens = it.optJSONObject("input_tokens_details")?.count("cache_write_tokens"))
        })
        response?.optJSONArray("output").objects().forEach { responseItem(it, final = true) }
    }

    private fun MutableList<ChatStreamEvent>.responseItem(item: JSONObject, final: Boolean) {
        val id = item.optString("id")
        val kind = item.optString("type")
        when (kind) {
            "reasoning" -> {
                if (!final) return
                val parts = item.optJSONArray("summary") ?: item.optJSONArray("content")
                for ((index, part) in parts.objects().withIndex()) {
                    val text = part.string("text")?.takeIf(String::isNotEmpty) ?: continue
                    if (streamedReasoning.add(id to index)) {
                        if (streamedReasoning.size > 1) reasoning("\n\n")
                        reasoning(text)
                    }
                }
            }
            "message" -> for ((index, part) in item.optJSONArray("content").objects().withIndex()) {
                val start = textPartStarts[id to index]
                val text = part.string("text")
                part.optJSONArray("annotations").objects().forEach { citation(it, start, text) }
            }
            "web_search_call" -> {
                val action = item.optJSONObject("action")
                val input = action?.string("query") ?: action?.string("url")
                    ?: action?.optJSONArray("queries")?.toString()
                tool(id, "Web search", item.string("status"), input, start = !final, stop = final)
                action?.optJSONArray("sources").objects().forEach {
                    source(it.string("url"), it.string("title"))
                }
            }
            "function_call_output", "custom_tool_call_output" -> {
                val call = item.string("call_id") ?: id
                val key = tools.entries.firstOrNull { it.value.id == call }?.key ?: call
                tool(key, tools[key]?.name ?: "Tool result", item.string("status"), result = item.detail("output"))
            }
            "function_call", "custom_tool_call", "mcp_call", "file_search_call", "code_interpreter_call" ->
                tool(id, item.string("name") ?: kind.replace('_', ' '), item.string("status"),
                    input = item.detail("arguments") ?: item.detail("input") ?: item.detail("queries") ?: item.string("code"),
                    result = item.detail("output") ?: item.detail("results") ?: item.detail("outputs"),
                    start = !final, stop = final, id = item.string("call_id") ?: id)
        }
    }

    private fun MutableList<ChatStreamEvent>.citation(annotation: JSONObject?, start: Int? = null, text: String? = null) {
        if (annotation?.optString("type") != "url_citation") return
        val end = annotation.count("end_index")?.takeIf { start != null && text != null && it <= text.codePointCount(0, text.length) }
        source(annotation.string("url"), annotation.string("title"),
            if (start != null && text != null && end != null) start + text.offsetByCodePoints(0, end.toInt()) else null)
    }

    private fun MutableList<ChatStreamEvent>.anthropic(json: JSONObject, eventName: String) {
        val key = "block:${json.optInt("index")}"
        when (json.optString("type", eventName)) {
            "message_start" -> anthropicUsage(json.optJSONObject("message")?.optJSONObject("usage"))
            "content_block_start" -> {
                val block = json.optJSONObject("content_block") ?: return
                when (val kind = block.optString("type")) {
                    "thinking" -> reasoning(block.string("thinking"))
                    "tool_use", "server_tool_use" -> tool(key, block.string("name"),
                        input = block.optJSONObject("input")?.takeIf { it.length() > 0 }?.toString(),
                        start = kind == "server_tool_use", id = block.string("id"))
                    "web_search_tool_result", "code_execution_tool_result", "web_fetch_tool_result" -> {
                        val callId = block.string("tool_use_id")
                        val callKey = tools.entries.firstOrNull { it.value.id == callId }?.key ?: key
                        val result = if (kind == "web_search_tool_result") anthropicSearchResults(block) else block.detail("content")
                        tool(callKey, tools[callKey]?.name ?: kind.replace('_', ' '), result = result, stop = true, id = callId)
                    }
                }
            }
            "content_block_delta" -> {
                val delta = json.optJSONObject("delta") ?: return
                when (delta.optString("type")) {
                    "text_delta" -> text(delta.string("text"))
                    "thinking_delta" -> reasoning(delta.string("thinking"))
                    "input_json_delta" -> tool(key, input = delta.string("partial_json"), appendInput = true)
                }
            }
            "message_delta" -> {
                when (json.optJSONObject("delta")?.optString("stop_reason")) {
                    "max_tokens" -> tokenLimit = true
                    "refusal" -> terminalError = ChatFailure("${provider.label} filtered this reply.", requestFailure = RequestFailure.FILTERED)
                    "tool_use" -> terminalError = ChatFailure("The model requested a tool. Try a different model or prompt.", requestFailure = RequestFailure.TOOL_REQUIRED)
                }
                anthropicUsage(json.optJSONObject("usage"))
            }
            "message_stop" -> finish()
        }
    }

    private fun MutableList<ChatStreamEvent>.anthropicUsage(usage: JSONObject?) {
        if (usage == null) return
        val cacheCreation = usage.optJSONObject("cache_creation")
        val oneHour = cacheCreation?.count("ephemeral_1h_input_tokens")
        val fiveMinutes = cacheCreation?.count("ephemeral_5m_input_tokens")
        val writes = usage.count("cache_creation_input_tokens") ?: if (oneHour != null || fiveMinutes != null) {
            addTokenCounts(oneHour ?: 0, fiveMinutes ?: 0)
        } else null
        val update = ReplyUsage(
            inputTokens = usage.count("input_tokens"), outputTokens = usage.count("output_tokens"),
            cachedTokens = usage.count("cache_read_input_tokens"), cacheWriteTokens = writes,
            cacheWriteOneHourTokens = oneHour
        )
        anthropicUsageTotals = anthropicUsageTotals.updatedWith(update)
        val totals = anthropicUsageTotals
        val updatedInput = if (update.inputTokens != null || update.cachedTokens != null || writes != null) {
            totals.inputTokens?.let {
                addTokenCounts(addTokenCounts(it, totals.cachedTokens ?: 0), totals.cacheWriteTokens ?: 0)
            }
        } else null
        reportUsage(update.copy(inputTokens = updatedInput))
    }

    private fun MutableList<ChatStreamEvent>.anthropicSearchResults(block: JSONObject): String? {
        val items = block.optJSONArray("content") ?: return block.optJSONObject("content")?.string("error_code")
        return items.objects().mapNotNull { result ->
            val url = result.string("url") ?: return@mapNotNull null
            val title = result.string("title")
            source(url, title)
            listOfNotNull(title, url).joinToString("\n")
        }.joinToString("\n\n").takeIf(String::isNotEmpty)
    }

    private fun MutableList<ChatStreamEvent>.gemini(json: JSONObject) {
        reportUsage(json.optJSONObject("usageMetadata")?.let {
            ReplyUsage(it.count("promptTokenCount"), it.count("candidatesTokenCount"), it.count("totalTokenCount"),
                it.count("thoughtsTokenCount"), it.count("cachedContentTokenCount"))
        })
        if (finished) return
        if (json.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty().isNotEmpty()) {
            throw ChatFailure("Gemini blocked this prompt. Try rephrasing it.", requestFailure = RequestFailure.FILTERED)
        }
        val candidate = json.optJSONArray("candidates")?.optJSONObject(0) ?: return
        when (candidate.optString("finishReason")) {
            "", "FINISH_REASON_UNSPECIFIED" -> Unit
            "STOP" -> finish(mayHaveTrailingUsage = true)
            "MAX_TOKENS" -> {
                tokenLimit = true
                finish(mayHaveTrailingUsage = true)
            }
            else -> {
                val filtered = candidate.optString("finishReason") in
                    setOf("SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY")
                terminalError = ChatFailure(
                    "Gemini ended this reply before completion. Try rephrasing your prompt.",
                    requestFailure = if (filtered) RequestFailure.FILTERED else RequestFailure.INCOMPLETE
                )
                finish()
                return
            }
        }
        for (part in candidate.optJSONObject("content")?.optJSONArray("parts").objects()) {
            if (part.optBoolean("thought")) reasoning(part.string("text")) else text(part.string("text"))
            part.optJSONObject("functionCall")?.let {
                tool(it.string("id") ?: "gemini:${tools.size}", it.string("name"), input = it.detail("args"))
            }
            part.optJSONObject("functionResponse")?.let {
                val name = it.string("name")
                val key = it.string("id") ?: tools.entries.lastOrNull { entry -> entry.value.name == name }?.key
                    ?: "gemini:${tools.size}"
                tool(key, name, result = it.detail("response"))
            }
        }
    }

    private fun finish(mayHaveTrailingUsage: Boolean = false) {
        finished = true
        done = !mayHaveTrailingUsage || !readTrailingUsage
    }

    private fun MutableList<ChatStreamEvent>.text(value: String?) {
        if (value.isNullOrEmpty()) return
        answerLength += value.length
        add(TextDelta(value))
    }

    private fun MutableList<ChatStreamEvent>.reasoning(value: String?) {
        if (!value.isNullOrEmpty()) add(ReasoningDelta(value))
    }

    private fun MutableList<ChatStreamEvent>.reportUsage(usage: ReplyUsage?) {
        if (usage != null && usage != ReplyUsage()) add(Usage(usage))
    }

    private fun MutableList<ChatStreamEvent>.source(url: String?, title: String?, end: Int? = null) {
        val source = ReplySource.from(url, title, end) ?: return
        if (sources.add(source)) add(Source(source))
    }

    private fun MutableList<ChatStreamEvent>.tool(
        key: String, name: String? = null, status: String? = null, input: String? = null,
        result: String? = null, start: Boolean = false, stop: Boolean = false, appendInput: Boolean = false,
        id: String? = null
    ) {
        if (key.isBlank()) return
        val previous = tools[key]
        val label = name ?: previous?.name ?: return
        if (start && previous?.elapsedMillis == null) toolStarts.putIfAbsent(key, nanoTime())
        val elapsed = if (stop) toolStarts.remove(key)?.let { (nanoTime() - it) / 1_000_000 } else null
        val updated = ReplyTool(
            id ?: previous?.id ?: key, label, status ?: previous?.status,
            if (appendInput && input != null) previous?.input.orEmpty() + input else input ?: previous?.input,
            result ?: previous?.result, elapsed ?: previous?.elapsedMillis
        )
        if (updated == previous) return
        tools[key] = updated
        add(Tool(updated))
    }

    private fun providerError(json: JSONObject): ChatFailure {
        if (provider == Provider.CHATGPT) chatGptFailure(json)?.let { return it }
        json.quotaFailure(provider)?.let { return it }
        json.inputFailure()?.let { return it }
        val error = json.optJSONObject("error") ?: json
        val type = error.optString("code").ifBlank { error.optString("type") }
        return when (type) {
            "401", "403", "invalid_api_key", "authentication_error", "permission_error" ->
                ChatFailure("${provider.label} denied access. Check your API key and model permissions.", requestFailure = RequestFailure.AUTHENTICATION)
            "404", "model_not_found", "not_found_error" ->
                ChatFailure("${provider.label} couldn’t find this model.", requestFailure = RequestFailure.MODEL_NOT_FOUND)
            "429", "rate_limit_exceeded", "rate_limit_error" ->
                ChatFailure("${provider.label} limited this request. Check your quota or retry shortly.", retryDelayMs = SHORT_RETRY_DELAY_MS, requestFailure = RequestFailure.RATE_LIMIT)
            "402" ->
                ChatFailure("${provider.label} requires more credits for this request. Check your provider balance.", requestFailure = RequestFailure.PAYMENT)
            "500", "502", "503", "504", "529", "overloaded_error", "server_error", "api_error", "service_unavailable", "UNAVAILABLE" ->
                ChatFailure("${provider.label} is temporarily unavailable. Try again shortly.", retryDelayMs = SHORT_RETRY_DELAY_MS, requestFailure = RequestFailure.PROVIDER)
            else -> ChatFailure("${provider.label} couldn’t finish this reply. You can retry.")
        }
    }
}

private fun JSONObject.detail(key: String): String? = when (val value = opt(key)) {
    is String, is JSONObject, is JSONArray -> value.toString().takeIf(String::isNotBlank)
    else -> null
}
