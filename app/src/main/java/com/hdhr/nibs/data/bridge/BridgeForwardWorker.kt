package com.hdhr.nibs.data.bridge

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.hdhr.nibs.NibsApplication

class BridgeForwardWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as NibsApplication
        val drainer = BridgeOutboxDrainer(
            repository = app.repository,
            preferences = app.bridgePreferences,
            apiClient = app.bridgeApiClient,
        )
        val includeRejected = inputData.getBoolean(BridgeSyncScheduler.KEY_INCLUDE_REJECTED, false)
        return when (drainer.drain(includeRejected = includeRejected)) {
            DrainOutcome.Done -> Result.success()
            DrainOutcome.RetryLater -> Result.retry()
        }
    }
}
