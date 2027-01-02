package dev.ruurd.photos.features.map

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.CloudItemsChange
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryMapPreferencesSource
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.domain.model.DateFilterGranularity
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.MapBounds
import dev.ruurd.photos.domain.model.MapInitialCamera
import dev.ruurd.photos.domain.model.MapLayerMode
import dev.ruurd.photos.domain.model.MapPhotoPoint
import dev.ruurd.photos.domain.model.MapStylePreset
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.repository.MapRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import dev.ruurd.photos.ui.components.DateRangeSelection
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

@OptIn(ExperimentalCoroutinesApi::class)
class MapViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val dispatchers = TestAppDispatchers(testDispatcher)
    private val createdViewModels = mutableListOf<MapViewModel>()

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
    fun `initial load populates counts available months initial camera and feature collection`() = testScope.runTest {
        val points = listOf(
            point("a", lat = 52.37, lon = 4.90, sortTimestamp = utcMillis(2024, 5, 10), yearMonth = 202405),
            point("b", lat = 48.85, lon = 2.35, sortTimestamp = utcMillis(2024, 2, 15), yearMonth = 202402),
        )
        val mapRepo = FakeMapRepository(results = mutableListOf(Result.success(points)))
        val viewModel = createViewModel(mapRepo = mapRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertFalse(state.isOfflineNoCache)
        assertFalse(state.isEmptyLibrary)
        assertNull(state.blockingErrorMessage)
        assertEquals(2, state.totalCount)
        assertEquals(2, state.filteredCount)
        assertEquals(2, state.inViewCount)
        assertEquals(listOf(YearMonth.of(2024, 2), YearMonth.of(2024, 5)), state.availableMonths)
        assertTrue(state.initialCamera is MapInitialCamera.FitBounds)
        assertEquals(2, viewModel.featureData.value.featureCollection?.features()?.size)
        // Sheet starts collapsed to peek, so projectionSource stays deferred until expanded.
        assertTrue(viewModel.projectionSource.state.value is TimelineProjectionState.Loading)
    }

    @Test
    fun `offline without cache shows offline state and recovers when online`() = testScope.runTest {
        val points = listOf(
            point("a", lat = 52.37, lon = 4.90, sortTimestamp = utcMillis(2024, 5, 10), yearMonth = 202405),
        )
        val mapRepo = FakeMapRepository(results = mutableListOf(Result.success(points)))
        val isOnline = MutableStateFlow(false)
        val viewModel = createViewModel(mapRepo = mapRepo, isOnlineFlow = isOnline)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertTrue(viewModel.uiState.value.isOfflineNoCache)
        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals(0, mapRepo.ensureLoadedCalls)

        isOnline.value = true
        runCurrent()

        assertFalse(viewModel.uiState.value.isOfflineNoCache)
        assertEquals(1, viewModel.uiState.value.totalCount)
        assertEquals(1, mapRepo.ensureLoadedCalls)
    }

    @Test
    fun `offline with cached points keeps cache visible without offline error`() = testScope.runTest {
        val cached = listOf(
            point("cached", lat = 52.37, lon = 4.90, sortTimestamp = utcMillis(2024, 5, 10), yearMonth = 202405),
        )
        val mapRepo = FakeMapRepository(initialPoints = cached)
        val viewModel = createViewModel(
            mapRepo = mapRepo,
            isOnlineFlow = MutableStateFlow(false),
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertFalse(state.isOfflineNoCache)
        assertEquals(1, state.totalCount)
    }

    @Test
    fun `load failure surfaces blocking error and refresh recovers`() = testScope.runTest {
        val mapRepo = FakeMapRepository(
            results = mutableListOf(
                Result.failure(IOException("timeout")),
                Result.success(
                    listOf(
                        point("a", lat = 52.37, lon = 4.90, sortTimestamp = utcMillis(2024, 5, 10), yearMonth = 202405),
                    ),
                ),
            ),
        )
        val viewModel = createViewModel(mapRepo = mapRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertNotNull(viewModel.uiState.value.blockingErrorMessage)
        assertFalse(viewModel.uiState.value.isLoading)

        viewModel.refresh()
        runCurrent()

        assertNull(viewModel.uiState.value.blockingErrorMessage)
        assertEquals(1, viewModel.uiState.value.totalCount)
    }

    @Test
    fun `empty server response marks empty library`() = testScope.runTest {
        val mapRepo = FakeMapRepository(results = mutableListOf(Result.success(emptyList())))
        val viewModel = createViewModel(mapRepo = mapRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertTrue(viewModel.uiState.value.isEmptyLibrary)
        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals(0, viewModel.uiState.value.totalCount)
    }

    @Test
    fun `date filter uses local wall clock day and clears stack sheet`() = testScope.runTest {
        // 2024-06-10 23:30 UTC is 2024-06-11 01:30 in UTC+02:00.
        val lateNightUtc = Instant.parse("2024-06-10T23:30:00Z").toEpochMilli()
        val points = listOf(
            point(
                cloudId = "plus2",
                sortTimestamp = lateNightUtc,
                timezoneOffsetMinutes = 120,
                yearMonth = 202406,
            ),
            point(
                cloudId = "utc",
                sortTimestamp = lateNightUtc,
                timezoneOffsetMinutes = 0,
                yearMonth = 202406,
            ),
        )
        val mapRepo = FakeMapRepository(results = mutableListOf(Result.success(points)))
        val viewModel = createViewModel(mapRepo = mapRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.openStackSheet(setOf("plus2", "utc"))
        viewModel.setSheetShowingGrid(true)
        runCurrent()
        assertNotNull(viewModel.uiState.value.stackSheet)

        viewModel.applyDateRange(
            DateRangeSelection(
                startDate = LocalDate.of(2024, 6, 11),
                endDate = LocalDate.of(2024, 6, 11),
                startGranularity = DateFilterGranularity.DAY,
                endGranularity = DateFilterGranularity.DAY,
            ),
        )
        runCurrent()

        assertNull(viewModel.uiState.value.stackSheet)
        assertEquals(1, viewModel.uiState.value.filteredCount)
        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("plus2"), loaded.items.map { it.cloudId })
    }

    @Test
    fun `camera idle debounces bounds defers grid while peeking and sorts BY_MONTH on expand`() = testScope.runTest {
        val points = listOf(
            point(
                cloudId = "old-amsterdam",
                lat = 52.37,
                lon = 4.90,
                sortTimestamp = utcMillis(2024, 4, 1),
                timezoneOffsetMinutes = 120,
                yearMonth = 202404,
            ),
            point(
                cloudId = "new-tokyo",
                lat = 52.38,
                lon = 4.91,
                sortTimestamp = utcMillis(2024, 4, 2),
                timezoneOffsetMinutes = 540,
                yearMonth = 202404,
            ),
            point(
                cloudId = "new-month-same-ts",
                lat = 52.39,
                lon = 4.92,
                sortTimestamp = utcMillis(2024, 4, 30, hour = 23),
                timezoneOffsetMinutes = 120, // 2024-05-01 local
                yearMonth = 202405,
            ),
            point(
                cloudId = "paris",
                lat = 48.85,
                lon = 2.35,
                sortTimestamp = utcMillis(2024, 6, 1),
                yearMonth = 202406,
            ),
        )
        val mapRepo = FakeMapRepository(results = mutableListOf(Result.success(points)))
        val viewModel = createViewModel(mapRepo = mapRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val featureGenBeforePan = viewModel.featureData.value.generation
        viewModel.onCameraIdle(MapBounds(west = 4.0, south = 52.0, east = 6.0, north = 53.0))
        runCurrent()
        // Not yet past debounce.
        assertEquals(4, viewModel.uiState.value.inViewCount)

        advanceTimeBy(MapViewModel.CAMERA_IDLE_DEBOUNCE_MS)
        runCurrent()

        assertEquals(3, viewModel.uiState.value.inViewCount)
        assertEquals(featureGenBeforePan, viewModel.featureData.value.generation)
        // Still collapsed at peek: projectionSource not updated yet.
        assertTrue(viewModel.projectionSource.state.value is TimelineProjectionState.Loading)

        viewModel.setSheetShowingGrid(true)
        runCurrent()

        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(
            listOf("new-month-same-ts", "new-tokyo", "old-amsterdam"),
            loaded.items.map { it.cloudId },
        )
    }

    @Test
    fun `stack sheet stays separate from in view sheet and pushes stack slice on viewer open`() = testScope.runTest {
        val points = listOf(
            point("a", lat = 52.37, lon = 4.90, sortTimestamp = 3_000L, yearMonth = 202405),
            point("b", lat = 52.37, lon = 4.90, sortTimestamp = 2_000L, yearMonth = 202405),
            point("c", lat = 52.39, lon = 4.92, sortTimestamp = 1_000L, yearMonth = 202405),
        )
        val mapRepo = FakeMapRepository(results = mutableListOf(Result.success(points)))
        val viewModel = createViewModel(mapRepo = mapRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.openStackSheet(setOf("a", "b"))
        runCurrent()

        // Main sheet count remains viewport-based, while the modal stack sheet holds only the stack.
        assertEquals(3, viewModel.uiState.value.inViewCount)
        val stackSheet = viewModel.uiState.value.stackSheet
        assertNotNull(stackSheet)
        assertEquals(2, stackSheet!!.itemCount)
        assertFalse(stackSheet.isLoading)
        assertEquals(setOf("cloud_a", "cloud_b"), stackSheet.layout.itemOffsets.keys)

        viewModel.openStackItemInViewer(stackSheet.cloudIds)
        runCurrent()
        assertNull(viewModel.uiState.value.stackSheet)
        val viewerLoaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("a", "b"), viewerLoaded.items.map { it.cloudId })
    }

    @Test
    fun `prepareItemForViewer hydrates on demand while sheet stays collapsed`() = testScope.runTest {
        val points = listOf(
            point("local-backed", lat = 52.37, lon = 4.90, sortTimestamp = 2_000L, yearMonth = 202405),
            point("cloud-only", lat = 52.38, lon = 4.91, sortTimestamp = 1_000L, yearMonth = 202405),
        )
        val mapRepo = FakeMapRepository(results = mutableListOf(Result.success(points)))
        val mediaRepo = FakeMediaRepository().apply {
            items["local-1"] = MediaEntity(
                id = "local-1",
                cloudId = "local-backed",
                localContentUri = "content://media/1",
                yearMonth = 202405,
                sortTimestamp = 2_000L,
                syncStatus = SyncStatus.SYNCED,
            )
        }
        val viewModel = createViewModel(mapRepo = mapRepo, mediaRepo = mediaRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertTrue(viewModel.projectionSource.state.value is TimelineProjectionState.Loading)

        val resolvedId = viewModel.prepareItemForViewer("local-backed")
        runCurrent()

        assertEquals("local-1", resolvedId)
        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("local-backed", "cloud-only"), loaded.items.map { it.cloudId })
    }

    @Test
    fun `grid scale and map preferences persist independently`() = testScope.runTest {
        val mapPrefs = InMemoryMapPreferencesSource()
        val gridPrefs = InMemoryGridScalePreferencesSource()
        val mapRepo = FakeMapRepository(results = mutableListOf(Result.success(emptyList())))
        val viewModel = createViewModel(
            mapRepo = mapRepo,
            mapPrefs = mapPrefs,
            gridPrefs = gridPrefs,
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.previewGridScale(TimelineGridScale.JUSTIFIED_BIG)
        runCurrent()
        assertEquals(
            TimelineGridScale.JUSTIFIED_BIG,
            gridPrefs.preferences.value.gridScale(GridScaleViewer.MAP),
        )
        assertEquals(
            TimelineGridScale.NORMAL_SQUARES,
            gridPrefs.preferences.value.gridScale(GridScaleViewer.TIMELINE),
        )

        viewModel.commitGridScale(TimelineGridScale.SMALL_SQUARES)
        viewModel.setStylePreset(MapStylePreset.SATELLITE)
        viewModel.setLayerMode(MapLayerMode.HEATMAP)
        runCurrent()

        assertEquals(
            TimelineGridScale.SMALL_SQUARES,
            gridPrefs.preferences.value.gridScale(GridScaleViewer.MAP),
        )
        assertEquals(MapStylePreset.SATELLITE, mapPrefs.preferences.value.stylePreset)
        assertEquals(MapLayerMode.HEATMAP, mapPrefs.preferences.value.layerMode)
    }

    @Test
    fun `refresh coordinator deletion and redirect update projections and dirty resume reloads`() = testScope.runTest {
        val points = listOf(
            point("old", lat = 52.37, lon = 4.90, sortTimestamp = 2_000L, yearMonth = 202405),
            point("drop", lat = 52.38, lon = 4.91, sortTimestamp = 1_000L, yearMonth = 202405),
        )
        val mapRepo = FakeMapRepository(
            results = mutableListOf(
                Result.success(points),
                Result.success(listOf(point("new", lat = 52.37, lon = 4.90, sortTimestamp = 2_000L, yearMonth = 202405))),
            ),
        )
        val mediaRepo = FakeMediaRepository().apply {
            items["local-old"] = MediaEntity(
                id = "local-old",
                cloudId = "old",
                localContentUri = "content://media/1",
                yearMonth = 202405,
                sortTimestamp = 2_000L,
                syncStatus = SyncStatus.SYNCED,
            )
        }
        val coordinator = FakeRefreshCoordinator()
        val viewModel = createViewModel(
            mapRepo = mapRepo,
            mediaRepo = mediaRepo,
            coordinator = coordinator,
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        viewModel.setSheetShowingGrid(true)
        runCurrent()

        viewModel.openStackSheet(setOf("old", "drop"))
        runCurrent()

        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = listOf("drop"))
        runCurrent()
        assertEquals(setOf("old"), viewModel.uiState.value.stackSheet?.cloudIds)

        coordinator.onItemIdRedirected("cloud_old", "cloud_new")
        runCurrent()
        assertEquals(setOf("new"), viewModel.uiState.value.stackSheet?.cloudIds)

        mapRepo.markDirty()
        viewModel.onResume()
        runCurrent()
        assertEquals(2, mapRepo.ensureLoadedCalls)
        assertEquals(1, viewModel.uiState.value.totalCount)
    }

    @Test
    fun `fitAll and flyTo emit and consume camera commands`() = testScope.runTest {
        val points = listOf(
            point("a", lat = 52.37, lon = 4.90, sortTimestamp = 2_000L, yearMonth = 202405),
            point("b", lat = 48.85, lon = 2.35, sortTimestamp = 1_000L, yearMonth = 202405),
        )
        val mapRepo = FakeMapRepository(results = mutableListOf(Result.success(points)))
        val viewModel = createViewModel(mapRepo = mapRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.fitAll()
        val fitCmd = viewModel.cameraCommand.value
        assertNotNull(fitCmd)
        assertTrue(fitCmd!!.camera is MapInitialCamera.FitBounds)
        viewModel.consumeCameraCommand(fitCmd.id)
        assertNull(viewModel.cameraCommand.value)

        viewModel.flyTo(latitude = 35.68, longitude = 139.69)
        val flyCmd = viewModel.cameraCommand.value
        assertNotNull(flyCmd)
        assertEquals(
            MapInitialCamera.Center(latitude = 35.68, longitude = 139.69, zoom = MapViewModel.FOCUS_ZOOM),
            flyCmd!!.camera,
        )
        viewModel.consumeCameraCommand(flyCmd.id)
        assertNull(viewModel.cameraCommand.value)
    }

    private fun createViewModel(
        mapRepo: FakeMapRepository,
        mediaRepo: FakeMediaRepository = FakeMediaRepository(),
        coordinator: FakeRefreshCoordinator = FakeRefreshCoordinator(),
        mapPrefs: InMemoryMapPreferencesSource = InMemoryMapPreferencesSource(),
        gridPrefs: InMemoryGridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
        isOnlineFlow: MutableStateFlow<Boolean> = MutableStateFlow(true),
    ): MapViewModel = MapViewModel(
        mapRepository = mapRepo,
        mediaRepository = mediaRepo,
        mediaRefreshCoordinator = coordinator,
        remoteMediaHydrator = RemoteMediaHydrator(mediaRepo, dispatchers),
        calculateTimelineLayoutUseCase = CalculateTimelineLayoutUseCase(),
        uploadQueueStore = FakeUploadQueueStore(),
        dispatchers = dispatchers,
        mapPreferencesSource = mapPrefs,
        gridScalePreferencesSource = gridPrefs,
        isOnlineFlow = isOnlineFlow,
        serverUrlFlow = MutableStateFlow("http://example.test"),
        initialWidthPx = 1080,
        initialDensity = 3f,
    ).also { createdViewModels += it }

    private fun point(
        cloudId: String,
        lat: Double = 52.37,
        lon: Double = 4.90,
        sortTimestamp: Long = 0L,
        timezoneOffsetMinutes: Int = 0,
        yearMonth: Int = 0,
    ): MapPhotoPoint = MapPhotoPoint(
        cloudId = cloudId,
        latitude = lat,
        longitude = lon,
        isVideo = false,
        hasThumbnails = true,
        durationMs = null,
        ratio = 1.5f,
        sortTimestamp = sortTimestamp,
        timezoneOffsetMinutes = timezoneOffsetMinutes,
        yearMonth = yearMonth,
    )

    private fun utcMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Long = Instant.parse(
        "%04d-%02d-%02dT%02d:00:00Z".format(year, month, day, hour),
    ).toEpochMilli()

    private class FakeMapRepository(
        initialPoints: List<MapPhotoPoint>? = null,
        private val results: MutableList<Result<List<MapPhotoPoint>>> = mutableListOf(),
    ) : MapRepository {
        private val _points = MutableStateFlow<ImmutableList<MapPhotoPoint>?>(initialPoints?.toImmutableList())
        override val points: StateFlow<ImmutableList<MapPhotoPoint>?> = _points.asStateFlow()

        private val _isDirty = MutableStateFlow(false)
        override val isDirty: StateFlow<Boolean> = _isDirty.asStateFlow()

        var ensureLoadedCalls = 0
            private set

        fun markDirty() {
            _isDirty.value = true
        }

        override suspend fun ensureLoaded(force: Boolean): Result<ImmutableList<MapPhotoPoint>> {
            ensureLoadedCalls++
            val cached = _points.value
            if (!force && !_isDirty.value && cached != null) {
                return Result.success(cached)
            }
            val next = if (results.isNotEmpty()) {
                results.removeAt(0)
            } else {
                Result.success(emptyList())
            }
            return next.map { list ->
                val immutable = list.toImmutableList()
                _points.value = immutable
                _isDirty.value = false
                immutable
            }
        }

        override fun clearInMemoryState() {
            _points.value = null
            _isDirty.value = false
        }
    }

    private class FakeRefreshCoordinator : MediaRefreshCoordinator {
        val cloudChanges = MutableSharedFlow<CloudItemsChange>(extraBufferCapacity = 16)
        val redirects = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 16)

        override val cloudItemsChanges: Flow<CloudItemsChange> = cloudChanges
        override val redirectedMediaIds: Flow<Pair<String, String>> = redirects

        override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
            cloudChanges.tryEmit(CloudItemsChange(upserted.toSet(), deleted.toSet()))
        }

        override fun onItemIdRedirected(oldMediaId: String, newMediaId: String) {
            redirects.tryEmit(oldMediaId to newMediaId)
        }
    }
}
