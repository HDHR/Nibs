package com.hdhr.nibs.data.repo

import com.hdhr.nibs.data.db.PendingForwardDao
import com.hdhr.nibs.data.db.PendingForwardEntity
import com.hdhr.nibs.data.db.TransactionDao
import com.hdhr.nibs.data.db.TransactionEntity
import com.hdhr.nibs.data.db.UnmatchedNotificationDao
import com.hdhr.nibs.data.db.UnmatchedNotificationEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

interface TransactionRepository {
    fun observeTransactions(): Flow<List<TransactionEntity>>
    fun observeUnmatched(): Flow<List<UnmatchedNotificationEntity>>
    fun observePendingForwards(): Flow<List<PendingForwardEntity>> = emptyFlow()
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
        forwardToBridge: Boolean = false,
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
    suspend fun listPendingForwards(): List<PendingForwardEntity> = emptyList()
    suspend fun deletePendingForward(id: Long) = Unit
    suspend fun recordForwardFailure(id: Long, attempts: Int, error: String) = Unit
}

class DefaultTransactionRepository(
    private val transactionDao: TransactionDao,
    private val unmatchedDao: UnmatchedNotificationDao,
    private val pendingForwardDao: PendingForwardDao? = null,
    private val shouldEnqueueForward: () -> Boolean = { false },
    private val onForwardEnqueued: () -> Unit = {},
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) : TransactionRepository {

    override fun observeTransactions(): Flow<List<TransactionEntity>> =
        transactionDao.observeActiveTransactions()

    override fun observeUnmatched(): Flow<List<UnmatchedNotificationEntity>> =
        unmatchedDao.observeLatest()

    override fun observePendingForwards(): Flow<List<PendingForwardEntity>> =
        pendingForwardDao?.observePending() ?: emptyFlow()

    override suspend fun saveCapturedNotification(
        merchant: String,
        amountIdr: Long,
        postTimeMillis: Long,
        sourceKey: String,
        rawText: String,
        zoneId: ZoneId,
    ): Boolean {
        var inserted = false
        var enqueued = false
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
                val txId = transactionDao.insert(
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
                if (pendingForwardDao != null && shouldEnqueueForward()) {
                    pendingForwardDao.insert(
                        PendingForwardEntity(
                            transactionId = txId,
                            idempotencyKey = idGenerator(),
                            merchant = merchant,
                            amountIdr = amountIdr,
                            postedAtMillis = postTimeMillis,
                            localDate = localDate,
                            createdAtMillis = clockMillis(),
                        ),
                    )
                    enqueued = true
                }
            }
        }
        if (enqueued) {
            onForwardEnqueued()
        }
        return inserted
    }

    override suspend fun addManualTransaction(
        merchant: String,
        amountIdr: Long,
        postedAtMillis: Long,
        localDate: LocalDate,
        forwardToBridge: Boolean,
    ): Long {
        var txId = 0L
        var enqueued = false
        runInTransaction {
            txId = transactionDao.insert(
                TransactionEntity(
                    merchant = merchant,
                    amountIdr = amountIdr,
                    postedAtMillis = postedAtMillis,
                    localDate = localDate.toString(),
                    isManual = true,
                    isDeleted = false,
                ),
            )
            if (forwardToBridge && pendingForwardDao != null && shouldEnqueueForward()) {
                pendingForwardDao.insert(
                    PendingForwardEntity(
                        transactionId = txId,
                        idempotencyKey = idGenerator(),
                        merchant = merchant,
                        amountIdr = amountIdr,
                        postedAtMillis = postedAtMillis,
                        localDate = localDate.toString(),
                        createdAtMillis = clockMillis(),
                    ),
                )
                enqueued = true
            }
        }
        if (enqueued) {
            onForwardEnqueued()
        }
        return txId
    }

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

    override suspend fun listPendingForwards(): List<PendingForwardEntity> =
        pendingForwardDao?.listPending() ?: emptyList()

    override suspend fun deletePendingForward(id: Long) {
        pendingForwardDao?.deleteById(id)
    }

    override suspend fun recordForwardFailure(id: Long, attempts: Int, error: String) {
        pendingForwardDao?.recordFailure(id, attempts, error)
    }

    companion object {
        const val DEDUP_WINDOW_MILLIS = 60_000L
        const val MAX_UNMATCHED_ROWS = 50
    }
}
