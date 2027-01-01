package dev.ruurd.photos.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dev.ruurd.photos.core.database.dao.AlbumDao
import dev.ruurd.photos.core.database.dao.DailyCardDao
import dev.ruurd.photos.core.database.dao.DeviceFolderDao
import dev.ruurd.photos.core.database.dao.MediaDao
import dev.ruurd.photos.core.database.dao.PendingAlbumAdditionDao
import dev.ruurd.photos.core.database.dao.UploadHistoryDao
import dev.ruurd.photos.core.database.dao.UploadQueueDao
import dev.ruurd.photos.core.database.entity.AlbumEntity
import dev.ruurd.photos.core.database.entity.AlbumMediaItemEntity
import dev.ruurd.photos.core.database.entity.DailyCardEntity
import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.PendingAlbumAdditionEntity
import dev.ruurd.photos.core.database.entity.UploadHistoryEntity
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import kotlinx.coroutines.Dispatchers

@Database(
    entities = [
        MediaEntity::class,
        DeviceFolderEntity::class,
        UploadQueueEntity::class,
        UploadHistoryEntity::class,
        AlbumEntity::class,
        AlbumMediaItemEntity::class,
        PendingAlbumAdditionEntity::class,
        DailyCardEntity::class,
    ],
    version = AppDatabase.VERSION,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun mediaDao(): MediaDao
    abstract fun deviceFolderDao(): DeviceFolderDao
    abstract fun uploadQueueDao(): UploadQueueDao
    abstract fun uploadHistoryDao(): UploadHistoryDao
    abstract fun albumDao(): AlbumDao
    abstract fun pendingAlbumAdditionDao(): PendingAlbumAdditionDao
    abstract fun dailyCardDao(): DailyCardDao

    companion object {
        /** Bumping this drops every table, so callers caching derived state include it. */
        const val VERSION = 8

        private const val DATABASE_NAME = "photos.db"

        /**
         * Destructive fallback would wipe `media_item` and `device_folder` while
         * `SessionManager.latestSyncTimestamp` stays non-zero, leaving a silently empty timeline.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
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
                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_upload_queue_status_is_manual_created_at_ms`
                    ON `upload_queue` (`status`, `is_manual`, `created_at_ms`)
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `upload_queue` ADD COLUMN `file_name` TEXT")
                connection.execSQL(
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
                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_upload_history_completed_at_ms`
                    ON `upload_history` (`completed_at_ms`)
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `media_item_new` (
                        `id` TEXT NOT NULL,
                        `cloud_id` TEXT,
                        `local_content_uri` TEXT,
                        `bucket_id` TEXT,
                        `bucket_name` TEXT,
                        `relative_path` TEXT,
                        `auto_backup_suppressed` INTEGER NOT NULL,
                        `size_bytes` INTEGER NOT NULL,
                        `ratio` REAL NOT NULL,
                        `sort_timestamp` INTEGER NOT NULL,
                        `timezone_offset_minutes` INTEGER NOT NULL,
                        `year_month` INTEGER NOT NULL,
                        `is_video` INTEGER NOT NULL,
                        `duration_ms` INTEGER,
                        `has_thumbnails` INTEGER NOT NULL,
                        `blake3_hash` TEXT,
                        `sync_status` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    INSERT INTO `media_item_new` (
                        `id`, `cloud_id`, `local_content_uri`, `bucket_id`, `bucket_name`,
                        `relative_path`, `auto_backup_suppressed`, `size_bytes`, `ratio`,
                        `sort_timestamp`, `timezone_offset_minutes`, `year_month`, `is_video`,
                        `duration_ms`, `has_thumbnails`, `blake3_hash`, `sync_status`
                    )
                    SELECT
                        `id`, `cloud_id`, `local_content_uri`, `bucket_id`, `bucket_name`,
                        `relative_path`, `auto_backup_suppressed`, `size_bytes`, `ratio`,
                        `sort_timestamp`, `timezone_offset_minutes`, `year_month`, `is_video`,
                        `duration_ms`, `has_thumbnails`, `blake3_hash`, `sync_status`
                    FROM `media_item`
                    """.trimIndent(),
                )
                connection.execSQL("DROP TABLE `media_item`")
                connection.execSQL("ALTER TABLE `media_item_new` RENAME TO `media_item`")
                connection.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS `index_media_item_local_content_uri`
                    ON `media_item` (`local_content_uri`)
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_media_item_cloud_id`
                    ON `media_item` (`cloud_id`)
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_media_item_size_bytes`
                    ON `media_item` (`size_bytes`)
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_media_item_bucket_id`
                    ON `media_item` (`bucket_id`)
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_media_item_year_month_sort_timestamp_id`
                    ON `media_item` (`year_month` DESC, `sort_timestamp` DESC, `id` DESC)
                    """.trimIndent(),
                )

                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `device_folder_new` (
                        `bucket_id` TEXT NOT NULL,
                        `display_name` TEXT NOT NULL,
                        `relative_path` TEXT NOT NULL,
                        `backup_enabled` INTEGER NOT NULL,
                        PRIMARY KEY(`bucket_id`)
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    INSERT INTO `device_folder_new` (
                        `bucket_id`, `display_name`, `relative_path`, `backup_enabled`
                    )
                    SELECT
                        `bucket_id`, `display_name`, `relative_path`, `backup_enabled`
                    FROM `device_folder`
                    """.trimIndent(),
                )
                connection.execSQL("DROP TABLE `device_folder`")
                connection.execSQL("ALTER TABLE `device_folder_new` RENAME TO `device_folder`")
            }
        }

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `album` (
                        `id` TEXT NOT NULL,
                        `owner_id` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `description` TEXT,
                        `thumbnail_id` TEXT,
                        `is_public` INTEGER NOT NULL,
                        `sort_mode` TEXT NOT NULL,
                        `media_count` INTEGER NOT NULL,
                        `earliest_timestamp_ms` INTEGER,
                        `latest_timestamp_ms` INTEGER,
                        `created_at` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL,
                        `user_role` TEXT,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `album_media_item` (
                        `album_id` TEXT NOT NULL,
                        `cloud_id` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `ratio` REAL NOT NULL,
                        `is_video` INTEGER NOT NULL,
                        `duration_ms` INTEGER,
                        `has_thumbnails` INTEGER NOT NULL,
                        `sort_timestamp` INTEGER NOT NULL,
                        `timezone_offset_minutes` INTEGER NOT NULL,
                        PRIMARY KEY(`album_id`, `cloud_id`),
                        FOREIGN KEY(`album_id`) REFERENCES `album`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_album_media_item_album_id_position`
                    ON `album_media_item` (`album_id`, `position`)
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_album_media_item_cloud_id`
                    ON `album_media_item` (`cloud_id`)
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pending_album_addition` (
                        `media_id` TEXT NOT NULL,
                        `album_id` TEXT NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`media_id`, `album_id`),
                        FOREIGN KEY(`album_id`) REFERENCES `album`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_pending_album_addition_album_id`
                    ON `pending_album_addition` (`album_id`)
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "ALTER TABLE `media_item` ADD COLUMN `is_motion_photo` INTEGER NOT NULL DEFAULT 0",
                )
                connection.execSQL(
                    "ALTER TABLE `media_item` ADD COLUMN `motion_photo_presentation_timestamp_us` INTEGER",
                )
            }
        }

        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `daily_card` (
                        `id` INTEGER NOT NULL,
                        `cache_date` TEXT NOT NULL,
                        `server_card_date` TEXT,
                        `card_type` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `subtitle` TEXT,
                        `thumbnail_media_item_id` TEXT,
                        `payload_json` TEXT NOT NULL,
                        `sort_order` INTEGER NOT NULL,
                        `fetched_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_daily_card_cache_date`
                    ON `daily_card` (`cache_date`)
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
            .addMigrations(
                MIGRATION_2_3,
                MIGRATION_3_4,
                MIGRATION_4_5,
                MIGRATION_5_6,
                MIGRATION_6_7,
                MIGRATION_7_8,
            )
            .fallbackToDestructiveMigration(dropAllTables = true)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
    }
}
