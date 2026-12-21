package dev.ruurd.photos.features.cameras

import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.MediaSelectionController
import dev.ruurd.photos.core.common.SelectionSummary
import dev.ruurd.photos.core.common.selectionSummaryOf
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.data.repository.RemoteTimelineProjectionSource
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
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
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
    dispatchers: AppDispatchers,
    private val selectionUseCase: MediaSelectionUseCase? = null,
    val imageRevisions: StateFlow<ImmutableMap<String, Int>> = MutableStateFlow(persistentMapOf()),
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    serverUrlFlow: StateFlow<String> = MutableStateFlow(""),
    initialWidthPx: Int = 0,
    initialDensity: Float = 1f,
    private val upsertRefreshDebounceMs: Long = UPSERT_REFRESH_DEBOUNCE_MS,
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
    private val cameraMeta = MutableStateFlow(make to model)
    private val isRefreshingState = MutableStateFlow(false)
    private val errorMessageState = MutableStateFlow<String?>(null)
    private val latestItems = MutableStateFlow<ImmutableList<TimelineMediaProjection>>(persistentListOf())

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var hasLoadedOnce = false
    private var refreshPending = false
    private var pendingUserTriggered = false

    val uiState: StateFlow<CameraDetailUiState> = combine(
        projectionSource.state,
        viewport,
        cameraMeta,
        combine(isRefreshingState, errorMessageState) { refreshing, error -> refreshing to error },
        combine(isOnlineFlow, serverUrlFlow) { online, url -> online to url },
    ) { projectionState, currentViewport, (resolvedMake, resolvedModel), (refreshing, error), (isOnline, serverUrl) ->
        Inputs(
            projectionState = projectionState,
            viewport = currentViewport,
            make = resolvedMake,
            model = resolvedModel,
            isRefreshing = refreshing,
            errorMessage = error,
            isOnline = isOnline,
            serverUrl = serverUrl,
        )
    }
        .mapLatest { inputs ->
            currentCoroutineContext().ensureActive()
            val loaded = inputs.projectionState as? TimelineProjectionState.Loaded
            val items = loaded?.items ?: persistentListOf()
            latestItems.value = items

            if (loaded == null || inputs.viewport.widthPx <= 0) {
                CameraDetailUiState(
                    isLoading = true,
                    isRefreshing = inputs.isRefreshing,
                    make = inputs.make,
                    model = inputs.model,
                    itemCount = items.size,
                    isOnline = inputs.isOnline,
                    serverUrl = inputs.serverUrl,
                    errorMessage = inputs.errorMessage,
                )
            } else {
                val layout = calculateTimelineLayoutUseCase(
                    media = items,
                    params = TimelineLayoutParams(
                        containerWidthPx = inputs.viewport.widthPx,
                        density = inputs.viewport.density,
                        desiredRowHeightDp = CalculateTimelineLayoutUseCase.desiredRowHeightDp(
                            inputs.viewport.widthPx / inputs.viewport.density,
                            TimelineGridScale.JUSTIFIED_SMALL,
                        ),
                        groupingMode = TimelineGroupingMode.BY_MONTH,
                        gridScale = TimelineGridScale.JUSTIFIED_SMALL,
                    ),
                )
                currentCoroutineContext().ensureActive()
                CameraDetailUiState(
                    isLoading = false,
                    isRefreshing = inputs.isRefreshing,
                    make = inputs.make,
                    model = inputs.model,
                    itemCount = items.size,
                    layout = layout,
                    isOnline = inputs.isOnline,
                    serverUrl = inputs.serverUrl,
                    errorMessage = inputs.errorMessage,
                )
            }
        }
        .flowOn(dispatchers.default)
        .onEach { state ->
            if (!state.isLoading && selection.state.value.isSelectionMode) {
                selection.pruneTo(state.layout.itemOffsets.keys)
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = CameraDetailUiState(make = make, model = model),
        )

    val uploadStates: StateFlow<ImmutableMap<String, UploadTileState>> = uploadQueueStore.observeAll()
        .map(::uploadTileStates)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentMapOf())

    init {
        viewModelScope.launch {
            isOnlineFlow.collect { online ->
                if (online && (!hasLoadedOnce || errorMessageState.value != null)) {
                    refreshInternal(userTriggered = false)
                } else if (!online && !hasLoadedOnce) {
                    errorMessageState.value = "You're offline. Connect to load this camera."
                    if (projectionSource.state.value !is TimelineProjectionState.Loaded) {
                        projectionSource.setItems(persistentListOf())
                    }
                }
            }
        }

        // Coalesce back-to-back upserts (e.g. DeleteMediaUseCase.undo invalidating + syncing)
        // into a single GET /api/camera/{make}/{model} refresh.
        viewModelScope.launch {
            mediaRefreshCoordinator.cloudItemsChanges
                .filter { it.upserted.isNotEmpty() }
                .debounce(upsertRefreshDebounceMs)
                .collect {
                    if (isOnlineFlow.value) {
                        refreshInternal(userTriggered = false)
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

    fun startSelection(mediaId: String) = selection.start(mediaId)

    fun extendSelectionTo(mediaId: String) = selection.extendTo(mediaId, uiState.value.layout)

    fun toggleSelection(mediaId: String) = selection.toggle(mediaId)

    fun selectAll() = selection.selectAll(uiState.value.layout)

    fun clearSelection() = selection.clear()

    fun selectionSummary(): SelectionSummary = selectionSummaryOf(
        layout = uiState.value.layout,
        selectedIds = selection.state.value.selectedIds,
    )

    suspend fun shareSelection(): Intent? {
        val selectedIds = selection.state.value.selectedIds
        if (selectedIds.isEmpty()) return null
        val byId = latestItems.value.associateBy { it.id }
        val selectedProjections = selectedIds.mapNotNull(byId::get)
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
                        errorMessageState.value = null
                        val info = response.camera
                        val nextMake = info?.make?.takeIf { it.isNotBlank() } ?: make
                        val nextModel = info?.model?.takeIf { it.isNotBlank() } ?: model
                        cameraMeta.value = nextMake to nextModel
                        projectionSource.hydrateAndSet(response.itemsList)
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

    private data class Inputs(
        val projectionState: TimelineProjectionState,
        val viewport: Viewport,
        val make: String,
        val model: String,
        val isRefreshing: Boolean,
        val errorMessage: String?,
        val isOnline: Boolean,
        val serverUrl: String,
    )

    companion object {
        const val UPSERT_REFRESH_DEBOUNCE_MS = 250L
    }
}
