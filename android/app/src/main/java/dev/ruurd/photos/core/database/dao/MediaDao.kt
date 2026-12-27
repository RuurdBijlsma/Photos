package dev.ruurd.photos.core.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import kotlinx.coroutines.flow.Flow

data class LocalRowRef(
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "local_content_uri")
    val localContentUri: String,
)

data class HashedLocalRowRef(
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "blake3_hash")
    val blake3Hash: String,
)

data class MonthCountRow(
    @ColumnInfo(name = "year_month")
    val yearMonth: Int,

    @ColumnInfo(name = "item_count")
    val count: Int,
)

@Dao
interface MediaDao {

    @Query(
        """
        SELECT m.id, m.cloud_id, m.local_content_uri, m.year_month, m.ratio, m.is_video, m.duration_ms, m.has_thumbnails, m.sync_status, m.sort_timestamp, m.timezone_offset_minutes, m.is_motion_photo, m.motion_photo_presentation_timestamp_us
        FROM media_item m
        LEFT JOIN device_folder f ON f.bucket_id = m.bucket_id
        WHERE (m.bucket_id IS NULL OR f.backup_enabled = 1 OR m.sync_status = 'SYNCED')
          AND m.year_month >= COALESCE(
            (
              SELECT MIN(year_month) FROM (
                SELECT DISTINCT m2.year_month FROM media_item m2
                LEFT JOIN device_folder f2 ON f2.bucket_id = m2.bucket_id
                WHERE (m2.bucket_id IS NULL OR f2.backup_enabled = 1 OR m2.sync_status = 'SYNCED')
                ORDER BY m2.year_month DESC
                LIMIT :limitMonths
              )
            ),
            0
          )
        ORDER BY m.year_month DESC, m.sort_timestamp DESC, m.id DESC
        """,
    )
    fun getTimelineStage1(limitMonths: Int = 2): Flow<List<TimelineMediaProjection>>

    @Query(
        """
        SELECT m.id, m.cloud_id, m.local_content_uri, m.year_month, m.ratio, m.is_video, m.duration_ms, m.has_thumbnails, m.sync_status, m.sort_timestamp, m.timezone_offset_minutes, m.is_motion_photo, m.motion_photo_presentation_timestamp_us
        FROM media_item m
        LEFT JOIN device_folder f ON f.bucket_id = m.bucket_id
        WHERE (m.bucket_id IS NULL OR f.backup_enabled = 1 OR m.sync_status = 'SYNCED')
        ORDER BY m.year_month DESC, m.sort_timestamp DESC, m.id DESC
        """,
    )
    fun getTimelineStage2(): Flow<List<TimelineMediaProjection>>

    /** Per-month item counts matching timeline visibility, for the date-range histogram. */
    @Query(
        """
        SELECT m.year_month, COUNT(*) AS item_count
        FROM media_item m
        LEFT JOIN device_folder f ON f.bucket_id = m.bucket_id
        WHERE (m.bucket_id IS NULL OR f.backup_enabled = 1 OR m.sync_status = 'SYNCED')
          AND m.year_month > 0
        GROUP BY m.year_month
        ORDER BY m.year_month ASC
        """,
    )
    fun getTimelineMonthCounts(): Flow<List<MonthCountRow>>

    /** Device-folder view: unfiltered by backup state so unbacked-up copies show up. */
    @Query(
        """
        SELECT id, cloud_id, local_content_uri, year_month, ratio, is_video, duration_ms, has_thumbnails, sync_status, sort_timestamp, timezone_offset_minutes, is_motion_photo, motion_photo_presentation_timestamp_us
        FROM media_item
        WHERE bucket_id = :bucketId
        ORDER BY year_month DESC, sort_timestamp DESC, id DESC
        """,
    )
    fun getTimelineByBucket(bucketId: String): Flow<List<TimelineMediaProjection>>

    /** `LOCAL_ONLY` rows in a folder the user asked to back up. */
    @Query(
        """
        SELECT m.* FROM media_item m
        INNER JOIN device_folder f ON f.bucket_id = m.bucket_id
        WHERE m.sync_status = 'LOCAL_ONLY'
          AND m.auto_backup_suppressed = 0
          AND f.backup_enabled = 1
        ORDER BY m.sort_timestamp ASC
        """,
    )
    suspend fun getAutoBackupCandidates(): List<MediaEntity>

