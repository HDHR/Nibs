package com.hdhr.nibs.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "transactions",
    indices = [
        Index(value = ["localDate"]),
        Index(value = ["sourceKey", "sourcePostTime"]),
    ],
)
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val merchant: String,
    val amountIdr: Long,
    val postedAtMillis: Long,
    val localDate: String,
    val isManual: Boolean = false,
    val isDeleted: Boolean = false,
    val sourceKey: String? = null,
    val sourcePostTime: Long? = null,
    val rawText: String? = null,
)
