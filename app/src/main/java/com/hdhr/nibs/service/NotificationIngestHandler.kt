package com.hdhr.nibs.service

import com.hdhr.nibs.data.parser.HonestNotificationParser
import com.hdhr.nibs.data.parser.ParseResult
import com.hdhr.nibs.data.repo.TransactionRepository

data class RawNotificationSnapshot(
    val packageName: String,
    val key: String,
    val postTimeMillis: Long,
    val isGroupSummary: Boolean,
    val title: String?,
    val text: String?,
    val bigText: String?,
)

class NotificationIngestHandler(
    private val repository: TransactionRepository,
) {
    suspend fun handle(snapshot: RawNotificationSnapshot) {
        if (snapshot.packageName != HONEST_PACKAGE || snapshot.isGroupSummary) {
            return
        }

        val title = snapshot.title.orEmpty()
        val body = snapshot.text?.takeIf { it.isNotBlank() }
            ?: snapshot.bigText.orEmpty()

        when (val parsed = HonestNotificationParser.parse(title, body)) {
            is ParseResult.Matched -> {
                repository.saveCapturedNotification(
                    merchant = parsed.merchant,
                    amountIdr = parsed.amountIdr,
                    postTimeMillis = snapshot.postTimeMillis,
                    sourceKey = snapshot.key,
                    rawText = body,
                )
            }
            is ParseResult.Unmatched -> {
                repository.logUnmatchedNotification(
                    title = title,
                    text = body,
                    postTimeMillis = snapshot.postTimeMillis,
                    reason = parsed.reason,
                )
            }
        }
    }

    suspend fun handleBatch(snapshots: List<RawNotificationSnapshot>) {
        snapshots.forEach { snapshot ->
            handle(snapshot)
        }
    }

    companion object {
        const val HONEST_PACKAGE = "com.honestbank.android"
    }
}
