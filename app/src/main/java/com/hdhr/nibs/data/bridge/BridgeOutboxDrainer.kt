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
    suspend fun drain(includeRejected: Boolean = false): DrainOutcome {
        val attemptedIds = mutableSetOf<Long>()
        while (true) {
            val config = preferences.config.value
            if (!config.enabled || !config.isConfigured) {
                return DrainOutcome.Done
            }

            val pending = repository.listPendingForwards()
            val next = pending.firstOrNull { item ->
                item.id !in attemptedIds &&
                    (includeRejected || item.lastError?.startsWith(REJECTED_PREFIX) != true)
            } ?: return DrainOutcome.Done

            attemptedIds.add(next.id)
            when (val result = apiClient.sendTransaction(config, next)) {
                SendResult.Success -> {
                    repository.deletePendingForward(next.id)
                }
                is SendResult.RetryableError -> {
                    repository.recordForwardFailure(
                        id = next.id,
                        attempts = next.attempts + 1,
                        error = result.message,
                    )
                    return DrainOutcome.RetryLater
                }
                is SendResult.RejectedError -> {
                    repository.recordForwardFailure(
                        id = next.id,
                        attempts = next.attempts + 1,
                        error = "$REJECTED_PREFIX${result.message}",
                    )
                }
                is SendResult.PermanentError -> {
                    repository.recordForwardFailure(
                        id = next.id,
                        attempts = next.attempts + 1,
                        error = result.message,
                    )
                    return DrainOutcome.Done
                }
            }
        }
    }

    companion object {
        const val REJECTED_PREFIX = "Rejected: "
    }
}
