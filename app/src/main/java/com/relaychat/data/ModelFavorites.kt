package com.relaychat.data

import android.content.Context
import org.json.JSONArray

/** Ordered model IDs scoped by a stable provider identity, independent of display names. */
class ModelFavorites(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("model_favorites", Context.MODE_PRIVATE)

    fun load(providerIdentity: String): List<String> {
        val raw = preferences.getString(providerIdentity, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(providerIdentity: String, modelIds: List<String>) {
        val array = JSONArray()
        modelIds.filter(String::isNotBlank).distinct().forEach(array::put)
        preferences.edit().putString(providerIdentity, array.toString()).apply()
    }
}
