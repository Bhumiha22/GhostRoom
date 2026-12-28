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
import com.bhumiha22.ghostroom.data.network.DataChannelEncryptedFrame
import com.bhumiha22.ghostroom.data.network.DataChannelPayload
import com.bhumiha22.ghostroom.data.network.SignalJson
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.UUID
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
    val isKeyChanged: Boolean = false,
    val nowMs: Long = System.currentTimeMillis(),
    val statusNote: String? = null
)

/**
 * End-to-end encrypted chat ViewModel:
 * - Double-encrypts every message at rest with AES-256-GCM envelope encryption *inside* SQLCipher.
 * - Encrypts outbound DataChannel payloads with ephemeral P-256 ECDH + HKDF-SHA256 + AES-256-GCM
 *   and AAD binding (`roomId|senderId|id|timestampMs|expiresAtMs|counter`).
 * - Rejects tampered/replayed incoming frames cleanly.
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
    private val outgoingCounter = AtomicLong(0L)
    private val seenMessageIds: MutableSet<String> = Collections.synchronizedSet(HashSet())

    private val isDataChannelOpenFlow = _activeSession.flatMapLatest { session ->
        session?.mediaState?.map { it.isDataChannelOpen && session.peerId == peerId }
            ?: MutableStateFlow(false)
    }.distinctUntilChanged()

    private val messagesFlow = messageDao.observeMessagesForPeer(peerId, 0L)

    val uiState: StateFlow<ChatUiState> = combine(
        peerDao.observeById(peerId),
        messagesFlow,
        _selectedTtl,
        isDataChannelOpenFlow,
        _nowMs
    ) { peer, allMessages, ttl, channelOpen, now ->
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
            val roomId = peer?.roomId ?: "room-$peerId"
            val peerPubB64 = peer?.publicKeyB64

            val wirePayload = DataChannelPayload(
                id = messageId,
                senderId = localPeerId,
                text = trimmed,
                timestampMs = now,
                expiresAtMs = expiresAtMs
            )
            val innerJson = SignalJson.encodeToString(DataChannelPayload.serializer(), wirePayload)

            // Encrypt outbound DataChannel frame with ephemeral P-256 ECDH + AES-256-GCM.
            val encodedForWire = if (!peerPubB64.isNullOrBlank()) {
                runCatching {
                    val aad = "$roomId|$localPeerId|$messageId|$now|${expiresAtMs ?: -1L}|$counter"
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
                        timestampMs = now,
                        expiresAtMs = expiresAtMs,
                        counter = counter,
                        envelope = env
                    )
                    SignalJson.encodeToString(DataChannelEncryptedFrame.serializer(), frame)
                }.getOrNull()
            } else {
                null
            }

            val session = WebRtcSessionHolder.current()
            val sentOverChannel = session != null &&
                session.peerId == peerId &&
                encodedForWire != null &&
                session.sendDataChannelMessage(encodedForWire)

            val deliveryState = if (sentOverChannel) {
                MessageEntity.DELIVERY_SENT
            } else {
                MessageEntity.DELIVERY_LOCAL_ONLY
            }

            // Double-layer encryption at rest: AES-256-GCM envelope inside SQLCipher!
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
                "Stored E2EE locally (DataChannel offline until connected)."
            } else {
                null
            }
        }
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
        }.getOrNull() ?: return // Reject unencrypted plaintext frames on the DataChannel (fail-closed).

        // Replay protection.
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
        }.getOrNull() ?: return // Reject tampered or wrongly-keyed frames silently.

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
