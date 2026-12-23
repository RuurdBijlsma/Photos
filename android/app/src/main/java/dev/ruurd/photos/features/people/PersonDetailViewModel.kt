package dev.ruurd.photos.features.people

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
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.network.GridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.data.repository.RemoteTimelineProjectionSource
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.PersonMedia
import dev.ruurd.photos.domain.model.PersonNotFoundException
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.domain.model.uploadTileStates
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.PeopleRepository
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

sealed interface PersonDetailEvent {
    data class ShowMessage(val message: String) : PersonDetailEvent

    /** The current person was merged away; replace the route with the survivor. */
    data class RedirectToPerson(val personId: String) : PersonDetailEvent

    /** Unmerge succeeded; navigate to the People overview once. */
    data object NavigateToPeople : PersonDetailEvent
}

@Immutable
data class PersonDetailUiState(
    val person: Person? = null,
    val hydratedItems: ImmutableList<TimelineMediaProjection> = persistentListOf(),
    val layout: TimelineLayoutIndex = TimelineLayoutIndex(),
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isOfflineNotice: Boolean = false,
    val personMissing: Boolean = false,
    val errorMessage: String? = null,
    val isOnline: Boolean = true,
    val serverUrl: String = "",
    val isUpdatingCover: Boolean = false,
    val isUpdatingName: Boolean = false,
    val isUnmerging: Boolean = false,
    val unmergeError: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class PersonDetailViewModel(
    private val personId: String,
    private val peopleRepository: PeopleRepository,
    mediaRepository: MediaRepository,
    mediaRefreshCoordinator: MediaRefreshCoordinator,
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

    private val editController = PeopleEditController(
        peopleRepository = peopleRepository,
        scope = viewModelScope,
    )
    val editState: StateFlow<PeopleEditState> = editController.state

    private val _events = Channel<PersonDetailEvent>(Channel.BUFFERED)
    val events: Flow<PersonDetailEvent> = _events.receiveAsFlow()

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
            .map { it.gridScale(GridScaleViewer.PERSON) }
            .distinctUntilChanged(),
    ) { currentViewport, gridScale ->
        currentViewport to gridScale
    }

    private val personState = MutableStateFlow<Person?>(null)
    private val loadingState = MutableStateFlow(true)
    private val refreshingState = MutableStateFlow(false)
    private val offlineNoticeState = MutableStateFlow(false)
    private val personMissingState = MutableStateFlow(false)
    private val errorMessageState = MutableStateFlow<String?>(null)
    private val updatingCoverState = MutableStateFlow(false)
    private val unmergingState = MutableStateFlow(false)
    private val unmergeErrorState = MutableStateFlow<String?>(null)

    private val applyMutex = Mutex()
    private var lastAppliedMedia: PersonMedia? = null
    private var refreshGeneration = 0L
    private var activeRefreshGeneration = 0L
    private var unmergeNavigated = false

    private val layoutState: Flow<LayoutResult> = combine(
        projectionSource.state
            .filterIsInstance<TimelineProjectionState.Loaded>()
            .map { it.items }
            .distinctUntilChanged()
            .debounceAfterFirst(BACKGROUND_DEBOUNCE_MS),
        viewportWithGridScale,
    ) { items, viewportWithScale ->
        items to viewportWithScale
    }
        .mapLatest { (items, viewportWithScale) ->
            val (currentViewport, gridScale) = viewportWithScale
            currentCoroutineContext().ensureActive()
            if (currentViewport.widthPx <= 0) {
                LayoutResult(
                    items = items,
                    layout = TimelineLayoutIndex(gridScale = gridScale),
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
                LayoutResult(items = items, layout = layout)
            }
        }
        .flowOn(dispatchers.default)

    private val refreshStatus = combine(
        loadingState,
        refreshingState,
        offlineNoticeState,
        personMissingState,
        errorMessageState,
    ) { loading, refreshing, offlineNotice, missing, error ->
        RefreshStatus(
            isLoading = loading,
            isRefreshing = refreshing,
            isOfflineNotice = offlineNotice,
            personMissing = missing,
            errorMessage = error,
        )
    }

    private val mutationStatus = combine(
        updatingCoverState,
        unmergingState,
        unmergeErrorState,
    ) { cover, unmerging, unmergeError ->
        MutationStatus(
            isUpdatingCover = cover,
            isUnmerging = unmerging,
            unmergeError = unmergeError,
        )
    }

    private val uiInputs = combine(
        layoutState,
        personState,
        refreshStatus,
        mutationStatus,
        combine(isOnlineFlow, serverUrlFlow) { online, url -> online to url },
    ) { layoutResult, person, refresh, mutation, (online, url) ->
        PersonUiInputs(
            layoutResult = layoutResult,
            person = person,
            refresh = refresh,
            isUpdatingCover = mutation.isUpdatingCover,
            isUnmerging = mutation.isUnmerging,
            unmergeError = mutation.unmergeError,
            isOnline = online,
            serverUrl = url,
        )
    }

    val uiState: StateFlow<PersonDetailUiState> = combine(
        uiInputs,
        editController.state,
    ) { inputs, edit ->
        PersonDetailUiState(
            person = inputs.person,
            hydratedItems = inputs.layoutResult.items,
            layout = inputs.layoutResult.layout,
            isLoading = inputs.refresh.isLoading,
            isRefreshing = inputs.refresh.isRefreshing,
            isOfflineNotice = inputs.refresh.isOfflineNotice,
            personMissing = inputs.refresh.personMissing,
            errorMessage = inputs.refresh.errorMessage,
            isOnline = inputs.isOnline,
            serverUrl = inputs.serverUrl,
            isUpdatingCover = inputs.isUpdatingCover,
            isUpdatingName = edit.isSaving &&
                (edit.dialog is PeopleEditDialog.Name || edit.dialog is PeopleEditDialog.NameMerge),
            isUnmerging = inputs.isUnmerging,
            unmergeError = inputs.unmergeError,
        )
    }
        .onEach { state ->
            if (!state.isLoading && selection.state.value.isSelectionMode) {
                selection.pruneTo(state.layout.itemOffsets.keys)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PersonDetailUiState())

    val uploadStates: StateFlow<ImmutableMap<String, UploadTileState>> = uploadQueueStore.observeAll()
        .map(::uploadTileStates)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentMapOf())

    init {
        viewModelScope.launch {
            peopleRepository.invalidations.collect { invalidation ->
                if (invalidation.personId == personId) {
                    // Fence any pre-mutation refreshInternal so it cannot overwrite the newer
                    // cache state delivered by observePersonMedia.
                    refreshGeneration++
                }
            }
        }
        viewModelScope.launch {
            peopleRepository.observePersonMedia(personId).collect { media ->
                if (media != null) applyMedia(media)
            }
        }
        viewModelScope.launch {
            val cached = peopleRepository.personMedia.value[personId]
            if (cached != null) {
                applyMedia(cached)
                if (isOnlineFlow.value) {
                    refreshInternal(userTriggered = false)
                } else {
                    offlineNoticeState.value = true
                }
            } else if (isOnlineFlow.value) {
                refreshInternal(userTriggered = false)
            } else {
                handleOfflineWithoutCache(userTriggered = false)
            }
        }
        viewModelScope.launch {
            isOnlineFlow.drop(1).collect { online ->
                if (online) {
                    if (!personMissingState.value) refreshInternal(userTriggered = false)
                } else if (personState.value != null) {
                    offlineNoticeState.value = true
                }
            }
        }
        viewModelScope.launch {
            editController.events.collect { event ->
                when (event) {
                    is PeopleEditEvent.PersonMerged -> handlePersonMerged(event)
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
        if (gridScalePreferencesSource.preferences.value.gridScale(GridScaleViewer.PERSON) != gridScale) {
            gridScalePreferencesSource.previewGridScale(GridScaleViewer.PERSON, gridScale)
        }
    }

    /** The pinch settled; persist the scale the user stopped on. */
    fun commitGridScale(gridScale: TimelineGridScale) {
        viewModelScope.launch {
            gridScalePreferencesSource.commitGridScale(GridScaleViewer.PERSON, gridScale)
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

    fun requestRename() {
        val person = personState.value ?: return
        editController.requestRename(person)
    }

    fun onEditDraftChanged(value: String) = editController.onDraftChanged(value)

    fun onConfirmEdit() = editController.confirm()

    fun onDismissEdit() = editController.dismiss()

    fun onPickerSelected(person: Person) = editController.onPickerSelected(person)

    fun onRetryEditPeopleLoad() = editController.retryPeopleLoad()

    fun updateCover(clusterId: String) {
        val person = personState.value ?: return
        if (clusterId !in person.faceClusterIds) return
        if (clusterId == person.mainClusterId) return
        if (updatingCoverState.value || unmergingState.value) return
        if (!isOnlineFlow.value) {
            emitMessage(OFFLINE_COVER_MESSAGE)
            return
        }
        updatingCoverState.value = true
        viewModelScope.launch {
            try {
                peopleRepository.updatePersonCover(personId, clusterId).fold(
                    onSuccess = {
                        // The repository refreshes person media on success; the cache observer
                        // updates the header with the new main cluster.
                    },
                    onFailure = { emitMessage(COVER_UPDATE_ERROR) },
                )
            } finally {
                updatingCoverState.value = false
            }
        }
    }

    fun clearUnmergeError() {
        unmergeErrorState.value = null
    }

    fun unmerge() {
        val person = personState.value ?: return
        if (person.faceClusterIds.size <= 1) return
        if (unmergingState.value || unmergeNavigated) return
        if (!isOnlineFlow.value) {
            unmergeErrorState.value = OFFLINE_UNMERGE_MESSAGE
            return
        }
        unmergeErrorState.value = null
        unmergingState.value = true
        viewModelScope.launch {
            peopleRepository.unmergePerson(personId).fold(
                onSuccess = {
                    unmergingState.value = false
                    if (!unmergeNavigated) {
                        unmergeNavigated = true
                        _events.trySend(PersonDetailEvent.NavigateToPeople)
                    }
                },
                onFailure = {
                    unmergingState.value = false
                    unmergeErrorState.value = UNMERGE_ERROR
                },
            )
        }
    }

    private suspend fun refreshInternal(userTriggered: Boolean) {
        if (personMissingState.value) return
        if (!isOnlineFlow.value) {
            if (personState.value != null) {
                offlineNoticeState.value = true
                if (userTriggered) emitMessage("You're offline. Showing cached person.")
            } else {
                handleOfflineWithoutCache(userTriggered = userTriggered)
            }
            return
        }
        val generation = ++refreshGeneration
        activeRefreshGeneration = generation
        refreshingState.value = true
        if (personState.value == null) {
            loadingState.value = true
            errorMessageState.value = null
        }
        try {
            val result = try {
                peopleRepository.refreshPersonMedia(personId, force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (generation != refreshGeneration) return
            result.fold(
                onSuccess = { media ->
                    applyMedia(media, generation)
                    offlineNoticeState.value = false
                    errorMessageState.value = null
                },
                onFailure = { error -> handleRefreshFailure(error, generation, userTriggered) },
            )
        } finally {
            if (generation == activeRefreshGeneration) {
                refreshingState.value = false
            }
        }
    }

    private suspend fun applyMedia(media: PersonMedia, generation: Long? = null) {
        applyMutex.withLock {
            if (generation != null && generation != refreshGeneration) return
            val previous = lastAppliedMedia
            val personChanged = previous == null || previous.person != media.person
            val itemsChanged = previous == null ||
                (previous.items !== media.items && previous.items != media.items)
            if (!personChanged && !itemsChanged) return
            lastAppliedMedia = media
            personState.value = media.person
            personMissingState.value = false
            errorMessageState.value = null
            loadingState.value = false
            if (itemsChanged) {
                projectionSource.hydrateAndSet(media.items)
            }
        }
    }

    private suspend fun handleRefreshFailure(
        error: Throwable,
        generation: Long,
        userTriggered: Boolean,
    ) {
        if (error is CancellationException) return
        applyMutex.withLock {
            if (generation != refreshGeneration) return
            when {
                error is PersonNotFoundException -> {
                    unmergeNavigated = false
                    lastAppliedMedia = null
                    personMissingState.value = true
                    personState.value = null
                    loadingState.value = false
                    errorMessageState.value = null
                    offlineNoticeState.value = false
                    projectionSource.setItems(persistentListOf())
                }

                personState.value == null -> {
                    loadingState.value = false
                    errorMessageState.value = if (error is IOException) {
                        "Couldn't reach server. Check your connection and try again."
                    } else {
                        "Couldn't load person."
                    }
                    projectionSource.setItems(persistentListOf())
                }

                else -> {
                    if (error is IOException || !isOnlineFlow.value) {
                        offlineNoticeState.value = true
                    }
                    if (userTriggered) {
                        emitMessage(
                            if (error is IOException) {
                                "Couldn't reach server. Showing cached person."
                            } else {
                                "Couldn't refresh person."
                            },
                        )
                    }
                }
            }
        }
    }

    private suspend fun handleOfflineWithoutCache(userTriggered: Boolean) {
        applyMutex.withLock {
            if (personState.value != null) return
            loadingState.value = false
            errorMessageState.value = "You're offline. Connect to load this person."
            offlineNoticeState.value = false
            projectionSource.setItems(persistentListOf())
        }
        if (userTriggered) emitMessage("You're offline. Connect to load this person.")
    }

    private fun handlePersonMerged(event: PeopleEditEvent.PersonMerged) {
        when (personId) {
            event.targetId -> _events.trySend(PersonDetailEvent.RedirectToPerson(event.sourceId))
            event.sourceId -> emitMessage(event.confirmationMessage ?: "People merged.")
            else -> Unit
        }
    }

    private fun emitMessage(message: String) {
        _events.trySend(PersonDetailEvent.ShowMessage(message))
    }

    private data class Viewport(val widthPx: Int = 0, val density: Float = 1f)

    private data class LayoutResult(
        val items: ImmutableList<TimelineMediaProjection>,
        val layout: TimelineLayoutIndex,
    )

    private data class RefreshStatus(
        val isLoading: Boolean,
        val isRefreshing: Boolean,
        val isOfflineNotice: Boolean,
        val personMissing: Boolean,
        val errorMessage: String?,
    )

    private data class MutationStatus(
        val isUpdatingCover: Boolean,
        val isUnmerging: Boolean,
        val unmergeError: String?,
    )

    private data class PersonUiInputs(
        val layoutResult: LayoutResult,
        val person: Person?,
        val refresh: RefreshStatus,
        val isUpdatingCover: Boolean,
        val isUnmerging: Boolean,
        val unmergeError: String?,
        val isOnline: Boolean,
        val serverUrl: String,
    )

    private companion object {
        const val BACKGROUND_DEBOUNCE_MS = 150L
        const val OFFLINE_COVER_MESSAGE = "Connect to change the main photo."
        const val OFFLINE_UNMERGE_MESSAGE = "Connect to separate people."
        const val COVER_UPDATE_ERROR = "Couldn't update main photo"
        const val UNMERGE_ERROR = "Couldn't separate people"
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
