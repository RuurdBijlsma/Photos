package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.MemoryCacheKeyRegistry
import dev.ruurd.photos.core.image.ShareFileStore
import dev.ruurd.photos.domain.repository.DeviceMediaDeleter
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.UploadQueueStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async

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
    private val isOnline: () -> Boolean,
    private val appScope: CoroutineScope,
) {
    data class Outcome(
        val deletedCloudIds: List<String> = emptyList(),
        val removedMediaIds: List<String> = emptyList(),
        /** `SYNCED` rows reverted to `LOCAL_ONLY` by a server delete, as `mediaId -> cloudId`. */
        val revertedLinks: Map<String, String> = emptyMap(),
        /** Items left alone because they are mid-transfer or being edited. */
        val skippedMediaIds: List<String> = emptyList(),
        /** The OS delete prompt was denied part-way; confirmed chunks are already committed. */
        val cancelled: Boolean = false,
    )

    /**
     * Runs in [appScope] so dismissing the sheet or closing the viewer mid-prompt still finishes
     * the Room/cache transitions, and holds the mutation lock for the whole flow so `UploadWorker`
     * never starts hashing or uploading a file this delete is about to remove.
     */
    suspend fun delete(mediaIds: List<String>, mode: DeleteMode): Result<Outcome> = appScope.async {
        try {
            Result.success(perform(mediaIds.distinct(), mode))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }.await()

    private suspend fun perform(mediaIds: List<String>, mode: DeleteMode): Outcome {
        if (mediaIds.isEmpty()) return Outcome()
        val (skipped, selected) = mediaRepository.getByIds(mediaIds).partition { isBusy(it.id) }
        if (selected.isEmpty()) return Outcome(skippedMediaIds = skipped.map { it.id })

        val skippedIds = skipped.map { it.id }
        val cloudIds = selected.mapNotNull { it.cloudId }.distinct()
        val needsServer = mode != DeleteMode.DEVICE_ONLY && cloudIds.isNotEmpty()
        // Deleting the phone's copy first would strand the item when the server call then fails.
        if (needsServer && !isOnline()) throw DeleteOfflineException()

        val selectedIds = selected.mapTo(HashSet()) { it.id }
        selected.forEach { mediaRefreshCoordinator.startMutation(it.id) }
        try {
            val acc = Accumulator().apply { affectedMediaIds += selectedIds }
            if (mode == DeleteMode.SERVER_ONLY) {
                if (cloudIds.isNotEmpty()) deleteFromServer(cloudIds, acc)
            } else {
                deleteFromDevice(selected, selectedIds, acc)
                if (mode == DeleteMode.EVERYWHERE && needsServer && !acc.cancelled) {
                    deleteFromServer(cloudIds, acc)
                }
            }
            cleanup(acc)
            return Outcome(
                deletedCloudIds = acc.deletedCloudIds.toList(),
                removedMediaIds = acc.removedMediaIds.toList(),
                revertedLinks = acc.revertedLinks.toMap(),
                skippedMediaIds = skippedIds,
                cancelled = acc.cancelled,
            )
        } finally {
            mediaRefreshCoordinator.finishMutation(*selected.map { it.id }.toTypedArray())
        }
    }

    /**
     * Commits per approved chunk, so a denial half-way through a large multi-select leaves Room
     * matching what is actually gone from the phone instead of keeping dead `content://` URIs.
     */
    private suspend fun deleteFromDevice(
        selected: List<MediaEntity>,
        batchIds: Set<String>,
        acc: Accumulator,
    ) {
        val localRows = selected.mapNotNull { row -> row.localContentUri?.let { it to row } }
        if (localRows.isEmpty()) return
        val rowByUri = localRows.associate { (uri, row) -> uri to row }
        // One row per cloudId survives as CLOUD_ONLY; picking it up front keeps a batch that spans
        // two chunks from leaving two cloud-only duplicates behind.
        val representatives = cloudOnlyRepresentatives(selected, batchIds)

        val confirmed = deviceMediaDeleter.requestDelete(localRows.map { it.first }) { chunkUris ->
            val chunkRows = chunkUris.mapNotNull(rowByUri::get)
            if (chunkRows.isEmpty()) return@requestDelete
            val removed = mediaRepository.withTransaction {
                applyDeviceDeletion(chunkRows, representatives)
            }
            for (row in removed) {
                acc.removedMediaIds += row.id
                acc.affectedMediaIds += row.id
                memoryCacheKeyRegistry.remove(row.id)
                shareCache.evict(row.id)
                row.cloudId?.let { shareCache.evict(it) }
            }
        }
        acc.cancelled = confirmed.size < localRows.size
    }

    /** The `SYNCED` rows that turn into `CLOUD_ONLY` instead of being deleted. */
    private suspend fun cloudOnlyRepresentatives(
        selected: List<MediaEntity>,
        batchIds: Set<String>,
    ): Set<String> {
        val representatives = HashSet<String>()
        val synced = selected.filter { it.syncStatus == SyncStatus.SYNCED && it.localContentUri != null }
        for ((cloudId, rows) in synced.groupBy { it.cloudId }) {
            if (cloudId == null) continue
            val siblings = mediaRepository.getAllByCloudId(cloudId).filter { it.id !in batchIds }
            // Another copy stays visible, or the timeline already has a cloud-only row for it.
            if (siblings.any { it.localContentUri != null }) continue
            if (siblings.any { it.id == "cloud_$cloudId" }) continue
            representatives += (rows.firstOrNull { it.id == "cloud_$cloudId" } ?: rows.minBy { it.id }).id
        }
        return representatives
    }

    /** Returns the rows that were removed outright; converted rows keep their id as `CLOUD_ONLY`. */
    private suspend fun applyDeviceDeletion(
        rows: List<MediaEntity>,
        representatives: Set<String>,
    ): List<MediaEntity> {
        val removed = mutableListOf<MediaEntity>()
        for (row in rows) {
            when (row.syncStatus) {
                SyncStatus.LOCAL_ONLY -> {
                    mediaRepository.deleteById(row.id)
                    removed += row
                }

                SyncStatus.CLOUD_ONLY -> Unit

                SyncStatus.SYNCED -> if (row.id in representatives) {
                    // Last local copy: the item stays in the timeline as a cloud-only row.
                    mediaRepository.upsert(
                        row.copy(
                            localContentUri = null,
                            bucketId = null,
                            bucketName = null,
                            relativePath = null,
                            syncStatus = SyncStatus.CLOUD_ONLY,
                        ),
                    )
                } else {
                    mediaRepository.deleteById(row.id)
                    removed += row
                }
            }
        }
        return removed
    }

    private suspend fun deleteFromServer(cloudIds: List<String>, acc: Accumulator) {
        mediaMutationRepository.softDelete(cloudIds).getOrThrow()

        val rows = mediaRepository.getAllByCloudIds(cloudIds)
        val reverted = rows.filter { it.localContentUri != null }
        val removedCloudOnly = rows.filter { it.localContentUri == null }

        mediaRepository.withTransaction {
            mediaRepository.deleteCloudOnlyByCloudIds(cloudIds)
            mediaRepository.transitionToLocalOnlyByCloudIds(cloudIds)
        }

        mediaDetailsRepository.evict(cloudIds)
        cloudIds.forEach { cloudId ->
            fullResFileCache.evict(cloudId)
            shareCache.evict(cloudId)
        }
        mediaRefreshCoordinator.onCloudItemsChanged(upserted = emptyList(), deleted = cloudIds)

        for (row in removedCloudOnly) {
            acc.removedMediaIds += row.id
            acc.affectedMediaIds += row.id
            memoryCacheKeyRegistry.remove(row.id)
            shareCache.evict(row.id)
        }
        for (row in reverted) {
            // Kept so Undo can re-link items whose timestamp drifted while they were re-added.
            row.cloudId?.let { acc.revertedLinks[row.id] = it }
        }
        acc.deletedCloudIds += cloudIds
    }

    private suspend fun cleanup(acc: Accumulator) {
        val affected = acc.affectedMediaIds.toList()
        if (affected.isNotEmpty()) {
            uploadQueueStore.deleteByMediaIds(affected)
            affected.forEach { mediaRefreshCoordinator.clearLocalOverwriteStale(it) }
        }
        uploadQueueStore.pruneOrphaned()
    }

    private suspend fun isBusy(mediaId: String): Boolean = mediaRefreshCoordinator.hasPendingOrActiveMutation(mediaId) ||
        uploadQueueStore.getByMediaId(mediaId)?.status?.isActiveTransfer == true

    private class Accumulator {
        val deletedCloudIds = LinkedHashSet<String>()
        val removedMediaIds = LinkedHashSet<String>()
        val affectedMediaIds = LinkedHashSet<String>()
        val revertedLinks = LinkedHashMap<String, String>()
        var cancelled = false
    }
}
