package com.hdhr.nibs.data.format

data class CopyLineItem(
    val merchant: String,
    val amountIdr: Long,
)

object ClipboardTextFormatter {
    fun formatTotal(totalIdr: Long, format: CopyFormat): String =
        CurrencyFormatter.formatForCopy(totalIdr, format)

    fun formatBreakdown(items: List<CopyLineItem>): String {
        val total = items.sumOf { it.amountIdr }
        return buildString {
            items.forEach { item ->
                append(item.merchant)
                append(" - ")
                append(CurrencyFormatter.formatIdr(item.amountIdr))
                append('\n')
            }
            append("Total: ")
            append(CurrencyFormatter.formatIdr(total))
        }
    }
}
