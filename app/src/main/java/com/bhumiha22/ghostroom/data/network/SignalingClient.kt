package com.bhumiha22.ghostroom.data.network

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * OkHttp WebSocket signaling client exchanging typed [SignalMessage] frames.
 */
class SignalingClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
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

    fun connect(url: String, roomId: String) {
        disconnect()
        _connectionState.value = ConnectionState.CONNECTING
        val separator = if (url.contains("?")) "&" else "?"
        val targetUrl = "${url.trim()}${separator}room=$roomId"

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
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    runCatching {
                        SignalJson.decodeFromString(SignalMessage.serializer(), text)
                    }.onSuccess { message ->
                        _incoming.tryEmit(message)
                    }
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
        val encoded = runCatching {
            SignalJson.encodeToString(SignalMessage.serializer(), message)
        }.getOrNull() ?: return false
        return socket.send(encoded)
    }

    fun disconnect() {
        runCatching {
            webSocket?.close(1000, "closed")
        }
        webSocket = null
        _connectionState.value = ConnectionState.DISCONNECTED
    }
}