    /** Backed-up rows whose phone copy can be dropped: the server already holds the bytes. */
    @Query(
        """
        SELECT * FROM media_item
        WHERE sync_status = 'SYNCED' AND local_content_uri IS NOT NULL
        ORDER BY sort_timestamp ASC
        """,
    )
    suspend fun getSyncedWithLocalUri(): List<MediaEntity>

    /** Slim projection of suppressed `LOCAL_ONLY` rows with a BLAKE3 digest, for Bin restore hash re-linking. */
    @Query(
        """
        SELECT id, blake3_hash FROM media_item
        WHERE sync_status = 'LOCAL_ONLY'
          AND auto_backup_suppressed = 1
          AND blake3_hash IS NOT NULL
        """,
    )
    suspend fun getHashedLocalOnlyRows(): List<HashedLocalRowRef>

    @Query("UPDATE media_item SET blake3_hash = :hash WHERE id = :id")
    suspend fun updateBlake3Hash(id: String, hash: String?)

    @Query("UPDATE media_item SET auto_backup_suppressed = 0 WHERE id IN (:ids)")
    suspend fun clearAutoBackupSuppressed(ids: List<String>)

    @Query("UPDATE media_item SET auto_backup_suppressed = 1 WHERE id IN (:ids)")
    suspend fun setAutoBackupSuppressed(ids: List<String>)

    @Query("SELECT * FROM media_item WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): MediaEntity?

    @Query("SELECT * FROM media_item WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<MediaEntity>

    @Query("SELECT * FROM media_item WHERE local_content_uri IN (:uris)")
    suspend fun getByLocalContentUris(uris: List<String>): List<MediaEntity>

    @Query("SELECT * FROM media_item WHERE cloud_id = :cloudId")
    suspend fun getAllByCloudId(cloudId: String): List<MediaEntity>

    @Query("SELECT * FROM media_item WHERE cloud_id IN (:cloudIds)")
    suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity>

    @Query("SELECT * FROM media_item WHERE local_content_uri IS NOT NULL AND is_video = :isVideo")
    suspend fun getLocalRows(isVideo: Boolean): List<MediaEntity>

    @Query(
        """
        SELECT id, local_content_uri FROM media_item
        WHERE local_content_uri IS NOT NULL AND is_video = :isVideo
        """,
    )
    suspend fun getLocalRowRefs(isVideo: Boolean): List<LocalRowRef>

    @Query("SELECT DISTINCT cloud_id FROM media_item WHERE cloud_id IS NOT NULL")
    suspend fun getAllCloudIds(): List<String>

    /** Batched so a sync does not query once per item. */
    @Query(
        """
        SELECT * FROM media_item
        WHERE size_bytes IN (:sizeBytes) AND sync_status = :syncStatus
        ORDER BY id ASC
        """,
    )
    suspend fun findBySizesAndStatus(
        sizeBytes: List<Long>,
        syncStatus: SyncStatus,
    ): List<MediaEntity>

    @Upsert
    suspend fun upsert(media: MediaEntity)

    @Upsert
    suspend fun upsertAll(mediaList: List<MediaEntity>)

    @Query("DELETE FROM media_item WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query(
        """
        UPDATE media_item
        SET cloud_id = NULL,
            sync_status = :localOnlyStatus,
            auto_backup_suppressed = 1
        WHERE cloud_id IN (:cloudIds) AND local_content_uri IS NOT NULL
        """,
    )
    suspend fun transitionToLocalOnlyByCloudIds(
        cloudIds: List<String>,
        localOnlyStatus: SyncStatus = SyncStatus.LOCAL_ONLY,
    )

    @Query(
        """
        DELETE FROM media_item
        WHERE cloud_id IN (:cloudIds) AND local_content_uri IS NULL
        """,
    )
    suspend fun deleteCloudOnlyByCloudIds(cloudIds: List<String>)

    @Query("DELETE FROM media_item")
    suspend fun clearAll()
}
