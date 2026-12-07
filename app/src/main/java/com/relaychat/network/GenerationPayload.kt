package com.relaychat.network

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.Provider
import com.relaychat.data.ReasoningEffort
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.applyGenerationPreferences(model: ChatModel, preferences: GenerationPreferences) {
    val protocol = model.provider.protocol
    preferences.systemPrompt?.let { prompt ->
        val instructions = prompt.takeUnless(String::isBlank)
        when (protocol) {
            ChatProtocol.RESPONSES -> put("instructions", instructions)
            ChatProtocol.MESSAGES -> put("system", instructions)
            ChatProtocol.GEMINI -> {
                remove("system_instruction")
                put("systemInstruction", instructions?.let {
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", it)))
                })
            }
            ChatProtocol.CHAT_COMPLETIONS -> Unit // Set as the first message.
        }
    }

    val effort = preferences.reasoningEffort?.takeUnless {
        when (model.provider) {
            Provider.OPENAI -> model.id.startsWith("gpt-4") || model.id.startsWith("gpt-3")
            Provider.ANTHROPIC -> model.id.startsWith("claude-3") && !model.id.startsWith("claude-3-7")
            Provider.GEMINI -> model.id.startsWith("gemini-2.0") || model.id.startsWith("gemini-1")
            else -> false
        }
    }
    val level = effort?.name?.lowercase()
    val geminiConfig = if (protocol == ChatProtocol.GEMINI) optJSONObject("generationConfig") ?: JSONObject() else null
    if (effort != null) {
        when (protocol) {
            ChatProtocol.RESPONSES -> objectField("reasoning").put("effort", level)
            ChatProtocol.MESSAGES -> applyClaudeEffort(model, effort)
            ChatProtocol.CHAT_COMPLETIONS -> if (model.provider == Provider.OPENROUTER) {
                remove("reasoning_effort")
                objectField("reasoning").put("effort", level)
            } else {
                put("reasoning_effort", level)
            }
            ChatProtocol.GEMINI -> geminiConfig!!.objectField("thinkingConfig").apply {
                if (model.id.startsWith("gemini-2.5")) {
                    remove("thinkingLevel")
                    put("thinkingBudget", when (effort) {
                        ReasoningEffort.LOW -> 1024
                        ReasoningEffort.MEDIUM -> 4096
                        ReasoningEffort.HIGH -> 8192
                    })
                } else {
                    remove("thinkingBudget")
                    val supported = if (effort == ReasoningEffort.MEDIUM && model.id.startsWith("gemini-3-pro")) {
                        ReasoningEffort.HIGH
                    } else effort
                    put("thinkingLevel", supported.name)
                }
            }
        }
    }

    if (protocol == ChatProtocol.CHAT_COMPLETIONS && preferences.streaming == false) remove("stream_options")
    if (supportsSampling(model, effort)) {
        val config = geminiConfig ?: this
        if (model.provider == Provider.ANTHROPIC) {
            // Anthropic rejects requests with both sampling controls.
            if (preferences.temperature != null) config.remove("top_p")
            else if (preferences.topP != null) config.remove("temperature")
        }
        preferences.temperature?.let {
            if (protocol == ChatProtocol.MESSAGES && it > 1.0) {
                throw ChatFailure("The Messages API accepts a temperature from 0 to 1.")
            }
            config.put("temperature", it)
        }
        if (model.provider != Provider.ANTHROPIC || preferences.temperature == null) {
            preferences.topP?.let { config.put(if (geminiConfig != null) "topP" else "top_p", it) }
        }
    }
    if (geminiConfig != null && geminiConfig.length() > 0) put("generationConfig", geminiConfig)
}

private fun JSONObject.objectField(key: String): JSONObject =
    optJSONObject(key) ?: JSONObject().also { put(key, it) }

private fun JSONObject.applyClaudeEffort(model: ChatModel, effort: ReasoningEffort) {
    val legacy = listOf("claude-3-7", "claude-opus-4-1", "claude-opus-4-2025", "claude-sonnet-4-2025", "claude-haiku-4-5", "claude-sonnet-4-5")
    if (legacy.any(model.id::startsWith)) {
        val maxTokens = getInt("max_tokens")
        if (maxTokens <= 1024) throw ChatFailure("Raise the output limit above 1,024 tokens to enable Claude thinking.")
        val budget = when (effort) {
            ReasoningEffort.LOW -> 1024
            ReasoningEffort.MEDIUM -> 4096
            ReasoningEffort.HIGH -> 8192
        }
        put("thinking", JSONObject().put("type", "enabled").put("budget_tokens", minOf(budget, maxTokens - 1)))
    } else {
        put("thinking", JSONObject().put("type", "adaptive"))
        objectField("output_config").put("effort", effort.name.lowercase())
    }
    // Anthropic thinking requests only accept the default sampling configuration.
    remove("temperature")
    remove("top_p")
    remove("top_k")
}

private fun supportsSampling(model: ChatModel, effort: ReasoningEffort?): Boolean = when (model.provider) {
    Provider.OPENAI -> !model.id.matches(Regex("^o[1-9].*")) && !model.id.startsWith("gpt-6") &&
        !(model.id.startsWith("gpt-5") && (effort != null || !model.id.startsWith("gpt-5.")))
    Provider.ANTHROPIC -> effort == null && !model.id.matches(Regex("^claude-(opus-4-[78]|opus-5|sonnet-5|fable-5|mythos|haiku-5).*"))
    else -> model.provider.protocol != ChatProtocol.MESSAGES || effort == null
}
