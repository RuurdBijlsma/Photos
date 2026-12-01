package dev.ruurd.photos.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface UploadQueueDao {

    @Query("SELECT * FROM upload_queue ORDER BY created_at_ms ASC")
    fun observeAll(): Flow<List<UploadQueueEntity>>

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

    @Query(
        """
        UPDATE upload_queue
        SET bytes_uploaded = :bytesUploaded,
            status = :status,
            tus_upload_url = :tusUploadUrl,
            last_error = :lastError,
            updated_at_ms = :updatedAtMs
        WHERE media_id = :mediaId
        """,
    )
    suspend fun updateProgress(
        mediaId: String,
        bytesUploaded: Long,
        status: UploadStatus,
        tusUploadUrl: String?,
        lastError: String?,
        updatedAtMs: Long,
    )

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
