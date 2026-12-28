package com.bhumiha22.ghostroom.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.bhumiha22.ghostroom.data.crypto.KeystoreManager
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * SQLCipher-encrypted Room database.
 * Must only be initialized via [getInstance] after explicit user unlock (never in Application.onCreate).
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
            val passphrase = KeystoreManager.getOrCreateDatabasePassphrase(appContext)
            val factory = SupportOpenHelperFactory(passphrase.copyOf())
            passphrase.fill(0)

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
