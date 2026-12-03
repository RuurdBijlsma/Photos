package dev.ruurd.photos.domain.model

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.toPersistentMap
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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

/** Pure formatting for the Upload Activity screen and detail bottom sheet. */
object UploadActivityFormatting {

    private val TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val SAME_YEAR_FORMATTER = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.US)
    private val OTHER_YEAR_FORMATTER = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.US)

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return if (unit == 0) {
            "$bytes B"
        } else {
            String.format(Locale.US, "%.1f %s", value, units[unit])
        }
    }

    fun humanReadableError(rawError: String?): String {
        val trimmed = rawError?.trim()?.takeIf { it.isNotEmpty() } ?: return "Upload failed"
        val lower = trimmed.lowercase(Locale.US)
        return when {
            "http 413" in lower -> "File exceeds server size limit"

            "http 415" in lower -> "Unsupported media format"

            "http 400" in lower || "http 422" in lower -> "Rejected by server"

            "http 401" in lower || "http 403" in lower -> "Authentication required"

            Regex("\\bhttp 5\\d{2}\\b").containsMatchIn(lower) -> "Server error — tap retry"

            "never appeared" in lower -> "Uploaded, waiting for server indexing"

            "timeout" in lower || "timed out" in lower -> "Connection timed out"

            "reset" in lower ||
                "refused" in lower ||
                "unreachable" in lower ||
                "unable to resolve" in lower ||
                "failed to connect" in lower ||
                "network" in lower -> "Couldn't reach server"

            else -> trimmed
        }
    }

    fun formatTimestamp(
        timestampMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        if (timestampMs <= 0L) return ""
        val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
        if (diffMs < 60_000L) return "Just now"
        if (diffMs < 60 * 60_000L) return "${diffMs / 60_000L}m ago"

        val zoned = Instant.ofEpochMilli(timestampMs).atZone(zoneId)
        val today = LocalDate.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val date = zoned.toLocalDate()
        return when {
            date == today -> "Today, ${zoned.format(TIME_FORMATTER)}"

            date == today.minusDays(1) -> "Yesterday, ${zoned.format(TIME_FORMATTER)}"

            date.year == today.year -> zoned.format(SAME_YEAR_FORMATTER.withLocale(locale))

            else -> zoned.format(OTHER_YEAR_FORMATTER.withLocale(locale))
        }
    }
}
