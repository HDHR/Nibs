package com.hdhr.nibs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.hdhr.nibs.BuildConfig
import com.hdhr.nibs.data.bridge.BridgeConfig
import com.hdhr.nibs.data.db.PendingForwardEntity
import com.hdhr.nibs.data.db.UnmatchedNotificationEntity
import com.hdhr.nibs.data.format.CopyFormat
import com.hdhr.nibs.data.update.UpdateCheckResult
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val LOG_TIME_FORMATTER = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    uiState: MainUiState,
    zoneId: ZoneId,
    onDismiss: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onReconnectListener: () -> Boolean,
    onOpenBatterySettings: () -> Unit,
    onCopyFormatChanged: (CopyFormat) -> Unit,
    onSaveBridgeConfig: (enabled: Boolean, serverUrl: String, ingestToken: String) -> String?,
    onTestBridgeConnection: suspend (serverUrl: String, ingestToken: String) -> Result<String>,
    onRetryPendingForwards: () -> Unit,
    onDismissFailedForwards: () -> Unit,
    onSetUpdateCheckChoice: (Boolean) -> Unit,
    onCheckForUpdatesNow: suspend () -> UpdateCheckResult,
    onOpenReleaseUrl: (String?) -> Unit,
    onClearUnmatchedLog: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Hoisted above LazyColumn so scrolling through unmatched logs preserves unsaved edits.
    // Intentionally plain remember (not rememberSaveable) so ingestToken stays out of savedInstanceState.
    val savedConfig = uiState.bridgeConfig
    var bridgeEnabled by remember(savedConfig) { mutableStateOf(savedConfig.enabled) }
    var bridgeServerUrl by remember(savedConfig) { mutableStateOf(savedConfig.serverUrl) }
    var bridgeIngestToken by remember(savedConfig) { mutableStateOf(savedConfig.ingestToken) }
    var bridgeTokenVisible by remember { mutableStateOf(false) }
    var bridgeTesting by remember { mutableStateOf(false) }
    var bridgeValidationError by remember(savedConfig) { mutableStateOf<String?>(null) }
    var checkingUpdates by remember { mutableStateOf(false) }

    val showInSheetMessage: (String) -> Unit = { message ->
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "settings_title") {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                item(key = "listener_status") {
                    val diag = uiState.listenerDiagnostics
                    val cardColor = when {
                        !uiState.isListenerEnabled -> MaterialTheme.colorScheme.errorContainer
                        diag.isConnected -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.tertiaryContainer
                    }
                    val statusHeadline = when {
                        !uiState.isListenerEnabled -> "Notification access required"
                        diag.isConnected -> {
                            val time = diag.lastConnectedAtMillis?.let {
                                " · ${DateLabelFormatter.formatTime(it, zoneId)}"
                            }.orEmpty()
                            "Listener connected$time"
                        }
                        else -> "Access granted · Waiting to bind"
                    }
                    val lastEventText = diag.lastEventAtMillis?.let {
                        DateLabelFormatter.formatTime(it, zoneId)
                    } ?: "none"

                    Card(
                        colors = CardDefaults.cardColors(containerColor = cardColor),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = if (uiState.isListenerEnabled) {
                                        Icons.Rounded.NotificationsActive
                                    } else {
                                        Icons.Rounded.NotificationsOff
                                    },
                                    contentDescription = null,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = statusHeadline,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "Reads only Honest (com.honestbank.android).",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (uiState.isListenerEnabled && diag.isConnected) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = "Connected",
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                } else if (!uiState.isListenerEnabled) {
                                    Button(onClick = onOpenNotificationSettings) {
                                        Text("Enable")
                                    }
                                }
                            }

                            if (uiState.isListenerEnabled) {
                                Text(
                                    text = "Honest seen: ${diag.honestEventsReceived} · Skipped summaries: ${diag.skippedGroupSummaries} · Last: $lastEventText",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                                if (diag.lastError != null) {
                                    Text(
                                        text = "Last error: ${diag.lastError}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            val rescanned = onReconnectListener()
                                            showInSheetMessage(
                                                if (rescanned) "Rescanning Honest notifications" else "Rebind requested",
                                            )
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = if (diag.isConnected) "Rescan" else "Reconnect",
                                            modifier = Modifier.padding(start = 4.dp),
                                        )
                                    }
                                    if (!diag.isConnected) {
                                        TextButton(onClick = onOpenNotificationSettings) {
                                            Text("Toggle access")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "battery_shortcut") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(imageVector = Icons.Rounded.BatterySaver, contentDescription = null)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Keep listener reliable",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "Set Nibs to Unrestricted battery usage if alerts stop arriving.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(onClick = onOpenBatterySettings) {
                            Text("Open")
                        }
                    }
                }

                item(key = "divider_1") {
                    HorizontalDivider()
                }

                item(key = "copy_format") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Copy total format",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            val options = listOf(
                                CopyFormat.WITH_RP to "Rp996.121",
                                CopyFormat.DIGITS_ONLY to "996121",
                            )
                            options.forEachIndexed { index, (format, label) ->
                                SegmentedButton(
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = options.size,
                                    ),
                                    onClick = { onCopyFormatChanged(format) },
                                    selected = uiState.copyFormat == format,
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                }

                item(key = "divider_2") {
                    HorizontalDivider()
                }

                item(key = "telegram_bridge") {
                    TelegramBridgeCard(
                        savedConfig = savedConfig,
                        pendingForwards = uiState.pendingForwards,
                        enabled = bridgeEnabled,
                        serverUrl = bridgeServerUrl,
                        ingestToken = bridgeIngestToken,
                        tokenVisible = bridgeTokenVisible,
                        isTesting = bridgeTesting,
                        validationError = bridgeValidationError,
                        onEnabledChange = {
                            bridgeEnabled = it
                            bridgeValidationError = null
                        },
                        onServerUrlChange = {
                            bridgeServerUrl = it
                            bridgeValidationError = null
                        },
                        onIngestTokenChange = {
                            bridgeIngestToken = it
                            bridgeValidationError = null
                        },
                        onToggleTokenVisible = { bridgeTokenVisible = !bridgeTokenVisible },
                        onSave = {
                            val error = onSaveBridgeConfig(
                                bridgeEnabled,
                                bridgeServerUrl,
                                bridgeIngestToken,
                            )
                            bridgeValidationError = error
                            if (error == null) {
                                showInSheetMessage(
                                    if (bridgeEnabled) "Telegram bridge saved" else "Telegram bridge disabled",
                                )
                            }
                        },
                        onTest = {
                            bridgeTesting = true
                            scope.launch {
                                try {
                                    val result = onTestBridgeConnection(
                                        bridgeServerUrl,
                                        bridgeIngestToken,
                                    )
                                    showInSheetMessage(
                                        result.fold(
                                            onSuccess = { it },
                                            onFailure = { it.message ?: "Connection test failed" },
                                        ),
                                    )
                                } finally {
                                    bridgeTesting = false
                                }
                            }
                        },
                        onRetry = {
                            if (savedConfig.enabled && savedConfig.isConfigured) {
                                onRetryPendingForwards()
                                showInSheetMessage("Retry queued")
                            } else {
                                showInSheetMessage("Enable and save the bridge first")
                            }
                        },
                        onDismissFailed = {
                            onDismissFailedForwards()
                            showInSheetMessage("Dismissed failed items")
                        },
                    )
                }

                item(key = "divider_3") {
                    HorizontalDivider()
                }

                item(key = "app_updates") {
                    AppUpdatesCard(
                        autoCheckEnabled = uiState.updatePrefs.enabled,
                        availableTag = uiState.availableUpdate?.tagName,
                        availableUrl = uiState.availableUpdate?.htmlUrl,
                        isChecking = checkingUpdates,
                        onToggleAutoCheck = { enabled ->
                            onSetUpdateCheckChoice(enabled)
                            showInSheetMessage(
                                if (enabled) "Update checks enabled" else "Update checks disabled",
                            )
                        },
                        onCheckNow = {
                            checkingUpdates = true
                            scope.launch {
                                try {
                                    when (val result = onCheckForUpdatesNow()) {
                                        is UpdateCheckResult.UpdateAvailable -> {
                                            showInSheetMessage("Update available: ${result.release.tagName}")
                                        }
                                        is UpdateCheckResult.UpToDate -> {
                                            showInSheetMessage("You're up to date (v${result.currentVersion})")
                                        }
                                        is UpdateCheckResult.Error -> {
                                            showInSheetMessage(result.message)
                                        }
                                    }
                                } finally {
                                    checkingUpdates = false
                                }
                            }
                        },
                        onOpenRelease = onOpenReleaseUrl,
                    )
                }

                item(key = "divider_4") {
                    HorizontalDivider()
                }

                item(key = "unmatched_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Unmatched Honest notifications",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "Latest 50 non-matching alerts from Honest only.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (uiState.unmatchedNotifications.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    onClearUnmatchedLog()
                                    showInSheetMessage("Unmatched log cleared")
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                                Text("Clear")
                            }
                        }
                    }
                }

                if (uiState.unmatchedNotifications.isEmpty()) {
                    item(key = "unmatched_empty") {
                        Text(
                            text = "No unmatched Honest notifications logged.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                } else {
                    items(uiState.unmatchedNotifications, key = { it.id }) { item ->
                        UnmatchedLogRow(
                            item = item,
                            zoneId = zoneId,
                            onCopy = {
                                val formatted = "${item.title}\n${item.text}\n[${item.reason}]"
                                clipboard.setText(AnnotatedString(formatted))
                                showInSheetMessage("Copied raw notification")
                            },
                        )
                    }
                }

                item(key = "sheet_bottom_spacer") {
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun UnmatchedLogRow(
    item: UnmatchedNotificationEntity,
    zoneId: ZoneId,
    onCopy: () -> Unit,
) {
    val timeLabel = Instant.ofEpochMilli(item.postedAtMillis)
        .atZone(zoneId)
        .format(LOG_TIME_FORMATTER)

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title.ifBlank { "(no title)" },
                    style = MaterialTheme.typography.labelLarge,
                )
                if (item.text.isNotBlank()) {
                    Text(
                        text = item.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "$timeLabel · ${item.reason}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onCopy) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "Copy raw notification",
                )
            }
        }
    }
}

