package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.ShareFileStore
import dev.ruurd.photos.data.datasource.local.LocalFileOverwriteHelper
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import kotlinx.coroutines.CancellationException

/**
 * Persists added, edited, or removed GPS coordinates across `CLOUD_ONLY`, `SYNCED`, and
 * `LOCAL_ONLY` items. Server-backed items send partial `PUT` payloads and trigger a delta sync so
 * reverse-geocoded place data and weather refresh; local-only stills rewrite EXIF tags directly.
 */
class EditMediaLocationUseCase(
    private val mediaRepository: MediaRepository,
    private val mediaMutationRepository: MediaMutationRepository,
    private val localFileOverwriteHelper: LocalFileOverwriteHelper,
    private val fullResFileCache: FullResFileStore,
    private val shareCache: ShareFileStore? = null,
    private val mediaDetailsRepository: MediaDetailsRepository? = null,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator? = null,
) {
    data class Outcome(
        val mediaId: String,
        val cloudId: String?,
        /** False when the server `PUT` succeeded while rewriting the phone's `SYNCED` photo failed. */
        val localOverwriteSucceeded: Boolean = true,
        val updatedLatitude: Double? = null,
        val updatedLongitude: Double? = null,
        val updatedSizeBytes: Long? = null,
        val skippedNoOp: Boolean = false,
    )

    suspend fun commit(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        initialLatitude: Double?,
        initialLongitude: Double?,
        editedLatitude: Double?,
        editedLongitude: Double?,
        verifyWriteConsent: suspend (contentUri: String) -> Boolean = { true },
    ): Result<Outcome> = try {
        if (details?.isMissing == true) {
            return Result.failure(IllegalStateException("Media file is missing from server disk"))
        }

        val outcome = when (item.syncStatus) {
            SyncStatus.CLOUD_ONLY -> commitCloudOnly(
                item = item,
                initialLatitude = initialLatitude,
                initialLongitude = initialLongitude,
                editedLatitude = editedLatitude,
                editedLongitude = editedLongitude,
            )

            SyncStatus.SYNCED -> commitSynced(
                item = item,
                details = details,
                initialLatitude = initialLatitude,
                initialLongitude = initialLongitude,
                editedLatitude = editedLatitude,
                editedLongitude = editedLongitude,
                verifyWriteConsent = verifyWriteConsent,
            )

            SyncStatus.LOCAL_ONLY -> commitLocalOnly(
                item = item,
                initialLatitude = initialLatitude,
                initialLongitude = initialLongitude,
                editedLatitude = editedLatitude,
                editedLongitude = editedLongitude,
                verifyWriteConsent = verifyWriteConsent,
            )
        }
        Result.success(outcome)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun commitCloudOnly(
        item: TimelineMediaProjection,
        initialLatitude: Double?,
        initialLongitude: Double?,
        editedLatitude: Double?,
        editedLongitude: Double?,
    ): Outcome {
        val cloudId = requireNotNull(item.cloudId) { "Cloud-only item without a cloudId" }
        val request = MediaMutationPolicy.buildGpsUpdateRequest(
            initialLatitude = initialLatitude,
            initialLongitude = initialLongitude,
            editedLatitude = editedLatitude,
            editedLongitude = editedLongitude,
        ) ?: return Outcome(mediaId = item.id, cloudId = cloudId, skippedNoOp = true)

        mediaMutationRepository.updateItem(cloudId, request).getOrThrow()

        fullResFileCache.evict(cloudId)
        shareCache?.evict(cloudId)
        shareCache?.evict(item.id)
        invalidateAndSync(cloudId)

        return Outcome(
            mediaId = item.id,
            cloudId = cloudId,
            updatedLatitude = editedLatitude,
            updatedLongitude = editedLongitude,
        )
    }

    private suspend fun commitSynced(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        initialLatitude: Double?,
        initialLongitude: Double?,
        editedLatitude: Double?,
        editedLongitude: Double?,
        verifyWriteConsent: suspend (contentUri: String) -> Boolean,
    ): Outcome {
        val cloudId = requireNotNull(item.cloudId) { "Synced item without a cloudId" }
        val request = MediaMutationPolicy.buildGpsUpdateRequest(
            initialLatitude = initialLatitude,
            initialLongitude = initialLongitude,
            editedLatitude = editedLatitude,
            editedLongitude = editedLongitude,
        ) ?: return Outcome(mediaId = item.id, cloudId = cloudId, skippedNoOp = true)

        val localUri = item.localContentUri
        if (!item.isVideo && localUri != null && !verifyWriteConsent(localUri)) {
            throw WriteConsentDeniedException()
        }

        mediaMutationRepository.updateItem(cloudId, request).getOrThrow()

        shareCache?.evict(cloudId)
        shareCache?.evict(item.id)

        var localOverwriteSucceeded = true
        var updatedSizeBytes: Long? = null

        if (!item.isVideo) {
            fullResFileCache.evict(cloudId)
            if (localUri != null) {
                val overwrittenSize = localFileOverwriteHelper.overwriteFromCloud(
                    cloudId = cloudId,
                    contentUri = localUri,
                    fileName = details?.fileName,
                )
                if (overwrittenSize != null) {
                    updatedSizeBytes = overwrittenSize
                    mediaRepository.withTransaction {
                        val row = mediaRepository.getById(item.id) ?: return@withTransaction
                        mediaRepository.upsert(
                            row.copy(
                                sizeBytes = overwrittenSize,
                                autoBackupSuppressed = false,
                                blake3Hash = null,
                            ),
                        )
                    }
                    mediaRefreshCoordinator?.clearLocalOverwriteStale(item.id)
                } else {
                    localOverwriteSucceeded = false
                    mediaRefreshCoordinator?.markLocalOverwriteStale(item.id)
                }
            }
        }

        invalidateAndSync(cloudId)

        return Outcome(
            mediaId = item.id,
            cloudId = cloudId,
            localOverwriteSucceeded = localOverwriteSucceeded,
            updatedLatitude = editedLatitude,
            updatedLongitude = editedLongitude,
            updatedSizeBytes = updatedSizeBytes,
        )
    }

    private suspend fun commitLocalOnly(
        item: TimelineMediaProjection,
        initialLatitude: Double?,
        initialLongitude: Double?,
        editedLatitude: Double?,
        editedLongitude: Double?,
        verifyWriteConsent: suspend (contentUri: String) -> Boolean,
    ): Outcome {
        require(!item.isVideo) { "Local-only videos cannot edit location before backup" }
        val contentUri = requireNotNull(item.localContentUri) {
            "Local-only item without a content uri"
        }
        if (
            MediaMutationPolicy.buildGpsUpdateRequest(
                initialLatitude = initialLatitude,
                initialLongitude = initialLongitude,
                editedLatitude = editedLatitude,
                editedLongitude = editedLongitude,
            ) == null
        ) {
            return Outcome(mediaId = item.id, cloudId = null, skippedNoOp = true)
        }
        if (!verifyWriteConsent(contentUri)) {
            throw WriteConsentDeniedException()
        }

        val newSizeBytes = requireNotNull(
            if (editedLatitude != null && editedLongitude != null) {
                localFileOverwriteHelper.writeGps(contentUri, editedLatitude, editedLongitude)
            } else {
                localFileOverwriteHelper.removeGps(contentUri)
            },
        ) { "Could not write GPS metadata" }

        mediaRepository.withTransaction {
            val row = mediaRepository.getById(item.id) ?: return@withTransaction
            mediaRepository.upsert(
                row.copy(
                    sizeBytes = newSizeBytes,
                    blake3Hash = null,
                ),
            )
        }
        shareCache?.evict(item.id)

        return Outcome(
            mediaId = item.id,
            cloudId = null,
            updatedLatitude = editedLatitude,
            updatedLongitude = editedLongitude,
            updatedSizeBytes = newSizeBytes,
        )
    }

    private suspend fun invalidateAndSync(cloudId: String) {
        mediaDetailsRepository?.evict(listOf(cloudId))
        mediaRefreshCoordinator?.invalidateCloudItems(listOf(cloudId))
        try {
            mediaRefreshCoordinator?.syncNowAndAwait()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // PUT already succeeded; the next timeline sync will converge Room metadata.
        }
    }
}
