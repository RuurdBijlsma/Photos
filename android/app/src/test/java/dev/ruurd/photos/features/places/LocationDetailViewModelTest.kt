package dev.ruurd.photos.features.places

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryMapPreferencesSource
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.core.network.proto.LocationMediaItem
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.domain.model.ExploreHistograms
import dev.ruurd.photos.domain.model.ExploreSortField
import dev.ruurd.photos.domain.model.ExploreTablePage
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.LocationDetails
import dev.ruurd.photos.domain.model.LocationNotFoundException
import dev.ruurd.photos.domain.model.MapInitialCamera
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.VisitedPlace
import dev.ruurd.photos.domain.repository.ExploreRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LocationDetailViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val dispatchers = TestAppDispatchers(testDispatcher)
    private val createdViewModels = mutableListOf<LocationDetailViewModel>()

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
    fun `initial load populates location context links map points and projection`() = testScope.runTest {
        val repo = FakeExploreRepository(
            detailsResults = mutableListOf(
                Result.success(
                    locationDetails(
                        key = "place:42",
                        name = "Amsterdam",
                        admin1 = "North Holland",
                        countryCode = "NL",
                        countryName = "Netherlands",
                        items = listOf(
                            mediaItem(id = "c1", locationId = 42, lat = 52.37, lon = 4.90, sortTimestamp = 2_000L),
                            mediaItem(id = "c2", locationId = 42, lat = null, lon = null, sortTimestamp = 1_000L),
                        ),
                    ),
                ),
            ),
        )
        val viewModel = createViewModel(repo, locationKey = "place:42")
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertFalse(state.locationMissing)
        assertTrue(state.isPlace)
        assertEquals("Amsterdam", state.location?.name)
        assertEquals(2, state.itemCount)
        assertEquals(
            listOf("admin1:NL:North Holland", "country:NL"),
            state.contextLinks.map { it.locationKey },
        )
        assertEquals(1, state.mapPoints.size)
        assertEquals("c1", state.mapPoints.first().cloudId)
        assertEquals(42, state.mapPoints.first().locationId)
        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c1", "cloud_c2"), loaded.items.map { it.id })
    }

    @Test
    fun `isPlace reflects location key scope`() = testScope.runTest {
        val repo = FakeExploreRepository()
        assertTrue(createViewModel(repo, locationKey = "place:12").isPlace)
        assertTrue(createViewModel(repo, locationKey = "12").isPlace)
        assertFalse(createViewModel(repo, locationKey = "admin1:NL:Flevoland").isPlace)
        assertFalse(createViewModel(repo, locationKey = "country:NL").isPlace)
    }

    @Test
    fun `initial 404 sets locationMissing and unblocks projection`() = testScope.runTest {
        val repo = FakeExploreRepository(
            detailsResults = mutableListOf(Result.failure(LocationNotFoundException("place:99"))),
        )
        val viewModel = createViewModel(repo, locationKey = "place:99")
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.locationMissing)
        assertNull(state.location)
        assertNull(state.errorMessage)
        assertTrue(state.mapPoints.isEmpty())
        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(loaded.items.isEmpty())
    }

    @Test
    fun `background dirty refresh returning 404 transitions cleanly to missing state`() = testScope.runTest {
        val repo = FakeExploreRepository(
            detailsResults = mutableListOf(
                Result.success(
                    locationDetails(
                        key = "place:42",
                        items = listOf(mediaItem(id = "c1", locationId = 42, lat = 52.37, lon = 4.90)),
                    ),
                ),
                Result.failure(LocationNotFoundException("place:42")),
            ),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val viewModel = createViewModel(repo, locationKey = "place:42", coordinator = coordinator)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        assertEquals(1, viewModel.uiState.value.itemCount)

        coordinator.onCloudItemsChanged(upserted = listOf("c1"), deleted = emptyList())
        advanceTimeBy(300L)
        runCurrent()

        assertTrue(viewModel.uiState.value.locationMissing)
        assertNull(viewModel.uiState.value.location)
        assertTrue(viewModel.uiState.value.mapPoints.isEmpty())
        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(loaded.items.isEmpty())
    }

    @Test
    fun `initial network error unblocks projection and sets error message`() = testScope.runTest {
        val repo = FakeExploreRepository(
            detailsResults = mutableListOf(Result.failure(IOException("timeout"))),
        )
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(loaded.items.isEmpty())
        assertFalse(viewModel.uiState.value.isLoading)
        assertTrue(viewModel.uiState.value.errorMessage?.isNotBlank() == true)
    }

    @Test
    fun `offline initial load unblocks projection and reloads on reconnect`() = testScope.runTest {
        val online = MutableStateFlow(false)
        val repo = FakeExploreRepository(
            detailsResults = mutableListOf(
                Result.success(
                    locationDetails(
                        key = "place:42",
                        items = listOf(mediaItem(id = "c1", locationId = 42, lat = 52.37, lon = 4.90)),
                    ),
                ),
            ),
        )
        val viewModel = createViewModel(repo, isOnlineFlow = online)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals(0, repo.locationCalls)
        assertTrue(viewModel.uiState.value.errorMessage?.contains("offline", ignoreCase = true) == true)

        online.value = true
        runCurrent()

        assertEquals(1, repo.locationCalls)
        assertNull(viewModel.uiState.value.errorMessage)
        assertEquals(1, viewModel.uiState.value.itemCount)
    }

    @Test
    fun `cross-timezone items sort by local yearMonth then sortTimestamp descending`() = testScope.runTest {
        // 2025-01-31T23:30:00Z: in UTC+1 (+60 min) it is Feb 2025; in UTC-5 (-300 min) it is Jan 2025.
        val boundaryUtcMs = 1_738_366_200_000L
        val repo = FakeExploreRepository(
            detailsResults = mutableListOf(
                Result.success(
                    locationDetails(
                        key = "country:NL",
                        items = listOf(
                            mediaItem(
                                id = "jan_ny",
                                locationId = 1,
                                sortTimestamp = boundaryUtcMs + 60_000L,
                                timezoneOffsetMinutes = -300,
                            ),
                            mediaItem(
                                id = "feb_ams",
                                locationId = 2,
                                sortTimestamp = boundaryUtcMs,
                                timezoneOffsetMinutes = 60,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val viewModel = createViewModel(repo, locationKey = "country:NL")
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_feb_ams", "cloud_jan_ny"), loaded.items.map { it.id })
    }

    @Test
    fun `extractLocationMapPoints skips missing and invalid coordinates`() {
        val points = extractLocationMapPoints(
            listOf(
                mediaItem(id = "valid", locationId = 10, lat = 52.37, lon = 4.90),
                mediaItem(id = "missing", locationId = 10, lat = null, lon = null),
                mediaItem(id = "only_lat", locationId = 10, lat = 52.37, lon = null),
                mediaItem(id = "nan", locationId = 10, lat = Double.NaN, lon = 4.90),
                mediaItem(id = "out_of_range", locationId = 10, lat = 91.0, lon = 4.90),
            ),
        )
        assertEquals(listOf(LocationMapPoint("valid", 10, 52.37, 4.90)), points)
        assertNull(computeLocationMapCamera(emptyList()))
        assertTrue(computeLocationMapCamera(points) is MapInitialCamera.Center)
        val twoPoints = listOf(
            LocationMapPoint("a", 1, 52.0, 4.0),
            LocationMapPoint("b", 2, 53.0, 5.0),
        )
        val fit = computeLocationMapCamera(twoPoints, paddingPx = 40) as MapInitialCamera.FitBounds
        assertEquals(15.0, fit.maxZoom, 0.0)
        assertEquals(40, fit.paddingPx)
        assertEquals(52.5 to 4.5, computeLocationMapFocusPoint(twoPoints))
        assertNull(computeLocationMapBounds(emptyList()))
        assertEquals(
            dev.ruurd.photos.domain.model.MapBounds(
                west = 4.0,
                south = 52.0,
                east = 5.0,
                north = 53.0,
            ),
            computeLocationMapBounds(twoPoints),
        )
    }

    @Test
    fun `delete and redirect events update mapPoints thumbnail and projection`() = testScope.runTest {
        val repo = FakeExploreRepository(
            detailsResults = mutableListOf(
                Result.success(
                    locationDetails(
                        key = "place:42",
                        thumbnailId = "c1",
                        items = listOf(
                            mediaItem(id = "c1", locationId = 42, lat = 52.37, lon = 4.90, sortTimestamp = 2_000L),
                            mediaItem(id = "c2", locationId = 42, lat = 52.38, lon = 4.91, sortTimestamp = 1_000L),
                        ),
                    ),
                ),
            ),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val viewModel = createViewModel(repo, coordinator = coordinator)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        coordinator.redirectMutation("cloud_c1", "cloud_c1_rot")
        runCurrent()
        assertEquals("c1_rot", viewModel.uiState.value.location?.thumbnailId)
        assertTrue(viewModel.uiState.value.mapPoints.any { it.cloudId == "c1_rot" })
        val afterRedirect = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(afterRedirect.items.any { it.id == "cloud_c1_rot" })

        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = listOf("c2"))
        runCurrent()
        assertEquals(listOf("c1_rot"), viewModel.uiState.value.mapPoints.map { it.cloudId })
        assertEquals(1, viewModel.uiState.value.itemCount)
    }

    @Test
    fun `grid scale uses LOCATION viewer preference`() = testScope.runTest {
        val repo = FakeExploreRepository(
            detailsResults = mutableListOf(
                Result.success(locationDetails(key = "place:42", items = listOf(mediaItem("c1", 42)))),
            ),
        )
        val prefs = InMemoryGridScalePreferencesSource()
        val viewModel = createViewModel(repo, gridScalePreferencesSource = prefs)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals(TimelineGridScale.NORMAL_SQUARES, viewModel.uiState.value.layout.gridScale)
        viewModel.previewGridScale(TimelineGridScale.SMALL_SQUARES)
        runCurrent()
        assertEquals(TimelineGridScale.SMALL_SQUARES, viewModel.uiState.value.layout.gridScale)

        viewModel.commitGridScale(TimelineGridScale.JUSTIFIED_BIG)
        runCurrent()
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, prefs.preferences.value.gridScale(GridScaleViewer.LOCATION))
    }

    private fun createViewModel(
        repository: ExploreRepository,
        locationKey: String = "place:42",
        isOnlineFlow: MutableStateFlow<Boolean> = MutableStateFlow(true),
        coordinator: FakeMediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
        mediaRepo: MediaRepository = FakeMediaRepository(),
        gridScalePreferencesSource: InMemoryGridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
        mapPreferencesSource: InMemoryMapPreferencesSource = InMemoryMapPreferencesSource(),
    ): LocationDetailViewModel = LocationDetailViewModel(
        locationKey = locationKey,
        exploreRepository = repository,
        mediaRepository = mediaRepo,
        mediaRefreshCoordinator = coordinator,
        remoteMediaHydrator = RemoteMediaHydrator(mediaRepo, dispatchers),
        calculateTimelineLayoutUseCase = CalculateTimelineLayoutUseCase(),
        uploadQueueStore = FakeUploadQueueStore(),
        dispatchers = dispatchers,
        isOnlineFlow = isOnlineFlow,
        serverUrlFlow = MutableStateFlow("http://example.test"),
        initialWidthPx = 1080,
        initialDensity = 3f,
        upsertRefreshDebounceMs = 250L,
        gridScalePreferencesSource = gridScalePreferencesSource,
        mapPreferencesSource = mapPreferencesSource,
    ).also { createdViewModels += it }

    private fun locationDetails(
        key: String,
        name: String = "Amsterdam",
        admin1: String? = "North Holland",
        countryCode: String = "NL",
        countryName: String = "Netherlands",
        thumbnailId: String? = null,
        items: List<LocationMediaItem> = emptyList(),
    ): LocationDetails = LocationDetails(
        location = VisitedPlace(
            id = key,
            name = name,
            admin1 = admin1,
            countryCode = countryCode,
            countryName = countryName,
            photoCount = items.size.toLong(),
            thumbnailId = thumbnailId,
        ),
        items = items.toImmutableList(),
    )

    private fun mediaItem(
        id: String,
        locationId: Int,
        lat: Double? = null,
        lon: Double? = null,
        sortTimestamp: Long = 1_000L,
        timezoneOffsetMinutes: Int = 0,
    ): LocationMediaItem = LocationMediaItem.newBuilder()
        .setId(id)
        .setLocationId(locationId)
        .setRatio(1.5f)
        .setHasThumbnails(true)
        .setSortTimestamp(sortTimestamp)
        .setTimezoneOffsetMinutes(timezoneOffsetMinutes)
        .apply {
            if (lat != null) setLatitude(lat)
            if (lon != null) setLongitude(lon)
        }
        .build()

    private class FakeExploreRepository(
        private val detailsResults: MutableList<Result<LocationDetails>> = mutableListOf(),
    ) : ExploreRepository {
        override val visitedPlaces: StateFlow<ImmutableList<VisitedPlace>?> = MutableStateFlow(null)
        override val histograms: StateFlow<ExploreHistograms?> = MutableStateFlow(null)

        var locationCalls = 0
            private set

        override suspend fun ensureVisitedPlacesLoaded(force: Boolean): Result<ImmutableList<VisitedPlace>> = Result.success(persistentListOf())

        override suspend fun ensureHistogramsLoaded(force: Boolean): Result<ExploreHistograms> = Result.failure(UnsupportedOperationException())

        override suspend fun getLocationDetails(
            locationKey: String,
            force: Boolean,
        ): Result<LocationDetails> {
            locationCalls++
            return if (detailsResults.isNotEmpty()) {
                detailsResults.removeAt(0)
            } else {
                Result.success(
                    LocationDetails(
                        location = VisitedPlace(
                            id = locationKey,
                            name = locationKey,
                            countryCode = "NL",
                            countryName = "Netherlands",
                            photoCount = 0L,
                        ),
                        items = persistentListOf(),
                    ),
                )
            }
        }

        override suspend fun getExploreTable(
            sortField: ExploreSortField,
            direction: SortDirection,
            limit: Int,
            offset: Int,
            includeTotal: Boolean,
        ): Result<ExploreTablePage> = Result.failure(UnsupportedOperationException())

        override fun clearInMemoryState() = Unit
    }
}
