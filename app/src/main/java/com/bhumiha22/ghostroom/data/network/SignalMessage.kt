package com.bhumiha22.ghostroom.data.network

import com.bhumiha22.ghostroom.data.crypto.EncryptedEnvelope
import com.bhumiha22.ghostroom.data.crypto.GhostCipher
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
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
 * Compact pairing invite supporting:
 * - v3 binary link (`ghostroom://p/<base64url>`): ~69 chars without relay host, ~105 with host!
 *   Layout: `[0x03][33B compressed P-256 key][1B nameLen][UTF-8 name][UTF-8 relay host/path]`
 * - Legacy v2 JSON link (`ghostroom://pair?data=<base64url>`) and raw JSON.
 */
@Serializable
data class PairingInvite(
    val version: Int = 3,
    val peerId: String,
    val displayName: String,
    val publicKeyB64: String,
    val roomId: String = "",
    val signalingUrl: String = ""
) {
    fun toJsonString(): String = SignalJson.encodeToString(serializer(), this)

    /**
     * Encodes this invite into the ultra-compact v3 `ghostroom://p/...` binary link (~4× shorter
     * than double-Base64 JSON) with zero loss of cryptographic security.
     */
    fun toShareLink(): String {
        val rawPub = runCatching { GhostCipher.decodeB64(publicKeyB64) }.getOrNull()
        val compressed = rawPub?.let { runCatching { GhostCipher.compressEcPublicKey(it) }.getOrNull() }
        if (compressed == null || compressed.size != 33) {
            val encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(toJsonString().toByteArray(Charsets.UTF_8))
            return "$LEGACY_LINK_PREFIX$encoded"
        }

        val nameBytes = displayName.trim().take(32).toByteArray(Charsets.UTF_8)
        val cleanHost = signalingUrl.trim()
            .takeIf { it.startsWith("wss://") && !SignalingClient.isPlaceholderUrl(it) }
            ?.removePrefix("wss://")
            .orEmpty()
        val hostBytes = cleanHost.toByteArray(Charsets.UTF_8)

        val out = ByteArrayOutputStream(1 + 33 + 1 + nameBytes.size + hostBytes.size)
        out.write(COMPACT_V3_VERSION)
        out.write(compressed)
        out.write(nameBytes.size.coerceAtMost(255))
        out.write(nameBytes)
        out.write(hostBytes)

        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
        return "$COMPACT_LINK_PREFIX$token"
    }

    companion object {
        const val COMPACT_LINK_PREFIX = "ghostroom://p/"
        const val LEGACY_LINK_PREFIX = "ghostroom://pair?data="
        private const val COMPACT_V3_VERSION = 0x03

        fun isInviteLink(raw: String): Boolean =
            raw.contains(COMPACT_LINK_PREFIX) || raw.contains(LEGACY_LINK_PREFIX)

        fun fromRaw(raw: String): Result<PairingInvite> = runCatching {
            val trimmed = raw.trim()
            when {
                trimmed.contains(COMPACT_LINK_PREFIX) -> decodeCompactV3(trimmed)
                trimmed.contains(LEGACY_LINK_PREFIX) -> decodeLegacyJsonLink(trimmed)
                else -> decodeRawJson(trimmed)
            }
        }

        private fun decodeCompactV3(raw: String): PairingInvite {
            val idx = raw.indexOf(COMPACT_LINK_PREFIX)
            val token = raw.substring(idx + COMPACT_LINK_PREFIX.length)
                .takeWhile { !it.isWhitespace() && it != '?' && it != '&' && it != '#' }
            val padded = padBase64Url(token)
            val bytes = Base64.getUrlDecoder().decode(padded)
            require(bytes.size >= 35) { "Compact invite too short." }
            require((bytes[0].toInt() and 0xFF) == COMPACT_V3_VERSION) { "Unsupported invite version." }

            val compressedKey = bytes.copyOfRange(1, 34)
            val x509Key = GhostCipher.decompressEcPublicKey(compressedKey)
            val nameLen = bytes[34].toInt() and 0xFF
            require(35 + nameLen <= bytes.size) { "Corrupted invite name length." }

            val name = String(bytes, 35, nameLen, Charsets.UTF_8)
            val hostBytesLen = bytes.size - (35 + nameLen)
            val signalingUrl = if (hostBytesLen > 0) {
                val host = String(bytes, 35 + nameLen, hostBytesLen, Charsets.UTF_8).trim()
                if (host.startsWith("wss://")) host else "wss://$host"
            } else {
                ""
            }

            return PairingInvite(
                version = 3,
                peerId = GhostCipher.derivePeerIdFromPublicKey(x509Key),
                displayName = name.ifBlank { GhostCipher.derivePeerIdFromPublicKey(x509Key) },
                publicKeyB64 = GhostCipher.encodeB64(x509Key),
                roomId = "",
                signalingUrl = signalingUrl
            )
        }

        private fun decodeLegacyJsonLink(raw: String): PairingInvite {
            val idx = raw.indexOf(LEGACY_LINK_PREFIX)
            val token = raw.substring(idx + LEGACY_LINK_PREFIX.length)
                .takeWhile { !it.isWhitespace() && it != '&' && it != '#' }
            val json = String(Base64.getUrlDecoder().decode(padBase64Url(token)), Charsets.UTF_8)
            return decodeRawJson(json)
        }

        private fun decodeRawJson(json: String): PairingInvite {
            val parsed = SignalJson.decodeFromString(serializer(), json)
            require(parsed.peerId.isNotBlank()) { "Missing peerId in invite payload." }
            require(parsed.publicKeyB64.isNotBlank()) { "Missing publicKeyB64 in invite payload." }
            return parsed
        }

        private fun padBase64Url(token: String): String = when (token.length % 4) {
            2 -> "$token=="
            3 -> "$token="
            else -> token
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
