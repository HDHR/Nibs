package com.hdhr.nibs.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hdhr.nibs.data.db.TransactionEntity
import com.hdhr.nibs.data.format.CopyFormat
import com.hdhr.nibs.data.format.CurrencyFormatter
import com.hdhr.nibs.data.update.UpdateCheckResult
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionsScreen(
    uiState: MainUiState,
    zoneId: ZoneId,
    onToggleSelection: (Long) -> Unit,
    onToggleSelectAllForDate: (String) -> Unit,
    onClearSelection: () -> Unit,
    onBuildCopyTotalText: () -> String,
    onBuildCopyBreakdownText: () -> String,
    onDeleteTransaction: (Long) -> Unit,
    onUndoDelete: (Long) -> Unit,
    onAddManualTransaction: (String, String, LocalDate, LocalTime, Boolean) -> String?,
    onCopyFormatChanged: (CopyFormat) -> Unit,
    onSaveBridgeConfig: (enabled: Boolean, serverUrl: String, ingestToken: String) -> String?,
    onTestBridgeConnection: suspend (serverUrl: String, ingestToken: String) -> Result<String>,
    onRetryPendingForwards: () -> Unit,
    onDismissFailedForwards: () -> Unit,
    onSetUpdateCheckChoice: (Boolean) -> Unit,
    onCheckForUpdatesNow: suspend () -> UpdateCheckResult,
    onOpenReleaseUrl: (String?) -> Unit,
    onDismissUpdateBanner: () -> Unit,
    onClearUnmatchedLog: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onReconnectListener: () -> Boolean,
    onOpenBatterySettings: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    var showAddDialog by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    val showMessage: (String) -> Unit = { message ->
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Nibs",
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                actions = {
                    IconButton(onClick = { showAddDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "Add manual transaction",
                        )
                    }
                    IconButton(onClick = { showSettingsSheet = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Settings",
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(
                    bottom = if (uiState.selectedIds.isNotEmpty()) 92.dp else 0.dp,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                AnimatedVisibility(visible = !uiState.isListenerEnabled) {
                    PermissionBanner(
                        onEnableClick = onOpenNotificationSettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }

                AnimatedVisibility(visible = uiState.availableUpdate != null) {
                    val release = uiState.availableUpdate
                    if (release != null) {
                        UpdateAvailableBanner(
                            tagName = release.tagName,
                            onOpenClick = { onOpenReleaseUrl(release.htmlUrl) },
                            onDismissClick = onDismissUpdateBanner,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }

                if (uiState.sections.isEmpty()) {
                    EmptyTransactionsState(
                        isListenerEnabled = uiState.isListenerEnabled,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = if (uiState.selectedIds.isNotEmpty()) 112.dp else 24.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        uiState.sections.forEach { section ->
                            item(key = "header_${section.localDate}") {
                                DateSectionHeader(
                                    section = section,
                                    onToggleSelectAll = { onToggleSelectAllForDate(section.localDate) },
                                )
                            }
                            items(
                                items = section.items,
                                key = { it.id },
                            ) { item ->
                                SwipeableTransactionRow(
                                    item = item,
                                    selected = item.id in uiState.selectedIds,
                                    zoneId = zoneId,
                                    onToggle = { onToggleSelection(item.id) },
                                    onDelete = {
                                        onDeleteTransaction(item.id)
                                        scope.launch {
                                            snackbarHostState.currentSnackbarData?.dismiss()
                                            val result = snackbarHostState.showSnackbar(
                                                message = "Removed ${item.merchant}",
                                                actionLabel = "Undo",
                                                duration = SnackbarDuration.Short,
                                            )
                                            if (result == SnackbarResult.ActionPerformed) {
                                                onUndoDelete(item.id)
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = uiState.selectedIds.isNotEmpty(),
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                SelectionBottomBar(
                    selectedCount = uiState.selectedIds.size,
                    selectedTotalIdr = uiState.selectedTotalIdr,
                    onCopyTotal = {
                        val text = onBuildCopyTotalText()
                        clipboard.setText(AnnotatedString(text))
                        showMessage("Copied $text")
                    },
                    onCopyBreakdown = {
                        val text = onBuildCopyBreakdownText()
                        clipboard.setText(AnnotatedString(text))
                        showMessage("Copied breakdown")
                    },
                    onClear = onClearSelection,
                )
            }
        }
    }

    if (showAddDialog) {
        AddManualDialog(
            showForwardOption = uiState.bridgeConfig.enabled && uiState.bridgeConfig.isConfigured,
            onDismiss = { showAddDialog = false },
            onSave = onAddManualTransaction,
        )
    }

    if (showSettingsSheet) {
        SettingsSheet(
            uiState = uiState,
            zoneId = zoneId,
            onDismiss = { showSettingsSheet = false },
            onOpenNotificationSettings = onOpenNotificationSettings,
            onReconnectListener = onReconnectListener,
            onOpenBatterySettings = onOpenBatterySettings,
            onCopyFormatChanged = onCopyFormatChanged,
            onSaveBridgeConfig = onSaveBridgeConfig,
            onTestBridgeConnection = onTestBridgeConnection,
            onRetryPendingForwards = onRetryPendingForwards,
            onDismissFailedForwards = onDismissFailedForwards,
            onSetUpdateCheckChoice = onSetUpdateCheckChoice,
            onCheckForUpdatesNow = onCheckForUpdatesNow,
            onOpenReleaseUrl = onOpenReleaseUrl,
            onClearUnmatchedLog = onClearUnmatchedLog,
        )
    }

    if (!uiState.updatePrefs.hasPromptedOnFirstLaunch) {
        AlertDialog(
            onDismissRequest = { onSetUpdateCheckChoice(false) },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                )
            },
            title = { Text("Check for updates?") },
            text = {
                Text(
                    "Allow Nibs to check GitHub Releases over HTTPS when you open the app? " +
                        "Choose Not now to stay offline unless you enable the Telegram bridge. " +
                        "You can change this anytime in Settings.",
                )
            },
            confirmButton = {
                TextButton(onClick = { onSetUpdateCheckChoice(true) }) {
                    Text("Enable")
                }
            },
            dismissButton = {
                TextButton(onClick = { onSetUpdateCheckChoice(false) }) {
                    Text("Not now")
                }
            },
        )
    }
}

@Composable
private fun UpdateAvailableBanner(
    tagName: String,
    onOpenClick: () -> Unit,
    onDismissClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.SystemUpdate,
                contentDescription = null,
            )
            Text(
                text = "Update available: $tagName",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onOpenClick) {
                Text("Open")
            }
            IconButton(onClick = onDismissClick) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss update notice",
                )
            }
        }
    }
}

@Composable
private fun PermissionBanner(
    onEnableClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.NotificationsOff,
                contentDescription = null,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Enable notification access",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Needed to capture Honest transaction notifications. Only Honest is read.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Button(onClick = onEnableClick) {
                Text("Allow")
            }
        }
    }
}

@Composable
private fun EmptyTransactionsState(
    isListenerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.ReceiptLong,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = if (isListenerEnabled) {
                "Waiting for Honest notifications"
            } else {
                "No transactions yet"
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = if (isListenerEnabled) {
                "New Honest card transactions will appear here automatically grouped by date, or tap + to add one manually."
            } else {
                "Allow notification access above so Nibs can capture Honest transactions automatically, or tap + to add one manually."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun DateSectionHeader(
    section: DateSection,
    onToggleSelectAll: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = section.label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = CurrencyFormatter.formatIdr(section.subtotalIdr),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onToggleSelectAll) {
            Text(if (section.allSelected) "Clear" else "Select all")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableTransactionRow(
    item: TransactionEntity,
    selected: Boolean,
    zoneId: ZoneId,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    val dismissState = rememberSwipeToDismissBoxState()

    LaunchedEffect(dismissState.currentValue) {
        if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) {
            onDelete()
            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            val showDeleteBackground =
                dismissState.dismissDirection == SwipeToDismissBoxValue.EndToStart ||
                    dismissState.targetValue == SwipeToDismissBoxValue.EndToStart
            if (showDeleteBackground) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = "Delete transaction",
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            } else {
                Spacer(modifier = Modifier.fillMaxSize())
            }
        },
        content = {
            val containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = containerColor),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onToggle() },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.merchant,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = DateLabelFormatter.formatTime(item.postedAtMillis, zoneId),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (item.isManual) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                ) {
                                    Text(
                                        text = "Manual",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = CurrencyFormatter.formatIdr(item.amountIdr),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
        },
    )
}

@Composable
private fun SelectionBottomBar(
    selectedCount: Int,
    selectedTotalIdr: Long,
    onCopyTotal: () -> Unit,
    onCopyBreakdown: () -> Unit,
    onClear: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$selectedCount selected",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.8f),
                )
                Text(
                    text = CurrencyFormatter.formatIdr(selectedTotalIdr),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FilledTonalIconButton(onClick = onCopyBreakdown) {
                Icon(
                    imageVector = Icons.Rounded.FormatListBulleted,
                    contentDescription = "Copy breakdown list",
                )
            }
            Button(onClick = onCopyTotal) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Copy")
            }
            IconButton(onClick = onClear) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Clear selection",
                    tint = MaterialTheme.colorScheme.inverseOnSurface,
                )
            }
        }
    }
}
