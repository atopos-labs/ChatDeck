package com.relaychat.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ChatFolder(val id: String, val name: String)
data class ChatFolderState(val folders: List<ChatFolder> = emptyList(), val assignments: Map<String, String> = emptyMap())

data class ChatFolderMergeResult(
    val state: ChatFolderState,
    val foldersAdded: Int,
    val assignmentsAdded: Int
)

/**
 * Adds folders and assignments from a backup without changing anything already on this device.
 * A folder ID that already exists keeps the device name, and an existing assignment wins.
 */
internal fun mergeFolderState(existing: ChatFolderState, incoming: ChatFolderState): ChatFolderMergeResult {
    val existingFolderIds = existing.folders.mapTo(HashSet()) { it.id }
    val folders = existing.folders.toMutableList()
    var foldersAdded = 0
    incoming.folders.forEach { folder ->
        if (existingFolderIds.add(folder.id)) {
            folders += folder
            foldersAdded++
        }
    }
    val validFolderIds = folders.mapTo(HashSet()) { it.id }
    val assignments = existing.assignments.toMutableMap()
    var assignmentsAdded = 0
    incoming.assignments.forEach { (chatId, folderId) ->
        if (chatId !in assignments && folderId in validFolderIds) {
            assignments[chatId] = folderId
            assignmentsAdded++
        }
    }
    return ChatFolderMergeResult(ChatFolderState(folders, assignments), foldersAdded, assignmentsAdded)
}

/** Folder metadata is separate from chat records and can be exported alongside a backup. */
class ChatFolders(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("chat_folders", Context.MODE_PRIVATE)

    fun load(): ChatFolderState = decode(preferences.getString("state", null))
    fun save(state: ChatFolderState) { preferences.edit().putString("state", encode(state)).apply() }

    companion object {
        fun newFolder(name: String) = ChatFolder(UUID.randomUUID().toString(), name.trim())
        fun encode(state: ChatFolderState): String {
            val folders = JSONArray()
            state.folders.forEach { folders.put(JSONObject().put("id", it.id).put("name", it.name)) }
            val assignments = JSONObject()
            state.assignments.forEach { (chat, folder) -> assignments.put(chat, folder) }
            return JSONObject().put("folders", folders).put("assignments", assignments).toString()
        }
        fun decode(raw: String?): ChatFolderState {
            if (raw == null) return ChatFolderState()
            return try {
                val json = JSONObject(raw)
                val array = json.optJSONArray("folders") ?: JSONArray()
                val folders = (0 until array.length()).mapNotNull { i ->
                    val item = array.optJSONObject(i) ?: return@mapNotNull null
                    val id = item.optString("id")
                    val name = item.optString("name").trim()
                    if (id.isBlank() || name.isBlank()) null else ChatFolder(id, name)
                }.distinctBy { it.id }
                val valid = folders.map { it.id }.toSet()
                val obj = json.optJSONObject("assignments") ?: JSONObject()
                val assignments = mutableMapOf<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val chat = keys.next()
                    val folder = obj.optString(chat)
                    if (chat.isNotBlank() && folder in valid) assignments[chat] = folder
                }
                ChatFolderState(folders, assignments)
            } catch (_: Exception) { ChatFolderState() }
        }
    }
}
