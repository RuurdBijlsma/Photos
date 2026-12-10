package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.domain.model.MediaAccess
import dev.ruurd.photos.domain.model.MediaAccessState
import dev.ruurd.photos.domain.repository.LocalMediaStore
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.UploadQueueStore
import kotlinx.coroutines.withContext

/**
 * "Free up space": drops the phone's copies of items the server already has. Backed-up items stay
 * in the timeline as cloud-only rows, so nothing leaves the user's library.
 */
class FreeUpSpaceUseCase(
    private val mediaRepository: MediaRepository,
    private val uploadQueueStore: UploadQueueStore,
    private val localMediaStore: LocalMediaStore,
    private val mediaAccess: () -> MediaAccessState,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val deleteMediaUseCase: DeleteMediaUseCase,
    private val dispatchers: AppDispatchers,
) {
    data class Candidate(
        val mediaId: String,
        val sizeBytes: Long,
        val isVideo: Boolean,
    )

    data class Scan(val items: List<Candidate>) {
        val reclaimableBytes: Long get() = items.sumOf { it.sizeBytes }
    }

    /**
     * Backed-up rows whose phone copy still exists and is not mid-upload or mid-edit. Bulk
     * `MediaStore` queries cover full access; partial access falls back to per-URI checks because a
     * bulk cursor would silently hide the unselected items.
     */
    suspend fun scan(): Scan = withContext(dispatchers.io) {
        val rows = mediaRepository.getSyncedWithLocalUri()
        if (rows.isEmpty()) return@withContext Scan(emptyList())

        val busy = activeTransferIds()
        val eligible = rows.filter {
            it.id !in busy && !mediaRefreshCoordinator.hasPendingOrActiveMutation(it.id)
        }
        if (eligible.isEmpty()) return@withContext Scan(emptyList())

        val access = mediaAccess()
        val existing = HashSet<String>()
        for (isVideo in listOf(false, true)) {
            val group = eligible.filter { it.isVideo == isVideo }
            if (group.isEmpty()) continue
            val typeAccess = if (isVideo) access.videos else access.images
            when (typeAccess) {
                MediaAccess.FULL -> existing += if (isVideo) {
                    localMediaStore.queryVideoUris()
                } else {
                    localMediaStore.queryImageUris()
                }

                MediaAccess.PARTIAL -> existing += localMediaStore.existingUris(
                    group.mapNotNull { it.localContentUri },
                )

                MediaAccess.NONE -> Unit
            }
        }

        Scan(
            eligible
                .filter { it.localContentUri in existing }
                .map { Candidate(mediaId = it.id, sizeBytes = it.sizeBytes, isVideo = it.isVideo) },
        )
    }

    suspend fun freeUpSpace(
        mediaIds: List<String>,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<DeleteMediaUseCase.Outcome> = deleteMediaUseCase.delete(
        mediaIds = mediaIds,
        mode = DeleteMode.DEVICE_ONLY,
        onDeviceProgress = onProgress,
    )

    private suspend fun activeTransferIds(): Set<String> = (
        uploadQueueStore.getByStatus(UploadStatus.HASHING) +
            uploadQueueStore.getByStatus(UploadStatus.UPLOADING) +
            uploadQueueStore.getByStatus(UploadStatus.UPLOADED_PENDING_SYNC)
        ).mapTo(HashSet()) { it.mediaId }
}
