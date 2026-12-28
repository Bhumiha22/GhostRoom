package com.bhumiha22.ghostroom.ui.lock

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LockStage {
    SETUP,
    UNLOCK,
    DECOY_EMPTY
}

/**
 * Biometric + fallback PIN lock screen with a real Decoy PIN wipe path.
 * Never calls `GhostDatabase.getInstance(context)` directly; callers initialize the DB
 * strictly inside [onUnlocked].
 */
@Composable
fun LockScreen(
    onUnlocked: () -> Unit,
    onDecoyWipe: suspend () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var stage by remember {
        mutableStateOf(
            if (KeystoreManager.isVaultConfigured(context)) LockStage.UNLOCK else LockStage.SETUP
        )
    }
    var enteredPin by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var failedAttempts by remember { mutableIntStateOf(0) }

    val biometricAvailable = remember(context) {
        val manager = BiometricManager.from(context)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK
        manager.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS
    }
    val biometricEnabled = remember(stage, context) {
        KeystoreManager.isBiometricEnabled(context) && biometricAvailable
    }

    fun launchBiometricPrompt() {
        val activity = context.findFragmentActivity() ?: run {
            errorText = "Biometric prompt unavailable; use your PIN."
            return
        }
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    errorText = null
                    onUnlocked()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_CANCELED
                    ) {
                        errorText = errString.toString()
                    }
                }

                override fun onAuthenticationFailed() {
                    errorText = "Biometric not recognized. Try again or enter PIN."
                }
            }
        )
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock GhostRoom")
            .setSubtitle("Verify identity to open encrypted vault")
            .setNegativeButtonText("Use PIN")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK
            )
            .build()
        prompt.authenticate(promptInfo)
    }

    LaunchedEffect(stage, biometricEnabled) {
        if (stage == LockStage.UNLOCK && biometricEnabled) {
            launchBiometricPrompt()
        }
    }

    fun submitUnlockPin() {
        if (enteredPin.length < 4 || isBusy) {
            if (enteredPin.length < 4) errorText = "Enter at least 4 digits."
            return
        }
        val candidate = enteredPin
        enteredPin = ""
        isBusy = true
        errorText = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                KeystoreManager.verifyPin(context, candidate)
            }
            when (result) {
                KeystoreManager.PinCheckResult.PRIMARY_UNLOCK -> {
                    failedAttempts = 0
                    isBusy = false
                    onUnlocked()
                }

                KeystoreManager.PinCheckResult.DECOY_WIPE,
                KeystoreManager.PinCheckResult.AUTO_WIPE_TRIGGERED -> {
                    // Execute the real key, preference, and SQLCipher DB wipe callback.
                    onDecoyWipe()
                    failedAttempts = 0
                    isBusy = false
                    // Present a calm empty vault state rather than alarming the observer.
                    stage = LockStage.DECOY_EMPTY
                }

                KeystoreManager.PinCheckResult.LOCKED_OUT -> {
                    val waitSec = KeystoreManager.getLockoutRemainingSeconds(context)
                    isBusy = false
                    errorText = "Too many attempts. Try again in ${waitSec}s."
                }

                KeystoreManager.PinCheckResult.INVALID -> {
                    failedAttempts = KeystoreManager.getFailedPinAttempts(context)
                    val waitSec = KeystoreManager.getLockoutRemainingSeconds(context)
                    isBusy = false
                    errorText = if (waitSec > 0) {
                        "Incorrect PIN ($failedAttempts). Locked for ${waitSec}s."
                    } else {
                        "Incorrect PIN ($failedAttempts)."
                    }
                }

                KeystoreManager.PinCheckResult.NOT_CONFIGURED -> {
                    isBusy = false
                    stage = LockStage.SETUP
                }
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = GhostBg
    ) {
        AnimatedContent(
            targetState = stage,
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding(),
            label = "lock_stage"
        ) { currentStage ->
            when (currentStage) {
                LockStage.SETUP -> VaultSetupView(
                    biometricAvailable = biometricAvailable,
                    isBusy = isBusy,
                    errorText = errorText,
                    onConfigure = { displayName, primaryPin, decoyPin, enableBio, autoWipe ->
                        isBusy = true
                        errorText = null
                        scope.launch {
                            val outcome = withContext(Dispatchers.IO) {
                                runCatching {
                                    KeystoreManager.configurePins(
                                        context = context,
                                        primaryPin = primaryPin,
                                        decoyPin = decoyPin.ifBlank { null },
                                        biometricEnabled = enableBio && biometricAvailable,
                                        autoWipeOnBruteForce = autoWipe
                                    )
                                    KeystoreManager.setLocalDisplayName(context, displayName)
                                }
                            }
                            isBusy = false
                            outcome.onSuccess {
                                onUnlocked()
                            }.onFailure { err ->
                                errorText = err.message ?: "Unable to configure vault PIN."
                            }
                        }
                    }
                )

                LockStage.UNLOCK -> PinUnlockView(
                    enteredPin = enteredPin,
                    errorText = errorText,
                    isBusy = isBusy,
                    showBiometricButton = biometricEnabled,
                    onDigit = { digit ->
                        if (enteredPin.length < 8 && !isBusy) {
                            errorText = null
                            enteredPin += digit
                        }
                    },
                    onBackspace = {
                        if (enteredPin.isNotEmpty() && !isBusy) {
                            enteredPin = enteredPin.dropLast(1)
                        }
                    },
                    onSubmit = { submitUnlockPin() },
                    onBiometric = { launchBiometricPrompt() }
                )

                LockStage.DECOY_EMPTY -> DecoyEmptyVaultView(
                    onReinitialize = {
                        enteredPin = ""
                        errorText = null
                        stage = LockStage.SETUP
                    }
                )
            }
        }
    }
}

