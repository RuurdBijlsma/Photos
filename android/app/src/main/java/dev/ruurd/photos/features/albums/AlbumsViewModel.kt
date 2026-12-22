package dev.ruurd.photos.features.albums

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.network.CollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.CollectionViewScreen
import dev.ruurd.photos.core.network.InMemoryCollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.CreateAlbumOutcome
import dev.ruurd.photos.domain.model.DEFAULT_NEW_ALBUM_NAME
import dev.ruurd.photos.domain.repository.AlbumRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException

enum class AlbumFilter(val label: String) {
    ALL("All"),
    SHARED_WITH_ME("Shared with me"),
    MY_ALBUMS("My albums"),
}

@Immutable
data class AlbumsUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    /** All synced albums in the active sort order (used by the Collections carousel). */
    val albums: ImmutableList<AlbumSummary> = persistentListOf(),
    /** Albums after applying [selectedFilter] and local [searchQuery] on the overview screen. */
    val filteredAlbums: ImmutableList<AlbumSummary> = persistentListOf(),
    val selectedFilter: AlbumFilter = AlbumFilter.ALL,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val isListView: Boolean = false,
    val sortField: AlbumSortField = AlbumSortField.UpdatedAt,
    val sortDirection: SortDirection = SortDirection.Desc,
    val serverUrl: String = "",
    val isOnline: Boolean = true,
    val isOfflineNotice: Boolean = false,
)

