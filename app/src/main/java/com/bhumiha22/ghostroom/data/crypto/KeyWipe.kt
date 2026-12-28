package com.bhumiha22.ghostroom.data.crypto

import android.content.Context
import android.content.Intent
import com.bhumiha22.ghostroom.data.local.GhostDatabase
import com.bhumiha22.ghostroom.data.network.WebRtcSessionHolder
import com.bhumiha22.ghostroom.service.CallForegroundService
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom

/**
 * Performs an irreversible cryptographic & storage wipe used by the Decoy PIN path,
 * optional brute-force auto-wipe, and explicit panic actions.
 */
object KeyWipe {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    fun wipeAll(context: Context): Boolean {
        val appContext = context.applicationContext
        var allSucceeded = true

        // 1. Terminate live WebRTC media/E2EE keys and stop foreground call service.
        runCatching { WebRtcSessionHolder.clearAndDispose() }
            .onFailure { allSucceeded = false }

        runCatching {
            val stopIntent = Intent(appContext, CallForegroundService::class.java).apply {
                action = CallForegroundService.ACTION_STOP
            }
            appContext.stopService(stopIntent)
        }.onFailure { allSucceeded = false }

        // 2. Truncate WAL if open and close SQLCipher instance cleanly.
        runCatching { GhostDatabase.checkpointAndClose() }
            .onFailure { allSucceeded = false }

        // 3. Multi-pass overwrite (random + zero) and delete DB + WAL/SHM/journal sidecars.
        runCatching {
            val dbName = GhostDatabase.DATABASE_NAME
            val baseFile = appContext.getDatabasePath(dbName)
            listOf(
                baseFile,
                File(baseFile.path + "-wal"),
                File(baseFile.path + "-shm"),
                File(baseFile.path + "-journal")
            ).forEach { file ->
                if (file.exists()) {
                    overwriteFileTwoPass(file)
                    if (!file.delete()) allSucceeded = false
                }
            }
            appContext.deleteDatabase(dbName)
        }.onFailure { allSucceeded = false }

        // 4. Destroy all hardware/platform AndroidKeyStore entries.
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            listOf(
                KeystoreManager.MASTER_KEY_ALIAS,
                KeystoreManager.IDENTITY_KEY_ALIAS
            ).forEach { alias ->
                if (ks.containsAlias(alias)) ks.deleteEntry(alias)
            }
        }.onFailure { allSucceeded = false }

        // 5. Clear vault preferences, diagnostic reports, cacheDir, and codeCacheDir.
        runCatching {
            appContext.getSharedPreferences(KeystoreManager.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
            appContext.deleteSharedPreferences(KeystoreManager.PREFS_NAME)
        }.onFailure { allSucceeded = false }

        runCatching { com.bhumiha22.ghostroom.data.local.CrashReporter.clear(appContext) }
        runCatching { appContext.cacheDir?.deleteRecursively() }
        runCatching { appContext.codeCacheDir?.deleteRecursively() }

        return allSucceeded
    }

    private fun overwriteFileTwoPass(file: File) {
        val length = file.length()
        if (length <= 0L) return
        val maxOverwriteBytes = minOf(length, 4L * 1024L * 1024L)
        val buffer = ByteArray(8192)
        val rng = SecureRandom()
        try {
            // Pass 1: cryptographic random bytes
            file.outputStream().use { out ->
                var written = 0L
                while (written < maxOverwriteBytes) {
                    rng.nextBytes(buffer)
                    val chunk = minOf(buffer.size.toLong(), maxOverwriteBytes - written).toInt()
                    out.write(buffer, 0, chunk)
                    written += chunk
                }
                out.flush()
            }
            // Pass 2: zeros
            buffer.fill(0)
            file.outputStream().use { out ->
                var written = 0L
                while (written < maxOverwriteBytes) {
                    val chunk = minOf(buffer.size.toLong(), maxOverwriteBytes - written).toInt()
                    out.write(buffer, 0, chunk)
                    written += chunk
                }
                out.flush()
            }
        } catch (_: Exception) {
            // Best effort before unlink.
        } finally {
            buffer.fill(0)
        }
    }
}