@Composable
private fun TelegramBridgeCard(
    savedConfig: BridgeConfig,
    pendingForwards: List<PendingForwardEntity>,
    enabled: Boolean,
    serverUrl: String,
    ingestToken: String,
    tokenVisible: Boolean,
    isTesting: Boolean,
    validationError: String?,
    onEnabledChange: (Boolean) -> Unit,
    onServerUrlChange: (String) -> Unit,
    onIngestTokenChange: (String) -> Unit,
    onToggleTokenVisible: () -> Unit,
    onSave: () -> Unit,
    onTest: () -> Unit,
    onRetry: () -> Unit,
    onDismissFailed: () -> Unit,
) {
    val failedRows = pendingForwards.filter { !it.lastError.isNullOrBlank() }
    val statusText = when {
        pendingForwards.isNotEmpty() && failedRows.isNotEmpty() && failedRows.size < pendingForwards.size -> {
            "${pendingForwards.size} pending (${failedRows.size} failed): ${failedRows.first().lastError}"
        }
        pendingForwards.isNotEmpty() && failedRows.isNotEmpty() -> {
            "${failedRows.size} failed: ${failedRows.first().lastError}"
        }
        pendingForwards.isNotEmpty() -> "${pendingForwards.size} pending"
        savedConfig.enabled && savedConfig.isConfigured -> "All synced"
        else -> "Not configured"
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Telegram bridge",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (enabled) {
                            "Forwards new Honest alerts over HTTPS to your VPS."
                        } else {
                            "Off — app makes zero network requests"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = onEnabledChange,
                )
            }

            OutlinedTextField(
                value = serverUrl,
                onValueChange = onServerUrlChange,
                label = { Text("Server URL (HTTPS)") },
                placeholder = { Text("https://nibs.example.com") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = ingestToken,
                onValueChange = onIngestTokenChange,
                label = { Text("Ingest token") },
                singleLine = true,
                visualTransformation = if (tokenVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
                trailingIcon = {
                    IconButton(onClick = onToggleTokenVisible) {
                        Icon(
                            imageVector = if (tokenVisible) {
                                Icons.Rounded.VisibilityOff
                            } else {
                                Icons.Rounded.Visibility
                            },
                            contentDescription = if (tokenVisible) "Hide token" else "Show token",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            if (validationError != null) {
                Text(
                    text = validationError,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onSave,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save")
                }
                OutlinedButton(
                    enabled = !isTesting,
                    onClick = onTest,
                    modifier = Modifier.weight(1f),
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                    } else {
                        Text("Test")
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failedRows.isNotEmpty()) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f),
                )
                if (failedRows.isNotEmpty()) {
                    TextButton(onClick = onDismissFailed) {
                        Text("Dismiss")
                    }
                }
                if (pendingForwards.isNotEmpty()) {
                    TextButton(onClick = onRetry) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Retry",
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }

            Text(
                text = "Bot token stays on your VPS. Setup guide: server/README.md",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AppUpdatesCard(
    autoCheckEnabled: Boolean,
    availableTag: String?,
    availableUrl: String?,
    isChecking: Boolean,
    onToggleAutoCheck: (Boolean) -> Unit,
    onCheckNow: () -> Unit,
    onOpenRelease: (String?) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "App updates",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (autoCheckEnabled) {
                            "Checks GitHub Releases on launch · v${BuildConfig.VERSION_NAME}"
                        } else {
                            "Off — no GitHub requests · v${BuildConfig.VERSION_NAME}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = autoCheckEnabled,
                    onCheckedChange = onToggleAutoCheck,
                )
            }

            if (availableTag != null) {
                Text(
                    text = "New version available: $availableTag",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    enabled = !isChecking,
                    onClick = onCheckNow,
                    modifier = Modifier.weight(1f),
                ) {
                    if (isChecking) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                    } else {
                        Text("Check now")
                    }
                }
                Button(
                    onClick = { onOpenRelease(availableUrl) },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = if (availableTag != null) "Open $availableTag" else "Releases",
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }
}
