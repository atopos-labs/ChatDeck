package com.relaychat.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity
data class ImageCreation(
    @PrimaryKey val id: String,
    val prompt: String,
    val providerId: String,
    val providerLabel: String,
    val modelId: String,
    val modelLabel: String,
    val aspect: String,
    val quality: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val createdAt: Long
) {
    val fileName: String get() = "$id.${when (mimeType) {
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        else -> "png"
    }}"
}
