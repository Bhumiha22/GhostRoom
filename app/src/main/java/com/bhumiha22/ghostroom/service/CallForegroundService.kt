package com.bhumiha22.ghostroom.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.bhumiha22.ghostroom.MainActivity
import com.bhumiha22.ghostroom.R
import com.bhumiha22.ghostroom.data.network.WebRtcSessionHolder

/**
 * Foreground service maintaining encrypted WebRTC voice/video calls across Android 10–17.
 * Dynamically computes allowed foreground service types from runtime permissions to avoid
 * SecurityExceptions on API 34+ when mic or camera access is declined.
 */
class CallForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HANGUP, ACTION_STOP -> {
                WebRtcSessionHolder.current()?.hangup()
                WebRtcSessionHolder.clearAndDispose()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_MUTE -> {
                val session = WebRtcSessionHolder.current()
                if (session != null) {
                    session.setMuted(!session.mediaState.value.isMuted)
                    updateNotification(
                        peerName = intent.getStringExtra(EXTRA_PEER_NAME) ?: session.peerId,
                        video = session.mediaState.value.isCameraEnabled,
                        relayOnly = session.mediaState.value.isRelayOnly,
                        muted = session.mediaState.value.isMuted
                    )
                }
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_RELAY -> {
                val session = WebRtcSessionHolder.current()
                if (session != null) {
                    val nextRelay = !session.mediaState.value.isRelayOnly
                    session.setRelayOnly(nextRelay)
                    updateNotification(
                        peerName = intent.getStringExtra(EXTRA_PEER_NAME) ?: session.peerId,
                        video = session.mediaState.value.isCameraEnabled,
                        relayOnly = nextRelay,
                        muted = session.mediaState.value.isMuted
                    )
                }
                return START_NOT_STICKY
            }

            else -> {
                val peerName = intent?.getStringExtra(EXTRA_PEER_NAME) ?: "Encrypted Peer"
                val video = intent?.getBooleanExtra(EXTRA_VIDEO, false) ?: false
                val relayOnly = intent?.getBooleanExtra(EXTRA_RELAY_ONLY, true) ?: true
                val notification = buildNotification(
                    peerName = peerName,
                    video = video,
                    relayOnly = relayOnly,
                    muted = WebRtcSessionHolder.current()?.mediaState?.value?.isMuted ?: false
                )
                val fgsType = computeForegroundServiceType(video)
                runCatching {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
                }.onFailure {
                    // Fallback to phoneCall type if mic/camera FGS start is rejected by OS state.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        runCatching {
                            ServiceCompat.startForeground(
                                this,
                                NOTIFICATION_ID,
                                notification,
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                            )
                        }
                    }
                }
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun updateNotification(
        peerName: String,
        video: Boolean,
        relayOnly: Boolean,
        muted: Boolean
    ) {
        val notification = buildNotification(peerName, video, relayOnly, muted)
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val canNotify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        if (canNotify) {
            manager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(
        peerName: String,
        video: Boolean,
        relayOnly: Boolean,
        muted: Boolean
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val hangupIntent = Intent(this, CallForegroundService::class.java).apply {
            action = ACTION_HANGUP
        }
        val hangupPending = PendingIntent.getService(
            this,
            1,
            hangupIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val muteIntent = Intent(this, CallForegroundService::class.java).apply {
            action = ACTION_TOGGLE_MUTE
            putExtra(EXTRA_PEER_NAME, peerName)
        }
        val mutePending = PendingIntent.getService(
            this,
            2,
            muteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val modeLabel = buildString {
            append(if (video) "Video call" else "Voice call")
            if (relayOnly) append(" • Relay IP shield")
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setContentTitle(peerName)
            .setContentText(modeLabel)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(contentPending)
            .addAction(0, if (muted) "Unmute" else "Mute", mutePending)
            .addAction(0, "Hang up", hangupPending)
            .build()
    }

    private fun computeForegroundServiceType(videoRequested: Boolean): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
            } else {
                0
            }
        }
        var type = 0
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (hasMic) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (videoRequested && hasCamera) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        if (type == 0) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
        }
        return type
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    companion object {
        const val CHANNEL_ID = "ghostroom_calls"
        const val NOTIFICATION_ID = 4109

        const val ACTION_START = "com.bhumiha22.ghostroom.action.CALL_START"
        const val ACTION_STOP = "com.bhumiha22.ghostroom.action.CALL_STOP"
        const val ACTION_HANGUP = "com.bhumiha22.ghostroom.action.CALL_HANGUP"
        const val ACTION_TOGGLE_MUTE = "com.bhumiha22.ghostroom.action.CALL_TOGGLE_MUTE"
        const val ACTION_TOGGLE_RELAY = "com.bhumiha22.ghostroom.action.CALL_TOGGLE_RELAY"

        const val EXTRA_PEER_NAME = "extra_peer_name"
        const val EXTRA_VIDEO = "extra_video"
        const val EXTRA_RELAY_ONLY = "extra_relay_only"

        fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager =
                    context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val existing = manager.getNotificationChannel(CHANNEL_ID)
                if (existing == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.call_channel_name),
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = context.getString(R.string.call_channel_description)
                        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                        setSound(null, null)
                    }
                    manager.createNotificationChannel(channel)
                }
            }
        }

        fun start(
            context: Context,
            peerName: String,
            video: Boolean,
            relayOnly: Boolean
        ) {
            ensureNotificationChannel(context)
            val intent = Intent(context, CallForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PEER_NAME, peerName)
                putExtra(EXTRA_VIDEO, video)
                putExtra(EXTRA_RELAY_ONLY, relayOnly)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun hangup(context: Context) {
            val intent = Intent(context, CallForegroundService::class.java).apply {
                action = ACTION_HANGUP
            }
            runCatching {
                context.startService(intent)
            }.onFailure {
                WebRtcSessionHolder.current()?.hangup()
                WebRtcSessionHolder.clearAndDispose()
            }
        }
    }
}
