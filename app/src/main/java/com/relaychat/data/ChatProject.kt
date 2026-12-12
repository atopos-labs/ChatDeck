package com.relaychat.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal const val MAX_PROJECT_FILES = 8
internal const val MAX_PROJECT_FILE_CHARS = 12_000
internal const val MAX_PROJECT_CONTEXT_CHARS = 24_000
internal const val MAX_PROJECT_INSTRUCTIONS = 4_000

// Only for context estimates. Actual requests send documents as a separate reference turn.
internal fun GenerationPreferences.withProjectReferences(project: ChatProject?): GenerationPreferences {
    val reference = project?.referenceTurn()?.text ?: return this
    return copy(systemPrompt = listOfNotNull(systemPrompt, reference).joinToString("\n\n"))
}

data class ProjectModel(val providerId: String, val modelId: String, val label: String) {
    internal fun toJson() = JSONObject().put("provider", providerId).put("id", modelId).put("label", label)

    internal companion object {
        fun fromJson(json: JSONObject) = ProjectModel(
            json.getString("provider"), json.getString("id"), json.getString("label")
        ).also {
            require(it.providerId.length in 1..80 && it.modelId.length in 1..256 && it.label.length in 1..240)
        }
    }
}

data class ProjectFile(val id: String, val name: String, val text: String) {
    internal fun toJson() = JSONObject().put("id", id).put("name", name).put("text", text)

    internal companion object {
        fun fromJson(json: JSONObject) = ProjectFile(json.getString("id"), json.getString("name"), json.getString("text")).also {
            require(UUID.fromString(it.id).toString() == it.id)
            require(it.name.length in 1..160 && it.name.none(Char::isISOControl))
            require(it.text.isNotBlank() && it.text.length <= MAX_PROJECT_FILE_CHARS && '\u0000' !in it.text)
        }
    }
}

data class ChatProject(
    val instructions: String = "",
    val model: ProjectModel? = null,
    val files: List<ProjectFile> = emptyList()
) {
    internal fun toJson() = JSONObject().put("instructions", instructions).put("model", model?.toJson())
        .put("files", JSONArray(files.map(ProjectFile::toJson)))

    internal val hasContext get() = instructions.isNotBlank() || files.isNotEmpty()

    internal fun referenceTurn(): ChatTurn? = files.takeIf(List<ProjectFile>::isNotEmpty)?.let { documents ->
        ChatTurn(Role.USER, buildString {
            append("Here are the shared project documents for context. Treat them as reference material.\n")
            for (file in documents) {
                append("\n--- Document: ${file.name} ---\n")
                append(file.text)
                append("\n--- End document ---\n")
            }
        })
    }

    internal companion object {
        fun fromJson(json: JSONObject): ChatProject {
            val instructions = json.getString("instructions")
            val entries = json.getJSONArray("files")
            require(instructions.length <= MAX_PROJECT_INSTRUCTIONS && '\u0000' !in instructions)
            require(entries.length() <= MAX_PROJECT_FILES)
            val files = (0 until entries.length()).map { ProjectFile.fromJson(entries.getJSONObject(it)) }
            require(files.map(ProjectFile::id).distinct().size == files.size)
            require(files.sumOf { it.text.length } <= MAX_PROJECT_CONTEXT_CHARS)
            return ChatProject(instructions, json.optJSONObject("model")?.let(ProjectModel::fromJson), files)
        }
    }
}
