package com.bhumiha22.ghostroom.ui.chats

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bhumiha22.ghostroom.data.crypto.KeyVerificationStatus
import com.bhumiha22.ghostroom.data.crypto.KeyWipe
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import com.bhumiha22.ghostroom.data.crypto.TurnConfig
import com.bhumiha22.ghostroom.data.local.GhostDatabase
import com.bhumiha22.ghostroom.data.local.PeerEntity
import com.bhumiha22.ghostroom.ui.theme.GhostAmber
import com.bhumiha22.ghostroom.ui.theme.GhostAmberContainer
import com.bhumiha22.ghostroom.ui.theme.GhostBg
import com.bhumiha22.ghostroom.ui.theme.GhostDanger
import com.bhumiha22.ghostroom.ui.theme.GhostDangerContainer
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

    if (showSecurityDialog) {
        SecurityAndRelayDialog(
            onDismiss = { showSecurityDialog = false },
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
                                text = "E2EE • Local Vault • Tap for security",
                                style = MaterialTheme.typography.labelSmall,
                                color = GhostEmerald
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenPair) {
                        Icon(
                            imageVector = Icons.Rounded.QrCode2,
                            contentDescription = "Pair peer",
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
private fun SecurityAndRelayDialog(
    onDismiss: () -> Unit,
    onPanicWipe: () -> Unit
) {
    val context = LocalContext.current
    val hardwareLabel = remember(context) { KeystoreManager.getSecurityHardwareLabel(context) }
    var displayName by remember { mutableStateOf(KeystoreManager.getLocalDisplayName(context)) }
    var signalingUrl by remember { mutableStateOf(KeystoreManager.getSignalingUrl(context)) }
    val existingTurn = remember(context) { KeystoreManager.getTurnConfig(context) }
    var turnUrl by remember { mutableStateOf(existingTurn.url) }
    var turnUser by remember { mutableStateOf(existingTurn.username) }
    var turnPass by remember { mutableStateOf(existingTurn.credential) }
    var autoLockSec by remember { mutableIntStateOf(KeystoreManager.getAutoLockTimeoutSeconds(context)) }
    var autoWipe by remember { mutableStateOf(KeystoreManager.isAutoWipeEnabled(context)) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var confirmWipe by remember { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = GhostEmerald,
        unfocusedBorderColor = GhostOutline,
        focusedTextColor = GhostTextPrimary,
        unfocusedTextColor = GhostTextPrimary,
        cursorColor = GhostEmerald,
        focusedContainerColor = GhostBg,
        unfocusedContainerColor = GhostBg
    )

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            containerColor = GhostSurfaceElevated,
            title = { Text("Destroy Vault Permanently?", color = GhostDanger) },
            text = {
                Text(
                    "This immediately overwrites and deletes the SQLCipher database, WAL/SHM files, AndroidKeyStore keys, and all local preferences.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = GhostTextPrimary
                )
            },
            confirmButton = {
                Button(
                    onClick = onPanicWipe,
                    colors = ButtonDefaults.buttonColors(containerColor = GhostDanger)
                ) {
                    Text("Wipe Everything")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmWipe = false }) {
                    Text("Cancel", color = GhostTextSecondary)
                }
            }
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = GhostSurfaceElevated,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = GhostEmerald
            )
        },
        title = { Text("Security & Relay Settings", color = GhostTextPrimary) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = GhostEmeraldContainer,
                    border = BorderStroke(1.dp, GhostEmerald.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text("Active Encryption Stack", style = MaterialTheme.typography.labelLarge, color = GhostEmerald)
                        Text("• Keystore: $hardwareLabel", style = MaterialTheme.typography.labelSmall, color = GhostTextPrimary)
                        Text("• Storage: SQLCipher 4 + secure_delete + AES-256-GCM envelope", style = MaterialTheme.typography.labelSmall, color = GhostTextPrimary)
                        Text("• Chat: Ephemeral P-256 ECDH + HKDF-SHA256 + AES-256-GCM", style = MaterialTheme.typography.labelSmall, color = GhostTextPrimary)
                        Text("• Calls: FrameCryptor AES-GCM + DTLS-SRTP + Enc RTP headers", style = MaterialTheme.typography.labelSmall, color = GhostTextPrimary)
                        Text("• Network: TLS wss:// enforced • Cleartext blocked", style = MaterialTheme.typography.labelSmall, color = GhostTextPrimary)
                    }
                }

                OutlinedTextField(
                    value = displayName,
                    onValueChange = { if (it.length <= 32) displayName = it },
                    label = { Text("Your Name") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Auto-Lock Timeout", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(0 to "Now", 30 to "30s", 120 to "2m", 300 to "5m").forEach { (sec, label) ->
                        FilterChip(
                            selected = autoLockSec == sec,
                            onClick = { autoLockSec = sec },
                            label = { Text(label, fontFamily = FontFamily.Monospace) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = GhostEmeraldContainer,
                                selectedLabelColor = GhostEmerald
                            )
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Auto-wipe after 10 wrong PINs", style = MaterialTheme.typography.bodyMedium, color = GhostTextPrimary)
                    Switch(
                        checked = autoWipe,
                        onCheckedChange = { autoWipe = it },
                        colors = SwitchDefaults.colors(checkedThumbColor = GhostBg, checkedTrackColor = GhostDanger)
                    )
                }

                OutlinedTextField(
                    value = signalingUrl,
                    onValueChange = { signalingUrl = it; errorMsg = null },
                    label = { Text("Signaling URL (wss:// only)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = turnUrl,
                    onValueChange = { turnUrl = it; errorMsg = null },
                    label = { Text("TURN Relay (turns:/turn:)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                if (turnUrl.isNotBlank()) {
                    OutlinedTextField(
                        value = turnUser,
                        onValueChange = { turnUser = it },
                        label = { Text("TURN Username") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = turnPass,
                        onValueChange = { turnPass = it },
                        label = { Text("TURN Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (errorMsg != null) {
                    Text(errorMsg!!, style = MaterialTheme.typography.labelSmall, color = GhostDanger)
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = GhostDangerContainer,
                    border = BorderStroke(1.dp, GhostDanger.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { confirmWipe = true }
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Rounded.DeleteForever, contentDescription = null, tint = GhostDanger, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Panic Wipe Keys & DB Now", color = GhostDanger, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val outcome = runCatching {
                        if (displayName.isNotBlank()) {
                            KeystoreManager.setLocalDisplayName(context, displayName)
                        }
                        KeystoreManager.setSignalingUrl(context, signalingUrl)
                        KeystoreManager.setTurnConfig(
                            context,
                            TurnConfig(url = turnUrl, username = turnUser, credential = turnPass)
                        )
                        KeystoreManager.setAutoLockTimeoutSeconds(context, autoLockSec)
                        KeystoreManager.setAutoWipeEnabled(context, autoWipe)
                    }
                    outcome.onSuccess { onDismiss() }
                        .onFailure { errorMsg = it.message ?: "Invalid server settings." }
                },
                colors = ButtonDefaults.buttonColors(containerColor = GhostEmerald, contentColor = GhostBg)
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = GhostTextSecondary)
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
            text = "Exchange QR safety invites to start an encrypted P2P chat or FrameCryptor call.",
            style = MaterialTheme.typography.bodyMedium,
            color = GhostTextMuted
        )
    }
}
