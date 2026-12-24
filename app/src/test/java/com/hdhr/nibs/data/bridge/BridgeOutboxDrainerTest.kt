package com.hdhr.nibs.data.bridge

import com.hdhr.nibs.data.db.PendingForwardEntity
import com.hdhr.nibs.data.db.TransactionEntity
import com.hdhr.nibs.data.db.UnmatchedNotificationEntity
import com.hdhr.nibs.data.repo.TransactionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class BridgeOutboxDrainerTest {

    @Test
    fun `skips network call and returns Done when disabled or unconfigured`() = runTest {
        val repo = OutboxFakeRepository(listOf(pending(1, "k1")))
        val prefs = StaticBridgePreferences(BridgeConfig(enabled = false, serverUrl = "https://x.com", ingestToken = "tok"))
        val client = ScriptedBridgeApiClient()

        val outcome = BridgeOutboxDrainer(repo, prefs, client).drain()

        assertEquals(DrainOutcome.Done, outcome)
        assertEquals(0, client.calls)
        assertEquals(1, repo.items.size)
    }

    @Test
    fun `deletes rows on Success and continues draining all pending items`() = runTest {
        val repo = OutboxFakeRepository(listOf(pending(1, "k1"), pending(2, "k2")))
        val prefs = StaticBridgePreferences(BridgeConfig(enabled = true, serverUrl = "https://x.com", ingestToken = "tok"))
        val client = ScriptedBridgeApiClient(results = mutableListOf(SendResult.Success, SendResult.Success))

        val outcome = BridgeOutboxDrainer(repo, prefs, client).drain()

        assertEquals(DrainOutcome.Done, outcome)
        assertEquals(2, client.calls)
        assertTrue(repo.items.isEmpty())
    }

    @Test
    fun `increments attempts, saves error, stops drain, and returns RetryLater on RetryableError`() = runTest {
        val repo = OutboxFakeRepository(listOf(pending(1, "k1", attempts = 1), pending(2, "k2")))
        val prefs = StaticBridgePreferences(BridgeConfig(enabled = true, serverUrl = "https://x.com", ingestToken = "tok"))
        val client = ScriptedBridgeApiClient(results = mutableListOf(SendResult.RetryableError("HTTP 503")))

        val outcome = BridgeOutboxDrainer(repo, prefs, client).drain()

        assertEquals(DrainOutcome.RetryLater, outcome)
        assertEquals(1, client.calls)
        assertEquals(2, repo.items.size)
        assertEquals(2, repo.items.first().attempts)
        assertEquals("HTTP 503", repo.items.first().lastError)
    }

    @Test
    fun `records error and returns Done without retry loop on PermanentError`() = runTest {
        val repo = OutboxFakeRepository(listOf(pending(1, "k1", attempts = 0), pending(2, "k2")))
        val prefs = StaticBridgePreferences(BridgeConfig(enabled = true, serverUrl = "https://x.com", ingestToken = "tok"))
        val client = ScriptedBridgeApiClient(results = mutableListOf(SendResult.PermanentError("HTTP 401")))

        val outcome = BridgeOutboxDrainer(repo, prefs, client).drain()

        assertEquals(DrainOutcome.Done, outcome)
        assertEquals(1, client.calls)
        assertEquals(2, repo.items.size)
        assertEquals(1, repo.items.first().attempts)
        assertEquals("HTTP 401", repo.items.first().lastError)
    }

    private fun pending(id: Long, key: String, attempts: Int = 0) = PendingForwardEntity(
        id = id,
        transactionId = id * 10,
        idempotencyKey = key,
        merchant = "ShopeePay",
        amountIdr = 496_522L,
        postedAtMillis = 1_000L,
        localDate = "2026-12-24",
        attempts = attempts,
        createdAtMillis = id,
    )
}

private class StaticBridgePreferences(cfg: BridgeConfig) : BridgePreferences {
    private val _config = MutableStateFlow(cfg)
    override val config: StateFlow<BridgeConfig> = _config.asStateFlow()
    override fun save(enabled: Boolean, serverUrl: String, ingestToken: String) {
        _config.value = BridgeConfig(enabled, serverUrl, ingestToken)
    }
}

private class ScriptedBridgeApiClient(
    private val results: MutableList<SendResult> = mutableListOf(),
) : BridgeApiClient {
    var calls = 0

    override suspend fun sendTransaction(config: BridgeConfig, item: PendingForwardEntity): SendResult {
        calls++
        return if (results.isNotEmpty()) results.removeAt(0) else SendResult.Success
    }

    override suspend fun sendTest(config: BridgeConfig): SendResult = SendResult.Success
}

private class OutboxFakeRepository(initial: List<PendingForwardEntity>) : TransactionRepository {
    val items = initial.toMutableList()

    override fun observeTransactions(): Flow<List<TransactionEntity>> = emptyFlow()
    override fun observeUnmatched(): Flow<List<UnmatchedNotificationEntity>> = emptyFlow()
    override suspend fun saveCapturedNotification(
        merchant: String,
        amountIdr: Long,
        postTimeMillis: Long,
        sourceKey: String,
        rawText: String,
        zoneId: ZoneId,
    ): Boolean = false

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
    ) = Unit

    override suspend fun softDelete(id: Long) = Unit
    override suspend fun undoDelete(id: Long) = Unit
    override suspend fun clearUnmatchedLog() = Unit

    override suspend fun listPendingForwards(): List<PendingForwardEntity> = items.toList()
    override suspend fun deletePendingForward(id: Long) {
        items.removeAll { it.id == id }
    }

    override suspend fun recordForwardFailure(id: Long, attempts: Int, error: String) {
        val idx = items.indexOfFirst { it.id == id }
        if (idx >= 0) {
            items[idx] = items[idx].copy(attempts = attempts, lastError = error)
        }
    }
}
