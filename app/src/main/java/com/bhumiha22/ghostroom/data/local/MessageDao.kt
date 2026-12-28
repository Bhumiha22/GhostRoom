package com.bhumiha22.ghostroom.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {

    @Query(
        """
        SELECT * FROM messages
        WHERE peerId = :peerId
          AND (expiresAtMs IS NULL OR expiresAtMs > :nowMs)
        ORDER BY timestampMs ASC
        """
    )
    fun observeMessagesForPeer(peerId: String, nowMs: Long): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: MessageEntity)

    @Query("UPDATE messages SET deliveryState = :state WHERE id = :messageId")
    suspend fun updateDeliveryState(messageId: String, state: String)

    @Query("DELETE FROM messages WHERE expiresAtMs IS NOT NULL AND expiresAtMs <= :nowMs")
    suspend fun purgeExpired(nowMs: Long): Int

    @Query("DELETE FROM messages WHERE peerId = :peerId")
    suspend fun deleteForPeer(peerId: String)

    @Query(
        """
        SELECT * FROM messages
        WHERE peerId = :peerId
          AND (expiresAtMs IS NULL OR expiresAtMs > :nowMs)
        ORDER BY timestampMs DESC
        LIMIT 1
        """
    )
    suspend fun getLatestForPeer(peerId: String, nowMs: Long): MessageEntity?
}
