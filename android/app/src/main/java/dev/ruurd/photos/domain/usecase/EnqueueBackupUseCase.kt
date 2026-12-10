package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.domain.repository.BackupNetworkType
import dev.ruurd.photos.domain.repository.BackupWorkConstraints
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.repository.UploadWorkPolicy
import dev.ruurd.photos.domain.repository.UploadWorkState

class EnqueueBackupUseCase(
    private val mediaRepository: MediaRepository,
    private val uploadQueueStore: UploadQueueStore,
    private val backupPreferencesSource: BackupPreferencesSource,
    private val backupWorkScheduler: BackupWorkScheduler,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {

    suspend fun enqueueAutoBackup() {
        val prefs = backupPreferencesSource.current()
        if (!prefs.isAutoBackupEnabled) return
        if (!queuePendingCandidates() && uploadQueueStore.getNextQueued() == null) return

        val policy = when (backupWorkScheduler.currentUploadWorkState()) {
            UploadWorkState.RUNNING -> UploadWorkPolicy.APPEND_OR_REPLACE
            UploadWorkState.ENQUEUED, UploadWorkState.NONE -> UploadWorkPolicy.KEEP
        }
        backupWorkScheduler.enqueueUpload(
            policy = policy,
            constraints = prefs.toBackupWorkConstraints(),
            foregroundManual = false,
            overrideAutoConstraints = false,
        )
    }

    /**
     * Queues every pending auto-backup candidate now, even with auto backup switched off or
     * Wi-Fi/charging constraints unmet. Deliberately skips `clearAutoBackupSuppressed`, so
     * "Back up now" never resurrects items the user deleted from the server.
     */
    suspend fun backUpNow() {
        if (!queuePendingCandidates() && uploadQueueStore.getNextQueued() == null) return
        enqueueImmediate(foregroundManual = true, overrideAutoConstraints = true)
    }

    /** @return whether any candidate was newly queued. */
    private suspend fun queuePendingCandidates(): Boolean {
        val candidates = mediaRepository.getAutoBackupCandidates()
        val existingIds = uploadQueueStore.getAllMediaIds()
        val now = nowMs()
        val toInsert = candidates.mapIndexedNotNull { index, media ->
            val uri = media.localContentUri ?: return@mapIndexedNotNull null
            if (media.id in existingIds) return@mapIndexedNotNull null
            UploadQueueEntity(
                mediaId = media.id,
                localContentUri = uri,
                blake3Hash = media.blake3Hash,
                totalBytes = media.sizeBytes,
                bytesUploaded = 0L,
                status = UploadStatus.QUEUED,
                tusUploadUrl = null,
                isManual = false,
                attempts = 0,
                syncPassesSinceUpload = 0,
                lastError = null,
                createdAtMs = now + index,
                updatedAtMs = now,
            )
        }
        if (toInsert.isNotEmpty()) {
            uploadQueueStore.upsertAll(toInsert)
        }
        return toInsert.isNotEmpty()
    }

    suspend fun enqueueManual(mediaIds: List<String>) {
        if (mediaIds.isEmpty()) return
        val distinctIds = mediaIds.distinct()
        mediaRepository.clearAutoBackupSuppressed(distinctIds)
        val rows = mediaRepository.getByIds(distinctIds)
        val now = nowMs()
        val toUpsert = mutableListOf<UploadQueueEntity>()

        for (media in rows) {
            val uri = media.localContentUri ?: continue
            if (media.syncStatus != SyncStatus.LOCAL_ONLY) continue
            val existing = uploadQueueStore.getByMediaId(media.id)
            if (existing?.status?.isActiveTransfer == true) continue
            toUpsert += UploadQueueEntity(
                mediaId = media.id,
                localContentUri = uri,
                blake3Hash = existing?.blake3Hash ?: media.blake3Hash,
                totalBytes = existing?.totalBytes?.takeIf { it > 0L } ?: media.sizeBytes,
                bytesUploaded = existing?.bytesUploaded ?: 0L,
                status = UploadStatus.QUEUED,
                tusUploadUrl = existing?.tusUploadUrl,
                isManual = true,
                attempts = 0,
                syncPassesSinceUpload = 0,
                lastError = null,
                createdAtMs = existing?.createdAtMs ?: now,
                updatedAtMs = now,
                fileName = existing?.fileName,
            )
        }

        if (toUpsert.isEmpty()) return
        uploadQueueStore.upsertAll(toUpsert)
        enqueueImmediate(foregroundManual = true, overrideAutoConstraints = false)
    }

    suspend fun retryFailed(foregroundManual: Boolean = true) {
        val failed = uploadQueueStore.getByStatus(UploadStatus.FAILED)
        if (failed.isEmpty()) return
        val now = nowMs()
        mediaRepository.clearAutoBackupSuppressed(failed.map { it.mediaId })
        val requeued = failed.map { entry ->
            entry.copy(
                status = UploadStatus.QUEUED,
                attempts = 0,
                syncPassesSinceUpload = 0,
                lastError = null,
                updatedAtMs = now,
            )
        }
        uploadQueueStore.upsertAll(requeued)
        enqueueImmediate(foregroundManual = foregroundManual, overrideAutoConstraints = true)
    }

    /** Retries a single failed upload immediately as an explicit user action. */
    suspend fun retryItem(mediaId: String, foregroundManual: Boolean = true) {
        val entry = uploadQueueStore.getByMediaId(mediaId) ?: return
        if (entry.status != UploadStatus.FAILED) return
        mediaRepository.clearAutoBackupSuppressed(listOf(mediaId))
        uploadQueueStore.upsert(
            entry.copy(
                status = UploadStatus.QUEUED,
                isManual = true,
                attempts = 0,
                syncPassesSinceUpload = 0,
                lastError = null,
                updatedAtMs = nowMs(),
            ),
        )
        enqueueImmediate(foregroundManual = foregroundManual, overrideAutoConstraints = true)
    }

    /** Removes a queued or failed upload; suppresses auto-backup if it was automatic. */
    suspend fun dismissQueueItem(mediaId: String) {
        val entry = uploadQueueStore.getByMediaId(mediaId) ?: return
        if (entry.status.isActiveTransfer) return
        uploadQueueStore.deleteByMediaIds(listOf(mediaId))
        if (!entry.isManual) {
            mediaRepository.suppressAutoBackup(listOf(mediaId))
        }
    }

    private suspend fun enqueueImmediate(
        foregroundManual: Boolean,
        overrideAutoConstraints: Boolean = false,
    ) {
        val policy = when (backupWorkScheduler.currentUploadWorkState()) {
            UploadWorkState.RUNNING -> if (backupWorkScheduler.hasPendingAutoUploadSuccessor()) {
                UploadWorkPolicy.REPLACE
            } else {
                UploadWorkPolicy.APPEND_OR_REPLACE
            }

            UploadWorkState.ENQUEUED, UploadWorkState.NONE -> UploadWorkPolicy.REPLACE
        }
        backupWorkScheduler.enqueueUpload(
            policy = policy,
            constraints = BackupWorkConstraints(
                networkType = BackupNetworkType.CONNECTED,
                requiresCharging = false,
            ),
            foregroundManual = foregroundManual,
            overrideAutoConstraints = overrideAutoConstraints,
        )
    }
}

internal fun BackupPreferences.toBackupWorkConstraints(): BackupWorkConstraints = BackupWorkConstraints(
    networkType = when {
        wifiOnly -> BackupNetworkType.UNMETERED
        !allowRoaming -> BackupNetworkType.NOT_ROAMING
        else -> BackupNetworkType.CONNECTED
    },
    requiresCharging = whileChargingOnly,
)
