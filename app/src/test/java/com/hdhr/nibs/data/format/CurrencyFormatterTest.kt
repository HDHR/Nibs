package com.hdhr.nibs.data.format

import org.junit.Assert.assertEquals
import org.junit.Test

class CurrencyFormatterTest {

    @Test
    fun `formats Rupiah with dot separators independent of locale`() {
        assertEquals("Rp496.522", CurrencyFormatter.formatIdr(496_522L))
        assertEquals("Rp996.121", CurrencyFormatter.formatIdr(996_121L))
        assertEquals("Rp0", CurrencyFormatter.formatIdr(0L))
        assertEquals("Rp1.250.000.000", CurrencyFormatter.formatIdr(1_250_000_000L))
    }

    @Test
    fun `formats clipboard copy string according to CopyFormat`() {
        assertEquals("Rp996.121", CurrencyFormatter.formatForCopy(996_121L, CopyFormat.WITH_RP))
        assertEquals("996121", CurrencyFormatter.formatForCopy(996_121L, CopyFormat.DIGITS_ONLY))
    }
}
