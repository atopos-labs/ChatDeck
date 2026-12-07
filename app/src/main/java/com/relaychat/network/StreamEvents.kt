package com.relaychat.network

import com.relaychat.data.ChatProtocol
import com.relaychat.data.Provider
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject

internal data class ServerEvent(val name: String, val data: String)

internal fun readEvents(source: BufferedSource, consume: (ServerEvent) -> Boolean) {
    val data = mutableListOf<String>()
    var name = ""

    fun dispatch(): Boolean {
        val keepReading = data.isEmpty() || consume(ServerEvent(name, data.joinToString("\n")))
        data.clear()
        name = ""
        return keepReading
    }

    while (true) {
        val line = source.readUtf8Line() ?: break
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

internal class StreamEvents(private val provider: Provider) {
    var finished: Boolean = false
        private set
    private var emittedText = false
    private var tokenLimit = false
    private var terminalError: String? = null

    fun consume(event: ServerEvent): List<String> {
        if (event.data.trim() == "[DONE]") {
            if (provider.protocol == ChatProtocol.CHAT_COMPLETIONS) finished = true
            return emptyList()
        }
        val json = JSONObject(event.data)
        if (event.name == "error" || !json.isNull("error")) throw providerError(json)
        val pieces = when (provider.protocol) {
            ChatProtocol.RESPONSES -> openAi(json, event.name)
            ChatProtocol.MESSAGES -> anthropic(json, event.name)
            ChatProtocol.GEMINI -> gemini(json)
            ChatProtocol.CHAT_COMPLETIONS -> chatCompletions(json)
            ChatProtocol.LOCAL -> error("Demo has no stream events")
        }.filter { it.isNotEmpty() }
        emittedText = emittedText || pieces.isNotEmpty()
        return pieces
    }

    fun checkComplete() {
        terminalError?.let { throw ChatFailure(it) }
        if (tokenLimit) throw ChatFailure("The model reached its output limit. The partial reply was saved.")
        if (!finished) throw ChatFailure("The reply ended early. You can retry.")
        if (!emittedText) throw ChatFailure("The model returned no text. Try a different prompt or model.")
    }

    private fun chatCompletions(json: JSONObject): List<String> {
        val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: return emptyList()
        val reason = choice.opt("finish_reason") as? String
        when (reason) {
            null, "" -> Unit
            "stop" -> finished = true
            "length" -> {
                tokenLimit = true
                finished = true
            }
            "content_filter", "safety" -> {
                terminalError = "${provider.label} filtered this reply."
                finished = true
            }
            "tool_calls", "function_call" -> {
                terminalError = "The model requested a tool. Try a different model or prompt."
                finished = true
            }
            else -> {
                terminalError = providerError(choice).message
                finished = true
            }
        }

        val delta = choice.optJSONObject("delta") ?: return emptyList()
        return when (val content = delta.opt("content")) {
            is String -> listOf(content)
            is JSONArray -> (0 until content.length()).mapNotNull { index ->
                val part = content.optJSONObject(index) ?: return@mapNotNull null
                if (part.optString("type") in setOf("text", "output_text")) part.opt("text") as? String else null
            }
            else -> listOfNotNull(delta.opt("refusal") as? String)
        }
    }

    private fun openAi(json: JSONObject, eventName: String): List<String> =
        when (json.optString("type", eventName)) {
            "response.output_text.delta", "response.refusal.delta" -> listOf(json.optString("delta"))
            "response.completed" -> finish()
            "response.incomplete" -> {
                tokenLimit = json.optJSONObject("response")?.optJSONObject("incomplete_details")
                    ?.optString("reason") == "max_output_tokens"
                if (!tokenLimit) throw ChatFailure("${provider.label} ended this reply before completion.")
                finish()
            }
            "response.failed", "error" -> throw providerError(json.optJSONObject("response") ?: json)
            else -> emptyList()
        }

    private fun anthropic(json: JSONObject, eventName: String): List<String> =
        when (json.optString("type", eventName)) {
            "content_block_delta" -> {
                val delta = json.optJSONObject("delta")
                if (delta?.optString("type") == "text_delta") listOf(delta.optString("text")) else emptyList()
            }
            "message_delta" -> {
                tokenLimit = json.optJSONObject("delta")?.optString("stop_reason") == "max_tokens"
                emptyList()
            }
            "message_stop" -> finish()
            else -> emptyList()
        }

    private fun gemini(json: JSONObject): List<String> {
        if (json.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty().isNotEmpty()) {
            throw ChatFailure("Gemini blocked this prompt. Try rephrasing it.")
        }
        val candidate = json.optJSONArray("candidates")?.optJSONObject(0) ?: return emptyList()
        when (candidate.optString("finishReason")) {
            "", "FINISH_REASON_UNSPECIFIED" -> Unit
            "STOP" -> finished = true
            "MAX_TOKENS" -> {
                tokenLimit = true
                finished = true
            }
            else -> throw ChatFailure("Gemini ended this reply before completion. Try rephrasing your prompt.")
        }
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: return emptyList()
        return (0 until parts.length()).mapNotNull { index ->
            parts.optJSONObject(index)?.takeUnless { it.optBoolean("thought") }?.optString("text")
        }
    }

    private fun finish(): List<String> {
        finished = true
        return emptyList()
    }

    private fun providerError(json: JSONObject): ChatFailure {
        val error = json.optJSONObject("error") ?: json
        val type = error.optString("code").ifBlank { error.optString("type") }
        return when (type) {
            "429", "rate_limit_exceeded", "rate_limit_error", "insufficient_quota" ->
                ChatFailure("${provider.label} limited this request. Check your quota or billing, or retry shortly.")
            "402", "insufficient_credits" ->
                ChatFailure("${provider.label} requires more credits for this request. Check your provider balance.")
            "500", "502", "503", "overloaded_error", "server_error" ->
                ChatFailure("${provider.label} is temporarily unavailable. Try again shortly.")
            else -> ChatFailure("${provider.label} couldn’t finish this reply. You can retry.")
        }
    }
}
