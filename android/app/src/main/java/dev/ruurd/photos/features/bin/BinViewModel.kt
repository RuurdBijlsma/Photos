package dev.ruurd.photos.features.bin

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.MediaSelectionController
import dev.ruurd.photos.core.network.GridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.data.repository.RemoteTimelineProjectionSource
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.repository.BinRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.domain.usecase.TimelineLayoutParams
import dev.ruurd.photos.features.deletion.permanentDeleteFailureMessage
import dev.ruurd.photos.features.deletion.restoreFailureMessage
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Immutable
data class BinUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val itemCount: Int = 0,
    val layout: TimelineLayoutIndex = TimelineLayoutIndex(),
    val isOnline: Boolean = true,
    val serverUrl: String = "",
    val allowFileDeletion: Boolean = false,
    val isMutating: Boolean = false,
    val errorMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class BinViewModel(
    private val binRepository: BinRepository,
    mediaRepository: MediaRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    remoteMediaHydrator: RemoteMediaHydrator,
    private val calculateTimelineLayoutUseCase: CalculateTimelineLayoutUseCase,
    private val dispatchers: AppDispatchers,
    val imageRevisions: StateFlow<ImmutableMap<String, Int>> = MutableStateFlow(persistentMapOf()),
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    serverUrlFlow: StateFlow<String> = MutableStateFlow(""),
    initialWidthPx: Int = 0,
    initialDensity: Float = 1f,
    private val gridScalePreferencesSource: GridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
) : ViewModel() {

    val projectionSource = RemoteTimelineProjectionSource(
        mediaRepository = mediaRepository,
        mediaRefreshCoordinator = mediaRefreshCoordinator,
        scope = viewModelScope,
        dispatchers = dispatchers,
        groupingMode = TimelineGroupingMode.FLAT,
        linkLocalCopies = false,
        removeOnCloudDelete = false,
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
            .map { it.gridScale(GridScaleViewer.BIN) }
            .distinctUntilChanged(),
    ) { currentViewport, gridScale ->
        currentViewport to gridScale
    }

    private val isRefreshingState = MutableStateFlow(false)
    private val isMutatingState = MutableStateFlow(false)
    private val errorMessageState = MutableStateFlow<String?>(null)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var hasLoadedOnce = false
    private var refreshPending = false
    private var pendingUserTriggered = false
    private var removedEventGeneration = 0L
    private var lastRemoteItems: List<SimpleTimelineItem>? = null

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
                        groupingMode = TimelineGroupingMode.FLAT,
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

    val uiState: StateFlow<BinUiState> = combine(
        layoutState,
        combine(isRefreshingState, isMutatingState, errorMessageState) { refreshing, mutating, error ->
            Triple(refreshing, mutating, error)
        },
        combine(isOnlineFlow, serverUrlFlow) { online, url -> online to url },
        binRepository.allowFileDeletion,
    ) { layoutResult, (refreshing, mutating, error), (isOnline, serverUrl), allowFileDeletion ->
        BinUiState(
            isLoading = layoutResult.isLoading,
            isRefreshing = refreshing,
            itemCount = layoutResult.itemCount,
            layout = layoutResult.layout,
            isOnline = isOnline,
            serverUrl = serverUrl,
            allowFileDeletion = allowFileDeletion,
            isMutating = mutating,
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
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = BinUiState(),
        )

    init {
        viewModelScope.launch {
            isOnlineFlow.collect { online ->
                if (online && (!hasLoadedOnce || errorMessageState.value != null)) {
                    refreshInternal(userTriggered = false)
                } else if (!online && !hasLoadedOnce) {
                    errorMessageState.value = "You're offline. Connect to load Bin."
                    if (projectionSource.state.value !is TimelineProjectionState.Loaded) {
                        lastRemoteItems = null
                        projectionSource.setItems(persistentListOf())
                    }
                }
            }
        }

        viewModelScope.launch {
            binRepository.removedBinCloudIds.collect { removedCloudIds ->
                if (removedCloudIds.isEmpty()) return@collect
                removedEventGeneration++
                lastRemoteItems = null
                val loaded = projectionSource.state.value as? TimelineProjectionState.Loaded
                    ?: return@collect
                val remaining = loaded.items.filterNot { it.cloudId in removedCloudIds }
                if (remaining.size != loaded.items.size) {
                    projectionSource.setItems(remaining.toImmutableList())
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
        if (gridScalePreferencesSource.preferences.value.gridScale(GridScaleViewer.BIN) != gridScale) {
            gridScalePreferencesSource.previewGridScale(GridScaleViewer.BIN, gridScale)
        }
    }

    /** The pinch settled; persist the scale the user stopped on. */
    fun commitGridScale(gridScale: TimelineGridScale) {
        viewModelScope.launch {
            gridScalePreferencesSource.commitGridScale(GridScaleViewer.BIN, gridScale)
        }
    }

    fun startSelection(mediaId: String) = selection.start(mediaId)

    fun extendSelectionTo(mediaId: String) = selection.extendTo(mediaId, uiState.value.layout)

    fun toggleSelection(mediaId: String) = selection.toggle(mediaId)

    fun selectAll() = selection.selectAll(uiState.value.layout)

    fun clearSelection() = selection.clear()

    suspend fun restoreSelection() {
        val cloudIds = selectedCloudIds()
        if (cloudIds.isEmpty() || !beginMutation()) return
        try {
            val result = binRepository.restore(cloudIds)
            if (result.isSuccess) {
                selection.clear()
                _messages.tryEmit(
                    if (cloudIds.size == 1) {
                        "Restored 1 item."
                    } else {
                        "Restored ${cloudIds.size} items."
                    },
                )
            } else {
                _messages.tryEmit(restoreFailureMessage(result.exceptionOrNull()))
            }
        } finally {
            isMutatingState.value = false
        }
    }

    suspend fun hardDeleteSelection() {
        val cloudIds = selectedCloudIds()
        if (cloudIds.isEmpty() || !beginMutation()) return
        try {
            val result = binRepository.hardDelete(cloudIds)
            if (result.isSuccess) {
                selection.clear()
                _messages.tryEmit(
                    if (cloudIds.size == 1) {
                        "Deleted 1 item permanently."
                    } else {
                        "Deleted ${cloudIds.size} items permanently."
                    },
                )
            } else {
                _messages.tryEmit(permanentDeleteFailureMessage(result.exceptionOrNull()))
            }
        } finally {
            isMutatingState.value = false
        }
    }

    suspend fun emptyBin() {
        val cloudIds = allCloudIds()
        if (cloudIds.isEmpty() || !beginMutation()) return
        try {
            val result = binRepository.hardDelete(cloudIds)
            if (result.isSuccess) {
                selection.clear()
                _messages.tryEmit("Bin emptied.")
            } else {
                _messages.tryEmit(permanentDeleteFailureMessage(result.exceptionOrNull()))
            }
        } finally {
            isMutatingState.value = false
        }
    }

    private fun beginMutation(): Boolean {
        if (isMutatingState.value) return false
        isMutatingState.value = true
        return true
    }

    private fun selectedCloudIds(): List<String> {
        val selectedIds = selection.state.value.selectedIds
        if (selectedIds.isEmpty()) return emptyList()
        val items = (projectionSource.state.value as? TimelineProjectionState.Loaded)?.items
            ?: return emptyList()
        return items.filter { it.id in selectedIds }.mapNotNull { it.cloudId }
    }

    private fun allCloudIds(): List<String> {
        val items = (projectionSource.state.value as? TimelineProjectionState.Loaded)?.items
            ?: return emptyList()
        return items.mapNotNull { it.cloudId }
    }

    private suspend fun refreshInternal(userTriggered: Boolean) {
        if (isRefreshingState.value) {
            refreshPending = true
            if (userTriggered) pendingUserTriggered = true
            return
        }
        if (!isOnlineFlow.value) {
            val message = "You're offline. Connect to refresh Bin."
            if (projectionSource.state.value !is TimelineProjectionState.Loaded) {
                errorMessageState.value = message
                lastRemoteItems = null
                projectionSource.setItems(persistentListOf())
            } else if (userTriggered) {
                _messages.tryEmit(message)
            }
            return
        }

        var currentUserTriggered = userTriggered
        isRefreshingState.value = true
        viewModelScope.launch { binRepository.refreshSystemStats() }
        try {
            do {
                refreshPending = false
                pendingUserTriggered = false
                val requestGeneration = removedEventGeneration
                binRepository.getTrashItems().fold(
                    onSuccess = { items ->
                        if (requestGeneration != removedEventGeneration) {
                            refreshPending = true
                            if (currentUserTriggered) pendingUserTriggered = true
                        } else {
                            hasLoadedOnce = true
                            errorMessageState.value = null
                            val previousRemoteItems = lastRemoteItems
                            val isLoaded = projectionSource.state.value is TimelineProjectionState.Loaded
                            val snapshot = withContext(dispatchers.default) {
                                if (isLoaded && previousRemoteItems == items) {
                                    null
                                } else {
                                    items.toList()
                                }
                            }
                            if (requestGeneration != removedEventGeneration) {
                                refreshPending = true
                                if (currentUserTriggered) pendingUserTriggered = true
                            } else if (snapshot != null) {
                                lastRemoteItems = snapshot
                                projectionSource.hydrateAndSet(items)
                            }
                        }
                    },
                    onFailure = { error ->
                        val message = if (error is IOException) {
                            "Couldn't reach server. Check your connection and try again."
                        } else {
                            "Couldn't load Bin."
                        }
                        if (projectionSource.state.value !is TimelineProjectionState.Loaded) {
                            errorMessageState.value = message
                            lastRemoteItems = null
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

    private data class Viewport(val widthPx: Int = 0, val density: Float = 1f)

    private data class LayoutResult(
        val isLoading: Boolean,
        val itemCount: Int,
        val layout: TimelineLayoutIndex,
    )
}
