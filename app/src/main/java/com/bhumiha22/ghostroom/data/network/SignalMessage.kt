package com.bhumiha22.ghostroom.data.network

import com.bhumiha22.ghostroom.data.crypto.EncryptedEnvelope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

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
        val displayName: String = "",
        val dataOnly: Boolean = false
    ) : SignalMessage

    @Serializable
    @SerialName("offer")
    data class Offer(
        override val roomId: String,
        override val senderId: String,
        val sdp: String,
        val video: Boolean = false,
        val dataOnly: Boolean = false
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

    /**
     * End-to-end encrypted signaling wrapper (AES-256-GCM using HKDF-derived "signaling" key)
     * so signaling relays cannot inspect SDP session metadata, media lines, or ICE candidates.
     */
    @Serializable
    @SerialName("enc")
    data class Encrypted(
        override val roomId: String,
        override val senderId: String,
        val envelope: EncryptedEnvelope
    ) : SignalMessage
}

/**
 * Payload encoded into the pairing QR code or shareable `ghostroom://pair?data=...` link.
 */
@Serializable
data class PairingInvite(
    val version: Int = 2,
    val peerId: String,
    val displayName: String,
    val publicKeyB64: String,
    val roomId: String = "",
    val signalingUrl: String = ""
) {
    fun toJsonString(): String = SignalJson.encodeToString(serializer(), this)

    fun toShareLink(): String {
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(toJsonString().toByteArray(Charsets.UTF_8))
        return "ghostroom://pair?data=$encoded"
    }

    companion object {
        const val LINK_PREFIX = "ghostroom://pair?data="

        fun fromRaw(raw: String): Result<PairingInvite> = runCatching {
            val trimmed = raw.trim()
            val extracted = when {
                trimmed.contains(LINK_PREFIX) -> {
                    val idx = trimmed.indexOf(LINK_PREFIX)
                    val token = trimmed.substring(idx + LINK_PREFIX.length)
                        .takeWhile { !it.isWhitespace() && it != '&' && it != '#' }
                    // Accept both padded and unpadded URL-safe Base64.
                    val padded = when (token.length % 4) {
                        2 -> "$token=="
                        3 -> "$token="
                        else -> token
                    }
                    String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8)
                }
                else -> trimmed
            }
            val parsed = SignalJson.decodeFromString(serializer(), extracted)
            require(parsed.peerId.isNotBlank()) { "Missing peerId in invite payload." }
            require(parsed.publicKeyB64.isNotBlank()) { "Missing publicKeyB64 in invite payload." }
            parsed
        }
    }
}

/**
 * Inner plaintext envelope encrypted inside [DataChannelEncryptedFrame] before transit.
 */
@Serializable
data class DataChannelPayload(
    val id: String,
    val senderId: String,
    val text: String,
    val timestampMs: Long,
    val expiresAtMs: Long? = null
)

/**
 * Application-layer end-to-end encrypted frame transmitted over the WebRTC DTLS-SCTP DataChannel.
 */
@Serializable
data class DataChannelEncryptedFrame(
    val id: String,
    val roomId: String,
    val senderId: String,
    val timestampMs: Long,
    val expiresAtMs: Long? = null,
    val counter: Long,
    val envelope: EncryptedEnvelope
) {
    fun buildAad(): ByteArray =
        "$roomId|$senderId|$id|$timestampMs|${expiresAtMs ?: -1L}|$counter"
            .toByteArray(Charsets.UTF_8)
}

val SignalJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    classDiscriminator = "type"
}
