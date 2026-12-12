package com.relaychat.data

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Ordered model IDs scoped by a stable provider identity, independent of display names. */
class ModelFavorites(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("model_favorites", Context.MODE_PRIVATE)

    fun load(providerIdentity: String, includeCatalogOnly: Boolean = false): List<String> =
        read(providerIdentity).filter { includeCatalogOnly || !it.catalogOnly }.map { it.id }

    fun catalogOnly(providerIdentity: String): Set<String> =
        read(providerIdentity).filter { it.catalogOnly }.mapTo(mutableSetOf()) { it.id }

    internal fun remove(provider: CustomProvider) {
        preferences.edit { remove(provider.name) }
    }

    private fun read(providerIdentity: String): List<Favorite> {
        val raw = preferences.getString(providerIdentity, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                when (val item = array.opt(index)) {
                    is String -> item.takeIf(String::isNotBlank)?.let { Favorite(it, false) }
                    is JSONObject -> item.optString("id").takeIf(String::isNotBlank)?.let { Favorite(it, true) }
                    else -> null
                }
            }.distinctBy { it.id }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(updates: Map<String, List<String>>, catalogOnlyUpdates: Map<String, Set<String>> = emptyMap()) {
        val editor = preferences.edit()
        for ((providerIdentity, modelIds) in updates) {
            val catalogOnly = catalogOnlyUpdates[providerIdentity] ?: catalogOnly(providerIdentity)
            val ids = if (providerIdentity in catalogOnlyUpdates) modelIds else modelIds + load(providerIdentity, true).filter { it in catalogOnly }
            val array = JSONArray()
            ids.filter(String::isNotBlank).distinct().forEach { id ->
                if (id in catalogOnly) array.put(JSONObject().put("id", id)) else array.put(id)
            }
            editor.putString(providerIdentity, array.toString())
        }
        if (!editor.commit()) throw IOException("Could not save model favorites.")
    }

    private data class Favorite(val id: String, val catalogOnly: Boolean)
}
