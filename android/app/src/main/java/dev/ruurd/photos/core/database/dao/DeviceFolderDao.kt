package dev.ruurd.photos.core.database.dao

import androidx.compose.runtime.Immutable
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import kotlinx.coroutines.flow.Flow

/** One row per discovered device folder with its counts and newest-item cover. */
@Immutable
data class DeviceFolderSummary(
    @ColumnInfo(name = "bucket_id")
    val bucketId: String,

    @ColumnInfo(name = "display_name")
    val displayName: String,

    @ColumnInfo(name = "relative_path")
    val relativePath: String,

    @ColumnInfo(name = "show_in_timeline")
    val showInTimeline: Boolean,

    @ColumnInfo(name = "backup_enabled")
    val backupEnabled: Boolean,

    @ColumnInfo(name = "item_count")
    val itemCount: Int,

    @ColumnInfo(name = "backed_up_count")
    val backedUpCount: Int,

    @ColumnInfo(name = "cover_local_content_uri")
    val coverLocalContentUri: String?,

    @ColumnInfo(name = "cover_cloud_id")
    val coverCloudId: String?,

    @ColumnInfo(name = "cover_is_video")
    val coverIsVideo: Boolean? = null,

    @ColumnInfo(name = "cover_has_thumbnails")
    val coverHasThumbnails: Boolean? = null,
)

/** Up to four newest items per device folder for 2×2 folder preview collages. */
@Immutable
data class FolderCoverItem(
    @ColumnInfo(name = "bucket_id")
    val bucketId: String,

    @ColumnInfo(name = "local_content_uri")
    val localContentUri: String?,

    @ColumnInfo(name = "cloud_id")
    val cloudId: String?,

    @ColumnInfo(name = "is_video")
    val isVideo: Boolean,

    @ColumnInfo(name = "has_thumbnails")
    val hasThumbnails: Boolean,
)

@Dao
interface DeviceFolderDao {

    @Query("SELECT * FROM device_folder ORDER BY display_name ASC")
    fun observeAllFolders(): Flow<List<DeviceFolderEntity>>

    /**
     * Driven from `device_folder`, so `CLOUD_ONLY` rows with `bucket_id IS NULL` never invent a
     * phantom folder.
     */
    @Query(
        """
        SELECT f.bucket_id,
               f.display_name,
               f.relative_path,
               f.show_in_timeline,
               f.backup_enabled,
               (SELECT COUNT(*) FROM media_item m WHERE m.bucket_id = f.bucket_id) AS item_count,
               (SELECT COUNT(*) FROM media_item m WHERE m.bucket_id = f.bucket_id AND m.sync_status = 'SYNCED') AS backed_up_count,
               (SELECT m.local_content_uri FROM media_item m WHERE m.bucket_id = f.bucket_id ORDER BY m.sort_timestamp DESC, m.id DESC LIMIT 1) AS cover_local_content_uri,
               (SELECT m.cloud_id FROM media_item m WHERE m.bucket_id = f.bucket_id ORDER BY m.sort_timestamp DESC, m.id DESC LIMIT 1) AS cover_cloud_id,
               (SELECT m.is_video FROM media_item m WHERE m.bucket_id = f.bucket_id ORDER BY m.sort_timestamp DESC, m.id DESC LIMIT 1) AS cover_is_video,
               (SELECT m.has_thumbnails FROM media_item m WHERE m.bucket_id = f.bucket_id ORDER BY m.sort_timestamp DESC, m.id DESC LIMIT 1) AS cover_has_thumbnails
        FROM device_folder f
        ORDER BY f.display_name ASC
        """,
    )
    fun observeFolderSummaries(): Flow<List<DeviceFolderSummary>>

    @Query(
        """
        SELECT bucket_id, local_content_uri, cloud_id, is_video, has_thumbnails
        FROM (
            SELECT bucket_id,
                   local_content_uri,
                   cloud_id,
                   is_video,
                   has_thumbnails,
                   ROW_NUMBER() OVER (
                       PARTITION BY bucket_id
                       ORDER BY sort_timestamp DESC, id DESC
                   ) AS rn
            FROM media_item
            WHERE bucket_id IS NOT NULL
        )
        WHERE rn <= 4
        ORDER BY bucket_id ASC, rn ASC
        """,
    )
    fun observeFolderCoverItems(): Flow<List<FolderCoverItem>>

    @Query("SELECT * FROM device_folder WHERE bucket_id = :bucketId LIMIT 1")
    suspend fun getFolder(bucketId: String): DeviceFolderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(folder: DeviceFolderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(folders: List<DeviceFolderEntity>)

    @Query("UPDATE device_folder SET show_in_timeline = :show WHERE bucket_id = :bucketId")
    suspend fun updateShowInTimeline(bucketId: String, show: Boolean)

    @Query("UPDATE device_folder SET backup_enabled = :enabled WHERE bucket_id = :bucketId")
    suspend fun updateBackupEnabled(bucketId: String, enabled: Boolean)

    @Query("DELETE FROM device_folder WHERE bucket_id = :bucketId")
    suspend fun delete(bucketId: String)
}
