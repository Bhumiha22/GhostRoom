package com.bhumiha22.ghostroom.ui.call

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bhumiha22.ghostroom.BuildConfig
import com.bhumiha22.ghostroom.data.local.CrashReporter
import com.bhumiha22.ghostroom.data.network.CallConnectionStatus
import com.bhumiha22.ghostroom.ui.settings.SecurityAndRelayDialog
import com.bhumiha22.ghostroom.ui.theme.GhostAmber
import com.bhumiha22.ghostroom.ui.theme.GhostBg
import com.bhumiha22.ghostroom.ui.theme.GhostDanger
import com.bhumiha22.ghostroom.ui.theme.GhostEmerald
import com.bhumiha22.ghostroom.ui.theme.GhostEmeraldContainer
import com.bhumiha22.ghostroom.ui.theme.GhostOutline
import com.bhumiha22.ghostroom.ui.theme.GhostSurface
import com.bhumiha22.ghostroom.ui.theme.GhostSurfaceElevated
import com.bhumiha22.ghostroom.ui.theme.GhostTextMuted
import com.bhumiha22.ghostroom.ui.theme.GhostTextPrimary
import com.bhumiha22.ghostroom.ui.theme.GhostTextSecondary
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen encrypted WebRTC call UI.
 * Collects [CallViewModel.mediaState] (sourced from `WebRtcSessionHolder.current()?.mediaState`),
 * embeds remote and local [SurfaceViewRenderer] via [AndroidView] with crash-safe EGL/sink
 * disposal, guards `CAMERA` and `POST_NOTIFICATIONS` (API 33+) permissions, surfaces clear
 * error/server-setup recovery actions instead of crashing, and wires hangup to
 * `CallForegroundService`.
 */
