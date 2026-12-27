package com.hdhr.nibs

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hdhr.nibs.data.bridge.BridgeSyncScheduler
import com.hdhr.nibs.data.update.GitHubUpdateChecker
import com.hdhr.nibs.service.HonestNotificationListenerService
import com.hdhr.nibs.service.NotificationAccessHelper
import com.hdhr.nibs.ui.MainViewModel
import com.hdhr.nibs.ui.TransactionsScreen
import com.hdhr.nibs.ui.theme.NibsTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val app = application as NibsApplication
        MainViewModel.Factory(
            repository = app.repository,
            copyPreferences = app.copyPreferences,
            bridgePreferences = app.bridgePreferences,
            bridgeApiClient = app.bridgeApiClient,
            updatePreferences = app.updatePreferences,
            updateChecker = app.updateChecker,
            listenerDiagnosticsState = app.listenerDiagnostics.state,
            onRetryBridge = { BridgeSyncScheduler.enqueue(app, replace = true, includeRejected = true) },
            onCancelBridge = { BridgeSyncScheduler.cancel(app) },
        )
    }

    private fun refreshListenerStatus() {
        val app = application as NibsApplication
        val enabled = NotificationAccessHelper.isEnabled(this)
        viewModel.setListenerEnabled(enabled)
        if (enabled && !app.listenerDiagnostics.state.value.isConnected && app.listenerDiagnostics.shouldAttemptAutoRebind()) {
            NotificationAccessHelper.requestRebind(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshListenerStatus()
        viewModel.checkForUpdatesIfEnabled()

        setContent {
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        refreshListenerStatus()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            NibsTheme {
                TransactionsScreen(
                    uiState = uiState,
                    zoneId = viewModel.zoneId,
                    onToggleSelection = viewModel::toggleSelection,
                    onToggleSelectAllForDate = viewModel::toggleSelectAllForDate,
                    onClearSelection = viewModel::clearSelection,
                    onBuildCopyTotalText = viewModel::buildCopyTotalText,
                    onBuildCopyBreakdownText = viewModel::buildCopyBreakdownText,
                    onDeleteTransaction = viewModel::deleteTransaction,
                    onUndoDelete = viewModel::undoDelete,
                    onAddManualTransaction = viewModel::addManualTransaction,
                    onCopyFormatChanged = viewModel::setCopyFormat,
                    onSaveBridgeConfig = viewModel::saveBridgeConfig,
                    onTestBridgeConnection = viewModel::testBridgeConnection,
                    onRetryPendingForwards = viewModel::retryPendingForwards,
                    onDismissFailedForwards = viewModel::dismissFailedForwards,
                    onSetUpdateCheckChoice = viewModel::setUpdateCheckChoice,
                    onCheckForUpdatesNow = viewModel::checkForUpdatesNow,
                    onOpenReleaseUrl = { rawUrl ->
                        val target = rawUrl?.takeIf { GitHubUpdateChecker.isAllowedReleaseUrl(it) }
                            ?: GitHubUpdateChecker.RELEASES_PAGE_URL
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                        }
                    },
                    onDismissUpdateBanner = viewModel::dismissUpdateBanner,
                    onClearUnmatchedLog = viewModel::clearUnmatchedLog,
                    onOpenNotificationSettings = {
                        NotificationAccessHelper.openNotificationListenerSettings(this@MainActivity)
                    },
                    onReconnectListener = {
                        val rescanned = HonestNotificationListenerService.triggerRescan()
                        if (!rescanned) {
                            NotificationAccessHelper.requestRebind(this@MainActivity)
                        }
                        rescanned
                    },
                    onOpenBatterySettings = {
                        NotificationAccessHelper.openBatteryOptimizationSettings(this@MainActivity)
                    },
                )
            }
        }
    }
}
