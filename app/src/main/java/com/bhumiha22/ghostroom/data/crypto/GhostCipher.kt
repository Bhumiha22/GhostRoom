package com.bhumiha22.ghostroom.data.crypto

import kotlinx.serialization.Serializable
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Serializable AES-256-GCM ciphertext envelope used for end-to-end encrypted chat payloads,
 * signaling frames, and column-level local storage encryption.
 */
@Serializable
data class EncryptedEnvelope(
    val v: Int = 1,
    val ivB64: String,
    val ctB64: String,
    val counter: Long = 0L,
    val ephemeralPubB64: String? = null
)

/**
 * High-grade cryptographic primitives built strictly on standard JCA APIs (zero legacy ciphers):
 * - ECDH P-256 (secp256r1) key agreement + per-message ephemeral forward secrecy
 * - HKDF-SHA256 (RFC 5869) with domain separation
 * - AES-256-GCM authenticated encryption with 96-bit random nonces, 128-bit tags, and AAD binding
 */
object GhostCipher {

    const val AES_KEY_BYTES = 32
    const val GCM_IV_BYTES = 12
    const val GCM_TAG_BITS = 128
    private const val HMAC_SHA256 = "HmacSHA256"
    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val EC_CURVE = "secp256r1"
    private val secureRandom = SecureRandom()

