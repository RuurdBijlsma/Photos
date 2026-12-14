package dev.ruurd.photos.features.viewer

import dev.ruurd.photos.core.network.VideoPreferencesSource
import dev.ruurd.photos.domain.model.VideoQuality
import dev.ruurd.photos.domain.model.VideoUnavailableReason
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Owns video playback preferences (mute, loop, speed, quality) and per-item cloud/local fallback
 * state for [MediaViewerViewModel].
 */
internal class ViewerVideoStateCoordinator(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<MediaViewerUiState>,
    private val videoPreferencesStore: VideoPreferencesSource,
    private val isUnmeteredWithoutDataSaverProvider: () -> Boolean,
) {
    fun observePreferences(observerScope: CoroutineScope = scope): Job = observerScope.launch {
        videoPreferencesStore.preferences.collect { prefs ->
            uiState.update { it.copy(videoPreferences = prefs) }
        }
    }

    fun isUnmeteredWithoutDataSaver(): Boolean = isUnmeteredWithoutDataSaverProvider()

    fun toggleMute() {
        val next = !uiState.value.videoPreferences.isMuted
        scope.launch { videoPreferencesStore.setMuted(next) }
    }

    fun toggleLoop() {
        val next = !uiState.value.videoPreferences.isLoopEnabled
        scope.launch { videoPreferencesStore.setLoopEnabled(next) }
    }

    fun setPlaybackSpeed(speed: Float) {
        scope.launch { videoPreferencesStore.setPlaybackSpeed(speed) }
    }

    fun selectQuality(mediaId: String, quality: VideoQuality) {
        uiState.update { current ->
            current.copy(
                transientVideoQualityById = (current.transientVideoQualityById - mediaId)
                    .toPersistentMap(),
                videoErrorById = (current.videoErrorById - mediaId).toPersistentMap(),
            )
        }
        scope.launch { videoPreferencesStore.setPreferredQuality(quality) }
    }

    fun onLocalVideoFailed(mediaId: String) {
        uiState.update { current ->
            val item = current.items.firstOrNull { it.id == mediaId }
            if (item?.cloudId != null) {
                current.copy(
                    localVideoFallbackIds = (current.localVideoFallbackIds + mediaId).toPersistentSet(),
                    videoErrorById = (current.videoErrorById - mediaId).toPersistentMap(),
                )
            } else {
                current.copy(
                    videoErrorById = (current.videoErrorById + (mediaId to VideoUnavailableReason.PLAYBACK_FAILED))
                        .toPersistentMap(),
                )
            }
        }
    }

    fun onCloudFallbackTo480p(mediaId: String) {
        uiState.update { current ->
            current.copy(
                transientVideoQualityById = (current.transientVideoQualityById + (mediaId to VideoQuality.P480))
                    .toPersistentMap(),
                videoUnavailableOriginalIds = (current.videoUnavailableOriginalIds + mediaId)
                    .toPersistentSet(),
                videoErrorById = (current.videoErrorById - mediaId).toPersistentMap(),
            )
        }
    }

    fun onCloudError(mediaId: String, reason: VideoUnavailableReason) {
        uiState.update { current ->
            current.copy(
                videoErrorById = (current.videoErrorById + (mediaId to reason)).toPersistentMap(),
            )
        }
    }

    fun retryPlayback(mediaId: String) {
        uiState.update { current ->
            current.copy(videoErrorById = (current.videoErrorById - mediaId).toPersistentMap())
        }
    }
}
