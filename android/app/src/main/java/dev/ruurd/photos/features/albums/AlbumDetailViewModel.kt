package dev.ruurd.photos.features.albums

import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaSelectionController
import dev.ruurd.photos.core.common.SelectionSummary
import dev.ruurd.photos.core.common.selectedAnalyzedCloudIdsOf
import dev.ruurd.photos.core.common.selectionSummaryOf
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.network.GridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.SmallUserDto
import dev.ruurd.photos.domain.model.AlbumAccessLostException
import dev.ruurd.photos.domain.model.AlbumCollaboratorInfo
import dev.ruurd.photos.domain.model.AlbumHydratedMedia
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.DEFAULT_NEW_ALBUM_NAME
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.domain.model.uploadTileStates
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.MediaSelectionUseCase
import dev.ruurd.photos.domain.usecase.TimelineLayoutParams
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

sealed interface AlbumDetailEvent {
    data class ShowMessage(val message: String) : AlbumDetailEvent
    data class NavigateBack(val message: String? = null) : AlbumDetailEvent

    /** The album isn't public yet; ask before sharing a link that wouldn't work. */
    data object ConfirmSharePublicLink : AlbumDetailEvent

    data class ShareLink(val url: String, val title: String) : AlbumDetailEvent
}

/** Public album link for a server address; null when the address isn't known yet. */
internal fun publicAlbumLink(baseUrl: String, albumId: String): String? {
    val base = baseUrl.trim().trimEnd('/')
    if (base.isBlank()) return null
    return "$base/album/$albumId"
}

@Immutable
data class AlbumDetailUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val album: AlbumSummary? = null,
    val collaborators: ImmutableList<AlbumCollaboratorInfo> = persistentListOf(),
    val layout: TimelineLayoutIndex = TimelineLayoutIndex(),
    val hydratedItems: ImmutableList<TimelineMediaProjection> = persistentListOf(),
    val unownedMediaIds: ImmutableSet<String> = persistentSetOf(),
    val pendingMediaIds: ImmutableSet<String> = persistentSetOf(),
    val isOnline: Boolean = true,
    val isOfflineNotice: Boolean = false,
    val serverUrl: String = "",
    val currentUserId: Int? = null,
    val isRemovingFromAlbum: Boolean = false,
) {
    val serverItemCount: Int
        get() = hydratedItems.count { it.cloudId != null && it.id !in pendingMediaIds }
}

@Immutable
data class AlbumTitleEditUiState(
    val isEditing: Boolean = false,
    val draftTitle: String = "",
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
)

@Immutable
data class AlbumReorderUiState(
    val isReordering: Boolean = false,
    val draftItems: ImmutableList<TimelineMediaProjection> = persistentListOf(),
    val excludedPendingCount: Int = 0,
    val isSaving: Boolean = false,
)

@Immutable
data class CollaboratorSheetUiState(
    val isLoadingUsers: Boolean = false,
    val candidateUsers: ImmutableList<SmallUserDto> = persistentListOf(),
    val isMutating: Boolean = false,
    val errorMessage: String? = null,
)

