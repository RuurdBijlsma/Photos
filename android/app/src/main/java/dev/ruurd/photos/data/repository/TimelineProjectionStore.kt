package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Shared Stage 2 timeline projection store across TimelineViewModel and MediaViewerViewModel.
 */
class TimelineProjectionStore(
    private val mediaRepository: MediaRepository,
    private val scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
) : TimelineProjectionSource {
    private val _state = MutableStateFlow<TimelineProjectionState>(TimelineProjectionState.Loading)
    override val state: StateFlow<TimelineProjectionState> = _state.asStateFlow()

    override val itemIds: StateFlow<Set<String>> = _state
        .map { current ->
            when (current) {
                TimelineProjectionState.Loading -> emptySet()

                is TimelineProjectionState.Loaded -> current.items.mapTo(
                    HashSet((current.items.size * 4) / 3 + 1),
                ) { it.id }
            }
        }
        .flowOn(dispatchers.default)
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(ITEM_IDS_SUBSCRIPTION_TIMEOUT_MS),
            initialValue = emptySet(),
        )

    private var job: Job? = null

    init {
        start()
    }

    override fun ensureStarted() = start()

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch(dispatchers.io) {
            mediaRepository.getTimelineStage2().collect { list ->
                _state.value = TimelineProjectionState.Loaded(list.toPersistentList())
            }
        }
    }

    /** Stops collection and resets to [TimelineProjectionState.Loading] without restarting. */
    fun reset() {
        job?.cancel()
        job = null
        _state.value = TimelineProjectionState.Loading
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private companion object {
        const val ITEM_IDS_SUBSCRIPTION_TIMEOUT_MS = 5_000L
    }
}
