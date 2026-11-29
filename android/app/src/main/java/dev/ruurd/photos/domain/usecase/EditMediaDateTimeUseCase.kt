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
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Persists edited capture date/time and timezone offsets across `CLOUD_ONLY`, `SYNCED`, and
 * `LOCAL_ONLY` items. Server-backed items send partial `PUT` payloads, evict stale file/detail
 * caches, and trigger a delta sync so Room updates `sortTimestamp`, `timezoneOffsetMinutes`,
 * `yearMonth`, and `sizeBytes`.
 */
class EditMediaDateTimeUseCase(
    private val mediaRepository: MediaRepository,
    private val mediaMutationRepository: MediaMutationRepository,
    private val localFileOverwriteHelper: LocalFileOverwriteHelper,
    private val fullResFileCache: FullResFileStore,
    private val shareCache: ShareFileStore? = null,
    private val mediaDetailsRepository: MediaDetailsRepository? = null,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator? = null,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    data class Outcome(
        val mediaId: String,
        val cloudId: String?,
        /** False when the server `PUT` succeeded while rewriting the phone's `SYNCED` photo failed. */
        val localOverwriteSucceeded: Boolean = true,
        val updatedSortTimestamp: Long? = null,
        val updatedTimezoneOffsetMinutes: Int? = null,
        val updatedYearMonth: Int? = null,
        val updatedSizeBytes: Long? = null,
        val skippedNoOp: Boolean = false,
    )

    suspend fun commit(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        initialDateTime: LocalDateTime,
        editedDateTime: LocalDateTime,
        initialOffsetSeconds: Int?,
        editedOffsetSeconds: Int?,
        verifyWriteConsent: suspend (contentUri: String) -> Boolean = { true },
    ): Result<Outcome> = try {
        if (details?.isMissing == true) {
            return Result.failure(IllegalStateException("Media file is missing from server disk"))
        }

        val outcome = when (item.syncStatus) {
            SyncStatus.CLOUD_ONLY -> commitCloudOnly(
                item = item,
                initialDateTime = initialDateTime,
                editedDateTime = editedDateTime,
                initialOffsetSeconds = initialOffsetSeconds,
                editedOffsetSeconds = editedOffsetSeconds,
            )

            SyncStatus.SYNCED -> commitSynced(
                item = item,
                details = details,
                initialDateTime = initialDateTime,
                editedDateTime = editedDateTime,
                initialOffsetSeconds = initialOffsetSeconds,
                editedOffsetSeconds = editedOffsetSeconds,
                verifyWriteConsent = verifyWriteConsent,
            )

            SyncStatus.LOCAL_ONLY -> commitLocalOnly(
                item = item,
                initialDateTime = initialDateTime,
                editedDateTime = editedDateTime,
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
        initialDateTime: LocalDateTime,
        editedDateTime: LocalDateTime,
        initialOffsetSeconds: Int?,
        editedOffsetSeconds: Int?,
    ): Outcome {
        val cloudId = requireNotNull(item.cloudId) { "Cloud-only item without a cloudId" }
        val request = MediaMutationPolicy.buildDateTimeUpdateRequest(
            initialDateTime = initialDateTime,
            editedDateTime = editedDateTime,
            initialOffsetSeconds = initialOffsetSeconds,
            editedOffsetSeconds = editedOffsetSeconds,
            canEditTimezone = true,
        ) ?: return Outcome(mediaId = item.id, cloudId = cloudId, skippedNoOp = true)

        mediaMutationRepository.updateItem(cloudId, request).getOrThrow()

        fullResFileCache.evict(cloudId)
        shareCache?.evict(cloudId)
        shareCache?.evict(item.id)
        invalidateAndSync(cloudId)

        return Outcome(
            mediaId = item.id,
            cloudId = cloudId,
        )
    }

    private suspend fun commitSynced(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        initialDateTime: LocalDateTime,
        editedDateTime: LocalDateTime,
        initialOffsetSeconds: Int?,
        editedOffsetSeconds: Int?,
        verifyWriteConsent: suspend (contentUri: String) -> Boolean,
    ): Outcome {
        val cloudId = requireNotNull(item.cloudId) { "Synced item without a cloudId" }
        val request = MediaMutationPolicy.buildDateTimeUpdateRequest(
            initialDateTime = initialDateTime,
            editedDateTime = editedDateTime,
            initialOffsetSeconds = initialOffsetSeconds,
            editedOffsetSeconds = editedOffsetSeconds,
            canEditTimezone = true,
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
            updatedSizeBytes = updatedSizeBytes,
        )
    }

    private suspend fun commitLocalOnly(
        item: TimelineMediaProjection,
        initialDateTime: LocalDateTime,
        editedDateTime: LocalDateTime,
        verifyWriteConsent: suspend (contentUri: String) -> Boolean,
    ): Outcome {
        require(!item.isVideo) { "Local-only videos cannot edit date/time before backup" }
        val contentUri = requireNotNull(item.localContentUri) {
            "Local-only item without a content uri"
        }
        if (editedDateTime == initialDateTime) {
            return Outcome(mediaId = item.id, cloudId = null, skippedNoOp = true)
        }
        if (!verifyWriteConsent(contentUri)) {
            throw WriteConsentDeniedException()
        }

        val zone = zoneProvider()
        val zoned = editedDateTime.atZone(zone)
        val sortTimestamp = zoned.toInstant().toEpochMilli()
        val offsetMinutes = zoned.offset.totalSeconds / 60
        val yearMonth = editedDateTime.year * 100 + editedDateTime.monthValue
        val exifDateTime = MediaMutationPolicy.formatExifDateTime(editedDateTime)
        val exifOffset = MediaMutationPolicy.formatExifOffset(zoned.offset)

        val newSizeBytes = requireNotNull(
            localFileOverwriteHelper.writeDateTime(
                contentUri = contentUri,
                exifDateTime = exifDateTime,
                exifOffset = exifOffset,
            ),
        ) { "Could not write EXIF date/time attributes" }

        mediaRepository.withTransaction {
            val row = mediaRepository.getById(item.id) ?: return@withTransaction
            mediaRepository.upsert(
                row.copy(
                    sortTimestamp = sortTimestamp,
                    timezoneOffsetMinutes = offsetMinutes,
                    yearMonth = yearMonth,
                    sizeBytes = newSizeBytes,
                    blake3Hash = null,
                ),
            )
        }
        shareCache?.evict(item.id)

        return Outcome(
            mediaId = item.id,
            cloudId = null,
            updatedSortTimestamp = sortTimestamp,
            updatedTimezoneOffsetMinutes = offsetMinutes,
            updatedYearMonth = yearMonth,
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

class WriteConsentDeniedException : Exception("Permission required to update device copy")
