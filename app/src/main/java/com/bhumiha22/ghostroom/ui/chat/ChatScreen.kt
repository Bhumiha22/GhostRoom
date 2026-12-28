package com.bhumiha22.ghostroom.ui.chat

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bhumiha22.ghostroom.BuildConfig
import com.bhumiha22.ghostroom.data.crypto.KeyVerificationStatus
import com.bhumiha22.ghostroom.data.local.MessageEntity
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1-on-1 encrypted chat screen with disappearing-message TTL selector, WebRTC DataChannel
 * send hook, and prominent top banner if the peer's identity fingerprint changed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    peerId: String,
    onBack: () -> Unit,
    onVerifyPeer: () -> Unit,
    onStartCall: (isVideo: Boolean) -> Unit
) {
    val context = LocalContext.current
    val viewModel: ChatViewModel = viewModel(
        key = "chat_$peerId",
        factory = ChatViewModel.Factory(context, peerId)
    )
    val state by viewModel.uiState.collectAsState()
    val listState = rememberLazyListState()
    var composerText by remember { mutableStateOf("") }
    var showTtlRow by remember { mutableStateOf(false) }
    var showServerDialog by remember { mutableStateOf(false) }

    if (showServerDialog) {
        SecurityAndRelayDialog(
            currentVersion = BuildConfig.VERSION_NAME,
            onSaved = { viewModel.ensureChatSessionConnected(forceReconnect = true) },
            onDismiss = { showServerDialog = false }
        )
    }

    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    val peerTitle = state.peer?.displayName ?: peerId
    val keyStatus = state.peer?.parsedKeyStatus() ?: KeyVerificationStatus.UNVERIFIED

    Scaffold(
        containerColor = GhostBg,
        modifier = Modifier.imePadding(),
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = GhostSurface,
                        titleContentColor = GhostTextPrimary
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back",
                                tint = GhostTextPrimary
                            )
                        }
                    },
                    title = {
                        Column(modifier = Modifier.clickable(onClick = onVerifyPeer)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = peerTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                when (keyStatus) {
                                    KeyVerificationStatus.VERIFIED -> Icon(
                                        imageVector = Icons.Rounded.VerifiedUser,
                                        contentDescription = "Verified",
                                        tint = GhostEmerald,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    KeyVerificationStatus.CHANGED -> Icon(
                                        imageVector = Icons.Rounded.Warning,
                                        contentDescription = "Fingerprint changed",
                                        tint = GhostDanger,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    KeyVerificationStatus.UNVERIFIED -> Unit
                                }
                            }
                            Text(
                                text = when {
                                    state.isDataChannelOpen -> "ECDH + AES-256-GCM live • DTLS"
                                    !state.serverConfigured -> "Offline • Tap here to set wss:// server"
                                    else -> "Connecting E2EE… Tap to retry"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = when {
                                    state.isDataChannelOpen -> GhostEmerald
                                    !state.serverConfigured -> GhostAmber
                                    else -> GhostTextMuted
                                },
                                modifier = Modifier.clickable {
                                    when {
                                        !state.serverConfigured -> showServerDialog = true
                                        !state.isDataChannelOpen -> viewModel.ensureChatSessionConnected(forceReconnect = true)
                                    }
                                }
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = { onStartCall(false) }) {
                            Icon(
                                imageVector = Icons.Rounded.Call,
                                contentDescription = "Audio call",
                                tint = GhostTextSecondary
                            )
                        }
                        IconButton(onClick = { onStartCall(true) }) {
                            Icon(
                                imageVector = Icons.Rounded.Videocam,
                                contentDescription = "Video call",
                                tint = GhostEmerald
                            )
                        }
                        IconButton(onClick = { viewModel.clearConversation() }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = "Clear messages",
                                tint = GhostTextMuted
                            )
                        }
                    }
                )

                // Incoming voice/video call banner
                AnimatedVisibility(visible = state.incomingCall != null) {
                    val offer = state.incomingCall
                    Surface(
                        color = GhostEmeraldContainer,
                        border = BorderStroke(1.dp, GhostEmerald.copy(alpha = 0.7f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (offer?.video == true) Icons.Rounded.Videocam else Icons.Rounded.Call,
                                contentDescription = null,
                                tint = GhostEmerald,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (offer?.video == true) "Incoming E2EE Video Call" else "Incoming E2EE Audio Call",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = GhostEmerald,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = peerTitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = GhostTextPrimary
                                )
                            }
                            IconButton(onClick = { viewModel.declineIncomingCall() }) {
                                Icon(
                                    imageVector = Icons.Rounded.CallEnd,
                                    contentDescription = "Decline call",
                                    tint = GhostDanger
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = GhostEmerald,
                                modifier = Modifier.clickable {
                                    val accepted = viewModel.consumeIncomingCallForAnswer()
                                    if (accepted != null) {
                                        onStartCall(accepted.video)
                                    }
                                }
                            ) {
                                Text(
                                    text = "Answer",
                                    color = GhostBg,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                // Top banner warning if the peer's fingerprint changed
                AnimatedVisibility(visible = state.isKeyChanged) {
                    Surface(
                        color = GhostAmberContainer,
                        border = BorderStroke(1.dp, GhostDanger.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onVerifyPeer)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = GhostDanger,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Peer fingerprint changed!",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = GhostAmber,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Do not share secrets until re-verified out-of-band.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = GhostTextPrimary
                                )
                            }
                            Text(
                                text = "VERIFY",
                                style = MaterialTheme.typography.labelMedium,
                                color = GhostEmerald,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        },
        bottomBar = {
            Surface(
                color = GhostSurface,
                tonalElevation = 0.dp,
                border = BorderStroke(1.dp, GhostOutline)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    AnimatedVisibility(visible = state.statusNote != null) {
                        Text(
                            text = if (!state.serverConfigured) {
                                "${state.statusNote.orEmpty()} (Tap to set up)"
                            } else {
                                state.statusNote.orEmpty()
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = GhostAmber,
                            modifier = Modifier
                                .padding(start = 4.dp, bottom = 6.dp)
                                .clickable(enabled = !state.serverConfigured) {
                                    showServerDialog = true
                                }
                        )
                    }

                    AnimatedVisibility(visible = showTtlRow) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "TTL:",
                                style = MaterialTheme.typography.labelMedium,
                                color = GhostTextMuted
                            )
                            MessageTtlOption.entries.forEach { option ->
                                val selected = state.selectedTtl == option
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.selectTtl(option) },
                                    label = {
                                        Text(
                                            text = option.label,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = GhostEmeraldContainer,
                                        selectedLabelColor = GhostEmerald,
                                        containerColor = GhostBg,
                                        labelColor = GhostTextSecondary
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = selected,
                                        borderColor = GhostOutline,
                                        selectedBorderColor = GhostEmerald.copy(alpha = 0.6f)
                                    )
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // TTL pill toggle
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (state.selectedTtl == MessageTtlOption.OFF) {
                                GhostSurfaceElevated
                            } else {
                                GhostEmeraldContainer
                            },
                            border = BorderStroke(
                                1.dp,
                                if (state.selectedTtl == MessageTtlOption.OFF) GhostOutline else GhostEmerald.copy(alpha = 0.5f)
                            ),
                            modifier = Modifier.clickable { showTtlRow = !showTtlRow }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Timer,
                                    contentDescription = "Select message TTL",
                                    tint = if (state.selectedTtl == MessageTtlOption.OFF) {
                                        GhostTextSecondary
                                    } else {
                                        GhostEmerald
                                    },
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = state.selectedTtl.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (state.selectedTtl == MessageTtlOption.OFF) {
                                        GhostTextSecondary
                                    } else {
                                        GhostEmerald
                                    }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = composerText,
                            onValueChange = { composerText = it },
                            placeholder = {
                                Text(
                                    text = "Encrypted message",
                                    color = GhostTextMuted
                                )
                            },
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                            maxLines = 4,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = GhostEmerald,
                                unfocusedBorderColor = GhostOutline,
                                focusedTextColor = GhostTextPrimary,
                                unfocusedTextColor = GhostTextPrimary,
                                cursorColor = GhostEmerald,
                                focusedContainerColor = GhostBg,
                                unfocusedContainerColor = GhostBg
                            ),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.weight(1f)
                        )

                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(
                                    if (composerText.isNotBlank()) GhostEmerald else GhostSurfaceElevated
                                )
                                .clickable(enabled = composerText.isNotBlank()) {
                                    viewModel.sendMessage(composerText)
                                    composerText = ""
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send",
                                tint = if (composerText.isNotBlank()) GhostBg else GhostTextMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        if (state.messages.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Messages are encrypted in SQLCipher and sent over WebRTC DataChannel when connected.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = GhostTextMuted
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.messages, key = { it.id }) { msg ->
                    MessageBubble(message = msg, nowMs = state.nowMs)
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(
    message: MessageEntity,
    nowMs: Long
) {
    val alignment = if (message.isOutgoing) Alignment.End else Alignment.Start
    val containerColor = if (message.isOutgoing) GhostEmeraldContainer else GhostSurfaceElevated
    val borderColor = if (message.isOutgoing) GhostEmerald.copy(alpha = 0.35f) else GhostOutline
    val timeText = remember(message.timestampMs) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestampMs))
    }
    val remainingSec = message.expiresAtMs?.let { ((it - nowMs) / 1000L).coerceAtLeast(0L) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (message.isOutgoing) 16.dp else 4.dp,
                bottomEnd = if (message.isOutgoing) 4.dp else 16.dp
            ),
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier.widthIn(max = 290.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)) {
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyLarge,
                    color = GhostTextPrimary
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = GhostTextMuted
                    )
                    if (remainingSec != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Timer,
                                contentDescription = null,
                                tint = GhostEmerald,
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = formatRemaining(remainingSec),
                                style = MaterialTheme.typography.labelSmall,
                                color = GhostEmerald
                            )
                        }
                    }
                    if (message.isOutgoing) {
                        val isQueued = message.deliveryState == MessageEntity.DELIVERY_LOCAL_ONLY ||
                            message.deliveryState == MessageEntity.DELIVERY_PENDING
                        Text(
                            text = if (isQueued) "queued" else "sent",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isQueued) GhostAmber else GhostEmerald
                        )
                    }
                }
            }
        }
    }
}

private fun formatRemaining(seconds: Long): String = when {
    seconds >= 3600L -> "${seconds / 3600L}h ${(seconds % 3600L) / 60L}m"
    seconds >= 60L -> "${seconds / 60L}m ${seconds % 60L}s"
    else -> "${seconds}s"
}
