package dev.ruurd.photos.testing

import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.domain.repository.UploadQueueStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** In-memory upload queue mirroring the DAO semantics the sync and cleanup paths rely on. */
class FakeUploadQueueStore : UploadQueueStore {
    val rows = mutableMapOf<String, UploadQueueEntity>()

    /** Mirrors `pruneOrphaned`: true when the row has no `LOCAL_ONLY` media item left. */
    var isOrphaned: (String) -> Boolean = { false }

    fun put(entry: UploadQueueEntity) {
        rows[entry.mediaId] = entry
    }

    override fun observeAll(): Flow<List<UploadQueueEntity>> = MutableStateFlow(rows.values.toList())

    override fun observeActiveTransferMediaIds(): Flow<Set<String>> = MutableStateFlow(
        rows.values.filter { it.status.isActiveTransfer }.map { it.mediaId }.toSet(),
    )

    override fun observeQueuedOrActiveMediaIds(): Flow<Set<String>> = MutableStateFlow(
        rows.values
            .filter { it.status != UploadStatus.FAILED }
            .map { it.mediaId }
            .toSet(),
    )

    override suspend fun getNextQueued(): UploadQueueEntity? = rows.values
        .filter { it.status == UploadStatus.QUEUED }
        .minWithOrNull(compareByDescending<UploadQueueEntity> { it.isManual }.thenBy { it.createdAtMs })

    override suspend fun getByStatus(status: UploadStatus): List<UploadQueueEntity> = rows.values
        .filter { it.status == status }

    override suspend fun getByMediaId(mediaId: String): UploadQueueEntity? = rows[mediaId]

    override suspend fun getAllMediaIds(): Set<String> = rows.keys.toSet()

    override suspend fun upsert(entry: UploadQueueEntity) {
        rows[entry.mediaId] = entry
    }

    override suspend fun upsertAll(entries: List<UploadQueueEntity>) {
        entries.forEach { rows[it.mediaId] = it }
    }

    override suspend fun updateProgress(
        mediaId: String,
        bytesUploaded: Long,
        status: UploadStatus,
        tusUploadUrl: String?,
        lastError: String?,
        updatedAtMs: Long,
    ) {
        rows[mediaId]?.let {
            rows[mediaId] = it.copy(
                bytesUploaded = bytesUploaded,
                status = status,
                tusUploadUrl = tusUploadUrl,
                lastError = lastError,
                updatedAtMs = updatedAtMs,
            )
        }
    }

    override suspend fun deleteByMediaIds(mediaIds: Collection<String>) {
        mediaIds.forEach { rows.remove(it) }
    }

    override suspend fun updateSyncPasses(mediaId: String, passes: Int) {
        rows[mediaId]?.let { rows[mediaId] = it.copy(syncPassesSinceUpload = passes) }
    }

    override suspend fun updateStatus(
        mediaId: String,
        status: UploadStatus,
        lastError: String?,
        updatedAtMs: Long,
    ) {
        rows[mediaId]?.let {
            rows[mediaId] = it.copy(status = status, lastError = lastError, updatedAtMs = updatedAtMs)
        }
    }

    override suspend fun deleteQueuedAutoByBucket(bucketId: String) = Unit

    override suspend fun pruneOrphaned() {
        rows.values.filter { isOrphaned(it.mediaId) }.map { it.mediaId }.forEach { rows.remove(it) }
    }

    override suspend fun clearAll() {
        rows.clear()
    }
}
