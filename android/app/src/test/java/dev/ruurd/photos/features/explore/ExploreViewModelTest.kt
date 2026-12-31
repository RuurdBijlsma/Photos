package dev.ruurd.photos.features.explore

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.ExploreHistograms
import dev.ruurd.photos.domain.model.ExploreSortField
import dev.ruurd.photos.domain.model.ExploreTablePage
import dev.ruurd.photos.domain.model.HistogramBar
import dev.ruurd.photos.domain.model.LocationDetails
import dev.ruurd.photos.domain.model.VisitedPlace
import dev.ruurd.photos.domain.repository.ExploreRepository
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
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
        assertNull(viewModel.uiState.value.histograms)
        assertFalse(viewModel.uiState.value.isHistogramsLoading)
    }

    @Test
    fun `ensureLoaded fetches histograms once on first open and skips duplicate clean load`() = testScope.runTest {
        val sample = sampleHistograms(count = 12L)
        val repo = FakeExploreRepository(
            histogramResults = mutableListOf(Result.success(sample)),
        )
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()

        assertEquals(listOf(false), repo.histogramCalls)
        assertEquals(sample, viewModel.uiState.value.histograms)
        assertNull(viewModel.uiState.value.histogramsErrorMessage)
        assertFalse(viewModel.uiState.value.isHistogramsLoading)

        viewModel.ensureLoaded()
        viewModel.onResume()
        runCurrent()

        assertEquals(listOf(false), repo.histogramCalls)
    }

    @Test
    fun `onResume refreshes with force true when cloud items change marks histograms dirty`() = testScope.runTest {
        val first = sampleHistograms(count = 10L)
        val second = sampleHistograms(count = 15L)
        val coordinator = FakeMediaRefreshCoordinator()
        val repo = FakeExploreRepository(
            histogramResults = mutableListOf(Result.success(first), Result.success(second)),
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

        // Real change marks dirty and triggers forced refresh on resume.
        coordinator.onCloudItemsChanged(upserted = listOf("cloud-1"), deleted = emptyList())
        runCurrent()
        viewModel.onResume()
        runCurrent()

        assertEquals(listOf(false, true), repo.histogramCalls)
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
    fun `offline state isolates error without calling repository and recovers when online`() = testScope.runTest {
        val onlineFlow = MutableStateFlow(false)
        val sample = sampleHistograms(count = 7L)
        val repo = FakeExploreRepository(
            histogramResults = mutableListOf(Result.success(sample)),
        )
        val viewModel = createViewModel(repo, isOnlineFlow = onlineFlow)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()

        assertTrue(repo.histogramCalls.isEmpty())
        assertFalse(viewModel.uiState.value.isOnline)
        assertNull(viewModel.uiState.value.histograms)
        assertEquals(ExploreViewModel.OFFLINE_LOAD_MESSAGE, viewModel.uiState.value.histogramsErrorMessage)

        onlineFlow.value = true
        runCurrent()

        assertTrue(viewModel.uiState.value.isOnline)
        assertEquals(listOf(false), repo.histogramCalls)
        assertEquals(sample, viewModel.uiState.value.histograms)
        assertNull(viewModel.uiState.value.histogramsErrorMessage)
    }

    @Test
    fun `server error with no cache sets isolated error message and retry succeeds`() = testScope.runTest {
        val sample = sampleHistograms(count = 9L)
        val repo = FakeExploreRepository(
            histogramResults = mutableListOf(
                Result.failure(IllegalStateException("HTTP 500")),
                Result.success(sample),
            ),
        )
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.ensureLoaded()
        runCurrent()

        assertNull(viewModel.uiState.value.histograms)
        assertEquals(ExploreViewModel.LOAD_ERROR_MESSAGE, viewModel.uiState.value.histogramsErrorMessage)

        viewModel.retryHistograms()
        runCurrent()

        assertEquals(sample, viewModel.uiState.value.histograms)
        assertNull(viewModel.uiState.value.histogramsErrorMessage)
        assertEquals(listOf(false, false), repo.histogramCalls)
    }

    private fun createViewModel(
        repo: FakeExploreRepository,
        coordinator: FakeMediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
        isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    ): ExploreViewModel = ExploreViewModel(
        exploreRepository = repo,
        mediaRefreshCoordinator = coordinator,
        isOnlineFlow = isOnlineFlow,
    ).also { createdViewModels += it }

    private fun sampleHistograms(count: Long): ExploreHistograms = ExploreHistograms(
        dayOfWeek = persistentListOf(HistogramBar(key = 1, label = "Monday", count = count)),
        hourOfDay = persistentListOf(HistogramBar(key = 12, label = "12:00 - 13:00", count = count)),
        weekOfYear = persistentListOf(HistogramBar(key = 1, label = "Week 1", count = count)),
        maxDayCount = count.coerceAtLeast(1L),
        maxHourCount = count.coerceAtLeast(1L),
        maxWeekCount = count.coerceAtLeast(1L),
    )

    private class FakeExploreRepository(
        private val histogramResults: MutableList<Result<ExploreHistograms>> = mutableListOf(),
    ) : ExploreRepository {
        private val _histograms = MutableStateFlow<ExploreHistograms?>(null)
        override val visitedPlaces: StateFlow<ImmutableList<VisitedPlace>?> = MutableStateFlow(null)
        override val histograms: StateFlow<ExploreHistograms?> = _histograms

        val histogramCalls = mutableListOf<Boolean>()

        override suspend fun ensureVisitedPlacesLoaded(force: Boolean): Result<ImmutableList<VisitedPlace>> = Result.success(persistentListOf())

        override suspend fun ensureHistogramsLoaded(force: Boolean): Result<ExploreHistograms> {
            histogramCalls += force
            val result = if (histogramResults.isNotEmpty()) {
                histogramResults.removeAt(0)
            } else {
                Result.failure(IllegalStateException("No queued histogram result"))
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
        ): Result<ExploreTablePage> = Result.failure(UnsupportedOperationException())

        override fun clearInMemoryState() {
            _histograms.value = null
        }
    }
}
