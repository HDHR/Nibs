package com.hdhr.nibs.service

import android.app.Notification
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

class HonestNotificationListenerService : NotificationListenerService() {

    private val exceptionHandler = CoroutineExceptionHandler { _, _ ->
        // Prevent transient SQLite/runtime errors from crashing the listener process.
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val ingestHandler: NotificationIngestHandler
        get() = (application as NibsApplication).ingestHandler

    override fun onListenerConnected() {
        super.onListenerConnected()
        val snapshots = runCatching { activeNotifications }
            .getOrNull()
            .orEmpty()
            .mapNotNull { sbn ->
                if (sbn != null && sbn.packageName == NotificationIngestHandler.HONEST_PACKAGE) {
                    toSnapshot(sbn)
                } else {
                    null
                }
            }
        if (snapshots.isNotEmpty()) {
            serviceScope.launch {
                ingestHandler.handleBatch(snapshots)
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Hard package gate before inspecting notification extras
        if (sbn == null || sbn.packageName != NotificationIngestHandler.HONEST_PACKAGE) {
            return
        }
        val snapshot = toSnapshot(sbn)
        serviceScope.launch {
            try {
                ingestHandler.handle(snapshot)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Swallow unexpected DB/runtime errors to keep the listener alive.
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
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
}
