package com.bhumiha22.ghostroom

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import com.bhumiha22.ghostroom.ui.navigation.AppNavGraph
import com.bhumiha22.ghostroom.ui.theme.GhostRoomTheme

/**
 * Single-activity host extending [FragmentActivity] for [androidx.biometric.BiometricPrompt].
 * Keeps [WindowManager.LayoutParams.FLAG_SECURE] permanently enabled to block screenshots,
 * screen recording, and task-switcher snapshots.
 */
class MainActivity : FragmentActivity() {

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
                AppNavGraph()
            }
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
