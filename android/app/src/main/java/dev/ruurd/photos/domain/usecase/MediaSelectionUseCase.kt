package dev.ruurd.photos.domain.usecase

import android.content.Intent
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaFileSharer
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.MediaShareItem
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.database.entity.toTimelineProjection
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * The multi-select sheet's Share / Back up / Bin actions, shared by the timeline and the device
 * folder grid so both screens stay in sync with the single-item viewer flows.
 */
class MediaSelectionUseCase(
    private val mediaRepository: MediaRepository,
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val mediaFileSharer: MediaFileSharer,
    private val enqueueBackupUseCase: EnqueueBackupUseCase,
    private val deleteMediaUseCase: DeleteMediaUseCase,
    private val dispatchers: AppDispatchers,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator? = null,
) {
    suspend fun share(mediaIds: List<String>): Intent? = withContext(dispatchers.io) {
        if (mediaIds.isEmpty()) return@withContext null
        val rows = mediaRepository.getByIds(mediaIds)
        if (rows.isEmpty()) return@withContext null
        shareProjections(rows.map { it.toTimelineProjection() })
    }

    /**
     * Projection-backed share path for remote collections whose items may be absent from Room's
     * `media_item` table (such as Bin items or unowned shared-album items).
     */
    suspend fun shareProjections(items: List<TimelineMediaProjection>): Intent? = withContext(dispatchers.io) {
        if (items.isEmpty()) return@withContext null
        val staleLocalIds = mediaRefreshCoordinator?.staleLocalOverwriteIds?.value.orEmpty()
        val shareItems = coroutineScope {
            items.map { item ->
                async {
                    val preferCloud = item.id in staleLocalIds
                    MediaShareItem(
                        item = item,
                        // Details only matter for cloud staging: they carry the real filename and MIME.
                        details = if (item.localContentUri == null || preferCloud) {
                            item.cloudId?.let { mediaDetailsRepository.get(it) }
                        } else {
                            null
                        },
                        preferCloud = preferCloud,
                    )
                }
            }.awaitAll()
        }.filter { it.item.localContentUri != null || (it.item.cloudId != null && it.details?.isMissing != true) }
        if (shareItems.isEmpty()) return@withContext null
        mediaFileSharer.shareMultipleIntent(shareItems)
    }

    suspend fun backUp(mediaIds: List<String>) = enqueueBackupUseCase.enqueueManual(mediaIds)

    suspend fun delete(mediaIds: List<String>, mode: DeleteMode) = deleteMediaUseCase.delete(mediaIds, mode)
}
