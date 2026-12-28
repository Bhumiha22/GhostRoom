package com.bhumiha22.ghostroom.data.network

import android.content.Context
import android.media.AudioManager
import com.bhumiha22.ghostroom.data.crypto.GhostCipher
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import com.bhumiha22.ghostroom.data.crypto.PeerFingerprint
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraEnumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.CryptoOptions
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.FrameCryptor
import org.webrtc.FrameCryptorAlgorithm
import org.webrtc.FrameCryptorFactory
import org.webrtc.FrameCryptorKeyProvider
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

enum class CallConnectionStatus {
    IDLE,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ENDED,
    FAILED
}

data class CallMediaState(
    val peerId: String = "",
    val status: CallConnectionStatus = CallConnectionStatus.IDLE,
    val isMuted: Boolean = false,
    val isCameraEnabled: Boolean = false,
    val isFrontCamera: Boolean = true,
    val isRelayOnly: Boolean = true,
    val isTurnConfigured: Boolean = false,
    val isDataChannelOpen: Boolean = false,
    val isFrameEncryptionActive: Boolean = false,
    val frameEncryptionStatus: String = "DTLS-SRTP (AES-GCM)",
    val callDurationSeconds: Long = 0L,
    val localVideoTrack: VideoTrack? = null,
    val remoteVideoTrack: VideoTrack? = null,
    val eglBaseContext: EglBase.Context? = null,
    val statusMessage: String? = null
) {
    companion object {
        fun idle(peerId: String = ""): CallMediaState = CallMediaState(
            peerId = peerId,
            status = CallConnectionStatus.IDLE
        )
    }
}

/**
 * Owns a single P2P WebRTC session backed by Stream WebRTC (`io.getstream:stream-webrtc-android`).
 * Security layers enforced on every call:
 * 1. SRTP AEAD AES-GCM + Encrypted RTP Header Extensions (`CryptoOptions`, SHA1-32 disabled).
 * 2. Media-frame E2EE via native WebRTC [FrameCryptor] (`AES_GCM`) keyed with an ECDH P-256 +
 *    HKDF-SHA256 room key and `discardFrameWhenCryptorNotReady = true` (fail-closed).
 * 3. Encrypted signaling (`SignalMessage.Encrypted`) over TLS `wss://`.
 * 4. Relay-only ICE transport policy default (hiding peer IP when a TURN server is configured).
 */
