package dev.ruurd.photos.features.search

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
import dev.ruurd.photos.core.network.SearchPreferencesSource
import dev.ruurd.photos.core.network.dto.SearchMediaType
import dev.ruurd.photos.core.network.dto.SearchSortBy
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.data.repository.RemoteTimelineProjectionSource
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.SearchException
import dev.ruurd.photos.domain.model.SearchFilterRanges
import dev.ruurd.photos.domain.model.SearchFilters
import dev.ruurd.photos.domain.model.SearchQueryRequest
import dev.ruurd.photos.domain.model.SearchSuggestionItem
import dev.ruurd.photos.domain.model.SearchSuggestionKind
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.domain.model.landingPeopleFrom
import dev.ruurd.photos.domain.model.uploadTileStates
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.PeopleRepository
import dev.ruurd.photos.domain.repository.SearchRepository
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
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.YearMonth

@Immutable
data class SearchSuggestionUiItem(
    val suggestion: SearchSuggestionItem,
    val personClusterId: String? = null,
)

enum class SearchContentState {
    IDLE,
    LOADING,
    RESULTS,
    EMPTY_RESULTS,
    OFFLINE,
    ERROR,
}

@Immutable
data class SearchUiState(
    val queryText: String = "",
    val activeQuery: String = "",
    val placeholderSuggestion: String? = null,
    val isSuggestionsFocused: Boolean = false,
    val suggestions: ImmutableList<SearchSuggestionUiItem> = persistentListOf(),
    val recentHistory: ImmutableList<String> = persistentListOf(),
    val landingPeople: ImmutableList<Person> = persistentListOf(),
    val filters: SearchFilters = SearchFilters(),
    val sortBy: SearchSortBy = SearchSortBy.Relevancy,
    val similarIds: ImmutableList<String> = persistentListOf(),
    val contentState: SearchContentState = SearchContentState.IDLE,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val hasSearched: Boolean = false,
    val isOnline: Boolean = true,
    val serverUrl: String = "",
    val errorMessage: String? = null,
    val layout: TimelineLayoutIndex = TimelineLayoutIndex(),
    val itemCount: Int = 0,
    val groupingMode: TimelineGroupingMode = TimelineGroupingMode.FLAT,
    val filterRanges: SearchFilterRanges? = null,
    val monthCounts: ImmutableMap<YearMonth, Int> = persistentMapOf(),
    val isFilterRangesLoading: Boolean = false,
    val filterRangesError: Boolean = false,
    val personClusterIds: ImmutableMap<String, String> = persistentMapOf(),
) {
    val isSimilarMode: Boolean get() = similarIds.isNotEmpty()
    val isFilterOnlyBrowse: Boolean
        get() = activeQuery.isBlank() && !isSimilarMode && filters.hasActiveFilters
    val effectiveSortBy: SearchSortBy
        get() = if (isFilterOnlyBrowse) SearchSortBy.Date else sortBy
}

