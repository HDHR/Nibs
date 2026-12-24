package com.hdhr.nibs.data.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeApiClientTest {

    @Test
    fun `classifyResponseCode separates success, rejected, permanent, and retryable codes`() {
        assertEquals(SendResult.Success, HttpBridgeApiClient.classifyResponseCode(200))
        assertEquals(SendResult.Success, HttpBridgeApiClient.classifyResponseCode(204))

        assertTrue(HttpBridgeApiClient.classifyResponseCode(400) is SendResult.RejectedError)
        assertTrue(HttpBridgeApiClient.classifyResponseCode(413) is SendResult.RejectedError)
        assertTrue(HttpBridgeApiClient.classifyResponseCode(422) is SendResult.RejectedError)

        assertTrue(HttpBridgeApiClient.classifyResponseCode(301) is SendResult.PermanentError)
        assertTrue(HttpBridgeApiClient.classifyResponseCode(302) is SendResult.PermanentError)
        assertTrue(HttpBridgeApiClient.classifyResponseCode(401) is SendResult.PermanentError)
        assertTrue(HttpBridgeApiClient.classifyResponseCode(403) is SendResult.PermanentError)
        assertTrue(HttpBridgeApiClient.classifyResponseCode(404) is SendResult.PermanentError)
        assertTrue(HttpBridgeApiClient.classifyResponseCode(405) is SendResult.PermanentError)

        assertTrue(HttpBridgeApiClient.classifyResponseCode(408) is SendResult.RetryableError)
        assertTrue(HttpBridgeApiClient.classifyResponseCode(429) is SendResult.RetryableError)
        assertTrue(HttpBridgeApiClient.classifyResponseCode(500) is SendResult.RetryableError)
        assertTrue(HttpBridgeApiClient.classifyResponseCode(503) is SendResult.RetryableError)
    }

    @Test
    fun `sanitizeMerchant trims and caps at 200 Unicode code points`() {
        val longMerchant = "  " + "😀".repeat(210) + "  "
        val sanitized = HttpBridgeApiClient.sanitizeMerchant(longMerchant)
        assertEquals(200, sanitized.codePointCount(0, sanitized.length))
    }
}
