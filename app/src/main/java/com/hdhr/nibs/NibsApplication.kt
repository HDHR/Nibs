package com.hdhr.nibs

import android.app.Application
import androidx.room.withTransaction
import com.hdhr.nibs.data.bridge.BridgeApiClient
import com.hdhr.nibs.data.bridge.BridgePreferences
import com.hdhr.nibs.data.bridge.BridgeSyncScheduler
import com.hdhr.nibs.data.bridge.DefaultBridgePreferences
import com.hdhr.nibs.data.bridge.HttpBridgeApiClient
import com.hdhr.nibs.data.db.NibsDatabase
import com.hdhr.nibs.data.prefs.CopyPreferences
import com.hdhr.nibs.data.prefs.SharedPrefsCopyPreferences
import com.hdhr.nibs.data.repo.DefaultTransactionRepository
import com.hdhr.nibs.data.repo.TransactionRepository
import com.hdhr.nibs.service.NotificationIngestHandler

class NibsApplication : Application() {
    val database: NibsDatabase by lazy { NibsDatabase.create(this) }

    val bridgePreferences: BridgePreferences by lazy {
        DefaultBridgePreferences.create(this)
    }

    val bridgeApiClient: BridgeApiClient by lazy {
        HttpBridgeApiClient()
    }

    val repository: TransactionRepository by lazy {
        DefaultTransactionRepository(
            transactionDao = database.transactionDao(),
            unmatchedDao = database.unmatchedNotificationDao(),
            pendingForwardDao = database.pendingForwardDao(),
            shouldEnqueueForward = {
                val cfg = bridgePreferences.config.value
                cfg.enabled && cfg.isConfigured
            },
            onForwardEnqueued = {
                BridgeSyncScheduler.enqueue(this)
            },
            runInTransaction = { block -> database.withTransaction { block() } },
        )
    }

    val copyPreferences: CopyPreferences by lazy {
        SharedPrefsCopyPreferences(this)
    }

    val ingestHandler: NotificationIngestHandler by lazy {
        NotificationIngestHandler(repository)
    }
}
