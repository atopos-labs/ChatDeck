package com.relaychat.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

enum class AssistantBackground { DEFAULT, ACCENT, SECONDARY, TERTIARY }

@Entity
data class AssistantProfile(
    @PrimaryKey val id: String,
    val name: String,
    val providerId: String,
    val modelId: String,
    val modelLabel: String,
    val avatar: String,
    val background: AssistantBackground,
    val generationData: String?,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false
) {
    val generation: GenerationPreferences get() = GenerationPreferences.decode(generationData)
}