sealed interface SearchEvent {
    data class OpenAlbum(val albumId: String) : SearchEvent
    data class OpenPerson(val personId: String) : SearchEvent
    data class OpenLocation(val locationKey: String) : SearchEvent
    data class ShowMessage(val message: String) : SearchEvent
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class SearchViewModel(
    private val searchRepository: SearchRepository,
    private val searchPreferencesSource: SearchPreferencesSource,
    mediaRepository: MediaRepository,
    mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val remoteMediaHydrator: RemoteMediaHydrator,
    private val calculateTimelineLayoutUseCase: CalculateTimelineLayoutUseCase,
    uploadQueueStore: UploadQueueStore,
    private val dispatchers: AppDispatchers,
    private val peopleRepository: PeopleRepository? = null,
    private val selectionUseCase: MediaSelectionUseCase? = null,
    val imageRevisions: StateFlow<ImmutableMap<String, Int>> = MutableStateFlow(persistentMapOf()),
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    serverUrlFlow: StateFlow<String> = MutableStateFlow(""),
    initialSimilarIds: List<String> = emptyList(),
    initialWidthPx: Int = 0,
    initialDensity: Float = 1f,
    private val pageSize: Int = SearchRepository.DEFAULT_SEARCH_LIMIT,
    private val suggestionDebounceMs: Long = SUGGESTION_DEBOUNCE_MS,
    private val gridScalePreferencesSource: GridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
) : ViewModel() {

    private val normalizedInitialSimilarIds: ImmutableList<String> = initialSimilarIds
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .take(SearchRepository.MAX_SIMILAR_SEED_IDS)
        .toImmutableList()

    private val initialSortBy = SearchSortBy.Relevancy
    private val initialGroupingMode = groupingModeFor(initialSortBy)

    val projectionSource = RemoteTimelineProjectionSource(
        mediaRepository = mediaRepository,
        mediaRefreshCoordinator = mediaRefreshCoordinator,
        scope = viewModelScope,
        dispatchers = dispatchers,
        groupingMode = initialGroupingMode,
        linkLocalCopies = true,
        removeOnCloudDelete = true,
        hydrator = remoteMediaHydrator,
    )

    val selection = MediaSelectionController()

    private val queryTextState = MutableStateFlow("")
    private val activeQueryState = MutableStateFlow("")
    private val isSuggestionsFocusedState = MutableStateFlow(false)
    private val suggestionsState = MutableStateFlow<ImmutableList<SearchSuggestionUiItem>>(persistentListOf())
    private val filtersState = MutableStateFlow(SearchFilters())
    private val sortByState = MutableStateFlow(initialSortBy)
    private val similarIdsState = MutableStateFlow(normalizedInitialSimilarIds)
    private val isLoadingState = MutableStateFlow(false)
    private val isRefreshingState = MutableStateFlow(false)
    private val isLoadingMoreState = MutableStateFlow(false)
    private val hasMoreState = MutableStateFlow(false)
    private val hasSearchedState = MutableStateFlow(false)
    private val errorMessageState = MutableStateFlow<String?>(null)
    private val isOfflineErrorState = MutableStateFlow(false)
    private val isFilterRangesLoadingState = MutableStateFlow(false)
    private val filterRangesErrorState = MutableStateFlow(false)
    private val personClusterIdsState = MutableStateFlow<ImmutableMap<String, String>>(persistentMapOf())

    private val _events = Channel<SearchEvent>(Channel.BUFFERED)
    val events: Flow<SearchEvent> = _events.receiveAsFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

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
            .map { it.gridScale(GridScaleViewer.SEARCH) }
            .distinctUntilChanged(),
    ) { currentViewport, gridScale ->
        currentViewport to gridScale
    }

    private var searchJob: Job? = null
    private var loadingIndicatorJob: Job? = null
    private var suggestionsJob: Job? = null
    private var placeholderRefreshAttempted = false
    private var initialSimilarSearchExecuted = false
    private var requestGeneration = 0L
    private var suggestionGeneration = 0L
    private var nextOffset = 0
    private var lastExecutedRequest: SearchQueryRequest? = null