@Composable
private fun VaultSetupView(
    biometricAvailable: Boolean,
    isBusy: Boolean,
    errorText: String?,
    onConfigure: (displayName: String, primaryPin: String, decoyPin: String, enableBiometric: Boolean, autoWipeOnBruteForce: Boolean) -> Unit
) {
    var displayName by remember { mutableStateOf("") }
    var primaryPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var decoyPin by remember { mutableStateOf("") }
    var bioEnabled by remember { mutableStateOf(biometricAvailable) }
    var autoWipeEnabled by remember { mutableStateOf(false) }
    var showPins by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    val transformation = if (showPins) VisualTransformation.None else PasswordVisualTransformation()
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = GhostEmerald,
        unfocusedBorderColor = GhostOutline,
        focusedTextColor = GhostTextPrimary,
        unfocusedTextColor = GhostTextPrimary,
        cursorColor = GhostEmerald,
        focusedLabelColor = GhostEmerald,
        unfocusedLabelColor = GhostTextSecondary,
        focusedContainerColor = GhostSurface,
        unfocusedContainerColor = GhostSurface
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(GhostEmeraldContainer)
                .border(1.dp, GhostEmerald.copy(alpha = 0.35f), RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = GhostEmerald,
                modifier = Modifier.size(32.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Create Encrypted Vault",
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Database keys stay sealed inside AndroidKeyStore until you unlock.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))

        OutlinedTextField(
            value = displayName,
            onValueChange = { if (it.length <= 32) displayName = it },
            label = { Text("Your Name (shown to contacts)") },
            placeholder = { Text("e.g. Prince") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            colors = fieldColors,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = primaryPin,
            onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) primaryPin = it },
            label = { Text("Primary PIN (4–8 digits)") },
            singleLine = true,
            visualTransformation = transformation,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            trailingIcon = {
                IconButton(onClick = { showPins = !showPins }) {
                    Icon(
                        imageVector = if (showPins) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (showPins) "Hide PIN" else "Show PIN",
                        tint = GhostTextSecondary
                    )
                }
            },
            colors = fieldColors,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = confirmPin,
            onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) confirmPin = it },
            label = { Text("Confirm Primary PIN") },
            singleLine = true,
            visualTransformation = transformation,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            colors = fieldColors,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(16.dp))

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = GhostSurface,
            border = BorderStroke(1.dp, GhostOutline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Decoy Wipe PIN (Optional)",
                    style = MaterialTheme.typography.titleMedium,
                    color = GhostAmber
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Entering this PIN destroys AndroidKeyStore keys, wipes the SQLCipher database and WAL files, and opens an empty vault.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = decoyPin,
                    onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) decoyPin = it },
                    label = { Text("Decoy PIN (must differ)") },
                    singleLine = true,
                    visualTransformation = transformation,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    colors = fieldColors,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (biometricAvailable) {
            Spacer(Modifier.height(16.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = GhostSurface,
                border = BorderStroke(1.dp, GhostOutline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Fingerprint,
                            contentDescription = null,
                            tint = GhostEmerald
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Enable Biometric Unlock",
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                    Switch(
                        checked = bioEnabled,
                        onCheckedChange = { bioEnabled = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = GhostBg,
                            checkedTrackColor = GhostEmerald
                        )
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = GhostSurface,
            border = BorderStroke(1.dp, GhostOutline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Auto-wipe after 10 wrong PINs",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = "Destroys keys and local DB on brute-force attempts.",
                        style = MaterialTheme.typography.labelSmall,
                        color = GhostTextMuted
                    )
                }
                Switch(
                    checked = autoWipeEnabled,
                    onCheckedChange = { autoWipeEnabled = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = GhostBg,
                        checkedTrackColor = GhostDanger
                    )
                )
            }
        }

        val displayedError = localError ?: errorText
        if (displayedError != null) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = displayedError,
                style = MaterialTheme.typography.bodyMedium,
                color = GhostDanger,
                textAlign = TextAlign.Center
            )
        }

        Spacer(Modifier.height(24.dp))
        Button(
            onClick = {
                localError = when {
                    displayName.trim().isEmpty() -> "Please enter your name."
                    primaryPin.length < 4 -> "Primary PIN must be at least 4 digits."
                    primaryPin != confirmPin -> "Primary PIN entries do not match."
                    decoyPin.isNotEmpty() && decoyPin.length < 4 -> "Decoy PIN must be at least 4 digits."
                    decoyPin.isNotEmpty() && decoyPin == primaryPin -> "Decoy PIN must differ from primary PIN."
                    else -> null
                }
                if (localError == null) {
                    onConfigure(displayName.trim(), primaryPin, decoyPin, bioEnabled, autoWipeEnabled)
                }
            },
            enabled = !isBusy,
            colors = ButtonDefaults.buttonColors(
                containerColor = GhostEmerald,
                contentColor = GhostBg
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            if (isBusy) {
                CircularProgressIndicator(
                    color = GhostBg,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(20.dp)
                )
            } else {
                Text("Initialize Vault", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun PinUnlockView(
    enteredPin: String,
    errorText: String?,
    isBusy: Boolean,
    showBiometricButton: Boolean,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onSubmit: () -> Unit,
    onBiometric: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(top = 28.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(GhostSurfaceElevated)
                    .border(1.dp, GhostOutline, RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = GhostEmerald,
                    modifier = Modifier.size(30.dp)
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "GhostRoom",
                style = MaterialTheme.typography.headlineMedium
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "SQLCipher vault locked",
                style = MaterialTheme.typography.labelMedium,
                color = GhostTextMuted
            )

            Spacer(Modifier.height(28.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val dotCount = maxOf(4, enteredPin.length)
                repeat(dotCount.coerceAtMost(8)) { idx ->
                    val filled = idx < enteredPin.length
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(if (filled) GhostEmerald else GhostSurfaceElevated)
                            .border(
                                width = 1.dp,
                                color = if (filled) GhostEmerald else GhostOutline,
                                shape = CircleShape
                            )
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Box(modifier = Modifier.height(22.dp), contentAlignment = Alignment.Center) {
                if (isBusy) {
                    CircularProgressIndicator(
                        color = GhostEmerald,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                } else if (errorText != null) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = GhostDanger
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9")
            )
            rows.forEach { row ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    row.forEach { digit ->
                        KeypadDigitButton(label = digit, onClick = { onDigit(digit) })
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(GhostSurface)
                        .border(1.dp, GhostOutline, CircleShape)
                        .clickable(enabled = !isBusy, onClick = onBackspace),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Backspace,
                        contentDescription = "Backspace",
                        tint = GhostTextSecondary
                    )
                }
                KeypadDigitButton(label = "0", onClick = { onDigit("0") })
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(
                            if (enteredPin.length >= 4) GhostEmerald else GhostSurface
                        )
                        .border(
                            1.dp,
                            if (enteredPin.length >= 4) GhostEmerald else GhostOutline,
                            CircleShape
                        )
                        .clickable(
                            enabled = !isBusy && enteredPin.length >= 4,
                            onClick = onSubmit
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Unlock",
                        tint = if (enteredPin.length >= 4) GhostBg else GhostTextMuted
                    )
                }
            }

            if (showBiometricButton) {
                Spacer(Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onBiometric,
                    border = BorderStroke(1.dp, GhostOutline),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = GhostEmerald)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Fingerprint,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Use Biometric Prompt")
                }
            }
        }
    }
}

@Composable
private fun KeypadDigitButton(
    label: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(GhostSurfaceElevated)
            .border(1.dp, GhostOutline, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 24.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            color = GhostTextPrimary
        )
    }
}

@Composable
private fun DecoyEmptyVaultView(
    onReinitialize: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.Shield,
            contentDescription = null,
            tint = GhostTextMuted,
            modifier = Modifier.size(48.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "No conversations",
            style = MaterialTheme.typography.titleLarge,
            color = GhostTextPrimary
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Your inbox is empty.",
            style = MaterialTheme.typography.bodyMedium,
            color = GhostTextMuted,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(28.dp))
        OutlinedButton(
            onClick = onReinitialize,
            border = BorderStroke(1.dp, GhostOutline),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = GhostTextSecondary)
        ) {
            Text("Set up account")
        }
    }
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}
