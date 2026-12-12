package com.relaychat.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ChatFolder(val id: String, val name: String, val project: ChatProject? = null) {
    internal fun toJson() = JSONObject().put("id", id).put("name", name).put("project", project?.toJson())
}
data class ChatFolderState(val folders: List<ChatFolder> = emptyList(), val assignments: Map<String, String> = emptyMap())

data class ProjectSummary(val projects: Int, val withInstructions: Int, val documents: Int, val textBytes: Long)

internal fun ChatFolderState.projectSummary(): ProjectSummary {
    val projects = folders.mapNotNull(ChatFolder::project)
    return ProjectSummary(
        projects.size, projects.count { it.instructions.isNotBlank() }, projects.sumOf { it.files.size },
        projects.sumOf { project ->
            project.instructions.toByteArray().size.toLong() + project.files.sumOf { it.text.toByteArray().size.toLong() }
        }
    )
}

data class ChatFolderMergeResult(
    val state: ChatFolderState,
    val foldersAdded: Int,
    val assignmentsAdded: Int,
    val projectConflicts: Int
)

internal fun ChatFolderState.retainAssignmentsFor(chatIds: Set<String>): ChatFolderState =
    copy(assignments = assignments.filterKeys { it in chatIds })

/**
 * Adds folders and assignments from a backup without changing anything already on this device.
 * Existing assignments win. Conflicting project contexts get a separate destination.
 */
internal fun mergeFolderState(existing: ChatFolderState, incoming: ChatFolderState): ChatFolderMergeResult {
    val byId = existing.folders.associateBy { it.id }.toMutableMap()
    val reserved = incoming.folders.mapTo(HashSet()) { it.id }
    val destinations = mutableMapOf<String, String>()
    val folders = existing.folders.toMutableList()
    var conflicts = 0
    incoming.folders.forEach { folder ->
        val local = byId[folder.id]
        var target = folder
        if (local != null && local.project != folder.project) {
            conflicts++
            // Reuse the same copy on repeated restores, unless it has since been edited.
            val seed = "ChatDeck/restore/${folder.id}/${folder.project?.toJson()}"
            var attempt = 0
            var id: String
            do {
                id = UUID.nameUUIDFromBytes("$seed/${attempt++}".toByteArray()).toString()
            } while (id in reserved || (id in byId && byId[id]?.project != folder.project))
            target = folder.copy(id = id, name = folder.name.take(89).trimEnd() + " (restored)")
        }
        destinations[folder.id] = target.id
        if (target.id !in byId) {
            folders += target
            byId[target.id] = target
        }
    }
    val assignments = existing.assignments.toMutableMap()
    var assignmentsAdded = 0
    incoming.assignments.forEach { (chatId, folderId) ->
        val destination = destinations[folderId] ?: return@forEach
        if (chatId !in assignments) {
            assignments[chatId] = destination
            assignmentsAdded++
        }
    }
    return ChatFolderMergeResult(ChatFolderState(folders, assignments), folders.size - existing.folders.size, assignmentsAdded, conflicts)
}

/** Folder metadata is separate from chat records and can be exported alongside a backup. */
class ChatFolders(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("chat_folders", Context.MODE_PRIVATE)

    fun load(): ChatFolderState = decode(preferences.getString("state", null))
    fun save(state: ChatFolderState) {
        update { state }
    }

    fun update(transform: (ChatFolderState) -> ChatFolderState): ChatFolderState = synchronized(writeLock) {
        val existing = load()
        val next = transform(existing)
        if (next != existing) preferences.edit { putString("state", encode(next)) }
        next
    }

    fun observe() = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "state" || key == null) trySend(load())
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(load())
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }


    companion object {
        private val writeLock = Any()

        fun newFolder(name: String) = ChatFolder(UUID.randomUUID().toString(), name.trim())
        fun encode(state: ChatFolderState): String {
            val folders = JSONArray()
            state.folders.forEach { folders.put(it.toJson()) }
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
                    val project = item.optJSONObject("project")?.let { runCatching { ChatProject.fromJson(it) }.getOrNull() }
                    if (id.isBlank() || name.isBlank()) null else ChatFolder(id, name, project)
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
