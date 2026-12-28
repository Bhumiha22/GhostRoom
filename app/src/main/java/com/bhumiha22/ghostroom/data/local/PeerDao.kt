package com.bhumiha22.ghostroom.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PeerDao {

    @Query("SELECT * FROM peers ORDER BY lastMessageAtMs DESC")
    fun observeAll(): Flow<List<PeerEntity>>

    @Query("SELECT * FROM peers WHERE peerId = :peerId LIMIT 1")
    fun observeById(peerId: String): Flow<PeerEntity?>

    @Query("SELECT * FROM peers WHERE peerId = :peerId LIMIT 1")
    suspend fun getById(peerId: String): PeerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(peer: PeerEntity)

    @Query(
        """
        UPDATE peers
        SET keyStatus = :status, verifiedAtMs = :verifiedAtMs
        WHERE peerId = :peerId
        """
    )
    suspend fun updateVerification(peerId: String, status: String, verifiedAtMs: Long?)

    @Query(
        """
        UPDATE peers
        SET keyStatus = :status,
            publicKeyB64 = :publicKeyB64,
            safetyNumber = :safetyNumber,
            verifiedAtMs = :verifiedAtMs
        WHERE peerId = :peerId
        """
    )
    suspend fun updateKeyAndVerification(
        peerId: String,
        publicKeyB64: String,
        safetyNumber: String,
        status: String,
        verifiedAtMs: Long?
    )

    @Query(
        """
        UPDATE peers
        SET lastMessagePreview = :preview, lastMessageAtMs = :timestampMs
        WHERE peerId = :peerId
        """
    )
    suspend fun updateLastMessage(peerId: String, preview: String, timestampMs: Long)

    @Query("DELETE FROM peers WHERE peerId = :peerId")
    suspend fun deleteById(peerId: String)
}
