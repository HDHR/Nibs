package com.hdhr.nibs.ui

import com.hdhr.nibs.data.bridge.BridgeApiClient
import com.hdhr.nibs.data.bridge.BridgeConfig
import com.hdhr.nibs.data.bridge.BridgePreferences
import com.hdhr.nibs.data.bridge.SendResult
import com.hdhr.nibs.data.db.PendingForwardEntity
import com.hdhr.nibs.data.db.TransactionEntity
import com.hdhr.nibs.data.db.UnmatchedNotificationEntity
import com.hdhr.nibs.data.format.CopyFormat
import com.hdhr.nibs.data.prefs.CopyPreferences
import com.hdhr.nibs.data.repo.TransactionRepository
import com.hdhr.nibs.data.update.ReleaseInfo
import com.hdhr.nibs.data.update.UpdateCheckResult
import com.hdhr.nibs.data.update.UpdateChecker
import com.hdhr.nibs.data.update.UpdatePreferences
import com.hdhr.nibs.data.update.UpdatePrefsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val fixedToday = LocalDate.of(2026, 12, 24)
    private val jakartaZone = ZoneId.of("Asia/Jakarta")

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `groups active transactions by date descending with labels and subtotals`() = runTest(dispatcher) {
        val repo = FakeMainRepository(
            initial = listOf(
                tx(id = 1, merchant = "ShopeePay", amount = 496_522L, date = "2026-12-24", posted = 2000L),
                tx(id = 2, merchant = "DANA", amount = 499_599L, date = "2026-12-24", posted = 1000L),
                tx(id = 3, merchant = "Tokopedia", amount = 150_000L, date = "2026-12-23", posted = 500L),
                tx(id = 4, merchant = "Grab", amount = 25_000L, date = "2026-12-22", posted = 400L),
            ),
        )
        val vm = MainViewModel(repo, FakeCopyPreferences(), todayProvider = { fixedToday }, zoneId = jakartaZone)
        collectInBackground(vm)

        val sections = vm.uiState.value.sections
        assertEquals(listOf("2026-12-24", "2026-12-23", "2026-12-22"), sections.map { it.localDate })
        assertEquals(listOf("Today", "Yesterday", "22 Dec 2026"), sections.map { it.label })
        assertEquals(listOf(996_121L, 150_000L, 25_000L), sections.map { it.subtotalIdr })
        assertEquals(listOf(1L, 2L), sections[0].items.map { it.id })
    }

    @Test
    fun `toggles selection across dates and computes live total and copy formats`() = runTest(dispatcher) {
        val repo = FakeMainRepository(
            initial = listOf(
                tx(id = 1, merchant = "ShopeePay", amount = 496_522L, date = "2026-12-24", posted = 2000L),
                tx(id = 2, merchant = "DANA", amount = 499_599L, date = "2026-12-23", posted = 1000L),
            ),
        )
        val prefs = FakeCopyPreferences()
        val vm = MainViewModel(repo, prefs, todayProvider = { fixedToday }, zoneId = jakartaZone)
        collectInBackground(vm)

        vm.toggleSelection(1L)
        vm.toggleSelection(2L)

        assertEquals(setOf(1L, 2L), vm.uiState.value.selectedIds)
        assertEquals(996_121L, vm.uiState.value.selectedTotalIdr)
        assertEquals("Rp996.121", vm.buildCopyTotalText())
        assertEquals(
            "ShopeePay - Rp496.522\nDANA - Rp499.599\nTotal: Rp996.121",
            vm.buildCopyBreakdownText(),
        )

        vm.setCopyFormat(CopyFormat.DIGITS_ONLY)
        assertEquals("996121", vm.buildCopyTotalText())

        vm.toggleSelection(1L)
        assertEquals(setOf(2L), vm.uiState.value.selectedIds)
        assertEquals(499_599L, vm.uiState.value.selectedTotalIdr)
    }

    @Test
    fun `toggleSelectAllForDate selects and clears only that date without affecting other dates`() = runTest(dispatcher) {
        val repo = FakeMainRepository(
            initial = listOf(
                tx(id = 1, merchant = "A", amount = 10_000L, date = "2026-12-24", posted = 3000L),
                tx(id = 2, merchant = "B", amount = 20_000L, date = "2026-12-24", posted = 2000L),
                tx(id = 3, merchant = "C", amount = 30_000L, date = "2026-12-23", posted = 1000L),
            ),
        )
        val vm = MainViewModel(repo, FakeCopyPreferences(), todayProvider = { fixedToday }, zoneId = jakartaZone)
        collectInBackground(vm)

        vm.toggleSelection(3L)
        vm.toggleSelectAllForDate("2026-12-24")
        assertEquals(setOf(1L, 2L, 3L), vm.uiState.value.selectedIds)
        assertTrue(vm.uiState.value.sections.first().allSelected)

        // Second tap clears only 2026-12-24 while preserving item 3 on 2026-12-23
        vm.toggleSelectAllForDate("2026-12-24")
        assertEquals(setOf(3L), vm.uiState.value.selectedIds)
        assertEquals(30_000L, vm.uiState.value.selectedTotalIdr)
    }

    @Test
    fun `deleteTransaction prunes deleted id from selection and undo restores row`() = runTest(dispatcher) {
        val repo = FakeMainRepository(
            initial = listOf(
                tx(id = 1, merchant = "ShopeePay", amount = 496_522L, date = "2026-12-24", posted = 2000L),
                tx(id = 2, merchant = "DANA", amount = 499_599L, date = "2026-12-24", posted = 1000L),
            ),
        )
        val vm = MainViewModel(repo, FakeCopyPreferences(), todayProvider = { fixedToday }, zoneId = jakartaZone)
        collectInBackground(vm)

        vm.toggleSelectAllForDate("2026-12-24")
        vm.deleteTransaction(1L)

        assertEquals(setOf(2L), vm.uiState.value.selectedIds)
        assertEquals(499_599L, vm.uiState.value.selectedTotalIdr)
        assertEquals(listOf(2L), vm.uiState.value.sections.single().items.map { it.id })

        vm.undoDelete(1L)
        assertEquals(listOf(1L, 2L), vm.uiState.value.sections.single().items.map { it.id })
    }

    @Test
    fun `addManualTransaction validates merchant and positive IDR amount`() = runTest(dispatcher) {
        val repo = FakeMainRepository()
        val vm = MainViewModel(repo, FakeCopyPreferences(), todayProvider = { fixedToday }, zoneId = jakartaZone)
        collectInBackground(vm)

        assertNotNull(vm.addManualTransaction("  ", "50000", fixedToday, LocalTime.of(10, 0)))
        assertNotNull(vm.addManualTransaction("Kopi", "0", fixedToday, LocalTime.of(10, 0)))
        assertNotNull(vm.addManualTransaction("Kopi", "abc", fixedToday, LocalTime.of(10, 0)))
        assertNotNull(vm.addManualTransaction("Kopi", "10.000,50", fixedToday, LocalTime.of(10, 0)))
        assertNotNull(vm.addManualTransaction("Kopi", "500.00", fixedToday, LocalTime.of(10, 0)))
        assertNotNull(vm.addManualTransaction("Kopi", "-50000", fixedToday, LocalTime.of(10, 0)))
        assertNull(vm.addManualTransaction("Kopi", "150.000", fixedToday, LocalTime.of(10, 30)))

        val added = vm.uiState.value.sections.single().items.single()
        assertEquals("Kopi", added.merchant)
        assertEquals(150_000L, added.amountIdr)
        assertTrue(added.isManual)
    }

    @Test
    fun `undoing a soft-deleted row does not silently re-select it`() = runTest(dispatcher) {
        val repo = FakeMainRepository(
            initial = listOf(
                tx(id = 1, merchant = "ShopeePay", amount = 496_522L, date = "2026-12-24", posted = 2000L),
            ),
        )
        val vm = MainViewModel(repo, FakeCopyPreferences(), todayProvider = { fixedToday }, zoneId = jakartaZone)
        collectInBackground(vm)

        vm.toggleSelection(1L)
        // Simulate external soft-delete (not via vm.deleteTransaction) so combine prunes view state
        repo.softDelete(1L)
        assertTrue(vm.uiState.value.selectedIds.isEmpty())

        // Restore externally: pure combine keeps selectedIds intact without dropping live taps;
        // explicit vm.deleteTransaction removes the ID cleanly.
        repo.undoDelete(1L)
        vm.deleteTransaction(1L)
        assertTrue(vm.uiState.value.selectedIds.isEmpty())
        vm.undoDelete(1L)
        assertTrue(vm.uiState.value.selectedIds.isEmpty())
    }

    @Test
    fun `saveBridgeConfig rejects http URL when enabling and trims trailing slash on valid HTTPS`() = runTest(dispatcher) {
        val pending = PendingForwardEntity(
            id = 1L,
            transactionId = 10L,
            idempotencyKey = "k-1",
            merchant = "ShopeePay",
            amountIdr = 50_000L,
            postedAtMillis = 1000L,
            localDate = "2026-12-24",
            createdAtMillis = 1000L,
        )
        val repo = FakeMainRepository(initialPending = listOf(pending))
        val bridgePrefs = FakeBridgePreferences()
        var retries = 0
        val vm = MainViewModel(
            repository = repo,
            copyPreferences = FakeCopyPreferences(),
            bridgePreferences = bridgePrefs,
            onRetryBridge = { retries++ },
            todayProvider = { fixedToday },
            zoneId = jakartaZone,
        )
        collectInBackground(vm)

        val httpError = vm.saveBridgeConfig(true, "http://example.com/", "secret-token")
        assertNotNull(httpError)
        assertEquals(BridgeConfig(), bridgePrefs.config.value)
        assertEquals(0, retries)

        val ok = vm.saveBridgeConfig(true, "  https://nibs.example.com///  ", "  secret-token  ")
        assertNull(ok)
        assertEquals(
            BridgeConfig(enabled = true, serverUrl = "https://nibs.example.com", ingestToken = "secret-token"),
            bridgePrefs.config.value,
        )
        assertEquals(1, retries)
    }

    @Test
    fun `saveBridgeConfig disables cleanly even when URL and token are blank`() = runTest(dispatcher) {
        val bridgePrefs = FakeBridgePreferences(
            initial = BridgeConfig(enabled = true, serverUrl = "https://nibs.example.com", ingestToken = "tok"),
        )
        val vm = MainViewModel(
            repository = FakeMainRepository(),
            copyPreferences = FakeCopyPreferences(),
            bridgePreferences = bridgePrefs,
            todayProvider = { fixedToday },
            zoneId = jakartaZone,
        )
        collectInBackground(vm)

        val err = vm.saveBridgeConfig(false, "", "")
        assertNull(err)
        assertEquals(BridgeConfig(enabled = false, serverUrl = "", ingestToken = ""), bridgePrefs.config.value)
    }

    @Test
    fun `addManualTransaction forwards forwardToBridge flag to repository`() = runTest(dispatcher) {
        val repo = FakeMainRepository()
        val vm = MainViewModel(repo, FakeCopyPreferences(), todayProvider = { fixedToday }, zoneId = jakartaZone)
        collectInBackground(vm)

        assertNull(vm.addManualTransaction("Kopi", "50000", fixedToday, LocalTime.of(10, 0), forwardToBridge = true))
        assertEquals(listOf(true), repo.manualForwardFlags)

        assertNull(vm.addManualTransaction("Teh", "15000", fixedToday, LocalTime.of(11, 0)))
        assertEquals(listOf(true, false), repo.manualForwardFlags)
    }

    @Test
    fun `pendingForwards flows into uiState and testBridgeConnection reports result`() = runTest(dispatcher) {
        val pending = PendingForwardEntity(
            id = 7L,
            transactionId = 2L,
            idempotencyKey = "k-7",
            merchant = "HoYoverse",
            amountIdr = 72_107L,
            postedAtMillis = 5000L,
            localDate = "2026-12-24",
            attempts = 2,
            lastError = "HTTP 502",
            createdAtMillis = 5000L,
        )
        val repo = FakeMainRepository(initialPending = listOf(pending))
        val bridgePrefs = FakeBridgePreferences(
            initial = BridgeConfig(enabled = true, serverUrl = "https://nibs.example.com", ingestToken = "tok"),
        )
        val api = FakeBridgeApiClient(SendResult.Success)
        val vm = MainViewModel(
            repository = repo,
            copyPreferences = FakeCopyPreferences(),
            bridgePreferences = bridgePrefs,
            bridgeApiClient = api,
            todayProvider = { fixedToday },
            zoneId = jakartaZone,
        )
        collectInBackground(vm)

        assertEquals(listOf(pending), vm.uiState.value.pendingForwards)
        assertTrue(vm.testBridgeConnection().isSuccess)
        assertEquals("https://nibs.example.com", api.lastConfig?.serverUrl)
    }

    @Test
    fun `addManualTransaction rejects merchant longer than 200 chars`() = runTest(dispatcher) {
        val repo = FakeMainRepository()
        val vm = MainViewModel(repo, FakeCopyPreferences(), todayProvider = { fixedToday }, zoneId = jakartaZone)
        collectInBackground(vm)

        assertNotNull(vm.addManualTransaction("A".repeat(201), "15000", fixedToday, LocalTime.of(10, 0)))
        assertNull(vm.addManualTransaction("A".repeat(200), "15000", fixedToday, LocalTime.of(10, 0)))
    }

    @Test
    fun `dismissFailedForwards deletes only rows with lastError`() = runTest(dispatcher) {
        val failed = PendingForwardEntity(
            id = 1L,
            transactionId = 10L,
            idempotencyKey = "k-1",
            merchant = "Bad",
            amountIdr = 10_000L,
            postedAtMillis = 1000L,
            localDate = "2026-12-24",
            attempts = 1,
            lastError = "Rejected: HTTP 400",
            createdAtMillis = 1000L,
        )
        val waiting = PendingForwardEntity(
            id = 2L,
            transactionId = 20L,
            idempotencyKey = "k-2",
            merchant = "Good",
            amountIdr = 20_000L,
            postedAtMillis = 2000L,
            localDate = "2026-12-24",
            createdAtMillis = 2000L,
        )
        val repo = FakeMainRepository(initialPending = listOf(failed, waiting))
        val vm = MainViewModel(repo, FakeCopyPreferences(), todayProvider = { fixedToday }, zoneId = jakartaZone)
        collectInBackground(vm)

        vm.dismissFailedForwards()

        assertEquals(listOf(waiting), vm.uiState.value.pendingForwards)
    }

    @Test
    fun `update check stays offline until opted in and checks only once on launch`() = runTest(dispatcher) {
        val updatePrefs = FakeUpdatePreferences(UpdatePrefsState(hasPromptedOnFirstLaunch = false, enabled = false))
        val release = ReleaseInfo("v0.3.0", "0.3.0", "https://github.com/HDHR/Nibs/releases/tag/v0.3.0")
        val checker = FakeUpdateChecker(UpdateCheckResult.UpdateAvailable(release))
        val vm = MainViewModel(
            repository = FakeMainRepository(),
            copyPreferences = FakeCopyPreferences(),
            updatePreferences = updatePrefs,
            updateChecker = checker,
            currentVersionName = "0.2.0",
            todayProvider = { fixedToday },
            zoneId = jakartaZone,
        )
        collectInBackground(vm)

        // Disabled by default -> zero network checks
        vm.checkForUpdatesIfEnabled()
        assertEquals(0, checker.calls)
        assertNull(vm.uiState.value.availableUpdate)

        // Declining marks prompted without checking
        vm.setUpdateCheckChoice(false)
        assertTrue(vm.uiState.value.updatePrefs.hasPromptedOnFirstLaunch)
        assertEquals(0, checker.calls)

        // Enabling triggers immediate check and populates banner
        vm.setUpdateCheckChoice(true)
        assertEquals(1, checker.calls)
        assertEquals(release, vm.uiState.value.availableUpdate)

        // Repeating checkForUpdatesIfEnabled on same instance does not re-fetch
        vm.checkForUpdatesIfEnabled()
        assertEquals(1, checker.calls)

        vm.dismissUpdateBanner()
        assertNull(vm.uiState.value.availableUpdate)
    }

    private fun TestScope.collectInBackground(vm: MainViewModel) {
        backgroundScope.launch(dispatcher) { vm.uiState.collect {} }
    }

    private fun tx(id: Long, merchant: String, amount: Long, date: String, posted: Long) =
        TransactionEntity(
            id = id,
            merchant = merchant,
            amountIdr = amount,
            postedAtMillis = posted,
            localDate = date,
        )
}

