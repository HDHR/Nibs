package com.hdhr.nibs.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "unmatched_notifications")
data class UnmatchedNotificationEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val title: String,
    val text: String,
    val postedAtMillis: Long,
    val reason: String,
)
