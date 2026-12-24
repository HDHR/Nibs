package com.hdhr.nibs.ui

import com.hdhr.nibs.data.db.TransactionEntity
import com.hdhr.nibs.data.db.UnmatchedNotificationEntity
import com.hdhr.nibs.data.format.CopyFormat

data class DateSection(
    val localDate: String,
    val label: String,
    val subtotalIdr: Long,
    val items: List<TransactionEntity>,
    val allSelected: Boolean,
)

data class MainUiState(
    val sections: List<DateSection> = emptyList(),
    val selectedIds: Set<Long> = emptySet(),
    val selectedTotalIdr: Long = 0L,
    val copyFormat: CopyFormat = CopyFormat.WITH_RP,
    val isListenerEnabled: Boolean = false,
    val unmatchedNotifications: List<UnmatchedNotificationEntity> = emptyList(),
)
