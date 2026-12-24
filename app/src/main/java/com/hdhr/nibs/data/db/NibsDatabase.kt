package com.hdhr.nibs.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        TransactionEntity::class,
        UnmatchedNotificationEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class NibsDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun unmatchedNotificationDao(): UnmatchedNotificationDao

    companion object {
        private const val DB_NAME = "nibs.db"

        fun create(context: Context): NibsDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                NibsDatabase::class.java,
                DB_NAME,
            ).build()
    }
}
