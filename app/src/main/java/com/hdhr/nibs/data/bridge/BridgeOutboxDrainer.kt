package com.hdhr.nibs.data.bridge

import com.hdhr.nibs.data.repo.TransactionRepository

enum class DrainOutcome {
    Done,
    RetryLater,
}

class BridgeOutboxDrainer(
    private val repository: TransactionRepository,
    private val preferences: BridgePreferences,
    private val apiClient: BridgeApiClient,
) {
    suspend fun drain(): DrainOutcome {
        val config = preferences.config.value
        if (!config.enabled || !config.isConfigured) {
            return DrainOutcome.Done
        }

        val pending = repository.listPendingForwards()
        for (item in pending) {
            when (val result = apiClient.sendTransaction(config, item)) {
                SendResult.Success -> {
                    repository.deletePendingForward(item.id)
                }
                is SendResult.RetryableError -> {
                    repository.recordForwardFailure(
                        id = item.id,
                        attempts = item.attempts + 1,
                        error = result.message,
                    )
                    return DrainOutcome.RetryLater
                }
                is SendResult.PermanentError -> {
                    repository.recordForwardFailure(
                        id = item.id,
                        attempts = item.attempts + 1,
                        error = result.message,
                    )
                    return DrainOutcome.Done
                }
            }
        }
        return DrainOutcome.Done
    }
}
