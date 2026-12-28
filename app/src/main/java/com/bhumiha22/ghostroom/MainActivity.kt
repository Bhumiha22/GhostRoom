package com.bhumiha22.ghostroom

import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import androidx.fragment.app.FragmentActivity
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import com.bhumiha22.ghostroom.data.local.GhostDatabase
import com.bhumiha22.ghostroom.data.network.WebRtcSessionHolder
import com.bhumiha22.ghostroom.ui.navigation.AppNavGraph
import com.bhumiha22.ghostroom.ui.theme.GhostRoomTheme

/**
 * Single-activity host extending [FragmentActivity] for [androidx.biometric.BiometricPrompt].
 * - Keeps [WindowManager.LayoutParams.FLAG_SECURE] permanently active (blocks screenshots,
 *   screen recording, and recents snapshots).
 * - Automatically locks the vault and closes the SQLCipher handle when backgrounded beyond the
 *   configured timeout (unless an active encrypted call is in progress).
 */
class MainActivity : FragmentActivity() {

    private var backgroundedAtElapsedMs: Long = 0L
    private val autoLockSignal = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        setContent {
            GhostRoomTheme {
                AppNavGraph(autoLockTrigger = autoLockSignal.intValue)
            }
        }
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
            val callActive = WebRtcSessionHolder.current() != null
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
}
