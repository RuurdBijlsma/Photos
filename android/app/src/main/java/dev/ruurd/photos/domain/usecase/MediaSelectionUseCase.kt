package dev.ruurd.photos.domain.usecase

import android.content.Intent
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaFileSharer
import dev.ruurd.photos.core.common.MediaShareItem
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
) {
    suspend fun share(mediaIds: List<String>): Intent? = withContext(dispatchers.io) {
        val rows = mediaRepository.getByIds(mediaIds)
        if (rows.isEmpty()) return@withContext null
        val items = coroutineScope {
            rows.map { row ->
                async {
                    MediaShareItem(
                        item = row.toTimelineProjection(),
                        // Details only matter for cloud staging: they carry the real filename and MIME.
                        details = if (row.localContentUri == null) {
                            row.cloudId?.let { mediaDetailsRepository.get(it) }
                        } else {
                            null
                        },
                    )
                }
            }.awaitAll()
        }.filter { it.item.localContentUri != null || it.details?.isMissing != true }
        mediaFileSharer.shareMultipleIntent(items)
    }

    suspend fun backUp(mediaIds: List<String>) = enqueueBackupUseCase.enqueueManual(mediaIds)

    suspend fun delete(mediaIds: List<String>, mode: DeleteMode) = deleteMediaUseCase.delete(mediaIds, mode)
}
