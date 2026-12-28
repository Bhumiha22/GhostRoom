package com.bhumiha22.ghostroom.ui.chat

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.bhumiha22.ghostroom.data.crypto.GhostCipher
import com.bhumiha22.ghostroom.data.crypto.KeyVerificationStatus
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import com.bhumiha22.ghostroom.data.local.GhostDatabase
import com.bhumiha22.ghostroom.data.local.MessageEntity
import com.bhumiha22.ghostroom.data.local.PeerEntity
import com.bhumiha22.ghostroom.data.network.CallConnectionStatus
import com.bhumiha22.ghostroom.data.network.DataChannelEncryptedFrame
import com.bhumiha22.ghostroom.data.network.DataChannelPayload
import com.bhumiha22.ghostroom.data.network.IncomingCallOffer
import com.bhumiha22.ghostroom.data.network.SignalJson
import com.bhumiha22.ghostroom.data.network.SignalingClient
import com.bhumiha22.ghostroom.data.network.WebRtcSession
import com.bhumiha22.ghostroom.data.network.WebRtcSessionHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class MessageTtlOption(val label: String, val durationMs: Long?) {
    OFF("Off", null),
    SECONDS_30("30s", 30_000L),
    MINUTES_5("5m", 5 * 60_000L),
    HOUR_1("1h", 60 * 60_000L),
    HOURS_24("24h", 24 * 60 * 60_000L)
}

data class ChatUiState(
    val peerId: String = "",
    val peer: PeerEntity? = null,
    val messages: List<MessageEntity> = emptyList(),
    val selectedTtl: MessageTtlOption = MessageTtlOption.MINUTES_5,
    val isDataChannelOpen: Boolean = false,
    val connectionStatus: CallConnectionStatus = CallConnectionStatus.IDLE,
    val serverConfigured: Boolean = false,
    val incomingCall: IncomingCallOffer? = null,
    val isKeyChanged: Boolean = false,
    val nowMs: Long = System.currentTimeMillis(),
    val statusNote: String? = null
)

