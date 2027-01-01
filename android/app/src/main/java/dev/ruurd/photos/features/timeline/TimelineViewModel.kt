package dev.ruurd.photos.features.timeline

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaSelectionController
import dev.ruurd.photos.core.common.SelectionSummary
import dev.ruurd.photos.core.common.selectedAnalyzedCloudIdsOf
import dev.ruurd.photos.core.common.selectionSummaryOf
import dev.ruurd.photos.core.network.GridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.domain.model.DailyCardSummary
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.domain.model.uploadTileStates
import dev.ruurd.photos.domain.repository.DailyCardRepository
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.MediaSelectionUseCase
import dev.ruurd.photos.domain.usecase.ObserveTimelineUseCase
import dev.ruurd.photos.domain.usecase.TimelineLayoutParams
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TimelineUiState(
    val isLoading: Boolean = true,
    val layout: TimelineLayoutIndex = TimelineLayoutIndex(),
)

class TimelineViewModel(
    private val observeTimelineUseCase: ObserveTimelineUseCase,
    private val calculateTimelineLayoutUseCase: CalculateTimelineLayoutUseCase,
    private val dispatchers: AppDispatchers,
    isBootstrapping: Flow<Boolean>,
    uploadQueueStore: UploadQueueStore,
    val imageRevisions: StateFlow<ImmutableMap<String, Int>> = MutableStateFlow(persistentMapOf()),
    initialWidthPx: Int = 0,
    initialDensity: Float = 1f,
    private val selectionUseCase: MediaSelectionUseCase? = null,
    private val gridScalePreferencesSource: GridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
    private val dailyCardRepository: DailyCardRepository? = null,
) : ViewModel() {

    private val viewport = MutableStateFlow(
        if (initialWidthPx > 0 && initialDensity > 0f) {
            Viewport(widthPx = initialWidthPx, density = initialDensity)
        } else {
            Viewport()
        },
    )

    /** Multi-selection lives beside [uiState] for the same reason as [uploadStates]. */
    val selection = MediaSelectionController()

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<TimelineUiState> = isBootstrapping
        .flatMapLatest { bootstrapping ->
            if (bootstrapping) {
                flowOf(TimelineUiState(isLoading = true))
            } else {
                combine(
                    observeTimelineUseCase().distinctUntilChanged(),
                    viewport,
                    gridScalePreferencesSource.preferences
                        .map { it.gridScale(GridScaleViewer.TIMELINE) }
                        .distinctUntilChanged(),
                ) { media, viewport, gridScale ->
                    Triple(media, viewport, gridScale)
                }
                    // A pinch can queue several steps; superseded passes stop before laying out.
                    .mapLatest { (media, viewport, gridScale) ->
                        currentCoroutineContext().ensureActive()
                        if (viewport.widthPx <= 0) {
                            TimelineUiState(isLoading = true)
                        } else {
                            val layout = calculateTimelineLayoutUseCase(
                                media = media,
                                params = TimelineLayoutParams(
                                    containerWidthPx = viewport.widthPx,
                                    density = viewport.density,
                                    desiredRowHeightDp = CalculateTimelineLayoutUseCase.desiredRowHeightDp(
                                        viewport.widthPx / viewport.density,
                                        gridScale,
                                    ),
                                    gridScale = gridScale,
                                ),
                            )
                            currentCoroutineContext().ensureActive()
                            TimelineUiState(isLoading = false, layout = layout)
                        }
                    }
            }
        }
        .flowOn(dispatchers.default)
        .onEach { state ->
            // Selections outlive data changes; drop ids that left the grid. Building
            // `orderedMediaIds` here would allocate a whole-library list on every pinch step.
            if (!state.isLoading && selection.state.value.isSelectionMode) {
                selection.pruneTo(state.layout.itemOffsets.keys)
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TimelineUiState())

    /**
     * Upload progress per tile, kept out of [uiState] so a chunk acknowledgement never re-runs the
     * layout pass.
     */
    val uploadStates: StateFlow<ImmutableMap<String, UploadTileState>> = uploadQueueStore.observeAll()
        .map(::uploadTileStates)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentMapOf())

    /**
     * Daily cards live beside [uiState] so card loads or validation never re-run the timeline
     * layout pass.
     */
    val dailyCards: StateFlow<ImmutableList<DailyCardSummary>> =
        dailyCardRepository?.todayCards ?: MutableStateFlow(persistentListOf())

    fun ensureDailyCardsLoaded() {
        val repo = dailyCardRepository ?: return
        viewModelScope.launch {
            repo.ensureLoadedForDate()
            repo.validateTodayCardsIfOnline()
        }
    }

    fun refreshDailyCards() {
        val repo = dailyCardRepository ?: return
        viewModelScope.launch {
            repo.ensureLoadedForDate(forceRefresh = true)
            repo.validateTodayCardsIfOnline()
        }
    }

    suspend fun shareSelection(): Intent? = selectionUseCase?.share(selection.state.value.selectedIds.toList())

    /** Grid callbacks; the layout lives here so the composables never handle it for selection. */
    fun startSelection(mediaId: String) = selection.start(mediaId)

    fun extendSelectionTo(mediaId: String) = selection.extendTo(mediaId, uiState.value.layout)

    fun toggleSelection(mediaId: String) = selection.toggle(mediaId)

    fun selectAll() = selection.selectAll(uiState.value.layout)

    fun clearSelection() = selection.clear()

    /** Snapshot for the selection sheet; cheap enough to recompute whenever its chrome composes. */
    fun selectionSummary(): SelectionSummary = selectionSummaryOf(uiState.value.layout, selection.state.value.selectedIds)

    fun selectedAnalyzedCloudIds(): List<String> = selectedAnalyzedCloudIdsOf(
        layout = uiState.value.layout,
        selectedIds = selection.state.value.selectedIds,
    )

    fun backUpSelection() {
        val ids = selection.state.value.selectedIds.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch { selectionUseCase?.backUp(ids) }
    }

    /** Runs the delete and drops the selection; the sheet closes even when part of it was skipped. */
    suspend fun deleteSelection(mode: DeleteMode): Result<DeleteMediaUseCase.Outcome>? {
        val ids = selection.state.value.selectedIds.toList()
        if (ids.isEmpty()) return null
        val result = selectionUseCase?.delete(ids, mode)
        selection.clear()
        return result
    }

    fun onViewportChanged(widthPx: Int, density: Float) {
        if (widthPx <= 0 || density <= 0f) return
        val current = viewport.value
        if (current.widthPx != widthPx || current.density != density) {
            viewport.value = Viewport(widthPx, density)
        }
    }

    /** One pinch step: relayouts immediately, but keeps the disk write for [commitGridScale]. */
    fun previewGridScale(gridScale: TimelineGridScale) {
        if (gridScalePreferencesSource.preferences.value.gridScale(GridScaleViewer.TIMELINE) != gridScale) {
            gridScalePreferencesSource.previewGridScale(GridScaleViewer.TIMELINE, gridScale)
        }
    }

    /** The pinch settled; persist the scale the user stopped on. */
    fun commitGridScale(gridScale: TimelineGridScale) {
        viewModelScope.launch {
            gridScalePreferencesSource.commitGridScale(GridScaleViewer.TIMELINE, gridScale)
        }
    }

    private data class Viewport(val widthPx: Int = 0, val density: Float = 1f)
}
