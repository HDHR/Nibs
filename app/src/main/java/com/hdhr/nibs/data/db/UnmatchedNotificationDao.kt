package com.hdhr.nibs.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface UnmatchedNotificationDao {
    @Query("SELECT * FROM unmatched_notifications ORDER BY postedAtMillis DESC, id DESC")
    fun observeLatest(): Flow<List<UnmatchedNotificationEntity>>

    @Insert
    suspend fun insert(entity: UnmatchedNotificationEntity): Long

    @Query(
        """
        DELETE FROM unmatched_notifications
        WHERE id NOT IN (
            SELECT id FROM unmatched_notifications
            ORDER BY postedAtMillis DESC, id DESC
            LIMIT :limit
        )
        """,
    )
    suspend fun pruneToLatest(limit: Int = 50)

    @Query("DELETE FROM unmatched_notifications")
    suspend fun clearAll()
}
