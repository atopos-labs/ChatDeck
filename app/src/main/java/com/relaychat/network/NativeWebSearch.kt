package com.relaychat.network

import com.relaychat.data.ChatModel
import com.relaychat.data.Provider
import org.json.JSONArray
import org.json.JSONObject

// Provider model catalogs do not report hosted-tool support.
private val openAiWebSearchModels = setOf(
    "gpt-4.1", "gpt-4.1-mini", "gpt-4o", "gpt-4o-mini",
    "gpt-5", "gpt-5-mini", "gpt-5-nano", "gpt-5.1", "gpt-5.2", "gpt-5.2-pro",
    "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.4-pro",
    "gpt-6-astra", "gpt-6-sol", "gpt-6-luna", "gpt-6.1-sol", "gpt-6.2-astra", "gpt-6.2-sol",
    "o3", "o4-mini"
)
private val openAiSnapshotSuffix = Regex("-\\d{4}-\\d{2}-\\d{2}$")

internal fun ChatModel.supportsNativeWebSearch(): Boolean =
    provider == Provider.OPENAI && id.replace(openAiSnapshotSuffix, "") in openAiWebSearchModels

internal fun JSONObject.addNativeWebSearch() {
    val tools = optJSONArray("tools") ?: JSONArray()
    if ((0 until tools.length()).none { tools.optJSONObject(it)?.optString("type") == "web_search" }) {
        tools.put(JSONObject().put("type", "web_search"))
    }
    val include = optJSONArray("include") ?: JSONArray()
    val sources = "web_search_call.action.sources"
    if ((0 until include.length()).none { include.optString(it) == sources }) include.put(sources)
    put("tools", tools)
    put("include", include)
    put("tool_choice", JSONObject().put("type", "web_search"))
}
