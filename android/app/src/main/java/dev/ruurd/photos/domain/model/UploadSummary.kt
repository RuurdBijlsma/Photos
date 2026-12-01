package dev.ruurd.photos.domain.model

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.toPersistentMap

/** Grid badge state for one `LOCAL_ONLY` tile that sits in `upload_queue`. */
@Immutable
data class UploadTileState(
    val status: UploadStatus,
    /** `0f`..`1f` while uploading; `null` for the indeterminate states. */
    val progress: Float?,
)

fun uploadTileStates(entries: List<UploadQueueEntity>): ImmutableMap<String, UploadTileState> = entries
    .associate { entry ->
        entry.mediaId to UploadTileState(
            status = entry.status,
            progress = if (entry.status == UploadStatus.UPLOADING) uploadFraction(entry) else null,
        )
    }
    .toPersistentMap()

/** Upload queue counters for the backup status card and the avatar menu summary. */
@Immutable
data class BackupSummary(
    val queuedCount: Int = 0,
    val activeCount: Int = 0,
    val failedCount: Int = 0,
    /** Progress of the file currently transferring, `null` while it is only hashing. */
    val activeProgress: Float? = null,
) {
    val hasWork: Boolean get() = queuedCount > 0 || activeCount > 0
}

fun backupSummaryOf(entries: List<UploadQueueEntity>): BackupSummary {
    var queued = 0
    var active = 0
    var failed = 0
    var progress: Float? = null
    entries.forEach { entry ->
        when (entry.status) {
            UploadStatus.QUEUED -> queued++

            UploadStatus.FAILED -> failed++

            UploadStatus.HASHING -> active++

            UploadStatus.UPLOADING -> {
                active++
                progress = uploadFraction(entry)
            }

            UploadStatus.UPLOADED_PENDING_SYNC -> active++
        }
    }
    return BackupSummary(
        queuedCount = queued,
        activeCount = active,
        failedCount = failed,
        activeProgress = progress,
    )
}

private fun uploadFraction(entry: UploadQueueEntity): Float = if (entry.totalBytes > 0L) {
    (entry.bytesUploaded.toFloat() / entry.totalBytes.toFloat()).coerceIn(0f, 1f)
} else {
    0f
}
