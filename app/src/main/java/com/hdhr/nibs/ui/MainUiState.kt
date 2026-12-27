package com.hdhr.nibs.ui

import com.hdhr.nibs.data.bridge.BridgeConfig
import com.hdhr.nibs.data.db.PendingForwardEntity
import com.hdhr.nibs.data.db.TransactionEntity
import com.hdhr.nibs.data.db.UnmatchedNotificationEntity
import com.hdhr.nibs.data.format.CopyFormat
import com.hdhr.nibs.data.update.ReleaseInfo
import com.hdhr.nibs.data.update.UpdatePrefsState
import com.hdhr.nibs.service.ListenerDiagnosticsState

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
    val listenerDiagnostics: ListenerDiagnosticsState = ListenerDiagnosticsState(),
    val unmatchedNotifications: List<UnmatchedNotificationEntity> = emptyList(),
    val bridgeConfig: BridgeConfig = BridgeConfig(),
    val pendingForwards: List<PendingForwardEntity> = emptyList(),
    val updatePrefs: UpdatePrefsState = UpdatePrefsState(),
    val availableUpdate: ReleaseInfo? = null,
)
