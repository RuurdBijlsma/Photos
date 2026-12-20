package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.MemoryCacheKeyRegistry
import dev.ruurd.photos.core.image.ShareFileStore
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.domain.repository.DeviceMediaDeleter
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.PendingAlbumStore
import dev.ruurd.photos.domain.repository.UploadQueueStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

enum class DeleteMode {
    /** Drops the phone's copies only; backed-up items stay in the timeline as cloud-only. */
    DEVICE_ONLY,

    /** Moves server items to the server's bin; `LOCAL_ONLY` items are untouched. */
    SERVER_ONLY,

    /** Server bin plus the phone's copies. */
    EVERYWHERE,
}

/** The server half of a delete could not run, so nothing was deleted. */
class DeleteOfflineException : Exception("You are offline")

/**
 * One deletion path for the viewer's Bin, multi-select and "Free up space". Deletes per
 * [DeleteMode] and keeps Room, `upload_queue` and the viewer caches consistent with whatever the
 * OS prompt and the server actually confirmed.
 */
class DeleteMediaUseCase(
    private val mediaRepository: MediaRepository,
    private val mediaMutationRepository: MediaMutationRepository,
    private val uploadQueueStore: UploadQueueStore,
    private val deviceMediaDeleter: DeviceMediaDeleter,
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val fullResFileCache: FullResFileStore,
    private val shareCache: ShareFileStore,
    private val memoryCacheKeyRegistry: MemoryCacheKeyRegistry,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val dispatchers: AppDispatchers,
    private val isOnline: () -> Boolean,
    private val appScope: CoroutineScope,
    private val pendingAlbumStore: PendingAlbumStore? = null,
    private val albumRepository: AlbumRepository? = null,
) {
    data class Outcome(
        val deletedCloudIds: List<String> = emptyList(),
        val removedMediaIds: List<String> = emptyList(),
        /** Local copies approved by MediaStore, including synced rows retained as cloud-only. */
        val deviceDeletedMediaIds: List<String> = emptyList(),
        /** `SYNCED` rows reverted to `LOCAL_ONLY` by a server delete, as `mediaId -> cloudId`. */
        val revertedLinks: Map<String, String> = emptyMap(),
        /** Items left alone because they are mid-transfer or being edited. */
        val skippedMediaIds: List<String> = emptyList(),
        /** The OS delete prompt was denied part-way; confirmed chunks are already committed. */
        val cancelled: Boolean = false,
    )

    /**
     * Runs in [appScope] on IO so dismissing the sheet or closing the viewer mid-prompt still
     * finishes the Room/cache transitions, and holds the mutation lock for the whole flow so
     * `UploadWorker` never starts hashing or uploading a file this delete is about to remove.
     */
    suspend fun delete(
        mediaIds: List<String>,
        mode: DeleteMode,
        onDeviceProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<Outcome> = appScope.async(dispatchers.io) {
        try {
            Result.success(perform(mediaIds.distinct(), mode, onDeviceProgress))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }.await()

    private suspend fun perform(
        mediaIds: List<String>,
        mode: DeleteMode,
        onDeviceProgress: (completed: Int, total: Int) -> Unit,
    ): Outcome {
        if (mediaIds.isEmpty()) return Outcome()
        val rows = mediaRepository.getByIds(mediaIds)
        if (rows.isEmpty()) return Outcome()

        val (alreadyMutating, candidates) = rows.partition {
            mediaRefreshCoordinator.hasPendingOrActiveMutation(it.id)
        }
        if (candidates.isEmpty()) {
            return Outcome(skippedMediaIds = alreadyMutating.map { it.id })
        }

        // Acquire mutation locks before reading upload_queue so UploadQueueRunner cannot begin
        // hashing or uploading any candidate between the check and the lock.
        val lockedIds = candidates.mapTo(LinkedHashSet()) { it.id }
        lockedIds.forEach(mediaRefreshCoordinator::startMutation)
        try {
            val activeTransfers = activeTransferIds()
            val (transferring, selected) = candidates.partition { it.id in activeTransfers }
            if (transferring.isNotEmpty()) {
                val transferringIds = transferring.map { it.id }
                lockedIds.removeAll(transferringIds.toSet())
                mediaRefreshCoordinator.finishMutation(*transferringIds.toTypedArray())
            }

            val skippedIds = (alreadyMutating + transferring).map { it.id }
            if (selected.isEmpty()) return Outcome(skippedMediaIds = skippedIds)

            val cloudIds = selected.mapNotNull { it.cloudId }.distinct()
            val needsServer = mode != DeleteMode.DEVICE_ONLY && cloudIds.isNotEmpty()
            // Deleting the phone's copy first would strand the item when the server call then fails.
            if (needsServer && !isOnline()) throw DeleteOfflineException()

            val acc = Accumulator()
            try {
                if (mode == DeleteMode.SERVER_ONLY) {
                    if (cloudIds.isNotEmpty()) deleteFromServer(cloudIds, acc)
                } else {
                    deleteFromDevice(selected, acc, onDeviceProgress)
                    if (mode == DeleteMode.EVERYWHERE && needsServer && !acc.cancelled) {
                        deleteFromServer(cloudIds, acc)
                    }
                }
            } finally {
                if (acc.affectedMediaIds.isNotEmpty()) {
                    withContext(NonCancellable) {
                        cleanup(acc)
                    }
                }
            }
            return Outcome(
                deletedCloudIds = acc.deletedCloudIds.toList(),
                removedMediaIds = acc.removedMediaIds.toList(),
                deviceDeletedMediaIds = acc.deviceDeletedMediaIds.toList(),
                revertedLinks = acc.revertedLinks.toMap(),
                skippedMediaIds = skippedIds,
                cancelled = acc.cancelled,
            )
        } finally {
            if (lockedIds.isNotEmpty()) {
                mediaRefreshCoordinator.finishMutation(*lockedIds.toTypedArray())
            }
        }
    }

    /**
     * Commits per approved chunk, so a denial half-way through a large multi-select leaves Room
     * matching what is actually gone from the phone instead of keeping dead `content://` URIs.
     */
    private suspend fun deleteFromDevice(
        selected: List<MediaEntity>,
        acc: Accumulator,
        onDeviceProgress: (completed: Int, total: Int) -> Unit,
    ) {
        val localRows = selected.mapNotNull { row -> row.localContentUri?.let { it to row } }
        if (localRows.isEmpty()) return
        val rowByUri = localRows.associate { (uri, row) -> uri to row }

        val confirmed = deviceMediaDeleter.requestDelete(localRows.map { it.first }) { chunkUris ->
            val chunkRows = chunkUris.mapNotNull(rowByUri::get)
            if (chunkRows.isEmpty()) return@requestDelete
            val removed = mediaRepository.withTransaction {
                applyDeviceDeletion(chunkRows)
            }
            val affectedSyncedCloudIds = LinkedHashSet<String>()
            for (row in chunkRows) {
                acc.affectedMediaIds += row.id
                acc.deviceDeletedMediaIds += row.id
                shareCache.evict(row.id)
                if (row.syncStatus == SyncStatus.SYNCED) {
                    row.cloudId?.let(affectedSyncedCloudIds::add)
                }
            }
            for (row in removed) {
                acc.removedMediaIds += row.id
                memoryCacheKeyRegistry.remove(row.id)
                row.cloudId?.let { shareCache.evict(it) }
            }
            if (affectedSyncedCloudIds.isNotEmpty()) {
                mediaRefreshCoordinator.onLocalCopiesRemoved(affectedSyncedCloudIds)
            }
            onDeviceProgress(acc.deviceDeletedMediaIds.size, localRows.size)
        }
        acc.cancelled = confirmed.size < localRows.size
    }

    /** Restores the server bin entry and reconnects local rows that were reverted by the delete. */
    suspend fun undo(outcome: Outcome): Result<Unit> = appScope.async(dispatchers.io) {
        try {
            val cloudIds = outcome.deletedCloudIds.distinct()
            if (cloudIds.isEmpty()) return@async Result.success(Unit)
            if (!isOnline()) throw DeleteOfflineException()

            mediaMutationRepository.restore(cloudIds).getOrThrow()
            val links = outcome.revertedLinks
            if (links.isNotEmpty()) {
                mediaRepository.withTransaction {
                    for ((mediaId, cloudId) in links) {
                        val localRow = mediaRepository.getById(mediaId) ?: continue
                        if (localRow.localContentUri == null) continue

                        mediaRepository.getAllByCloudId(cloudId)
                            .filter { it.id != localRow.id && it.localContentUri == null }
                            .forEach { mediaRepository.deleteById(it.id) }
                        mediaRepository.upsert(
                            localRow.copy(
                                cloudId = cloudId,
                                syncStatus = SyncStatus.SYNCED,
                                autoBackupSuppressed = false,
                            ),
                        )
                    }
                }
            }
            mediaRefreshCoordinator.invalidateCloudItems(cloudIds)
            // Re-link before the delta so even items whose timestamp drifted by more than a day
            // are already associated with their cloud id when the restored snapshot is applied.
            try {
                mediaRefreshCoordinator.syncNowAndAwait()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mediaRefreshCoordinator.syncNow()
            }
            try {
                albumRepository?.refreshCachedAlbums()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort refresh so restored items reappear in cached albums.
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }.await()

    /**
     * Resolves sibling copies against what is actually still in Room inside this transaction so a
     * denied chunk later in the batch never leaves a duplicate `CLOUD_ONLY` + `SYNCED` pair.
     */
    private suspend fun applyDeviceDeletion(chunkRows: List<MediaEntity>): List<MediaEntity> {
        // Process `"cloud_$cloudId"` last so deleting an entire duplicate group in one chunk keeps
        // the canonical cloud row id when converting the final copy to CLOUD_ONLY.
        val ordered = chunkRows.sortedBy { row ->
            row.cloudId != null && row.id == "cloud_${row.cloudId}"
        }
        val syncedCloudIds = ordered
            .mapNotNull { row -> if (row.syncStatus == SyncStatus.SYNCED) row.cloudId else null }
            .distinct()
        val rowsByCloudId = if (syncedCloudIds.isEmpty()) {
            emptyMap()
        } else {
            mediaRepository.getAllByCloudIds(syncedCloudIds)
                .groupBy { it.cloudId }
                .mapValues { (_, list) -> list.toMutableList() }
        }

        val removed = mutableListOf<MediaEntity>()
        for (row in ordered) {
            when (row.syncStatus) {
                SyncStatus.LOCAL_ONLY -> {
                    mediaRepository.deleteById(row.id)
                    removed += row
                }

                SyncStatus.CLOUD_ONLY -> Unit

                SyncStatus.SYNCED -> {
                    val cloudId = row.cloudId
                    val group = cloudId?.let(rowsByCloudId::get)
                    val survivingCopy = group?.firstOrNull { other ->
                        other.id != row.id &&
                            (other.localContentUri != null || other.syncStatus == SyncStatus.CLOUD_ONLY)
                    }
                    if (cloudId == null || survivingCopy != null) {
                        if (survivingCopy != null) {
                            pendingAlbumStore?.reassignMediaId(
                                oldMediaId = row.id,
                                newMediaId = survivingCopy.id,
                            )
                        }
                        mediaRepository.deleteById(row.id)
                        group?.removeAll { it.id == row.id }
                        removed += row
                    } else {
                        // Last local copy: the item stays in the timeline as a cloud-only row.
                        val cloudOnly = row.copy(
                            localContentUri = null,
                            bucketId = null,
                            bucketName = null,
                            relativePath = null,
                            syncStatus = SyncStatus.CLOUD_ONLY,
                        )
                        mediaRepository.upsert(cloudOnly)
                        group?.replaceAll { if (it.id == row.id) cloudOnly else it }
                    }
                }
            }
        }
        return removed
    }

    private suspend fun deleteFromServer(cloudIds: List<String>, acc: Accumulator) {
        // Commit Room and evict caches per confirmed chunk so a failure on a later chunk never
        // leaves items already binned on the server out of sync locally.
        for (chunk in cloudIds.chunked(SERVER_BATCH_SIZE)) {
            mediaMutationRepository.softDelete(chunk).getOrThrow()

            val rows = mediaRepository.getAllByCloudIds(chunk)
            val reverted = rows.filter { it.localContentUri != null }
            val removedCloudOnly = rows.filter { it.localContentUri == null }

            mediaRepository.withTransaction {
                mediaRepository.deleteCloudOnlyByCloudIds(chunk)
                mediaRepository.transitionToLocalOnlyByCloudIds(chunk)
                albumRepository?.onCloudMediaDeleted(chunk)
            }

            mediaDetailsRepository.evict(chunk)
            chunk.forEach { cloudId ->
                fullResFileCache.evict(cloudId)
                shareCache.evict(cloudId)
            }
            mediaRefreshCoordinator.onCloudItemsChanged(upserted = emptyList(), deleted = chunk)

            for (row in rows) {
                acc.affectedMediaIds += row.id
            }
            for (row in removedCloudOnly) {
                acc.removedMediaIds += row.id
                memoryCacheKeyRegistry.remove(row.id)
                shareCache.evict(row.id)
            }
            for (row in reverted) {
                // Kept so Undo can re-link items whose timestamp drifted while they were re-added.
                row.cloudId?.let { acc.revertedLinks[row.id] = it }
            }
            acc.deletedCloudIds += chunk
        }
    }

    private suspend fun cleanup(acc: Accumulator) {
        val affected = acc.affectedMediaIds.toList()
        if (affected.isNotEmpty()) {
            uploadQueueStore.deleteByMediaIds(affected)
            affected.forEach { mediaRefreshCoordinator.clearLocalOverwriteStale(it) }
        }
        uploadQueueStore.pruneOrphaned()
        pendingAlbumStore?.pruneOrphaned()
    }

    private suspend fun activeTransferIds(): Set<String> = (
        uploadQueueStore.getByStatus(UploadStatus.HASHING) +
            uploadQueueStore.getByStatus(UploadStatus.UPLOADING) +
            uploadQueueStore.getByStatus(UploadStatus.UPLOADED_PENDING_SYNC)
        ).mapTo(HashSet()) { it.mediaId }

    private class Accumulator {
        val deletedCloudIds = LinkedHashSet<String>()
        val removedMediaIds = LinkedHashSet<String>()
        val deviceDeletedMediaIds = LinkedHashSet<String>()
        val affectedMediaIds = LinkedHashSet<String>()
        val revertedLinks = LinkedHashMap<String, String>()
        var cancelled = false
    }

    private companion object {
        const val SERVER_BATCH_SIZE = 500
    }
}
