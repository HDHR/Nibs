package com.hdhr.nibs.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.hdhr.nibs.data.format.ClipboardTextFormatter
import com.hdhr.nibs.data.format.CopyFormat
import com.hdhr.nibs.data.format.CopyLineItem
import com.hdhr.nibs.data.prefs.CopyPreferences
import com.hdhr.nibs.data.repo.TransactionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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
    private val todayProvider: () -> LocalDate = { LocalDate.now() },
    val zoneId: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {

    private val selectedIds = MutableStateFlow<Set<Long>>(emptySet())
    private val listenerEnabled = MutableStateFlow(false)

    val uiState: StateFlow<MainUiState> = combine(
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
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MainUiState(copyFormat = copyPreferences.copyFormat.value),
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
    ): String? {
        val cleanMerchant = merchant.trim()
        if (cleanMerchant.isEmpty()) {
            return "Enter a merchant name."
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
            )
        }
        return null
    }

    companion object {
        private val VALID_MANUAL_IDR_REGEX = Regex("""^(?:\d{1,3}(?:\.\d{3})*|\d+)$""")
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
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(MainViewModel::class.java))
            return MainViewModel(repository, copyPreferences) as T
        }
    }
}
