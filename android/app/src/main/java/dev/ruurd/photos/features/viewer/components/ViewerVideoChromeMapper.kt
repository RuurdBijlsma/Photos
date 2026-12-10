package dev.ruurd.photos.features.viewer.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.network.VideoPreferences
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.VideoPlaybackPolicy
import dev.ruurd.photos.domain.model.VideoQuality
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.toImmutableList

@Composable
internal fun rememberViewerVideoChromeState(
    activeItem: TimelineMediaProjection?,
    activeDetails: MediaDetails?,
    activeLocalInfo: LocalMediaInfo?,
    videoPreferences: VideoPreferences,
    unavailableOriginalIds: ImmutableSet<String>,
    localVideoFallbackIds: ImmutableSet<String>,
    videoController: ViewerVideoController,
    onToggleMute: () -> Unit,
    onSelectQuality: (mediaId: String, quality: VideoQuality) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onToggleLoop: () -> Unit,
): ViewerVideoChromeState? {
    if (activeItem?.isVideo != true) return null

    val activeSourceHeight = remember(activeDetails, activeLocalInfo) {
        val w = activeDetails?.width ?: activeLocalInfo?.width
        val h = activeDetails?.height ?: activeLocalInfo?.height
        if (w != null && h != null && w > 0 && h > 0) minOf(w, h) else null
    }
    val isOriginalMissing = activeDetails?.isMissing == true ||
        activeItem.id in unavailableOriginalIds
    val qualityOptions = remember(
        activeItem.hasThumbnails,
        isOriginalMissing,
        activeSourceHeight,
    ) {
        VideoPlaybackPolicy.availableQualities(
            hasThumbnails = activeItem.hasThumbnails,
            isOriginalMissing = isOriginalMissing,
            sourceHeight = activeSourceHeight,
        ).toImmutableList()
    }
    val isPlayingActive =
        videoController.activeMediaId == activeItem.id && videoController.isPlaying
    val activeDurationMs = if (videoController.activeMediaId == activeItem.id &&
        videoController.durationMs > 0L
    ) {
        videoController.durationMs
    } else {
        (activeItem.durationMs ?: 0).toLong()
    }
    val isCloudPlayback = activeItem.localContentUri == null ||
        activeItem.id in localVideoFallbackIds
    val activeQuality = if (isCloudPlayback && videoController.activeMediaId == activeItem.id) {
        videoController.activeCloudQuality
    } else {
        null
    }

    return ViewerVideoChromeState(
        isPlaying = isPlayingActive,
        isMuted = videoPreferences.isMuted,
        isLoopEnabled = videoPreferences.isLoopEnabled,
        playbackSpeed = videoPreferences.playbackSpeed,
        durationMs = activeDurationMs,
        positionMsProvider = videoController.positionMsProvider,
        bufferedMsProvider = videoController.bufferedPositionMsProvider,
        activeQuality = activeQuality,
        qualityOptions = qualityOptions,
        showQualitySelector = isCloudPlayback && activeItem.hasThumbnails,
        onTogglePlayPause = videoController::togglePlayPause,
        onToggleMute = onToggleMute,
        onSeekTo = videoController::seekTo,
        onSelectQuality = { quality -> onSelectQuality(activeItem.id, quality) },
        onSelectSpeed = onSelectSpeed,
        onToggleLoop = onToggleLoop,
    )
}