    fun generateEcKeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec(EC_CURVE), secureRandom)
        return kpg.generateKeyPair()
    }

    fun decodeEcPublicKey(x509Bytes: ByteArray): java.security.PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(x509Bytes))

    fun decodeEcPrivateKey(pkcs8Bytes: ByteArray): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8Bytes))

    fun computeEcdhSharedSecret(privateKey: PrivateKey, peerPublicKeyBytes: ByteArray): ByteArray {
        val peerPublic = decodeEcPublicKey(peerPublicKeyBytes)
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(privateKey)
        agreement.doPhase(peerPublic, true)
        return agreement.generateSecret()
    }

    /**
     * RFC 5869 HKDF-SHA256 Extract + Expand.
     */
    fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray = ByteArray(32),
        info: ByteArray,
        outputLength: Int = AES_KEY_BYTES
    ): ByteArray {
        require(outputLength in 1..(255 * 32)) { "Invalid HKDF output length: $outputLength" }
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        return try {
            val out = ByteArray(outputLength)
            var t = ByteArray(0)
            var offset = 0
            var counter = 1
            while (offset < outputLength) {
                val input = ByteArray(t.size + info.size + 1)
                System.arraycopy(t, 0, input, 0, t.size)
                System.arraycopy(info, 0, input, t.size, info.size)
                input[input.size - 1] = counter.toByte()
                val next = hmacSha256(prk, input)
                zeroize(input, t)
                t = next
                val copyLen = minOf(t.size, outputLength - offset)
                System.arraycopy(t, 0, out, offset, copyLen)
                offset += copyLen
                counter += 1
            }
            zeroize(t)
            out
        } finally {
            zeroize(prk)
        }
    }

    /**
     * Derives domain-separated 256-bit keys for chat, media-frame, and signaling encryption.
     */
    fun deriveDomainKey(
        sharedSecret: ByteArray,
        roomId: String,
        domain: String,
        salt: ByteArray = ByteArray(0)
    ): ByteArray {
        val domainSalt = if (salt.isNotEmpty()) {
            salt
        } else {
            MessageDigest.getInstance("SHA-256")
                .digest("GhostRoom-v2:$roomId".toByteArray(Charsets.UTF_8))
        }
        val info = "GhostRoom/$domain/AES-256-GCM".toByteArray(Charsets.UTF_8)
        return hkdfSha256(ikm = sharedSecret, salt = domainSalt, info = info, outputLength = AES_KEY_BYTES)
    }

    /**
     * Derives a symmetric 256-bit fallback room key from both peers' identity public keys + roomId
     * using canonical ordering so both devices derive the exact same key (used only as an inner
     * ratchet salt/fallback; primary ECDH sessions mix the private ECDH secret).
     */
    fun deriveOrderedPairSalt(localPub: ByteArray, remotePub: ByteArray, roomId: String): ByteArray {
        val (first, second) = canonicalOrder(localPub, remotePub)
        val md = MessageDigest.getInstance("SHA-256")
        md.update("GhostRoom-FrameSalt-v2".toByteArray(Charsets.UTF_8))
        md.update(first)
        md.update(second)
        md.update(roomId.toByteArray(Charsets.UTF_8))
        return md.digest()
    }

    /**
     * Derives a deterministic, opaque room identifier from both peers' sorted identity public keys
     * so Phone A and Phone B always join the exact same signaling room regardless of scan order.
     */
    fun deriveDeterministicRoomId(localPub: ByteArray, remotePub: ByteArray): String {
        val (first, second) = canonicalOrder(localPub, remotePub)
        val md = MessageDigest.getInstance("SHA-256")
        md.update("GhostRoom-RoomID-v2".toByteArray(Charsets.UTF_8))
        md.update(first)
        md.update(second)
        val hash = md.digest()
        return "gr-" + hash.take(12).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    fun encryptAesGcm(
        key: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray = ByteArray(0),
        counter: Long = 0L,
        ephemeralPubB64: String? = null
    ): EncryptedEnvelope {
        require(key.size == AES_KEY_BYTES) { "AES-256-GCM requires a 32-byte key." }
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv)
        )
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        return EncryptedEnvelope(
            v = 1,
            ivB64 = encodeB64(iv),
            ctB64 = encodeB64(ciphertext),
            counter = counter,
            ephemeralPubB64 = ephemeralPubB64
        )
    }

    fun decryptAesGcm(
        key: ByteArray,
        envelope: EncryptedEnvelope,
        aad: ByteArray = ByteArray(0)
    ): ByteArray {
        require(key.size == AES_KEY_BYTES) { "AES-256-GCM requires a 32-byte key." }
        val iv = decodeB64(envelope.ivB64)
        require(iv.size == GCM_IV_BYTES) { "Invalid GCM IV length." }
        val ct = decodeB64(envelope.ctB64)
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv)
        )
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(ct)
    }

    /**
     * Encrypts a message using a fresh ephemeral P-256 ECDH keypair mixed with the recipient's
     * static identity public key (providing sender-side forward secrecy even if static keys leak).
     */
    fun encryptWithEphemeralEcdh(
        recipientPublicKeyB64: String,
        roomId: String,
        plaintext: ByteArray,
        aad: ByteArray,
        counter: Long
    ): EncryptedEnvelope {
        val ephPair = generateEcKeyPair()
        val recipientPubBytes = decodeB64(recipientPublicKeyB64)
        val shared = computeEcdhSharedSecret(ephPair.private, recipientPubBytes)
        val salt = MessageDigest.getInstance("SHA-256")
            .digest(ephPair.public.encoded + recipientPubBytes + roomId.toByteArray(Charsets.UTF_8))
        val msgKey = deriveDomainKey(shared, roomId, "chat-ephemeral", salt)
        return try {
            encryptAesGcm(
                key = msgKey,
                plaintext = plaintext,
                aad = aad,
                counter = counter,
                ephemeralPubB64 = encodeB64(ephPair.public.encoded)
            )
        } finally {
            zeroize(shared, salt, msgKey)
        }
    }

    fun decryptWithEphemeralEcdh(
        localPrivateKey: PrivateKey,
        localPublicKeyBytes: ByteArray,
        roomId: String,
        envelope: EncryptedEnvelope,
        aad: ByteArray
    ): ByteArray {
        val ephPubB64 = requireNotNull(envelope.ephemeralPubB64) { "Missing ephemeral public key." }
        val ephPubBytes = decodeB64(ephPubB64)
        val shared = computeEcdhSharedSecret(localPrivateKey, ephPubBytes)
        val salt = MessageDigest.getInstance("SHA-256")
            .digest(ephPubBytes + localPublicKeyBytes + roomId.toByteArray(Charsets.UTF_8))
        val msgKey = deriveDomainKey(shared, roomId, "chat-ephemeral", salt)
        return try {
            decryptAesGcm(msgKey, envelope, aad)
        } finally {
            zeroize(shared, salt, msgKey)
        }
    }

    fun zeroize(vararg arrays: ByteArray?) {
        arrays.forEach { it?.fill(0) }
    }

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

    fun encodeB64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun decodeB64(value: String): ByteArray = Base64.getDecoder().decode(value.trim())

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(SecretKeySpec(key, HMAC_SHA256))
        return mac.doFinal(data)
    }

    private fun canonicalOrder(a: ByteArray, b: ByteArray): Pair<ByteArray, ByteArray> {
        val minLen = minOf(a.size, b.size)
        for (i in 0 until minLen) {
            val av = a[i].toInt() and 0xFF
            val bv = b[i].toInt() and 0xFF
            if (av != bv) {
                return if (av < bv) a to b else b to a
            }
        }
        return if (a.size <= b.size) a to b else b to a
    }
}
