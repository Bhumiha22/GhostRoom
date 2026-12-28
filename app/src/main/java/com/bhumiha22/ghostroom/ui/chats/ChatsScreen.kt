package com.bhumiha22.ghostroom.ui.chats

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bhumiha22.ghostroom.BuildConfig
import com.bhumiha22.ghostroom.data.crypto.KeyVerificationStatus
import com.bhumiha22.ghostroom.data.crypto.KeyWipe
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import com.bhumiha22.ghostroom.data.local.GhostDatabase
import com.bhumiha22.ghostroom.data.local.PeerEntity
import com.bhumiha22.ghostroom.data.network.AppUpdateInfo
import com.bhumiha22.ghostroom.data.network.AppUpdater
import com.bhumiha22.ghostroom.data.network.SignalingClient
import com.bhumiha22.ghostroom.data.network.UpdateCheckResult
import com.bhumiha22.ghostroom.ui.settings.SecurityAndRelayDialog
import com.bhumiha22.ghostroom.ui.theme.GhostAmber
import com.bhumiha22.ghostroom.ui.theme.GhostAmberContainer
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatsScreen(
    onOpenChat: (String) -> Unit,
    onStartCall: (peerId: String, isVideo: Boolean) -> Unit,
    onOpenPair: () -> Unit,
    onLock: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val peerDao = remember(context) { GhostDatabase.getInstance(context).peerDao() }
    val peers by peerDao.observeAll().collectAsState(initial = emptyList())

    var showSecurityDialog by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var updateStatusText by remember { mutableStateOf<String?>(null) }
    var serverConfigured by remember(context) {
        mutableStateOf(SignalingClient.isLiveRelayUrl(KeystoreManager.getSignalingUrl(context)))
    }

    LaunchedEffect(Unit) {
        AppUpdater.cleanupOldDownloads(context)
        when (val result = AppUpdater.checkForUpdate()) {
            is UpdateCheckResult.Available -> availableUpdate = result.info
            else -> Unit
        }
    }

    if (showUpdateDialog && availableUpdate != null) {
        AppUpdateDialog(
            info = availableUpdate!!,
            onDismiss = { showUpdateDialog = false }
        )
    }

    if (showSecurityDialog) {
        SecurityAndRelayDialog(
            currentVersion = BuildConfig.VERSION_NAME,
            updateStatusText = updateStatusText,
            onCheckUpdate = {
                updateStatusText = "Checking GitHub Releases…"
                scope.launch {
                    when (val result = AppUpdater.checkForUpdate()) {
                        is UpdateCheckResult.Available -> {
                            availableUpdate = result.info
                            updateStatusText = "Update v${result.info.versionName} available!"
                            showSecurityDialog = false
                            showUpdateDialog = true
                        }
                        UpdateCheckResult.UpToDate -> {
                            updateStatusText = "You are on the latest version (v${BuildConfig.VERSION_NAME})."
                        }
                        is UpdateCheckResult.Error -> {
                            updateStatusText = result.message
                        }
                    }
                }
            },
            onSaved = {
                serverConfigured = SignalingClient.isLiveRelayUrl(KeystoreManager.getSignalingUrl(context))
            },
            onDismiss = {
                serverConfigured = SignalingClient.isLiveRelayUrl(KeystoreManager.getSignalingUrl(context))
                updateStatusText = null
                showSecurityDialog = false
            },
            onPanicWipe = {
                showSecurityDialog = false
                scope.launch {
                    withContext(Dispatchers.IO) { KeyWipe.wipeAll(context) }
                    onLock()
                }
            }
        )
    }

    Scaffold(
        containerColor = GhostBg,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = GhostBg,
                        titleContentColor = GhostTextPrimary
                    ),
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { showSecurityDialog = true }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = "Security status & settings",
                                tint = GhostEmerald,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("GhostRoom", style = MaterialTheme.typography.titleLarge)
                                Text(
                                    text = "v${BuildConfig.VERSION_NAME} • E2EE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = GhostEmerald
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { showSecurityDialog = true }) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = "Server, security & updates",
                                tint = if (serverConfigured) GhostTextSecondary else GhostAmber
                            )
                        }
                        IconButton(onClick = onOpenPair) {
                            Icon(
                                imageVector = Icons.Rounded.QrCode2,
                                contentDescription = "Share link or pair peer",
                                tint = GhostEmerald
                            )
                        }
                        IconButton(onClick = onLock) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "Lock vault",
                                tint = GhostTextSecondary
                            )
                        }
                    }
                )

                // Prominent signaling server status banner right on ChatsScreen
                Surface(
                    color = if (serverConfigured) GhostEmeraldContainer.copy(alpha = 0.55f) else GhostAmberContainer,
                    border = BorderStroke(
                        1.dp,
                        if (serverConfigured) GhostEmerald.copy(alpha = 0.45f) else GhostAmber.copy(alpha = 0.65f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { showSecurityDialog = true }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (serverConfigured) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                            contentDescription = null,
                            tint = if (serverConfigured) GhostEmerald else GhostAmber,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (serverConfigured) {
                                    "Relay Server Configured"
                                } else {
                                    "Signaling Server Not Set"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = if (serverConfigured) GhostEmerald else GhostAmber,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (serverConfigured) {
                                    "Tap to test connection, TURN relay, or updates"
                                } else {
                                    "Add your wss:// relay URL to connect chats & calls"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = GhostTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = if (serverConfigured) "TEST" else "SET UP",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (serverConfigured) GhostEmerald else GhostAmber,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Automatic in-app update banner whenever a newer GitHub Release exists
                AnimatedVisibility(visible = availableUpdate != null) {
                    val info = availableUpdate
                    Surface(
                        color = GhostEmeraldContainer,
                        border = BorderStroke(1.dp, GhostEmerald.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showUpdateDialog = true }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                tint = GhostEmerald,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Update Available: v${info?.versionName.orEmpty()}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = GhostEmerald,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Tap to download & install from GitHub Releases",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = GhostTextPrimary
                                )
                            }
                            Text(
                                text = "UPDATE",
                                style = MaterialTheme.typography.labelMedium,
                                color = GhostEmerald,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onOpenPair,
                containerColor = GhostEmerald,
                contentColor = GhostBg,
                shape = RoundedCornerShape(16.dp),
                icon = {
                    Icon(imageVector = Icons.Rounded.QrCode2, contentDescription = null)
                },
                text = { Text("Pair Peer", fontWeight = FontWeight.SemiBold) }
            )
        }
    ) { innerPadding ->
        if (peers.isEmpty()) {
            EmptyPeersState(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                onOpenPair = onOpenPair
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(peers, key = { it.peerId }) { peer ->
                    val decryptedPreview = remember(peer.peerId, peer.lastMessagePreview) {
                        peer.lastMessagePreview?.let { stored ->
                            KeystoreManager.decryptLocalString(context, stored, "preview|${peer.peerId}")
                        }
                    }
                    PeerRowCard(
                        peer = peer,
                        previewText = decryptedPreview,
                        onOpen = { onOpenChat(peer.peerId) },
                        onAudioCall = { onStartCall(peer.peerId, false) },
                        onVideoCall = { onStartCall(peer.peerId, true) }
                    )
                }
            }
        }
    }
}

@Composable
private fun AppUpdateDialog(
    info: AppUpdateInfo,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var permissionHint by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!downloading) onDismiss() },
        containerColor = GhostSurfaceElevated,
        icon = {
            Icon(
                imageVector = Icons.Rounded.SystemUpdate,
                contentDescription = null,
                tint = GhostEmerald,
                modifier = Modifier.size(30.dp)
            )
        },
        title = {
            Text(
                text = "GhostRoom v${info.versionName} Available",
                color = GhostTextPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val sizeMb = info.apkSizeBytes / (1024f * 1024f)
                Text(
                    text = "Installed: v${BuildConfig.VERSION_NAME} → New: v${info.versionName} (${"%.1f".format(sizeMb)} MB)",
                    style = MaterialTheme.typography.labelMedium,
                    color = GhostEmerald
                )
                if (info.releaseNotes.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = GhostBg,
                        border = BorderStroke(1.dp, GhostOutline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = info.releaseNotes.take(600),
                            style = MaterialTheme.typography.bodyMedium,
                            color = GhostTextSecondary,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                if (downloading) {
                    LinearProgressIndicator(
                        progress = { progress },
                        color = GhostEmerald,
                        trackColor = GhostOutline,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Downloading… ${(progress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = GhostTextSecondary
                    )
                }
                if (permissionHint) {
                    Text(
                        text = "Enable \"Allow from this source\" in the screen that opened, then tap Install Again.",
                        style = MaterialTheme.typography.labelSmall,
                        color = GhostAmber
                    )
                }
                if (errorMsg != null) {
                    Text(
                        text = errorMsg!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = GhostDanger
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !downloading,
                onClick = {
                    val existing = downloadedApk
                    if (existing != null && existing.exists()) {
                        permissionHint = !AppUpdater.launchInstall(context, existing)
                        return@Button
                    }
                    downloading = true
                    errorMsg = null
                    permissionHint = false
                    scope.launch {
                        val result = AppUpdater.downloadUpdateApk(context, info) { p ->
                            progress = p
                        }
                        downloading = false
                        result.onSuccess { apk ->
                            downloadedApk = apk
                            permissionHint = !AppUpdater.launchInstall(context, apk)
                        }.onFailure { err ->
                            errorMsg = err.message ?: "Download failed."
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = GhostEmerald,
                    contentColor = GhostBg
                )
            ) {
                Text(
                    text = when {
                        downloading -> "Downloading…"
                        downloadedApk != null -> "Install Again"
                        else -> "Download & Install"
                    },
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !downloading, onClick = onDismiss) {
                Text("Later", color = GhostTextSecondary)
            }
        }
    )
}

@Composable
private fun PeerRowCard(
    peer: PeerEntity,
    previewText: String?,
    onOpen: () -> Unit,
    onAudioCall: () -> Unit,
    onVideoCall: () -> Unit
) {
    val status = peer.parsedKeyStatus()
    val timeText = remember(peer.lastMessageAtMs) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(peer.lastMessageAtMs))
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = GhostSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (status == KeyVerificationStatus.CHANGED) GhostAmber.copy(alpha = 0.6f) else GhostOutline
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(
                        when (status) {
                            KeyVerificationStatus.VERIFIED -> GhostEmeraldContainer
                            KeyVerificationStatus.CHANGED -> GhostAmberContainer
                            KeyVerificationStatus.UNVERIFIED -> GhostSurfaceElevated
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = peer.displayName.take(2).uppercase(),
                    style = MaterialTheme.typography.titleMedium,
                    color = when (status) {
                        KeyVerificationStatus.VERIFIED -> GhostEmerald
                        KeyVerificationStatus.CHANGED -> GhostAmber
                        KeyVerificationStatus.UNVERIFIED -> GhostTextPrimary
                    }
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = peer.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    when (status) {
                        KeyVerificationStatus.VERIFIED -> Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = "Verified",
                            tint = GhostEmerald,
                            modifier = Modifier.size(16.dp)
                        )
                        KeyVerificationStatus.CHANGED -> Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = "Key changed",
                            tint = GhostAmber,
                            modifier = Modifier.size(16.dp)
                        )
                        KeyVerificationStatus.UNVERIFIED -> Unit
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = when {
                        status == KeyVerificationStatus.CHANGED -> "Identity key changed — verify before trusting"
                        !previewText.isNullOrBlank() -> previewText
                        else -> "Room ${peer.roomId}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (status == KeyVerificationStatus.CHANGED) GhostAmber else GhostTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall
                )
            }
            IconButton(onClick = onAudioCall) {
                Icon(
                    imageVector = Icons.Rounded.Call,
                    contentDescription = "Audio call",
                    tint = GhostTextSecondary
                )
            }
            IconButton(onClick = onVideoCall) {
                Icon(
                    imageVector = Icons.Rounded.Videocam,
                    contentDescription = "Video call",
                    tint = GhostEmerald
                )
            }
        }
    }
}

@Composable
private fun EmptyPeersState(
    modifier: Modifier = Modifier,
    onOpenPair: () -> Unit
) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(GhostSurfaceElevated)
                .clickable(onClick = onOpenPair),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.QrCode2,
                contentDescription = null,
                tint = GhostEmerald,
                modifier = Modifier.size(34.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "No paired rooms yet",
            style = MaterialTheme.typography.titleLarge
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Share your short GhostRoom link or scan a QR code to start encrypted chats and HD calls.",
            style = MaterialTheme.typography.bodyMedium,
            color = GhostTextMuted
        )
    }
}
