package dev.ruurd.photos.domain.model

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.core.database.entity.AlbumEntity
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import java.time.Instant
import java.time.OffsetDateTime

const val DEFAULT_NEW_ALBUM_NAME = "Untitled"

@Immutable
data class AlbumSummary(
    val id: String,
    val ownerId: Int,
    val name: String,
    val description: String? = null,
    val thumbnailId: String? = null,
    val isPublic: Boolean = false,
    val sortMode: AlbumSort = AlbumSort.DateAsc,
    val mediaCount: Int = 0,
    val earliestTimestampMs: Long? = null,
    val latestTimestampMs: Long? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val userRole: AlbumRole? = null,
    val coverLocalContentUri: String? = null,
    val coverHasThumbnails: Boolean? = null,
    val coverIsVideo: Boolean? = null,
    val pendingCount: Int = 0,
    val pendingCoverLocalUri: String? = null,
    val pendingCoverCloudId: String? = null,
    val pendingCoverIsVideo: Boolean? = null,
    val pendingCoverHasThumbnails: Boolean? = null,
) {
    /**
     * Server `remove_media_from_album` can leave a stale `thumbnailId` when `mediaCount == 0`, so
     * treat empty server albums as having no server cover.
     */
    val effectiveThumbnailId: String?
        get() = thumbnailId?.takeIf { mediaCount > 0 }

    val effectiveMediaCount: Int
        get() = mediaCount + pendingCount

    val canEdit: Boolean
        get() = userRole?.canEdit == true

    val isOwner: Boolean
        get() = userRole == AlbumRole.Owner
}

@Immutable
data class AlbumHydratedMedia(
    val items: ImmutableList<TimelineMediaProjection> = persistentListOf(),
    val unownedMediaIds: Set<String> = emptySet(),
    val pendingMediaIds: Set<String> = emptySet(),
    val sortMode: AlbumSort = AlbumSort.DateAsc,
)

@Immutable
data class AlbumCollaboratorInfo(
    val id: Long,
    val userId: Int,
    val name: String,
    val role: AlbumRole,
    val avatarId: String? = null,
)

data class AlbumRefreshResult(
    val album: AlbumEntity,
    val collaborators: List<AlbumCollaboratorInfo> = emptyList(),
)

data class AddMediaToAlbumOutcome(
    val addedCloudCount: Int = 0,
    val queuedLocalCount: Int = 0,
)

data class CreateAlbumOutcome(
    val albumId: String,
    val addedCloudCount: Int = 0,
    val queuedLocalCount: Int = 0,
)

class AlbumAccessLostException(val httpCode: Int) : Exception("Album unavailable (HTTP $httpCode)")

/**
 * Parses both RFC3339 timestamps (from JSON APIs and `AlbumInfo.createdAt`) and Rust
 * `DateTime<Utc>::to_string()` (`"YYYY-MM-DD HH:MM:SS UTC"`) from `AlbumInfo.firstDate`/`lastDate`.
 */
fun parseServerTimestampMs(raw: String?): Long? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return try {
        if (trimmed.endsWith(" UTC", ignoreCase = true)) {
            val iso = trimmed.dropLast(4).trim().replace(' ', 'T') + "Z"
            Instant.parse(iso).toEpochMilli()
        } else {
            OffsetDateTime.parse(trimmed).toInstant().toEpochMilli()
        }
    } catch (_: Exception) {
        null
    }
}
