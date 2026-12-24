package com.hdhr.nibs.data.repo

import com.hdhr.nibs.data.db.TransactionDao
import com.hdhr.nibs.data.db.TransactionEntity
import com.hdhr.nibs.data.db.UnmatchedNotificationDao
import com.hdhr.nibs.data.db.UnmatchedNotificationEntity
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

interface TransactionRepository {
    fun observeTransactions(): Flow<List<TransactionEntity>>
    fun observeUnmatched(): Flow<List<UnmatchedNotificationEntity>>
    suspend fun saveCapturedNotification(
        merchant: String,
        amountIdr: Long,
        postTimeMillis: Long,
        sourceKey: String,
        rawText: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean
    suspend fun addManualTransaction(
        merchant: String,
        amountIdr: Long,
        postedAtMillis: Long,
        localDate: LocalDate,
    ): Long
    suspend fun logUnmatchedNotification(
        title: String,
        text: String,
        postTimeMillis: Long,
        reason: String,
    )
    suspend fun softDelete(id: Long)
    suspend fun undoDelete(id: Long)
    suspend fun clearUnmatchedLog()
}

class DefaultTransactionRepository(
    private val transactionDao: TransactionDao,
    private val unmatchedDao: UnmatchedNotificationDao,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
) : TransactionRepository {

    override fun observeTransactions(): Flow<List<TransactionEntity>> =
        transactionDao.observeActiveTransactions()

    override fun observeUnmatched(): Flow<List<UnmatchedNotificationEntity>> =
        unmatchedDao.observeLatest()

    override suspend fun saveCapturedNotification(
        merchant: String,
        amountIdr: Long,
        postTimeMillis: Long,
        sourceKey: String,
        rawText: String,
        zoneId: ZoneId,
    ): Boolean {
        var inserted = false
        val merchantLower = merchant.lowercase(Locale.ROOT)
        val minTime = if (postTimeMillis < DEDUP_WINDOW_MILLIS) 0L else postTimeMillis - DEDUP_WINDOW_MILLIS
        val maxTime = if (Long.MAX_VALUE - postTimeMillis < DEDUP_WINDOW_MILLIS) {
            Long.MAX_VALUE
        } else {
            postTimeMillis + DEDUP_WINDOW_MILLIS
        }
        val localDate = Instant.ofEpochMilli(postTimeMillis).atZone(zoneId).toLocalDate().toString()

        runInTransaction {
            val isDuplicate = transactionDao.existsBySource(sourceKey, postTimeMillis) ||
                transactionDao.existsNonManualDuplicateInWindow(
                    merchantLower = merchantLower,
                    amountIdr = amountIdr,
                    minTime = minTime,
                    maxTime = maxTime,
                )
            if (!isDuplicate) {
                transactionDao.insert(
                    TransactionEntity(
                        merchant = merchant,
                        amountIdr = amountIdr,
                        postedAtMillis = postTimeMillis,
                        localDate = localDate,
                        isManual = false,
                        isDeleted = false,
                        sourceKey = sourceKey,
                        sourcePostTime = postTimeMillis,
                        rawText = rawText,
                    ),
                )
                inserted = true
            }
        }
        return inserted
    }

    override suspend fun addManualTransaction(
        merchant: String,
        amountIdr: Long,
        postedAtMillis: Long,
        localDate: LocalDate,
    ): Long = transactionDao.insert(
        TransactionEntity(
            merchant = merchant,
            amountIdr = amountIdr,
            postedAtMillis = postedAtMillis,
            localDate = localDate.toString(),
            isManual = true,
            isDeleted = false,
        ),
    )

    override suspend fun logUnmatchedNotification(
        title: String,
        text: String,
        postTimeMillis: Long,
        reason: String,
    ) {
        runInTransaction {
            unmatchedDao.insert(
                UnmatchedNotificationEntity(
                    title = title,
                    text = text,
                    postedAtMillis = postTimeMillis,
                    reason = reason,
                ),
            )
            unmatchedDao.pruneToLatest(MAX_UNMATCHED_ROWS)
        }
    }

    override suspend fun softDelete(id: Long) {
        transactionDao.setDeleted(id, deleted = true)
    }

    override suspend fun undoDelete(id: Long) {
        transactionDao.setDeleted(id, deleted = false)
    }

    override suspend fun clearUnmatchedLog() {
        unmatchedDao.clearAll()
    }

    companion object {
        const val DEDUP_WINDOW_MILLIS = 60_000L
        const val MAX_UNMATCHED_ROWS = 50
    }
}
