package dev.ruurd.photos.features.albums

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.domain.model.AddMediaToAlbumOutcome
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.CreateAlbumOutcome
import dev.ruurd.photos.domain.repository.AlbumRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@Immutable
data class AlbumPickerUiState(
    /** Editable albums after the selected filter and search query, in `Last modified` order. */
    val albums: ImmutableList<AlbumSummary> = persistentListOf(),
    /** All editable albums, used by the collapsed selection-sheet strip. */
    val editableAlbums: ImmutableList<AlbumSummary> = persistentListOf(),
    val selectedFilter: AlbumFilter = AlbumFilter.ALL,
    val query: String = "",
    /** Album ids that already contain all of the media ids passed to [AlbumPickerViewModel.prepare]. */
    val containingAlbumIds: Set<String> = emptySet(),
    val isOnline: Boolean = true,
    val serverUrl: String = "",
)

/**
 * Shared by the selection chrome, the album detail screen, and the viewer so every entry point
 * offers the same editable albums and the same add/create behaviour.
 */
class AlbumPickerViewModel(
    private val albumRepository: AlbumRepository,
    serverUrlFlow: StateFlow<String> = MutableStateFlow(""),
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    currentUserIdFlow: StateFlow<Int?> = MutableStateFlow(null),
) : ViewModel() {

    private val filter = MutableStateFlow(AlbumFilter.ALL)
    private val query = MutableStateFlow("")
    private val containingAlbumIds = MutableStateFlow<Set<String>>(emptySet())
    private var prepareJob: Job? = null

    private val viewControls = combine(filter, query) { selected, text -> selected to text }

    private val environment = combine(
        containingAlbumIds,
        isOnlineFlow,
        currentUserIdFlow,
        serverUrlFlow,
    ) { containing, isOnline, currentUserId, serverUrl ->
        PickerEnvironment(containing, isOnline, currentUserId, serverUrl)
    }

    val uiState: StateFlow<AlbumPickerUiState> = combine(
        albumRepository.observeAlbums(),
        viewControls,
        environment,
    ) { albums, controls, env ->
        val editable = albums.filter { it.canEdit }
        AlbumPickerUiState(
            albums = filterAndSearchAlbums(
                albums = editable,
                filter = controls.first,
                query = controls.second,
                currentUserId = env.currentUserId,
            ).toPersistentList(),
            editableAlbums = editable.toPersistentList(),
            selectedFilter = controls.first,
            query = controls.second,
            containingAlbumIds = env.containingAlbumIds,
            isOnline = env.isOnline,
            serverUrl = env.serverUrl,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlbumPickerUiState())

    fun setFilter(value: AlbumFilter) {
        filter.value = value
    }

    fun onQueryChanged(value: String) {
        query.value = value
    }

    /** Resolves which albums already contain all of [mediaIds]; call when the sheet opens. */
    fun prepare(mediaIds: List<String>) {
        // The sheet outlives its openings (session-scoped ViewModel), so start each one clean.
        prepareJob?.cancel()
        filter.value = AlbumFilter.ALL
        query.value = ""
        containingAlbumIds.value = emptySet()
        if (mediaIds.isEmpty()) return
        prepareJob = viewModelScope.launch {
            containingAlbumIds.value = try {
                albumRepository.albumIdsContaining(mediaIds)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptySet()
            }
        }
    }

    suspend fun addToAlbum(
        albumId: String,
        mediaIds: List<String>,
    ): Result<AddMediaToAlbumOutcome> = if (!isOnlineFlow.value) {
        Result.failure(IllegalStateException("Connect to the internet to add items to an album."))
    } else {
        albumRepository.addMediaToAlbum(albumId = albumId, mediaIds = mediaIds)
    }

    suspend fun createAlbum(
        name: String,
        description: String?,
        isPublic: Boolean,
        mediaIds: List<String>,
    ): Result<CreateAlbumOutcome> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Album name cannot be blank"))
        }
        if (!isOnlineFlow.value) {
            return Result.failure(IllegalStateException("Connect to the internet to create an album."))
        }
        return albumRepository.createAlbum(
            name = trimmed,
            description = description?.trim()?.ifEmpty { null },
            isPublic = isPublic,
            mediaIds = mediaIds,
        )
    }

    private data class PickerEnvironment(
        val containingAlbumIds: Set<String>,
        val isOnline: Boolean,
        val currentUserId: Int?,
        val serverUrl: String,
    )
}

internal fun albumAddedMessage(outcome: AddMediaToAlbumOutcome): String = when {
    outcome.queuedLocalCount > 0 -> {
        val noun = if (outcome.queuedLocalCount == 1) "local item" else "local items"
        "Added to album (backing up ${outcome.queuedLocalCount} $noun)"
    }

    outcome.addedCloudCount == 0 -> "Already in album"

    else -> "Added to album"
}

/**
 * The picker's entry points, hoisted next to its state so the shared instance can reach the sheet
 * through several composables without forwarding the ViewModel (compose-lints forbids that).
 */
@Stable
class AlbumPickerActions(
    val prepare: (mediaIds: List<String>) -> Unit,
    val setFilter: (filter: AlbumFilter) -> Unit,
    val onQueryChanged: (query: String) -> Unit,
    val addToAlbum: suspend (albumId: String, mediaIds: List<String>) -> Result<AddMediaToAlbumOutcome>,
    val createAlbum: suspend (
        name: String,
        description: String?,
        isPublic: Boolean,
        mediaIds: List<String>,
    ) -> Result<CreateAlbumOutcome>,
)

@Composable
fun rememberAlbumPickerActions(viewModel: AlbumPickerViewModel): AlbumPickerActions = remember(viewModel) {
    AlbumPickerActions(
        prepare = viewModel::prepare,
        setFilter = viewModel::setFilter,
        onQueryChanged = viewModel::onQueryChanged,
        addToAlbum = viewModel::addToAlbum,
        createAlbum = viewModel::createAlbum,
    )
}

internal fun albumCreatedMessage(outcome: CreateAlbumOutcome): String = if (outcome.queuedLocalCount > 0) {
    "Added to album (backing up ${outcome.queuedLocalCount} local items)"
} else {
    "Album created."
}