class AlbumsViewModel(
    private val albumRepository: AlbumRepository,
    serverUrlFlow: StateFlow<String> = MutableStateFlow(""),
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    currentUserIdFlow: StateFlow<Int?> = MutableStateFlow(null),
    private val collectionViewModePreferencesSource: CollectionViewModePreferencesSource =
        InMemoryCollectionViewModePreferencesSource(),
) : ViewModel() {

    private val sortSpec = MutableStateFlow(AlbumSortField.UpdatedAt to SortDirection.Desc)
    private val selectedFilter = MutableStateFlow(AlbumFilter.ALL)
    private val searchQuery = MutableStateFlow("")
    private val isSearchActive = MutableStateFlow(false)
    private val isListView: Flow<Boolean> = collectionViewModePreferencesSource.preferences
        .map { it.isListView(CollectionViewScreen.ALBUMS) }
        .distinctUntilChanged()
    private val isRefreshing = MutableStateFlow(false)
    private val isOfflineNotice = MutableStateFlow(false)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val albumsFlow = sortSpec.flatMapLatest { (field, dir) ->
        albumRepository.observeAlbums(sortField = field, sortDirection = dir)
    }

    private val viewControlsFlow = combine(
        selectedFilter,
        searchQuery,
        isSearchActive,
        isListView,
    ) { filter, query, searching, listView ->
        ViewControls(
            filter = filter,
            searchQuery = query,
            isSearchActive = searching,
            isListView = listView,
        )
    }

    private val statusFlow = combine(
        sortSpec,
        isRefreshing,
        isOfflineNotice,
        isOnlineFlow,
    ) { sort, refreshing, offlineNotice, online ->
        StatusSnapshot(
            sortField = sort.first,
            sortDirection = sort.second,
            isRefreshing = refreshing,
            isOfflineNotice = offlineNotice,
            isOnline = online,
        )
    }

    val uiState: StateFlow<AlbumsUiState> = combine(
        albumsFlow,
        viewControlsFlow,
        statusFlow,
        serverUrlFlow,
        currentUserIdFlow,
    ) { albums, controls, status, serverUrl, currentUserId ->
        val filtered = filterAndSearchAlbums(
            albums = albums,
            filter = controls.filter,
            query = controls.searchQuery,
            currentUserId = currentUserId,
        )
        AlbumsUiState(
            isLoading = false,
            isRefreshing = status.isRefreshing,
            albums = albums.toPersistentList(),
            filteredAlbums = filtered.toPersistentList(),
            selectedFilter = controls.filter,
            searchQuery = controls.searchQuery,
            isSearchActive = controls.isSearchActive,
            isListView = controls.isListView,
            sortField = status.sortField,
            sortDirection = status.sortDirection,
            serverUrl = serverUrl,
            isOnline = status.isOnline,
            isOfflineNotice = status.isOfflineNotice,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlbumsUiState())

    init {
        viewModelScope.launch {
            isOnlineFlow
                .collect { online ->
                    if (online) {
                        syncNow()
                    } else {
                        isOfflineNotice.value = true
                    }
                }
        }
    }

    fun refresh() {
        viewModelScope.launch { syncNow(userTriggered = true) }
    }

    fun refreshIfOnline() {
        if (!isOnlineFlow.value) {
            isOfflineNotice.value = true
            return
        }
        viewModelScope.launch { syncNow(userTriggered = false) }
    }

    fun setSort(field: AlbumSortField, direction: SortDirection) {
        if (sortSpec.value == (field to direction)) return
        sortSpec.value = field to direction
        if (isOnlineFlow.value) {
            viewModelScope.launch { syncNow() }
        }
    }

    fun selectFilter(filter: AlbumFilter) {
        selectedFilter.value = filter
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
        val screen = CollectionViewScreen.ALBUMS
        val next = !collectionViewModePreferencesSource.preferences.value.isListView(screen)
        viewModelScope.launch { collectionViewModePreferencesSource.setListView(screen, next) }
    }

    suspend fun createInstantAlbum(): Result<CreateAlbumOutcome> = createAlbum(
        name = DEFAULT_NEW_ALBUM_NAME,
        description = null,
        isPublic = false,
    )

    suspend fun createAlbum(
        name: String,
        description: String?,
        isPublic: Boolean,
    ): Result<CreateAlbumOutcome> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Album name cannot be blank"))
        }
        return albumRepository.createAlbum(
            name = trimmed,
            description = description?.trim()?.ifEmpty { null },
            isPublic = isPublic,
        )
    }

    private suspend fun syncNow(userTriggered: Boolean = false) {
        if (!isOnlineFlow.value) {
            isOfflineNotice.value = true
            if (userTriggered) {
                _messages.tryEmit("You're offline. Showing cached albums.")
            }
            return
        }
        if (isRefreshing.value) return
        isRefreshing.value = true
        try {
            val (field, dir) = sortSpec.value
            val result = albumRepository.syncAlbums(sortField = field, sortDirection = dir)
            result.fold(
                onSuccess = {
                    isOfflineNotice.value = false
                },
                onFailure = { error ->
                    if (error is IOException || !isOnlineFlow.value) {
                        isOfflineNotice.value = true
                        if (userTriggered) {
                            _messages.tryEmit("Couldn't reach server. Showing cached albums.")
                        }
                    } else if (userTriggered) {
                        _messages.tryEmit("Couldn't refresh albums.")
                    }
                },
            )
        } finally {
            isRefreshing.value = false
        }
    }

    private data class ViewControls(
        val filter: AlbumFilter,
        val searchQuery: String,
        val isSearchActive: Boolean,
        val isListView: Boolean,
    )

    private data class StatusSnapshot(
        val sortField: AlbumSortField,
        val sortDirection: SortDirection,
        val isRefreshing: Boolean,
        val isOfflineNotice: Boolean,
        val isOnline: Boolean,
    )
}

internal fun filterAndSearchAlbums(
    albums: List<AlbumSummary>,
    filter: AlbumFilter,
    query: String,
    currentUserId: Int?,
): List<AlbumSummary> {
    val byFilter = when (filter) {
        AlbumFilter.ALL -> albums

        AlbumFilter.SHARED_WITH_ME -> albums.filter { album ->
            when (album.userRole) {
                AlbumRole.Contributor, AlbumRole.Viewer -> true
                AlbumRole.Owner -> false
                null -> currentUserId != null && album.ownerId != currentUserId
            }
        }

        AlbumFilter.MY_ALBUMS -> albums.filter { album ->
            when (album.userRole) {
                AlbumRole.Owner -> true
                AlbumRole.Contributor, AlbumRole.Viewer -> false
                null -> currentUserId != null && album.ownerId == currentUserId
            }
        }
    }

    val trimmedQuery = query.trim()
    if (trimmedQuery.isEmpty()) return byFilter

    return byFilter.filter { album ->
        album.name.contains(trimmedQuery, ignoreCase = true) ||
            album.description?.contains(trimmedQuery, ignoreCase = true) == true
    }
}