/**
 * End-to-end encrypted chat ViewModel:
 * - Auto-opens a lightweight `dataOnly` WebRTC session when a real `wss://` signaling URL is set.
 * - Queues outbound messages while offline (double-encrypted at rest) and automatically flushes
 *   them via ephemeral P-256 ECDH + AES-256-GCM the instant the DataChannel opens.
 * - Surfaces incoming voice/video call offers so the user can Answer or Decline cleanly.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val appContext: Context,
    private val peerId: String
) : ViewModel() {

    private val database = GhostDatabase.getInstance(appContext)
    private val peerDao = database.peerDao()
    private val messageDao = database.messageDao()
    private val localPeerId = KeystoreManager.getOrCreateLocalPeerId(appContext)

    private val _selectedTtl = MutableStateFlow(MessageTtlOption.MINUTES_5)
    private val _nowMs = MutableStateFlow(System.currentTimeMillis())
    private val _statusNote = MutableStateFlow<String?>(null)
    private val _activeSession = MutableStateFlow<WebRtcSession?>(WebRtcSessionHolder.current())
    private val _serverConfigured = MutableStateFlow(false)
    private val outgoingCounter = AtomicLong(0L)
    private val seenMessageIds: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val flushingPending = AtomicBoolean(false)

    private val isDataChannelOpenFlow = _activeSession.flatMapLatest { session ->
        session?.mediaState?.map { it.isDataChannelOpen && session.peerId == peerId }
            ?: flowOf(false)
    }.distinctUntilChanged()

    private val connectionStatusFlow = _activeSession.flatMapLatest { session ->
        if (session != null && session.peerId == peerId) {
            session.mediaState.map { it.status }
        } else {
            flowOf(CallConnectionStatus.IDLE)
        }
    }.distinctUntilChanged()

    private val incomingCallFlow = _activeSession.flatMapLatest { session ->
        if (session != null && session.peerId == peerId) {
            session.incomingCall
        } else {
            flowOf(null)
        }
    }

    private val messagesFlow = messageDao.observeMessagesForPeer(peerId, 0L)

    val uiState: StateFlow<ChatUiState> = combine(
        peerDao.observeById(peerId),
        messagesFlow,
        _selectedTtl,
        isDataChannelOpenFlow,
        connectionStatusFlow,
        incomingCallFlow,
        _serverConfigured,
        _nowMs
    ) { values: Array<Any?> ->
        @Suppress("UNCHECKED_CAST")
        val peer = values[0] as PeerEntity?
        @Suppress("UNCHECKED_CAST")
        val allMessages = values[1] as List<MessageEntity>
        val ttl = values[2] as MessageTtlOption
        val channelOpen = values[3] as Boolean
        val connStatus = values[4] as CallConnectionStatus
        val incoming = values[5] as IncomingCallOffer?
        val serverOk = values[6] as Boolean
        val now = values[7] as Long

        val visible = allMessages
            .filter { it.expiresAtMs == null || it.expiresAtMs > now }
            .map { entity ->
                entity.copy(
                    content = KeystoreManager.decryptLocalString(
                        context = appContext,
                        stored = entity.content,
                        aad = messageAad(entity.peerId, entity.id, entity.timestampMs)
                    )
                )
            }
        ChatUiState(
            peerId = peerId,
            peer = peer?.let {
                it.copy(
                    lastMessagePreview = it.lastMessagePreview?.let { preview ->
                        KeystoreManager.decryptLocalString(appContext, preview, previewAad(peerId))
                    }
                )
            },
            messages = visible,
            selectedTtl = ttl,
            isDataChannelOpen = channelOpen,
            connectionStatus = connStatus,
            serverConfigured = serverOk,
            incomingCall = incoming,
            isKeyChanged = peer?.parsedKeyStatus() == KeyVerificationStatus.CHANGED,
            nowMs = now,
            statusNote = _statusNote.value
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatUiState(peerId = peerId)
    )

    val statusNote: StateFlow<String?> = _statusNote.asStateFlow()

    init {
        ensureChatSessionConnected(forceReconnect = false)

        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                val now = System.currentTimeMillis()
                _nowMs.value = now
                runCatching { messageDao.purgeExpired(now) }
                val currentSession = WebRtcSessionHolder.current()
                if (_activeSession.value !== currentSession) {
                    _activeSession.value = currentSession
                }
                delay(1_000L)
            }
        }

        // Listen for incoming E2EE DataChannel messages.
        viewModelScope.launch(Dispatchers.IO) {
            _activeSession.flatMapLatest { session ->
                if (session != null && session.peerId == peerId) {
                    session.incomingMessages
                } else {
                    emptyFlow()
                }
            }.collect { rawPayload ->
                handleIncomingDataChannelPayload(rawPayload)
            }
        }

        // Automatically flush queued offline messages whenever the DataChannel opens.
        viewModelScope.launch(Dispatchers.IO) {
            isDataChannelOpenFlow.collect { open ->
                if (open) {
                    flushPendingMessages()
                }
            }
        }
    }

    fun ensureChatSessionConnected(forceReconnect: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val peer = peerDao.getById(peerId) ?: return@launch
            val globalUrl = KeystoreManager.getSignalingUrl(appContext)
            val effectiveUrl = when {
                peer.signalingUrl.startsWith("wss://") && !SignalingClient.isPlaceholderUrl(peer.signalingUrl) -> peer.signalingUrl
                else -> globalUrl
            }
            val serverReady = effectiveUrl.startsWith("wss://") && !SignalingClient.isPlaceholderUrl(effectiveUrl)
            _serverConfigured.value = serverReady
            if (!serverReady) {
                _statusNote.value = "Set your live wss:// signaling server in Shield Settings (Chats screen) to connect."
                return@launch
            }

            val existing = WebRtcSessionHolder.current()
            if (!forceReconnect && existing != null && existing.peerId == peerId &&
                existing.mediaState.value.status != CallConnectionStatus.ENDED &&
                existing.mediaState.value.status != CallConnectionStatus.FAILED
            ) {
                _activeSession.value = existing
                return@launch
            }

            val localPub = KeystoreManager.getOrCreateIdentityPublicKey(appContext)
            val remotePub = com.bhumiha22.ghostroom.data.crypto.PeerFingerprint.decodeKeySafe(peer.publicKeyB64)
            val sharedRoomId = peer.roomId.ifBlank {
                GhostCipher.deriveDeterministicRoomId(localPub, remotePub)
            }

            runCatching {
                val signalingClient = SignalingClient()
                val session = WebRtcSession(
                    context = appContext,
                    peerId = peerId,
                    roomId = sharedRoomId,
                    localPeerId = localPeerId,
                    signalingClient = signalingClient,
                    initialVideoEnabled = false,
                    dataOnly = true,
                    peerPublicKeyB64 = peer.publicKeyB64
                )
                WebRtcSessionHolder.set(session)
                _activeSession.value = session
                _statusNote.value = null

                signalingClient.connect(effectiveUrl, sharedRoomId)
                launch {
                    signalingClient.incoming.collect { message ->
                        if (message.senderId != localPeerId) {
                            session.handleRemoteSignal(message)
                        }
                    }
                }
            }.onFailure { err ->
                com.bhumiha22.ghostroom.data.local.CrashReporter.recordHandledError(
                    appContext,
                    "ChatViewModel.connect",
                    err
                )
                _statusNote.value = "Connection error: ${err.message ?: err.javaClass.simpleName}"
            }
        }
    }

    fun consumeIncomingCallForAnswer(): IncomingCallOffer? {
        val offer = _activeSession.value?.incomingCall?.value ?: return null
        _activeSession.value?.clearIncomingCall()
        WebRtcSessionHolder.stashPendingOfferSdp(offer.sdp)
        return offer
    }

    fun declineIncomingCall() {
        val session = _activeSession.value ?: return
        session.clearIncomingCall()
    }

    fun selectTtl(option: MessageTtlOption) {
        _selectedTtl.value = option
    }

    fun clearStatusNote() {
        _statusNote.value = null
    }

    fun sendMessage(rawText: String) {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return

        val now = System.currentTimeMillis()
        val expiresAtMs = _selectedTtl.value.durationMs?.let { now + it }
        val messageId = UUID.randomUUID().toString()
        val counter = outgoingCounter.incrementAndGet()

        viewModelScope.launch(Dispatchers.IO) {
            val peer = peerDao.getById(peerId)
            val localPub = KeystoreManager.getOrCreateIdentityPublicKey(appContext)
            val roomId = peer?.roomId?.takeIf { it.isNotBlank() }
                ?: peer?.publicKeyB64?.let {
                    GhostCipher.deriveDeterministicRoomId(
                        localPub,
                        com.bhumiha22.ghostroom.data.crypto.PeerFingerprint.decodeKeySafe(it)
                    )
                }
                ?: "room-$peerId"
            val peerPubB64 = peer?.publicKeyB64

            val encodedForWire = buildEncryptedWireFrame(
                messageId = messageId,
                roomId = roomId,
                peerPubB64 = peerPubB64,
                text = trimmed,
                timestampMs = now,
                expiresAtMs = expiresAtMs,
                counter = counter
            )

            val session = WebRtcSessionHolder.current()
            val sentOverChannel = session != null &&
                session.peerId == peerId &&
                encodedForWire != null &&
                session.sendDataChannelMessage(encodedForWire)

            val deliveryState = if (sentOverChannel) {
                MessageEntity.DELIVERY_SENT
            } else {
                MessageEntity.DELIVERY_PENDING
            }

            val sealedContent = KeystoreManager.encryptLocalString(
                context = appContext,
                plaintext = trimmed,
                aad = messageAad(peerId, messageId, now)
            )
            val sealedPreview = KeystoreManager.encryptLocalString(
                context = appContext,
                plaintext = "Encrypted message",
                aad = previewAad(peerId)
            )

            messageDao.insert(
                MessageEntity(
                    id = messageId,
                    peerId = peerId,
                    senderId = localPeerId,
                    content = sealedContent,
                    timestampMs = now,
                    expiresAtMs = expiresAtMs,
                    isOutgoing = true,
                    deliveryState = deliveryState
                )
            )
            peerDao.updateLastMessage(
                peerId = peerId,
                preview = sealedPreview,
                timestampMs = now
            )
            _statusNote.value = if (!sentOverChannel) {
                "Queued E2EE locally — sends automatically when peer connects."
            } else {
                null
            }
        }
    }

    private suspend fun flushPendingMessages() {
        if (!flushingPending.compareAndSet(false, true)) return
        try {
            val session = WebRtcSessionHolder.current() ?: return
            if (session.peerId != peerId) return
            val peer = peerDao.getById(peerId) ?: return
            val now = System.currentTimeMillis()
            val currentList = uiState.value.messages
            val pending = currentList.filter {
                it.isOutgoing &&
                    (it.deliveryState == MessageEntity.DELIVERY_PENDING ||
                        it.deliveryState == MessageEntity.DELIVERY_LOCAL_ONLY) &&
                    (it.expiresAtMs == null || it.expiresAtMs > now)
            }
            pending.forEach { msg ->
                val encoded = buildEncryptedWireFrame(
                    messageId = msg.id,
                    roomId = peer.roomId,
                    peerPubB64 = peer.publicKeyB64,
                    text = msg.content,
                    timestampMs = msg.timestampMs,
                    expiresAtMs = msg.expiresAtMs,
                    counter = outgoingCounter.incrementAndGet()
                ) ?: return@forEach
                if (session.sendDataChannelMessage(encoded)) {
                    messageDao.updateDeliveryState(msg.id, MessageEntity.DELIVERY_SENT)
                }
            }
            if (pending.isNotEmpty()) {
                _statusNote.value = null
            }
        } finally {
            flushingPending.set(false)
        }
    }

    private fun buildEncryptedWireFrame(
        messageId: String,
        roomId: String,
        peerPubB64: String?,
        text: String,
        timestampMs: Long,
        expiresAtMs: Long?,
        counter: Long
    ): String? {
        if (peerPubB64.isNullOrBlank()) return null
        return runCatching {
            val wirePayload = DataChannelPayload(
                id = messageId,
                senderId = localPeerId,
                text = text,
                timestampMs = timestampMs,
                expiresAtMs = expiresAtMs
            )
            val innerJson = SignalJson.encodeToString(DataChannelPayload.serializer(), wirePayload)
            val aad = "$roomId|$localPeerId|$messageId|$timestampMs|${expiresAtMs ?: -1L}|$counter"
                .toByteArray(Charsets.UTF_8)
            val env = GhostCipher.encryptWithEphemeralEcdh(
                recipientPublicKeyB64 = peerPubB64,
                roomId = roomId,
                plaintext = innerJson.toByteArray(Charsets.UTF_8),
                aad = aad,
                counter = counter
            )
            val frame = DataChannelEncryptedFrame(
                id = messageId,
                roomId = roomId,
                senderId = localPeerId,
                timestampMs = timestampMs,
                expiresAtMs = expiresAtMs,
                counter = counter,
                envelope = env
            )
            SignalJson.encodeToString(DataChannelEncryptedFrame.serializer(), frame)
        }.getOrNull()
    }

    fun clearConversation() {
        viewModelScope.launch(Dispatchers.IO) {
            messageDao.deleteForPeer(peerId)
        }
    }

    private suspend fun handleIncomingDataChannelPayload(raw: String) {
        val now = System.currentTimeMillis()
        val encryptedFrame = runCatching {
            SignalJson.decodeFromString(DataChannelEncryptedFrame.serializer(), raw)
        }.getOrNull() ?: return

        if (!seenMessageIds.add(encryptedFrame.id)) return
        if (encryptedFrame.expiresAtMs != null && encryptedFrame.expiresAtMs <= now) return

        val decryptedPayload = runCatching {
            val localPriv = KeystoreManager.getOrCreateIdentityPrivateKey(appContext)
            val localPub = KeystoreManager.getOrCreateIdentityPublicKey(appContext)
            val plaintextBytes = GhostCipher.decryptWithEphemeralEcdh(
                localPrivateKey = localPriv,
                localPublicKeyBytes = localPub,
                roomId = encryptedFrame.roomId,
                envelope = encryptedFrame.envelope,
                aad = encryptedFrame.buildAad()
            )
            val inner = String(plaintextBytes, Charsets.UTF_8)
            GhostCipher.zeroize(plaintextBytes)
            SignalJson.decodeFromString(DataChannelPayload.serializer(), inner)
        }.getOrNull() ?: return

        val sealedContent = KeystoreManager.encryptLocalString(
            context = appContext,
            plaintext = decryptedPayload.text,
            aad = messageAad(peerId, decryptedPayload.id, decryptedPayload.timestampMs)
        )
        val sealedPreview = KeystoreManager.encryptLocalString(
            context = appContext,
            plaintext = "Encrypted message",
            aad = previewAad(peerId)
        )

        messageDao.insert(
            MessageEntity(
                id = decryptedPayload.id,
                peerId = peerId,
                senderId = decryptedPayload.senderId,
                content = sealedContent,
                timestampMs = decryptedPayload.timestampMs,
                expiresAtMs = decryptedPayload.expiresAtMs,
                isOutgoing = false,
                deliveryState = MessageEntity.DELIVERY_SENT
            )
        )
        peerDao.updateLastMessage(
            peerId = peerId,
            preview = sealedPreview,
            timestampMs = decryptedPayload.timestampMs
        )
    }

    private fun messageAad(peerId: String, msgId: String, ts: Long): String =
        "msg|$peerId|$msgId|$ts"

    private fun previewAad(peerId: String): String =
        "preview|$peerId"

    class Factory(
        private val context: Context,
        private val peerId: String
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ChatViewModel(context.applicationContext, peerId) as T
        }
    }
}
