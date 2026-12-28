package com.bhumiha22.ghostroom.data.network

import android.content.Context
import android.media.AudioManager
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
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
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
    val isDataChannelOpen: Boolean = false,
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
 * Supports encrypted DataChannel messaging, live audio/video tracks, and relay-only IP hiding.
 */
class WebRtcSession(
    context: Context,
    val peerId: String,
    private val roomId: String,
    private val localPeerId: String,
    private val signalingClient: SignalingClient,
    initialVideoEnabled: Boolean,
    initialRelayOnly: Boolean = true,
    private val iceServers: List<PeerConnection.IceServer> = defaultIceServers()
) {
    private val appContext = context.applicationContext
    private val disposed = AtomicBoolean(false)

    private val _mediaState = MutableStateFlow(
        CallMediaState(
            peerId = peerId,
            status = CallConnectionStatus.CONNECTING,
            isCameraEnabled = initialVideoEnabled,
            isRelayOnly = initialRelayOnly,
            statusMessage = if (initialRelayOnly) "Relay-only mode (IP hidden)" else "Direct P2P + relay"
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

        val audioConstraints = MediaConstraints()
        val aSource = pcFactory.createAudioSource(audioConstraints)
        audioSource = aSource
        localAudioTrack = pcFactory.createAudioTrack("ghost_audio_$localPeerId", aSource).also {
            it.setEnabled(true)
            pc?.addTrack(it, listOf("ghost_stream"))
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

    private fun buildRtcConfig(relayOnly: Boolean): PeerConnection.RTCConfiguration {
        return PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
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
            // Enforce relay-only IP hiding strictly even if a non-relay candidate surfaces.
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
            }
        })
        _mediaState.update {
            it.copy(isDataChannelOpen = channel.state() == DataChannel.State.OPEN)
        }
    }

    /**
     * Sends a UTF-8 JSON envelope over the open WebRTC DataChannel.
     * Returns true when queued onto an OPEN channel, false otherwise.
     */
    fun sendDataChannelMessage(payload: String): Boolean {
        val channel = dataChannel ?: return false
        if (channel.state() != DataChannel.State.OPEN) return false
        val bytes = payload.toByteArray(Charsets.UTF_8)
        return channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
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

    /**
     * Toggles strict TURN relay-only ICE transport policy to avoid exposing direct peer IP addresses.
     */
    fun setRelayOnly(relayOnly: Boolean) {
        if (disposed.get()) return
        val pc = peerConnection
        runCatching {
            pc?.setConfiguration(buildRtcConfig(relayOnly))
        }
        _mediaState.update {
            it.copy(
                isRelayOnly = relayOnly,
                statusMessage = if (relayOnly) "Relay-only mode (IP hidden)" else "Direct P2P + relay"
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
            is SignalMessage.Join -> Unit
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
                eglBaseContext = null
            )
        }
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
        peerConnection?.addTrack(track, listOf("ghost_stream"))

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

        private fun defaultIceServers(): List<PeerConnection.IceServer> = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        )
    }
}

/**
 * Process-wide holder exposing the active [WebRtcSession] for Compose UI and services.
 */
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
