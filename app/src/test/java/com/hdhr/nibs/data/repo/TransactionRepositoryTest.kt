package com.hdhr.nibs.data.repo

import com.hdhr.nibs.data.db.PendingForwardDao
import com.hdhr.nibs.data.db.PendingForwardEntity
import com.hdhr.nibs.data.db.TransactionDao
import com.hdhr.nibs.data.db.TransactionEntity
import com.hdhr.nibs.data.db.UnmatchedNotificationDao
import com.hdhr.nibs.data.db.UnmatchedNotificationEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class TransactionRepositoryTest {

    private val jakartaZone = ZoneId.of("Asia/Jakarta")

    @Test
    fun `saves captured notification with localDate in given ZoneId`() = runTest {
        val repo = createRepo()
        val postTime = Instant.parse("2026-12-22T18:00:00Z").toEpochMilli()

        val inserted = repo.saveCapturedNotification(
            merchant = "ShopeePay",
            amountIdr = 496_522L,
            postTimeMillis = postTime,
            sourceKey = "k1",
            rawText = "Transaksi Rp496.522 sukses.",
            zoneId = jakartaZone,
        )

        assertTrue(inserted)
        val rows = repo.observeTransactions().first()
        assertEquals(1, rows.size)
        assertEquals("2026-12-23", rows.first().localDate)
        assertEquals("ShopeePay", rows.first().merchant)
        assertEquals(496_522L, rows.first().amountIdr)
        assertFalse(rows.first().isManual)
    }

    @Test
    fun `ignores exact sourceKey and sourcePostTime repost`() = runTest {
        val repo = createRepo()
        val first = repo.saveCapturedNotification("DANA", 499_599L, 1_000_000L, "k1", "raw", jakartaZone)
        val second = repo.saveCapturedNotification("DANA", 499_599L, 1_000_000L, "k1", "raw", jakartaZone)

        assertTrue(first)
        assertFalse(second)
        assertEquals(1, repo.observeTransactions().first().size)
    }

    @Test
    fun `deduplicates non-manual duplicates inside 60s window inclusively and allows after 60s`() = runTest {
        val repo = createRepo()
        val t0 = 1_000_000L

        assertTrue(repo.saveCapturedNotification("ShopeePay", 50_000L, t0, "k1", "raw", jakartaZone))
        assertFalse(repo.saveCapturedNotification("shopeepay", 50_000L, t0 + 60_000L, "k2", "raw", jakartaZone))
        assertTrue(repo.saveCapturedNotification("ShopeePay", 50_000L, t0 + 60_001L, "k3", "raw", jakartaZone))
        assertEquals(2, repo.observeTransactions().first().size)
    }

    @Test
    fun `soft-deleted row hides from active list, still blocks dedup, and undo restores it`() = runTest {
        val repo = createRepo()
        val t0 = 1_000_000L
        assertTrue(repo.saveCapturedNotification("DANA", 499_599L, t0, "k1", "raw", jakartaZone))
        val id = repo.observeTransactions().first().single().id

        repo.softDelete(id)
        assertTrue(repo.observeTransactions().first().isEmpty())

        assertFalse(repo.saveCapturedNotification("DANA", 499_599L, t0, "k1", "raw", jakartaZone))
        assertFalse(repo.saveCapturedNotification("dana", 499_599L, t0 + 15_000L, "k2", "raw", jakartaZone))

        repo.undoDelete(id)
        val restored = repo.observeTransactions().first()
        assertEquals(1, restored.size)
        assertEquals(id, restored.single().id)
    }

    @Test
    fun `manual entry does not suppress incoming Honest notification in same 60s window`() = runTest {
        val repo = createRepo()
        val t0 = 1_000_000L
        repo.addManualTransaction("ShopeePay", 50_000L, t0, LocalDate.of(2026, 12, 22))

        val inserted = repo.saveCapturedNotification("ShopeePay", 50_000L, t0 + 10_000L, "k1", "raw", jakartaZone)

        assertTrue(inserted)
        assertEquals(2, repo.observeTransactions().first().size)
    }

    @Test
    fun `unmatched log prunes to latest 50 rows and clears cleanly`() = runTest {
        val repo = createRepo()
        repeat(55) { i ->
            repo.logUnmatchedNotification("Title $i", "Text $i", 1_000L + i, "not_success_transaction")
        }

        val logged = repo.observeUnmatched().first()
        assertEquals(50, logged.size)
        assertEquals("Title 54", logged.first().title)
        assertEquals("Title 5", logged.last().title)

        repo.clearUnmatchedLog()
        assertTrue(repo.observeUnmatched().first().isEmpty())
    }

    @Test
    fun `enqueues outbox only when bridge enabled and notification is not duplicate`() = runTest {
        var bridgeEnabled = false
        var callbacks = 0
        val pendingDao = FakePendingForwardDao()
        val repo = DefaultTransactionRepository(
            transactionDao = FakeTransactionDao(),
            unmatchedDao = FakeUnmatchedNotificationDao(),
            pendingForwardDao = pendingDao,
            shouldEnqueueForward = { bridgeEnabled },
            onForwardEnqueued = { callbacks++ },
            idGenerator = { "uuid-1" },
            clockMillis = { 999L },
        )

        assertTrue(repo.saveCapturedNotification("ShopeePay", 496_522L, 1_000_000L, "k1", "raw", jakartaZone))
        assertTrue(repo.listPendingForwards().isEmpty())
        assertEquals(0, callbacks)

        bridgeEnabled = true
        // Duplicate of k1 must NOT enqueue
        assertFalse(repo.saveCapturedNotification("ShopeePay", 496_522L, 1_000_000L, "k1", "raw", jakartaZone))
        assertTrue(repo.listPendingForwards().isEmpty())
        assertEquals(0, callbacks)

        assertTrue(repo.saveCapturedNotification("DANA", 499_599L, 2_000_000L, "k2", "raw", jakartaZone))
        val queued = repo.listPendingForwards()
        assertEquals(1, queued.size)
        assertEquals("uuid-1", queued.single().idempotencyKey)
        assertEquals("DANA", queued.single().merchant)
        assertEquals(499_599L, queued.single().amountIdr)
        assertEquals(1, callbacks)
    }

    @Test
    fun `manual transaction enqueues only when forwardToBridge is true and bridge enabled`() = runTest {
        val pendingDao = FakePendingForwardDao()
        var callbacks = 0
        val repo = DefaultTransactionRepository(
            transactionDao = FakeTransactionDao(),
            unmatchedDao = FakeUnmatchedNotificationDao(),
            pendingForwardDao = pendingDao,
            shouldEnqueueForward = { true },
            onForwardEnqueued = { callbacks++ },
            idGenerator = { "uuid-manual" },
            clockMillis = { 123L },
        )

        repo.addManualTransaction("Kopi", 25_000L, 1_000L, LocalDate.of(2026, 12, 24), forwardToBridge = false)
        assertTrue(repo.listPendingForwards().isEmpty())
        assertEquals(0, callbacks)

        repo.addManualTransaction("Teh", 15_000L, 2_000L, LocalDate.of(2026, 12, 24), forwardToBridge = true)
        assertEquals(1, repo.listPendingForwards().size)
        assertEquals("Teh", repo.listPendingForwards().single().merchant)
        assertEquals(1, callbacks)
    }

    private fun createRepo(): DefaultTransactionRepository =
        DefaultTransactionRepository(
            transactionDao = FakeTransactionDao(),
            unmatchedDao = FakeUnmatchedNotificationDao(),
        )
}

