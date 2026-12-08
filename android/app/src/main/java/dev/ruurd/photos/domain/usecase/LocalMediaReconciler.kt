package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.data.datasource.local.LocalMediaMapper
import dev.ruurd.photos.domain.model.DeviceFolderRules
import dev.ruurd.photos.domain.model.LocalMediaFile
import dev.ruurd.photos.domain.model.PassOneDeduplication
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.PendingAlbumStore
import java.time.ZoneId

/**
 * Applies `MediaStore` discoveries and deletions to Room: registers newly seen buckets with
 * default folder rules, batches local row upserts, links unmatched files to existing `CLOUD_ONLY`
 * rows via Pass 1 deduplication, and promotes siblings or reverts to `CLOUD_ONLY` on removal.
 */
internal class LocalMediaReconciler(
    private val mediaRepository: MediaRepository,
    private val deviceFolderRepository: DeviceFolderRepository,
    private val pendingAlbumStore: PendingAlbumStore? = null,
) {
    suspend fun applyFiles(
        files: List<LocalMediaFile>,
        knownByUri: Map<String, MediaEntity>,
        zone: ZoneId,
        removed: Int,
        backUpAllNewFolders: Boolean = false,
    ): ScanResult {
        if (files.isEmpty()) {
            return ScanResult(scanned = 0, deduplicated = 0, removed = removed)
        }

        val folders = mutableMapOf<String, DeviceFolderEntity>()
        val newFolders = mutableListOf<DeviceFolderEntity>()

        // Process camera folders first so Pass 1 links e.g. DCIM/Camera copies to CLOUD_ONLY
        // rows ahead of Download duplicates.
        val filesWithFolders = files
            .map { file -> file to folderFor(file, folders, newFolders, backUpAllNewFolders) }
            .sortedBy { (_, folder) -> !DeviceFolderRules.isCameraFolder(folder.relativePath) }

        val toUpsert = mutableListOf<MediaEntity>()
        val matchedCloudRowIds = HashSet<String>()
        var deduplicated = 0

        for ((file, _) in filesWithFolders) {
            val existing = knownByUri[file.contentUri]
            if (collectUpsertForFile(
                    file = file,
                    existing = existing,
                    zone = zone,
                    matchedCloudRowIds = matchedCloudRowIds,
                    toUpsert = toUpsert,
                )
            ) {
                deduplicated++
            }
        }

        if (newFolders.isNotEmpty()) {
            deviceFolderRepository.upsertAll(newFolders)
        }
        if (toUpsert.isNotEmpty()) {
            mediaRepository.upsertAll(toUpsert)
        }

        return ScanResult(
            scanned = files.size,
            deduplicated = deduplicated,
            removed = removed,
        )
    }

    suspend fun removeLocalFile(row: MediaEntity) {
        val siblings = row.cloudId?.let { mediaRepository.getAllByCloudId(it) }.orEmpty()
        val otherCopy = siblings.firstOrNull { it.id != row.id }

        when {
            row.cloudId == null -> mediaRepository.deleteById(row.id)

            otherCopy != null -> {
                pendingAlbumStore?.reassignMediaId(oldMediaId = row.id, newMediaId = otherCopy.id)
                mediaRepository.deleteById(row.id)
            }

            else -> mediaRepository.upsert(
                row.copy(
                    localContentUri = null,
                    bucketId = null,
                    bucketName = null,
                    relativePath = null,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
            )
        }
    }

    private suspend fun folderFor(
        file: LocalMediaFile,
        cache: MutableMap<String, DeviceFolderEntity>,
        newFolders: MutableList<DeviceFolderEntity>,
        backUpAllNewFolders: Boolean,
    ): DeviceFolderEntity {
        cache[file.bucketId]?.let { return it }

        val folder = deviceFolderRepository.getFolder(file.bucketId) ?: run {
            val defaults = DeviceFolderRules.defaultBackupEnabled(
                relativePath = file.relativePath,
                backUpAllFolders = backUpAllNewFolders,
            )
            val displayName = file.bucketName?.takeIf { it.isNotBlank() }
                ?: file.relativePath?.trimEnd('/')?.takeIf { it.isNotEmpty() }
                ?: file.bucketId

            DeviceFolderEntity(
                bucketId = file.bucketId,
                displayName = displayName,
                relativePath = file.relativePath ?: "",
                backupEnabled = defaults,
            ).also { newFolders.add(it) }
        }

        cache[file.bucketId] = folder
        return folder
    }

    /** @return true when the local file was linked to an existing cloud-only row. */
    private suspend fun collectUpsertForFile(
        file: LocalMediaFile,
        existing: MediaEntity?,
        zone: ZoneId,
        matchedCloudRowIds: MutableSet<String>,
        toUpsert: MutableList<MediaEntity>,
    ): Boolean {
        val local = LocalMediaMapper.toEntity(file, zone)
        if (existing == null) {
            return linkToCloudOrQueueInsert(local, matchedCloudRowIds, toUpsert)
        }

        // A cloud-linked row keeps the server's authoritative media metadata;
        // the local scan only refreshes folder details.
        val linked = existing.cloudId != null
        val updated = existing.copy(
            bucketId = local.bucketId,
            bucketName = local.bucketName,
            relativePath = local.relativePath,
            sizeBytes = if (linked) existing.sizeBytes else local.sizeBytes,
            ratio = if (linked) existing.ratio else local.ratio,
            sortTimestamp = if (linked) existing.sortTimestamp else local.sortTimestamp,
            timezoneOffsetMinutes = if (linked) existing.timezoneOffsetMinutes else local.timezoneOffsetMinutes,
            yearMonth = if (linked) existing.yearMonth else local.yearMonth,
            durationMs = if (linked) existing.durationMs else local.durationMs,
        )
        if (updated != existing) {
            // A changed file needs a fresh digest; Pass 1 matches and the server hash must not be
            // reused against different bytes.
            val metadataChanged = updated.sizeBytes != existing.sizeBytes ||
                updated.sortTimestamp != existing.sortTimestamp ||
                updated.ratio != existing.ratio
            toUpsert.add(if (!linked && metadataChanged) updated.copy(blake3Hash = null) else updated)
        }
        return false
    }

    /**
     * Pass 1: same byte size, same aspect ratio, and a timestamp that differs only by a timezone
     * offset means it is the same media. Zero hashing, zero disk reads.
     */
    private suspend fun linkToCloudOrQueueInsert(
        local: MediaEntity,
        matchedCloudRowIds: MutableSet<String>,
        toUpsert: MutableList<MediaEntity>,
    ): Boolean {
        val candidates = mediaRepository.findBySizesAndStatus(
            listOf(local.sizeBytes),
            SyncStatus.CLOUD_ONLY,
        )
        val match = PassOneDeduplication.findMatch(
            candidates = candidates,
            excludeIds = matchedCloudRowIds,
            ratio = local.ratio,
            sortTimestamp = local.sortTimestamp,
        )

        if (match == null) {
            toUpsert.add(local)
            return false
        }

        matchedCloudRowIds.add(match.id)
        toUpsert.add(PassOneDeduplication.mergeSynced(local = local, cloud = match, id = match.id))
        return true
    }
}
