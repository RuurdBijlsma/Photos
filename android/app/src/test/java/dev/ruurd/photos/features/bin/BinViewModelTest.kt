package dev.ruurd.photos.features.bin

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.dto.SystemStatsDto
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.testing.FakeBinRepository
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class BinViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val dispatchers = TestAppDispatchers(testDispatcher)
    private val createdViewModels = mutableListOf<BinViewModel>()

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
    fun `allowFileDeletion is reflected in uiState and system stats are refreshed on init`() = testScope.runTest {
        val repo = FakeBinRepository(initialAllowFileDeletion = false)
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertFalse(viewModel.uiState.value.allowFileDeletion)
        assertEquals(1, repo.refreshSystemStatsCalls)

        repo.setAllowFileDeletion(true)
        runCurrent()
        assertTrue(viewModel.uiState.value.allowFileDeletion)
    }

    @Test
    fun `hydrates trash items into flat cloud-only projections in server order`() = testScope.runTest {
        val repo = FakeBinRepository(initialAllowFileDeletion = true)
        repo.trashResults += Result.success(
            listOf(trashItem("c2", 2_000L), trashItem("c1", 1_000L)),
        )
        val mediaRepo = FakeMediaRepository().apply {
            upsert(
                dev.ruurd.photos.core.database.entity.MediaEntity(
                    id = "local_c1",
                    cloudId = "c1",
                    localContentUri = "content://media/c1",
                    syncStatus = dev.ruurd.photos.core.database.entity.SyncStatus.SYNCED,
                ),
            )
        }
        val viewModel = createViewModel(repo, mediaRepo = mediaRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c2", "cloud_c1"), loaded.items.map { it.id })
        assertTrue(loaded.items.all { it.localContentUri == null })
        assertEquals(2, viewModel.uiState.value.itemCount)
        assertFalse(viewModel.uiState.value.isLoading)
    }

    @Test
    fun `restoreSelection restores selected cloud ids and clears selection`() = testScope.runTest {
        val repo = FakeBinRepository(initialAllowFileDeletion = true)
        repo.trashResults += Result.success(
            listOf(trashItem("c1", 2_000L), trashItem("c2", 1_000L)),
        )
        val viewModel = createViewModel(repo)
        val messages = mutableListOf<String>()
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        runCurrent()

        viewModel.startSelection("cloud_c1")
        viewModel.restoreSelection()
        runCurrent()

        assertEquals(listOf(listOf("c1")), repo.restoreCalls)
        assertFalse(viewModel.selection.state.value.isSelectionMode)
        assertEquals(listOf("Restored 1 item."), messages)
        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c2"), loaded.items.map { it.id })
        assertEquals(1, viewModel.uiState.value.itemCount)
    }

    @Test
    fun `hardDeleteSelection permanently deletes selected cloud ids and reports plural message`() = testScope.runTest {
        val repo = FakeBinRepository(initialAllowFileDeletion = true)
        repo.trashResults += Result.success(
            listOf(trashItem("c1", 3_000L), trashItem("c2", 2_000L), trashItem("c3", 1_000L)),
        )
        val viewModel = createViewModel(repo)
        val messages = mutableListOf<String>()
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        runCurrent()

        viewModel.startSelection("cloud_c1")
        viewModel.toggleSelection("cloud_c2")
        viewModel.hardDeleteSelection()
        runCurrent()

        assertEquals(listOf(listOf("c1", "c2")), repo.hardDeleteCalls)
        assertFalse(viewModel.selection.state.value.isSelectionMode)
        assertEquals(listOf("Deleted 2 items permanently."), messages)
        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c3"), loaded.items.map { it.id })
    }

    @Test
    fun `emptyBin permanently deletes every trashed item`() = testScope.runTest {
        val repo = FakeBinRepository(initialAllowFileDeletion = true)
        repo.trashResults += Result.success(
            listOf(trashItem("c1", 2_000L), trashItem("c2", 1_000L)),
        )
        val viewModel = createViewModel(repo)
        val messages = mutableListOf<String>()
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        runCurrent()

        viewModel.emptyBin()
        runCurrent()

        assertEquals(listOf(listOf("c1", "c2")), repo.hardDeleteCalls)
        assertEquals(listOf("Bin emptied."), messages)
        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(loaded.items.isEmpty())
        assertEquals(0, viewModel.uiState.value.itemCount)
    }

    @Test
    fun `failed hard delete surfaces failure message and keeps selection`() = testScope.runTest {
        val repo = FakeBinRepository(initialAllowFileDeletion = true)
        repo.trashResults += Result.success(listOf(trashItem("c1", 1_000L)))
        repo.hardDeleteResult = Result.failure(IOException("network"))
        val viewModel = createViewModel(repo)
        val messages = mutableListOf<String>()
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        runCurrent()

        viewModel.startSelection("cloud_c1")
        viewModel.hardDeleteSelection()
        runCurrent()

        assertEquals(1, messages.size)
        assertTrue(messages.single().contains("connection", ignoreCase = true))
        assertTrue(viewModel.selection.state.value.isSelectionMode)
        assertEquals(1, viewModel.uiState.value.itemCount)
    }

    @Test
    fun `initial network error unblocks projection to Loaded empty list and sets error message`() = testScope.runTest {
        val repo = FakeBinRepository()
        repo.trashResults += Result.failure(IOException("timeout"))
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(loaded.items.isEmpty())
        assertFalse(viewModel.uiState.value.isLoading)
        assertNotNull(viewModel.uiState.value.errorMessage)

        repo.trashResults += Result.success(listOf(trashItem("c1", 1_000L)))
        viewModel.refresh()
        runCurrent()

        assertNull(viewModel.uiState.value.errorMessage)
        assertEquals(1, viewModel.uiState.value.itemCount)
    }

    @Test
    fun `offline initial load unblocks projection and reloads on reconnect`() = testScope.runTest {
        val online = MutableStateFlow(false)
        val repo = FakeBinRepository()
        repo.trashResults += Result.success(listOf(trashItem("c1", 1_000L)))
        val viewModel = createViewModel(repo, isOnlineFlow = online)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val offlineProjection = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(offlineProjection.items.isEmpty())
        assertTrue(viewModel.uiState.value.errorMessage?.contains("offline", ignoreCase = true) == true)

        online.value = true
        runCurrent()

        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c1"), loaded.items.map { it.id })
        assertNull(viewModel.uiState.value.errorMessage)
        assertEquals(1, repo.refreshSystemStatsCalls)
    }

    @Test
    fun `refresh retries system stats so allowFileDeletion updates on reconnect and manual refresh`() = testScope.runTest {
        val online = MutableStateFlow(false)
        val repo = FakeBinRepository(initialAllowFileDeletion = false)
        repo.trashResults += Result.success(listOf(trashItem("c1", 1_000L)))
        val viewModel = createViewModel(repo, isOnlineFlow = online)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertFalse(viewModel.uiState.value.allowFileDeletion)
        assertEquals(0, repo.refreshSystemStatsCalls)

        online.value = true
        runCurrent()
        assertEquals(1, repo.refreshSystemStatsCalls)

        repo.setAllowFileDeletion(true)
        viewModel.refresh()
        runCurrent()
        assertEquals(2, repo.refreshSystemStatsCalls)
        assertTrue(viewModel.uiState.value.allowFileDeletion)
    }

    @Test
    fun `in-flight refresh discarded when removedBinCloudIds arrives and refetches fresh list`() = testScope.runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val repo = object : dev.ruurd.photos.domain.repository.BinRepository {
            private val backing = FakeBinRepository(initialAllowFileDeletion = true)
            override val allowFileDeletion = backing.allowFileDeletion
            override val removedBinCloudIds = backing.removedBinCloudIds
            override suspend fun getTrashItems(): Result<List<SimpleTimelineItem>> {
                calls++
                return when (calls) {
                    1 -> Result.success(listOf(trashItem("c1", 2_000L), trashItem("c2", 1_000L)))

                    2 -> {
                        gate.await()
                        Result.success(listOf(trashItem("c1", 2_000L), trashItem("c2", 1_000L)))
                    }

                    else -> Result.success(listOf(trashItem("c2", 1_000L)))
                }
            }
            override suspend fun refreshSystemStats(): Result<SystemStatsDto> = backing.refreshSystemStats()
            override suspend fun restore(cloudIds: List<String>) = backing.restore(cloudIds)
            override suspend fun hardDelete(cloudIds: List<String>) = backing.hardDelete(cloudIds)
            override fun clearSessionState() = backing.clearSessionState()
            fun emitRemoved(ids: Set<String>) = backing.emitRemoved(ids)
        }
        val viewModel = BinViewModel(
            binRepository = repo,
            mediaRepository = FakeMediaRepository(),
            mediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
            remoteMediaHydrator = RemoteMediaHydrator(FakeMediaRepository(), dispatchers),
            calculateTimelineLayoutUseCase = CalculateTimelineLayoutUseCase(),
            dispatchers = dispatchers,
            isOnlineFlow = MutableStateFlow(true),
            serverUrlFlow = MutableStateFlow("http://example.test"),
            initialWidthPx = 1080,
            initialDensity = 3f,
        ).also { createdViewModels += it }
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        assertEquals(1, calls)

        // Start a refresh that will return stale [c1, c2].
        viewModel.refresh()
        runCurrent()
        assertEquals(2, calls)

        // While it is in flight, c1 is removed from Bin.
        repo.emitRemoved(setOf("c1"))
        runCurrent()
        assertEquals(
            listOf("cloud_c2"),
            (viewModel.projectionSource.state.value as TimelineProjectionState.Loaded).items.map { it.id },
        )

        // Completing the stale response must not resurrect c1; it refetches [c2].
        gate.complete(Unit)
        runCurrent()
        assertEquals(3, calls)
        assertEquals(
            listOf("cloud_c2"),
            (viewModel.projectionSource.state.value as TimelineProjectionState.Loaded).items.map { it.id },
        )
    }

    @Test
    fun `subsequent refresh failure keeps loaded items and emits snackbar message`() = testScope.runTest {
        val repo = FakeBinRepository()
        repo.trashResults += Result.success(listOf(trashItem("c1", 1_000L)))
        repo.trashResults += Result.failure(IOException("timeout"))
        val viewModel = createViewModel(repo)
        val messages = mutableListOf<String>()
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        runCurrent()

        viewModel.refresh()
        runCurrent()

        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c1"), loaded.items.map { it.id })
        assertEquals(1, messages.size)
        assertTrue(messages.single().contains("connection", ignoreCase = true))
    }

    @Test
    fun `removedBinCloudIds drops matching item immediately and ignores unrelated timeline deletes`() = testScope.runTest {
        val repo = FakeBinRepository()
        repo.trashResults += Result.success(
            listOf(trashItem("c1", 2_000L), trashItem("c2", 1_000L)),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val viewModel = createViewModel(repo, coordinator = coordinator)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = listOf("c1"))
        runCurrent()
        val afterDelete = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c1", "cloud_c2"), afterDelete.items.map { it.id })

        repo.emitRemoved(setOf("c1"))
        runCurrent()
        val afterRemoved = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c2"), afterRemoved.items.map { it.id })
    }

    @Test
    fun `grid scale defaults to normal squares and preview and commit update the bin scale`() = testScope.runTest {
        val repo = FakeBinRepository()
        repo.trashResults += Result.success(listOf(trashItem("c1", 1_000L)))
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
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, prefs.preferences.value.gridScale(GridScaleViewer.BIN))
    }

    private fun createViewModel(
        repo: FakeBinRepository,
        isOnlineFlow: MutableStateFlow<Boolean> = MutableStateFlow(true),
        coordinator: FakeMediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
        mediaRepo: FakeMediaRepository = FakeMediaRepository(),
        gridScalePreferencesSource: InMemoryGridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
    ): BinViewModel = BinViewModel(
        binRepository = repo,
        mediaRepository = mediaRepo,
        mediaRefreshCoordinator = coordinator,
        remoteMediaHydrator = RemoteMediaHydrator(mediaRepo, dispatchers),
        calculateTimelineLayoutUseCase = CalculateTimelineLayoutUseCase(),
        dispatchers = dispatchers,
        isOnlineFlow = isOnlineFlow,
        serverUrlFlow = MutableStateFlow("http://example.test"),
        initialWidthPx = 1080,
        initialDensity = 3f,
        gridScalePreferencesSource = gridScalePreferencesSource,
    ).also {
        createdViewModels += it
        it.onViewportChanged(1080, 3f)
    }

    private fun trashItem(id: String, sortTimestamp: Long): SimpleTimelineItem = SimpleTimelineItem.newBuilder()
        .setId(id)
        .setRatio(1.5f)
        .setSortTimestamp(sortTimestamp)
        .setHasThumbnails(true)
        .build()
}
