package com.bhumiha22.ghostroom

import com.bhumiha22.ghostroom.data.crypto.GhostCipher
import com.bhumiha22.ghostroom.data.network.DataChannelEncryptedFrame
import com.bhumiha22.ghostroom.data.network.SignalJson
import com.bhumiha22.ghostroom.data.network.SignalMessage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import javax.crypto.AEADBadTagException

class GhostCipherTest {

    @Test
    fun deriveDomainKey_separatesChatMediaAndSignaling() {
        val secret = ByteArray(32) { it.toByte() }
        val chatKey = GhostCipher.deriveDomainKey(secret, "rm-1", "chat")
        val mediaKey = GhostCipher.deriveDomainKey(secret, "rm-1", "media-frame")
        val signalKey = GhostCipher.deriveDomainKey(secret, "rm-1", "signaling")

        assertEquals(32, chatKey.size)
        assertEquals(32, mediaKey.size)
        assertEquals(32, signalKey.size)
        assertFalse(chatKey.contentEquals(mediaKey))
        assertFalse(chatKey.contentEquals(signalKey))
        assertFalse(mediaKey.contentEquals(signalKey))
    }

    @Test
    fun deriveOrderedPairSalt_isSymmetric() {
        val alice = GhostCipher.generateEcKeyPair().public.encoded
        val bob = GhostCipher.generateEcKeyPair().public.encoded

        assertArrayEquals(
            GhostCipher.deriveOrderedPairSalt(alice, bob, "rm-sync"),
            GhostCipher.deriveOrderedPairSalt(bob, alice, "rm-sync")
        )
        assertEquals(
            GhostCipher.deriveDeterministicRoomId(alice, bob),
            GhostCipher.deriveDeterministicRoomId(bob, alice)
        )
    }

    @Test(expected = AEADBadTagException::class)
    fun decryptAesGcm_rejectsModifiedAad() {
        val key = GhostCipher.randomBytes(32)
        val env = GhostCipher.encryptAesGcm(
            key = key,
            plaintext = "secret payload".toByteArray(Charsets.UTF_8),
            aad = "room-1|alice|msg-1".toByteArray(Charsets.UTF_8)
        )
        GhostCipher.decryptAesGcm(
            key = key,
            envelope = env,
            aad = "room-1|mallory|msg-1".toByteArray(Charsets.UTF_8)
        )
    }

    @Test
    fun ephemeralEcdh_roundTripsAndBindsFrameHeader() {
        val recipient = GhostCipher.generateEcKeyPair()
        val recipientPubB64 = GhostCipher.encodeB64(recipient.public.encoded)
        val plaintext = "top secret message".toByteArray(Charsets.UTF_8)
        val aad = "rm-e2ee|gr-alice|m-1|1700000000000|1700000060000|1".toByteArray(Charsets.UTF_8)

        val env = GhostCipher.encryptWithEphemeralEcdh(
            recipientPublicKeyB64 = recipientPubB64,
            roomId = "rm-e2ee",
            plaintext = plaintext,
            aad = aad,
            counter = 1L
        )

        val frame = DataChannelEncryptedFrame(
            id = "m-1",
            roomId = "rm-e2ee",
            senderId = "gr-alice",
            timestampMs = 1700000000000L,
            expiresAtMs = 1700000060000L,
            counter = 1L,
            envelope = env
        )
        val wire = SignalJson.encodeToString(DataChannelEncryptedFrame.serializer(), frame)
        val parsed = SignalJson.decodeFromString(DataChannelEncryptedFrame.serializer(), wire)

        val decrypted = GhostCipher.decryptWithEphemeralEcdh(
            localPrivateKey = recipient.private,
            localPublicKeyBytes = recipient.public.encoded,
            roomId = parsed.roomId,
            envelope = parsed.envelope,
            aad = parsed.buildAad()
        )
        assertArrayEquals(plaintext, decrypted)
    }

    @Test
    fun encryptedSignalMessage_roundTripsOverJson() {
        val key = GhostCipher.randomBytes(32)
        val inner: SignalMessage = SignalMessage.Offer(
            roomId = "rm-42",
            senderId = "gr-alice",
            sdp = "v=0...",
            video = true
        )
        val aad = "rm-42|gr-alice".toByteArray(Charsets.UTF_8)
        val innerBytes = SignalJson.encodeToString(SignalMessage.serializer(), inner)
            .toByteArray(Charsets.UTF_8)
        val env = GhostCipher.encryptAesGcm(key, innerBytes, aad)
        val outer: SignalMessage = SignalMessage.Encrypted("rm-42", "gr-alice", env)

        val encoded = SignalJson.encodeToString(SignalMessage.serializer(), outer)
        val decoded = SignalJson.decodeFromString(SignalMessage.serializer(), encoded)
            as SignalMessage.Encrypted
        val unwrapped = GhostCipher.decryptAesGcm(key, decoded.envelope, aad)
        assertEquals(
            inner,
            SignalJson.decodeFromString(SignalMessage.serializer(), String(unwrapped, Charsets.UTF_8))
        )
    }
}