@Composable
fun CallScreen(
    peerId: String,
    initialVideo: Boolean,
    onCallEnded: () -> Unit
) {
    val context = LocalContext.current
    val viewModel: CallViewModel = viewModel(
        key = "call_$peerId",
        factory = CallViewModel.Factory(context, peerId)
    )
    val mediaState by viewModel.mediaState.collectAsState()
    val peerName by viewModel.peerDisplayName.collectAsState()
    val serverMissing by viewModel.serverMissing.collectAsState()

    var pendingCameraEnable by remember { mutableStateOf(false) }
    var isEnding by remember { mutableStateOf(false) }
    var showServerDialog by remember { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && pendingCameraEnable) {
            viewModel.setCameraEnabled(true)
        }
        pendingCameraEnable = false
    }

    val initialPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val cameraGranted = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        viewModel.ensureSessionStarted(
            context = context,
            initialVideoEnabled = initialVideo && cameraGranted
        )
    }

    if (showServerDialog) {
        SecurityAndRelayDialog(
            currentVersion = BuildConfig.VERSION_NAME,
            onSaved = {
                val cameraGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
                viewModel.ensureSessionStarted(
                    context = context,
                    initialVideoEnabled = initialVideo && cameraGranted,
                    forceRetry = true
                )
            },
            onDismiss = { showServerDialog = false }
        )
    }

    // Request runtime permissions cleanly before starting the foreground service / WebRTC session.
    LaunchedEffect(peerId) {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (initialVideo && ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.CAMERA
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }

        if (needed.isNotEmpty()) {
            initialPermissionsLauncher.launch(needed.toTypedArray())
        } else {
            viewModel.ensureSessionStarted(context = context, initialVideoEnabled = initialVideo)
        }
    }

    val eglContext = if (isEnding) null else mediaState.eglBaseContext
    val avatarInitials = peerName.trim().take(2).uppercase().ifBlank { "GR" }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GhostBg)
    ) {
        // Remote video SurfaceViewRenderer (or dark encrypted avatar fallback when idle/audio-only)
        if (eglContext != null && mediaState.remoteVideoTrack != null) {
            WebRtcSurfaceRenderer(
                eglBaseContext = eglContext,
                videoTrack = mediaState.remoteVideoTrack,
                mirror = false,
                isOverlay = false,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xFF0E151E), GhostBg)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 28.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(112.dp)
                            .clip(CircleShape)
                            .background(GhostEmeraldContainer)
                            .border(2.dp, GhostEmerald.copy(alpha = 0.4f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = avatarInitials,
                            style = MaterialTheme.typography.headlineMedium,
                            color = GhostEmerald
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Text(
                        text = peerName,
                        style = MaterialTheme.typography.headlineMedium,
                        color = GhostTextPrimary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = when (mediaState.status) {
                            CallConnectionStatus.IDLE -> "Ready"
                            CallConnectionStatus.CONNECTING -> "Establishing DTLS-SRTP…"
                            CallConnectionStatus.CONNECTED -> formatCallDuration(mediaState.callDurationSeconds)
                            CallConnectionStatus.RECONNECTING -> "Reconnecting relay…"
                            CallConnectionStatus.ENDED -> "Call ended"
                            CallConnectionStatus.FAILED -> if (serverMissing) "Server not configured" else "Unable to start call"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = when (mediaState.status) {
                            CallConnectionStatus.CONNECTED -> GhostEmerald
                            CallConnectionStatus.FAILED -> GhostAmber
                            else -> GhostTextSecondary
                        }
                    )

                    if (mediaState.status == CallConnectionStatus.FAILED) {
                        Spacer(Modifier.height(16.dp))
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = GhostSurfaceElevated,
                            border = BorderStroke(1.dp, GhostAmber.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = mediaState.statusMessage ?: "Call could not be initialized on this device.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = GhostTextPrimary,
                                    textAlign = TextAlign.Center
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(
                                        onClick = { showServerDialog = true },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = GhostEmerald,
                                            contentColor = GhostBg
                                        )
                                    ) {
                                        Text(
                                            text = if (serverMissing) "Set Server URL" else "Server / Error Info",
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    if (!serverMissing) {
                                        OutlinedButton(
                                            onClick = {
                                                val cameraGranted = ContextCompat.checkSelfPermission(
                                                    context,
                                                    Manifest.permission.CAMERA
                                                ) == PackageManager.PERMISSION_GRANTED
                                                viewModel.ensureSessionStarted(
                                                    context = context,
                                                    initialVideoEnabled = initialVideo && cameraGranted,
                                                    forceRetry = true
                                                )
                                            },
                                            border = BorderStroke(1.dp, GhostOutline)
                                        ) {
                                            Text("Retry", color = GhostTextPrimary)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Top overlay status bar with relay-only IP shield pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = peerName,
                    style = MaterialTheme.typography.titleMedium,
                    color = GhostTextPrimary
                )
                Text(
                    text = mediaState.frameEncryptionStatus,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (mediaState.isFrameEncryptionActive) GhostEmerald else GhostAmber
                )
                Text(
                    text = mediaState.statusMessage ?: mediaState.status.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = GhostTextSecondary
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (mediaState.isRelayOnly) GhostEmeraldContainer else GhostSurfaceElevated,
                border = BorderStroke(
                    1.dp,
                    if (mediaState.isRelayOnly) GhostEmerald.copy(alpha = 0.6f) else GhostAmber.copy(alpha = 0.6f)
                ),
                modifier = Modifier.clickable { viewModel.toggleRelayOnly() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = if (mediaState.isRelayOnly) GhostEmerald else GhostAmber,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (mediaState.isRelayOnly) "Relay Only" else "Direct P2P",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (mediaState.isRelayOnly) GhostEmerald else GhostAmber,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Local PiP SurfaceViewRenderer when camera active and EGL context is live
        if (eglContext != null && mediaState.isCameraEnabled && mediaState.localVideoTrack != null) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = GhostSurface,
                border = BorderStroke(1.dp, GhostOutline),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .safeDrawingPadding()
                    .padding(end = 16.dp, bottom = 128.dp)
                    .size(width = 112.dp, height = 156.dp)
            ) {
                WebRtcSurfaceRenderer(
                    eglBaseContext = eglContext,
                    videoTrack = mediaState.localVideoTrack,
                    mirror = mediaState.isFrontCamera,
                    isOverlay = true,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Bottom floating call control dock
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = GhostSurface.copy(alpha = 0.92f),
            border = BorderStroke(1.dp, GhostOutline),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = 20.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CallControlButton(
                    icon = if (mediaState.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    contentDescription = if (mediaState.isMuted) "Unmute" else "Mute",
                    active = mediaState.isMuted,
                    onClick = { viewModel.toggleMute() }
                )

                CallControlButton(
                    icon = if (mediaState.isCameraEnabled) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                    contentDescription = if (mediaState.isCameraEnabled) "Disable camera" else "Enable camera",
                    active = mediaState.isCameraEnabled,
                    activeColor = GhostEmerald,
                    onClick = {
                        if (mediaState.isCameraEnabled) {
                            viewModel.setCameraEnabled(false)
                        } else {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.CAMERA
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                viewModel.setCameraEnabled(true)
                            } else {
                                pendingCameraEnable = true
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                        }
                    }
                )

                CallControlButton(
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = if (mediaState.isSpeakerOn) "Use earpiece" else "Use speaker",
                    active = mediaState.isSpeakerOn,
                    activeColor = GhostEmerald,
                    onClick = { viewModel.toggleSpeaker() }
                )

                CallControlButton(
                    icon = Icons.Rounded.Cameraswitch,
                    contentDescription = "Switch camera",
                    enabled = mediaState.isCameraEnabled,
                    onClick = { viewModel.switchCamera() }
                )

                CallControlButton(
                    icon = Icons.Rounded.Security,
                    contentDescription = "Toggle relay-only IP shield",
                    active = mediaState.isRelayOnly,
                    activeColor = GhostEmerald,
                    onClick = { viewModel.toggleRelayOnly() }
                )

                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(GhostDanger)
                        .clickable {
                            if (!isEnding) {
                                isEnding = true
                                viewModel.hangup(context)
                                onCallEnded()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CallEnd,
                        contentDescription = "Hang up",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CallControlButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean = false,
    enabled: Boolean = true,
    activeColor: Color = GhostAmber,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(
                if (active) activeColor.copy(alpha = 0.2f) else GhostSurfaceElevated
            )
            .border(
                1.dp,
                if (active) activeColor.copy(alpha = 0.6f) else GhostOutline,
                CircleShape
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = when {
                !enabled -> GhostTextMuted
                active -> activeColor
                else -> GhostTextPrimary
            },
            modifier = Modifier.size(22.dp)
        )
    }
}

/**
 * Crash-safe wrapper around WebRTC [SurfaceViewRenderer].
 * Guards EGL initialization and double-release, detaches [videoTrack] sinks cleanly before
 * releasing the native surface, and degrades gracefully instead of crashing if EGL init fails.
 */
@Composable
private fun WebRtcSurfaceRenderer(
    eglBaseContext: EglBase.Context,
    videoTrack: VideoTrack?,
    mirror: Boolean,
    isOverlay: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val released = remember(eglBaseContext) { AtomicBoolean(false) }

    val renderer = remember(context, eglBaseContext) {
        runCatching {
            SurfaceViewRenderer(context).apply {
                init(eglBaseContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                setEnableHardwareScaler(true)
                setMirror(mirror)
                if (isOverlay) {
                    setZOrderMediaOverlay(true)
                }
            }
        }.onFailure { err ->
            CrashReporter.recordHandledError(context, "CallScreen.surfaceInit", err)
        }.getOrNull()
    } ?: return

    DisposableEffect(renderer, mirror) {
        if (!released.get()) {
            runCatching { renderer.setMirror(mirror) }
        }
        onDispose { }
    }

    DisposableEffect(renderer, videoTrack) {
        if (!released.get()) {
            runCatching { videoTrack?.addSink(renderer) }
        }
        onDispose {
            runCatching { videoTrack?.removeSink(renderer) }
        }
    }

    DisposableEffect(renderer) {
        onDispose {
            if (released.compareAndSet(false, true)) {
                runCatching { renderer.clearImage() }
                runCatching { renderer.release() }
            }
        }
    }

    AndroidView(
        factory = { renderer },
        modifier = modifier
    )
}

private fun formatCallDuration(totalSeconds: Long): String {
    val mins = totalSeconds / 60L
    val secs = totalSeconds % 60L
    return "%02d:%02d".format(mins, secs)
}
