package dev.ruurd.photos.features.albums

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.CreateAlbumOutcome
import dev.ruurd.photos.domain.repository.AlbumRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException

@Immutable
data class AlbumsUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val albums: ImmutableList<AlbumSummary> = persistentListOf(),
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
) : ViewModel() {

    private val sortSpec = MutableStateFlow(AlbumSortField.UpdatedAt to SortDirection.Desc)
    private val isRefreshing = MutableStateFlow(false)
    private val isOfflineNotice = MutableStateFlow(false)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val albumsFlow = sortSpec.flatMapLatest { (field, dir) ->
        albumRepository.observeAlbums(sortField = field, sortDirection = dir)
    }

    val uiState: StateFlow<AlbumsUiState> = combine(
        albumsFlow,
        sortSpec,
        serverUrlFlow,
        isOnlineFlow,
        combine(isRefreshing, isOfflineNotice) { refreshing, offline -> refreshing to offline },
    ) { albums, (field, dir), serverUrl, isOnline, (refreshing, offlineNotice) ->
        AlbumsUiState(
            isLoading = false,
            isRefreshing = refreshing,
            albums = albums.toPersistentList(),
            sortField = field,
            sortDirection = dir,
            serverUrl = serverUrl,
            isOnline = isOnline,
            isOfflineNotice = offlineNotice,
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
}
