package com.hdhr.nibs.data.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeUrlValidatorTest {

    @Test
    fun `accepts valid https URL and trims trailing slash`() {
        assertEquals(
            "https://nibs.example.com",
            BridgeUrlValidator.validate("https://nibs.example.com/").getOrThrow(),
        )
        assertEquals(
            "https://nibs.example.com:8443/prefix",
            BridgeUrlValidator.validate("  https://nibs.example.com:8443/prefix/// ").getOrThrow(),
        )
    }

    @Test
    fun `rejects cleartext http, blank, missing host, and embedded credentials`() {
        assertTrue(BridgeUrlValidator.validate("http://nibs.example.com").isFailure)
        assertTrue(BridgeUrlValidator.validate("").isFailure)
        assertTrue(BridgeUrlValidator.validate("   ").isFailure)
        assertTrue(BridgeUrlValidator.validate("https://").isFailure)
        assertTrue(BridgeUrlValidator.validate("https://user:pass@nibs.example.com").isFailure)
        assertTrue(BridgeUrlValidator.validate("ftp://nibs.example.com").isFailure)
    }
}
