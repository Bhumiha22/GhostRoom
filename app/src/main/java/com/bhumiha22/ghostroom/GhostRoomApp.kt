package com.bhumiha22.ghostroom

import android.app.Application
import com.bhumiha22.ghostroom.data.local.CrashReporter
import com.bhumiha22.ghostroom.service.CallForegroundService

/**
 * Application entry point.
 * Deliberately does NOT touch or initialize GhostDatabase; database initialization is strictly
 * gated behind successful authentication inside LockScreen / AppNavGraph.
 */
class GhostRoomApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        CallForegroundService.ensureNotificationChannel(this)
    }
}
