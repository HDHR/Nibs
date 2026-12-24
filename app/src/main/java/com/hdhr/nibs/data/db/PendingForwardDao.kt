package com.hdhr.nibs.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingForwardDao {
    @Query("SELECT * FROM pending_forwards ORDER BY createdAtMillis ASC, id ASC")
    fun observePending(): Flow<List<PendingForwardEntity>>

    @Query("SELECT * FROM pending_forwards ORDER BY createdAtMillis ASC, id ASC")
    suspend fun listPending(): List<PendingForwardEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entity: PendingForwardEntity): Long

    @Query("DELETE FROM pending_forwards WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE pending_forwards SET attempts = :attempts, lastError = :error WHERE id = :id")
    suspend fun recordFailure(id: Long, attempts: Int, error: String)
}
