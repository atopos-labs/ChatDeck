package com.relaychat.data

import androidx.room.Entity
import androidx.room.ForeignKey

@Entity(
    primaryKeys = ["messageId", "ordinal"],
    foreignKeys = [ForeignKey(
        entity = Message::class,
        parentColumns = ["id"],
        childColumns = ["messageId"],
        onDelete = ForeignKey.CASCADE
    )]
)
data class ReplyAlternative(
    val messageId: String,
    val ordinal: Int,
    val text: String,
    val status: MessageStatus,
    val error: String?,
    val createdAt: Long?,
    val replyMetadata: String? = null
)

data class ReplyAlternativeCount(val messageId: String, val total: Int)

internal fun Message.toAlternative() = ReplyAlternative(id, variantOrdinal, text, status, error, createdAt, replyMetadata)
