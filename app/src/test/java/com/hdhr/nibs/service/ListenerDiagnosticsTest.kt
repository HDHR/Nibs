package com.hdhr.nibs.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenerDiagnosticsTest {

    @Test
    fun `tracks connection lifecycle, Honest event counts, and clears errors on reconnect`() {
        var now = 1_000L
        val diagnostics = ListenerDiagnostics(clockMillis = { now })

        assertFalse(diagnostics.state.value.isConnected)
        assertEquals(0, diagnostics.state.value.honestEventsReceived)

        diagnostics.onConnected()
        assertTrue(diagnostics.state.value.isConnected)
        assertEquals(1_000L, diagnostics.state.value.lastConnectedAtMillis)

        now = 2_000L
        diagnostics.onHonestEventReceived()
        diagnostics.onSkippedGroupSummary()
        diagnostics.onError(IllegalStateException("db locked"))
        assertEquals(1, diagnostics.state.value.honestEventsReceived)
        assertEquals(1, diagnostics.state.value.skippedGroupSummaries)
        assertEquals(2_000L, diagnostics.state.value.lastEventAtMillis)
        assertEquals("IllegalStateException: db locked", diagnostics.state.value.lastError)

        diagnostics.onDisconnected()
        assertFalse(diagnostics.state.value.isConnected)

        now = 3_000L
        diagnostics.onConnected()
        assertTrue(diagnostics.state.value.isConnected)
        assertEquals(3_000L, diagnostics.state.value.lastConnectedAtMillis)
        assertNull(diagnostics.state.value.lastError)
    }

    @Test
    fun `throttles automatic rebind attempts within cooldown window`() {
        var now = 10_000L
        val diagnostics = ListenerDiagnostics(clockMillis = { now })

        assertTrue(diagnostics.shouldAttemptAutoRebind())
        now += 5_000L
        assertFalse(diagnostics.shouldAttemptAutoRebind())
        now += 5_000L
        assertTrue(diagnostics.shouldAttemptAutoRebind())
    }
}
