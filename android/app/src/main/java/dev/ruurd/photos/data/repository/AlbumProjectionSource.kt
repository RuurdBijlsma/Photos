package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.domain.model.AlbumHydratedMedia
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * `ViewerSource.Album` projection: reactive hydrated items (`album_media_item` ∪
 * `pending_album_addition`) sorted in the album's configured order, alongside [unownedMediaIds]
 * for shared-album items belonging to other users.
 */
class AlbumProjectionSource(
    albumId: String,
    albumRepository: AlbumRepository,
    scope: CoroutineScope,
    dispatchers: AppDispatchers,
) : TimelineProjectionSource {

    private val _unownedMediaIds = MutableStateFlow<Set<String>>(emptySet())
    override val unownedMediaIds: StateFlow<Set<String>> = _unownedMediaIds.asStateFlow()

    override val state: StateFlow<TimelineProjectionState> = albumRepository
        .observeAlbumMedia(albumId)
        .map<AlbumHydratedMedia, TimelineProjectionState> { hydrated ->
            _unownedMediaIds.value = hydrated.unownedMediaIds
            TimelineProjectionState.Loaded(hydrated.items)
        }
        .flowOn(dispatchers.io)
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MS),
            initialValue = TimelineProjectionState.Loading,
        )

    private companion object {
        const val SUBSCRIPTION_TIMEOUT_MS = 5_000L
    }
}
