package com.bhumiha22.ghostroom.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "messages",
    indices = [
        Index(value = ["peerId", "timestampMs"]),
        Index(value = ["expiresAtMs"])
    ]
)
data class MessageEntity(
    @PrimaryKey
    val id: String,
    val peerId: String,
    val senderId: String,
    val content: String,
    val timestampMs: Long,
    val expiresAtMs: Long? = null,
    val isOutgoing: Boolean,
    val deliveryState: String = DELIVERY_SENT
) {
    companion object {
        const val DELIVERY_PENDING = "PENDING"
        const val DELIVERY_SENT = "SENT"
        const val DELIVERY_LOCAL_ONLY = "LOCAL_ONLY"
        const val DELIVERY_FAILED = "FAILED"
    }
}