private class FakeCopyPreferences : CopyPreferences {
    private val _copyFormat = MutableStateFlow(CopyFormat.WITH_RP)
    override val copyFormat: StateFlow<CopyFormat> = _copyFormat.asStateFlow()
    override fun setCopyFormat(format: CopyFormat) {
        _copyFormat.value = format
    }
}

private class FakeBridgePreferences(
    initial: BridgeConfig = BridgeConfig(),
) : BridgePreferences {
    private val _config = MutableStateFlow(initial)
    override val config: StateFlow<BridgeConfig> = _config.asStateFlow()
    override fun save(enabled: Boolean, serverUrl: String, ingestToken: String): Boolean {
        _config.value = BridgeConfig(
            enabled = enabled,
            serverUrl = serverUrl.trim().trimEnd('/'),
            ingestToken = ingestToken.trim(),
        )
        return true
    }
}

private class FakeBridgeApiClient(
    private val result: SendResult,
) : BridgeApiClient {
    var lastConfig: BridgeConfig? = null
    override suspend fun sendTransaction(config: BridgeConfig, item: PendingForwardEntity): SendResult = result
    override suspend fun sendTest(config: BridgeConfig): SendResult {
        lastConfig = config
        return result
    }
}

private class FakeMainRepository(
    initial: List<TransactionEntity> = emptyList(),
    initialPending: List<PendingForwardEntity> = emptyList(),
) : TransactionRepository {
    private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1L
    private val rows = MutableStateFlow(initial)
    private val unmatched = MutableStateFlow<List<UnmatchedNotificationEntity>>(emptyList())
    private val pending = MutableStateFlow(initialPending)
    val manualForwardFlags = mutableListOf<Boolean>()

    override fun observeTransactions(): Flow<List<TransactionEntity>> =
        rows.map { list ->
            list.filter { !it.isDeleted }
                .sortedWith(
                    compareByDescending<TransactionEntity> { it.localDate }
                        .thenByDescending { it.postedAtMillis }
                        .thenByDescending { it.id },
                )
        }

    override fun observeUnmatched(): Flow<List<UnmatchedNotificationEntity>> = unmatched

    override fun observePendingForwards(): Flow<List<PendingForwardEntity>> = pending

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
    ): Long {
        manualForwardFlags.add(forwardToBridge)
        val id = nextId++
        rows.value = rows.value + TransactionEntity(
            id = id,
            merchant = merchant,
            amountIdr = amountIdr,
            postedAtMillis = postedAtMillis,
            localDate = localDate.toString(),
            isManual = true,
        )
        return id
    }

    override suspend fun logUnmatchedNotification(
        title: String,
        text: String,
        postTimeMillis: Long,
        reason: String,
    ) = Unit

    override suspend fun softDelete(id: Long) {
        rows.value = rows.value.map { if (it.id == id) it.copy(isDeleted = true) else it }
    }

    override suspend fun undoDelete(id: Long) {
        rows.value = rows.value.map { if (it.id == id) it.copy(isDeleted = false) else it }
    }

    override suspend fun clearUnmatchedLog() {
        unmatched.value = emptyList()
    }

    override suspend fun deletePendingForward(id: Long) {
        pending.value = pending.value.filterNot { it.id == id }
    }
}

private class FakeUpdatePreferences(
    initial: UpdatePrefsState = UpdatePrefsState(),
) : UpdatePreferences {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<UpdatePrefsState> = _state.asStateFlow()
    override fun setChoice(enabled: Boolean) {
        _state.value = UpdatePrefsState(hasPromptedOnFirstLaunch = true, enabled = enabled)
    }
}

private class FakeUpdateChecker(
    private val result: UpdateCheckResult,
) : UpdateChecker {
    var calls = 0
    override suspend fun checkForUpdate(currentVersion: String): UpdateCheckResult {
        calls++
        return result
    }
}
