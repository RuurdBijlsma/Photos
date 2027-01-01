package dev.ruurd.photos.features.explore

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.domain.model.ExploreHistograms
import dev.ruurd.photos.domain.model.ExploreMediaItem
import dev.ruurd.photos.domain.model.ExploreSortField
import dev.ruurd.photos.domain.model.ExploreTablePage
import dev.ruurd.photos.domain.model.HistogramBar
import dev.ruurd.photos.domain.model.LocationDetails
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.VisitedPlace
import dev.ruurd.photos.domain.repository.ExploreRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
class ExploreViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val createdViewModels = mutableListOf<ExploreViewModel>()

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
    fun `init performs zero repository calls and ignores onResume before Explore opens`() = testScope.runTest {
        val repo = FakeExploreRepository()
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.onResume()
        runCurrent()

        assertEquals(0, repo.histogramCalls.size)
        assertEquals(0, repo.tableCalls.size)
        assertNull(viewModel.uiState.value.histograms)
        assertTrue(viewModel.uiState.value.tableItems.isEmpty())
        assertFalse(viewModel.uiState.value.isHistogramsLoading)
        assertFalse(viewModel.uiState.value.isTableLoading)
    }

    @Test
    fun `ensureLoaded fetches histograms and table once on first open and skips duplicate clean load`() = testScope.runTest {
        val sample = sampleHistograms(count = 12L)
        val firstPage = samplePage(
            ids = listOf("a", "b"),
            total = 2L,
            limit = 2,
            offset = 0,
        )
        val repo = FakeExploreRepository(
            histogramResults = mutableListOf(Result.success(sample)),
            tableHandler = { _, _, _, _ -> Result.success(firstPage) },
        )
        val viewModel = createViewModel(repo, pageSize = 2)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()

        assertEquals(listOf(false), repo.histogramCalls)
        assertEquals(1, repo.tableCalls.size)
        assertEquals(sample, viewModel.uiState.value.histograms)
        assertEquals(listOf("a", "b"), viewModel.uiState.value.tableItems.map { it.id })
        assertNull(viewModel.uiState.value.histogramsErrorMessage)
        assertNull(viewModel.uiState.value.tableErrorMessage)

        viewModel.ensureLoaded()
        viewModel.onResume()
        runCurrent()

        assertEquals(listOf(false), repo.histogramCalls)
        assertEquals(1, repo.tableCalls.size)
    }

    @Test
    fun `onResume refreshes with force true when cloud items change marks histograms dirty`() = testScope.runTest {
        val first = sampleHistograms(count = 10L)
        val second = sampleHistograms(count = 15L)
        val coordinator = FakeMediaRefreshCoordinator()
        val repo = FakeExploreRepository(
            histogramResults = mutableListOf(Result.success(first), Result.success(second)),
            tableHandler = { _, _, _, _ -> Result.success(samplePage(listOf("a"), total = 1L)) },
        )
        val viewModel = createViewModel(repo, coordinator = coordinator)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()
        assertEquals(first, viewModel.uiState.value.histograms)

        // Empty change must not mark dirty.
        coordinator.onCloudItemsChanged(emptyList(), emptyList())
        runCurrent()
        viewModel.onResume()
        runCurrent()
        assertEquals(listOf(false), repo.histogramCalls)
        assertEquals(1, repo.tableCalls.size)

        // Real change marks dirty and triggers forced refresh on resume.
        coordinator.onCloudItemsChanged(upserted = listOf("cloud-1"), deleted = emptyList())
        runCurrent()
        viewModel.onResume()
        runCurrent()

        assertEquals(listOf(false, true), repo.histogramCalls)
        assertEquals(2, repo.tableCalls.size)
        assertEquals(second, viewModel.uiState.value.histograms)
    }

    @Test
    fun `refresh forces reload and preserves cached histograms on failure while emitting message`() = testScope.runTest {
        val cached = sampleHistograms(count = 20L)
        val repo = FakeExploreRepository(
            histogramResults = mutableListOf(
                Result.success(cached),
                Result.failure(IOException("timeout")),
            ),
            tableHandler = { _, _, _, _ -> Result.success(samplePage(listOf("a"), total = 1L)) },
        )
        val viewModel = createViewModel(repo)
        val messages = mutableListOf<String>()
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()
        assertEquals(cached, viewModel.uiState.value.histograms)

        viewModel.refresh()
        runCurrent()

        assertEquals(listOf(false, true), repo.histogramCalls)
        assertEquals(cached, viewModel.uiState.value.histograms)
        assertNull(viewModel.uiState.value.histogramsErrorMessage)
        assertFalse(viewModel.uiState.value.isRefreshing)
        assertEquals(listOf(ExploreViewModel.SERVER_UNREACHABLE_MESSAGE), messages)
    }

    @Test
    fun `offline state isolates errors without calling repository and recovers when online`() = testScope.runTest {
        val onlineFlow = MutableStateFlow(false)
        val sample = sampleHistograms(count = 7L)
        val repo = FakeExploreRepository(
            histogramResults = mutableListOf(Result.success(sample)),
            tableHandler = { _, _, _, _ -> Result.success(samplePage(listOf("a"), total = 1L)) },
        )
        val viewModel = createViewModel(repo, isOnlineFlow = onlineFlow)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()

        assertTrue(repo.histogramCalls.isEmpty())
        assertTrue(repo.tableCalls.isEmpty())
        assertFalse(viewModel.uiState.value.isOnline)
        assertNull(viewModel.uiState.value.histograms)
        assertEquals(ExploreViewModel.OFFLINE_LOAD_MESSAGE, viewModel.uiState.value.histogramsErrorMessage)
        assertEquals(ExploreViewModel.TABLE_OFFLINE_LOAD_MESSAGE, viewModel.uiState.value.tableErrorMessage)

        onlineFlow.value = true
        runCurrent()

        assertTrue(viewModel.uiState.value.isOnline)
        assertEquals(listOf(false), repo.histogramCalls)
        assertEquals(1, repo.tableCalls.size)
        assertEquals(sample, viewModel.uiState.value.histograms)
        assertEquals(listOf("a"), viewModel.uiState.value.tableItems.map { it.id })
        assertNull(viewModel.uiState.value.histogramsErrorMessage)
        assertNull(viewModel.uiState.value.tableErrorMessage)
    }

    @Test
    fun `server error with no cache sets isolated error message and retry succeeds`() = testScope.runTest {
        val sample = sampleHistograms(count = 9L)
        val repo = FakeExploreRepository(
            histogramResults = mutableListOf(
                Result.failure(IllegalStateException("HTTP 500")),
                Result.success(sample),
            ),
            tableHandler = { _, _, _, _ -> Result.success(samplePage(listOf("x"), total = 1L)) },
        )
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()

        assertNull(viewModel.uiState.value.histograms)
        assertEquals(ExploreViewModel.LOAD_ERROR_MESSAGE, viewModel.uiState.value.histogramsErrorMessage)
        // Table remains unaffected by histogram failure.
        assertEquals(listOf("x"), viewModel.uiState.value.tableItems.map { it.id })
        assertNull(viewModel.uiState.value.tableErrorMessage)

        viewModel.retryHistograms()
        runCurrent()

        assertEquals(sample, viewModel.uiState.value.histograms)
        assertNull(viewModel.uiState.value.histogramsErrorMessage)
        assertEquals(listOf(false, false), repo.histogramCalls)
    }

    @Test
    fun `sort chip switches toggle direction and preserve FLAT projection order`() = testScope.runTest {
        val repo = FakeExploreRepository(
            tableHandler = { field, direction, _, _ ->
                val ids = when {
                    field == ExploreSortField.DATE && direction == SortDirection.Desc -> listOf("d2", "d1")
                    field == ExploreSortField.DATE && direction == SortDirection.Asc -> listOf("d1", "d2")
                    field == ExploreSortField.APERTURE && direction == SortDirection.Asc -> listOf("a1", "a2")
                    else -> emptyList()
                }
                Result.success(samplePage(ids, total = ids.size.toLong()))
            },
        )
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()
        assertEquals(ExploreSortField.DATE, viewModel.uiState.value.sortField)
        assertEquals(SortDirection.Desc, viewModel.uiState.value.sortDirection)
        assertEquals(listOf("d2", "d1"), viewModel.uiState.value.tableItems.map { it.id })

        // Tapping active chip flips DESC -> ASC.
        viewModel.onSortFieldClicked(ExploreSortField.DATE)
        runCurrent()
        assertEquals(SortDirection.Asc, viewModel.uiState.value.sortDirection)
        assertEquals(listOf("d1", "d2"), viewModel.uiState.value.tableItems.map { it.id })
        assertFlatProjectionOrder(viewModel, listOf("d1", "d2"))

        // Tapping new chip switches to its default direction (Aperture defaults to ASC).
        viewModel.onSortFieldClicked(ExploreSortField.APERTURE)
        runCurrent()
        assertEquals(ExploreSortField.APERTURE, viewModel.uiState.value.sortField)
        assertEquals(SortDirection.Asc, viewModel.uiState.value.sortDirection)
        assertEquals(listOf("a1", "a2"), viewModel.uiState.value.tableItems.map { it.id })
        assertFlatProjectionOrder(viewModel, listOf("a1", "a2"))
    }

    @Test
    fun `requestGeneration discards stale sort response when newer sort finishes first`() = testScope.runTest {
        val slowFirst = CompletableDeferred<Result<ExploreTablePage>>()
        val fastSecond = CompletableDeferred<Result<ExploreTablePage>>()
        val repo = FakeExploreRepository(
            tableHandler = { field, _, _, _ ->
                when (field) {
                    ExploreSortField.TEMPERATURE -> slowFirst.await()
                    ExploreSortField.ISO -> fastSecond.await()
                    else -> Result.success(samplePage(listOf("initial"), total = 1L))
                }
            },
        )
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()

        viewModel.onSortFieldClicked(ExploreSortField.TEMPERATURE)
        runCurrent()
        viewModel.onSortFieldClicked(ExploreSortField.ISO)
        runCurrent()

        fastSecond.complete(Result.success(samplePage(listOf("iso_1"), total = 1L)))
        runCurrent()
        assertEquals(listOf("iso_1"), viewModel.uiState.value.tableItems.map { it.id })

        slowFirst.complete(Result.success(samplePage(listOf("temp_stale"), total = 1L)))
        runCurrent()
        assertEquals(ExploreSortField.ISO, viewModel.uiState.value.sortField)
        assertEquals(listOf("iso_1"), viewModel.uiState.value.tableItems.map { it.id })
        assertFlatProjectionOrder(viewModel, listOf("iso_1"))
    }

    @Test
    fun `loadMore hydrates only new page advances offset before dedupe and deduplicates tableItems`() = testScope.runTest {
        val mediaRepo = FakeMediaRepository()
        val trackingRepo = TrackingMediaRepository(mediaRepo)
        val repo = FakeExploreRepository(
            tableHandler = { _, _, limit, offset ->
                when (offset) {
                    0 -> Result.success(samplePage(listOf("p1", "p2"), total = 4L, limit = limit, offset = 0))

                    // Overlapping "p2" simulates offset skew mid-scroll.
                    2 -> Result.success(samplePage(listOf("p2", "p3"), total = 4L, limit = limit, offset = 2))

                    else -> Result.success(samplePage(emptyList(), total = 4L, limit = limit, offset = offset))
                }
            },
        )
        val viewModel = createViewModel(repo, mediaRepository = trackingRepo, pageSize = 2)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()
        assertEquals(listOf("p1", "p2"), viewModel.uiState.value.tableItems.map { it.id })
        assertEquals(listOf(listOf("p1", "p2")), trackingRepo.cloudIdBatches)
        assertTrue(viewModel.uiState.value.hasMoreTableItems)

        viewModel.loadMore()
        runCurrent()
        assertEquals(listOf("p1", "p2", "p3"), viewModel.uiState.value.tableItems.map { it.id })
        // Only the new page hits Room hydration, and nextOffset advanced by raw page size (2 -> 4).
        assertEquals(listOf(listOf("p1", "p2"), listOf("p2", "p3")), trackingRepo.cloudIdBatches)
        assertFalse(viewModel.uiState.value.hasMoreTableItems)
        assertFlatProjectionOrder(viewModel, listOf("p1", "p2", "p3"))

        // Second loadMore is a no-op once hasMore is false.
        viewModel.loadMore()
        runCurrent()
        assertEquals(2, repo.tableCalls.size)
    }

    @Test
    fun `resolveProjectionId distinguishes SYNCED Room rows from CLOUD_ONLY rows`() = testScope.runTest {
        val mediaRepo = FakeMediaRepository()
        mediaRepo.items["local_row_1"] = MediaEntity(
            id = "local_row_1",
            cloudId = "synced_cloud",
            localContentUri = "content://media/external/images/media/1",
            syncStatus = SyncStatus.SYNCED,
        )
        val repo = FakeExploreRepository(
            tableHandler = { _, _, _, _ ->
                Result.success(samplePage(listOf("synced_cloud", "remote_only"), total = 2L))
            },
        )
        val viewModel = createViewModel(repo, mediaRepository = mediaRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()

        assertEquals("local_row_1", viewModel.resolveProjectionId("synced_cloud"))
        assertEquals("cloud_remote_only", viewModel.resolveProjectionId("remote_only"))
        assertEquals("synced_cloud", viewModel.resolveCloudId("local_row_1"))
        assertEquals("remote_only", viewModel.resolveCloudId("cloud_remote_only"))
        assertEquals(
            "content://media/external/images/media/1",
            viewModel.uiState.value.projectionRefsByCloudId["synced_cloud"]?.localContentUri,
        )
        assertEquals(
            "cloud_remote_only",
            viewModel.uiState.value.projectionRefsByCloudId["remote_only"]?.projectionId,
        )
    }

    @Test
    fun `cloud deletion prunes tableItems decrements total and adjusts nextOffset`() = testScope.runTest {
        val coordinator = FakeMediaRefreshCoordinator()
        val repo = FakeExploreRepository(
            tableHandler = { _, _, limit, offset ->
                when (offset) {
                    0 -> Result.success(samplePage(listOf("c1", "c2"), total = 3L, limit = limit, offset = 0))

                    // After deleting "c1", nextOffset decrements from 2 to 1.
                    1 -> Result.success(samplePage(listOf("c3"), total = 2L, limit = limit, offset = 1))

                    else -> Result.success(samplePage(emptyList(), total = 2L, limit = limit, offset = offset))
                }
            },
        )
        val viewModel = createViewModel(repo, coordinator = coordinator, pageSize = 2)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()
        assertEquals(listOf("c1", "c2"), viewModel.uiState.value.tableItems.map { it.id })
        assertEquals(3L, viewModel.uiState.value.tableTotal)

        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = listOf("c1"))
        runCurrent()
        assertEquals(listOf("c2"), viewModel.uiState.value.tableItems.map { it.id })
        assertEquals(2L, viewModel.uiState.value.tableTotal)
        assertFlatProjectionOrder(viewModel, listOf("c2"))

        viewModel.loadMore()
        runCurrent()
        assertEquals(1, repo.tableCalls.last().offset)
        assertEquals(listOf("c2", "c3"), viewModel.uiState.value.tableItems.map { it.id })
        assertFlatProjectionOrder(viewModel, listOf("c2", "c3"))
    }

    @Test
    fun `redirectedMediaIds rewrites cloud prefix redirects in tableItems and projectionSource`() = testScope.runTest {
        val coordinator = FakeMediaRefreshCoordinator()
        val repo = FakeExploreRepository(
            tableHandler = { _, _, _, _ ->
                Result.success(samplePage(listOf("old_id", "keep_id"), total = 2L))
            },
        )
        val viewModel = createViewModel(repo, coordinator = coordinator)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()

        // Non-cloud_ redirects must be ignored.
        coordinator.onItemIdRedirected("local_1", "cloud_ignored")
        runCurrent()
        assertEquals(listOf("old_id", "keep_id"), viewModel.uiState.value.tableItems.map { it.id })

        coordinator.onItemIdRedirected("cloud_old_id", "cloud_new_id")
        runCurrent()

        assertEquals(listOf("new_id", "keep_id"), viewModel.uiState.value.tableItems.map { it.id })
        assertFalse(viewModel.uiState.value.tableItems.first().hasThumbnails)
        assertEquals("cloud_new_id", viewModel.resolveProjectionId("old_id"))
        assertFlatProjectionOrder(viewModel, listOf("new_id", "keep_id"))
    }

    @Test
    fun `loadMore failure preserves existing tableItems and emits message`() = testScope.runTest {
        val repo = FakeExploreRepository(
            tableHandler = { _, _, limit, offset ->
                if (offset == 0) {
                    Result.success(samplePage(listOf("a", "b"), total = 4L, limit = limit, offset = 0))
                } else {
                    Result.failure(IOException("boom"))
                }
            },
        )
        val viewModel = createViewModel(repo, pageSize = 2)
        val messages = mutableListOf<String>()
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()
        viewModel.loadMore()
        runCurrent()

        assertEquals(listOf("a", "b"), viewModel.uiState.value.tableItems.map { it.id })
        assertFalse(viewModel.uiState.value.isTableLoadingMore)
        assertTrue(viewModel.uiState.value.hasMoreTableItems)
        assertEquals(listOf(ExploreViewModel.TABLE_LOAD_MORE_OFFLINE_MESSAGE), messages)
    }

    @Test
    fun `failed sort change rolls back sort state offset and keeps projectionSource clickable`() = testScope.runTest {
        var failTemp = true
        val repo = FakeExploreRepository(
            tableHandler = { field, _, limit, offset ->
                when {
                    field == ExploreSortField.TEMPERATURE && failTemp -> Result.failure(IOException("timeout"))

                    field == ExploreSortField.DATE && offset == 0 ->
                        Result.success(samplePage(listOf("d1", "d2"), total = 4L, limit = limit, offset = 0))

                    field == ExploreSortField.DATE && offset == 2 ->
                        Result.success(samplePage(listOf("d3", "d4"), total = 4L, limit = limit, offset = 2))

                    else -> Result.success(samplePage(emptyList(), total = 0L, limit = limit, offset = offset))
                }
            },
        )
        val viewModel = createViewModel(repo, pageSize = 2)
        val messages = mutableListOf<String>()
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()
        assertEquals(ExploreSortField.DATE, viewModel.uiState.value.sortField)
        assertEquals("cloud_d1", viewModel.resolveProjectionId("d1"))

        viewModel.onSortFieldClicked(ExploreSortField.TEMPERATURE)
        runCurrent()

        assertEquals(ExploreSortField.DATE, viewModel.uiState.value.sortField)
        assertEquals(SortDirection.Desc, viewModel.uiState.value.sortDirection)
        assertEquals(listOf("d1", "d2"), viewModel.uiState.value.tableItems.map { it.id })
        assertFalse(viewModel.uiState.value.isTableLoading)
        assertTrue(viewModel.uiState.value.hasMoreTableItems)
        assertEquals("cloud_d1", viewModel.resolveProjectionId("d1"))
        assertFlatProjectionOrder(viewModel, listOf("d1", "d2"))
        assertEquals(listOf(ExploreViewModel.TABLE_SERVER_UNREACHABLE_MESSAGE), messages)

        // Scrolling down after rollback continues loading DATE at offset 2.
        viewModel.loadMore()
        runCurrent()
        assertEquals(ExploreSortField.DATE, repo.tableCalls.last().sortField)
        assertEquals(2, repo.tableCalls.last().offset)
        assertEquals(listOf("d1", "d2", "d3", "d4"), viewModel.uiState.value.tableItems.map { it.id })
        assertFlatProjectionOrder(viewModel, listOf("d1", "d2", "d3", "d4"))
    }

    private fun assertFlatProjectionOrder(
        viewModel: ExploreViewModel,
        expectedCloudIds: List<String>,
    ) {
        val state = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(TimelineGroupingMode.FLAT, state.groupingMode)
        assertEquals(expectedCloudIds, state.items.map { it.cloudId })
    }

    private fun createViewModel(
        repo: FakeExploreRepository,
        coordinator: FakeMediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
        mediaRepository: MediaRepository = FakeMediaRepository(),
        isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
        pageSize: Int = ExploreRepository.DEFAULT_EXPLORE_TABLE_LIMIT,
    ): ExploreViewModel {
        val dispatchers = TestAppDispatchers(testDispatcher)
        return ExploreViewModel(
            exploreRepository = repo,
            mediaRepository = mediaRepository,
            mediaRefreshCoordinator = coordinator,
            remoteMediaHydrator = RemoteMediaHydrator(mediaRepository, dispatchers),
            dispatchers = dispatchers,
            isOnlineFlow = isOnlineFlow,
            serverUrlFlow = MutableStateFlow("http://localhost:5272"),
            pageSize = pageSize,
        ).also { createdViewModels += it }
    }

    private fun samplePage(
        ids: List<String>,
        total: Long,
        limit: Int = ExploreRepository.DEFAULT_EXPLORE_TABLE_LIMIT,
        offset: Int = 0,
    ): ExploreTablePage = ExploreTablePage(
        items = ids.mapIndexed { idx, id ->
            ExploreMediaItem(
                id = id,
                filename = "$id.jpg",
                isVideo = false,
                hasThumbnails = true,
                takenAtLocal = "2026-12-31T12:00:00",
                ratio = 1.5f,
                sortTimestamp = 1_000L + idx,
                timezoneOffsetMinutes = 0,
            )
        }.toImmutableList(),
        total = total,
        limit = limit,
        offset = offset,
    )

    private fun sampleHistograms(count: Long): ExploreHistograms = ExploreHistograms(
        dayOfWeek = persistentListOf(HistogramBar(key = 1, label = "Monday", count = count)),
        hourOfDay = persistentListOf(HistogramBar(key = 12, label = "12:00 - 13:00", count = count)),
        weekOfYear = persistentListOf(HistogramBar(key = 1, label = "Week 1", count = count)),
        maxDayCount = count.coerceAtLeast(1L),
        maxHourCount = count.coerceAtLeast(1L),
        maxWeekCount = count.coerceAtLeast(1L),
    )

    private data class TableCall(
        val sortField: ExploreSortField,
        val direction: SortDirection,
        val limit: Int,
        val offset: Int,
    )

    private class TrackingMediaRepository(
        private val delegate: FakeMediaRepository,
    ) : MediaRepository by delegate {
        val cloudIdBatches = mutableListOf<List<String>>()

        override suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity> {
            cloudIdBatches += cloudIds
            return delegate.getAllByCloudIds(cloudIds)
        }
    }

    private class FakeExploreRepository(
        private val histogramResults: MutableList<Result<ExploreHistograms>> = mutableListOf(),
        private val tableHandler: suspend (
            ExploreSortField,
            SortDirection,
            Int,
            Int,
        ) -> Result<ExploreTablePage> = { _, _, limit, offset ->
            Result.success(ExploreTablePage(persistentListOf(), total = 0L, limit = limit, offset = offset))
        },
    ) : ExploreRepository {
        private val _histograms = MutableStateFlow<ExploreHistograms?>(null)
        override val visitedPlaces: StateFlow<ImmutableList<VisitedPlace>?> = MutableStateFlow(null)
        override val histograms: StateFlow<ExploreHistograms?> = _histograms

        val histogramCalls = mutableListOf<Boolean>()
        val tableCalls = mutableListOf<TableCall>()

        override suspend fun ensureVisitedPlacesLoaded(force: Boolean): Result<ImmutableList<VisitedPlace>> = Result.success(persistentListOf())

        override suspend fun ensureHistogramsLoaded(force: Boolean): Result<ExploreHistograms> {
            histogramCalls += force
            val result = if (histogramResults.isNotEmpty()) {
                histogramResults.removeAt(0)
            } else {
                Result.success(
                    ExploreHistograms(
                        dayOfWeek = persistentListOf(),
                        hourOfDay = persistentListOf(),
                        weekOfYear = persistentListOf(),
                        maxDayCount = 1L,
                        maxHourCount = 1L,
                        maxWeekCount = 1L,
                    ),
                )
            }
            result.onSuccess { _histograms.value = it }
            return result
        }

        override suspend fun getLocationDetails(locationKey: String, force: Boolean): Result<LocationDetails> = Result.failure(UnsupportedOperationException())

        override suspend fun getExploreTable(
            sortField: ExploreSortField,
            direction: SortDirection,
            limit: Int,
            offset: Int,
            includeTotal: Boolean,
        ): Result<ExploreTablePage> {
            tableCalls += TableCall(sortField, direction, limit, offset)
            return tableHandler(sortField, direction, limit, offset)
        }

        override fun clearInMemoryState() {
            _histograms.value = null
        }
    }
}
