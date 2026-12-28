package com.bhumiha22.ghostroom

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.fragment.app.FragmentActivity
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import com.bhumiha22.ghostroom.data.local.GhostDatabase
import com.bhumiha22.ghostroom.data.network.PairingInvite
import com.bhumiha22.ghostroom.data.network.WebRtcSessionHolder
import com.bhumiha22.ghostroom.ui.navigation.AppNavGraph
import com.bhumiha22.ghostroom.ui.theme.GhostRoomTheme

/**
 * Single-activity host extending [FragmentActivity] for [androidx.biometric.BiometricPrompt].
 * - Keeps [WindowManager.LayoutParams.FLAG_SECURE] permanently active.
 * - Auto-locks the vault on background timeout (unless an active call is running).
 * - Captures `ghostroom://pair?data=...` deep links and passes them to [AppNavGraph] after unlock.
 */
class MainActivity : FragmentActivity() {

    private var backgroundedAtElapsedMs: Long = 0L
    private val autoLockSignal = mutableIntStateOf(0)
    private val pendingInviteLink = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        super.onCreate(savedInstanceState)

        captureInviteDeepLink(intent)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        setContent {
            GhostRoomTheme {
                AppNavGraph(
                    autoLockTrigger = autoLockSignal.intValue,
                    pendingInviteRaw = pendingInviteLink.value,
                    onConsumePendingInvite = { pendingInviteLink.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureInviteDeepLink(intent)
    }

    override fun onStop() {
        super.onStop()
        backgroundedAtElapsedMs = SystemClock.elapsedRealtime()
    }

    override fun onStart() {
        super.onStart()
        val stoppedAt = backgroundedAtElapsedMs
        if (stoppedAt > 0L) {
            val elapsedSec = (SystemClock.elapsedRealtime() - stoppedAt) / 1000L
            val timeoutSec = KeystoreManager.getAutoLockTimeoutSeconds(this)
            val callActive = WebRtcSessionHolder.current()?.dataOnly == false
            if (!callActive && GhostDatabase.isInitialized() && elapsedSec >= timeoutSec) {
                GhostDatabase.checkpointAndClose()
                autoLockSignal.intValue += 1
            }
            backgroundedAtElapsedMs = 0L
        }
    }

    override fun onResume() {
        super.onResume()
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
    }

    private fun captureInviteDeepLink(intent: Intent?) {
        val raw = intent?.dataString ?: return
        if (raw.startsWith(PairingInvite.LINK_PREFIX)) {
            pendingInviteLink.value = raw
        }
    }
}
