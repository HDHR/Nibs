package com.hdhr.nibs.data.format

enum class CopyFormat {
    WITH_RP,
    DIGITS_ONLY,
}

object CurrencyFormatter {
    fun formatIdr(amountIdr: Long): String {
        val negative = amountIdr < 0L
        val digits = if (amountIdr == Long.MIN_VALUE) {
            "9223372036854775808"
        } else {
            kotlin.math.abs(amountIdr).toString()
        }
        val grouped = buildString(digits.length + digits.length / 3) {
            for (i in digits.indices) {
                if (i > 0 && (digits.length - i) % 3 == 0) {
                    append('.')
                }
                append(digits[i])
            }
        }
        return if (negative) "-Rp$grouped" else "Rp$grouped"
    }

    fun formatForCopy(amountIdr: Long, format: CopyFormat): String =
        when (format) {
            CopyFormat.WITH_RP -> formatIdr(amountIdr)
            CopyFormat.DIGITS_ONLY -> amountIdr.toString()
        }
}
