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
 * Performs an irreversible cryptographic & storage wipe used by the Decoy PIN panic path
 * and explicit user panic actions.
 */
object KeyWipe {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    /**
     * Destroys active call/media state, closes and deletes the SQLCipher database (plus WAL/SHM/
     * journal files after overwriting), removes AndroidKeyStore aliases, and clears preferences.
     */
    fun wipeAll(context: Context): Boolean {
        val appContext = context.applicationContext
        var allSucceeded = true

        // 1. Terminate any live WebRTC session and stop the call foreground service.
        runCatching {
            WebRtcSessionHolder.clearAndDispose()
        }.onFailure { allSucceeded = false }

        runCatching {
            val stopIntent = Intent(appContext, CallForegroundService::class.java).apply {
                action = CallForegroundService.ACTION_STOP
            }
            appContext.stopService(stopIntent)
        }.onFailure { allSucceeded = false }

        // 2. Close the encrypted Room/SQLCipher instance without initializing a new one.
        runCatching {
            GhostDatabase.closeAndReset()
        }.onFailure { allSucceeded = false }

        // 3. Overwrite & delete SQLCipher database and sidecar WAL/SHM/journal files.
        runCatching {
            val dbName = GhostDatabase.DATABASE_NAME
            val baseFile = appContext.getDatabasePath(dbName)
            val candidates = listOf(
                baseFile,
                File(baseFile.path + "-wal"),
                File(baseFile.path + "-shm"),
                File(baseFile.path + "-journal")
            )
            candidates.forEach { file ->
                if (file.exists()) {
                    overwriteFile(file)
                    if (!file.delete()) {
                        allSucceeded = false
                    }
                }
            }
            appContext.deleteDatabase(dbName)
        }.onFailure { allSucceeded = false }

        // 4. Delete all GhostRoom keys from the hardware/platform AndroidKeyStore.
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            listOf(
                KeystoreManager.MASTER_KEY_ALIAS,
                KeystoreManager.IDENTITY_KEY_ALIAS
            ).forEach { alias ->
                if (ks.containsAlias(alias)) {
                    ks.deleteEntry(alias)
                }
            }
        }.onFailure { allSucceeded = false }

        // 5. Clear vault preferences and app cache.
        runCatching {
            appContext.getSharedPreferences(KeystoreManager.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
            appContext.deleteSharedPreferences(KeystoreManager.PREFS_NAME)
        }.onFailure { allSucceeded = false }

        runCatching {
            appContext.cacheDir?.deleteRecursively()
        }

        return allSucceeded
    }

    private fun overwriteFile(file: File) {
        val length = file.length()
        if (length <= 0L) return
        val maxOverwriteBytes = minOf(length, 2L * 1024L * 1024L)
        val buffer = ByteArray(8192)
        val rng = SecureRandom()
        runCatching {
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
        }
        buffer.fill(0)
    }
}
