package com.bhumiha22.ghostroom

import android.content.pm.ServiceInfo
import com.bhumiha22.ghostroom.data.crypto.GhostCipher
import com.bhumiha22.ghostroom.data.local.CrashReporter
import com.bhumiha22.ghostroom.data.network.AppUpdater
import com.bhumiha22.ghostroom.data.network.DataChannelPayload
import com.bhumiha22.ghostroom.data.network.PairingInvite
import com.bhumiha22.ghostroom.data.network.SignalJson
import com.bhumiha22.ghostroom.data.network.SignalMessage
import com.bhumiha22.ghostroom.data.network.SignalingClient
import com.bhumiha22.ghostroom.service.CallForegroundService
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalMessageTest {

    @Test
    fun signalMessage_roundTripsOfferAndIce() {
        val offer: SignalMessage = SignalMessage.Offer(
            roomId = "rm-1234",
            senderId = "gr-alice",
            sdp = "v=0...",
            video = true
        )
        val encoded = SignalJson.encodeToString(SignalMessage.serializer(), offer)
        val decoded = SignalJson.decodeFromString(SignalMessage.serializer(), encoded)
        assertEquals(offer, decoded)

        val ice: SignalMessage = SignalMessage.IceCandidate(
            roomId = "rm-1234",
            senderId = "gr-bob",
            sdpMid = "0",
            sdpMLineIndex = 0,
            candidate = "candidate:1 1 UDP 2122252543 203.0.113.1 50000 typ relay"
        )
        val iceEncoded = SignalJson.encodeToString(SignalMessage.serializer(), ice)
        val iceDecoded = SignalJson.decodeFromString(SignalMessage.serializer(), iceEncoded)
        assertEquals(ice, iceDecoded)
    }

    @Test
    fun compactV3InviteLink_compressesP256AndRoundTripsAcross20Keys() {
        repeat(20) { i ->
            val keyPair = GhostCipher.generateEcKeyPair()
            val x509 = keyPair.public.encoded
            val compressed = GhostCipher.compressEcPublicKey(x509)
            assertEquals(33, compressed.size)
            assertArrayEquals(x509, GhostCipher.decompressEcPublicKey(compressed))

            val peerId = GhostCipher.derivePeerIdFromPublicKey(x509)
            val invite = PairingInvite(
                version = 3,
                peerId = peerId,
                displayName = "User$i",
                publicKeyB64 = GhostCipher.encodeB64(x509),
                signalingUrl = if (i % 2 == 0) "" else "wss://ghostroom-relay.onrender.com/ws"
            )
            val link = invite.toShareLink()
            assertTrue(link.startsWith("ghostroom://p/"))
            if (i % 2 == 0) {
                assertTrue("Expected compact link < 90 chars, got ${link.length}: $link", link.length < 90)
            } else {
                assertTrue("Expected relay link < 140 chars, got ${link.length}: $link", link.length < 140)
            }

            val parsed = PairingInvite.fromRaw("Add me:\n$link\nnow!")
            assertTrue(parsed.isSuccess)
            assertEquals(peerId, parsed.getOrThrow().peerId)
            assertEquals(invite.displayName, parsed.getOrThrow().displayName)
            assertEquals(invite.publicKeyB64, parsed.getOrThrow().publicKeyB64)
            assertEquals(invite.signalingUrl, parsed.getOrThrow().signalingUrl)
        }
    }

    @Test
    fun appUpdater_comparesSemanticVersionsCorrectly() {
        assertTrue(AppUpdater.isNewerVersion("v1.3.1", "1.3.0"))
        assertTrue(AppUpdater.isNewerVersion("v2.0.0", "1.9.9"))
        assertFalse(AppUpdater.isNewerVersion("v1.3.0", "1.3.0"))
        assertFalse(AppUpdater.isNewerVersion("v1.2.9", "1.3.0"))
    }

    @Test
    fun dataChannelPayload_roundTrips() {
        val payload = DataChannelPayload(
            id = "m-1",
            senderId = "gr-abcd1234",
            text = "hello encrypted world",
            timestampMs = 1_700_000_000_000L,
            expiresAtMs = 1_700_000_030_000L
        )
        val raw = SignalJson.encodeToString(DataChannelPayload.serializer(), payload)
        assertEquals(payload, SignalJson.decodeFromString(DataChannelPayload.serializer(), raw))
    }

    @Test
    fun signalingClient_buildsHttpsHealthUrlAndRejectsPlaceholderOrCleartext() {
        assertEquals(
            "https://my-relay.onrender.com/health",
            SignalingClient.buildHealthCheckUrl("wss://my-relay.onrender.com/ws")
        )
        assertEquals(
            "https://relay.example.org:8443/health",
            SignalingClient.buildHealthCheckUrl("wss://relay.example.org:8443/ws?room=abc")
        )
        assertNull(SignalingClient.buildHealthCheckUrl("wss://signal.ghostroom.local/ws"))
        assertNull(SignalingClient.buildHealthCheckUrl("ws://insecure.example.org/ws"))
        assertFalse(SignalingClient.isLiveRelayUrl("wss://signal.ghostroom.local/ws"))
        assertTrue(SignalingClient.isLiveRelayUrl("wss://my-relay.onrender.com/ws"))
    }

    @Test
    fun crashReporter_redactsUrlsAndInvites() {
        val err = IllegalStateException("Failed wss://secret.relay.app/ws and ghostroom://p/abc123")
        val report = CrashReporter.formatReport(
            tag = "CallVM",
            throwable = err,
            versionName = "1.4.0",
            sdkInt = 35,
            nowMs = 1_700_000_000_000L
        )
        assertTrue(report.contains("v1.4.0 (API 35) [CallVM]"))
        assertTrue(report.contains("wss://<redacted>"))
        assertTrue(report.contains("ghostroom://<redacted>"))
        assertFalse(report.contains("secret.relay.app"))
        assertFalse(report.contains("abc123"))
    }

    @Test
    fun callForegroundService_resolvesOnlyGrantedMicAndCameraTypes() {
        assertEquals(0, CallForegroundService.resolveFgsType(hasMic = false, hasCamera = false, videoRequested = true))
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            CallForegroundService.resolveFgsType(hasMic = true, hasCamera = false, videoRequested = true)
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            CallForegroundService.resolveFgsType(hasMic = true, hasCamera = true, videoRequested = false)
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA,
            CallForegroundService.resolveFgsType(hasMic = true, hasCamera = true, videoRequested = true)
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA,
            CallForegroundService.resolveFgsType(hasMic = false, hasCamera = true, videoRequested = true)
        )
    }
}
