package dev.ruurd.photos.features.cameras

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.network.CollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.CollectionViewScreen
import dev.ruurd.photos.core.network.InMemoryCollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.CameraSummary
import dev.ruurd.photos.domain.repository.CameraRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException

enum class CameraSortField(
    val label: String,
    val defaultDirection: SortDirection,
) {
    PHOTO_COUNT("Photo count", SortDirection.Desc),
    MAKE("Brand", SortDirection.Asc),
    MODEL("Model", SortDirection.Asc),
}

@Immutable
data class CamerasUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val cameras: ImmutableList<CameraSummary> = persistentListOf(),
    val filteredCameras: ImmutableList<CameraSummary> = persistentListOf(),
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val isListView: Boolean = false,
    val sortField: CameraSortField = CameraSortField.PHOTO_COUNT,
    val sortDirection: SortDirection = SortDirection.Desc,
    val errorMessage: String? = null,
    val isOnline: Boolean = true,
    val serverUrl: String = "",
)

@OptIn(FlowPreview::class)
class CamerasViewModel(
    private val cameraRepository: CameraRepository,
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    serverUrlFlow: StateFlow<String> = MutableStateFlow(""),
    mediaRefreshCoordinator: MediaRefreshCoordinator? = null,
    private val refreshDebounceMs: Long = REFRESH_DEBOUNCE_MS,
    private val collectionViewModePreferencesSource: CollectionViewModePreferencesSource =
        InMemoryCollectionViewModePreferencesSource(),
) : ViewModel() {

    private val rawCameras = MutableStateFlow<List<CameraSummary>>(emptyList())
    private val sortState = MutableStateFlow(CameraSortField.PHOTO_COUNT to SortDirection.Desc)
    private val searchQuery = MutableStateFlow("")
    private val isSearchActive = MutableStateFlow(false)
    private val isListView: Flow<Boolean> = collectionViewModePreferencesSource.preferences
        .map { it.isListView(CollectionViewScreen.CAMERAS) }
        .distinctUntilChanged()
    private val loadStatus = MutableStateFlow(LoadStatus())

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var hasLoadedOnce = false
    private var refreshPending = false
    private var pendingUserTriggered = false
    private var refreshDirty = false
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

    private val sortedCameras: Flow<ImmutableList<CameraSummary>> = combine(
        rawCameras,
        sortState,
    ) { cameras, (field, direction) ->
        sortCameras(cameras, field, direction)
    }

    private val viewControlsFlow = combine(
        searchQuery,
        isSearchActive,
        isListView,
    ) { query, searching, listView ->
        ViewControls(
            searchQuery = query,
            isSearchActive = searching,
            isListView = listView,
        )
    }

    private val statusAndEnvFlow = combine(
        sortState,
        loadStatus,
        isOnlineFlow,
        serverUrlFlow,
    ) { (field, direction), status, isOnline, serverUrl ->
        StatusAndEnv(
            sortField = field,
            sortDirection = direction,
            status = status,
            isOnline = isOnline,
            serverUrl = serverUrl,
        )
    }

    val uiState: StateFlow<CamerasUiState> = combine(
        sortedCameras,
        viewControlsFlow,
        statusAndEnvFlow,
    ) { cameras, controls, env ->
        CamerasUiState(
            isLoading = env.status.isLoading,
            isRefreshing = env.status.isRefreshing,
            cameras = cameras,
            filteredCameras = filterCameras(cameras, controls.searchQuery),
            searchQuery = controls.searchQuery,
            isSearchActive = controls.isSearchActive,
            isListView = controls.isListView,
            sortField = env.sortField,
            sortDirection = env.sortDirection,
            errorMessage = env.status.errorMessage,
            isOnline = env.isOnline,
            serverUrl = env.serverUrl,
        )
    }.stateIn(viewModelScope, uiSharingStarted, CamerasUiState())

    init {
        viewModelScope.launch {
            isOnlineFlow.collect { online ->
                if (online &&
                    (
                        !hasLoadedOnce ||
                            loadStatus.value.errorMessage != null ||
                            (refreshDirty && isUiActive.value)
                        )
                ) {
                    refreshInternal(userTriggered = false)
                } else if (!online && !hasLoadedOnce) {
                    loadStatus.value = LoadStatus(
                        isLoading = false,
                        isRefreshing = false,
                        errorMessage = "You're offline. Connect to load cameras.",
                    )
                }
            }
        }

        if (mediaRefreshCoordinator != null) {
            // Defer refreshes while CamerasRoute is buried in the back stack and skip
            // localCopiesRemoved (DEVICE_ONLY deletes never change server camera counts/covers).
            viewModelScope.launch {
                var wasActive = false
                isUiActive.collect { isActive ->
                    if (isActive && !wasActive && refreshDirty && hasLoadedOnce && isOnlineFlow.value) {
                        refreshInternal(userTriggered = false)
                    }
                    wasActive = isActive
                }
            }
            viewModelScope.launch {
                mediaRefreshCoordinator.cloudItemsChanges
                    .filter { !it.isEmpty }
                    .debounce(refreshDebounceMs)
                    .collect {
                        if (!hasLoadedOnce) return@collect
                        if (isUiActive.value && isOnlineFlow.value) {
                            refreshInternal(userTriggered = false)
                        } else {
                            refreshDirty = true
                        }
                    }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch { refreshInternal(userTriggered = true) }
    }

    fun setSortField(field: CameraSortField) {
        val (currentField, currentDirection) = sortState.value
        val nextDirection = if (field == currentField) {
            toggleDirection(currentDirection)
        } else {
            field.defaultDirection
        }
        sortState.value = field to nextDirection
    }

    fun setSort(field: CameraSortField, direction: SortDirection) {
        sortState.value = field to direction
    }

    fun toggleSortDirection() {
        val (field, direction) = sortState.value
        sortState.value = field to toggleDirection(direction)
    }

    fun openSearch() {
        isSearchActive.value = true
    }

    fun onSearchQueryChanged(query: String) {
        searchQuery.value = query
    }

    fun closeSearch() {
        isSearchActive.value = false
        searchQuery.value = ""
    }

    fun toggleViewMode() {
        val screen = CollectionViewScreen.CAMERAS
        val next = !collectionViewModePreferencesSource.preferences.value.isListView(screen)
        viewModelScope.launch { collectionViewModePreferencesSource.setListView(screen, next) }
    }

    private suspend fun refreshInternal(userTriggered: Boolean) {
        if (loadStatus.value.isRefreshing || (loadStatus.value.isLoading && hasLoadedOnce)) {
            refreshPending = true
            if (userTriggered) pendingUserTriggered = true
            return
        }
        if (!isOnlineFlow.value) {
            val message = "You're offline. Connect to load cameras."
            if (rawCameras.value.isEmpty()) {
                loadStatus.value = LoadStatus(
                    isLoading = false,
                    isRefreshing = false,
                    errorMessage = message,
                )
            } else if (userTriggered) {
                _messages.tryEmit(message)
            }
            return
        }

        var currentUserTriggered = userTriggered
        val showFullLoader = !hasLoadedOnce && rawCameras.value.isEmpty()
        loadStatus.value = LoadStatus(
            isLoading = showFullLoader,
            isRefreshing = !showFullLoader,
            errorMessage = null,
        )
        try {
            do {
                refreshPending = false
                pendingUserTriggered = false
                cameraRepository.getCameras().fold(
                    onSuccess = { list ->
                        hasLoadedOnce = true
                        refreshDirty = false
                        rawCameras.value = list
                        loadStatus.value = LoadStatus(
                            isLoading = false,
                            isRefreshing = false,
                            errorMessage = null,
                        )
                    },
                    onFailure = { error ->
                        val message = if (error is IOException) {
                            "Couldn't reach server. Check your connection and try again."
                        } else {
                            "Couldn't load cameras."
                        }
                        if (rawCameras.value.isEmpty()) {
                            loadStatus.value = LoadStatus(
                                isLoading = false,
                                isRefreshing = false,
                                errorMessage = message,
                            )
                        } else {
                            loadStatus.value = LoadStatus(
                                isLoading = false,
                                isRefreshing = false,
                                errorMessage = null,
                            )
                            if (currentUserTriggered) {
                                _messages.tryEmit(message)
                            }
                        }
                    },
                )
                currentUserTriggered = pendingUserTriggered
                if (refreshPending && isOnlineFlow.value) {
                    loadStatus.value = LoadStatus(
                        isLoading = false,
                        isRefreshing = true,
                        errorMessage = null,
                    )
                }
            } while (refreshPending && isOnlineFlow.value)
        } catch (e: CancellationException) {
            throw e
        } finally {
            refreshPending = false
            pendingUserTriggered = false
            if (loadStatus.value.isRefreshing) {
                loadStatus.value = loadStatus.value.copy(isRefreshing = false)
            }
        }
    }

    private data class LoadStatus(
        val isLoading: Boolean = true,
        val isRefreshing: Boolean = false,
        val errorMessage: String? = null,
    )

    private data class ViewControls(
        val searchQuery: String,
        val isSearchActive: Boolean,
        val isListView: Boolean,
    )

    private data class StatusAndEnv(
        val sortField: CameraSortField,
        val sortDirection: SortDirection,
        val status: LoadStatus,
        val isOnline: Boolean,
        val serverUrl: String,
    )

    companion object {
        const val REFRESH_DEBOUNCE_MS = 250L
    }
}

internal fun filterCameras(
    cameras: ImmutableList<CameraSummary>,
    query: String,
): ImmutableList<CameraSummary> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return cameras
    return cameras.filter { camera ->
        camera.model.contains(trimmed, ignoreCase = true) ||
            camera.make.contains(trimmed, ignoreCase = true)
    }.toPersistentList()
}

internal fun sortCameras(
    cameras: List<CameraSummary>,
    field: CameraSortField,
    direction: SortDirection,
): ImmutableList<CameraSummary> {
    if (cameras.isEmpty()) return persistentListOf()
    val comparator = when (field) {
        CameraSortField.PHOTO_COUNT -> {
            if (direction == SortDirection.Desc) {
                compareByDescending<CameraSummary> { it.photoCount }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.model }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.make }
            } else {
                compareBy<CameraSummary> { it.photoCount }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.model }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.make }
            }
        }

        CameraSortField.MAKE -> {
            if (direction == SortDirection.Desc) {
                compareByDescending<CameraSummary, String>(String.CASE_INSENSITIVE_ORDER) { it.make }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.model }
                    .thenByDescending { it.photoCount }
            } else {
                compareBy<CameraSummary, String>(String.CASE_INSENSITIVE_ORDER) { it.make }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.model }
                    .thenByDescending { it.photoCount }
            }
        }

        CameraSortField.MODEL -> {
            if (direction == SortDirection.Desc) {
                compareByDescending<CameraSummary, String>(String.CASE_INSENSITIVE_ORDER) { it.model }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.make }
                    .thenByDescending { it.photoCount }
            } else {
                compareBy<CameraSummary, String>(String.CASE_INSENSITIVE_ORDER) { it.model }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.make }
                    .thenByDescending { it.photoCount }
            }
        }
    }
    return cameras.sortedWith(comparator).toPersistentList()
}

private fun toggleDirection(direction: SortDirection): SortDirection = if (direction == SortDirection.Desc) {
    SortDirection.Asc
} else {
    SortDirection.Desc
}
