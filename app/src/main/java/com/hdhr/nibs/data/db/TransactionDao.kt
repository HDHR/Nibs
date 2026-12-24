package com.hdhr.nibs.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionDao {
    @Query("SELECT * FROM transactions WHERE isDeleted = 0 ORDER BY localDate DESC, postedAtMillis DESC, id DESC")
    fun observeActiveTransactions(): Flow<List<TransactionEntity>>

    @Insert
    suspend fun insert(entity: TransactionEntity): Long

    @Query("SELECT EXISTS(SELECT 1 FROM transactions WHERE sourceKey = :sourceKey AND sourcePostTime = :sourcePostTime)")
    suspend fun existsBySource(sourceKey: String, sourcePostTime: Long): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM transactions
            WHERE isManual = 0
              AND LOWER(merchant) = :merchantLower
              AND amountIdr = :amountIdr
              AND postedAtMillis BETWEEN :minTime AND :maxTime
        )
        """,
    )
    suspend fun existsNonManualDuplicateInWindow(
        merchantLower: String,
        amountIdr: Long,
        minTime: Long,
        maxTime: Long,
    ): Boolean

    @Query("UPDATE transactions SET isDeleted = :deleted WHERE id = :id")
    suspend fun setDeleted(id: Long, deleted: Boolean)
}