private class FakeTransactionDao : TransactionDao {
    private var nextId = 1L
    private val rows = MutableStateFlow<List<TransactionEntity>>(emptyList())

    override fun observeActiveTransactions(): Flow<List<TransactionEntity>> =
        rows.map { list ->
            list.filter { !it.isDeleted }
                .sortedWith(
                    compareByDescending<TransactionEntity> { it.localDate }
                        .thenByDescending { it.postedAtMillis }
                        .thenByDescending { it.id },
                )
        }

    override suspend fun insert(entity: TransactionEntity): Long {
        val id = nextId++
        rows.value = rows.value + entity.copy(id = id)
        return id
    }

    override suspend fun existsBySource(sourceKey: String, sourcePostTime: Long): Boolean =
        rows.value.any { it.sourceKey == sourceKey && it.sourcePostTime == sourcePostTime }

    override suspend fun existsNonManualDuplicateInWindow(
        merchantLower: String,
        amountIdr: Long,
        minTime: Long,
        maxTime: Long,
    ): Boolean =
        rows.value.any {
            !it.isManual &&
                it.merchant.lowercase() == merchantLower &&
                it.amountIdr == amountIdr &&
                it.postedAtMillis in minTime..maxTime
        }

    override suspend fun setDeleted(id: Long, deleted: Boolean) {
        rows.value = rows.value.map { if (it.id == id) it.copy(isDeleted = deleted) else it }
    }
}

private class FakeUnmatchedNotificationDao : UnmatchedNotificationDao {
    private var nextId = 1L
    private val rows = MutableStateFlow<List<UnmatchedNotificationEntity>>(emptyList())

    override fun observeLatest(): Flow<List<UnmatchedNotificationEntity>> =
        rows.map { list ->
            list.sortedWith(
                compareByDescending<UnmatchedNotificationEntity> { it.postedAtMillis }
                    .thenByDescending { it.id },
            )
        }

    override suspend fun insert(entity: UnmatchedNotificationEntity): Long {
        val id = nextId++
        rows.value = rows.value + entity.copy(id = id)
        return id
    }

    override suspend fun pruneToLatest(limit: Int) {
        rows.value = rows.value
            .sortedWith(
                compareByDescending<UnmatchedNotificationEntity> { it.postedAtMillis }
                    .thenByDescending { it.id },
            )
            .take(limit)
    }

    override suspend fun clearAll() {
        rows.value = emptyList()
    }
}

private class FakePendingForwardDao : PendingForwardDao {
    private var nextId = 1L
    private val rows = MutableStateFlow<List<PendingForwardEntity>>(emptyList())

    override fun observePending(): Flow<List<PendingForwardEntity>> = rows
    override suspend fun listPending(): List<PendingForwardEntity> = rows.value
    override suspend fun insert(entity: PendingForwardEntity): Long {
        if (rows.value.any { it.idempotencyKey == entity.idempotencyKey }) return -1L
        val id = nextId++
        rows.value = rows.value + entity.copy(id = id)
        return id
    }

    override suspend fun deleteById(id: Long) {
        rows.value = rows.value.filterNot { it.id == id }
    }

    override suspend fun recordFailure(id: Long, attempts: Int, error: String) {
        rows.value = rows.value.map {
            if (it.id == id) it.copy(attempts = attempts, lastError = error) else it
        }
    }
}
