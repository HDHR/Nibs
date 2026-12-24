package com.hdhr.nibs.data.format

import org.junit.Assert.assertEquals
import org.junit.Test

class ClipboardTextFormatterTest {

    @Test
    fun `formats total according to copy preference`() {
        assertEquals("Rp996.121", ClipboardTextFormatter.formatTotal(996_121L, CopyFormat.WITH_RP))
        assertEquals("996121", ClipboardTextFormatter.formatTotal(996_121L, CopyFormat.DIGITS_ONLY))
    }

    @Test
    fun `formats multi-item breakdown in supplied order with total line`() {
        val text = ClipboardTextFormatter.formatBreakdown(
            listOf(
                CopyLineItem("ShopeePay", 496_522L),
                CopyLineItem("DANA", 499_599L),
            ),
        )
        assertEquals(
            "ShopeePay - Rp496.522\nDANA - Rp499.599\nTotal: Rp996.121",
            text,
        )
    }

    @Test
    fun `formats single-item breakdown with total line`() {
        val text = ClipboardTextFormatter.formatBreakdown(
            listOf(CopyLineItem("ShopeePay", 496_522L)),
        )
        assertEquals(
            "ShopeePay - Rp496.522\nTotal: Rp496.522",
            text,
        )
    }
}
