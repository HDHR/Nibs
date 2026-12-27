package com.hdhr.nibs.service

import com.hdhr.nibs.data.parser.HonestNotificationParser
import com.hdhr.nibs.data.parser.ParseResult
import com.hdhr.nibs.data.repo.TransactionRepository
import kotlinx.coroutines.CancellationException

data class RawNotificationSnapshot(
    val packageName: String,
    val key: String,
    val postTimeMillis: Long,
    val isGroupSummary: Boolean,
    val title: String?,
    val text: String?,
    val bigText: String?,
)

enum class IngestOutcome {
    IgnoredPackage,
    SkippedGroupSummary,
    MatchedSaved,
    MatchedDuplicate,
    UnmatchedLogged,
}

class NotificationIngestHandler(
    private val repository: TransactionRepository,
) {
    suspend fun handle(snapshot: RawNotificationSnapshot): IngestOutcome {
        if (snapshot.packageName != HONEST_PACKAGE) {
            return IngestOutcome.IgnoredPackage
        }
        if (snapshot.isGroupSummary) {
            return IngestOutcome.SkippedGroupSummary
        }

        val title = snapshot.title.orEmpty()
        val rawText = snapshot.text.orEmpty()
        val rawBigText = snapshot.bigText.orEmpty()
        val hasText = HonestNotificationParser.normalizeSpaces(rawText).isNotEmpty()
        val hasBigText = HonestNotificationParser.normalizeSpaces(rawBigText).isNotEmpty()

        val primaryBody = if (hasText) rawText else rawBigText
        var chosenBody = primaryBody
        var parsed = HonestNotificationParser.parse(title, primaryBody)

        // If truncated EXTRA_TEXT failed to parse and a distinct EXTRA_BIG_TEXT is present, retry on bigText.
        if (parsed is ParseResult.Unmatched && hasText && hasBigText && rawBigText != rawText) {
            parsed = HonestNotificationParser.parse(title, rawBigText)
            chosenBody = rawBigText
        }

        return when (val result = parsed) {
            is ParseResult.Matched -> {
                val saved = repository.saveCapturedNotification(
                    merchant = result.merchant,
                    amountIdr = result.amountIdr,
                    postTimeMillis = snapshot.postTimeMillis,
                    sourceKey = snapshot.key,
                    rawText = chosenBody,
                )
                if (saved) IngestOutcome.MatchedSaved else IngestOutcome.MatchedDuplicate
            }
            is ParseResult.Unmatched -> {
                repository.logUnmatchedNotification(
                    title = title,
                    text = chosenBody,
                    postTimeMillis = snapshot.postTimeMillis,
                    reason = result.reason,
                )
                IngestOutcome.UnmatchedLogged
            }
        }
    }

    suspend fun handleBatch(
        snapshots: List<RawNotificationSnapshot>,
        onOutcome: (IngestOutcome) -> Unit = {},
        onError: (Throwable) -> Unit = {},
    ) {
        snapshots.forEach { snapshot ->
            try {
                onOutcome(handle(snapshot))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                // Isolate per-item DB/runtime failures so remaining shade notifications still process
                onError(e)
            }
        }
    }

    companion object {
        const val HONEST_PACKAGE = "com.honestbank.android"
    }
}