    private val layoutState: Flow<LayoutResult> = combine(
        projectionSource.state
            .debounceAfterFirst(LAYOUT_DEBOUNCE_MS),
        viewportWithGridScale,
    ) { projectionState, viewportWithScale ->
        projectionState to viewportWithScale
    }
        .mapLatest { (projectionState, viewportWithScale) ->
            val (currentViewport, gridScale) = viewportWithScale
            currentCoroutineContext().ensureActive()
            val loaded = projectionState as? TimelineProjectionState.Loaded
            val items = loaded?.items ?: persistentListOf()
            val groupingMode = loaded?.groupingMode ?: groupingModeFor(sortByState.value)
            if (loaded == null || currentViewport.widthPx <= 0) {
                LayoutResult(
                    itemCount = items.size,
                    layout = TimelineLayoutIndex(gridScale = gridScale),
                    groupingMode = groupingMode,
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
                        groupingMode = groupingMode,
                        gridScale = gridScale,
                    ),
                )
                currentCoroutineContext().ensureActive()
                LayoutResult(
                    itemCount = items.size,
                    layout = layout,
                    groupingMode = groupingMode,
                )
            }
        }
        .flowOn(dispatchers.default)

    private val monthCountsFlow: Flow<ImmutableMap<YearMonth, Int>> =
        mediaRepository.getTimelineMonthCounts()
            .map { it.toImmutableMap() }
            .distinctUntilChanged()
            .flowOn(dispatchers.default)

    private val filterRangesMetaFlow = combine(
        searchRepository.filterRanges,
        monthCountsFlow,
        isFilterRangesLoadingState,
        filterRangesErrorState,
        personClusterIdsState,
    ) { ranges, monthCounts, loading, hasError, clusterIds ->
        FilterRangesMeta(
            filterRanges = ranges,
            monthCounts = monthCounts,
            isLoading = loading,
            hasError = hasError,
            personClusterIds = clusterIds,
        )
    }

    private val queryMetaFlow = combine(
        queryTextState,
        activeQueryState,
        searchPreferencesSource.placeholderSuggestion,
        isSuggestionsFocusedState,
        suggestionsState,
    ) { queryText, activeQuery, placeholder, focused, suggestions ->
        QueryMeta(
            queryText = queryText,
            activeQuery = activeQuery,
            placeholderSuggestion = placeholder,
            isSuggestionsFocused = focused,
            suggestions = suggestions,
        )
    }

    private val peopleFlow: Flow<ImmutableList<Person>> =
        peopleRepository?.people ?: MutableStateFlow<ImmutableList<Person>>(persistentListOf())

    private val filterAndSortFlow = combine(
        filtersState,
        sortByState,
        similarIdsState,
        searchPreferencesSource.history.map { it.take(MAX_RECENT_HISTORY_DISPLAY).toImmutableList() },
        peopleFlow,
    ) { filters, sortBy, similarIds, recentHistory, people ->
        FilterAndSort(
            filters = filters,
            sortBy = sortBy,
            similarIds = similarIds,
            recentHistory = recentHistory,
            people = people,
        )
    }

    private val statusFlow = combine(
        isLoadingState,
        isRefreshingState,
        isLoadingMoreState,
        hasMoreState,
        hasSearchedState,
    ) { loading, refreshing, loadingMore, hasMore, hasSearched ->
        LoadingStatus(
            isLoading = loading,
            isRefreshing = refreshing,
            isLoadingMore = loadingMore,
            hasMore = hasMore,
            hasSearched = hasSearched,
        )
    }

    private val errorAndNetworkFlow = combine(
        errorMessageState,
        isOfflineErrorState,
        isOnlineFlow,
        serverUrlFlow,
    ) { error, isOfflineError, isOnline, serverUrl ->
        ErrorAndNetwork(
            errorMessage = error,
            isOfflineError = isOfflineError,
            isOnline = isOnline,
            serverUrl = serverUrl,
        )
    }

    val uiState: StateFlow<SearchUiState> = combine(
        combine(queryMetaFlow, filterAndSortFlow, ::Pair),
        combine(statusFlow, errorAndNetworkFlow, ::Pair),
        combine(layoutState, filterRangesMetaFlow, ::Pair),
    ) { (queryMeta, filterAndSort), (status, errorAndNetwork), (layoutResult, rangesMeta) ->
        val contentState = resolveContentState(
            hasSearched = status.hasSearched,
            isLoading = status.isLoading,
            itemCount = layoutResult.itemCount,
            isOfflineError = errorAndNetwork.isOfflineError,
            errorMessage = errorAndNetwork.errorMessage,
        )
        SearchUiState(
            queryText = queryMeta.queryText,
            activeQuery = queryMeta.activeQuery,
            placeholderSuggestion = queryMeta.placeholderSuggestion,
            isSuggestionsFocused = queryMeta.isSuggestionsFocused,
            suggestions = queryMeta.suggestions,
            recentHistory = filterAndSort.recentHistory,
            landingPeople = landingPeopleFrom(filterAndSort.people),
            filters = filterAndSort.filters,
            sortBy = filterAndSort.sortBy,
            similarIds = filterAndSort.similarIds,
            contentState = contentState,
            isLoading = status.isLoading,
            isRefreshing = status.isRefreshing,
            isLoadingMore = status.isLoadingMore,
            hasMore = status.hasMore,
            hasSearched = status.hasSearched,
            isOnline = errorAndNetwork.isOnline,
            serverUrl = errorAndNetwork.serverUrl,
            errorMessage = errorAndNetwork.errorMessage,
            layout = layoutResult.layout,
            itemCount = layoutResult.itemCount,
            groupingMode = layoutResult.groupingMode,
            filterRanges = rangesMeta.filterRanges,
            monthCounts = rangesMeta.monthCounts,
            isFilterRangesLoading = rangesMeta.isLoading,
            filterRangesError = rangesMeta.hasError,
            personClusterIds = rangesMeta.personClusterIds,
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
            initialValue = SearchUiState(similarIds = normalizedInitialSimilarIds),
        )

    val uploadStates: StateFlow<ImmutableMap<String, UploadTileState>> = uploadQueueStore.observeAll()
        .map(::uploadTileStates)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentMapOf())

    init {
        // Observe debounced query text changes for live autocomplete suggestions only.
        // Never fires network work on init; only runs after the user types >= 2 characters while focused.
        viewModelScope.launch {
            combine(
                queryTextState.map { it.trim() }.distinctUntilChanged(),
                isSuggestionsFocusedState,
            ) { trimmed, focused -> trimmed to focused }
                .distinctUntilChanged()
                .debounce { (trimmed, focused) ->
                    if (!focused || trimmed.length < MIN_REMOTE_SUGGESTION_LENGTH) 0L else suggestionDebounceMs
                }
                .collectLatest { (trimmed, focused) ->
                    if (!focused) {
                        suggestionsJob?.cancel()
                        return@collectLatest
                    }
                    loadSuggestionsFor(trimmed)
                }
        }

        // Re-enrich already-displayed PERSON suggestions and avatar lookup map if the people cache updates in memory.
        peopleRepository?.people?.let { peopleFlow ->
            viewModelScope.launch {
                peopleFlow.collect { people ->
                    if (people.isEmpty()) return@collect
                    val clusterMap = buildMap {
                        people.forEach { person ->
                            val clusterId = person.faceThumbId ?: person.mainClusterId
                            if (clusterId != null) put(person.id, clusterId)
                        }
                    }
                    personClusterIdsState.value = clusterMap.toPersistentMap()
                    val current = suggestionsState.value
                    if (current.none { it.suggestion.type == SearchSuggestionKind.PERSON }) return@collect
                    suggestionsState.value = enrichSuggestions(
                        items = current.map { it.suggestion },
                        people = people,
                    )
                }
            }
        }
    }

    /**
     * Called when `MainDestination.SEARCH` becomes visible. Resets a previous non-similar search
     * to the fresh landing page, lazily refreshes the random placeholder suggestion at most once
     * per session, loads people for the landing strip, and loads filter ranges if not yet cached.
     */
    fun onSearchTabOpened() {
        ensureFilterRangesLoaded(force = false)
        if (normalizedInitialSimilarIds.isNotEmpty()) {
            if (!initialSimilarSearchExecuted) {
                initialSimilarSearchExecuted = true
                executeSearch(
                    request = buildRequest(""),
                    useCache = true,
                    isUserRefresh = false,
                )
            }
            return
        }
        resetForFreshOpen()
        if (peopleRepository != null && !peopleRepository.hasLoadedPeople) {
            viewModelScope.launch {
                peopleRepository.ensurePeopleLoaded()
            }
        }
        if (placeholderRefreshAttempted) return
        placeholderRefreshAttempted = true
        viewModelScope.launch {
            searchRepository.refreshPlaceholderSuggestion()
        }
    }

    /**
     * Lazily loads `/api/search/params` filter ranges (people, countries, available months).
     * Never called from `init`. Errors are surfaced via [SearchUiState.filterRangesError]
     * without blocking the filter sheet from opening.
     */
    fun ensureFilterRangesLoaded(force: Boolean = false) {
        if (!force && searchRepository.filterRanges.value != null) {
            filterRangesErrorState.value = false
            return
        }
        if (isFilterRangesLoadingState.value) return
        isFilterRangesLoadingState.value = true
        filterRangesErrorState.value = false
        viewModelScope.launch {
            try {
                searchRepository.ensureFilterRangesLoaded(force = force)
                    .onSuccess {
                        filterRangesErrorState.value = false
                    }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        filterRangesErrorState.value = true
                    }
            } finally {
                isFilterRangesLoadingState.value = false
            }
        }
    }

    fun onViewportChanged(widthPx: Int, density: Float) {
        if (widthPx <= 0 || density <= 0f) return
        val current = viewport.value
        if (current.widthPx != widthPx || current.density != density) {
            viewport.value = Viewport(widthPx, density)
        }
    }

    fun previewGridScale(gridScale: TimelineGridScale) {
        if (gridScalePreferencesSource.preferences.value.gridScale(GridScaleViewer.SEARCH) != gridScale) {
            gridScalePreferencesSource.previewGridScale(GridScaleViewer.SEARCH, gridScale)
        }
    }

    fun commitGridScale(gridScale: TimelineGridScale) {
        viewModelScope.launch {
            gridScalePreferencesSource.commitGridScale(GridScaleViewer.SEARCH, gridScale)
        }
    }

    fun onQueryChanged(newText: String) {
        queryTextState.value = newText
        if (newText.isBlank() && isSuggestionsFocusedState.value) {
            suggestionsState.value = persistentListOf()
        }
    }

    fun onSuggestionsFocusChanged(focused: Boolean) {
        isSuggestionsFocusedState.value = focused
        if (!focused) {
            suggestionsJob?.cancel()
        }
    }

    fun dismissSuggestions() {
        isSuggestionsFocusedState.value = false
        suggestionsJob?.cancel()
    }

    fun submitSearch(rawQuery: String = queryTextState.value) {
        val trimmed = rawQuery.trim()
        // Google Photos style: the active query lives in the top bar, the input field clears.
        queryTextState.value = ""
        isSuggestionsFocusedState.value = false
        suggestionsJob?.cancel()

        val request = buildRequest(text = trimmed)
        if (request.isEmpty) {
            clearResultsToIdle()
            return
        }

        if (trimmed.isNotEmpty()) {
            viewModelScope.launch {
                searchPreferencesSource.recordHistory(trimmed)
            }
        }
        executeSearch(request = request, useCache = true, isUserRefresh = false)
    }

    fun onSuggestionClicked(item: SearchSuggestionUiItem) {
        val suggestion = item.suggestion
        when (suggestion.type) {
            SearchSuggestionKind.ALBUM -> {
                val id = suggestion.id?.takeIf { it.isNotBlank() }
                isSuggestionsFocusedState.value = false
                suggestionsJob?.cancel()
                if (id != null) {
                    _events.trySend(SearchEvent.OpenAlbum(id))
                } else {
                    submitSearch(suggestion.text)
                }
            }

            SearchSuggestionKind.PERSON -> {
                val id = suggestion.id?.takeIf { it.isNotBlank() }
                isSuggestionsFocusedState.value = false
                suggestionsJob?.cancel()
                if (id != null) {
                    _events.trySend(SearchEvent.OpenPerson(id))
                } else {
                    submitSearch(suggestion.text)
                }
            }

            SearchSuggestionKind.LOCATION -> {
                val id = suggestion.id?.takeIf { it.isNotBlank() }
                isSuggestionsFocusedState.value = false
                suggestionsJob?.cancel()
                if (id != null) {
                    _events.trySend(SearchEvent.OpenLocation(id))
                } else {
                    submitSearch(suggestion.text)
                }
            }

            SearchSuggestionKind.SEARCH,
            SearchSuggestionKind.HISTORY,
            -> {
                submitSearch(suggestion.text)
            }
        }
    }

    fun onHistoryChipClicked(query: String) {
        submitSearch(query)
    }

    fun removeHistoryItem(query: String) {
        viewModelScope.launch {
            searchPreferencesSource.removeHistoryItem(query)
            val trimmed = queryTextState.value.trim()
            if (isSuggestionsFocusedState.value && trimmed.isNotEmpty()) {
                loadSuggestionsFor(trimmed)
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            searchPreferencesSource.clearHistory()
            val trimmed = queryTextState.value.trim()
            if (isSuggestionsFocusedState.value && trimmed.isNotEmpty()) {
                loadSuggestionsFor(trimmed)
            }
        }
    }

    fun clearQuery() {
        queryTextState.value = ""
        activeQueryState.value = ""
        val request = buildRequest(text = "")
        if (request.isEmpty) {
            clearResultsToIdle()
        } else {
            executeSearch(request = request, useCache = true, isUserRefresh = false)
        }
    }

    fun refresh() {
        val request = lastExecutedRequest ?: buildRequest(text = activeQueryState.value)
        if (request.isEmpty) {
            isRefreshingState.value = false
            return
        }
        executeSearch(request = request, useCache = false, isUserRefresh = true)
    }

    fun retry() {
        val request = lastExecutedRequest ?: buildRequest(text = queryTextState.value.trim())
        if (request.isEmpty) return
        executeSearch(request = request, useCache = false, isUserRefresh = false)
    }

    fun loadMore() {
        val request = lastExecutedRequest ?: return
        if (isLoadingState.value || isLoadingMoreState.value || !hasMoreState.value || !isOnlineFlow.value) {
            return
        }
        val generation = requestGeneration
        val offsetToFetch = nextOffset
        val hydrateToken = projectionSource.currentHydrateToken()
        isLoadingMoreState.value = true

        viewModelScope.launch {
            try {
                searchRepository.search(
                    request = request,
                    limit = pageSize,
                    offset = offsetToFetch,
                    useCache = false,
                ).fold(
                    onSuccess = { page ->
                        if (generation != requestGeneration) return@fold
                        nextOffset += page.items.size
                        hasMoreState.value = page.hasMore
                        if (page.items.isNotEmpty()) {
                            val hydrated = remoteMediaHydrator.hydrate(
                                items = page.items,
                                groupingMode = TimelineGroupingMode.FLAT,
                                linkLocalCopies = true,
                            )
                            if (generation != requestGeneration) return@fold
                            projectionSource.appendHydratedPage(
                                newItems = hydrated,
                                expectedToken = hydrateToken,
                            )
                        }
                    },
                    onFailure = { error ->
                        if (generation != requestGeneration) return@fold
                        if (error is CancellationException) throw error
                        _messages.tryEmit(
                            if (error is SearchException.Offline) {
                                "You're offline. Connect to load more results."
                            } else {
                                "Couldn't load more results."
                            },
                        )
                    },
                )
            } finally {
                if (generation == requestGeneration) {
                    isLoadingMoreState.value = false
                }
            }
        }
    }

    fun setSortBy(sortBy: SearchSortBy) {
        if (uiState.value.isFilterOnlyBrowse) return
        if (sortByState.value == sortBy) return
        sortByState.value = sortBy
        val currentRequest = lastExecutedRequest ?: buildRequest(text = activeQueryState.value)
        if (!currentRequest.isEmpty) {
            executeSearch(
                request = buildRequest(text = activeQueryState.value),
                useCache = true,
                isUserRefresh = false,
            )
        }
    }

    fun applyFilters(filters: SearchFilters) {
        val normalized = filters.copy(
            allFacesRequired = if (filters.personIds.size >= 2) filters.allFacesRequired else false,
        )
        // Landing shortcuts can apply filters while the auto-focused empty input is still focused;
        // dismiss suggestions so the active-filter chips row is not hidden underneath them.
        isSuggestionsFocusedState.value = false
        suggestionsJob?.cancel()
        filtersState.value = normalized
        val textToUse = activeQueryState.value.ifBlank { queryTextState.value.trim() }
        val request = buildRequest(text = textToUse)
        if (request.isEmpty) {
            clearResultsToIdle()
        } else {
            executeSearch(request = request, useCache = true, isUserRefresh = false)
        }
    }

    fun clearAllFilters() {
        applyFilters(SearchFilters())
    }

    fun clearDateFilter() {
        applyFilters(
            filtersState.value.copy(
                startDate = null,
                endDate = null,
            ),
        )
    }

    fun clearMediaTypeFilter() {
        applyFilters(
            filtersState.value.copy(
                mediaType = SearchMediaType.All,
            ),
        )
    }

    fun clearPeopleFilter() {
        applyFilters(
            filtersState.value.copy(
                personIds = persistentListOf(),
                allFacesRequired = false,
            ),
        )
    }

    fun clearCountriesFilter() {
        applyFilters(
            filtersState.value.copy(
                countryCodes = persistentListOf(),
            ),
        )
    }

    fun clearNegativeQueryFilter() {
        applyFilters(
            filtersState.value.copy(
                negativeQuery = "",
            ),
        )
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

    private fun resetForFreshOpen() {
        queryTextState.value = ""
        activeQueryState.value = ""
        suggestionsState.value = persistentListOf()
        suggestionsJob?.cancel()
        isSuggestionsFocusedState.value = false
        filtersState.value = SearchFilters()
        sortByState.value = initialSortBy
        selection.clear()
        clearResultsToIdle()
    }

    private fun buildRequest(text: String): SearchQueryRequest = SearchQueryRequest(
        text = text,
        filters = filtersState.value,
        sortBy = sortByState.value,
        similarIds = similarIdsState.value,
    )

    private fun executeSearch(
        request: SearchQueryRequest,
        useCache: Boolean,
        isUserRefresh: Boolean,
    ) {
        searchJob?.cancel()
        loadingIndicatorJob?.cancel()
        val generation = ++requestGeneration
        lastExecutedRequest = request
        activeQueryState.value = request.text.trim()
        hasSearchedState.value = true
        nextOffset = 0
        hasMoreState.value = false
        isLoadingMoreState.value = false
        errorMessageState.value = null
        isOfflineErrorState.value = false

        val hasExistingResults = (projectionSource.state.value as? TimelineProjectionState.Loaded)
            ?.items?.isNotEmpty() == true

        if (isUserRefresh) {
            isRefreshingState.value = true
        } else if (!hasExistingResults) {
            isLoadingState.value = true
        } else {
            // Avoid spinner flicker when replacing existing results quickly (e.g. cache hit).
            loadingIndicatorJob = viewModelScope.launch {
                delay(REPLACE_LOADING_DELAY_MS)
                if (generation == requestGeneration) {
                    isLoadingState.value = true
                }
            }
        }

        val targetGroupingMode = groupingModeFor(request.effectiveSortBy)

        searchJob = viewModelScope.launch {
            try {
                projectionSource.setGroupingMode(targetGroupingMode)
                searchRepository.search(
                    request = request,
                    limit = pageSize,
                    offset = 0,
                    useCache = useCache,
                ).fold(
                    onSuccess = { page ->
                        if (generation != requestGeneration) return@fold
                        nextOffset = page.items.size
                        hasMoreState.value = page.hasMore
                        errorMessageState.value = null
                        isOfflineErrorState.value = false
                        projectionSource.hydrateAndSet(page.items)
                    },
                    onFailure = { error ->
                        if (generation != requestGeneration) return@fold
                        if (error is CancellationException) throw error
                        val message = when (error) {
                            is SearchException.Offline -> "Connect to search your library."
                            is SearchException.AnalysisNotReady -> "Analysis isn't ready for this item yet."
                            else -> "Couldn't load search results. Please try again."
                        }
                        if (isUserRefresh && hasExistingResults) {
                            _messages.tryEmit(message)
                        } else {
                            errorMessageState.value = message
                            isOfflineErrorState.value = error is SearchException.Offline
                            if (!hasExistingResults) {
                                projectionSource.setItems(persistentListOf())
                            }
                        }
                    },
                )
            } finally {
                if (generation == requestGeneration) {
                    loadingIndicatorJob?.cancel()
                    isLoadingState.value = false
                    isRefreshingState.value = false
                }
            }
        }
    }

    private fun clearResultsToIdle() {
        searchJob?.cancel()
        loadingIndicatorJob?.cancel()
        requestGeneration++
        lastExecutedRequest = null
        activeQueryState.value = ""
        hasSearchedState.value = false
        nextOffset = 0
        hasMoreState.value = false
        isLoadingState.value = false
        isRefreshingState.value = false
        isLoadingMoreState.value = false
        errorMessageState.value = null
        isOfflineErrorState.value = false
        projectionSource.setItems(persistentListOf())
    }

    private fun loadSuggestionsFor(trimmed: String) {
        suggestionsJob?.cancel()
        val generation = ++suggestionGeneration

        if (trimmed.isEmpty()) {
            suggestionsState.value = persistentListOf()
            return
        }

        // For 1-character queries, serve local history only to avoid full-table Postgres ILIKE scans.
        if (trimmed.length < MIN_REMOTE_SUGGESTION_LENGTH) {
            val historyMatches = searchPreferencesSource.history.value
                .filter { it.contains(trimmed, ignoreCase = true) }
                .take(MAX_HISTORY_SUGGESTIONS)
                .map {
                    SearchSuggestionUiItem(
                        suggestion = SearchSuggestionItem(
                            text = it,
                            type = SearchSuggestionKind.HISTORY,
                        ),
                    )
                }
                .toImmutableList()
            suggestionsState.value = historyMatches
            return
        }

        suggestionsJob = viewModelScope.launch {
            searchRepository.getSuggestions(trimmed, limit = SearchRepository.DEFAULT_SUGGESTIONS_LIMIT)
                .onSuccess { items ->
                    if (generation != suggestionGeneration) return@onSuccess
                    val people = peopleRepository?.people?.value.orEmpty()
                    suggestionsState.value = enrichSuggestions(items, people)
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    if (generation != suggestionGeneration) return@onFailure
                    val historyMatches = searchPreferencesSource.history.value
                        .filter { it.contains(trimmed, ignoreCase = true) }
                        .take(MAX_HISTORY_SUGGESTIONS)
                        .map {
                            SearchSuggestionUiItem(
                                suggestion = SearchSuggestionItem(
                                    text = it,
                                    type = SearchSuggestionKind.HISTORY,
                                ),
                            )
                        }
                        .toImmutableList()
                    suggestionsState.value = historyMatches
                }
        }
    }

    private fun enrichSuggestions(
        items: List<SearchSuggestionItem>,
        people: List<Person>,
    ): ImmutableList<SearchSuggestionUiItem> {
        if (items.isEmpty()) return persistentListOf()
        val clusterByPersonId = if (people.isEmpty()) {
            emptyMap()
        } else {
            people.associate { it.id to (it.faceThumbId ?: it.mainClusterId) }
        }
        return items.map { item ->
            val clusterId = if (item.type == SearchSuggestionKind.PERSON && item.id != null) {
                clusterByPersonId[item.id]
            } else {
                null
            }
            SearchSuggestionUiItem(
                suggestion = item,
                personClusterId = clusterId,
            )
        }.toImmutableList()
    }

    private fun resolveContentState(
        hasSearched: Boolean,
        isLoading: Boolean,
        itemCount: Int,
        isOfflineError: Boolean,
        errorMessage: String?,
    ): SearchContentState = when {
        !hasSearched -> SearchContentState.IDLE
        isLoading && itemCount == 0 -> SearchContentState.LOADING
        itemCount > 0 -> SearchContentState.RESULTS
        isOfflineError -> SearchContentState.OFFLINE
        errorMessage != null -> SearchContentState.ERROR
        else -> SearchContentState.EMPTY_RESULTS
    }

    private data class Viewport(val widthPx: Int = 0, val density: Float = 1f)

    private data class LayoutResult(
        val itemCount: Int,
        val layout: TimelineLayoutIndex,
        val groupingMode: TimelineGroupingMode,
    )

    private data class QueryMeta(
        val queryText: String,
        val activeQuery: String,
        val placeholderSuggestion: String?,
        val isSuggestionsFocused: Boolean,
        val suggestions: ImmutableList<SearchSuggestionUiItem>,
    )

    private data class FilterAndSort(
        val filters: SearchFilters,
        val sortBy: SearchSortBy,
        val similarIds: ImmutableList<String>,
        val recentHistory: ImmutableList<String>,
        val people: ImmutableList<Person>,
    )

    private data class LoadingStatus(
        val isLoading: Boolean,
        val isRefreshing: Boolean,
        val isLoadingMore: Boolean,
        val hasMore: Boolean,
        val hasSearched: Boolean,
    )

    private data class ErrorAndNetwork(
        val errorMessage: String?,
        val isOfflineError: Boolean,
        val isOnline: Boolean,
        val serverUrl: String,
    )

    private data class FilterRangesMeta(
        val filterRanges: SearchFilterRanges?,
        val monthCounts: ImmutableMap<YearMonth, Int>,
        val isLoading: Boolean,
        val hasError: Boolean,
        val personClusterIds: ImmutableMap<String, String>,
    )

    companion object {
        const val SUGGESTION_DEBOUNCE_MS = 175L
        const val REPLACE_LOADING_DELAY_MS = 250L
        const val LAYOUT_DEBOUNCE_MS = 100L
        const val MIN_REMOTE_SUGGESTION_LENGTH = 2
        const val MAX_HISTORY_SUGGESTIONS = 3
        const val MAX_RECENT_HISTORY_DISPLAY = 6

        fun groupingModeFor(sortBy: SearchSortBy): TimelineGroupingMode = when (sortBy) {
            SearchSortBy.Relevancy -> TimelineGroupingMode.FLAT
            SearchSortBy.Date -> TimelineGroupingMode.BY_MONTH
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
