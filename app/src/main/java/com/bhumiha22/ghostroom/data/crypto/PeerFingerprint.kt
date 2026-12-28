package com.bhumiha22.ghostroom.data.crypto

import android.util.Base64
import java.security.MessageDigest
import kotlin.math.abs

enum class KeyVerificationStatus {
    UNVERIFIED,
    VERIFIED,
    CHANGED
}

/**
 * Deterministic safety-number calculation and constant-time key-change evaluation.
 */
object PeerFingerprint {

    private const val HASH_ITERATIONS = 5200
    private const val SAFETY_NUMBER_GROUPS = 12
    private const val DIGITS_PER_GROUP = 5

    /**
     * Computes a symmetric 60-digit safety number (12 groups of 5 digits) from both peers'
     * encoded public keys so both devices derive the exact same code.
     */
    fun computeSafetyNumber(
        localPublicKey: ByteArray,
        remotePublicKey: ByteArray
    ): String {
        val (first, second) = canonicalOrder(localPublicKey, remotePublicKey)
        val firstChunk = iteratedFingerprintDigits(first)
        val secondChunk = iteratedFingerprintDigits(second)
        val combined = firstChunk + secondChunk
        return combined.chunked(DIGITS_PER_GROUP).joinToString(" ")
    }

    /**
     * Computes a symmetric 60-digit safety number from Base64-encoded public keys.
     */
    fun computeSafetyNumber(
        localPublicKeyB64: String,
        remotePublicKeyB64: String
    ): String {
        val localBytes = decodeKeySafe(localPublicKeyB64)
        val remoteBytes = decodeKeySafe(remotePublicKeyB64)
        return computeSafetyNumber(localBytes, remoteBytes)
    }

    /**
     * Short uppercase hex fingerprint for compact identity badges.
     */
    fun computeShortFingerprint(publicKey: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKey)
        return digest.take(8).joinToString(":") { byte ->
            "%02X".format(byte.toInt() and 0xFF)
        }
    }

    /**
     * Evaluates whether a received peer public key matches the pinned key using constant-time
     * comparison (`MessageDigest.isEqual`).
     */
    fun evaluateKeyChange(
        expectedPublicKey: ByteArray?,
        receivedPublicKey: ByteArray,
        previouslyVerified: Boolean
    ): KeyVerificationStatus {
        if (expectedPublicKey == null || expectedPublicKey.isEmpty()) {
            return KeyVerificationStatus.UNVERIFIED
        }
        val matches = MessageDigest.isEqual(expectedPublicKey, receivedPublicKey)
        return when {
            !matches -> KeyVerificationStatus.CHANGED
            previouslyVerified -> KeyVerificationStatus.VERIFIED
            else -> KeyVerificationStatus.UNVERIFIED
        }
    }

    /**
     * Base64 convenience overload for evaluating persisted peer keys against scanned invites.
     */
    fun evaluateKeyChange(
        expectedPublicKeyB64: String?,
        receivedPublicKeyB64: String,
        previouslyVerified: Boolean
    ): KeyVerificationStatus {
        if (expectedPublicKeyB64.isNullOrBlank()) {
            return KeyVerificationStatus.UNVERIFIED
        }
        return evaluateKeyChange(
            expectedPublicKey = decodeKeySafe(expectedPublicKeyB64),
            receivedPublicKey = decodeKeySafe(receivedPublicKeyB64),
            previouslyVerified = previouslyVerified
        )
    }

    internal fun decodeKeySafe(base64: String): ByteArray {
        return try {
            java.util.Base64.getDecoder().decode(base64.trim())
        } catch (_: IllegalArgumentException) {
            try {
                Base64.decode(base64.trim(), Base64.DEFAULT)
            } catch (_: Throwable) {
                base64.trim().toByteArray(Charsets.UTF_8)
            }
        }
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

    private fun iteratedFingerprintDigits(publicKey: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        var state = md.digest(publicKey)
        repeat(HASH_ITERATIONS - 1) {
            md.reset()
            md.update(state)
            state = md.digest(publicKey)
        }
        val sb = StringBuilder((SAFETY_NUMBER_GROUPS / 2) * DIGITS_PER_GROUP)
        for (i in 0 until (SAFETY_NUMBER_GROUPS / 2)) {
            val offset = (i * 5) % (state.size - 4)
            var value = 0L
            for (j in 0 until 5) {
                val byteIndex = (offset + j) % state.size
                value = (value shl 8) or (state[byteIndex].toLong() and 0xFFL)
            }
            val group = abs(value % 100_000L)
            sb.append(group.toString().padStart(DIGITS_PER_GROUP, '0'))
        }
        return sb.toString()
    }
}
