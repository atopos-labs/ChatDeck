package com.relaychat.data

import org.json.JSONObject

enum class ReasoningEffort { LOW, MEDIUM, HIGH }

/** Null inherits the next default. An empty system prompt explicitly clears instructions. */
data class GenerationPreferences(
    val systemPrompt: String? = null,
    val temperature: Double? = null,
    val topP: Double? = null,
    val maxOutputTokens: Int? = null,
    val reasoningEffort: ReasoningEffort? = null,
    val streaming: Boolean? = null,
    val webSearch: Boolean? = null
) {
    fun over(defaults: GenerationPreferences) = GenerationPreferences(
        systemPrompt = systemPrompt ?: defaults.systemPrompt,
        temperature = temperature ?: defaults.temperature,
        topP = topP ?: defaults.topP,
        maxOutputTokens = maxOutputTokens ?: defaults.maxOutputTokens,
        reasoningEffort = reasoningEffort ?: defaults.reasoningEffort,
        streaming = streaming ?: defaults.streaming,
        webSearch = webSearch ?: defaults.webSearch
    )

    fun validated(): GenerationPreferences {
        require(systemPrompt == null || systemPrompt.length <= MAX_SYSTEM_PROMPT_CHARS) {
            "Enter a system prompt up to $MAX_SYSTEM_PROMPT_CHARS characters."
        }
        require(temperature == null || temperature in 0.0..2.0) { "Enter a temperature from 0 to 2." }
        require(topP == null || topP in 0.0..1.0) { "Enter a top-p value from 0 to 1." }
        require(maxOutputTokens == null || maxOutputTokens in 1..ModelSettings.MAX_CONTEXT_TOKENS) {
            "Enter an output limit from 1 to ${ModelSettings.MAX_CONTEXT_TOKENS} tokens."
        }
        return this
    }

    internal fun encode(): String? = JSONObject()
        .put("systemPrompt", systemPrompt)
        .put("temperature", temperature)
        .put("topP", topP)
        .put("maxOutputTokens", maxOutputTokens)
        .put("reasoningEffort", reasoningEffort?.name)
        .put("streaming", streaming)
        .put("webSearch", webSearch)
        .takeIf { it.length() > 0 }?.toString()

    companion object {
        const val MAX_SYSTEM_PROMPT_CHARS = 32_000

        internal fun decode(value: String?): GenerationPreferences {
            if (value == null) return GenerationPreferences()
            val json = JSONObject(value)
            return GenerationPreferences(
                systemPrompt = json.opt("systemPrompt") as? String,
                temperature = (json.opt("temperature") as? Number)?.toDouble(),
                topP = (json.opt("topP") as? Number)?.toDouble(),
                maxOutputTokens = (json.opt("maxOutputTokens") as? Number)?.toInt(),
                reasoningEffort = ReasoningEffort.entries.firstOrNull { it.name == json.optString("reasoningEffort") },
                streaming = json.opt("streaming") as? Boolean,
                webSearch = json.opt("webSearch") as? Boolean
            ).validated()
        }
    }
}
