package com.hdhr.nibs.service

import com.hdhr.nibs.data.db.TransactionEntity
import com.hdhr.nibs.data.db.UnmatchedNotificationEntity
import com.hdhr.nibs.data.repo.TransactionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class NotificationIngestHandlerTest {

    @Test
    fun `ignores notifications from any package other than Honest`() = runTest {
        val repo = RecordingRepository()
        val handler = NotificationIngestHandler(repo)

        handler.handle(
            RawNotificationSnapshot(
                packageName = "com.whatsapp",
                key = "w1",
                postTimeMillis = 1_000L,
                isGroupSummary = false,
                title = "✅ ShopeePay",
                text = "Transaksi Rp496.522 sukses.",
                bigText = null,
            ),
        )
        handler.handle(
            RawNotificationSnapshot(
                packageName = "com.bca",
                key = "b1",
                postTimeMillis = 2_000L,
                isGroupSummary = false,
                title = "Transfer",
                text = "Transaksi Rp100.000 sukses.",
                bigText = null,
            ),
        )

        assertTrue(repo.saved.isEmpty())
        assertTrue(repo.unmatched.isEmpty())
    }

    @Test
    fun `skips Honest group summary notifications`() = runTest {
        val repo = RecordingRepository()
        val handler = NotificationIngestHandler(repo)

        val outcome = handler.handle(
            RawNotificationSnapshot(
                packageName = NotificationIngestHandler.HONEST_PACKAGE,
                key = "g1",
                postTimeMillis = 1_000L,
                isGroupSummary = true,
                title = "Honest",
                text = "2 new notifications",
                bigText = null,
            ),
        )

        assertEquals(IngestOutcome.SkippedGroupSummary, outcome)
        assertTrue(repo.saved.isEmpty())
        assertTrue(repo.unmatched.isEmpty())
    }

    @Test
    fun `saves valid Honest notification with exact fields`() = runTest {
        val repo = RecordingRepository()
        val handler = NotificationIngestHandler(repo)

        handler.handle(
            RawNotificationSnapshot(
                packageName = NotificationIngestHandler.HONEST_PACKAGE,
                key = "k1",
                postTimeMillis = 1_234_567L,
                isGroupSummary = false,
                title = "✅ ShopeePay",
                text = "Transaksi Rp496.522 sukses.",
                bigText = null,
            ),
        )

        assertEquals(
            listOf(SavedCall("ShopeePay", 496_522L, 1_234_567L, "k1", "Transaksi Rp496.522 sukses.")),
            repo.saved,
        )
        assertTrue(repo.unmatched.isEmpty())
    }

    @Test
    fun `falls back to bigText when text is blank or null`() = runTest {
        val repo = RecordingRepository()
        val handler = NotificationIngestHandler(repo)

        handler.handle(
            RawNotificationSnapshot(
                packageName = NotificationIngestHandler.HONEST_PACKAGE,
                key = "k2",
                postTimeMillis = 5_000L,
                isGroupSummary = false,
                title = "✅ DANA",
                text = "  ",
                bigText = "Transaksi Rp120.000 sukses.",
            ),
        )

        assertEquals(
            listOf(SavedCall("DANA", 120_000L, 5_000L, "k2", "Transaksi Rp120.000 sukses.")),
            repo.saved,
        )
        assertTrue(repo.unmatched.isEmpty())
    }

    @Test
    fun `logs unmatched non-summary Honest notification with parser reason`() = runTest {
        val repo = RecordingRepository()
        val handler = NotificationIngestHandler(repo)

        handler.handle(
            RawNotificationSnapshot(
                packageName = NotificationIngestHandler.HONEST_PACKAGE,
                key = "u1",
                postTimeMillis = 9_000L,
                isGroupSummary = false,
                title = "Promo",
                text = "Cashback menanti kamu!",
                bigText = null,
            ),
        )

        assertTrue(repo.saved.isEmpty())
        assertEquals(
            listOf(UnmatchedCall("Promo", "Cashback menanti kamu!", 9_000L, "not_success_transaction")),
            repo.unmatched,
        )
    }

    @Test
    fun `falls back to bigText when text contains only Unicode non-breaking spaces`() = runTest {
        val repo = RecordingRepository()
        val handler = NotificationIngestHandler(repo)

        handler.handle(
            RawNotificationSnapshot(
                packageName = NotificationIngestHandler.HONEST_PACKAGE,
                key = "k3",
                postTimeMillis = 6_000L,
                isGroupSummary = false,
                title = "✅ ShopeePay",
                text = "\u00A0\u2007\u202F",
                bigText = "Transaksi Rp250.000 sukses.",
            ),
        )

        assertEquals(
            listOf(SavedCall("ShopeePay", 250_000L, 6_000L, "k3", "Transaksi Rp250.000 sukses.")),
            repo.saved,
        )
        assertTrue(repo.unmatched.isEmpty())
    }

    @Test
    fun `falls back to bigText when truncated text fails to parse`() = runTest {
        val repo = RecordingRepository()
        val handler = NotificationIngestHandler(repo)

        handler.handle(
            RawNotificationSnapshot(
                packageName = NotificationIngestHandler.HONEST_PACKAGE,
                key = "k4",
                postTimeMillis = 7_000L,
                isGroupSummary = false,
                title = "✅ DANA",
                text = "Transaksi Rp250.000...",
                bigText = "Transaksi Rp250.000 sukses.",
            ),
        )

        assertEquals(
            listOf(SavedCall("DANA", 250_000L, 7_000L, "k4", "Transaksi Rp250.000 sukses.")),
            repo.saved,
        )
        assertTrue(repo.unmatched.isEmpty())
    }

    @Test
    fun `handleBatch continues processing remaining items if one repository call throws`() = runTest {
        val repo = RecordingRepository(failOnMerchant = "FailShop")
        val handler = NotificationIngestHandler(repo)

        val errors = mutableListOf<Throwable>()
        handler.handleBatch(
            snapshots = listOf(
                RawNotificationSnapshot(
                    NotificationIngestHandler.HONEST_PACKAGE,
                    "f1",
                    1_000L,
                    false,
                    "✅ FailShop",
                    "Transaksi Rp10.000 sukses.",
                    null,
                ),
                RawNotificationSnapshot(
                    NotificationIngestHandler.HONEST_PACKAGE,
                    "k5",
                    2_000L,
                    false,
                    "✅ DANA",
                    "Transaksi Rp499.599 sukses.",
                    null,
                ),
            ),
            onError = { errors += it },
        )

        assertEquals(1, errors.size)
        assertEquals(1, repo.saved.size)
        assertEquals("DANA", repo.saved.single().merchant)
    }

    @Test
    fun `handleBatch processes all valid and unmatched Honest entries`() = runTest {
        val repo = RecordingRepository()
        val handler = NotificationIngestHandler(repo)

        handler.handleBatch(
            listOf(
                RawNotificationSnapshot(
                    NotificationIngestHandler.HONEST_PACKAGE,
                    "u1",
                    1_000L,
                    false,
                    "Info",
                    "Tagihan terbit",
                    null,
                ),
                RawNotificationSnapshot(
                    NotificationIngestHandler.HONEST_PACKAGE,
                    "k1",
                    2_000L,
                    false,
                    "✅ DANA",
                    "Transaksi Rp499.599 sukses.",
                    null,
                ),
            ),
        )

        assertEquals(1, repo.saved.size)
        assertEquals(1, repo.unmatched.size)
        assertEquals("DANA", repo.saved.single().merchant)
    }
}

