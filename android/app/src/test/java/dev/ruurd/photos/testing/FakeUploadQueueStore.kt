package dev.ruurd.photos.testing

import dev.ruurd.photos.core.database.dao.UploadQueueItemProjection
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.domain.repository.UploadQueueStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** In-memory upload queue mirroring the DAO semantics the sync and cleanup paths rely on. */
class FakeUploadQueueStore(
    private val mediaLookup: (String) -> MediaEntity? = { null },
) : UploadQueueStore {
    val rows = mutableMapOf<String, UploadQueueEntity>()
    private val flow = MutableStateFlow<List<UploadQueueEntity>>(emptyList())

    /** Mirrors `pruneOrphaned`: true when the row has no `LOCAL_ONLY` media item left. */
    var isOrphaned: (String) -> Boolean = { false }

    fun put(entry: UploadQueueEntity) {
        rows[entry.mediaId] = entry
        emit()
    }

    override fun observeAll(): Flow<List<UploadQueueEntity>> = flow

    override fun observeQueueDetails(): Flow<List<UploadQueueItemProjection>> = flow.map { list ->
        list.sortedWith(
            compareBy<UploadQueueEntity> { statusSortOrder(it.status) }
                .thenByDescending { it.isManual }
                .thenBy { it.createdAtMs },
        ).map { entry ->
            val media = mediaLookup(entry.mediaId)
            UploadQueueItemProjection(
                mediaId = entry.mediaId,
                localContentUri = entry.localContentUri,
                fileName = entry.fileName,
                totalBytes = entry.totalBytes,
                bytesUploaded = entry.bytesUploaded,
                status = entry.status,
                isManual = entry.isManual,
                attempts = entry.attempts,
                lastError = entry.lastError,
                createdAtMs = entry.createdAtMs,
                updatedAtMs = entry.updatedAtMs,
                cloudId = media?.cloudId,
                bucketName = media?.bucketName,
                isVideo = media?.isVideo,
                hasThumbnails = media?.hasThumbnails,
            )
        }
    }

    override fun observeActiveTransferMediaIds(): Flow<Set<String>> = flow
        .map { list -> list.filter { it.status.isActiveTransfer }.mapTo(HashSet()) { it.mediaId } }
        .distinctUntilChanged()

    override fun observeQueuedOrActiveMediaIds(): Flow<Set<String>> = flow
        .map { list ->
            list.filter { it.status != UploadStatus.FAILED }
                .mapTo(HashSet()) { it.mediaId }
        }
        .distinctUntilChanged()

    override suspend fun getNextQueued(): UploadQueueEntity? = rows.values
        .filter { it.status == UploadStatus.QUEUED }
        .minWithOrNull(compareByDescending<UploadQueueEntity> { it.isManual }.thenBy { it.createdAtMs })

    override suspend fun getByStatus(status: UploadStatus): List<UploadQueueEntity> = rows.values
        .filter { it.status == status }

    override suspend fun getByMediaId(mediaId: String): UploadQueueEntity? = rows[mediaId]

    override suspend fun getAllMediaIds(): Set<String> = rows.keys.toSet()

    override suspend fun upsert(entry: UploadQueueEntity) {
        rows[entry.mediaId] = entry
        emit()
    }

    override suspend fun upsertAll(entries: List<UploadQueueEntity>) {
        entries.forEach { rows[it.mediaId] = it }
        emit()
    }

    override suspend fun deleteByMediaIds(mediaIds: Collection<String>) {
        mediaIds.forEach { rows.remove(it) }
        emit()
    }

    override suspend fun updateSyncPasses(mediaId: String, passes: Int) {
        rows[mediaId]?.let {
            rows[mediaId] = it.copy(syncPassesSinceUpload = passes)
            emit()
        }
    }

    override suspend fun updateStatus(
        mediaId: String,
        status: UploadStatus,
        lastError: String?,
        updatedAtMs: Long,
    ) {
        rows[mediaId]?.let {
            rows[mediaId] = it.copy(status = status, lastError = lastError, updatedAtMs = updatedAtMs)
            emit()
        }
    }

    override suspend fun deleteQueuedAutoByBucket(bucketId: String) = Unit

    override suspend fun pruneOrphaned() {
        rows.values.filter { isOrphaned(it.mediaId) }.map { it.mediaId }.forEach { rows.remove(it) }
        emit()
    }

    override suspend fun clearAll() {
        rows.clear()
        emit()
    }

    private fun emit() {
        flow.value = rows.values.toList()
    }

    private fun statusSortOrder(status: UploadStatus): Int = when (status) {
        UploadStatus.UPLOADING -> 0
        UploadStatus.HASHING -> 1
        UploadStatus.UPLOADED_PENDING_SYNC -> 2
        UploadStatus.FAILED -> 3
        UploadStatus.QUEUED -> 4
    }
}
