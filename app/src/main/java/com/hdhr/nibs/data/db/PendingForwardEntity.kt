package com.hdhr.nibs.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "pending_forwards",
    indices = [
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["transactionId"]),
    ],
)
data class PendingForwardEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val transactionId: Long,
    val idempotencyKey: String,
    val merchant: String,
    val amountIdr: Long,
    val postedAtMillis: Long,
    val localDate: String,
    val attempts: Int = 0,
    val lastError: String? = null,
    val createdAtMillis: Long,
)
