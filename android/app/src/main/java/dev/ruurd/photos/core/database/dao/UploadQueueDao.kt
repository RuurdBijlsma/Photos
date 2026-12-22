package dev.ruurd.photos.core.database.dao

import androidx.compose.runtime.Immutable
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import kotlinx.coroutines.flow.Flow

@Immutable
data class UploadQueueItemProjection(
    @ColumnInfo(name = "media_id")
    val mediaId: String,

    @ColumnInfo(name = "local_content_uri")
    val localContentUri: String,

    @ColumnInfo(name = "file_name")
    val fileName: String?,

    @ColumnInfo(name = "total_bytes")
    val totalBytes: Long,

    @ColumnInfo(name = "bytes_uploaded")
    val bytesUploaded: Long,

    @ColumnInfo(name = "status")
    val status: UploadStatus,

    @ColumnInfo(name = "is_manual")
    val isManual: Boolean,

    @ColumnInfo(name = "attempts")
    val attempts: Int,

    @ColumnInfo(name = "last_error")
    val lastError: String?,

    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,

    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long,

    @ColumnInfo(name = "cloud_id")
    val cloudId: String?,

    @ColumnInfo(name = "bucket_name")
    val bucketName: String?,

    @ColumnInfo(name = "is_video")
    val isVideo: Boolean?,

    @ColumnInfo(name = "has_thumbnails")
    val hasThumbnails: Boolean?,
)

@Dao
interface UploadQueueDao {

    @Query("SELECT * FROM upload_queue ORDER BY created_at_ms ASC")
    fun observeAll(): Flow<List<UploadQueueEntity>>

    /**
     * One active section (everything but QUEUED) in arrival order: per-status buckets made
     * items cross each other while uploading and the UI animates those moves. FAILED rows
     * are rendered in their own section by the ViewModel, so their bucket value doesn't
     * matter. Keep this in sync with FakeUploadQueueStore.
     */
    @Query(
        """
        SELECT q.media_id,
               q.local_content_uri,
               q.file_name,
               q.total_bytes,
               q.bytes_uploaded,
               q.status,
               q.is_manual,
               q.attempts,
               q.last_error,
               q.created_at_ms,
               q.updated_at_ms,
               m.cloud_id,
               m.bucket_name,
               m.is_video,
               m.has_thumbnails
        FROM upload_queue q
        LEFT JOIN media_item m ON m.id = q.media_id
        ORDER BY
            CASE
                WHEN q.status = 'QUEUED' THEN 1
                ELSE 0
            END ASC,
            q.is_manual DESC,
            q.created_at_ms ASC,
            q.media_id ASC
        """,
    )
    fun observeQueueDetails(): Flow<List<UploadQueueItemProjection>>

    @Query(
        """
        SELECT media_id FROM upload_queue
        WHERE status IN ('HASHING', 'UPLOADING', 'UPLOADED_PENDING_SYNC')
        """,
    )
    fun observeActiveTransferMediaIds(): Flow<List<String>>

    @Query(
        """
        SELECT media_id FROM upload_queue
        WHERE status IN ('QUEUED', 'HASHING', 'UPLOADING', 'UPLOADED_PENDING_SYNC')
        """,
    )
    fun observeQueuedOrActiveMediaIds(): Flow<List<String>>

    /** Manual uploads first, then oldest queued. */
    @Query(
        """
        SELECT * FROM upload_queue
        WHERE status = 'QUEUED'
        ORDER BY is_manual DESC, created_at_ms ASC
        LIMIT 1
        """,
    )
    suspend fun getNextQueued(): UploadQueueEntity?

    @Query("SELECT * FROM upload_queue WHERE status = :status ORDER BY created_at_ms ASC")
    suspend fun getByStatus(status: UploadStatus): List<UploadQueueEntity>

    @Query("SELECT * FROM upload_queue WHERE media_id = :mediaId LIMIT 1")
    suspend fun getByMediaId(mediaId: String): UploadQueueEntity?

    @Query("SELECT media_id FROM upload_queue")
    suspend fun getAllMediaIds(): List<String>

    @Upsert
    suspend fun upsert(entry: UploadQueueEntity)

    @Upsert
    suspend fun upsertAll(entries: List<UploadQueueEntity>)

    @Query("DELETE FROM upload_queue WHERE media_id IN (:mediaIds)")
    suspend fun deleteByMediaIds(mediaIds: List<String>)

    @Query("UPDATE upload_queue SET sync_passes_since_upload = :passes WHERE media_id = :mediaId")
    suspend fun updateSyncPasses(mediaId: String, passes: Int)

    @Query(
        """
        UPDATE upload_queue
        SET status = :status, last_error = :lastError, updated_at_ms = :updatedAtMs
        WHERE media_id = :mediaId
        """,
    )
    suspend fun updateStatus(
        mediaId: String,
        status: UploadStatus,
        lastError: String?,
        updatedAtMs: Long,
    )

    /** Disabling backup on a folder stops the auto uploads it already queued. */
    @Query(
        """
        DELETE FROM upload_queue
        WHERE is_manual = 0 AND status = 'QUEUED'
          AND media_id IN (SELECT id FROM media_item WHERE bucket_id = :bucketId)
        """,
    )
    suspend fun deleteQueuedAutoByBucket(bucketId: String)

    /**
     * Drops rows whose `media_item` is gone, synced (Pass 1 flipped it to `SYNCED`), or reverted to
     * `CLOUD_ONLY`, so the queue never uploads bytes the server already has.
     */
    @Query(
        """
        DELETE FROM upload_queue
        WHERE NOT EXISTS (
            SELECT 1 FROM media_item m
            WHERE m.id = upload_queue.media_id AND m.sync_status = :localOnlyStatus
        )
        """,
    )
    suspend fun pruneOrphaned(localOnlyStatus: SyncStatus = SyncStatus.LOCAL_ONLY)

    @Query("DELETE FROM upload_queue")
    suspend fun clearAll()
}
