package com.bhumiha22.ghostroom.ui.pair

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bhumiha22.ghostroom.data.crypto.GhostCipher
import com.bhumiha22.ghostroom.data.crypto.KeyVerificationStatus
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import com.bhumiha22.ghostroom.data.crypto.PeerFingerprint
import com.bhumiha22.ghostroom.data.local.GhostDatabase
import com.bhumiha22.ghostroom.data.local.PeerEntity
import com.bhumiha22.ghostroom.data.network.PairingInvite
import com.bhumiha22.ghostroom.data.network.SignalingClient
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
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

private data class PendingPairingVerification(
    val invite: PairingInvite,
    val sharedRoomId: String,
    val resolvedSignalingUrl: String,
    val status: KeyVerificationStatus,
    val safetyNumber: String,
    val previousKeyFingerprint: String?,
    val receivedKeyFingerprint: String
)

/**
 * QR pairing, shareable invite link (`ghostroom://pair?data=...`), and out-of-band Safety Number
 * verification screen.
 *
 * Always derives the exact same deterministic [GhostCipher.deriveDeterministicRoomId] from both
 * peers' sorted public keys so Phone A and Phone B join the identical signaling room regardless
 * of who sends or scans first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrPairingScreen(
    initialInviteRaw: String? = null,
    onConsumeInitialInvite: () -> Unit = {},
    onBack: () -> Unit,
    onPeerReady: (peerId: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val localPeerId = remember(context) { KeystoreManager.getOrCreateLocalPeerId(context) }
    val localPublicKeyBytes = remember(context) { KeystoreManager.getOrCreateIdentityPublicKey(context) }
    val localPublicKeyB64 = remember(context) { KeystoreManager.getOrCreateIdentityPublicKeyBase64(context) }
    val localDisplayName = remember(context) { KeystoreManager.getLocalDisplayName(context) }
    val signalingUrl = remember(context) { KeystoreManager.getSignalingUrl(context) }

    val localInvite = remember(localPeerId, localPublicKeyB64, localDisplayName, signalingUrl) {
        PairingInvite(
            peerId = localPeerId,
            displayName = localDisplayName,
            publicKeyB64 = localPublicKeyB64,
            roomId = "",
            signalingUrl = signalingUrl
        )
    }
    val localShareLink = remember(localInvite) { localInvite.toShareLink() }
    val localQrBitmap = remember(localShareLink) { generateQrBitmap(localShareLink, 560) }
    val localShortFingerprint = remember(localPublicKeyBytes) {
        PeerFingerprint.computeShortFingerprint(localPublicKeyBytes)
    }
    val localSelfSafetyNumber = remember(localPublicKeyBytes) {
        PeerFingerprint.computeSafetyNumber(localPublicKeyBytes, localPublicKeyBytes)
    }

    var manualInput by remember { mutableStateOf("") }
    var statusFeedback by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var scannerVisible by remember { mutableStateOf(false) }
    var pendingVerification by remember { mutableStateOf<PendingPairingVerification?>(null) }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (granted) {
            scannerVisible = true
        } else {
            isError = true
            statusFeedback = "Camera permission declined. Paste the invite link manually."
        }
    }

    fun inspectInvitePayload(raw: String) {
        val parsed = PairingInvite.fromRaw(raw)
        if (parsed.isFailure) {
            isError = true
            statusFeedback = "Invalid invite link or payload: ${parsed.exceptionOrNull()?.message}"
            return
        }
        val invite = parsed.getOrThrow()
        if (invite.peerId == localPeerId) {
            isError = true
            statusFeedback = "That invite link belongs to this device."
            return
        }
        scannerVisible = false
        scope.launch {
            val existingPeer = withContext(Dispatchers.IO) {
                GhostDatabase.getInstance(context).peerDao().getById(invite.peerId)
            }
            val expectedKeyB64 = existingPeer?.publicKeyB64
            val previouslyVerified = existingPeer?.parsedKeyStatus() == KeyVerificationStatus.VERIFIED
            val keyStatus = PeerFingerprint.evaluateKeyChange(
                expectedPublicKeyB64 = expectedKeyB64,
                receivedPublicKeyB64 = invite.publicKeyB64,
                previouslyVerified = previouslyVerified
            )
            val remotePubBytes = PeerFingerprint.decodeKeySafe(invite.publicKeyB64)
            // Deterministic shared room ID computed identically on both phones.
            val deterministicRoomId = GhostCipher.deriveDeterministicRoomId(
                localPublicKeyBytes,
                remotePubBytes
            )
            // Auto-adopt sender's real wss:// signaling server if local URL is still placeholder.
            val incomingSignalUrl = invite.signalingUrl.trim()
            val resolvedSignalUrl = when {
                incomingSignalUrl.startsWith("wss://") && !SignalingClient.isPlaceholderUrl(incomingSignalUrl) -> {
                    if (SignalingClient.isPlaceholderUrl(signalingUrl)) {
                        runCatching { KeystoreManager.setSignalingUrl(context, incomingSignalUrl) }
                    }
                    incomingSignalUrl
                }
                else -> signalingUrl
            }

            val safetyNumber = PeerFingerprint.computeSafetyNumber(
                localPublicKeyB64 = localPublicKeyB64,
                remotePublicKeyB64 = invite.publicKeyB64
            )
            val prevFp = expectedKeyB64?.let { keyB64 ->
                val bytes = PeerFingerprint.decodeKeySafe(keyB64)
                PeerFingerprint.computeShortFingerprint(bytes)
            }
            val receivedFp = PeerFingerprint.computeShortFingerprint(remotePubBytes)

            if (keyStatus == KeyVerificationStatus.CHANGED && existingPeer != null) {
                withContext(Dispatchers.IO) {
                    GhostDatabase.getInstance(context).peerDao().updateVerification(
                        peerId = existingPeer.peerId,
                        status = KeyVerificationStatus.CHANGED.name,
                        verifiedAtMs = null
                    )
                }
            }

            isError = false
            statusFeedback = null
            pendingVerification = PendingPairingVerification(
                invite = invite,
                sharedRoomId = deterministicRoomId,
                resolvedSignalingUrl = resolvedSignalUrl,
                status = keyStatus,
                safetyNumber = safetyNumber,
                previousKeyFingerprint = prevFp,
                receivedKeyFingerprint = receivedFp
            )
        }
    }

    LaunchedEffect(initialInviteRaw) {
        if (!initialInviteRaw.isNullOrBlank()) {
            manualInput = initialInviteRaw
            inspectInvitePayload(initialInviteRaw)
            onConsumeInitialInvite()
        }
    }

    fun saveAndOpenPeer(pending: PendingPairingVerification, markVerified: Boolean) {
        val targetStatus = if (markVerified) {
            KeyVerificationStatus.VERIFIED
        } else {
            KeyVerificationStatus.UNVERIFIED
        }
        scope.launch {
            withContext(Dispatchers.IO) {
                val peer = PeerEntity(
                    peerId = pending.invite.peerId,
                    displayName = pending.invite.displayName.ifBlank { pending.invite.peerId },
                    publicKeyB64 = pending.invite.publicKeyB64,
                    roomId = pending.sharedRoomId,
                    signalingUrl = pending.resolvedSignalingUrl,
                    safetyNumber = pending.safetyNumber,
                    keyStatus = targetStatus.name,
                    verifiedAtMs = if (markVerified) System.currentTimeMillis() else null,
                    lastMessageAtMs = System.currentTimeMillis()
                )
                GhostDatabase.getInstance(context).peerDao().upsert(peer)
            }
            pendingVerification = null
            onPeerReady(pending.invite.peerId)
        }
    }

    pendingVerification?.let { pending ->
        if (pending.status == KeyVerificationStatus.CHANGED) {
            AlertDialog(
                onDismissRequest = { /* Intentionally blocked until user acts explicitly. */ },
                properties = DialogProperties(
                    dismissOnBackPress = false,
                    dismissOnClickOutside = false
                ),
                containerColor = GhostSurfaceElevated,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = GhostDanger,
                        modifier = Modifier.size(32.dp)
                    )
                },
                title = {
                    Text(
                        text = "Safety Number Changed!",
                        color = GhostDanger,
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "${pending.invite.displayName}'s identity key changed. This may mean a reinstall or an interception attempt.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = GhostTextPrimary
                        )
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = GhostBg,
                            border = BorderStroke(1.dp, GhostOutline)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                if (pending.previousKeyFingerprint != null) {
                                    Text(
                                        text = "Pinned: ${pending.previousKeyFingerprint}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GhostTextMuted
                                    )
                                }
                                Text(
                                    text = "New:    ${pending.receivedKeyFingerprint}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = GhostAmber
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = GhostAmberContainer,
                            border = BorderStroke(1.dp, GhostAmber.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = pending.safetyNumber,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelMedium,
                                color = GhostAmber,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { saveAndOpenPeer(pending, markVerified = true) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = GhostAmber,
                            contentColor = GhostBg
                        )
                    ) {
                        Text("I Verified — Trust New Key", fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            pendingVerification = null
                            isError = true
                            statusFeedback = "Key change rejected. Peer remains flagged until re-verified."
                        }
                    ) {
                        Text("Reject Key", color = GhostDanger)
                    }
                }
            )
        } else {
            AlertDialog(
                onDismissRequest = { pendingVerification = null },
                containerColor = GhostSurfaceElevated,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.VerifiedUser,
                        contentDescription = null,
                        tint = GhostEmerald,
                        modifier = Modifier.size(30.dp)
                    )
                },
                title = {
                    Text(
                        text = if (pending.status == KeyVerificationStatus.VERIFIED) {
                            "Verified Peer Key Match"
                        } else {
                            "Add ${pending.invite.displayName}"
                        },
                        color = GhostTextPrimary
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Shared E2EE Room: ${pending.sharedRoomId}",
                            style = MaterialTheme.typography.labelMedium,
                            color = GhostTextSecondary
                        )
                        if (SignalingClient.isPlaceholderUrl(pending.resolvedSignalingUrl)) {
                            Text(
                                text = "Tip: Set your live wss:// signaling server in Shield Settings to connect over the internet.",
                                style = MaterialTheme.typography.labelSmall,
                                color = GhostAmber
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = GhostEmeraldContainer,
                            border = BorderStroke(1.dp, GhostEmerald.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = pending.safetyNumber,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelMedium,
                                color = GhostEmerald,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { saveAndOpenPeer(pending, markVerified = true) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = GhostEmerald,
                            contentColor = GhostBg
                        )
                    ) {
                        Text("Trust & Start Chat", fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { saveAndOpenPeer(pending, markVerified = false) }
                    ) {
                        Text("Save Unverified", color = GhostTextSecondary)
                    }
                }
            )
        }
    }

    Scaffold(
        containerColor = GhostBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = GhostBg,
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
                title = { Text("Share Link & Pair", style = MaterialTheme.typography.titleLarge) }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = GhostSurface,
                border = BorderStroke(1.dp, GhostOutline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Your Invite Link & QR",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "$localDisplayName • $localPeerId",
                        style = MaterialTheme.typography.labelMedium,
                        color = GhostTextMuted
                    )
                    Spacer(Modifier.height(14.dp))
                    if (localQrBitmap != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(androidx.compose.ui.graphics.Color.White)
                                .padding(10.dp)
                        ) {
                            Image(
                                bitmap = localQrBitmap.asImageBitmap(),
                                contentDescription = "Local pairing QR code",
                                modifier = Modifier.size(210.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "Identity Fingerprint: $localShortFingerprint",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        color = GhostEmerald
                    )
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = GhostBg,
                        border = BorderStroke(1.dp, GhostOutline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = localSelfSafetyNumber,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            color = GhostTextPrimary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(
                                        Intent.EXTRA_TEXT,
                                        "Add me on GhostRoom (E2EE chat & calls):\n$localShareLink"
                                    )
                                }
                                context.startActivity(Intent.createChooser(sendIntent, "Share GhostRoom Link"))
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = GhostEmerald,
                                contentColor = GhostBg
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share Link", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = {
                                val clipboard =
                                    context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(
                                    ClipData.newPlainText("GhostRoom Invite Link", localShareLink)
                                )
                                isError = false
                                statusFeedback = "Copied ghostroom:// link to clipboard."
                            },
                            border = BorderStroke(1.dp, GhostOutline),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = GhostEmerald),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy Link")
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = GhostSurface,
                border = BorderStroke(1.dp, GhostOutline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Scan or Paste Friend's Link",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Button(
                            onClick = {
                                if (scannerVisible) {
                                    scannerVisible = false
                                } else if (hasCameraPermission) {
                                    scannerVisible = true
                                } else {
                                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (scannerVisible) GhostSurfaceElevated else GhostEmerald,
                                contentColor = if (scannerVisible) GhostTextPrimary else GhostBg
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                imageVector = if (scannerVisible) Icons.Rounded.CameraAlt else Icons.Rounded.QrCodeScanner,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (scannerVisible) "Close Cam" else "Scan QR")
                        }
                    }

                    if (scannerVisible && hasCameraPermission) {
                        QrCameraPreview(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .border(1.dp, GhostEmerald.copy(alpha = 0.5f), RoundedCornerShape(14.dp)),
                            onQrDecoded = { decoded -> inspectInvitePayload(decoded) }
                        )
                    }

                    OutlinedTextField(
                        value = manualInput,
                        onValueChange = { manualInput = it },
                        label = { Text("Paste ghostroom://pair?data=... link") },
                        minLines = 3,
                        maxLines = 5,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GhostEmerald,
                            unfocusedBorderColor = GhostOutline,
                            focusedTextColor = GhostTextPrimary,
                            unfocusedTextColor = GhostTextPrimary,
                            cursorColor = GhostEmerald,
                            focusedContainerColor = GhostBg,
                            unfocusedContainerColor = GhostBg
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Button(
                        onClick = { inspectInvitePayload(manualInput) },
                        enabled = manualInput.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = GhostEmerald,
                            contentColor = GhostBg
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Add Contact & Start Chat", fontWeight = FontWeight.SemiBold)
                    }

                    if (statusFeedback != null) {
                        Text(
                            text = statusFeedback!!,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isError) GhostDanger else GhostEmerald
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QrCameraPreview(
    modifier: Modifier = Modifier,
    onQrDecoded: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val reader = remember { MultiFormatReader() }
    var alreadyDecoded by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            executor.shutdownNow()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            cameraProviderFuture.addListener(
                {
                    val provider = runCatching { cameraProviderFuture.get() }.getOrNull() ?: return@addListener
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val resolutionSelector = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(1280, 720),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .build()
                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(resolutionSelector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(executor) { proxy ->
                        if (alreadyDecoded) {
                            proxy.close()
                            return@setAnalyzer
                        }
                        val decoded = decodeYuvQr(reader, proxy)
                        proxy.close()
                        if (decoded != null) {
                            alreadyDecoded = true
                            ContextCompat.getMainExecutor(context).execute {
                                onQrDecoded(decoded)
                            }
                        }
                    }
                    runCatching {
                        provider.unbindAll()
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            analysis
                        )
                    }
                },
                ContextCompat.getMainExecutor(ctx)
            )
            previewView
        }
    )
}

private fun decodeYuvQr(reader: MultiFormatReader, image: ImageProxy): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val buffer = plane.buffer
    val data = ByteArray(buffer.remaining())
    buffer.get(data)
    return runCatching {
        val source = PlanarYUVLuminanceSource(
            data,
            image.width,
            image.height,
            0,
            0,
            image.width,
            image.height,
            false
        )
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        reader.decode(bitmap).text
    }.getOrNull().also {
        reader.reset()
    }
}

private fun generateQrBitmap(content: String, sizePx: Int): Bitmap? {
    return runCatching {
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val offset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[offset + x] = if (matrix.get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE
            }
        }
        Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
    }.getOrNull()
}
