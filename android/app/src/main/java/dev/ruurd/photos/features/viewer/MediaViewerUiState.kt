package dev.ruurd.photos.features.viewer

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.network.VideoPreferences
import dev.ruurd.photos.core.network.VideoPreferencesSource
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.VideoQuality
import dev.ruurd.photos.domain.model.VideoUnavailableReason
import dev.ruurd.photos.features.viewer.components.LocalMotionVideo
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.LocalDateTime

@Immutable
data class DateTimeEditState(
    val mediaId: String,
    val cloudId: String?,
    val syncStatus: SyncStatus,
    val isVideo: Boolean,
    val initialDateTime: LocalDateTime,
    val initialOffsetSeconds: Int?,
    val timezoneName: String?,
    val canEditTimezone: Boolean,
    val focusTimezone: Boolean = false,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
)

@Immutable
data class CaptionEditState(
    val mediaId: String,
    val initialCaption: String?,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
)

@Immutable
data class LocationEditState(
    val mediaId: String,
    val initialLatitude: Double?,
    val initialLongitude: Double?,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
)

@Immutable
data class MediaViewerUiState(
    val items: ImmutableList<TimelineMediaProjection> = persistentListOf(),
    val activeMediaId: String,
    val initialIndex: Int = 0,
    val isChromeVisible: Boolean = true,
    val isActiveItemMissing: Boolean = false,
    val isProjectionLoading: Boolean = false,
    /** `GET /api/photos/{cloudId}/item` keyed by media id, warmed for active + neighbors. */
    val detailsById: ImmutableMap<String, MediaDetails> = persistentMapOf(),
    /** `MediaStore`/EXIF (or Room, for cloud-only items) fallbacks keyed by media id. */
    val localInfoById: ImmutableMap<String, LocalMediaInfo> = persistentMapOf(),
    /** Downloaded originals for cloud-only photos (or stale-local fallbacks), keyed by media id. */
    val fullResFiles: ImmutableMap<String, File> = persistentMapOf(),
    val loadingDetailsIds: ImmutableSet<String> = persistentSetOf(),
    val failedDetailsIds: ImmutableSet<String> = persistentSetOf(),
    val isSharing: Boolean = false,
    val isCopying: Boolean = false,
    val videoPreferences: VideoPreferences = VideoPreferences(),
    val transientVideoQualityById: ImmutableMap<String, VideoQuality> = persistentMapOf(),
    val localVideoFallbackIds: ImmutableSet<String> = persistentSetOf(),
    val videoUnavailableOriginalIds: ImmutableSet<String> = persistentSetOf(),
    val videoErrorById: ImmutableMap<String, VideoUnavailableReason> = persistentMapOf(),
    /** Clockwise degrees from Rotate taps that are not committed yet, keyed by media id. */
    val pendingRotationById: ImmutableMap<String, Int> = persistentMapOf(),
    /** Media ids with a rotate, overwrite retry, datetime edit, or reprocess request in flight. */
    val mutatingIds: ImmutableSet<String> = persistentSetOf(),
    /** `SYNCED` items whose server mutation succeeded while the local overwrite failed. */
    val localOverwriteFailedIds: ImmutableSet<String> = persistentSetOf(),
    /** Local XMP motion probe results keyed by media id; a null value means probed without motion. */
    val motionVideosById: ImmutableMap<String, LocalMotionVideo?> = persistentMapOf(),
    /** Items whose motion playback failed; motion is never offered for them again this session. */
    val failedMotionIds: ImmutableSet<String> = persistentSetOf(),
    /** Bumped after in-place mutations (`SYNCED`/`LOCAL_ONLY`) so Telephoto/Coil reload the file. */
    val imageRevisionById: ImmutableMap<String, Int> = persistentMapOf(),
    /** Ids with bytes mid-transfer or awaiting sync; Rotate and date edits wait for them. */
    val activeTransferIds: ImmutableSet<String> = persistentSetOf(),
    /** Ids sitting in `upload_queue` at all, so "Back up" hides for already-queued items. */
    val queuedOrActiveIds: ImmutableSet<String> = persistentSetOf(),
    /** Shared-album item ids belonging to another user (read-only: no rotate/reprocess/date-edit/bin). */
    val unownedMediaIds: ImmutableSet<String> = persistentSetOf(),
    /** Active date/time & timezone edit dialog state, if open. */
    val dateTimeEditState: DateTimeEditState? = null,
    /** Active caption edit dialog state, if open. */
    val captionEditState: CaptionEditState? = null,
    /** Active GPS location picker state, if open. */
    val locationEditState: LocationEditState? = null,
    /** True while "Set as wallpaper" stages the image so taps cannot re-enter. */
    val isSettingWallpaper: Boolean = false,
    /** True when the active item is reachable in the main Photos timeline. */
    val canJumpToTimeline: Boolean = false,
    /** True when opened from Bin; hides library mutations and shows Restore/Delete permanently. */
    val isBinMode: Boolean = false,
    /** `allow_file_deletion`, observed from `BinRepository` while in Bin mode. */
    val allowPermanentDelete: Boolean = false,
    /** Album the viewer was opened from (`ViewerSource.Album`); its info-panel row stays inert. */
    val sourceAlbumId: String? = null,
    /** Person the viewer was opened from (`ViewerSource.Person`); their info-panel tile stays inert. */
    val sourcePersonId: String? = null,
) {
    val activeDetails: MediaDetails?
        get() = detailsById[activeMediaId]

    val activeLocalInfo: LocalMediaInfo?
        get() = localInfoById[activeMediaId]

    fun isOwned(mediaId: String): Boolean = mediaId !in unownedMediaIds
}

class InMemoryVideoPreferencesSource(
    initial: VideoPreferences = VideoPreferences(),
) : VideoPreferencesSource {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<VideoPreferences> = _preferences.asStateFlow()

    override suspend fun setLoopEnabled(enabled: Boolean) {
        _preferences.value = _preferences.value.copy(isLoopEnabled = enabled)
    }

    override suspend fun setPlaybackSpeed(speed: Float) {
        _preferences.value = _preferences.value.copy(playbackSpeed = speed.coerceIn(0.25f, 3.0f))
    }

    override suspend fun setMuted(muted: Boolean) {
        _preferences.value = _preferences.value.copy(isMuted = muted)
    }

    override suspend fun setPreferredQuality(quality: VideoQuality) {
        _preferences.value = _preferences.value.copy(preferredQuality = quality)
    }
}
