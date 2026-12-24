package com.hdhr.nibs.data.parser

sealed interface ParseResult {
    data class Matched(val merchant: String, val amountIdr: Long) : ParseResult
    data class Unmatched(val reason: String) : ParseResult
}

object HonestNotificationParser {
    private const val DEFAULT_MERCHANT = "Honest Transaction"

    private val WHITESPACE_REGEX = Regex("""[\s\u00A0\u2007\u202F]+""")
    private val LEADING_NOISE_REGEX = Regex("""^[\u2705\uFE0F\u200D\u2611\u2713\u2714\s•·\-:]+""")
    private val SUCCESS_REGEX = Regex(
        pattern = """^transaksi(?:\s+internasional)?\s+rp\s*([0-9][0-9.,]*)\s+sukses\.?$""",
        option = RegexOption.IGNORE_CASE,
    )
    private val VALID_WHOLE_IDR_REGEX = Regex("""^(?:\d{1,3}(?:\.\d{3})*|\d+)$""")

    fun parse(title: String, text: String): ParseResult {
        val normalizedText = normalizeSpaces(text)
        if (normalizedText.isEmpty()) {
            return ParseResult.Unmatched("empty_text")
        }

        val match = SUCCESS_REGEX.matchEntire(normalizedText)
            ?: return ParseResult.Unmatched("not_success_transaction")

        val matchedRawToken = match.groupValues[1]
        val rawAmount = matchedRawToken.trimEnd('.', ',')
        // Reject comma decimals such as "10.000,50" or malformed dot groupings such as "1.23" or ".."
        if (',' in matchedRawToken || !VALID_WHOLE_IDR_REGEX.matches(rawAmount)) {
            return ParseResult.Unmatched("invalid_amount_format")
        }

        val digitsOnly = rawAmount.replace(".", "")
        val amountIdr = digitsOnly.toLongOrNull()
            ?: return ParseResult.Unmatched("amount_overflow")
        if (amountIdr <= 0L) {
            return ParseResult.Unmatched("non_positive_amount")
        }

        val cleanedMerchant = normalizeSpaces(title)
            .replace(LEADING_NOISE_REGEX, "")
            .trim()
            .ifEmpty { DEFAULT_MERCHANT }

        return ParseResult.Matched(
            merchant = cleanedMerchant,
            amountIdr = amountIdr,
        )
    }

    fun normalizeSpaces(value: String): String =
        value.replace(WHITESPACE_REGEX, " ").trim()
}
