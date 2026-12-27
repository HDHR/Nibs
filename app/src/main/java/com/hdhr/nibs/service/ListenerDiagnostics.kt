package com.hdhr.nibs.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ListenerDiagnosticsState(
    val isConnected: Boolean = false,
    val lastConnectedAtMillis: Long? = null,
    val lastEventAtMillis: Long? = null,
    val honestEventsReceived: Int = 0,
    val skippedGroupSummaries: Int = 0,
    val lastError: String? = null,
)

class ListenerDiagnostics(
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow(ListenerDiagnosticsState())
    val state: StateFlow<ListenerDiagnosticsState> = _state.asStateFlow()

    @Volatile
    private var lastRebindAttemptMillis: Long = 0L

    fun onConnected() {
        val now = clockMillis()
        _state.update {
            it.copy(
                isConnected = true,
                lastConnectedAtMillis = now,
                lastError = null,
            )
        }
    }

    fun onDisconnected() {
        _state.update { it.copy(isConnected = false) }
    }

    fun onHonestEventReceived() {
        val now = clockMillis()
        _state.update {
            it.copy(
                lastEventAtMillis = now,
                honestEventsReceived = it.honestEventsReceived + 1,
            )
        }
    }

    fun onSkippedGroupSummary() {
        _state.update {
            it.copy(skippedGroupSummaries = it.skippedGroupSummaries + 1)
        }
    }

    fun onError(error: Throwable) {
        val detail = error.message?.takeIf { it.isNotBlank() } ?: "unknown error"
        val summary = "${error.javaClass.simpleName}: ${detail.take(120)}"
        _state.update { it.copy(lastError = summary) }
    }

    @Synchronized
    fun shouldAttemptAutoRebind(minIntervalMillis: Long = AUTO_REBIND_COOLDOWN_MILLIS): Boolean {
        val now = clockMillis()
        if (lastRebindAttemptMillis > 0L && now - lastRebindAttemptMillis < minIntervalMillis) {
            return false
        }
        lastRebindAttemptMillis = now
        return true
    }

    companion object {
        const val AUTO_REBIND_COOLDOWN_MILLIS = 10_000L
    }
}
