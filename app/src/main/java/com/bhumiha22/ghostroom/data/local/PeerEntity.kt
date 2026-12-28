package com.bhumiha22.ghostroom.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.bhumiha22.ghostroom.data.crypto.KeyVerificationStatus

@Entity(tableName = "peers")
data class PeerEntity(
    @PrimaryKey
    val peerId: String,
    val displayName: String,
    val publicKeyB64: String,
    val roomId: String,
    val signalingUrl: String,
    val safetyNumber: String,
    val keyStatus: String = KeyVerificationStatus.UNVERIFIED.name,
    val verifiedAtMs: Long? = null,
    val lastMessagePreview: String? = null,
    val lastMessageAtMs: Long = System.currentTimeMillis()
) {
    fun parsedKeyStatus(): KeyVerificationStatus =
        runCatching { KeyVerificationStatus.valueOf(keyStatus) }
            .getOrDefault(KeyVerificationStatus.UNVERIFIED)
}
