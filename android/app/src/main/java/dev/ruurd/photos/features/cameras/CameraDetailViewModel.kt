package dev.ruurd.photos.features.cameras

import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.MediaSelectionController
import dev.ruurd.photos.core.common.SelectionSummary
import dev.ruurd.photos.core.common.selectedAnalyzedCloudIdsOf
import dev.ruurd.photos.core.common.selectionSummaryOf
import dev.ruurd.photos.core.network.GridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.data.repository.RemoteTimelineProjectionSource
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.domain.model.uploadTileStates
import dev.ruurd.photos.domain.repository.CameraRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.MediaSelectionUseCase
import dev.ruurd.photos.domain.usecase.TimelineLayoutParams
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Immutable
data class CameraDetailUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val make: String = "",
    val model: String = "",
    val itemCount: Int = 0,
    val layout: TimelineLayoutIndex = TimelineLayoutIndex(),
    val isOnline: Boolean = true,
    val serverUrl: String = "",
    val errorMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class CameraDetailViewModel(
    private val make: String,
    private val model: String,
    private val cameraRepository: CameraRepository,
    mediaRepository: MediaRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    remoteMediaHydrator: RemoteMediaHydrator,
    private val calculateTimelineLayoutUseCase: CalculateTimelineLayoutUseCase,
    uploadQueueStore: UploadQueueStore,
    private val dispatchers: AppDispatchers,
    private val selectionUseCase: MediaSelectionUseCase? = null,
    val imageRevisions: StateFlow<ImmutableMap<String, Int>> = MutableStateFlow(persistentMapOf()),
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    serverUrlFlow: StateFlow<String> = MutableStateFlow(""),
    initialWidthPx: Int = 0,
    initialDensity: Float = 1f,
    private val upsertRefreshDebounceMs: Long = UPSERT_REFRESH_DEBOUNCE_MS,
    private val gridScalePreferencesSource: GridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
) : ViewModel() {

    val projectionSource = RemoteTimelineProjectionSource(
        mediaRepository = mediaRepository,
        mediaRefreshCoordinator = mediaRefreshCoordinator,
        scope = viewModelScope,
        dispatchers = dispatchers,
        groupingMode = TimelineGroupingMode.BY_MONTH,
        linkLocalCopies = true,
        removeOnCloudDelete = true,
        hydrator = remoteMediaHydrator,
    )

    val selection = MediaSelectionController()

    private val viewport = MutableStateFlow(
        if (initialWidthPx > 0 && initialDensity > 0f) {
            Viewport(widthPx = initialWidthPx, density = initialDensity)
        } else {
            Viewport()
        },
    )

    private val viewportWithGridScale = combine(
        viewport,
        gridScalePreferencesSource.preferences
            .map { it.gridScale(GridScaleViewer.CAMERA) }
            .distinctUntilChanged(),
    ) { currentViewport, gridScale ->
        currentViewport to gridScale
    }

    private val cameraMeta = MutableStateFlow(make to model)
    private val isRefreshingState = MutableStateFlow(false)
    private val errorMessageState = MutableStateFlow<String?>(null)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var hasLoadedOnce = false
    private var refreshPending = false
    private var pendingUserTriggered = false
    private var refreshDirty = false
    private var fingerprintEpoch = 0L
    private var lastRemoteItems: List<SimpleTimelineItem>? = null
    private val isUiActive = MutableStateFlow(false)

    private val uiSharingStarted = SharingStarted { subscriptionCount ->
        channelFlow {
            launch {
                subscriptionCount.collect { count -> isUiActive.value = count > 0 }
            }
            SharingStarted.WhileSubscribed(5_000)
                .command(subscriptionCount)
                .collect(::send)
        }
    }

    // Keep layout computation isolated from refresh/connectivity/error flips so toggling spinners
    // never triggers redundant full-library layout passes.
    private val layoutState: Flow<LayoutResult> = combine(
        projectionSource.state,
        viewportWithGridScale,
    ) { projectionState, viewportWithScale -> projectionState to viewportWithScale }
        .mapLatest { (projectionState, viewportWithScale) ->
            val (currentViewport, gridScale) = viewportWithScale
            currentCoroutineContext().ensureActive()
            val loaded = projectionState as? TimelineProjectionState.Loaded
            val items = loaded?.items ?: persistentListOf()
            if (loaded == null || currentViewport.widthPx <= 0) {
                LayoutResult(
                    isLoading = true,
                    itemCount = items.size,
                    layout = TimelineLayoutIndex(),
                )
            } else {
                val layout = calculateTimelineLayoutUseCase(
                    media = items,
                    params = TimelineLayoutParams(
                        containerWidthPx = currentViewport.widthPx,
                        density = currentViewport.density,
                        desiredRowHeightDp = CalculateTimelineLayoutUseCase.desiredRowHeightDp(
                            currentViewport.widthPx / currentViewport.density,
                            gridScale,
                        ),
                        groupingMode = TimelineGroupingMode.BY_MONTH,
                        gridScale = gridScale,
                    ),
                )
                currentCoroutineContext().ensureActive()
                LayoutResult(
                    isLoading = false,
                    itemCount = items.size,
                    layout = layout,
                )
            }
        }
        .flowOn(dispatchers.default)

    val uiState: StateFlow<CameraDetailUiState> = combine(
        layoutState,
        cameraMeta,
        combine(isRefreshingState, errorMessageState) { refreshing, error -> refreshing to error },
        combine(isOnlineFlow, serverUrlFlow) { online, url -> online to url },
    ) { layoutResult, (resolvedMake, resolvedModel), (refreshing, error), (isOnline, serverUrl) ->
        CameraDetailUiState(
            isLoading = layoutResult.isLoading,
            isRefreshing = refreshing,
            make = resolvedMake,
            model = resolvedModel,
            itemCount = layoutResult.itemCount,
            layout = layoutResult.layout,
            isOnline = isOnline,
            serverUrl = serverUrl,
            errorMessage = error,
        )
    }
        .onEach { state ->
            if (!state.isLoading && selection.state.value.isSelectionMode) {
                selection.pruneTo(state.layout.itemOffsets.keys)
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = uiSharingStarted,
            initialValue = CameraDetailUiState(make = make, model = model),
        )

    val uploadStates: StateFlow<ImmutableMap<String, UploadTileState>> = uploadQueueStore.observeAll()
        .map(::uploadTileStates)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentMapOf())

    init {
        viewModelScope.launch {
            isOnlineFlow.collect { online ->
                if (online &&
                    (
                        !hasLoadedOnce ||
                            errorMessageState.value != null ||
                            (refreshDirty && isUiActive.value)
                        )
                ) {
                    refreshInternal(userTriggered = false)
                } else if (!online && !hasLoadedOnce) {
                    errorMessageState.value = "You're offline. Connect to load this camera."
                    if (projectionSource.state.value !is TimelineProjectionState.Loaded) {
                        clearRemoteFingerprint()
                        projectionSource.setItems(persistentListOf())
                    }
                }
            }
        }

        // Invalidate the remote-response fingerprint on local deletions or local-copy removals so
        // an undo or subsequent refresh returning the same server list still re-hydrates Room.
        viewModelScope.launch {
            mediaRefreshCoordinator.cloudItemsChanges
                .filter { it.deleted.isNotEmpty() }
                .collect { clearRemoteFingerprint() }
        }
        viewModelScope.launch {
            mediaRefreshCoordinator.localCopiesRemoved
                .filter { it.isNotEmpty() }
                .collect { clearRemoteFingerprint() }
        }

        viewModelScope.launch {
            var wasActive = false
            isUiActive.collect { isActive ->
                if (isActive && !wasActive && refreshDirty && isOnlineFlow.value) {
                    refreshInternal(userTriggered = false)
                }
                wasActive = isActive
            }
        }

        // Coalesce back-to-back upserts (e.g. DeleteMediaUseCase.undo invalidating + syncing)
        // into a single GET /api/camera/{make}/{model} refresh, deferring while off-screen.
        viewModelScope.launch {
            mediaRefreshCoordinator.cloudItemsChanges
                .filter { it.upserted.isNotEmpty() }
                .debounce(upsertRefreshDebounceMs)
                .collect {
                    if (isUiActive.value && isOnlineFlow.value) {
                        refreshInternal(userTriggered = false)
                    } else {
                        refreshDirty = true
                    }
                }
        }
    }

    fun refresh() {
        viewModelScope.launch { refreshInternal(userTriggered = true) }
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
        if (gridScalePreferencesSource.preferences.value.gridScale(GridScaleViewer.CAMERA) != gridScale) {
            gridScalePreferencesSource.previewGridScale(GridScaleViewer.CAMERA, gridScale)
        }
    }

    /** The pinch settled; persist the scale the user stopped on. */
    fun commitGridScale(gridScale: TimelineGridScale) {
        viewModelScope.launch {
            gridScalePreferencesSource.commitGridScale(GridScaleViewer.CAMERA, gridScale)
        }
    }

    fun startSelection(mediaId: String) = selection.start(mediaId)

    fun extendSelectionTo(mediaId: String) = selection.extendTo(mediaId, uiState.value.layout)

    fun toggleSelection(mediaId: String) = selection.toggle(mediaId)

    fun selectAll() = selection.selectAll(uiState.value.layout)

    fun clearSelection() = selection.clear()

    fun selectionSummary(): SelectionSummary = selectionSummaryOf(
        layout = uiState.value.layout,
        selectedIds = selection.state.value.selectedIds,
    )

    fun selectedAnalyzedCloudIds(): List<String> = selectedAnalyzedCloudIdsOf(
        layout = uiState.value.layout,
        selectedIds = selection.state.value.selectedIds,
    )

    suspend fun shareSelection(): Intent? {
        val selectedIds = selection.state.value.selectedIds
        if (selectedIds.isEmpty()) return null
        val items = (projectionSource.state.value as? TimelineProjectionState.Loaded)?.items
            ?: emptyList()
        val selectedProjections = items.filter { it.id in selectedIds }
        return if (selectedProjections.isNotEmpty()) {
            selectionUseCase?.shareProjections(selectedProjections)
        } else {
            selectionUseCase?.share(selectedIds.toList())
        }
    }

    fun backUpSelection() {
        val ids = selection.state.value.selectedIds.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch { selectionUseCase?.backUp(ids) }
    }

    suspend fun deleteSelection(mode: DeleteMode): Result<DeleteMediaUseCase.Outcome>? {
        val ids = selection.state.value.selectedIds.toList()
        if (ids.isEmpty()) return null
        val result = selectionUseCase?.delete(ids, mode)
        selection.clear()
        return result
    }

    private suspend fun refreshInternal(userTriggered: Boolean) {
        if (isRefreshingState.value) {
            refreshPending = true
            if (userTriggered) pendingUserTriggered = true
            return
        }
        if (!isOnlineFlow.value) {
            val message = "You're offline. Connect to refresh this camera."
            if (projectionSource.state.value !is TimelineProjectionState.Loaded) {
                errorMessageState.value = message
                clearRemoteFingerprint()
                projectionSource.setItems(persistentListOf())
            } else if (userTriggered) {
                _messages.tryEmit(message)
            }
            return
        }

        var currentUserTriggered = userTriggered
        isRefreshingState.value = true
        try {
            do {
                refreshPending = false
                pendingUserTriggered = false
                cameraRepository.getCameraPhotos(make, model).fold(
                    onSuccess = { response ->
                        hasLoadedOnce = true
                        refreshDirty = false
                        errorMessageState.value = null
                        val info = response.camera
                        val nextMake = info?.make?.takeIf { it.isNotBlank() } ?: make
                        val nextModel = info?.model?.takeIf { it.isNotBlank() } ?: model
                        cameraMeta.value = nextMake to nextModel
                        val nextItems = response.itemsList
                        val previousRemoteItems = lastRemoteItems
                        val compareEpoch = fingerprintEpoch
                        val isLoaded = projectionSource.state.value is TimelineProjectionState.Loaded
                        val snapshot = withContext(dispatchers.default) {
                            if (isLoaded && previousRemoteItems == nextItems) {
                                null
                            } else {
                                nextItems.toList()
                            }
                        }
                        val invalidatedDuringCompare = fingerprintEpoch != compareEpoch
                        val nextSnapshot = snapshot ?: if (invalidatedDuringCompare) {
                            withContext(dispatchers.default) { nextItems.toList() }
                        } else {
                            null
                        }
                        if (nextSnapshot != null) {
                            if (fingerprintEpoch == compareEpoch) {
                                lastRemoteItems = nextSnapshot
                            }
                            projectionSource.hydrateAndSet(nextItems)
                        }
                    },
                    onFailure = { error ->
                        val message = if (error is IOException) {
                            "Couldn't reach server. Check your connection and try again."
                        } else {
                            "Couldn't load camera photos."
                        }
                        if (projectionSource.state.value !is TimelineProjectionState.Loaded) {
                            // Unblock a process-death-restored ViewerSource.Camera instead of
                            // leaving it stuck in Loading forever.
                            errorMessageState.value = message
                            clearRemoteFingerprint()
                            projectionSource.setItems(persistentListOf())
                        } else if (currentUserTriggered) {
                            _messages.tryEmit(message)
                        }
                    },
                )
                currentUserTriggered = pendingUserTriggered
            } while (refreshPending && isOnlineFlow.value)
        } catch (e: CancellationException) {
            throw e
        } finally {
            refreshPending = false
            pendingUserTriggered = false
            isRefreshingState.value = false
        }
    }

    private fun clearRemoteFingerprint() {
        lastRemoteItems = null
        fingerprintEpoch++
    }

    private data class Viewport(val widthPx: Int = 0, val density: Float = 1f)

    private data class LayoutResult(
        val isLoading: Boolean,
        val itemCount: Int,
        val layout: TimelineLayoutIndex,
    )

    companion object {
        const val UPSERT_REFRESH_DEBOUNCE_MS = 250L
    }
}
