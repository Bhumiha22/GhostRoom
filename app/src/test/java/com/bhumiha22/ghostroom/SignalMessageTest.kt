package com.bhumiha22.ghostroom

import com.bhumiha22.ghostroom.data.network.DataChannelPayload
import com.bhumiha22.ghostroom.data.network.PairingInvite
import com.bhumiha22.ghostroom.data.network.SignalJson
import com.bhumiha22.ghostroom.data.network.SignalMessage
import org.junit.Assert.assertEquals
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
    fun pairingInvite_andDataChannelPayload_roundTrip() {
        val invite = PairingInvite(
            peerId = "gr-abcd1234",
            displayName = "Alice",
            publicKeyB64 = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEtest",
            roomId = "rm-9999",
            signalingUrl = "wss://signal.example.com/ws"
        )
        val parsed = PairingInvite.fromRaw(invite.toJsonString())
        assertTrue(parsed.isSuccess)
        assertEquals(invite, parsed.getOrThrow())

        val sharedMessage = "Add me on GhostRoom:\n${invite.toShareLink()}\nSee you!"
        val parsedLink = PairingInvite.fromRaw(sharedMessage)
        assertTrue(parsedLink.isSuccess)
        assertEquals(invite, parsedLink.getOrThrow())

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
}