class AlbumDetailViewModel(
    private val albumId: String,
    private val albumRepository: AlbumRepository,
    private val timelineProjectionStore: TimelineProjectionSource,
    private val calculateTimelineLayoutUseCase: CalculateTimelineLayoutUseCase,
    uploadQueueStore: UploadQueueStore,
    dispatchers: AppDispatchers,
    private val selectionUseCase: MediaSelectionUseCase? = null,
    val imageRevisions: StateFlow<ImmutableMap<String, Int>> = MutableStateFlow(persistentMapOf()),
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    currentUserIdFlow: StateFlow<Int?> = MutableStateFlow(null),
    serverUrlFlow: StateFlow<String> = MutableStateFlow(""),
    initialWidthPx: Int = 0,
    initialDensity: Float = 1f,
    startEditingTitle: Boolean = false,
    private val gridScalePreferencesSource: GridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
) : ViewModel() {

    private val viewport = MutableStateFlow(
        if (initialWidthPx > 0 && initialDensity > 0f) {
            Viewport(widthPx = initialWidthPx, density = initialDensity)
        } else {
            Viewport()
        },
    )

    val selection = MediaSelectionController()

    private val viewportWithGridScale = combine(
        viewport,
        gridScalePreferencesSource.preferences
            .map { it.gridScale(GridScaleViewer.ALBUM) }
            .distinctUntilChanged(),
    ) { currentViewport, gridScale ->
        currentViewport to gridScale
    }

    private val collaboratorsState = MutableStateFlow<ImmutableList<AlbumCollaboratorInfo>>(
        persistentListOf(),
    )
    private val isRefreshingState = MutableStateFlow(false)
    private val isInitialRefreshPendingState = MutableStateFlow(isOnlineFlow.value)
    private val isOfflineNoticeState = MutableStateFlow(false)
    private val isRemovingFromAlbumState = MutableStateFlow(false)

    private val latestHydratedState = MutableStateFlow(AlbumHydratedMedia())

    private val _titleEditState = MutableStateFlow(
        AlbumTitleEditUiState(isEditing = startEditingTitle),
    )
    val titleEditState: StateFlow<AlbumTitleEditUiState> = _titleEditState.asStateFlow()

    private val _reorderState = MutableStateFlow(AlbumReorderUiState())
    val reorderState: StateFlow<AlbumReorderUiState> = _reorderState.asStateFlow()

    private val _isChangingSort = MutableStateFlow(false)
    val isChangingSort: StateFlow<Boolean> = _isChangingSort.asStateFlow()
    private var requestedSortMode: AlbumSort? = null

    private val _collaboratorSheetState = MutableStateFlow(CollaboratorSheetUiState())
    val collaboratorSheetState: StateFlow<CollaboratorSheetUiState> =
        _collaboratorSheetState.asStateFlow()

    private val _events = Channel<AlbumDetailEvent>(Channel.BUFFERED)
    val events: Flow<AlbumDetailEvent> = _events.receiveAsFlow()

    private val refreshActivityFlow = combine(
        isRefreshingState,
        isInitialRefreshPendingState,
    ) { refreshing, initialPending -> refreshing to initialPending }

    private val statusCombine = combine(
        refreshActivityFlow,
        isOfflineNoticeState,
        isRemovingFromAlbumState,
        collaboratorsState,
        isOnlineFlow,
    ) { (refreshing, initialPending), offlineNotice, removing, collaborators, isOnline ->
        StatusSnapshot(
            isRefreshing = refreshing,
            isInitialRefreshPending = initialPending,
            isOfflineNotice = offlineNotice,
            isRemoving = removing,
            collaborators = collaborators,
            isOnline = isOnline,
        )
    }

    private val userEnvCombine = combine(serverUrlFlow, currentUserIdFlow) { url, uid ->
        url to uid
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<AlbumDetailUiState> = combine(
        albumRepository.observeAlbum(albumId),
        albumRepository.observeAlbumMedia(albumId)
            .distinctUntilChanged()
            .debounceAfterFirst(BACKGROUND_DEBOUNCE_MS),
        viewportWithGridScale,
        statusCombine,
        userEnvCombine,
    ) { album, hydrated, (viewport, gridScale), status, (serverUrl, currentUserId) ->
        AlbumUiInputs(
            album = album,
            hydrated = hydrated,
            viewport = viewport,
            gridScale = gridScale,
            status = status,
            serverUrl = serverUrl,
            currentUserId = currentUserId,
        )
    }
        .mapLatest { inputs ->
            currentCoroutineContext().ensureActive()
            val album = inputs.album
            val hydrated = inputs.hydrated
            val viewport = inputs.viewport
            val gridScale = inputs.gridScale
            val status = inputs.status
            latestHydratedState.value = hydrated
            // The spinner clears when the re-sorted items arrive, not when the server call returns.
            if (requestedSortMode == hydrated.sortMode) {
                requestedSortMode = null
                _isChangingSort.value = false
            }
            // Use hydrated.sortMode (not album.sortMode) because observeAlbum emits immediately while
            // observeAlbumMedia is debounced, so album.sortMode can lead the re-sorted items.
            val groupingMode = groupingModeFor(hydrated.sortMode)

            if (viewport.widthPx <= 0) {
                AlbumDetailUiState(
                    isLoading = true,
                    isRefreshing = status.isRefreshing,
                    album = album,
                    collaborators = status.collaborators,
                    hydratedItems = hydrated.items,
                    unownedMediaIds = hydrated.unownedMediaIds.toPersistentSet(),
                    pendingMediaIds = hydrated.pendingMediaIds.toPersistentSet(),
                    isOnline = status.isOnline,
                    isOfflineNotice = status.isOfflineNotice,
                    serverUrl = inputs.serverUrl,
                    currentUserId = inputs.currentUserId,
                    isRemovingFromAlbum = status.isRemoving,
                )
            } else {
                val layout = calculateTimelineLayoutUseCase(
                    media = hydrated.items,
                    params = TimelineLayoutParams(
                        containerWidthPx = viewport.widthPx,
                        density = viewport.density,
                        desiredRowHeightDp = CalculateTimelineLayoutUseCase.desiredRowHeightDp(
                            viewport.widthPx / viewport.density,
                            gridScale,
                        ),
                        groupingMode = groupingMode,
                        gridScale = gridScale,
                    ),
                )
                currentCoroutineContext().ensureActive()
                AlbumDetailUiState(
                    isLoading = album == null && (status.isRefreshing || status.isInitialRefreshPending),
                    isRefreshing = status.isRefreshing,
                    album = album,
                    collaborators = status.collaborators,
                    layout = layout,
                    hydratedItems = hydrated.items,
                    unownedMediaIds = hydrated.unownedMediaIds.toPersistentSet(),
                    pendingMediaIds = hydrated.pendingMediaIds.toPersistentSet(),
                    isOnline = status.isOnline,
                    isOfflineNotice = status.isOfflineNotice,
                    serverUrl = inputs.serverUrl,
                    currentUserId = inputs.currentUserId,
                    isRemovingFromAlbum = status.isRemoving,
                )
            }
        }
        .flowOn(dispatchers.default)
        .onEach { state ->
            if (!state.isLoading && selection.state.value.isSelectionMode) {
                selection.pruneTo(state.layout.itemOffsets.keys)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlbumDetailUiState())

    val uploadStates: StateFlow<ImmutableMap<String, UploadTileState>> = uploadQueueStore.observeAll()
        .map(::uploadTileStates)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentMapOf())

    val libraryProjectionState: StateFlow<TimelineProjectionState> = timelineProjectionStore.state

    init {
        viewModelScope.launch {
            isOnlineFlow
                .collect { online ->
                    if (online) {
                        try {
                            refreshInternal()
                        } finally {
                            isInitialRefreshPendingState.value = false
                        }
                    } else {
                        isInitialRefreshPendingState.value = false
                        isOfflineNoticeState.value = true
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
        if (gridScalePreferencesSource.preferences.value.gridScale(GridScaleViewer.ALBUM) != gridScale) {
            gridScalePreferencesSource.previewGridScale(GridScaleViewer.ALBUM, gridScale)
        }
    }

    /** The pinch settled; persist the scale the user stopped on. */
    fun commitGridScale(gridScale: TimelineGridScale) {
        viewModelScope.launch {
            gridScalePreferencesSource.commitGridScale(GridScaleViewer.ALBUM, gridScale)
        }
    }

    fun startTitleEdit() {
        val album = uiState.value.album ?: return
        if (!album.isOwner || _reorderState.value.isReordering) return
        if (!isOnlineFlow.value) {
            _events.trySend(AlbumDetailEvent.ShowMessage("Connect to the internet to rename album."))
            return
        }
        selection.clear()
        val prefill = if (album.name == DEFAULT_NEW_ALBUM_NAME) "" else album.name
        _titleEditState.value = AlbumTitleEditUiState(
            isEditing = true,
            draftTitle = prefill,
            isSaving = false,
            errorMessage = null,
        )
    }

    fun onTitleDraftChanged(title: String) {
        _titleEditState.update { state ->
            if (!state.isEditing) state else state.copy(draftTitle = title, errorMessage = null)
        }
    }

    fun cancelTitleEdit() {
        if (_titleEditState.value.isSaving) return
        _titleEditState.value = AlbumTitleEditUiState(isEditing = false)
    }

    fun submitTitleEdit() {
        val current = _titleEditState.value
        if (!current.isEditing || current.isSaving) return
        val trimmed = current.draftTitle.trim()
        if (trimmed.isEmpty()) return

        if (trimmed == uiState.value.album?.name) {
            _titleEditState.value = AlbumTitleEditUiState(isEditing = false)
            return
        }
        if (!isOnlineFlow.value) {
            _titleEditState.update {
                it.copy(errorMessage = "Connect to the internet to save the title.")
            }
            return
        }

        _titleEditState.update { it.copy(isSaving = true, errorMessage = null) }
        viewModelScope.launch {
            albumRepository.updateAlbum(albumId = albumId, name = trimmed).fold(
                onSuccess = {
                    _titleEditState.value = AlbumTitleEditUiState(isEditing = false)
                },
                onFailure = { error ->
                    _titleEditState.update {
                        it.copy(
                            isSaving = false,
                            errorMessage = if (error is IOException) {
                                "Couldn't reach server."
                            } else {
                                error.message?.takeIf { msg -> msg.isNotBlank() }
                                    ?: "Couldn't update album title."
                            },
                        )
                    }
                },
            )
        }
    }

    fun startSelection(mediaId: String) {
        cancelTitleEdit()
        selection.start(mediaId)
    }

    fun extendSelectionTo(mediaId: String) = selection.extendTo(mediaId, uiState.value.layout)

    fun toggleSelection(mediaId: String) = selection.toggle(mediaId)

    fun selectAll() = selection.selectAll(uiState.value.layout)

    fun clearSelection() = selection.clear()

    fun selectionSummary(): SelectionSummary = selectionSummaryOf(
        layout = uiState.value.layout,
        selectedIds = selection.state.value.selectedIds,
        unownedIds = latestHydratedState.value.unownedMediaIds,
    )

    fun selectedAnalyzedCloudIds(): List<String> = selectedAnalyzedCloudIdsOf(
        layout = uiState.value.layout,
        selectedIds = selection.state.value.selectedIds,
        unownedIds = latestHydratedState.value.unownedMediaIds,
    )

    suspend fun shareSelection(): Intent? {
        val selectedIds = selection.state.value.selectedIds
        if (selectedIds.isEmpty()) return null
        val byId = latestHydratedState.value.items.associateBy { it.id }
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
        val unowned = latestHydratedState.value.unownedMediaIds
        val ownedIds = selection.state.value.selectedIds.filter { it !in unowned }
        if (ownedIds.isEmpty()) {
            selection.clear()
            return null
        }
        val result = selectionUseCase?.delete(ownedIds, mode)
        selection.clear()
        return result
    }

    fun removeSelectedFromAlbum() {
        val ids = selection.state.value.selectedIds.toList()
        if (ids.isEmpty() || isRemovingFromAlbumState.value) return
        if (!isOnlineFlow.value && ids.any { it !in latestHydratedState.value.pendingMediaIds }) {
            _events.trySend(AlbumDetailEvent.ShowMessage("Connect to the internet to remove items."))
            return
        }
        isRemovingFromAlbumState.value = true
        viewModelScope.launch {
            try {
                albumRepository.removeMediaFromAlbum(albumId, ids).fold(
                    onSuccess = {
                        selection.clear()
                        _events.trySend(
                            AlbumDetailEvent.ShowMessage(
                                if (ids.size == 1) {
                                    "Removed item from album."
                                } else {
                                    "Removed ${ids.size} items from album."
                                },
                            ),
                        )
                    },
                    onFailure = { err ->
                        val msg = if (err is IOException) {
                            "Couldn't reach server."
                        } else {
                            "Couldn't remove items from album."
                        }
                        _events.trySend(AlbumDetailEvent.ShowMessage(msg))
                    },
                )
            } finally {
                isRemovingFromAlbumState.value = false
            }
        }
    }

    fun ensureLibraryLoadedForPicker() {
        timelineProjectionStore.ensureStarted()
    }

    suspend fun addMediaToAlbum(mediaIds: List<String>): Result<Unit> {
        if (mediaIds.isEmpty()) return Result.success(Unit)
        val result = albumRepository.addMediaToAlbum(albumId, mediaIds)
        return result.fold(
            onSuccess = { outcome ->
                val message = when {
                    outcome.queuedLocalCount > 0 -> {
                        val noun = if (outcome.queuedLocalCount == 1) "local item" else "local items"
                        "Added to album (backing up ${outcome.queuedLocalCount} $noun)"
                    }

                    outcome.addedCloudCount > 0 -> {
                        val noun = if (outcome.addedCloudCount == 1) "item" else "items"
                        "Added ${outcome.addedCloudCount} $noun to album"
                    }

                    else -> "Added to album"
                }
                _events.trySend(AlbumDetailEvent.ShowMessage(message))
                Result.success(Unit)
            },
            onFailure = { err ->
                Result.failure(err)
            },
        )
    }

    fun changeSortMode(sortMode: AlbumSort) {
        if (!isOnlineFlow.value) {
            _events.trySend(AlbumDetailEvent.ShowMessage("Connect to the internet to change sort order."))
            return
        }
        if (latestHydratedState.value.sortMode == sortMode) return
        requestedSortMode = sortMode
        _isChangingSort.value = true
        viewModelScope.launch {
            albumRepository.changeSortMode(albumId, sortMode).onFailure {
                requestedSortMode = null
                _isChangingSort.value = false
                _events.trySend(AlbumDetailEvent.ShowMessage("Couldn't change sort order."))
            }
        }
    }

    fun enterReorderMode() {
        if (!isOnlineFlow.value) {
            _events.trySend(
                AlbumDetailEvent.ShowMessage("Connect to the internet to reorder items."),
            )
            return
        }
        val hydrated = latestHydratedState.value
        val serverItems = hydrated.items.filter {
            it.cloudId != null && it.id !in hydrated.pendingMediaIds
        }
        if (serverItems.size < 2) {
            _events.trySend(
                AlbumDetailEvent.ShowMessage("Need at least 2 uploaded items to reorder."),
            )
            return
        }
        cancelTitleEdit()
        selection.clear()
        _reorderState.value = AlbumReorderUiState(
            isReordering = true,
            draftItems = serverItems.toPersistentList(),
            excludedPendingCount = hydrated.items.size - serverItems.size,
        )
    }

    fun moveReorderItem(fromId: String, toId: String) {
        if (fromId == toId) return
        _reorderState.update { state ->
            if (!state.isReordering || state.isSaving) return@update state
            val fromIndex = state.draftItems.indexOfFirst { it.id == fromId }
            val toIndex = state.draftItems.indexOfFirst { it.id == toId }
            if (fromIndex < 0 || toIndex < 0 || fromIndex == toIndex) return@update state
            val mutable = state.draftItems.toMutableList()
            val moved = mutable.removeAt(fromIndex)
            mutable.add(toIndex, moved)
            state.copy(draftItems = mutable.toPersistentList())
        }
    }

    fun cancelReorder() {
        if (_reorderState.value.isSaving) return
        _reorderState.value = AlbumReorderUiState()
    }

    fun saveReorder() {
        val current = _reorderState.value
        if (!current.isReordering || current.isSaving) return
        if (!isOnlineFlow.value) {
            _events.trySend(AlbumDetailEvent.ShowMessage("Connect to the internet to save order."))
            return
        }
        val orderedCloudIds = current.draftItems.mapNotNull { it.cloudId }
        _reorderState.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            albumRepository.reorderMedia(albumId, orderedCloudIds).fold(
                onSuccess = {
                    _reorderState.value = AlbumReorderUiState()
                    _events.trySend(AlbumDetailEvent.ShowMessage("Album order saved."))
                },
                onFailure = {
                    _reorderState.update { it.copy(isSaving = false) }
                    _events.trySend(AlbumDetailEvent.ShowMessage("Couldn't save album order."))
                },
            )
        }
    }

    suspend fun updateAlbumDescription(description: String?): Result<Unit> {
        val currentDesc = uiState.value.album?.description
        val trimmedDesc = description?.trim().orEmpty()
        val descriptionPatch = when {
            trimmedDesc.isEmpty() && currentDesc != null -> PatchField.SetNull
            trimmedDesc.isEmpty() -> PatchField.Ignore
            trimmedDesc != currentDesc -> PatchField.Value(trimmedDesc)
            else -> PatchField.Ignore
        }
        if (descriptionPatch == PatchField.Ignore) {
            return Result.success(Unit)
        }
        return albumRepository.updateAlbum(
            albumId = albumId,
            description = descriptionPatch,
        ).map { }.onSuccess {
            _events.trySend(AlbumDetailEvent.ShowMessage("Description updated."))
        }
    }

    suspend fun setCover(cloudId: String?): Result<Unit> {
        val patch = if (cloudId == null) PatchField.SetNull else PatchField.Value(cloudId)
        return albumRepository.updateAlbum(
            albumId = albumId,
            thumbnailId = patch,
        ).map { }.onSuccess {
            _events.trySend(
                AlbumDetailEvent.ShowMessage(
                    if (cloudId == null) "Cover reset to automatic." else "Album cover updated.",
                ),
            )
        }
    }

    fun togglePublic(isPublic: Boolean) {
        if (!isOnlineFlow.value) {
            _events.trySend(
                AlbumDetailEvent.ShowMessage("Connect to the internet to change sharing."),
            )
            return
        }
        viewModelScope.launch {
            albumRepository.updateAlbum(albumId = albumId, isPublic = isPublic).fold(
                onSuccess = {
                    _events.trySend(
                        AlbumDetailEvent.ShowMessage(
                            if (isPublic) "Public link enabled." else "Public link disabled.",
                        ),
                    )
                },
                onFailure = {
                    _events.trySend(AlbumDetailEvent.ShowMessage("Couldn't update sharing."))
                },
            )
        }
    }

    /**
     * Shares the album's public link. When the album is private, emits
     * [AlbumDetailEvent.ConfirmSharePublicLink] first; the caller confirms by calling this again
     * with [confirmedMakePublic]. Sharing a link that 404s for the recipient would be worse than
     * asking.
     */
    fun sharePublicLink(confirmedMakePublic: Boolean = false) {
        val album = uiState.value.album ?: return
        val link = publicAlbumLink(uiState.value.serverUrl, album.id)
        if (link == null) {
            _events.trySend(AlbumDetailEvent.ShowMessage("Server address is unavailable."))
            return
        }
        if (album.isPublic) {
            _events.trySend(AlbumDetailEvent.ShareLink(link, album.name))
            return
        }
        if (!isOnlineFlow.value) {
            _events.trySend(
                AlbumDetailEvent.ShowMessage("Connect to the internet to enable the public link."),
            )
            return
        }
        if (!confirmedMakePublic) {
            _events.trySend(AlbumDetailEvent.ConfirmSharePublicLink)
            return
        }
        viewModelScope.launch {
            albumRepository.updateAlbum(albumId = albumId, isPublic = true).fold(
                onSuccess = { _events.trySend(AlbumDetailEvent.ShareLink(link, album.name)) },
                onFailure = {
                    _events.trySend(AlbumDetailEvent.ShowMessage("Couldn't enable the public link."))
                },
            )
        }
    }

    fun deleteAlbum() {
        if (!isOnlineFlow.value) {
            _events.trySend(AlbumDetailEvent.ShowMessage("Connect to the internet to delete album."))
            return
        }
        viewModelScope.launch {
            albumRepository.deleteAlbum(albumId).fold(
                onSuccess = {
                    _events.trySend(AlbumDetailEvent.NavigateBack("Album deleted."))
                },
                onFailure = {
                    _events.trySend(AlbumDetailEvent.ShowMessage("Couldn't delete album."))
                },
            )
        }
    }

    fun loadCandidateUsers() {
        if (!isOnlineFlow.value) {
            _collaboratorSheetState.update {
                it.copy(
                    isLoadingUsers = false,
                    errorMessage = "Connect to the internet to add people.",
                )
            }
            return
        }
        _collaboratorSheetState.update { it.copy(isLoadingUsers = true, errorMessage = null) }
        viewModelScope.launch {
            albumRepository.listUsers().fold(
                onSuccess = { users ->
                    val existingIds = collaboratorsState.value.mapTo(HashSet()) { it.userId }
                    uiState.value.album?.ownerId?.let(existingIds::add)
                    val candidates = users
                        .filter { it.id !in existingIds }
                        .sortedBy { it.name.lowercase() }
                        .toPersistentList()
                    _collaboratorSheetState.update {
                        it.copy(
                            isLoadingUsers = false,
                            candidateUsers = candidates,
                            errorMessage = null,
                        )
                    }
                },
                onFailure = {
                    _collaboratorSheetState.update {
                        it.copy(
                            isLoadingUsers = false,
                            errorMessage = "Couldn't load server users.",
                        )
                    }
                },
            )
        }
    }

    fun addCollaborator(userId: Int, role: AlbumRole) {
        if (role == AlbumRole.Owner || _collaboratorSheetState.value.isMutating) return
        _collaboratorSheetState.update { it.copy(isMutating = true, errorMessage = null) }
        viewModelScope.launch {
            try {
                albumRepository.addCollaborator(albumId, userId, role).fold(
                    onSuccess = {
                        refreshInternal()
                        _collaboratorSheetState.update { state ->
                            state.copy(
                                candidateUsers = state.candidateUsers
                                    .filterNot { it.id == userId }
                                    .toPersistentList(),
                            )
                        }
                        _events.trySend(AlbumDetailEvent.ShowMessage("Collaborator added."))
                    },
                    onFailure = {
                        _collaboratorSheetState.update {
                            it.copy(errorMessage = "Couldn't add collaborator.")
                        }
                    },
                )
            } finally {
                _collaboratorSheetState.update { it.copy(isMutating = false) }
            }
        }
    }

    fun updateCollaboratorRole(userId: Int, role: AlbumRole) {
        if (role == AlbumRole.Owner || _collaboratorSheetState.value.isMutating) return
        _collaboratorSheetState.update { it.copy(isMutating = true, errorMessage = null) }
        viewModelScope.launch {
            try {
                albumRepository.addCollaborator(albumId, userId, role).fold(
                    onSuccess = {
                        refreshInternal()
                        _events.trySend(AlbumDetailEvent.ShowMessage("Role updated."))
                    },
                    onFailure = {
                        _collaboratorSheetState.update {
                            it.copy(errorMessage = "Couldn't update role.")
                        }
                    },
                )
            } finally {
                _collaboratorSheetState.update { it.copy(isMutating = false) }
            }
        }
    }

    fun removeCollaborator(collaboratorId: Long, isSelf: Boolean) {
        if (_collaboratorSheetState.value.isMutating) return
        _collaboratorSheetState.update { it.copy(isMutating = true, errorMessage = null) }
        viewModelScope.launch {
            try {
                albumRepository.removeCollaborator(
                    albumId = albumId,
                    collaboratorId = collaboratorId,
                    isSelf = isSelf,
                ).fold(
                    onSuccess = {
                        if (isSelf) {
                            _events.trySend(AlbumDetailEvent.NavigateBack("Left album."))
                        } else {
                            refreshInternal()
                            _events.trySend(AlbumDetailEvent.ShowMessage("Collaborator removed."))
                        }
                    },
                    onFailure = {
                        _collaboratorSheetState.update {
                            it.copy(
                                errorMessage = if (isSelf) {
                                    "Couldn't leave album."
                                } else {
                                    "Couldn't remove collaborator."
                                },
                            )
                        }
                    },
                )
            } finally {
                _collaboratorSheetState.update { it.copy(isMutating = false) }
            }
        }
    }

    private suspend fun refreshInternal(userTriggered: Boolean = false) {
        if (!isOnlineFlow.value) {
            isOfflineNoticeState.value = true
            if (userTriggered) {
                _events.trySend(AlbumDetailEvent.ShowMessage("You're offline. Showing cached album."))
            }
            return
        }
        if (isRefreshingState.value) return
        isRefreshingState.value = true
        try {
            albumRepository.refreshAlbum(albumId).fold(
                onSuccess = { result ->
                    collaboratorsState.value = result.collaborators.toImmutableList()
                    isOfflineNoticeState.value = false
                },
                onFailure = { err ->
                    when {
                        err is AlbumAccessLostException -> {
                            _events.trySend(
                                AlbumDetailEvent.NavigateBack("Album is no longer available."),
                            )
                        }

                        err is IOException || !isOnlineFlow.value -> {
                            isOfflineNoticeState.value = true
                            if (userTriggered) {
                                _events.trySend(
                                    AlbumDetailEvent.ShowMessage(
                                        "Couldn't reach server. Showing cached album.",
                                    ),
                                )
                            }
                        }

                        userTriggered -> {
                            _events.trySend(AlbumDetailEvent.ShowMessage("Couldn't refresh album."))
                        }
                    }
                },
            )
        } finally {
            isRefreshingState.value = false
        }
    }

    private data class Viewport(val widthPx: Int = 0, val density: Float = 1f)

    private data class StatusSnapshot(
        val isRefreshing: Boolean,
        val isInitialRefreshPending: Boolean,
        val isOfflineNotice: Boolean,
        val isRemoving: Boolean,
        val collaborators: ImmutableList<AlbumCollaboratorInfo>,
        val isOnline: Boolean,
    )

    private data class AlbumUiInputs(
        val album: AlbumSummary?,
        val hydrated: AlbumHydratedMedia,
        val viewport: Viewport,
        val gridScale: TimelineGridScale,
        val status: StatusSnapshot,
        val serverUrl: String,
        val currentUserId: Int?,
    )

    companion object {
        private const val BACKGROUND_DEBOUNCE_MS = 150L

        fun groupingModeFor(sortMode: AlbumSort): TimelineGroupingMode = when (sortMode) {
            AlbumSort.DateAsc, AlbumSort.DateDesc -> TimelineGroupingMode.BY_MONTH
            AlbumSort.AddedAsc, AlbumSort.AddedDesc, AlbumSort.None -> TimelineGroupingMode.FLAT
        }
    }
}

private fun <T> Flow<T>.debounceAfterFirst(timeoutMs: Long): Flow<T> = channelFlow {
    var isFirst = true
    collectLatest { value ->
        if (isFirst) {
            isFirst = false
            send(value)
        } else {
            delay(timeoutMs)
            send(value)
        }
    }
}
