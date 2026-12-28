package com.bhumiha22.ghostroom.ui.chat

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.bhumiha22.ghostroom.data.crypto.KeyVerificationStatus
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import com.bhumiha22.ghostroom.data.local.GhostDatabase
import com.bhumiha22.ghostroom.data.local.MessageEntity
import com.bhumiha22.ghostroom.data.local.PeerEntity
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
import java.util.UUID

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
        val visible = allMessages.filter { it.expiresAtMs == null || it.expiresAtMs > now }
        ChatUiState(
            peerId = peerId,
            peer = peer,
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
        // Periodic TTL ticker: updates countdown UI and permanently purges expired SQLCipher rows.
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

        // Listen for incoming DataChannel messages whenever an active session targets this peer.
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

        val wirePayload = DataChannelPayload(
            id = messageId,
            senderId = localPeerId,
            text = trimmed,
            timestampMs = now,
            expiresAtMs = expiresAtMs
        )
        val encoded = SignalJson.encodeToString(DataChannelPayload.serializer(), wirePayload)

        val session = WebRtcSessionHolder.current()
        val sentOverChannel = session != null &&
            session.peerId == peerId &&
            session.sendDataChannelMessage(encoded)

        val deliveryState = if (sentOverChannel) {
            MessageEntity.DELIVERY_SENT
        } else {
            MessageEntity.DELIVERY_LOCAL_ONLY
        }

        viewModelScope.launch(Dispatchers.IO) {
            val entity = MessageEntity(
                id = messageId,
                peerId = peerId,
                senderId = localPeerId,
                content = trimmed,
                timestampMs = now,
                expiresAtMs = expiresAtMs,
                isOutgoing = true,
                deliveryState = deliveryState
            )
            messageDao.insert(entity)
            peerDao.updateLastMessage(
                peerId = peerId,
                preview = trimmed.take(80),
                timestampMs = now
            )
            if (!sentOverChannel) {
                _statusNote.value = "Saved locally (DataChannel offline until connected)."
            } else {
                _statusNote.value = null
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
        val parsed = runCatching {
            SignalJson.decodeFromString(DataChannelPayload.serializer(), raw)
        }.getOrNull()

        val entity = if (parsed != null) {
            if (parsed.expiresAtMs != null && parsed.expiresAtMs <= now) return
            MessageEntity(
                id = parsed.id,
                peerId = peerId,
                senderId = parsed.senderId,
                content = parsed.text,
                timestampMs = parsed.timestampMs,
                expiresAtMs = parsed.expiresAtMs,
                isOutgoing = false,
                deliveryState = MessageEntity.DELIVERY_SENT
            )
        } else {
            MessageEntity(
                id = UUID.randomUUID().toString(),
                peerId = peerId,
                senderId = peerId,
                content = raw,
                timestampMs = now,
                expiresAtMs = _selectedTtl.value.durationMs?.let { now + it },
                isOutgoing = false,
                deliveryState = MessageEntity.DELIVERY_SENT
            )
        }
        messageDao.insert(entity)
        peerDao.updateLastMessage(
            peerId = peerId,
            preview = entity.content.take(80),
            timestampMs = entity.timestampMs
        )
    }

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
