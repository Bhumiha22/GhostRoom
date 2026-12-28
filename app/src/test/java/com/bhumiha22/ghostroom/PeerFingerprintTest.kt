package com.bhumiha22.ghostroom

import com.bhumiha22.ghostroom.data.crypto.KeyVerificationStatus
import com.bhumiha22.ghostroom.data.crypto.PeerFingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerFingerprintTest {

    @Test
    fun computeSafetyNumber_isSymmetricAcrossPeers() {
        val alice = "alice-ec-public-key-bytes-001".toByteArray()
        val bob = "bob-ec-public-key-bytes-002".toByteArray()

        val ab = PeerFingerprint.computeSafetyNumber(alice, bob)
        val ba = PeerFingerprint.computeSafetyNumber(bob, alice)

        assertEquals(ab, ba)
        val groups = ab.split(" ")
        assertEquals(12, groups.size)
        assertTrue(groups.all { it.length == 5 && it.all(Char::isDigit) })
    }

    @Test
    fun evaluateKeyChange_detectsChangedKey() {
        val pinned = byteArrayOf(1, 2, 3, 4, 5)
        val rotated = byteArrayOf(1, 2, 3, 4, 9)

        assertEquals(
            KeyVerificationStatus.UNVERIFIED,
            PeerFingerprint.evaluateKeyChange(null, pinned, previouslyVerified = false)
        )
        assertEquals(
            KeyVerificationStatus.VERIFIED,
            PeerFingerprint.evaluateKeyChange(pinned, pinned.copyOf(), previouslyVerified = true)
        )
        assertEquals(
            KeyVerificationStatus.UNVERIFIED,
            PeerFingerprint.evaluateKeyChange(pinned, pinned.copyOf(), previouslyVerified = false)
        )
        assertEquals(
            KeyVerificationStatus.CHANGED,
            PeerFingerprint.evaluateKeyChange(pinned, rotated, previouslyVerified = true)
        )
        assertNotEquals(
            PeerFingerprint.computeShortFingerprint(pinned),
            PeerFingerprint.computeShortFingerprint(rotated)
        )
    }
}
