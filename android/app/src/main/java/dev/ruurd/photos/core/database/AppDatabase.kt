package dev.ruurd.photos.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.ruurd.photos.core.database.dao.DeviceFolderDao
import dev.ruurd.photos.core.database.dao.MediaDao
import dev.ruurd.photos.core.database.dao.UploadHistoryDao
import dev.ruurd.photos.core.database.dao.UploadQueueDao
import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.UploadHistoryEntity
import dev.ruurd.photos.core.database.entity.UploadQueueEntity

@Database(
    entities = [
        MediaEntity::class,
        DeviceFolderEntity::class,
        UploadQueueEntity::class,
        UploadHistoryEntity::class,
    ],
    version = AppDatabase.VERSION,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun mediaDao(): MediaDao
    abstract fun deviceFolderDao(): DeviceFolderDao
    abstract fun uploadQueueDao(): UploadQueueDao
    abstract fun uploadHistoryDao(): UploadHistoryDao

    companion object {
        /** Bumping this drops every table, so callers caching derived state include it. */
        const val VERSION = 4

        private const val DATABASE_NAME = "photos.db"

        /**
         * Destructive fallback would wipe `media_item` and `device_folder` while
         * `SessionManager.latestSyncTimestamp` stays non-zero, leaving a silently empty timeline.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `upload_queue` (
                        `media_id` TEXT NOT NULL,
                        `local_content_uri` TEXT NOT NULL,
                        `blake3_hash` TEXT,
                        `total_bytes` INTEGER NOT NULL,
                        `bytes_uploaded` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `tus_upload_url` TEXT,
                        `is_manual` INTEGER NOT NULL,
                        `attempts` INTEGER NOT NULL,
                        `sync_passes_since_upload` INTEGER NOT NULL,
                        `last_error` TEXT,
                        `created_at_ms` INTEGER NOT NULL,
                        `updated_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`media_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_upload_queue_status_is_manual_created_at_ms`
                    ON `upload_queue` (`status`, `is_manual`, `created_at_ms`)
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `upload_queue` ADD COLUMN `file_name` TEXT")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `upload_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `media_id` TEXT NOT NULL,
                        `cloud_id` TEXT,
                        `local_content_uri` TEXT,
                        `file_name` TEXT,
                        `bucket_name` TEXT,
                        `is_video` INTEGER NOT NULL,
                        `has_thumbnails` INTEGER NOT NULL,
                        `size_bytes` INTEGER NOT NULL,
                        `is_manual` INTEGER NOT NULL,
                        `outcome` TEXT NOT NULL,
                        `completed_at_ms` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_upload_history_completed_at_ms`
                    ON `upload_history` (`completed_at_ms`)
                    """.trimIndent(),
                )
            }
        }

        fun create(context: Context): AppDatabase = Room.databaseBuilder(
            context.applicationContext,
            AppDatabase::class.java,
            DATABASE_NAME,
        )
            .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
            .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
    }
}
