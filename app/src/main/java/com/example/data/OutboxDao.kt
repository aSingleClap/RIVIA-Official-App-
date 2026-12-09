package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface OutboxDao {
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insert(item: OutboxItem): Long

  @Query("SELECT * FROM tablet_outbox WHERE nextTryAtMs <= :nowMs ORDER BY createdAtMs ASC, id ASC")
  suspend fun getDueOldestFirst(nowMs: Long): List<OutboxItem>

  @Query("DELETE FROM tablet_outbox WHERE id = :id")
  suspend fun deleteById(id: Long)

  @Query(
    "UPDATE tablet_outbox SET attempts = :attempts, nextTryAtMs = :nextTryAtMs, lastError = :lastError WHERE id = :id"
  )
  suspend fun updateAttempt(id: Long, attempts: Int, nextTryAtMs: Long, lastError: String?)

  @Query("SELECT COUNT(*) FROM tablet_outbox")
  suspend fun count(): Int

  @Query("SELECT COUNT(*) FROM tablet_outbox")
  fun observeCount(): Flow<Int>

  @Query("DELETE FROM tablet_outbox WHERE createdAtMs < :cutoffMs")
  suspend fun deleteOlderThan(cutoffMs: Long): Int

  @Query(
    "SELECT id FROM tablet_outbox WHERE kind = 'image' ORDER BY createdAtMs ASC, id ASC LIMIT :limit"
  )
  suspend fun oldestImageIds(limit: Int): List<Long>

  @Query("SELECT id FROM tablet_outbox ORDER BY createdAtMs ASC, id ASC LIMIT :limit")
  suspend fun oldestIds(limit: Int): List<Long>
}
