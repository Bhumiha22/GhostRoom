package com.bhumiha22.ghostroom.data.network

import com.bhumiha22.ghostroom.data.crypto.GhostCipher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * Hardened OkHttp WebSocket signaling client:
 * - Strictly enforces `wss://` (fails closed on `ws://` / `http://`)
 * - Restricts TLS cipher suites to modern/restricted TLS 1.2 & 1.3 specs
 * - Wraps Offer/Answer/ICE/Hangup frames in AES-256-GCM ([SignalMessage.Encrypted])
 *   so relays cannot read call metadata.
 * - Fires [onConnected] callback immediately upon WebSocket open so [WebRtcSession] sends `Join`.
 */
class SignalingClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.RESTRICTED_TLS, ConnectionSpec.MODERN_TLS))
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
) {
    enum class ConnectionState {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        ERROR
    }

    private val _incoming = MutableSharedFlow<SignalMessage>(extraBufferCapacity = 64)
    val incoming: SharedFlow<SignalMessage> = _incoming.asSharedFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var signalingKey: ByteArray? = null

    @Volatile
    private var onOpenCallback: (() -> Unit)? = null

    fun setEncryptionKey(key: ByteArray?) {
        val old = signalingKey
        signalingKey = key?.copyOf()
        GhostCipher.zeroize(old)
    }

    fun setOnOpenListener(listener: (() -> Unit)?) {
        onOpenCallback = listener
    }

    fun connect(url: String, roomId: String) {
        val preservedKey = signalingKey?.copyOf()
        val preservedListener = onOpenCallback
        disconnect()
        signalingKey = preservedKey
        onOpenCallback = preservedListener

        val trimmedUrl = url.trim()
        if (!trimmedUrl.startsWith("wss://") || isPlaceholderUrl(trimmedUrl)) {
            _connectionState.value = ConnectionState.ERROR
            return
        }
        _connectionState.value = ConnectionState.CONNECTING
        val separator = if (trimmedUrl.contains("?")) "&" else "?"
        val targetUrl = "$trimmedUrl${separator}room=$roomId"

        val request = try {
            Request.Builder().url(targetUrl).build()
        } catch (_: IllegalArgumentException) {
            _connectionState.value = ConnectionState.ERROR
            return
        }

        webSocket = httpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    _connectionState.value = ConnectionState.CONNECTED
                    onOpenCallback?.invoke()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val decoded = runCatching {
                        SignalJson.decodeFromString(SignalMessage.serializer(), text)
                    }.getOrNull() ?: return

                    val unwrapped = when (decoded) {
                        is SignalMessage.Encrypted -> decryptEnvelope(decoded)
                        else -> decoded
                    } ?: return

                    _incoming.tryEmit(unwrapped)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    _connectionState.value = ConnectionState.ERROR
                }
            }
        )
    }

    fun send(message: SignalMessage): Boolean {
        val socket = webSocket ?: return false
        val key = signalingKey
        val wireMessage = if (key != null && message !is SignalMessage.Encrypted && message !is SignalMessage.Join) {
            runCatching {
                val innerJson = SignalJson.encodeToString(SignalMessage.serializer(), message)
                val aad = "${message.roomId}|${message.senderId}".toByteArray(Charsets.UTF_8)
                val env = GhostCipher.encryptAesGcm(key, innerJson.toByteArray(Charsets.UTF_8), aad)
                SignalMessage.Encrypted(
                    roomId = message.roomId,
                    senderId = message.senderId,
                    envelope = env
                )
            }.getOrElse { return false }
        } else {
            message
        }

        val encoded = runCatching {
            SignalJson.encodeToString(SignalMessage.serializer(), wireMessage)
        }.getOrNull() ?: return false
        return socket.send(encoded)
    }

    fun disconnect() {
        runCatching { webSocket?.close(1000, "closed") }
        webSocket = null
        val old = signalingKey
        signalingKey = null
        GhostCipher.zeroize(old)
        onOpenCallback = null
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    private fun decryptEnvelope(wrapped: SignalMessage.Encrypted): SignalMessage? {
        val key = signalingKey ?: return null
        return runCatching {
            val aad = "${wrapped.roomId}|${wrapped.senderId}".toByteArray(Charsets.UTF_8)
            val plaintext = GhostCipher.decryptAesGcm(key, wrapped.envelope, aad)
            val inner = String(plaintext, Charsets.UTF_8)
            GhostCipher.zeroize(plaintext)
            SignalJson.decodeFromString(SignalMessage.serializer(), inner)
        }.getOrNull()
    }

    companion object {
        fun isPlaceholderUrl(url: String): Boolean =
            url.isBlank() || url.contains(".local/") || url.endsWith(".local")
    }
}
