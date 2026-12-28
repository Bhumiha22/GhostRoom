package com.bhumiha22.ghostroom.ui.call

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.bhumiha22.ghostroom.data.crypto.GhostCipher
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import com.bhumiha22.ghostroom.data.crypto.PeerFingerprint
import com.bhumiha22.ghostroom.data.local.CrashReporter
import com.bhumiha22.ghostroom.data.local.GhostDatabase
import com.bhumiha22.ghostroom.data.network.CallConnectionStatus
import com.bhumiha22.ghostroom.data.network.CallMediaState
import com.bhumiha22.ghostroom.data.network.SignalingClient
import com.bhumiha22.ghostroom.data.network.WebRtcSession
import com.bhumiha22.ghostroom.data.network.WebRtcSessionHolder
import com.bhumiha22.ghostroom.service.CallForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class CallViewModel(
    private val appContext: Context,
    private val peerId: String
) : ViewModel() {

    private val _session = MutableStateFlow(WebRtcSessionHolder.current())
    private val _peerDisplayName = MutableStateFlow(peerId)
    private val _durationSec = MutableStateFlow(0L)
    private val _startupError = MutableStateFlow<String?>(null)
    private val _serverMissing = MutableStateFlow(false)

    val serverMissing: StateFlow<Boolean> = _serverMissing

    val mediaState: StateFlow<CallMediaState> = combine(
        _session.flatMapLatest { session ->
            session?.mediaState ?: flowOf(CallMediaState.idle(peerId))
        },
        _durationSec,
        _startupError
    ) { raw, duration, error ->
        when {
            error != null -> CallMediaState(
                peerId = peerId,
                status = CallConnectionStatus.FAILED,
                statusMessage = error
            )
            raw.status == CallConnectionStatus.CONNECTED -> raw.copy(callDurationSeconds = duration)
            else -> raw
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = WebRtcSessionHolder.current()?.mediaState?.value ?: CallMediaState.idle(peerId)
    )

    val peerDisplayName: StateFlow<String> = _peerDisplayName

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                if (GhostDatabase.isInitialized()) {
                    val peer = GhostDatabase.getInstance(appContext).peerDao().getById(peerId)
                    if (peer != null && peer.displayName.isNotBlank()) {
                        _peerDisplayName.value = peer.displayName
                    }
                }
            }
        }

        viewModelScope.launch {
            while (true) {
                val latest = WebRtcSessionHolder.current()
                if (_session.value !== latest) {
                    _session.value = latest
                }
                if (latest?.mediaState?.value?.status == CallConnectionStatus.CONNECTED) {
                    _durationSec.value += 1L
                }
                delay(1_000L)
            }
        }
    }

    fun ensureSessionStarted(
        context: Context,
        initialVideoEnabled: Boolean,
        forceRetry: Boolean = false
    ) {
        val existing = WebRtcSessionHolder.current()
        if (!forceRetry && existing != null && existing.peerId == peerId &&
            !existing.dataOnly &&
            existing.mediaState.value.status != CallConnectionStatus.ENDED &&
            existing.mediaState.value.status != CallConnectionStatus.FAILED
        ) {
            _startupError.value = null
            _serverMissing.value = false
            _session.value = existing
            return
        }

        val safeContext = context.applicationContext
        _startupError.value = null
        _serverMissing.value = false

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val peer = if (GhostDatabase.isInitialized()) {
                    runCatching {
                        GhostDatabase.getInstance(appContext).peerDao().getById(peerId)
                    }.getOrNull()
                } else {
                    null
                }
                val displayName = peer?.displayName?.takeIf { it.isNotBlank() } ?: peerId
                _peerDisplayName.value = displayName

                val signalingUrl = peer?.signalingUrl?.takeIf {
                    SignalingClient.isLiveRelayUrl(it)
                } ?: KeystoreManager.getSignalingUrl(appContext)

                if (!SignalingClient.isLiveRelayUrl(signalingUrl)) {
                    _serverMissing.value = true
                    _startupError.value = "Set your wss:// signaling server URL first to make encrypted calls."
                    return@launch
                }

                val localPub = KeystoreManager.getOrCreateIdentityPublicKey(appContext)
                val roomId = peer?.roomId?.takeIf { it.isNotBlank() }
                    ?: peer?.publicKeyB64?.takeIf { it.isNotBlank() }?.let { keyB64 ->
                        runCatching {
                            GhostCipher.deriveDeterministicRoomId(
                                localPub,
                                PeerFingerprint.decodeKeySafe(keyB64)
                            )
                        }.getOrNull()
                    }
                    ?: "room-$peerId"
                val localPeerId = KeystoreManager.getOrCreateLocalPeerId(appContext)

                val pendingOfferSdp = WebRtcSessionHolder.consumePendingOfferSdp()
                val signalingClient = SignalingClient()
                val session = WebRtcSession(
                    context = appContext,
                    peerId = peerId,
                    roomId = roomId,
                    localPeerId = localPeerId,
                    signalingClient = signalingClient,
                    initialVideoEnabled = initialVideoEnabled,
                    dataOnly = false,
                    initialRelayOnly = null, // Auto: relay-only when TURN configured, STUN+P2P otherwise
                    peerPublicKeyB64 = peer?.publicKeyB64
                )
                WebRtcSessionHolder.set(session)
                _session.value = session

                // Only promote to foreground service if WebRTC initialized cleanly.
                if (session.mediaState.value.status != CallConnectionStatus.FAILED) {
                    CallForegroundService.start(
                        context = safeContext,
                        peerName = displayName,
                        video = initialVideoEnabled && session.mediaState.value.isCameraEnabled,
                        relayOnly = session.mediaState.value.isRelayOnly
                    )
                }

                signalingClient.connect(signalingUrl, roomId)
                if (pendingOfferSdp != null) {
                    session.applyAcceptedOffer(pendingOfferSdp)
                } else {
                    // Caller triggers Offer once signaling connects (or when peer responds to Join).
                    signalingClient.setOnOpenListener {
                        session.sendJoinSignal()
                        session.createAndSendOffer(video = initialVideoEnabled)
                    }
                }

                launch {
                    signalingClient.incoming.collect { message ->
                        if (message.senderId != localPeerId) {
                            session.handleRemoteSignal(message)
                        }
                    }
                }
            } catch (err: Throwable) {
                CrashReporter.recordHandledError(appContext, "CallViewModel.start", err)
                _startupError.value = "Call failed to start: ${err.message ?: err.javaClass.simpleName}"
            }
        }
    }

    fun toggleMute() {
        val session = WebRtcSessionHolder.current() ?: return
        session.setMuted(!session.mediaState.value.isMuted)
    }

    fun toggleSpeaker() {
        val session = WebRtcSessionHolder.current() ?: return
        session.setSpeakerOn(!session.mediaState.value.isSpeakerOn)
    }

    fun setCameraEnabled(enabled: Boolean) {
        val session = WebRtcSessionHolder.current() ?: return
        session.setCameraEnabled(enabled)
    }

    fun toggleCamera() {
        val session = WebRtcSessionHolder.current() ?: return
        session.setCameraEnabled(!session.mediaState.value.isCameraEnabled)
    }

    fun switchCamera() {
        WebRtcSessionHolder.current()?.switchCamera()
    }

    fun toggleRelayOnly() {
        val session = WebRtcSessionHolder.current() ?: return
        session.setRelayOnly(!session.mediaState.value.isRelayOnly)
    }

    fun hangup(context: Context) {
        _session.value = null
        CallForegroundService.hangup(context.applicationContext)
    }

    class Factory(
        private val context: Context,
        private val peerId: String
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return CallViewModel(context.applicationContext, peerId) as T
        }
    }
}