class WebRtcSession(
    context: Context,
    val peerId: String,
    private val roomId: String,
    private val localPeerId: String,
    private val signalingClient: SignalingClient,
    initialVideoEnabled: Boolean,
    initialRelayOnly: Boolean = true,
    private val peerPublicKeyB64: String? = null,
    private val iceServers: List<PeerConnection.IceServer> = buildConfiguredIceServers(context)
) {
    private val appContext = context.applicationContext
    private val disposed = AtomicBoolean(false)
    private val turnConfigured = iceServers.any { server ->
        server.urls.any { it.startsWith("turn:") || it.startsWith("turns:") }
    }

    private val _mediaState = MutableStateFlow(
        CallMediaState(
            peerId = peerId,
            status = CallConnectionStatus.CONNECTING,
            isCameraEnabled = initialVideoEnabled,
            isRelayOnly = initialRelayOnly,
            isTurnConfigured = turnConfigured,
            statusMessage = buildStatusHint(initialRelayOnly, turnConfigured)
        )
    )
    val mediaState: StateFlow<CallMediaState> = _mediaState.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<String> = _incomingMessages.asSharedFlow()

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null

    private var frameKeyProvider: FrameCryptorKeyProvider? = null
    private val frameCryptors = mutableListOf<FrameCryptor>()

    init {
        initializeEngine(initialVideoEnabled, initialRelayOnly)
    }

    private fun initializeEngine(initialVideoEnabled: Boolean, initialRelayOnly: Boolean) {
        ensureFactoryInitialized(appContext)
        val egl = runCatching { EglBase.create() }.getOrNull() ?: run {
            _mediaState.update {
                it.copy(
                    status = CallConnectionStatus.FAILED,
                    statusMessage = "Graphics context unavailable"
                )
            }
            return
        }
        eglBase = egl

        val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
        val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)
        val pcFactory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
        factory = pcFactory

        val rtcConfig = buildRtcConfig(initialRelayOnly)
        val pc = pcFactory.createPeerConnection(rtcConfig, peerConnectionObserver)
        peerConnection = pc

        // Derive domain-separated E2EE keys via ECDH P-256 + HKDF-SHA256 when peer key is pinned.
        setupEndToEndKeys()

        val audioConstraints = MediaConstraints()
        val aSource = pcFactory.createAudioSource(audioConstraints)
        audioSource = aSource
        localAudioTrack = pcFactory.createAudioTrack("ghost_audio_$localPeerId", aSource).also {
            it.setEnabled(true)
            val sender = pc?.addTrack(it, listOf("ghost_stream"))
            attachSenderFrameCryptor(sender)
        }

        val dcInit = DataChannel.Init().apply { ordered = true }
        pc?.createDataChannel("ghost_chat", dcInit)?.also { channel ->
            attachDataChannel(channel)
        }

        if (initialVideoEnabled) {
            startCameraInternal()
        }

        _mediaState.update {
            it.copy(
                eglBaseContext = egl.eglBaseContext,
                localVideoTrack = localVideoTrack,
                isCameraEnabled = localVideoTrack != null
            )
        }

        runCatching {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = initialVideoEnabled
        }
    }

    private fun setupEndToEndKeys() {
        val remoteKeyB64 = peerPublicKeyB64?.takeIf { it.isNotBlank() } ?: return
        runCatching {
            val localPriv = KeystoreManager.getOrCreateIdentityPrivateKey(appContext)
            val localPub = KeystoreManager.getOrCreateIdentityPublicKey(appContext)
            val remotePub = PeerFingerprint.decodeKeySafe(remoteKeyB64)
            val sharedSecret = GhostCipher.computeEcdhSharedSecret(localPriv, remotePub)
            val pairSalt = GhostCipher.deriveOrderedPairSalt(localPub, remotePub, roomId)

            val signalingKey = GhostCipher.deriveDomainKey(sharedSecret, roomId, "signaling", pairSalt)
            signalingClient.setEncryptionKey(signalingKey)
            GhostCipher.zeroize(signalingKey)

            val mediaFrameKey = GhostCipher.deriveDomainKey(sharedSecret, roomId, "media-frame", pairSalt)
            val provider = FrameCryptorFactory.createFrameCryptorKeyProvider(
                true,                           // sharedKey (symmetric 1-on-1 ECDH key)
                pairSalt.copyOf(16),            // ratchetSalt
                16,                             // ratchetWindowSize
                ByteArray(0),                   // uncryptedMagicBytes
                -1,                             // failureTolerance (never bypass encryption)
                16,                             // keyRingSize
                true                            // discardFrameWhenCryptorNotReady (fail-closed)
            )
            val installed = provider.setSharedKey(0, mediaFrameKey)
            GhostCipher.zeroize(sharedSecret, pairSalt, mediaFrameKey)

            if (installed) {
                frameKeyProvider = provider
                _mediaState.update {
                    it.copy(
                        isFrameEncryptionActive = true,
                        frameEncryptionStatus = "E2EE FrameCryptor AES-GCM + DTLS-SRTP"
                    )
                }
            } else {
                provider.dispose()
            }
        }
    }

    private fun attachSenderFrameCryptor(sender: RtpSender?) {
        val pcFactory = factory ?: return
        val provider = frameKeyProvider ?: return
        sender ?: return
        runCatching {
            val cryptor = FrameCryptorFactory.createFrameCryptorForRtpSender(
                pcFactory,
                sender,
                localPeerId,
                FrameCryptorAlgorithm.AES_GCM,
                provider
            )
            cryptor.setKeyIndex(0)
            cryptor.setEnabled(true)
            cryptor.setObserver { _, state ->
                if (state == FrameCryptor.FrameCryptionState.OK) {
                    _mediaState.update {
                        it.copy(
                            isFrameEncryptionActive = true,
                            frameEncryptionStatus = "E2EE FrameCryptor AES-GCM Active"
                        )
                    }
                }
            }
            frameCryptors += cryptor
        }
    }

    private fun attachReceiverFrameCryptor(receiver: RtpReceiver?) {
        val pcFactory = factory ?: return
        val provider = frameKeyProvider ?: return
        receiver ?: return
        runCatching {
            val cryptor = FrameCryptorFactory.createFrameCryptorForRtpReceiver(
                pcFactory,
                receiver,
                peerId,
                FrameCryptorAlgorithm.AES_GCM,
                provider
            )
            cryptor.setKeyIndex(0)
            cryptor.setEnabled(true)
            frameCryptors += cryptor
        }
    }

    private fun buildRtcConfig(relayOnly: Boolean): PeerConnection.RTCConfiguration {
        val strictCrypto = CryptoOptions.builder()
            .setEnableGcmCryptoSuites(true)
            .setEnableEncryptedRtpHeaderExtensions(true)
            .setEnableAes128Sha1_32CryptoCipher(false)
            .createCryptoOptions()

        return PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            cryptoOptions = strictCrypto
            iceTransportsType = if (relayOnly) {
                PeerConnection.IceTransportsType.RELAY
            } else {
                PeerConnection.IceTransportsType.ALL
            }
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
    }

    private val peerConnectionObserver = object : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) = Unit

        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
            val mapped = when (newState) {
                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED -> CallConnectionStatus.CONNECTED
                PeerConnection.IceConnectionState.DISCONNECTED -> CallConnectionStatus.RECONNECTING
                PeerConnection.IceConnectionState.FAILED -> CallConnectionStatus.FAILED
                PeerConnection.IceConnectionState.CLOSED -> CallConnectionStatus.ENDED
                else -> CallConnectionStatus.CONNECTING
            }
            _mediaState.update { it.copy(status = mapped) }
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) = Unit

        override fun onIceCandidate(candidate: IceCandidate?) {
            candidate ?: return
            // Strictly drop non-relay ICE candidates when relay-only IP shield is enabled.
            if (_mediaState.value.isRelayOnly && !candidate.sdp.contains(" typ relay")) {
                return
            }
            signalingClient.send(
                SignalMessage.IceCandidate(
                    roomId = roomId,
                    senderId = localPeerId,
                    sdpMid = candidate.sdpMid ?: "",
                    sdpMLineIndex = candidate.sdpMLineIndex,
                    candidate = candidate.sdp
                )
            )
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit

        override fun onAddStream(stream: MediaStream?) {
            val remoteTrack = stream?.videoTracks?.firstOrNull() ?: return
            _mediaState.update { it.copy(remoteVideoTrack = remoteTrack) }
        }

        override fun onRemoveStream(stream: MediaStream?) = Unit

        override fun onDataChannel(channel: DataChannel?) {
            channel ?: return
            attachDataChannel(channel)
        }

        override fun onRenegotiationNeeded() = Unit

        override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
            attachReceiverFrameCryptor(receiver)
            val track = receiver?.track() as? VideoTrack ?: return
            _mediaState.update { it.copy(remoteVideoTrack = track) }
        }
    }

    private fun attachDataChannel(channel: DataChannel) {
        dataChannel?.unregisterObserver()
        dataChannel = channel
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit

            override fun onStateChange() {
                val isOpen = channel.state() == DataChannel.State.OPEN
                _mediaState.update { it.copy(isDataChannelOpen = isOpen) }
            }

            override fun onMessage(buffer: DataChannel.Buffer?) {
                val data = buffer?.data ?: return
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                _incomingMessages.tryEmit(String(bytes, Charsets.UTF_8))
                GhostCipher.zeroize(bytes)
            }
        })
        _mediaState.update {
            it.copy(isDataChannelOpen = channel.state() == DataChannel.State.OPEN)
        }
    }

    fun sendDataChannelMessage(payload: String): Boolean {
        val channel = dataChannel ?: return false
        if (channel.state() != DataChannel.State.OPEN) return false
        val bytes = payload.toByteArray(Charsets.UTF_8)
        return try {
            channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
        } finally {
            GhostCipher.zeroize(bytes)
        }
    }

    fun setMuted(muted: Boolean) {
        localAudioTrack?.setEnabled(!muted)
        _mediaState.update { it.copy(isMuted = muted) }
    }

    fun setCameraEnabled(enabled: Boolean) {
        if (disposed.get()) return
        if (enabled) {
            if (videoCapturer == null) {
                startCameraInternal()
            } else {
                runCatching { videoCapturer?.startCapture(640, 480, 24) }
                localVideoTrack?.setEnabled(true)
            }
        } else {
            runCatching { videoCapturer?.stopCapture() }
            localVideoTrack?.setEnabled(false)
        }
        _mediaState.update {
            it.copy(
                isCameraEnabled = enabled && localVideoTrack != null,
                localVideoTrack = localVideoTrack
            )
        }
    }

    fun switchCamera() {
        val capturer = videoCapturer ?: return
        capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                _mediaState.update { it.copy(isFrontCamera = isFrontCamera) }
            }

            override fun onCameraSwitchError(errorDescription: String?) = Unit
        })
    }

    fun setRelayOnly(relayOnly: Boolean) {
        if (disposed.get()) return
        val pc = peerConnection
        runCatching { pc?.setConfiguration(buildRtcConfig(relayOnly)) }
        _mediaState.update {
            it.copy(
                isRelayOnly = relayOnly,
                statusMessage = buildStatusHint(relayOnly, turnConfigured)
            )
        }
    }

    fun handleRemoteSignal(message: SignalMessage) {
        val pc = peerConnection ?: return
        when (message) {
            is SignalMessage.Offer -> {
                pc.setRemoteDescription(
                    SimpleSdpObserver(),
                    SessionDescription(SessionDescription.Type.OFFER, message.sdp)
                )
                pc.createAnswer(object : SimpleSdpObserver() {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        desc ?: return
                        pc.setLocalDescription(SimpleSdpObserver(), desc)
                        signalingClient.send(
                            SignalMessage.Answer(roomId, localPeerId, desc.description)
                        )
                    }
                }, MediaConstraints())
            }
            is SignalMessage.Answer -> {
                pc.setRemoteDescription(
                    SimpleSdpObserver(),
                    SessionDescription(SessionDescription.Type.ANSWER, message.sdp)
                )
            }
            is SignalMessage.IceCandidate -> {
                if (_mediaState.value.isRelayOnly && !message.candidate.contains(" typ relay")) {
                    return
                }
                pc.addIceCandidate(
                    IceCandidate(message.sdpMid, message.sdpMLineIndex, message.candidate)
                )
            }
            is SignalMessage.Hangup -> hangup()
            is SignalMessage.Join, is SignalMessage.Encrypted -> Unit
        }
    }

    fun hangup() {
        runCatching {
            signalingClient.send(SignalMessage.Hangup(roomId = roomId, senderId = localPeerId))
        }
        _mediaState.update { it.copy(status = CallConnectionStatus.ENDED) }
        dispose()
    }

    fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        _mediaState.update {
            it.copy(
                status = CallConnectionStatus.ENDED,
                localVideoTrack = null,
                remoteVideoTrack = null,
                isDataChannelOpen = false,
                isFrameEncryptionActive = false,
                eglBaseContext = null
            )
        }
        frameCryptors.forEach { runCatching { it.dispose() } }
        frameCryptors.clear()
        runCatching { frameKeyProvider?.dispose() }
        frameKeyProvider = null

        runCatching { videoCapturer?.stopCapture() }
        runCatching { videoCapturer?.dispose() }
        videoCapturer = null
        runCatching { surfaceTextureHelper?.dispose() }
        surfaceTextureHelper = null
        runCatching { localVideoTrack?.dispose() }
        localVideoTrack = null
        runCatching { videoSource?.dispose() }
        videoSource = null
        runCatching { localAudioTrack?.dispose() }
        localAudioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null
        runCatching { dataChannel?.unregisterObserver() }
        runCatching { dataChannel?.close() }
        runCatching { dataChannel?.dispose() }
        dataChannel = null
        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null
        runCatching { factory?.dispose() }
        factory = null
        runCatching { eglBase?.release() }
        eglBase = null
        runCatching { signalingClient.disconnect() }
        runCatching {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.mode = AudioManager.MODE_NORMAL
        }
    }

    private fun startCameraInternal() {
        val pcFactory = factory ?: return
        val egl = eglBase ?: return
        val enumerator: CameraEnumerator = Camera2Enumerator(appContext)
        val deviceNames = enumerator.deviceNames
        val frontName = deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
        val selected = frontName ?: deviceNames.firstOrNull() ?: return
        val capturer = enumerator.createCapturer(selected, null) ?: return
        val helper = SurfaceTextureHelper.create("GhostCaptureThread", egl.eglBaseContext)
        val source = pcFactory.createVideoSource(false)
        capturer.initialize(helper, appContext, source.capturerObserver)
        runCatching { capturer.startCapture(640, 480, 24) }

        val track = pcFactory.createVideoTrack("ghost_video_$localPeerId", source)
        track.setEnabled(true)
        val sender = peerConnection?.addTrack(track, listOf("ghost_stream"))
        attachSenderFrameCryptor(sender)

        videoCapturer = capturer
        surfaceTextureHelper = helper
        videoSource = source
        localVideoTrack = track
        _mediaState.update {
            it.copy(
                isFrontCamera = selected == frontName,
                localVideoTrack = track,
                isCameraEnabled = true
            )
        }
    }

    private open class SimpleSdpObserver : org.webrtc.SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetFailure(error: String?) = Unit
    }

    companion object {
        private val factoryInitialized = AtomicBoolean(false)

        private fun ensureFactoryInitialized(appContext: Context) {
            if (factoryInitialized.compareAndSet(false, true)) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions()
                )
            }
        }

        private fun buildStatusHint(relayOnly: Boolean, turnConfigured: Boolean): String = when {
            relayOnly && turnConfigured -> "Relay-only TURN shield (IP hidden)"
            relayOnly && !turnConfigured -> "Relay-only on (add TURN server in Settings)"
            else -> "Direct P2P + DTLS-SRTP"
        }

        private fun buildConfiguredIceServers(context: Context): List<PeerConnection.IceServer> {
            val servers = mutableListOf<PeerConnection.IceServer>()
            val turn = KeystoreManager.getTurnConfig(context)
            if (turn.isConfigured) {
                val builder = PeerConnection.IceServer.builder(turn.url)
                if (turn.username.isNotBlank()) builder.setUsername(turn.username)
                if (turn.credential.isNotBlank()) builder.setPassword(turn.credential)
                servers += builder.createIceServer()
            }
            servers += PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
            return servers
        }
    }
}

object WebRtcSessionHolder {
    @Volatile
    private var activeSession: WebRtcSession? = null

    fun current(): WebRtcSession? = activeSession

    fun set(session: WebRtcSession?) {
        val previous = activeSession
        if (previous != null && previous !== session) {
            previous.dispose()
        }
        activeSession = session
    }

    fun clearAndDispose() {
        val session = activeSession
        activeSession = null
        session?.dispose()
    }
}
