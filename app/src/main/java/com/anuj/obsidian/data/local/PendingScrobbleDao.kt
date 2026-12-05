package com.anuj.obsidian.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.anuj.obsidian.data.model.PendingScrobbleEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingScrobbleDao {
    @Query("SELECT * FROM pending_scrobbles ORDER BY timestampEpochSec ASC")
    suspend fun getAllPending(): List<PendingScrobbleEntity>

    @Query("SELECT COUNT(*) FROM pending_scrobbles")
    fun observePendingCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(scrobble: PendingScrobbleEntity): Long

    @Delete
    suspend fun delete(scrobble: PendingScrobbleEntity)

    @Query("DELETE FROM pending_scrobbles WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("UPDATE pending_scrobbles SET retryCount = retryCount + 1, lastAttemptMs = :attemptMs WHERE id = :id")
    suspend fun incrementRetry(id: Long, attemptMs: Long = System.currentTimeMillis())

    @Query("DELETE FROM pending_scrobbles")
    suspend fun clearAll()
}
