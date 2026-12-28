package com.bhumiha22.ghostroom.ui.chats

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bhumiha22.ghostroom.data.crypto.KeyVerificationStatus
import com.bhumiha22.ghostroom.data.local.GhostDatabase
import com.bhumiha22.ghostroom.data.local.PeerEntity
import com.bhumiha22.ghostroom.ui.theme.GhostAmber
import com.bhumiha22.ghostroom.ui.theme.GhostAmberContainer
import com.bhumiha22.ghostroom.ui.theme.GhostBg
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
 * Lists paired encrypted rooms stored in [GhostDatabase].
 * Reachable only after unlock succeeds in [AppNavGraph].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatsScreen(
    onOpenChat: (String) -> Unit,
    onStartCall: (peerId: String, isVideo: Boolean) -> Unit,
    onOpenPair: () -> Unit,
    onLock: () -> Unit
) {
    val context = LocalContext.current
    val peerDao = remember(context) { GhostDatabase.getInstance(context).peerDao() }
    val peers by peerDao.observeAll().collectAsState(initial = emptyList())

    Scaffold(
        containerColor = GhostBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = GhostBg,
                    titleContentColor = GhostTextPrimary
                ),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = GhostEmerald,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("GhostRoom", style = MaterialTheme.typography.titleLarge)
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
                    PeerRowCard(
                        peer = peer,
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
private fun PeerRowCard(
    peer: PeerEntity,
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
                        !peer.lastMessagePreview.isNullOrBlank() -> peer.lastMessagePreview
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
            text = "Exchange QR safety invites to start an encrypted P2P chat or relay-shielded call.",
            style = MaterialTheme.typography.bodyMedium,
            color = GhostTextMuted
        )
    }
}
