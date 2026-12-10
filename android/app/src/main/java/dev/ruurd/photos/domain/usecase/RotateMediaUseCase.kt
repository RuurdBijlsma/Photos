package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.ShareFileStore
import dev.ruurd.photos.data.datasource.local.LocalFileOverwriteHelper
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.PendingAlbumStore
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Commits one Rotate tap after the preview already turned optimistically. Persists the new EXIF
 * orientation per sync status and reports the ids and warmed files the pager has to follow.
 */
class RotateMediaUseCase(
    private val mediaRepository: MediaRepository,
    private val mediaMutationRepository: MediaMutationRepository,
    private val localFileOverwriteHelper: LocalFileOverwriteHelper,
    private val fullResFileCache: FullResFileStore,
    private val shareCache: ShareFileStore? = null,
    private val albumRepository: AlbumRepository? = null,
    private val pendingAlbumStore: PendingAlbumStore? = null,
) {
    data class Outcome(
        val oldMediaId: String,
        val newMediaId: String,
        val newCloudId: String?,
        val warmedFullResFile: File? = null,
        /** False when the server rotated but the phone's copy could not be rewritten. */
        val localOverwriteSucceeded: Boolean = true,
        val updatedSizeBytes: Long? = null,
    )

    suspend fun commit(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        targetOrientation: Int,
        newRatio: Float,
        onIdRedirect: (
            oldMediaId: String,
            newMediaId: String,
            newCloudId: String,
            warmedFullResFile: File?,
        ) -> Unit = { _, _, _, _ -> },
    ): Result<Outcome> = try {
        val outcome = when (item.syncStatus) {
            SyncStatus.CLOUD_ONLY -> commitCloudOnly(
                item = item,
                details = details,
                targetOrientation = targetOrientation,
                newRatio = newRatio,
                onIdRedirect = onIdRedirect,
            )

            SyncStatus.SYNCED -> commitSynced(item, details, targetOrientation, newRatio)

            SyncStatus.LOCAL_ONLY -> commitLocalOnly(item, targetOrientation, newRatio)
        }
        Result.success(outcome)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** Retries overwriting the local file from the rotated server copy after a failed `SYNCED` sync. */
    suspend fun retryLocalOverwrite(
        item: TimelineMediaProjection,
        details: MediaDetails?,
    ): Result<Long> = try {
        val cloudId = requireNotNull(item.cloudId) { "Synced item without a cloudId" }
        val contentUri = requireNotNull(item.localContentUri) {
            "Synced item without a local content uri"
        }
        val newSizeBytes = requireNotNull(
            localFileOverwriteHelper.overwriteFromCloud(cloudId, contentUri, details?.fileName),
        ) { "Could not overwrite the local file from the server" }

        mediaRepository.withTransaction {
            val row = mediaRepository.getById(item.id) ?: return@withTransaction
            mediaRepository.upsert(
                row.copy(
                    sizeBytes = newSizeBytes,
                    autoBackupSuppressed = false,
                    blake3Hash = null,
                ),
            )
        }
        shareCache?.evict(cloudId)
        shareCache?.evict(item.id)
        Result.success(newSizeBytes)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** The server renames the item, so the Room row and the pager move to the new id. */
    private suspend fun commitCloudOnly(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        targetOrientation: Int,
        newRatio: Float,
        onIdRedirect: (
            oldMediaId: String,
            newMediaId: String,
            newCloudId: String,
            warmedFullResFile: File?,
        ) -> Unit,
    ): Outcome {
        val oldCloudId = requireNotNull(item.cloudId) { "Cloud-only item without a cloudId" }
        val newCloudId = mediaMutationRepository
            .updateOrientation(oldCloudId, targetOrientation)
            .getOrThrow()
        val newMediaId = "cloud_$newCloudId"

        fullResFileCache.evict(oldCloudId)
        shareCache?.evict(oldCloudId)
        shareCache?.evict(item.id)

        // Download the rotated original before swapping Room / clearing the optimistic visual turn
        // so we never flash an unrotated IFD1 thumbnail while IngestThumbnails is pending, and
        // still commit the Room ID swap even if warm-up fails.
        val warmedFile = warmUpOriginal(newCloudId, details?.fileName)
        val warmedSize = warmedFile?.length()?.takeIf { it > 0L }

        // Notify right before the Room swap so the viewer pre-populates the warmed original and
        // redirect before TimelineProjectionStore emits the new id, and so a reopened viewer
        // still finds the old id instead of treating newMediaId as deleted.
        onIdRedirect(item.id, newMediaId, newCloudId, warmedFile)

        mediaRepository.withTransaction {
            val row = mediaRepository.getById(item.id) ?: return@withTransaction
            pendingAlbumStore?.reassignMediaId(oldMediaId = item.id, newMediaId = newMediaId)
            mediaRepository.deleteById(item.id)
            mediaRepository.upsert(
                row.copy(
                    id = newMediaId,
                    cloudId = newCloudId,
                    ratio = newRatio,
                    hasThumbnails = false,
                    sizeBytes = warmedSize ?: row.sizeBytes,
                ),
            )
            albumRepository?.onCloudMediaRotated(
                oldCloudId = oldCloudId,
                newCloudId = newCloudId,
                newRatio = newRatio,
            )
        }

        return Outcome(
            oldMediaId = item.id,
            newMediaId = newMediaId,
            newCloudId = newCloudId,
            warmedFullResFile = warmedFile,
            updatedSizeBytes = warmedSize,
        )
    }

    /**
     * The row keeps its local id but adopts the new cloudId, and the phone's file is replaced with
     * the rotated original so local bytes, size and hash stay identical to the server.
     */
    private suspend fun commitSynced(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        targetOrientation: Int,
        newRatio: Float,
    ): Outcome {
        val oldCloudId = requireNotNull(item.cloudId) { "Synced item without a cloudId" }
        val newCloudId = mediaMutationRepository
            .updateOrientation(oldCloudId, targetOrientation)
            .getOrThrow()

        fullResFileCache.evict(oldCloudId)
        shareCache?.evict(oldCloudId)
        shareCache?.evict(item.id)
        val newSizeBytes = item.localContentUri?.let { uri ->
            localFileOverwriteHelper.overwriteFromCloud(newCloudId, uri, details?.fileName)
        }

        mediaRepository.withTransaction {
            val row = mediaRepository.getById(item.id) ?: return@withTransaction
            // A sync racing the PUT may already have inserted the new cloud row; drop it so the
            // same photo is not visible twice.
            mediaRepository.deleteById("cloud_$newCloudId")
            mediaRepository.upsert(
                row.copy(
                    cloudId = newCloudId,
                    ratio = newRatio,
                    hasThumbnails = false,
                    autoBackupSuppressed = false,
                    sizeBytes = newSizeBytes ?: row.sizeBytes,
                    blake3Hash = if (newSizeBytes != null) null else row.blake3Hash,
                ),
            )
            albumRepository?.onCloudMediaRotated(
                oldCloudId = oldCloudId,
                newCloudId = newCloudId,
                newRatio = newRatio,
            )
        }

        return Outcome(
            oldMediaId = item.id,
            newMediaId = item.id,
            newCloudId = newCloudId,
            warmedFullResFile = fullResFileCache.peek(newCloudId),
            localOverwriteSucceeded = newSizeBytes != null,
            updatedSizeBytes = newSizeBytes,
        )
    }

    /** Rewrites the EXIF orientation in place; `MediaProvider` refreshes size and orientation. */
    private suspend fun commitLocalOnly(
        item: TimelineMediaProjection,
        targetOrientation: Int,
        newRatio: Float,
    ): Outcome {
        val contentUri = requireNotNull(item.localContentUri) {
            "Local-only item without a content uri"
        }
        val newSize = requireNotNull(
            localFileOverwriteHelper.writeOrientation(contentUri, targetOrientation),
        ) { "Could not write the EXIF orientation" }
        mediaRepository.getById(item.id)?.let { row ->
            mediaRepository.upsert(row.copy(ratio = newRatio, sizeBytes = newSize, blake3Hash = null))
        }
        shareCache?.evict(item.id)
        return Outcome(
            oldMediaId = item.id,
            newMediaId = item.id,
            newCloudId = null,
            updatedSizeBytes = newSize,
        )
    }

    private suspend fun warmUpOriginal(cloudId: String, fileName: String?): File? = try {
        fullResFileCache.get(cloudId, fileName)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // The pager retries the download when it settles on the item.
        null
    }
}
