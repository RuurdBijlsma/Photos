package dev.ruurd.photos.features.search

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemorySearchPreferencesSource
import dev.ruurd.photos.core.network.dto.SearchMediaType
import dev.ruurd.photos.core.network.dto.SearchSortBy
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.PeopleLoadState
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.SearchCountryFilter
import dev.ruurd.photos.domain.model.SearchException
import dev.ruurd.photos.domain.model.SearchFilterRanges
import dev.ruurd.photos.domain.model.SearchFilters
import dev.ruurd.photos.domain.model.SearchPage
import dev.ruurd.photos.domain.model.SearchPersonFilter
import dev.ruurd.photos.domain.model.SearchQueryRequest
import dev.ruurd.photos.domain.model.SearchSuggestionItem
import dev.ruurd.photos.domain.model.SearchSuggestionKind
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.PeopleRepository
import dev.ruurd.photos.domain.repository.SearchRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakePeopleRepository
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val dispatchers = TestAppDispatchers(testDispatcher)
    private val createdViewModels = mutableListOf<SearchViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        createdViewModels.forEach { it.viewModelScope.cancel() }
        createdViewModels.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `init triggers no eager network work and starts IDLE`() = testScope.runTest {
        val repo = FakeSearchRepository()
        val vm = createViewModel(searchRepository = repo)
        val collectJob = launch { vm.uiState.collect {} }
        runCurrent()

        assertEquals(0, repo.searchCalls.size)
        assertEquals(0, repo.suggestionCalls.size)
        assertEquals(0, repo.placeholderRefreshCount)
        assertEquals(SearchContentState.IDLE, vm.uiState.value.contentState)
        collectJob.cancel()
    }

    @Test
    fun `onSearchTabOpened refreshes placeholder once and skips in similar mode`() = testScope.runTest {
        val repo = FakeSearchRepository()
        val vm = createViewModel(searchRepository = repo)
        vm.onSearchTabOpened()
        vm.onSearchTabOpened()
        runCurrent()
        assertEquals(1, repo.placeholderRefreshCount)

        val similarRepo = FakeSearchRepository()
        val similarVm = createViewModel(
            searchRepository = similarRepo,
            initialSimilarIds = listOf("seed1"),
        )
        similarVm.onSearchTabOpened()
        runCurrent()
        assertEquals(0, similarRepo.placeholderRefreshCount)
    }

    @Test
    fun `onSearchTabOpened loads people once when not yet loaded`() = testScope.runTest {
        val peopleRepo = FakePeopleRepository()
        val vm = createViewModel(peopleRepository = peopleRepo)
        vm.onSearchTabOpened()
        runCurrent()
        assertEquals(1, peopleRepo.ensurePeopleLoadedCalls)

        peopleRepo.peopleLoadState.value = PeopleLoadState.Loaded
        createViewModel(peopleRepository = peopleRepo).onSearchTabOpened()
        runCurrent()
        assertEquals(1, peopleRepo.ensurePeopleLoadedCalls)
    }

    @Test
    fun `similar mode does not load people`() = testScope.runTest {
        val peopleRepo = FakePeopleRepository()
        val vm = createViewModel(
            searchRepository = FakeSearchRepository(),
            initialSimilarIds = listOf("seed1"),
            peopleRepository = peopleRepo,
        )
        vm.onSearchTabOpened()
        runCurrent()
        assertEquals(0, peopleRepo.ensurePeopleLoadedCalls)
    }

    @Test
    fun `landing people exposes named people from repository`() = testScope.runTest {
        val peopleRepo = FakePeopleRepository()
        val vm = createViewModel(peopleRepository = peopleRepo)
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        peopleRepo.people.value = persistentListOf(
            Person("p1", "Alice", 10, "c1", persistentListOf()),
            Person("p2", null, 5, "c2", persistentListOf()),
        )
        runCurrent()
        assertEquals(listOf("p1"), vm.uiState.value.landingPeople.map { it.id })
        stateJob.cancel()
    }

    @Test
    fun `submitSearch clears the input while the top bar keeps the active query`() = testScope.runTest {
        val repo = FakeSearchRepository(
            searchHandler = { _, _, _, _ ->
                Result.success(SearchPage(persistentListOf(item("sunset1")), hasMore = false))
            },
        )
        val vm = createViewModel(searchRepository = repo)
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.submitSearch("sunset")
        runCurrent()

        assertEquals("", vm.uiState.value.queryText)
        assertEquals("sunset", vm.uiState.value.activeQuery)
        assertEquals(1, (vm.projectionSource.state.value as? TimelineProjectionState.Loaded)?.items?.size)
        stateJob.cancel()
    }

    @Test
    fun `applyFilters dismisses suggestion focus so active filter chips stay visible`() = testScope.runTest {
        val vm = createViewModel()
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.onSuggestionsFocusChanged(true)
        vm.applyFilters(SearchFilters(personIds = persistentListOf("p1")))
        runCurrent()

        assertFalse(vm.uiState.value.isSuggestionsFocused)
        assertTrue(vm.uiState.value.filters.hasActiveFilters)
        stateJob.cancel()
    }

    @Test
    fun `returning to search resets query filters and results to the fresh idle page`() = testScope.runTest {
        val vm = createViewModel()
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.submitSearch("sunset")
        runCurrent()
        vm.applyFilters(SearchFilters(startDate = LocalDate.of(2025, 1, 1)))
        runCurrent()

        vm.onSearchTabOpened()
        runCurrent()

        assertEquals("", vm.uiState.value.queryText)
        assertEquals("", vm.uiState.value.activeQuery)
        assertEquals(SearchFilters(), vm.uiState.value.filters)
        assertFalse(vm.uiState.value.hasSearched)
        assertEquals(SearchContentState.IDLE, vm.uiState.value.contentState)
        assertEquals(0, (vm.projectionSource.state.value as? TimelineProjectionState.Loaded)?.items?.size ?: 0)
        stateJob.cancel()
    }

    @Test
    fun `similar search surfaces friendly AnalysisNotReady message on 404`() = testScope.runTest {
        val repo = FakeSearchRepository(
            searchHandler = { _, _, _, _ -> Result.failure(SearchException.AnalysisNotReady()) },
        )
        val vm = createViewModel(searchRepository = repo, initialSimilarIds = listOf("seed1"))
        // uiState is stateIn(..., WhileSubscribed): without a collector the upstream never runs.
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.onSearchTabOpened()
        runCurrent()
        assertEquals("Analysis isn't ready for this item yet.", vm.uiState.value.errorMessage)
        assertEquals(SearchContentState.ERROR, vm.uiState.value.contentState)
        stateJob.cancel()
    }

    @Test
    fun `1-char query uses local history only and 2-char query calls remote suggestions with debounce`() = testScope.runTest {
        val prefs = InMemorySearchPreferencesSource(
            initialHistory = persistentListOf("beach day", "boat", "mountain"),
        )
        val repo = FakeSearchRepository(
            suggestionsHandler = { query, _ ->
                Result.success(
                    persistentListOf(
                        SearchSuggestionItem("beach sunset", SearchSuggestionKind.SEARCH),
                        SearchSuggestionItem("Beach Album", SearchSuggestionKind.ALBUM, id = "alb1"),
                    ),
                )
            },
        )
        val vm = createViewModel(searchRepository = repo, prefs = prefs)
        val collectJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.onSuggestionsFocusChanged(true)
        vm.onQueryChanged("b")
        advanceTimeBy(300)
        runCurrent()
        assertEquals(0, repo.suggestionCalls.size)
        assertEquals(
            listOf("beach day", "boat"),
            vm.uiState.value.suggestions.map { it.suggestion.text },
        )

        vm.onQueryChanged("be")
        advanceTimeBy(100)
        runCurrent()
        assertEquals(0, repo.suggestionCalls.size)

        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("be"), repo.suggestionCalls)
        assertEquals(
            listOf("beach sunset", "Beach Album"),
            vm.uiState.value.suggestions.map { it.suggestion.text },
        )
        collectJob.cancel()
    }

    @Test
    fun `suggestion click dispatches ALBUM, PERSON, LOCATION, SEARCH, and HISTORY correctly`() = testScope.runTest {
        val repo = FakeSearchRepository()
        val vm = createViewModel(searchRepository = repo)
        val events = mutableListOf<SearchEvent>()
        val eventJob = launch { vm.events.collect(events::add) }
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.onSuggestionClicked(
            SearchSuggestionUiItem(SearchSuggestionItem("Summer", SearchSuggestionKind.ALBUM, id = "a1")),
        )
        vm.onSuggestionClicked(
            SearchSuggestionUiItem(SearchSuggestionItem("Alice", SearchSuggestionKind.PERSON, id = "p1")),
        )
        runCurrent()
        assertEquals(listOf(SearchEvent.OpenAlbum("a1"), SearchEvent.OpenPerson("p1")), events)
        assertEquals(0, repo.searchCalls.size)

        vm.onSuggestionClicked(
            SearchSuggestionUiItem(SearchSuggestionItem("Amsterdam", SearchSuggestionKind.LOCATION, id = "place:1")),
        )
        runCurrent()
        assertEquals(
            listOf(
                SearchEvent.OpenAlbum("a1"),
                SearchEvent.OpenPerson("p1"),
                SearchEvent.OpenLocation("place:1"),
            ),
            events,
        )
        assertEquals(0, repo.searchCalls.size)

        vm.onSuggestionClicked(
            SearchSuggestionUiItem(SearchSuggestionItem("sunset", SearchSuggestionKind.SEARCH)),
        )
        runCurrent()
        assertEquals("sunset", repo.searchCalls.last().request.text)

        vm.onSuggestionClicked(
            SearchSuggestionUiItem(SearchSuggestionItem("dog", SearchSuggestionKind.HISTORY)),
        )
        runCurrent()
        assertEquals("dog", repo.searchCalls.last().request.text)

        eventJob.cancel()
        stateJob.cancel()
    }

    @Test
    fun `location suggestion without id falls back to text search`() = testScope.runTest {
        val repo = FakeSearchRepository()
        val vm = createViewModel(searchRepository = repo)
        val events = mutableListOf<SearchEvent>()
        val eventJob = launch { vm.events.collect(events::add) }
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.onSuggestionClicked(
            SearchSuggestionUiItem(SearchSuggestionItem("Amsterdam", SearchSuggestionKind.LOCATION)),
        )
        runCurrent()
        assertEquals("Amsterdam", repo.searchCalls.last().request.text)

        vm.onSuggestionClicked(
            SearchSuggestionUiItem(SearchSuggestionItem("Utrecht", SearchSuggestionKind.LOCATION, id = "   ")),
        )
        runCurrent()
        assertEquals("Utrecht", repo.searchCalls.last().request.text)
        assertTrue(events.isEmpty())

        eventJob.cancel()
        stateJob.cancel()
    }

    @Test
    fun `requestGeneration drops slower earlier search response`() = testScope.runTest {
        val firstDeferred = CompletableDeferred<Result<SearchPage>>()
        val secondDeferred = CompletableDeferred<Result<SearchPage>>()
        val repo = FakeSearchRepository(
            searchHandler = { req, _, _, _ ->
                if (req.text == "first") firstDeferred.await() else secondDeferred.await()
            },
        )
        val vm = createViewModel(searchRepository = repo)
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.submitSearch("first")
        runCurrent()
        vm.submitSearch("second")
        runCurrent()

        secondDeferred.complete(Result.success(SearchPage(persistentListOf(item("new1")), hasMore = false)))
        runCurrent()
        firstDeferred.complete(Result.success(SearchPage(persistentListOf(item("old1")), hasMore = false)))
        runCurrent()

        val loaded = vm.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_new1"), loaded.items.map { it.id })
        assertEquals("second", vm.uiState.value.activeQuery)
        stateJob.cancel()
    }

    @Test
    fun `loadMore hydrates only the new page, advances offset by raw count, and sorts BY_MONTH`() = testScope.runTest {
        val requestedCloudIds = mutableListOf<List<String>>()
        val baseMediaRepo = FakeMediaRepository()
        val mediaRepo = object : MediaRepository by baseMediaRepo {
            override suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity> {
                requestedCloudIds.add(cloudIds)
                return emptyList()
            }
        }
        val mayUtc = Instant.parse("2025-05-01T00:00:00Z").toEpochMilli()
        val aprilLateUtc = Instant.parse("2025-04-30T23:00:00Z").toEpochMilli()
        val juneUtc = Instant.parse("2025-06-01T12:00:00Z").toEpochMilli()

        val repo = FakeSearchRepository(
            searchHandler = { _, _, offset, _ ->
                when (offset) {
                    0 -> Result.success(
                        SearchPage(
                            items = persistentListOf(
                                item("p1", sortTimestamp = aprilLateUtc, tzOffsetMinutes = 120), // May in +02:00
                                item("p2", sortTimestamp = mayUtc, tzOffsetMinutes = 0),
                            ),
                            hasMore = true,
                        ),
                    )

                    2 -> Result.success(
                        SearchPage(
                            items = persistentListOf(
                                item("p2", sortTimestamp = mayUtc, tzOffsetMinutes = 0), // dup tie-breaker
                                item("p3", sortTimestamp = juneUtc, tzOffsetMinutes = 0),
                            ),
                            hasMore = false,
                        ),
                    )

                    else -> Result.success(SearchPage(persistentListOf(), hasMore = false))
                }
            },
        )
        val vm = createViewModel(
            searchRepository = repo,
            mediaRepository = mediaRepo,
            pageSize = 2,
        )
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.setSortBy(SearchSortBy.Date)
        vm.submitSearch("vacation")
        runCurrent()

        assertEquals(1, requestedCloudIds.size)
        assertEquals(listOf("p1", "p2"), requestedCloudIds[0])
        assertTrue(vm.uiState.value.hasMore)

        vm.loadMore()
        runCurrent()

        assertEquals(2, repo.searchCalls.last().offset)
        assertEquals(2, requestedCloudIds.size)
        assertEquals(listOf("p2", "p3"), requestedCloudIds[1])
        assertFalse(vm.uiState.value.hasMore)

        val loaded = vm.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(TimelineGroupingMode.BY_MONTH, loaded.groupingMode)
        assertEquals(listOf("cloud_p3", "cloud_p2", "cloud_p1"), loaded.items.map { it.id })
        stateJob.cancel()
    }

    @Test
    fun `offline and error states map cleanly without crashing`() = testScope.runTest {
        val repo = FakeSearchRepository(
            searchHandler = { req, _, _, _ ->
                if (req.text == "offline") {
                    Result.failure(SearchException.Offline())
                } else {
                    Result.failure(SearchException.Http(500))
                }
            },
        )
        val vm = createViewModel(searchRepository = repo)
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.submitSearch("offline")
        runCurrent()
        assertEquals(SearchContentState.OFFLINE, vm.uiState.value.contentState)

        vm.submitSearch("boom")
        runCurrent()
        assertEquals(SearchContentState.ERROR, vm.uiState.value.contentState)
        assertNull(vm.uiState.value.errorMessage?.takeIf { it.isBlank() })
        stateJob.cancel()
    }

    @Test
    fun `grid scale preview and commit persist under GridScaleViewer SEARCH`() = testScope.runTest {
        val gridPrefs = InMemoryGridScalePreferencesSource()
        val vm = createViewModel(gridScalePreferencesSource = gridPrefs)

        vm.previewGridScale(TimelineGridScale.JUSTIFIED_BIG)
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, gridPrefs.preferences.value.gridScale(GridScaleViewer.SEARCH))

        vm.commitGridScale(TimelineGridScale.SMALL_SQUARES)
        runCurrent()
        assertEquals(TimelineGridScale.SMALL_SQUARES, gridPrefs.preferences.value.gridScale(GridScaleViewer.SEARCH))
    }

    @Test
    fun `clearSelection clears active selection state`() = testScope.runTest {
        val vm = createViewModel()
        vm.startSelection("cloud_1")
        assertTrue(vm.selection.state.value.isSelectionMode)

        vm.clearSelection()
        assertFalse(vm.selection.state.value.isSelectionMode)
    }

    @Test
    fun `applyFilters triggers filter-only browse locked to Date sort and ignores setSortBy`() = testScope.runTest {
        val repo = FakeSearchRepository()
        val vm = createViewModel(searchRepository = repo)
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        val filters = SearchFilters(
            mediaType = SearchMediaType.Video,
            personIds = persistentListOf("p1", "p2"),
            allFacesRequired = true,
            countryCodes = persistentListOf("NL"),
            negativeQuery = "orange",
            startDate = LocalDate.of(2024, 5, 1),
            endDate = LocalDate.of(2024, 5, 31),
        )
        vm.applyFilters(filters)
        runCurrent()

        assertTrue(vm.uiState.value.isFilterOnlyBrowse)
        assertEquals(SearchSortBy.Date, vm.uiState.value.effectiveSortBy)
        assertEquals(1, repo.searchCalls.size)
        assertEquals(SearchSortBy.Date, repo.searchCalls.last().request.effectiveSortBy)

        // setSortBy must be ignored while filter-only browse is active.
        vm.setSortBy(SearchSortBy.Date)
        runCurrent()
        assertEquals(1, repo.searchCalls.size)
        stateJob.cancel()
    }

    @Test
    fun `clearing individual filter chips updates state and returns to IDLE when last filter removed`() = testScope.runTest {
        val repo = FakeSearchRepository()
        val vm = createViewModel(searchRepository = repo)
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.applyFilters(
            SearchFilters(
                mediaType = SearchMediaType.Photo,
                personIds = persistentListOf("p1", "p2"),
                allFacesRequired = true,
                countryCodes = persistentListOf("NL"),
                negativeQuery = "blur",
                startDate = LocalDate.of(2024, 1, 1),
                endDate = LocalDate.of(2024, 1, 31),
            ),
        )
        runCurrent()

        vm.clearDateFilter()
        runCurrent()
        assertNull(vm.uiState.value.filters.startDate)
        assertNull(vm.uiState.value.filters.endDate)

        vm.clearMediaTypeFilter()
        runCurrent()
        assertEquals(SearchMediaType.All, vm.uiState.value.filters.mediaType)

        vm.clearPeopleFilter()
        runCurrent()
        assertTrue(vm.uiState.value.filters.personIds.isEmpty())
        assertFalse(vm.uiState.value.filters.allFacesRequired)

        vm.clearCountriesFilter()
        runCurrent()
        assertTrue(vm.uiState.value.filters.countryCodes.isEmpty())

        vm.clearNegativeQueryFilter()
        runCurrent()
        assertEquals("", vm.uiState.value.filters.negativeQuery)
        assertEquals(SearchContentState.IDLE, vm.uiState.value.contentState)
        stateJob.cancel()
    }

    @Test
    fun `applyFilters resets allFacesRequired when fewer than two people selected`() = testScope.runTest {
        val vm = createViewModel()
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.applyFilters(SearchFilters(personIds = persistentListOf("p1"), allFacesRequired = true))
        runCurrent()
        assertFalse(vm.uiState.value.filters.allFacesRequired)
        stateJob.cancel()
    }

    @Test
    fun `people and country chip label formatters handle AND OR and multi counts`() {
        val ranges = SearchFilterRanges(
            people = persistentListOf(
                SearchPersonFilter("p1", "Alice"),
                SearchPersonFilter("p2", "Bob"),
                SearchPersonFilter("p3", "Carol"),
            ),
            countries = persistentListOf(
                SearchCountryFilter("NL", "Netherlands"),
                SearchCountryFilter("DE", "Germany"),
            ),
        )
        assertEquals(
            "Alice and Bob",
            formatPeopleChipLabel(
                SearchFilters(personIds = persistentListOf("p1", "p2"), allFacesRequired = true),
                ranges,
            ),
        )
        assertEquals(
            "Alice or Bob",
            formatPeopleChipLabel(
                SearchFilters(personIds = persistentListOf("p1", "p2"), allFacesRequired = false),
                ranges,
            ),
        )
        assertEquals(
            "Alice, Bob and 1 more",
            formatPeopleChipLabel(
                SearchFilters(personIds = persistentListOf("p1", "p2", "p3"), allFacesRequired = true),
                ranges,
            ),
        )
        assertEquals(
            "NL · Netherlands +1",
            formatCountriesChipLabel(
                SearchFilters(countryCodes = persistentListOf("NL", "DE")),
                ranges,
            ),
        )
    }

    @Test
    fun `ensureFilterRangesLoaded sets error flag on failure without blocking`() = testScope.runTest {
        val repo = FakeSearchRepository(
            filterRangesHandler = { Result.failure(SearchException.Offline()) },
        )
        val vm = createViewModel(searchRepository = repo)
        val stateJob = launch { vm.uiState.collect {} }
        runCurrent()

        vm.onSearchTabOpened()
        runCurrent()
        assertTrue(vm.uiState.value.filterRangesError)
        assertFalse(vm.uiState.value.isFilterRangesLoading)
        stateJob.cancel()
    }

    private fun createViewModel(
        searchRepository: SearchRepository = FakeSearchRepository(),
        prefs: InMemorySearchPreferencesSource = InMemorySearchPreferencesSource(),
        mediaRepository: MediaRepository = FakeMediaRepository(),
        gridScalePreferencesSource: InMemoryGridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
        initialSimilarIds: List<String> = emptyList(),
        pageSize: Int = SearchRepository.DEFAULT_SEARCH_LIMIT,
        peopleRepository: PeopleRepository? = null,
    ): SearchViewModel = SearchViewModel(
        searchRepository = searchRepository,
        searchPreferencesSource = prefs,
        mediaRepository = mediaRepository,
        mediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
        remoteMediaHydrator = RemoteMediaHydrator(mediaRepository, dispatchers),
        calculateTimelineLayoutUseCase = CalculateTimelineLayoutUseCase(),
        uploadQueueStore = FakeUploadQueueStore(),
        dispatchers = dispatchers,
        peopleRepository = peopleRepository,
        isOnlineFlow = MutableStateFlow(true),
        serverUrlFlow = MutableStateFlow("http://localhost:5272"),
        initialSimilarIds = initialSimilarIds,
        initialWidthPx = 1080,
        initialDensity = 2.75f,
        pageSize = pageSize,
        suggestionDebounceMs = 175L,
        gridScalePreferencesSource = gridScalePreferencesSource,
    ).also(createdViewModels::add)

    private fun item(
        id: String,
        sortTimestamp: Long = 1_700_000_000_000L,
        tzOffsetMinutes: Int = 0,
    ): SimpleTimelineItem = SimpleTimelineItem.newBuilder()
        .setId(id)
        .setRatio(1.0f)
        .setIsVideo(false)
        .setHasThumbnails(true)
        .setSortTimestamp(sortTimestamp)
        .setTimezoneOffsetMinutes(tzOffsetMinutes)
        .build()

    private data class RecordedSearchCall(
        val request: SearchQueryRequest,
        val limit: Int,
        val offset: Int,
        val useCache: Boolean,
    )

    private class FakeSearchRepository(
        private val searchHandler: suspend (SearchQueryRequest, Int, Int, Boolean) -> Result<SearchPage> = { _, _, _, _ ->
            Result.success(SearchPage(persistentListOf(), hasMore = false))
        },
        private val suggestionsHandler: suspend (String, Int) -> Result<ImmutableList<SearchSuggestionItem>> = { _, _ ->
            Result.success(persistentListOf())
        },
        private val filterRangesHandler: suspend (Boolean) -> Result<SearchFilterRanges> = {
            Result.success(SearchFilterRanges())
        },
    ) : SearchRepository {
        override val filterRanges: StateFlow<SearchFilterRanges?> = MutableStateFlow(null)
        val searchCalls = mutableListOf<RecordedSearchCall>()
        val suggestionCalls = mutableListOf<String>()
        var placeholderRefreshCount = 0

        override suspend fun ensureFilterRangesLoaded(force: Boolean): Result<SearchFilterRanges> = filterRangesHandler(force)

        override suspend fun search(
            request: SearchQueryRequest,
            limit: Int,
            offset: Int,
            useCache: Boolean,
        ): Result<SearchPage> {
            searchCalls.add(RecordedSearchCall(request, limit, offset, useCache))
            return searchHandler(request, limit, offset, useCache)
        }

        override suspend fun getSuggestions(
            query: String,
            limit: Int,
        ): Result<ImmutableList<SearchSuggestionItem>> {
            suggestionCalls.add(query)
            return suggestionsHandler(query, limit)
        }

        override suspend fun refreshPlaceholderSuggestion() {
            placeholderRefreshCount++
        }

        override suspend fun clearSessionState() = Unit
    }
}
