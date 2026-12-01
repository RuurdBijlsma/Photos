package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import kotlinx.coroutines.flow.Flow

/**
 * Upload queue access behind an interface so use cases and ViewModels stay pure JVM testable.
 */
interface UploadQueueStore {
    fun observeAll(): Flow<List<UploadQueueEntity>>

    /** Ids whose bytes may already exist server-side, so viewer edits must wait. */
    fun observeActiveTransferMediaIds(): Flow<Set<String>>

    fun observeQueuedOrActiveMediaIds(): Flow<Set<String>>

    suspend fun getNextQueued(): UploadQueueEntity?

    suspend fun getByStatus(status: UploadStatus): List<UploadQueueEntity>

    suspend fun getByMediaId(mediaId: String): UploadQueueEntity?

    suspend fun getAllMediaIds(): Set<String>

    suspend fun upsert(entry: UploadQueueEntity)

    suspend fun upsertAll(entries: List<UploadQueueEntity>)

    suspend fun updateProgress(
        mediaId: String,
        bytesUploaded: Long,
        status: UploadStatus,
        tusUploadUrl: String?,
        lastError: String?,
        updatedAtMs: Long,
    )

    suspend fun deleteByMediaIds(mediaIds: Collection<String>)

    /** Counts a sync pass that ran `check-hashes` without finding the uploaded item. */
    suspend fun updateSyncPasses(mediaId: String, passes: Int)

    suspend fun updateStatus(
        mediaId: String,
        status: UploadStatus,
        lastError: String?,
        updatedAtMs: Long,
    )

    suspend fun deleteQueuedAutoByBucket(bucketId: String)

    suspend fun pruneOrphaned()

    suspend fun clearAll()
}
