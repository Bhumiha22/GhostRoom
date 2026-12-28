package com.bhumiha22.ghostroom.data.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
sealed interface SignalMessage {

    val roomId: String
    val senderId: String

    @Serializable
    @SerialName("join")
    data class Join(
        override val roomId: String,
        override val senderId: String,
        val publicKeyB64: String,
        val displayName: String = ""
    ) : SignalMessage

    @Serializable
    @SerialName("offer")
    data class Offer(
        override val roomId: String,
        override val senderId: String,
        val sdp: String,
        val video: Boolean = false
    ) : SignalMessage

    @Serializable
    @SerialName("answer")
    data class Answer(
        override val roomId: String,
        override val senderId: String,
        val sdp: String
    ) : SignalMessage

    @Serializable
    @SerialName("ice")
    data class IceCandidate(
        override val roomId: String,
        override val senderId: String,
        val sdpMid: String,
        val sdpMLineIndex: Int,
        val candidate: String
    ) : SignalMessage

    @Serializable
    @SerialName("hangup")
    data class Hangup(
        override val roomId: String,
        override val senderId: String,
        val reason: String = "user"
    ) : SignalMessage
}

/**
 * Payload encoded into the pairing QR code or pasted manually to establish a peer room.
 */
@Serializable
data class PairingInvite(
    val version: Int = 1,
    val peerId: String,
    val displayName: String,
    val publicKeyB64: String,
    val roomId: String,
    val signalingUrl: String
) {
    fun toJsonString(): String = SignalJson.encodeToString(serializer(), this)

    companion object {
        fun fromRaw(raw: String): Result<PairingInvite> = runCatching {
            val trimmed = raw.trim()
            val jsonText = if (trimmed.startsWith("ghostroom://pair?data=")) {
                val encoded = trimmed.removePrefix("ghostroom://pair?data=")
                String(java.util.Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8)
            } else {
                trimmed
            }
            val parsed = SignalJson.decodeFromString(serializer(), jsonText)
            require(parsed.peerId.isNotBlank()) { "Missing peerId in invite payload." }
            require(parsed.publicKeyB64.isNotBlank()) { "Missing publicKeyB64 in invite payload." }
            require(parsed.roomId.isNotBlank()) { "Missing roomId in invite payload." }
            parsed
        }
    }
}

/**
 * Wire envelope sent over the WebRTC encrypted DataChannel (DTLS-SCTP).
 */
@Serializable
data class DataChannelPayload(
    val id: String,
    val senderId: String,
    val text: String,
    val timestampMs: Long,
    val expiresAtMs: Long? = null
)

val SignalJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    classDiscriminator = "type"
}
