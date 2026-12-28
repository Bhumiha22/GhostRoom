# GhostRoom

End-to-end encrypted Android messaging, voice, and video calling app (Compose Material 3, Android 10–17).

## Security Stack
- **Local-only storage:** SQLCipher 4 (`cipher_memory_security = ON`, `secure_delete = ON`, `temp_store = MEMORY`) + column-level **AES-256-GCM** envelope encryption.
- **Hardware keys:** AndroidKeyStore **StrongBox HSM** (with TEE fallback), `unlockedDeviceRequired = true`.
- **Chat E2EE:** Per-message ephemeral **P-256 ECDH → HKDF-SHA256 → AES-256-GCM** over negotiated WebRTC DTLS `DataChannel`, with AAD header binding and replay protection.
- **Audio & Video Call E2EE:** Native Stream WebRTC **`FrameCryptor` (`AES_GCM`, fail-closed)** + AEAD **DTLS-SRTP** + encrypted RTP header extensions + HD 720p30 video + echo-cancelled VoIP audio.
- **Signaling privacy:** Strict TLS `wss://` enforced (`usesCleartextTraffic="false"`), plus AES-256-GCM envelope encryption for SDP/ICE/Hangup frames.
- **Device protection:** `FLAG_SECURE`, BiometricPrompt + fallback PIN, brute-force backoff lockout, optional 10-attempt auto-wipe, configurable background auto-lock, and real **Decoy PIN wipe** (DB + WAL/SHM 2-pass overwrite + Keystore alias deletion).

## Connecting Two Phones (3 Steps)
1. **Deploy the blind signaling relay** (`signaling-server/`):
   - Fastest (free HTTPS/`wss://`): connect this repo on [Render](https://render.com) (uses `render.yaml` automatically), Railway, or Fly.io, OR run `docker build -t ghostroom-relay signaling-server && docker run -p 8080:8080 ghostroom-relay` behind TLS.
   - Note your `wss://<your-host>/ws` URL. (The relay only keeps 2 sockets per hashed room in memory and stores zero messages, logs, or keys.)
2. **Phone 1:**
   - Install the APK from [Releases](https://github.com/Bhumiha22/GhostRoom/releases).
   - Enter **Your Name**, set a Primary PIN (and optional Decoy PIN).
   - Tap the **Shield icon** on Chats → paste your `wss://<your-host>/ws` URL → **Save**. (Optionally add a `turns:`/`turn:` server to enable strict relay-only IP hiding.)
   - Tap **Pair Peer → Share Link** and send the `ghostroom://pair?data=...` link to Phone 2.
3. **Phone 2:**
   - Install the APK, enter **Your Name** and PIN, then tap or paste the `ghostroom://pair?data=...` link!
   - Phone 2 automatically adopts the server URL, computes the exact same deterministic shared room ID and 60-digit Safety Number, and opens the encrypted chat & HD audio/video call room.

*Note on real-world privacy:* Network IP addresses remain visible to your ISP and whichever signaling/TURN server connects both phones unless routed through a VPN/Tor or a configured TURN relay.
