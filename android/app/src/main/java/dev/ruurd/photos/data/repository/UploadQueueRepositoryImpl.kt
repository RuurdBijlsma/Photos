package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.database.dao.UploadQueueDao
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.domain.repository.UploadQueueStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

class UploadQueueRepositoryImpl(
    private val uploadQueueDao: UploadQueueDao,
    private val dispatchers: AppDispatchers,
) : UploadQueueStore {

    override fun observeAll(): Flow<List<UploadQueueEntity>> = uploadQueueDao.observeAll().flowOn(dispatchers.io)

    override fun observeActiveTransferMediaIds(): Flow<Set<String>> = uploadQueueDao.observeActiveTransferMediaIds()
        // Per-chunk progress writes re-run the query; only a changed id set matters to the UI.
        .map { it.toSet() }
        .distinctUntilChanged()
        .flowOn(dispatchers.io)

    override fun observeQueuedOrActiveMediaIds(): Flow<Set<String>> = uploadQueueDao.observeQueuedOrActiveMediaIds()
        .map { it.toSet() }
        .distinctUntilChanged()
        .flowOn(dispatchers.io)

    override suspend fun getNextQueued(): UploadQueueEntity? = uploadQueueDao.getNextQueued()

    override suspend fun getByStatus(status: UploadStatus): List<UploadQueueEntity> = uploadQueueDao.getByStatus(status)

    override suspend fun getByMediaId(mediaId: String): UploadQueueEntity? = uploadQueueDao.getByMediaId(mediaId)

    override suspend fun getAllMediaIds(): Set<String> = uploadQueueDao.getAllMediaIds().toHashSet()

    override suspend fun upsert(entry: UploadQueueEntity) = uploadQueueDao.upsert(entry)

    override suspend fun upsertAll(entries: List<UploadQueueEntity>) {
        if (entries.isEmpty()) return
        uploadQueueDao.upsertAll(entries)
    }

    override suspend fun updateProgress(
        mediaId: String,
        bytesUploaded: Long,
        status: UploadStatus,
        tusUploadUrl: String?,
        lastError: String?,
        updatedAtMs: Long,
    ) = uploadQueueDao.updateProgress(
        mediaId = mediaId,
        bytesUploaded = bytesUploaded,
        status = status,
        tusUploadUrl = tusUploadUrl,
        lastError = lastError,
        updatedAtMs = updatedAtMs,
    )

    override suspend fun deleteByMediaIds(mediaIds: Collection<String>) {
        if (mediaIds.isEmpty()) return
        mediaIds.chunked(BATCH_SIZE).forEach { chunk -> uploadQueueDao.deleteByMediaIds(chunk) }
    }

    override suspend fun updateSyncPasses(mediaId: String, passes: Int) = uploadQueueDao.updateSyncPasses(mediaId, passes)

    override suspend fun updateStatus(
        mediaId: String,
        status: UploadStatus,
        lastError: String?,
        updatedAtMs: Long,
    ) = uploadQueueDao.updateStatus(
        mediaId = mediaId,
        status = status,
        lastError = lastError,
        updatedAtMs = updatedAtMs,
    )

    override suspend fun deleteQueuedAutoByBucket(bucketId: String) = uploadQueueDao.deleteQueuedAutoByBucket(bucketId)

    override suspend fun pruneOrphaned() = uploadQueueDao.pruneOrphaned()

    override suspend fun clearAll() = uploadQueueDao.clearAll()

    private companion object {
        const val BATCH_SIZE = 500
    }
}
