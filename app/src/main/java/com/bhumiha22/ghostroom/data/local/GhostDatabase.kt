package com.bhumiha22.ghostroom.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.bhumiha22.ghostroom.data.crypto.GhostCipher
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * SQLCipher 4.x encrypted Room database hardened with:
 * - `PRAGMA cipher_memory_security = ON` (locks & zeroes allocated SQLCipher heap memory)
 * - `PRAGMA secure_delete = ON` (immediately zeroes deleted / expired TTL rows)
 * - `PRAGMA temp_store = MEMORY` (keeps temporary tables off flash storage)
 * - `PRAGMA auto_vacuum = FULL` (reclaims freed pages promptly)
 * - `clearPassphrase = true` inside [SupportOpenHelperFactory]
 *
 * Strictly deferred until after successful unlock via [getInstance].
 */
@Database(
    entities = [PeerEntity::class, MessageEntity::class],
    version = 1,
    exportSchema = false
)
abstract class GhostDatabase : RoomDatabase() {

    abstract fun peerDao(): PeerDao
    abstract fun messageDao(): MessageDao

    companion object {
        const val DATABASE_NAME = "ghostroom_vault.db"

        @Volatile
        private var instance: GhostDatabase? = null

        @Volatile
        private var sqlCipherLoaded = false

        fun isInitialized(): Boolean = instance != null

        fun getInstance(context: Context): GhostDatabase {
            return instance ?: synchronized(this) {
                instance ?: buildDatabase(context.applicationContext).also { created ->
                    instance = created
                }
            }
        }

        fun checkpointAndClose() {
            synchronized(this) {
                runCatching {
                    instance?.openHelper?.writableDatabase?.execSQL("PRAGMA wal_checkpoint(TRUNCATE);")
                }
                runCatching { instance?.close() }
                instance = null
            }
        }

        fun closeAndReset() {
            synchronized(this) {
                runCatching { instance?.close() }
                instance = null
            }
        }

        private fun buildDatabase(appContext: Context): GhostDatabase {
            if (!sqlCipherLoaded) {
                System.loadLibrary("sqlcipher")
                sqlCipherLoaded = true
            }
            val hook = object : SQLiteDatabaseHook {
                override fun preKey(connection: SQLiteConnection) {
                    runCatching {
                        connection.execute("PRAGMA cipher_memory_security = ON;", null, null)
                    }
                }

                override fun postKey(connection: SQLiteConnection) {
                    runCatching {
                        connection.execute("PRAGMA secure_delete = ON;", null, null)
                        connection.execute("PRAGMA temp_store = MEMORY;", null, null)
                        connection.execute("PRAGMA auto_vacuum = FULL;", null, null)
                    }
                }
            }

            val passphrase = KeystoreManager.getOrCreateDatabasePassphrase(appContext)
            val factory = SupportOpenHelperFactory(
                passphrase.copyOf(),
                hook,
                true
            )
            GhostCipher.zeroize(passphrase)

            return Room.databaseBuilder(
                appContext,
                GhostDatabase::class.java,
                DATABASE_NAME
            )
                .openHelperFactory(factory)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
        }
    }
}
