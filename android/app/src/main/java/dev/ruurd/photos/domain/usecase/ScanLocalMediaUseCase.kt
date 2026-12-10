package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.database.AppDatabase
import dev.ruurd.photos.core.database.dao.LocalRowRef
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.domain.model.LocalMediaFile
import dev.ruurd.photos.domain.model.MediaAccess
import dev.ruurd.photos.domain.model.MediaAccessState
import dev.ruurd.photos.domain.model.ScanGuards
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import dev.ruurd.photos.domain.repository.LocalMediaStore
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.PendingAlbumStore
import dev.ruurd.photos.domain.repository.ScanStateStore
import dev.ruurd.photos.domain.repository.UploadQueueStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId

data class ScanResult(
    val scanned: Int = 0,
    val deduplicated: Int = 0,
    val removed: Int = 0,
)

/**
 * Reconciles `MediaStore` into Room's `media_item` table using `(AppDatabase.VERSION,
 * MediaStore.getVersion, access, zone, generation)` via [ScanWatermark] to skip unchanged scans
 * or query only rows with `GENERATION_MODIFIED > lastGeneration` plus a slim URI diff for
 * deletions when only recent captures/edits occurred.
 */
class ScanLocalMediaUseCase(
    private val localMediaStore: LocalMediaStore,
    private val mediaRepository: MediaRepository,
    deviceFolderRepository: DeviceFolderRepository,
    private val scanStateStore: ScanStateStore,
    private val dispatchers: AppDispatchers,
    private val uploadQueueStore: UploadQueueStore? = null,
    private val pendingAlbumStore: PendingAlbumStore? = null,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault,
    private val backUpAllNewFolders: suspend () -> Boolean = { false },
) {
    private val scanMutex = Mutex()
    private val reconciler = LocalMediaReconciler(
        mediaRepository = mediaRepository,
        deviceFolderRepository = deviceFolderRepository,
        pendingAlbumStore = pendingAlbumStore,
    )

    suspend operator fun invoke(access: MediaAccessState): Result<ScanResult> = withContext(dispatchers.io) {
        scanMutex.withLock {
            try {
                if (!access.hasAnyAccess) return@withLock Result.success(ScanResult())

                val zone = zoneProvider()
                val defaultBackupAll = backUpAllNewFolders()
                if (access.hasPartialAccess) {
                    // Partial selection isn't tracked by volume generation; always run full scan.
                    return@withLock Result.success(runFullScan(access, zone, defaultBackupAll))
                }

                // Read generation & version *before* querying so any concurrent MediaStore write
                // during the query bumps generation above what we persist, triggering a rescan.
                val currentGeneration = localMediaStore.generation()
                val currentVersion = localMediaStore.version()
                val previous = ScanWatermark.parse(scanStateStore.lastScanSignature())
                val currentWatermark = ScanWatermark(
                    dbVersion = AppDatabase.VERSION,
                    mediaStoreVersion = currentVersion,
                    imageAccess = access.images,
                    videoAccess = access.videos,
                    zoneId = zone.id,
                    generation = currentGeneration,
                )

                val result = when {
                    previous != null && previous.matchesContext(currentWatermark) -> {
                        when {
                            currentGeneration == previous.generation ->
                                return@withLock Result.success(ScanResult())

                            currentGeneration > previous.generation ->
                                runIncrementalScan(
                                    access = access,
                                    zone = zone,
                                    sinceGeneration = previous.generation,
                                    backUpAllNewFolders = defaultBackupAll,
                                )

                            else -> runFullScan(access, zone, defaultBackupAll)
                        }
                    }

                    else -> runFullScan(access, zone, defaultBackupAll)
                }

                scanStateStore.setLastScanSignature(currentWatermark.serialize())
                Result.success(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    private suspend fun runFullScan(
        access: MediaAccessState,
        zone: ZoneId,
        backUpAllNewFolders: Boolean,
    ): ScanResult {
        val images =
            if (access.images != MediaAccess.NONE) localMediaStore.queryImages() else emptyList()
        val videos =
            if (access.videos != MediaAccess.NONE) localMediaStore.queryVideos() else emptyList()

        return mediaRepository.withTransaction {
            val initialImageRows = mediaRepository.getLocalRows(isVideo = false)
            val initialVideoRows = mediaRepository.getLocalRows(isVideo = true)

            // Reconcile missing local files first so moved/renamed SYNCED files revert
            // to CLOUD_ONLY before Pass 1 links the replacement MediaStore URI.
            val removed =
                reconcileRemovalsFromFiles(access.isFull(images = true), images, initialImageRows) +
                    reconcileRemovalsFromFiles(access.isFull(images = false), videos, initialVideoRows)

            val currentLocalRows = if (removed > 0) {
                mediaRepository.getLocalRows(isVideo = false) +
                    mediaRepository.getLocalRows(isVideo = true)
            } else {
                initialImageRows + initialVideoRows
            }

            val knownByUri = HashMap<String, MediaEntity>(currentLocalRows.size)
            currentLocalRows.forEach { row ->
                row.localContentUri?.let { knownByUri[it] = row }
            }

            val result = reconciler.applyFiles(
                files = images + videos,
                knownByUri = knownByUri,
                zone = zone,
                removed = removed,
                backUpAllNewFolders = backUpAllNewFolders,
            )
            if (result.removed > 0 || result.deduplicated > 0) {
                uploadQueueStore?.pruneOrphaned()
                pendingAlbumStore?.pruneOrphaned()
            }
            result
        }
    }

    private suspend fun runIncrementalScan(
        access: MediaAccessState,
        zone: ZoneId,
        sinceGeneration: Long,
        backUpAllNewFolders: Boolean,
    ): ScanResult {
        val modifiedImages = if (access.images != MediaAccess.NONE) {
            localMediaStore.queryImages(modifiedAfterGeneration = sinceGeneration)
        } else {
            emptyList()
        }
        val modifiedVideos = if (access.videos != MediaAccess.NONE) {
            localMediaStore.queryVideos(modifiedAfterGeneration = sinceGeneration)
        } else {
            emptyList()
        }

        val missingIds = ArrayList<String>()
        var liveImageUris: Set<String>? = null
        var liveVideoUris: Set<String>? = null

        if (access.isFull(images = true)) {
            val imageRefs = mediaRepository.getLocalRowRefs(isVideo = false)
            if (imageRefs.isNotEmpty() || modifiedImages.isNotEmpty()) {
                val liveUris = localMediaStore.queryImageUris()
                liveImageUris = liveUris
                if (imageRefs.isNotEmpty()) {
                    collectMissingIds(imageRefs, liveUris, missingIds)
                }
            }
        }
        if (access.isFull(images = false)) {
            val videoRefs = mediaRepository.getLocalRowRefs(isVideo = true)
            if (videoRefs.isNotEmpty() || modifiedVideos.isNotEmpty()) {
                val liveUris = localMediaStore.queryVideoUris()
                liveVideoUris = liveUris
                if (videoRefs.isNotEmpty()) {
                    collectMissingIds(videoRefs, liveUris, missingIds)
                }
            }
        }

        // Filter out items that were deleted or reverted to IS_PENDING between the delta query
        // and the live URI check so they are not inserted as ghost rows.
        val filteredImages = if (liveImageUris != null && modifiedImages.isNotEmpty()) {
            modifiedImages.filter { it.contentUri in liveImageUris }
        } else {
            modifiedImages
        }
        val filteredVideos = if (liveVideoUris != null && modifiedVideos.isNotEmpty()) {
            modifiedVideos.filter { it.contentUri in liveVideoUris }
        } else {
            modifiedVideos
        }

        val modifiedFiles = filteredImages + filteredVideos
        if (modifiedFiles.isEmpty() && missingIds.isEmpty()) {
            // Generation bumped for something outside our visible scope (e.g. IS_PENDING = 1).
            return ScanResult()
        }

        return mediaRepository.withTransaction {
            var removed = 0
            if (missingIds.isNotEmpty()) {
                val missingRows = mediaRepository.getByIds(missingIds)
                for (row in missingRows) {
                    reconciler.removeLocalFile(row)
                    removed++
                }
            }

            val knownByUri = if (modifiedFiles.isNotEmpty()) {
                mediaRepository.getByLocalContentUris(modifiedFiles.map { it.contentUri })
                    .mapNotNull { row -> row.localContentUri?.let { it to row } }
                    .toMap()
            } else {
                emptyMap()
            }

            val result = reconciler.applyFiles(
                files = modifiedFiles,
                knownByUri = knownByUri,
                zone = zone,
                removed = removed,
                backUpAllNewFolders = backUpAllNewFolders,
            )
            if (result.removed > 0 || result.deduplicated > 0) {
                uploadQueueStore?.pruneOrphaned()
                pendingAlbumStore?.pruneOrphaned()
            }
            result
        }
    }

    private fun collectMissingIds(
        localRefs: List<LocalRowRef>,
        liveUris: Set<String>,
        outMissingIds: MutableList<String>,
    ) {
        if (!ScanGuards.shouldReconcileRemovals(true, liveUris.size, localRefs.size)) return
        for (ref in localRefs) {
            if (ref.localContentUri !in liveUris) {
                outMissingIds.add(ref.id)
            }
        }
    }

    private suspend fun reconcileRemovalsFromFiles(
        fullAccess: Boolean,
        scanned: List<LocalMediaFile>,
        localRows: List<MediaEntity>,
    ): Int {
        if (!ScanGuards.shouldReconcileRemovals(fullAccess, scanned.size, localRows.size)) return 0

        val scannedUris = scanned.mapTo(HashSet(scanned.size)) { it.contentUri }
        var removed = 0
        for (row in localRows) {
            if (row.localContentUri in scannedUris) continue
            reconciler.removeLocalFile(row)
            removed++
        }
        return removed
    }
}
