package com.hdhr.nibs.service

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.hdhr.nibs.NibsApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

class HonestNotificationListenerService : NotificationListenerService() {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        // Prevent transient SQLite/runtime errors from crashing the listener process, while keeping them visible in Settings.
        runCatching { diagnostics.onError(throwable) }
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val app: NibsApplication
        get() = application as NibsApplication

    private val ingestHandler: NotificationIngestHandler
        get() = app.ingestHandler

    private val diagnostics: ListenerDiagnostics
        get() = app.listenerDiagnostics

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = WeakReference(this)
        diagnostics.onConnected()
        rescanActiveNotifications()
    }

    override fun onListenerDisconnected() {
        val current = activeInstance?.get()
        if (current == null || current === this) {
            activeInstance = null
            diagnostics.onDisconnected()
        }
        if (NotificationAccessHelper.isEnabled(this) && diagnostics.shouldAttemptAutoRebind()) {
            runCatching {
                requestRebind(ComponentName(this, HonestNotificationListenerService::class.java))
            }.onFailure { diagnostics.onError(it) }
        }
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Hard package gate before inspecting notification extras
        if (sbn == null || sbn.packageName != NotificationIngestHandler.HONEST_PACKAGE) {
            return
        }
        diagnostics.onHonestEventReceived()
        val snapshot = toSnapshot(sbn)
        serviceScope.launch {
            try {
                val outcome = ingestHandler.handle(snapshot)
                if (outcome == IngestOutcome.SkippedGroupSummary) {
                    diagnostics.onSkippedGroupSummary()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                diagnostics.onError(e)
            }
        }
    }

    override fun onDestroy() {
        val current = activeInstance?.get()
        if (current == null || current === this) {
            activeInstance = null
            diagnostics.onDisconnected()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    fun rescanActiveNotifications() {
        val snapshots = try {
            activeNotifications.orEmpty().mapNotNull { sbn ->
                if (sbn != null && sbn.packageName == NotificationIngestHandler.HONEST_PACKAGE) {
                    toSnapshot(sbn)
                } else {
                    null
                }
            }
        } catch (e: Throwable) {
            diagnostics.onError(e)
            return
        }
        if (snapshots.isEmpty()) return
        serviceScope.launch {
            ingestHandler.handleBatch(
                snapshots = snapshots,
                onOutcome = { outcome ->
                    if (outcome == IngestOutcome.SkippedGroupSummary) {
                        diagnostics.onSkippedGroupSummary()
                    }
                },
                onError = { error -> diagnostics.onError(error) },
            )
        }
    }

    private fun toSnapshot(sbn: StatusBarNotification): RawNotificationSnapshot {
        val notification = sbn.notification
        val extras = notification?.extras
        val isSummary = ((notification?.flags ?: 0) and Notification.FLAG_GROUP_SUMMARY) != 0
        return RawNotificationSnapshot(
            packageName = sbn.packageName,
            key = sbn.key,
            postTimeMillis = sbn.postTime,
            isGroupSummary = isSummary,
            title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
        )
    }

    companion object {
        @Volatile
        private var activeInstance: WeakReference<HonestNotificationListenerService>? = null

        fun triggerRescan(): Boolean {
            val service = activeInstance?.get() ?: return false
            service.rescanActiveNotifications()
            return true
        }
    }
}
