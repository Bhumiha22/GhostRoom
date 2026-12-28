package com.bhumiha22.ghostroom.data.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.core.content.ContextCompat
import com.bhumiha22.ghostroom.data.crypto.GhostCipher
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import com.bhumiha22.ghostroom.data.crypto.PeerFingerprint
import com.bhumiha22.ghostroom.data.local.CrashReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

enum class CallConnectionStatus {
    IDLE,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ENDED,
    FAILED
}

data class IncomingCallOffer(
    val peerId: String,
    val video: Boolean,
    val sdp: String
)

data class CallMediaState(
    val peerId: String = "",
    val status: CallConnectionStatus = CallConnectionStatus.IDLE,
    val isDataOnly: Boolean = false,
    val isMuted: Boolean = false,
    val isSpeakerOn: Boolean = false,
    val isCameraEnabled: Boolean = false,
    val isFrontCamera: Boolean = true,
    val isRelayOnly: Boolean = false,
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
 * Full-duplex P2P WebRTC session backed by Stream WebRTC (`io.getstream:stream-webrtc-android`).
 *
 * Supports both:
 * - `dataOnly = true`: lightweight zero-camera/mic E2EE DataChannel session for instant texting.
 * - `dataOnly = false`: HD 720p30 video + echo-cancelled VoIP audio + DataChannel call session.
 *
 * Key correctness & security invariants:
 * - Single negotiated bidirectional DataChannel (`id = 0, negotiated = true`) shared by both peers.
 * - Deterministic offerer election (`localPeerId > peerId`) on `SignalMessage.Join` + glare rollback.
 * - Queues remote ICE candidates until `setRemoteDescription` finishes so early candidates are kept.
 * - Defaults `relayOnly = true` when a TURN server is configured, or `false` (STUN + P2P) otherwise
 *   so two phones can connect immediately out of the box without dropping all ICE candidates.
 * - Applies native WebRTC `FrameCryptor` (`AES_GCM`, fail-closed) + AEAD DTLS-SRTP + encrypted RTP
 *   headers + encrypted signaling envelopes derived via P-256 ECDH + HKDF-SHA256.
 */
class WebRtcSession(
    context: Context,
    val peerId: String,
    val roomId: String,
    private val localPeerId: String,
    private val signalingClient: SignalingClient,
    initialVideoEnabled: Boolean,
    val dataOnly: Boolean = false,
    initialRelayOnly: Boolean? = null,
    private val peerPublicKeyB64: String? = null,
    private val iceServers: List<PeerConnection.IceServer> = buildConfiguredIceServers(context)
) {
    private val appContext = context.applicationContext
    private val disposed = AtomicBoolean(false)
    private val isOfferer = localPeerId > peerId
    private val offerInFlight = AtomicBoolean(false)
    private val answeredJoinEcho = AtomicBoolean(false)
    private val remoteDescriptionSet = AtomicBoolean(false)
    private val pendingRemoteCandidates = CopyOnWriteArrayList<IceCandidate>()

    private val turnConfigured = iceServers.any { server ->
        server.urls.any { it.startsWith("turn:") || it.startsWith("turns:") }
    }
    private val effectiveInitialRelayOnly = initialRelayOnly ?: turnConfigured

    private val _mediaState = MutableStateFlow(
        CallMediaState(
            peerId = peerId,
            status = CallConnectionStatus.CONNECTING,
            isDataOnly = dataOnly,
            isSpeakerOn = !dataOnly && initialVideoEnabled,
            isCameraEnabled = !dataOnly && initialVideoEnabled,
            isRelayOnly = effectiveInitialRelayOnly,
            isTurnConfigured = turnConfigured,
            statusMessage = buildStatusHint(effectiveInitialRelayOnly, turnConfigured, dataOnly)
        )
    )
    val mediaState: StateFlow<CallMediaState> = _mediaState.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<String> = _incomingMessages.asSharedFlow()

    private val _incomingCall = MutableStateFlow<IncomingCallOffer?>(null)
    val incomingCall: StateFlow<IncomingCallOffer?> = _incomingCall.asStateFlow()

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
    private var audioFocusRequest: AudioFocusRequest? = null
    private var selectedCaptureWidth: Int = 1280
    private var selectedCaptureHeight: Int = 720
    private var selectedCaptureFps: Int = 30

    private var frameKeyProvider: FrameCryptorKeyProvider? = null
    private val frameCryptors = CopyOnWriteArrayList<FrameCryptor>()

    init {
        try {
            initializeEngine(
                initialVideoEnabled = !dataOnly && initialVideoEnabled,
                initialRelayOnly = effectiveInitialRelayOnly
            )
        } catch (err: Throwable) {
            CrashReporter.recordHandledError(appContext, "WebRtcSession.init", err)
            _mediaState.update {
                it.copy(
                    status = CallConnectionStatus.FAILED,
                    statusMessage = "Call engine error: ${err.message ?: err.javaClass.simpleName}"
                )
            }
        }
    }

    private fun initializeEngine(initialVideoEnabled: Boolean, initialRelayOnly: Boolean) {
        ensureFactoryInitialized(appContext)

        val factoryBuilder = PeerConnectionFactory.builder()
        if (!dataOnly) {
            val egl = runCatching { EglBase.create() }.onFailure { err ->
                CrashReporter.recordHandledError(appContext, "WebRtcSession.egl", err)
            }.getOrNull()
            if (egl != null) {
                eglBase = egl
                runCatching {
                    val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
                    val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)
                    factoryBuilder
                        .setVideoEncoderFactory(encoderFactory)
                        .setVideoDecoderFactory(decoderFactory)
                }.onFailure { err ->
                    CrashReporter.recordHandledError(appContext, "WebRtcSession.videoCodec", err)
                }
            }
        }
        val pcFactory = factoryBuilder.createPeerConnectionFactory()
        factory = pcFactory

        val rtcConfig = buildRtcConfig(initialRelayOnly)
        val pc = pcFactory.createPeerConnection(rtcConfig, peerConnectionObserver)
            ?: error("Unable to create WebRTC PeerConnection.")
        peerConnection = pc

        setupEndToEndKeys()

        // Single negotiated bidirectional DataChannel shared by both peers.
        runCatching {
            val dcInit = DataChannel.Init().apply {
                ordered = true
                negotiated = true
                id = 0
            }
            pc.createDataChannel("ghost_chat", dcInit)?.also { channel ->
                attachDataChannel(channel)
            }
        }.onFailure { err ->
            CrashReporter.recordHandledError(appContext, "WebRtcSession.dataChannel", err)
        }

        if (!dataOnly) {
            val hasMic = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMic) {
                runCatching {
                    val audioConstraints = MediaConstraints().apply {
                        mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                        mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                        mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                        mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
                    }
                    val aSource = pcFactory.createAudioSource(audioConstraints)
                    audioSource = aSource
                    localAudioTrack = pcFactory.createAudioTrack("ghost_audio_$localPeerId", aSource).also {
                        it.setEnabled(true)
                        val sender = pc.addTrack(it, listOf("ghost_stream"))
                        attachSenderFrameCryptor(sender)
                    }
                }.onFailure { err ->
                    CrashReporter.recordHandledError(appContext, "WebRtcSession.audioTrack", err)
                }
            } else {
                _mediaState.update {
                    it.copy(statusMessage = "Microphone permission denied — listen-only mode")
                }
            }

            if (initialVideoEnabled) {
                runCatching {
                    startCameraInternal()
                }.onFailure { err ->
                    CrashReporter.recordHandledError(appContext, "WebRtcSession.cameraInit", err)
                    _mediaState.update {
                        it.copy(statusMessage = "Camera unavailable — continuing with audio")
                    }
                }
            }

            configureAudioRouting(speakerOn = initialVideoEnabled)
        }

        _mediaState.update {
            it.copy(
                eglBaseContext = eglBase?.eglBaseContext,
                localVideoTrack = localVideoTrack,
                isCameraEnabled = localVideoTrack != null
            )
        }

        // Send Join the instant the signaling WebSocket opens (never before!).
        signalingClient.setOnOpenListener {
            sendJoinSignal()
        }
    }

    fun sendJoinSignal() {
        val localPubB64 = runCatching {
            KeystoreManager.getOrCreateIdentityPublicKeyBase64(appContext)
        }.getOrDefault("")
        val localName = runCatching {
            KeystoreManager.getLocalDisplayName(appContext)
        }.getOrDefault("")
        signalingClient.send(
            SignalMessage.Join(
                roomId = roomId,
                senderId = localPeerId,
                publicKeyB64 = localPubB64,
                displayName = localName,
                dataOnly = dataOnly
            )
        )
    }

    fun createAndSendOffer(video: Boolean = !dataOnly && _mediaState.value.isCameraEnabled) {
        val pc = peerConnection ?: return
        if (disposed.get()) return
        if (!offerInFlight.compareAndSet(false, true)) return

        val constraints = MediaConstraints().apply {
            if (!dataOnly) {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
            }
        }

        pc.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                desc ?: run {
                    offerInFlight.set(false)
                    return
                }
                pc.setLocalDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        offerInFlight.set(false)
                        signalingClient.send(
                            SignalMessage.Offer(
                                roomId = roomId,
                                senderId = localPeerId,
                                sdp = desc.description,
                                video = video,
                                dataOnly = dataOnly
                            )
                        )
                    }

                    override fun onSetFailure(error: String?) {
                        offerInFlight.set(false)
                    }
                }, desc)
            }

            override fun onCreateFailure(error: String?) {
                offerInFlight.set(false)
            }
        }, constraints)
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

            if (!dataOnly) {
                val mediaFrameKey = GhostCipher.deriveDomainKey(sharedSecret, roomId, "media-frame", pairSalt)
                val provider = FrameCryptorFactory.createFrameCryptorKeyProvider(
                    true,
                    pairSalt.copyOf(16),
                    16,
                    ByteArray(0),
                    -1,
                    16,
                    true
                )
                val installed = provider.setSharedKey(0, mediaFrameKey)
                GhostCipher.zeroize(mediaFrameKey)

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
            GhostCipher.zeroize(sharedSecret, pairSalt)
        }.onFailure { err ->
            CrashReporter.recordHandledError(appContext, "WebRtcSession.e2eeKeys", err)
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
        }.onFailure { err ->
            CrashReporter.recordHandledError(appContext, "WebRtcSession.senderCryptor", err)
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
        }.onFailure { err ->
            CrashReporter.recordHandledError(appContext, "WebRtcSession.receiverCryptor", err)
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

    fun setSpeakerOn(enabled: Boolean) {
        runCatching {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = enabled
        }
        _mediaState.update { it.copy(isSpeakerOn = enabled) }
    }

    fun setCameraEnabled(enabled: Boolean) {
        if (disposed.get() || dataOnly) return
        if (enabled) {
            val hasCamera = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasCamera) {
                _mediaState.update { it.copy(statusMessage = "Camera permission required for video") }
                return
            }
            if (videoCapturer == null) {
                runCatching { startCameraInternal() }
                    .onFailure { err ->
                        CrashReporter.recordHandledError(appContext, "WebRtcSession.enableCamera", err)
                        _mediaState.update { it.copy(statusMessage = "Unable to start camera on this device") }
                    }
            } else {
                runCatching { videoCapturer?.startCapture(selectedCaptureWidth, selectedCaptureHeight, selectedCaptureFps) }
                    .onFailure { err ->
                        CrashReporter.recordHandledError(appContext, "WebRtcSession.resumeCamera", err)
                    }
                runCatching { localVideoTrack?.setEnabled(true) }
            }
        } else {
            runCatching { videoCapturer?.stopCapture() }
            runCatching { localVideoTrack?.setEnabled(false) }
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
        runCatching {
            capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
                override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                    _mediaState.update { it.copy(isFrontCamera = isFrontCamera) }
                }

                override fun onCameraSwitchError(errorDescription: String?) = Unit
            })
        }
    }

    fun setRelayOnly(relayOnly: Boolean) {
        if (disposed.get()) return
        val pc = peerConnection
        runCatching { pc?.setConfiguration(buildRtcConfig(relayOnly)) }
        _mediaState.update {
            it.copy(
                isRelayOnly = relayOnly,
                statusMessage = buildStatusHint(relayOnly, turnConfigured, dataOnly)
            )
        }
        // Trigger ICE restart offer if this peer is the offerer and already connected/negotiating.
        if (isOfferer && pc?.remoteDescription != null) {
            createAndSendOffer()
        }
    }

    fun clearIncomingCall() {
        _incomingCall.value = null
    }

    fun handleRemoteSignal(message: SignalMessage) {
        val pc = peerConnection ?: return
        when (message) {
            is SignalMessage.Join -> {
                if (message.senderId == localPeerId) return
                // If peer joins requesting an audio/video call while we're in data-only mode,
                // let the offerer initiate or echo Join so both sides synchronize.
                if (isOfferer && (!message.dataOnly || dataOnly)) {
                    createAndSendOffer(video = !dataOnly && _mediaState.value.isCameraEnabled)
                } else if (answeredJoinEcho.compareAndSet(false, true)) {
                    sendJoinSignal()
                }
            }

            is SignalMessage.Offer -> {
                // If we are in text-only chat and receive a voice/video call offer, notify UI.
                if (dataOnly && !message.dataOnly) {
                    _incomingCall.value = IncomingCallOffer(
                        peerId = message.senderId,
                        video = message.video,
                        sdp = message.sdp
                    )
                    return
                }
                acceptOfferAndAnswer(pc, message.sdp)
            }

            is SignalMessage.Answer -> {
                pc.setRemoteDescription(
                    object : SimpleSdpObserver() {
                        override fun onSetSuccess() {
                            remoteDescriptionSet.set(true)
                            flushPendingCandidates(pc)
                        }
                    },
                    SessionDescription(SessionDescription.Type.ANSWER, message.sdp)
                )
            }

            is SignalMessage.IceCandidate -> {
                if (_mediaState.value.isRelayOnly && !message.candidate.contains(" typ relay")) {
                    return
                }
                val candidate = IceCandidate(message.sdpMid, message.sdpMLineIndex, message.candidate)
                if (remoteDescriptionSet.get()) {
                    pc.addIceCandidate(candidate)
                } else {
                    pendingRemoteCandidates += candidate
                }
            }

            is SignalMessage.Hangup -> {
                _incomingCall.value = null
                if (!dataOnly) {
                    hangupAsync(notifyPeer = false)
                }
            }

            is SignalMessage.Encrypted -> Unit
        }
    }

    fun applyAcceptedOffer(sdp: String) {
        val pc = peerConnection ?: return
        acceptOfferAndAnswer(pc, sdp)
    }

    private fun acceptOfferAndAnswer(pc: PeerConnection, sdp: String) {
        val setRemoteAndAnswer = {
            pc.setRemoteDescription(
                object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        remoteDescriptionSet.set(true)
                        flushPendingCandidates(pc)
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
                },
                SessionDescription(SessionDescription.Type.OFFER, sdp)
            )
        }

        // Glare resolution: lower peerId rolls back local offer before accepting peer's offer.
        if (pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER && !isOfferer) {
            pc.setLocalDescription(
                object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        offerInFlight.set(false)
                        setRemoteAndAnswer()
                    }
                },
                SessionDescription(SessionDescription.Type.ROLLBACK, "")
            )
        } else {
            setRemoteAndAnswer()
        }
    }

    private fun flushPendingCandidates(pc: PeerConnection) {
        val queued = pendingRemoteCandidates.toList()
        pendingRemoteCandidates.clear()
        queued.forEach { runCatching { pc.addIceCandidate(it) } }
    }

    private fun configureAudioRouting(speakerOn: Boolean) {
        runCatching {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { }
                .build()
            audioFocusRequest = request
            audioManager.requestAudioFocus(request)
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = speakerOn
        }
    }

    fun hangup(notifyPeer: Boolean = true) {
        if (notifyPeer) {
            runCatching {
                signalingClient.send(SignalMessage.Hangup(roomId = roomId, senderId = localPeerId))
            }
        }
        detachMediaState()
        dispose()
    }

    fun hangupAsync(notifyPeer: Boolean = true) {
        if (notifyPeer) {
            runCatching {
                signalingClient.send(SignalMessage.Hangup(roomId = roomId, senderId = localPeerId))
            }
        }
        detachMediaState()
        closeSignalingImmediately()
        disposeScope.launch {
            // Allow Compose SurfaceViewRenderer sinks to detach and release before native teardown.
            delay(150L)
            dispose()
        }
    }

    internal fun closeSignalingImmediately() {
        runCatching { signalingClient.disconnect() }
    }

    private fun detachMediaState() {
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
    }

    fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        detachMediaState()
        val cryptorsToDispose = frameCryptors.toList()
        frameCryptors.clear()
        cryptorsToDispose.forEach { runCatching { it.dispose() } }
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
        if (!dataOnly) {
            runCatching {
                val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
    }

    private fun startCameraInternal() {
        val pcFactory = factory ?: return
        val egl = eglBase ?: return
        val hasCamera = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera) return

        val enumerator: CameraEnumerator = Camera2Enumerator(appContext)
        val deviceNames = enumerator.deviceNames
        val frontName = deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
        val selected = frontName ?: deviceNames.firstOrNull() ?: return
        val capturer = enumerator.createCapturer(selected, null) ?: return

        val supported = runCatching { enumerator.getSupportedFormats(selected) }.getOrNull().orEmpty()
        val chosen = pickCaptureFormat(supported)
        selectedCaptureWidth = chosen.first
        selectedCaptureHeight = chosen.second
        selectedCaptureFps = chosen.third

        var helper: SurfaceTextureHelper? = null
        var source: VideoSource? = null
        var track: VideoTrack? = null
        try {
            helper = SurfaceTextureHelper.create("GhostCaptureThread", egl.eglBaseContext)
            source = pcFactory.createVideoSource(false)
            capturer.initialize(helper, appContext, source.capturerObserver)
            val started = runCatching {
                capturer.startCapture(selectedCaptureWidth, selectedCaptureHeight, selectedCaptureFps)
            }.isSuccess
            if (!started) {
                selectedCaptureWidth = 640
                selectedCaptureHeight = 480
                selectedCaptureFps = 24
                capturer.startCapture(selectedCaptureWidth, selectedCaptureHeight, selectedCaptureFps)
            }

            track = pcFactory.createVideoTrack("ghost_video_$localPeerId", source)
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
        } catch (err: Throwable) {
            runCatching { capturer.stopCapture() }
            runCatching { capturer.dispose() }
            runCatching { track?.dispose() }
            runCatching { source?.dispose() }
            runCatching { helper?.dispose() }
            throw err
        }
    }

    private fun pickCaptureFormat(
        formats: List<org.webrtc.CameraEnumerationAndroid.CaptureFormat>
    ): Triple<Int, Int, Int> {
        if (formats.isEmpty()) return Triple(1280, 720, 30)
        val hd = formats.firstOrNull { it.width == 1280 && it.height == 720 }
        if (hd != null) return Triple(1280, 720, 30.coerceAtMost((hd.framerate.max / 1000).coerceAtLeast(15)))
        val vga = formats.firstOrNull { it.width == 640 && it.height == 480 }
        if (vga != null) return Triple(640, 480, 24.coerceAtMost((vga.framerate.max / 1000).coerceAtLeast(15)))
        val best = formats.minByOrNull { kotlin.math.abs(it.width * it.height - 1280 * 720) } ?: return Triple(640, 480, 24)
        val fps = (best.framerate.max / 1000).coerceIn(15, 30)
        return Triple(best.width, best.height, fps)
    }

    private open class SimpleSdpObserver : org.webrtc.SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetFailure(error: String?) = Unit
    }

    companion object {
        private val factoryInitialized = AtomicBoolean(false)
        private val factoryInitLock = Any()
        private val disposeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private fun ensureFactoryInitialized(appContext: Context) {
            if (factoryInitialized.get()) return
            synchronized(factoryInitLock) {
                if (factoryInitialized.get()) return
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions()
                )
                factoryInitialized.set(true)
            }
        }

        private fun buildStatusHint(
            relayOnly: Boolean,
            turnConfigured: Boolean,
            dataOnly: Boolean
        ): String = when {
            dataOnly && relayOnly && turnConfigured -> "E2EE Chat • TURN Relay"
            dataOnly -> "E2EE Chat • Direct P2P"
            relayOnly && turnConfigured -> "Relay-only TURN shield (IP hidden)"
            relayOnly && !turnConfigured -> "Relay-only on (add TURN server to connect)"
            else -> "Direct P2P • DTLS-SRTP + FrameCryptor"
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
            servers += PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
            return servers
        }
    }
}

object WebRtcSessionHolder {
    private val disposeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeSession: WebRtcSession? = null

    @Volatile
    private var pendingIncomingOfferSdp: String? = null

    fun current(): WebRtcSession? = activeSession

    fun set(session: WebRtcSession?) {
        val previous = activeSession
        activeSession = session
        if (previous != null && previous !== session) {
            previous.closeSignalingImmediately()
            // Defer native teardown briefly so any mounted SurfaceViewRenderer detaches cleanly.
            disposeScope.launch {
                delay(150L)
                previous.dispose()
            }
        }
    }

    fun stashPendingOfferSdp(sdp: String?) {
        pendingIncomingOfferSdp = sdp
    }

    fun consumePendingOfferSdp(): String? {
        val value = pendingIncomingOfferSdp
        pendingIncomingOfferSdp = null
        return value
    }

    fun clearAndDispose() {
        pendingIncomingOfferSdp = null
        val session = activeSession
        activeSession = null
        session?.dispose()
    }

    fun clearAndDisposeAsync() {
        pendingIncomingOfferSdp = null
        val session = activeSession
        activeSession = null
        if (session != null) {
            session.closeSignalingImmediately()
            disposeScope.launch {
                delay(150L)
                session.dispose()
            }
        }
    }
}
