package com.bhumiha22.ghostroom.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import com.bhumiha22.ghostroom.data.crypto.TurnConfig
import com.bhumiha22.ghostroom.data.local.CrashReporter
import com.bhumiha22.ghostroom.data.network.SignalingClient
import com.bhumiha22.ghostroom.ui.theme.GhostAmber
import com.bhumiha22.ghostroom.ui.theme.GhostBg
import com.bhumiha22.ghostroom.ui.theme.GhostDanger
import com.bhumiha22.ghostroom.ui.theme.GhostDangerContainer
import com.bhumiha22.ghostroom.ui.theme.GhostEmerald
import com.bhumiha22.ghostroom.ui.theme.GhostEmeraldContainer
import com.bhumiha22.ghostroom.ui.theme.GhostOutline
import com.bhumiha22.ghostroom.ui.theme.GhostSurfaceElevated
import com.bhumiha22.ghostroom.ui.theme.GhostTextMuted
import com.bhumiha22.ghostroom.ui.theme.GhostTextPrimary
import com.bhumiha22.ghostroom.ui.theme.GhostTextSecondary
import kotlinx.coroutines.launch

/**
 * Shared Security, Server Setup & Diagnostics dialog reused from ChatsScreen, ChatScreen,
 * and CallScreen so users can configure and test their `wss://` relay or inspect the last
 * local-only error report from anywhere in the app.
 */
@Composable
fun SecurityAndRelayDialog(
    currentVersion: String,
    updateStatusText: String? = null,
    onCheckUpdate: (() -> Unit)? = null,
    onSaved: () -> Unit = {},
    onDismiss: () -> Unit,
    onPanicWipe: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hardwareLabel = remember(context) { KeystoreManager.getSecurityHardwareLabel(context) }

    var displayName by remember { mutableStateOf(KeystoreManager.getLocalDisplayName(context)) }
    var signalingUrl by remember { mutableStateOf(KeystoreManager.getSignalingUrl(context)) }
    val existingTurn = remember(context) { KeystoreManager.getTurnConfig(context) }
    var turnUrl by remember { mutableStateOf(existingTurn.url) }
    var turnUser by remember { mutableStateOf(existingTurn.username) }
    var turnPass by remember { mutableStateOf(existingTurn.credential) }
    var autoLockSec by remember { mutableIntStateOf(KeystoreManager.getAutoLockTimeoutSeconds(context)) }
    var autoWipe by remember { mutableStateOf(KeystoreManager.isAutoWipeEnabled(context)) }

    var testingRelay by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testSuccess by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var confirmWipe by remember { mutableStateOf(false) }
    var lastErrorReport by remember { mutableStateOf(CrashReporter.getLastReport(context)) }
    var copiedReport by remember { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = GhostEmerald,
        unfocusedBorderColor = GhostOutline,
        focusedTextColor = GhostTextPrimary,
        unfocusedTextColor = GhostTextPrimary,
        cursorColor = GhostEmerald,
        focusedContainerColor = GhostBg,
        unfocusedContainerColor = GhostBg
    )

    if (confirmWipe && onPanicWipe != null) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            containerColor = GhostSurfaceElevated,
            title = { Text("Destroy Vault Permanently?", color = GhostDanger) },
            text = {
                Text(
                    "This immediately overwrites and deletes the SQLCipher database, WAL/SHM files, AndroidKeyStore keys, diagnostic logs, and all local preferences.",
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
        title = { Text("Server, Security & Updates", color = GhostTextPrimary) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Signaling Server setup section first for fast, easy access.
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = GhostBg,
                    border = BorderStroke(
                        1.dp,
                        if (SignalingClient.isLiveRelayUrl(signalingUrl)) {
                            GhostEmerald.copy(alpha = 0.5f)
                        } else {
                            GhostAmber.copy(alpha = 0.65f)
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (SignalingClient.isLiveRelayUrl(signalingUrl)) {
                                "Signaling Relay (wss://)"
                            } else {
                                "Step 1: Set Live Signaling Server (wss://)"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = if (SignalingClient.isLiveRelayUrl(signalingUrl)) GhostEmerald else GhostAmber
                        )
                        OutlinedTextField(
                            value = signalingUrl,
                            onValueChange = {
                                signalingUrl = it
                                errorMsg = null
                                testResult = null
                            },
                            label = { Text("Signaling URL (wss:// only)") },
                            placeholder = { Text("wss://your-relay.onrender.com/ws") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Uri
                            ),
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Use your Render/Docker wss:// URL ending in /ws. Relay only forwards encrypted envelopes.",
                            style = MaterialTheme.typography.labelSmall,
                            color = GhostTextMuted
                        )
                        OutlinedButton(
                            enabled = !testingRelay,
                            onClick = {
                                testingRelay = true
                                testResult = null
                                scope.launch {
                                    val result = SignalingClient.probeServerHealth(signalingUrl)
                                    testingRelay = false
                                    result.onSuccess { msg ->
                                        testSuccess = true
                                        testResult = msg
                                    }.onFailure { err ->
                                        testSuccess = false
                                        testResult = err.message ?: "Unable to reach relay server."
                                    }
                                }
                            },
                            border = BorderStroke(1.dp, GhostEmerald.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = GhostEmerald),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (testingRelay) {
                                CircularProgressIndicator(
                                    color = GhostEmerald,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.NetworkCheck,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(if (testingRelay) "Testing…" else "Test Connection")
                        }
                        if (testResult != null) {
                            Text(
                                text = testResult!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (testSuccess) GhostEmerald else GhostAmber
                            )
                        }
                    }
                }

                // Local-only crash / call diagnostic report viewer (zero sensitive data)
                if (lastErrorReport != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = GhostDangerContainer,
                        border = BorderStroke(1.dp, GhostDanger.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.BugReport,
                                    contentDescription = null,
                                    tint = GhostDanger,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Last Local Error Report",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = GhostDanger
                                )
                            }
                            Text(
                                text = lastErrorReport!!,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = GhostTextPrimary
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(
                                            ClipData.newPlainText("GhostRoom Error Report", lastErrorReport)
                                        )
                                        copiedReport = true
                                    },
                                    border = BorderStroke(1.dp, GhostOutline),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (copiedReport) "Copied" else "Copy", style = MaterialTheme.typography.labelSmall)
                                }
                                TextButton(
                                    onClick = {
                                        CrashReporter.clear(context)
                                        lastErrorReport = null
                                        copiedReport = false
                                    }
                                ) {
                                    Text("Clear", color = GhostTextSecondary, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }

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

                if (onCheckUpdate != null) {
                    OutlinedButton(
                        onClick = onCheckUpdate,
                        border = BorderStroke(1.dp, GhostEmerald.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = GhostEmerald),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Check for Updates (v$currentVersion)")
                    }
                }
                if (updateStatusText != null) {
                    Text(
                        text = updateStatusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = GhostEmerald
                    )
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
                    value = turnUrl,
                    onValueChange = { turnUrl = it; errorMsg = null },
                    label = { Text("TURN Relay (optional, turns:/turn:)") },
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

                if (onPanicWipe != null) {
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
                    outcome.onSuccess {
                        onSaved()
                        onDismiss()
                    }.onFailure {
                        errorMsg = it.message ?: "Invalid server settings."
                    }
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
