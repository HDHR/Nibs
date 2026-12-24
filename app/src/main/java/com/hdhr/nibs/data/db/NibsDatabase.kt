package com.hdhr.nibs.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TransactionEntity::class,
        UnmatchedNotificationEntity::class,
        PendingForwardEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class NibsDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun unmatchedNotificationDao(): UnmatchedNotificationDao
    abstract fun pendingForwardDao(): PendingForwardDao

    companion object {
        private const val DB_NAME = "nibs.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pending_forwards` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `transactionId` INTEGER NOT NULL,
                        `idempotencyKey` TEXT NOT NULL,
                        `merchant` TEXT NOT NULL,
                        `amountIdr` INTEGER NOT NULL,
                        `postedAtMillis` INTEGER NOT NULL,
                        `localDate` TEXT NOT NULL,
                        `attempts` INTEGER NOT NULL,
                        `lastError` TEXT,
                        `createdAtMillis` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_pending_forwards_idempotencyKey` ON `pending_forwards` (`idempotencyKey`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_pending_forwards_transactionId` ON `pending_forwards` (`transactionId`)",
                )
            }
        }

        fun create(context: Context): NibsDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                NibsDatabase::class.java,
                DB_NAME,
            )
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
