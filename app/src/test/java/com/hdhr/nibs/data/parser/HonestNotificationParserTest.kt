package com.hdhr.nibs.data.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HonestNotificationParserTest {

    @Test
    fun `parses ShopeePay screenshot notification`() {
        val result = HonestNotificationParser.parse(
            title = "✅ ShopeePay",
            text = "Transaksi Rp496.522 sukses.",
        )
        assertEquals(ParseResult.Matched(merchant = "ShopeePay", amountIdr = 496_522L), result)
    }

    @Test
    fun `parses DANA screenshot notification`() {
        val result = HonestNotificationParser.parse(
            title = "✅ DANA",
            text = "Transaksi Rp499.599 sukses.",
        )
        assertEquals(ParseResult.Matched(merchant = "DANA", amountIdr = 499_599L), result)
    }

    @Test
    fun `parses HoYoverse international transaction notification`() {
        val result = HonestNotificationParser.parse(
            title = "✅ HoYoverse",
            text = "Transaksi internasional Rp72.107 sukses.",
        )
        assertEquals(ParseResult.Matched(merchant = "HoYoverse", amountIdr = 72_107L), result)
    }

    @Test
    fun `normalizes variation selector, non-breaking space, and uppercase text`() {
        val result = HonestNotificationParser.parse(
            title = "✅\uFE0F  Tokopedia ",
            text = "TRANSAKSI RP\u00A01.250.000 SUKSES",
        )
        assertEquals(ParseResult.Matched(merchant = "Tokopedia", amountIdr = 1_250_000L), result)
    }

    @Test
    fun `falls back to Honest Transaction when cleaned title is empty`() {
        assertEquals(
            ParseResult.Matched(merchant = "Honest Transaction", amountIdr = 50_000L),
            HonestNotificationParser.parse("✅", "Transaksi Rp50.000 sukses."),
        )
        assertEquals(
            ParseResult.Matched(merchant = "Honest Transaction", amountIdr = 50_000L),
            HonestNotificationParser.parse("  ", "Transaksi Rp50.000 sukses."),
        )
    }

    @Test
    fun `rejects non-success and promo notifications`() {
        assertTrue(HonestNotificationParser.parse("Honest", "Pembayaran gagal untuk Rp50.000") is ParseResult.Unmatched)
        assertTrue(HonestNotificationParser.parse("Promo", "Cashback Rp25.000 menanti!") is ParseResult.Unmatched)
        assertTrue(HonestNotificationParser.parse("ShopeePay", "") is ParseResult.Unmatched)
    }

    @Test
    fun `rejects refund and cancellation wording containing success substring`() {
        assertTrue(HonestNotificationParser.parse("ShopeePay", "Pembatalan transaksi Rp50.000 sukses.") is ParseResult.Unmatched)
        assertTrue(HonestNotificationParser.parse("ShopeePay", "Refund transaksi Rp50.000 sukses.") is ParseResult.Unmatched)
        assertTrue(HonestNotificationParser.parse("HoYoverse", "Refund transaksi internasional Rp72.107 sukses.") is ParseResult.Unmatched)
        assertTrue(HonestNotificationParser.parse("ShopeePay", "Transaksi Rp50.000 sukses dibatalkan.") is ParseResult.Unmatched)
    }

    @Test
    fun `rejects comma decimals, zero, and malformed dot groupings`() {
        assertTrue(HonestNotificationParser.parse("ShopeePay", "Transaksi Rp10.000,50 sukses.") is ParseResult.Unmatched)
        assertTrue(HonestNotificationParser.parse("ShopeePay", "Transaksi Rp0 sukses.") is ParseResult.Unmatched)
        assertTrue(HonestNotificationParser.parse("ShopeePay", "Transaksi Rp.. sukses.") is ParseResult.Unmatched)
        assertTrue(HonestNotificationParser.parse("ShopeePay", "Transaksi Rp1.23 sukses.") is ParseResult.Unmatched)
    }

    @Test
    fun `supports large IDR values and rejects Long overflow`() {
        assertEquals(
            ParseResult.Matched(merchant = "ShopeePay", amountIdr = 9_999_999_999_999L),
            HonestNotificationParser.parse("ShopeePay", "Transaksi Rp9.999.999.999.999 sukses."),
        )
        assertTrue(
            HonestNotificationParser.parse(
                "ShopeePay",
                "Transaksi Rp99.999.999.999.999.999.999 sukses.",
            ) is ParseResult.Unmatched,
        )
    }
}
