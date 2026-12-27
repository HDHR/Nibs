package com.hdhr.nibs.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.hdhr.nibs.BuildConfig
import com.hdhr.nibs.data.bridge.BridgeApiClient
import com.hdhr.nibs.data.bridge.BridgeConfig
import com.hdhr.nibs.data.bridge.BridgePreferences
import com.hdhr.nibs.data.bridge.BridgeUrlValidator
import com.hdhr.nibs.data.bridge.SendResult
import com.hdhr.nibs.data.db.PendingForwardEntity
import com.hdhr.nibs.data.format.ClipboardTextFormatter
import com.hdhr.nibs.data.format.CopyFormat
import com.hdhr.nibs.data.format.CopyLineItem
import com.hdhr.nibs.data.prefs.CopyPreferences
import com.hdhr.nibs.data.repo.TransactionRepository
import com.hdhr.nibs.data.update.ReleaseInfo
import com.hdhr.nibs.data.update.UpdateCheckResult
import com.hdhr.nibs.data.update.UpdateChecker
import com.hdhr.nibs.data.update.UpdatePreferences
import com.hdhr.nibs.data.update.UpdatePrefsState
import com.hdhr.nibs.service.ListenerDiagnosticsState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class MainViewModel(
    private val repository: TransactionRepository,
    private val copyPreferences: CopyPreferences,
    private val bridgePreferences: BridgePreferences = NoOpBridgePreferences,
    private val bridgeApiClient: BridgeApiClient = NoOpBridgeApiClient,
    private val updatePreferences: UpdatePreferences = NoOpUpdatePreferences,
    private val updateChecker: UpdateChecker = NoOpUpdateChecker,
    private val listenerDiagnosticsState: StateFlow<ListenerDiagnosticsState> = DefaultDiagnosticsFlow,
    private val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val onRetryBridge: () -> Unit = {},
    private val onCancelBridge: () -> Unit = {},
    private val todayProvider: () -> LocalDate = { LocalDate.now() },
    val zoneId: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {

    private val selectedIds = MutableStateFlow<Set<Long>>(emptySet())
    private val listenerEnabled = MutableStateFlow(false)
    private val availableUpdate = MutableStateFlow<ReleaseInfo?>(null)
    private var hasAutoCheckedUpdate = false

    private val coreState = combine(
        repository.observeTransactions(),
        selectedIds,
        copyPreferences.copyFormat,
        listenerEnabled,
        repository.observeUnmatched(),
    ) { transactions, rawSelected, copyFormat, isEnabled, unmatched ->
        val activeIds = transactions.mapTo(mutableSetOf()) { it.id }
        val validSelected = rawSelected.intersect(activeIds)

        val today = todayProvider()
        val sections = transactions
            .groupBy { it.localDate }
            .entries
            .sortedByDescending { it.key }
            .map { (localDate, items) ->
                val sortedItems = items.sortedWith(
                    compareByDescending<com.hdhr.nibs.data.db.TransactionEntity> { it.postedAtMillis }
                        .thenByDescending { it.id },
                )
                DateSection(
                    localDate = localDate,
                    label = DateLabelFormatter.formatHeader(localDate, today),
                    subtotalIdr = sortedItems.sumOf { it.amountIdr },
                    items = sortedItems,
                    allSelected = sortedItems.isNotEmpty() && sortedItems.all { it.id in validSelected },
                )
            }

        val selectedTotal = transactions
            .asSequence()
            .filter { it.id in validSelected }
            .sumOf { it.amountIdr }

        MainUiState(
            sections = sections,
            selectedIds = validSelected,
            selectedTotalIdr = selectedTotal,
            copyFormat = copyFormat,
            isListenerEnabled = isEnabled,
            unmatchedNotifications = unmatched,
        )
    }

    private val updateState = combine(
        updatePreferences.state,
        availableUpdate,
    ) { prefs, release -> prefs to release }

    val uiState: StateFlow<MainUiState> = combine(
        coreState,
        bridgePreferences.config,
        repository.observePendingForwards(),
        updateState,
        listenerDiagnosticsState,
    ) { base, bridgeConfig, pendingForwards, (updatePrefs, release), diagnostics ->
        base.copy(
            bridgeConfig = bridgeConfig,
            pendingForwards = pendingForwards,
            updatePrefs = updatePrefs,
            availableUpdate = release,
            listenerDiagnostics = diagnostics,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MainUiState(
            copyFormat = copyPreferences.copyFormat.value,
            bridgeConfig = bridgePreferences.config.value,
            updatePrefs = updatePreferences.state.value,
            listenerDiagnostics = listenerDiagnosticsState.value,
        ),
    )

    fun setListenerEnabled(enabled: Boolean) {
        listenerEnabled.value = enabled
    }

    fun toggleSelection(id: Long) {
        selectedIds.update { current ->
            if (id in current) current - id else current + id
        }
    }

    fun toggleSelectAllForDate(localDate: String) {
        val section = uiState.value.sections.firstOrNull { it.localDate == localDate } ?: return
        val sectionIds = section.items.mapTo(mutableSetOf()) { it.id }
        selectedIds.update { current ->
            if (sectionIds.all { it in current }) {
                current - sectionIds
            } else {
                current + sectionIds
            }
        }
    }

    fun clearSelection() {
        selectedIds.value = emptySet()
    }

    fun buildCopyTotalText(): String {
        val state = uiState.value
        return ClipboardTextFormatter.formatTotal(state.selectedTotalIdr, state.copyFormat)
    }

    fun buildCopyBreakdownText(): String {
        val state = uiState.value
        val items = state.sections
            .flatMap { it.items }
            .filter { it.id in state.selectedIds }
            .map { CopyLineItem(it.merchant, it.amountIdr) }
        return ClipboardTextFormatter.formatBreakdown(items)
    }

    fun deleteTransaction(id: Long) {
        selectedIds.update { it - id }
        viewModelScope.launch {
            repository.softDelete(id)
        }
    }

    fun undoDelete(id: Long) {
        viewModelScope.launch {
            repository.undoDelete(id)
        }
    }

    fun addManualTransaction(
        merchant: String,
        amountInput: String,
        localDate: LocalDate,
        localTime: LocalTime,
        forwardToBridge: Boolean = false,
    ): String? {
        val cleanMerchant = merchant.trim()
        if (cleanMerchant.isEmpty()) {
            return "Enter a merchant name."
        }
        if (cleanMerchant.codePointCount(0, cleanMerchant.length) > MAX_MERCHANT_CODE_POINTS) {
            return "Merchant name must be $MAX_MERCHANT_CODE_POINTS characters or fewer."
        }
        val trimmedAmount = amountInput.trim()
        if (!VALID_MANUAL_IDR_REGEX.matches(trimmedAmount)) {
            return "Enter a whole Rupiah amount (e.g. 150000 or 150.000)."
        }
        val digitsOnly = trimmedAmount.replace(".", "")
        val amountIdr = digitsOnly.toLongOrNull()
            ?: return "Amount is too large."
        if (amountIdr <= 0L) {
            return "Amount must be greater than Rp0."
        }
        val postedAtMillis = LocalDateTime.of(localDate, localTime)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()
        viewModelScope.launch {
            repository.addManualTransaction(
                merchant = cleanMerchant,
                amountIdr = amountIdr,
                postedAtMillis = postedAtMillis,
                localDate = localDate,
                forwardToBridge = forwardToBridge,
            )
        }
        return null
    }

    fun saveBridgeConfig(enabled: Boolean, serverUrl: String, ingestToken: String): String? {
        if (!enabled) {
            val saved = bridgePreferences.save(
                enabled = false,
                serverUrl = serverUrl.trim().trimEnd('/'),
                ingestToken = ingestToken.trim(),
            )
            if (!saved) {
                return "Could not securely save bridge settings on this device."
            }
            onCancelBridge()
            return null
        }
        val cleanUrl = BridgeUrlValidator.validate(serverUrl).getOrElse {
            return it.message ?: "Invalid server URL."
        }
        val cleanToken = ingestToken.trim()
        if (cleanToken.isEmpty()) {
            return "Enter your ingest token."
        }
        if (cleanToken.contains('\r') || cleanToken.contains('\n')) {
            return "Ingest token must not contain line breaks."
        }
        val saved = bridgePreferences.save(enabled = true, serverUrl = cleanUrl, ingestToken = cleanToken)
        if (!saved) {
            return "Could not securely save token on this device."
        }
        if (uiState.value.pendingForwards.isNotEmpty()) {
            onRetryBridge()
        }
        return null
    }

    suspend fun testBridgeConnection(
        serverUrl: String = bridgePreferences.config.value.serverUrl,
        ingestToken: String = bridgePreferences.config.value.ingestToken,
    ): Result<String> {
        val cleanUrl = BridgeUrlValidator.validate(serverUrl).getOrElse {
            return Result.failure(it)
        }
        val cleanToken = ingestToken.trim()
        if (cleanToken.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter your ingest token."))
        }
        val testConfig = BridgeConfig(
            enabled = true,
            serverUrl = cleanUrl,
            ingestToken = cleanToken,
        )
        return when (val result = bridgeApiClient.sendTest(testConfig)) {
            SendResult.Success -> Result.success("Test message sent to Telegram")
            is SendResult.RejectedError -> Result.failure(IllegalStateException("Test failed: ${result.message}"))
            is SendResult.PermanentError -> Result.failure(IllegalStateException("Test failed: ${result.message}"))
            is SendResult.RetryableError -> Result.failure(IllegalStateException("Test failed (retryable): ${result.message}"))
        }
    }

    fun retryPendingForwards() {
        onRetryBridge()
    }

    fun dismissFailedForwards() {
        val failedIds = uiState.value.pendingForwards
            .filter { !it.lastError.isNullOrBlank() }
            .map { it.id }
        if (failedIds.isEmpty()) return
        viewModelScope.launch {
            for (id in failedIds) {
                repository.deletePendingForward(id)
            }
        }
    }

    fun setUpdateCheckChoice(enabled: Boolean) {
        updatePreferences.setChoice(enabled)
        if (enabled) {
            hasAutoCheckedUpdate = true
            viewModelScope.launch {
                checkForUpdatesNow()
            }
        } else {
            availableUpdate.value = null
        }
    }

    fun checkForUpdatesIfEnabled() {
        if (hasAutoCheckedUpdate || !updatePreferences.state.value.enabled) return
        hasAutoCheckedUpdate = true
        viewModelScope.launch {
            checkForUpdatesNow()
        }
    }

    suspend fun checkForUpdatesNow(): UpdateCheckResult {
        val result = updateChecker.checkForUpdate(currentVersionName)
        if (result is UpdateCheckResult.UpdateAvailable) {
            availableUpdate.value = result.release
        } else if (result is UpdateCheckResult.UpToDate) {
            availableUpdate.value = null
        }
        return result
    }

    fun dismissUpdateBanner() {
        availableUpdate.value = null
    }

    companion object {
        private const val MAX_MERCHANT_CODE_POINTS = 200
        private val VALID_MANUAL_IDR_REGEX = Regex("""^(?:\d{1,3}(?:\.\d{3})*|\d+)$""")

        private val NoOpBridgePreferences = object : BridgePreferences {
            private val _config = MutableStateFlow(BridgeConfig())
            override val config: StateFlow<BridgeConfig> = _config.asStateFlow()
            override fun save(enabled: Boolean, serverUrl: String, ingestToken: String): Boolean = true
        }

        private val NoOpBridgeApiClient = object : BridgeApiClient {
            override suspend fun sendTransaction(config: BridgeConfig, item: PendingForwardEntity): SendResult =
                SendResult.PermanentError("Bridge client not configured")
            override suspend fun sendTest(config: BridgeConfig): SendResult =
                SendResult.PermanentError("Bridge client not configured")
        }

        private val NoOpUpdatePreferences = object : UpdatePreferences {
            private val _state = MutableStateFlow(UpdatePrefsState(hasPromptedOnFirstLaunch = true, enabled = false))
            override val state: StateFlow<UpdatePrefsState> = _state.asStateFlow()
            override fun setChoice(enabled: Boolean) {
                _state.value = UpdatePrefsState(hasPromptedOnFirstLaunch = true, enabled = enabled)
            }
        }

        private val NoOpUpdateChecker = object : UpdateChecker {
            override suspend fun checkForUpdate(currentVersion: String): UpdateCheckResult =
                UpdateCheckResult.UpToDate(currentVersion)
        }

        private val DefaultDiagnosticsFlow: StateFlow<ListenerDiagnosticsState> =
            MutableStateFlow(ListenerDiagnosticsState()).asStateFlow()
    }

    fun setCopyFormat(format: CopyFormat) {
        copyPreferences.setCopyFormat(format)
    }

    fun clearUnmatchedLog() {
        viewModelScope.launch {
            repository.clearUnmatchedLog()
        }
    }

    class Factory(
        private val repository: TransactionRepository,
        private val copyPreferences: CopyPreferences,
        private val bridgePreferences: BridgePreferences,
        private val bridgeApiClient: BridgeApiClient,
        private val updatePreferences: UpdatePreferences,
        private val updateChecker: UpdateChecker,
        private val listenerDiagnosticsState: StateFlow<ListenerDiagnosticsState>,
        private val onRetryBridge: () -> Unit,
        private val onCancelBridge: () -> Unit,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(MainViewModel::class.java))
            return MainViewModel(
                repository = repository,
                copyPreferences = copyPreferences,
                bridgePreferences = bridgePreferences,
                bridgeApiClient = bridgeApiClient,
                updatePreferences = updatePreferences,
                updateChecker = updateChecker,
                listenerDiagnosticsState = listenerDiagnosticsState,
                onRetryBridge = onRetryBridge,
                onCancelBridge = onCancelBridge,
            ) as T
        }
    }
}
