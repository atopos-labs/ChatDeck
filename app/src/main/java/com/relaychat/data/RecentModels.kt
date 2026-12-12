package com.relaychat.data

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

internal class RecentModels(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("recent_models", Context.MODE_PRIVATE)

    fun load(provider: ProviderProfile): List<ChatModel> = runCatching {
        val entries = JSONArray(preferences.getString(provider.name, "[]"))
        (0 until minOf(entries.length(), MAX_RECENT_MODELS)).mapNotNull { index ->
            val row = entries.optJSONObject(index) ?: return@mapNotNull null
            val id = provider.normalizeModelId(row.optString("id")) ?: return@mapNotNull null
            ChatModel(provider, id, row.optString("label").ifBlank { id })
        }.distinctBy { it.id }
    }.getOrDefault(emptyList())

    fun remove(provider: CustomProvider) = synchronized(lock) {
        preferences.edit { remove(provider.name) }
    }

    fun record(model: ChatModel) = synchronized(lock) {
        val recent = (listOf(model) + load(model.provider).filterNot { it.id == model.id }).take(MAX_RECENT_MODELS)
        val entries = JSONArray()
        recent.forEach { entries.put(JSONObject().put("id", it.id).put("label", it.label)) }
        preferences.edit { putString(model.provider.name, entries.toString()) }
    }

    private companion object {
        const val MAX_RECENT_MODELS = 8
        val lock = Any()
    }
}
