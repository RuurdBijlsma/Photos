package dev.ruurd.photos.domain.repository

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@Immutable
sealed interface TimelineProjectionState {
    data object Loading : TimelineProjectionState
    data class Loaded(
        val items: ImmutableList<TimelineMediaProjection>,
        val groupingMode: TimelineGroupingMode = TimelineGroupingMode.FLAT,
    ) : TimelineProjectionState
}

private val EMPTY_UNOWNED_MEDIA_IDS: StateFlow<Set<String>> = MutableStateFlow(emptySet())

/**
 * Shared Stage 2 timeline stream observed by both the timeline grid and the media viewer.
 * Starts in [TimelineProjectionState.Loading] so consumers never mistake an uninitialized store for
 * an empty library.
 */
interface TimelineProjectionSource {
    val state: StateFlow<TimelineProjectionState>

    /** Item IDs in [state] that belong to another user (e.g. shared-album items). */
    val unownedMediaIds: StateFlow<Set<String>>
        get() = EMPTY_UNOWNED_MEDIA_IDS

    /**
     * Optional shared `O(1)` lookup set of item IDs in [state], allowing multiple consumers to
     * share a single set allocation instead of each mapping the full projection independently.
     */
    val itemIds: StateFlow<Set<String>>?
        get() = null

    fun ensureStarted() {}
}