private data class SavedCall(
    val merchant: String,
    val amountIdr: Long,
    val postTimeMillis: Long,
    val sourceKey: String,
    val rawText: String,
)

private data class UnmatchedCall(
    val title: String,
    val text: String,
    val postTimeMillis: Long,
    val reason: String,
)

private class RecordingRepository(
    private val failOnMerchant: String? = null,
) : TransactionRepository {
    val saved = mutableListOf<SavedCall>()
    val unmatched = mutableListOf<UnmatchedCall>()

    override fun observeTransactions(): Flow<List<TransactionEntity>> = emptyFlow()
    override fun observeUnmatched(): Flow<List<UnmatchedNotificationEntity>> = emptyFlow()

    override suspend fun saveCapturedNotification(
        merchant: String,
        amountIdr: Long,
        postTimeMillis: Long,
        sourceKey: String,
        rawText: String,
        zoneId: ZoneId,
    ): Boolean {
        if (merchant == failOnMerchant) {
            throw RuntimeException("simulated DB failure")
        }
        saved += SavedCall(merchant, amountIdr, postTimeMillis, sourceKey, rawText)
        return true
    }

    override suspend fun addManualTransaction(
        merchant: String,
        amountIdr: Long,
        postedAtMillis: Long,
        localDate: LocalDate,
        forwardToBridge: Boolean,
    ): Long = 0L

    override suspend fun logUnmatchedNotification(
        title: String,
        text: String,
        postTimeMillis: Long,
        reason: String,
    ) {
        unmatched += UnmatchedCall(title, text, postTimeMillis, reason)
    }

    override suspend fun softDelete(id: Long) = Unit
    override suspend fun undoDelete(id: Long) = Unit
    override suspend fun clearUnmatchedLog() = Unit
}
