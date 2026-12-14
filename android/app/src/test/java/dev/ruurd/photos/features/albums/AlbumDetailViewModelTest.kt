package dev.ruurd.photos.features.albums

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.database.entity.AlbumEntity
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.network.dto.SmallUserDto
import dev.ruurd.photos.domain.model.AlbumAccessLostException
import dev.ruurd.photos.domain.model.AlbumCollaboratorInfo
import dev.ruurd.photos.domain.model.AlbumHydratedMedia
import dev.ruurd.photos.domain.model.AlbumRefreshResult
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumDetailViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `date sorting groups by month and added or custom sorting stays flat`() {
        assertEquals(
            TimelineGroupingMode.BY_MONTH,
            AlbumDetailViewModel.groupingModeFor(AlbumSort.DateAsc),
        )
        assertEquals(
            TimelineGroupingMode.BY_MONTH,
            AlbumDetailViewModel.groupingModeFor(AlbumSort.DateDesc),
        )
        assertEquals(
            TimelineGroupingMode.FLAT,
            AlbumDetailViewModel.groupingModeFor(AlbumSort.AddedAsc),
        )
        assertEquals(
            TimelineGroupingMode.FLAT,
            AlbumDetailViewModel.groupingModeFor(AlbumSort.AddedDesc),
        )
        assertEquals(
            TimelineGroupingMode.FLAT,
            AlbumDetailViewModel.groupingModeFor(AlbumSort.None),
        )
    }

    @Test
    fun `switching from custom sort to date sort waits for hydrated items before grouping by month`() = testScope.runTest {
        val repository = AlbumViewModelTestRepository().apply {
            album.value = ownerAlbum().copy(sortMode = AlbumSort.None)
            media.value = AlbumHydratedMedia(
                items = persistentListOf(
                    mediaItem("a", "c1", yearMonth = 200012),
                    mediaItem("b", "c2", yearMonth = 202505),
                    mediaItem("c", "c3", yearMonth = 200012),
                ),
                sortMode = AlbumSort.None,
            )
        }
        val viewModel = createViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals(TimelineGroupingMode.FLAT, viewModel.uiState.value.layout.groupingMode)

        // Album summary updates immediately ahead of the 150 ms debounced media stream.
        repository.album.value = ownerAlbum().copy(sortMode = AlbumSort.DateDesc)
        runCurrent()

        val intermediateLayout = viewModel.uiState.value.layout
        assertEquals(TimelineGroupingMode.FLAT, intermediateLayout.groupingMode)
        assertEquals(
            intermediateLayout.rows.size,
            intermediateLayout.rows.map { it.id }.distinct().size,
        )

        repository.media.value = AlbumHydratedMedia(
            items = persistentListOf(
                mediaItem("b", "c2", yearMonth = 202505),
                mediaItem("a", "c1", yearMonth = 200012),
                mediaItem("c", "c3", yearMonth = 200012),
            ),
            sortMode = AlbumSort.DateDesc,
        )
        advanceTimeBy(150L)
        runCurrent()

        val finalLayout = viewModel.uiState.value.layout
        assertEquals(TimelineGroupingMode.BY_MONTH, finalLayout.groupingMode)
        assertEquals(finalLayout.rows.size, finalLayout.rows.map { it.id }.distinct().size)
        viewModel.clearForTest()
    }

    @Test
    fun `io refresh failure keeps cached album and media visible`() = testScope.runTest {
        val repository = AlbumViewModelTestRepository().apply {
            album.value = ownerAlbum()
            media.value = AlbumHydratedMedia(items = persistentListOf(mediaItem("cached", "c1")))
            refreshResult = Result.failure(IOException("offline"))
        }
        val viewModel = createViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals("Trip", viewModel.uiState.value.album?.name)
        assertEquals(listOf("cached"), viewModel.uiState.value.hydratedItems.map { it.id })
        assertTrue(viewModel.uiState.value.isOfflineNotice)
        viewModel.clearForTest()
    }

    @Test
    fun `403 or 404 refresh result emits navigate back even if collected after init`() = testScope.runTest {
        val repository = AlbumViewModelTestRepository().apply {
            album.value = ownerAlbum()
            refreshResult = Result.failure(AlbumAccessLostException(403))
        }
        val viewModel = createViewModel(repository)
        runCurrent()

        val events = Channel<AlbumDetailEvent>(Channel.UNLIMITED)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events.send(it) }
        }
        runCurrent()

        val event = events.tryReceive().getOrNull()
        assertTrue(event is AlbumDetailEvent.NavigateBack)
        assertEquals(
            "Album is no longer available.",
            (event as AlbumDetailEvent.NavigateBack).message,
        )
        viewModel.clearForTest()
    }

    @Test
    fun `unowned-only selection has no owned cloud media`() = testScope.runTest {
        val repository = AlbumViewModelTestRepository().apply {
            album.value = ownerAlbum()
            media.value = AlbumHydratedMedia(
                items = persistentListOf(mediaItem("shared", "cloud-shared", SyncStatus.CLOUD_ONLY)),
                unownedMediaIds = setOf("shared"),
            )
        }
        val viewModel = createViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.toggleSelection("shared")
        val summary = viewModel.selectionSummary()

        assertTrue(summary.hasCloud)
        assertTrue(summary.hasUnownedCloud)
        assertFalse(summary.hasOwnedCloud)
        viewModel.clearForTest()
    }

    @Test
    fun `remove selected sends server and pending ids and clears selection`() = testScope.runTest {
        val repository = AlbumViewModelTestRepository().apply {
            album.value = ownerAlbum()
            media.value = AlbumHydratedMedia(
                items = persistentListOf(
                    mediaItem("server", "c1", SyncStatus.CLOUD_ONLY),
                    mediaItem("pending", null, SyncStatus.LOCAL_ONLY),
                ),
                pendingMediaIds = setOf("pending"),
            )
        }
        val viewModel = createViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.selectAll()
        viewModel.removeSelectedFromAlbum()
        runCurrent()

        assertEquals(setOf("server", "pending"), repository.lastRemovedIds?.toSet())
        assertFalse(viewModel.selection.state.value.isSelectionMode)
        viewModel.clearForTest()
    }

    @Test
    fun `reorder excludes pending items and retains draft when save fails`() = testScope.runTest {
        val repository = AlbumViewModelTestRepository().apply {
            album.value = ownerAlbum()
            media.value = AlbumHydratedMedia(
                items = persistentListOf(
                    mediaItem("first", "c1", SyncStatus.CLOUD_ONLY),
                    mediaItem("second", "c2", SyncStatus.CLOUD_ONLY),
                    mediaItem("pending", null, SyncStatus.LOCAL_ONLY),
                ),
                pendingMediaIds = setOf("pending"),
            )
            reorderResult = Result.failure(IOException("network"))
        }
        val viewModel = createViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.enterReorderMode()
        assertEquals(listOf("first", "second"), viewModel.reorderState.value.draftItems.map { it.id })
        assertEquals(1, viewModel.reorderState.value.excludedPendingCount)

        viewModel.moveReorderItem("first", "second")
        viewModel.saveReorder()
        runCurrent()

        assertEquals(listOf("c2", "c1"), repository.lastReorderedCloudIds)
        assertEquals(listOf("second", "first"), viewModel.reorderState.value.draftItems.map { it.id })
        assertTrue(viewModel.reorderState.value.isReordering)
        assertFalse(viewModel.reorderState.value.isSaving)

        repository.reorderResult = Result.success(Unit)
        viewModel.saveReorder()
        runCurrent()
        assertFalse(viewModel.reorderState.value.isReordering)
        viewModel.clearForTest()
    }

    @Test
    fun `candidate list omits album owner and existing collaborators`() = testScope.runTest {
        val repository = AlbumViewModelTestRepository().apply {
            album.value = ownerAlbum()
            refreshResult = Result.success(
                AlbumRefreshResult(
                    AlbumEntity(id = "album", ownerId = 1, name = "Trip"),
                    collaborators = listOf(
                        AlbumCollaboratorInfo(
                            id = 31,
                            userId = 7,
                            name = "Existing",
                            role = AlbumRole.Viewer,
                        ),
                    ),
                ),
            )
            candidateUsers = listOf(
                SmallUserDto(id = 1, name = "Owner"),
                SmallUserDto(id = 7, name = "Existing"),
                SmallUserDto(id = 9, name = "Available"),
            )
        }
        val viewModel = createViewModel(repository)
        val events = Channel<AlbumDetailEvent>(Channel.UNLIMITED)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events.send(it) }
        }
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.loadCandidateUsers()
        runCurrent()

        assertEquals(listOf(9), viewModel.collaboratorSheetState.value.candidateUsers.map { it.id })

        viewModel.addCollaborator(9, AlbumRole.Contributor)
        runCurrent()
        viewModel.updateCollaboratorRole(9, AlbumRole.Viewer)
        runCurrent()
        viewModel.removeCollaborator(collaboratorId = 44L, isSelf = false)
        runCurrent()
        viewModel.removeCollaborator(collaboratorId = 45L, isSelf = true)
        runCurrent()

        assertEquals(
            listOf(
                Triple(9, AlbumRole.Contributor, "album"),
                Triple(9, AlbumRole.Viewer, "album"),
            ),
            repository.collaboratorMutations,
        )
        assertEquals(listOf(44L to false, 45L to true), repository.removedCollaborators)
        assertEquals(4, repository.refreshCalls)
        val emitted = List(4) { events.tryReceive().getOrNull() }
        assertTrue(emitted.last() is AlbumDetailEvent.NavigateBack)
        viewModel.clearForTest()
    }

    private fun createViewModel(
        repository: AlbumViewModelTestRepository,
        isOnline: Boolean = true,
    ): AlbumDetailViewModel {
        val projectionSource = object : TimelineProjectionSource {
            override val state = MutableStateFlow<TimelineProjectionState>(TimelineProjectionState.Loading)
        }
        return AlbumDetailViewModel(
            albumId = "album",
            albumRepository = repository,
            timelineProjectionStore = projectionSource,
            calculateTimelineLayoutUseCase = CalculateTimelineLayoutUseCase(),
            uploadQueueStore = FakeUploadQueueStore(),
            dispatchers = TestAppDispatchers(testDispatcher),
            isOnlineFlow = MutableStateFlow(isOnline),
            currentUserIdFlow = MutableStateFlow(1),
            initialWidthPx = 400,
            initialDensity = 1f,
        )
    }

    private fun ownerAlbum() = AlbumSummary(
        id = "album",
        ownerId = 1,
        name = "Trip",
        mediaCount = 2,
        userRole = AlbumRole.Owner,
    )

    private fun mediaItem(
        id: String,
        cloudId: String?,
        syncStatus: SyncStatus = SyncStatus.SYNCED,
        yearMonth: Int = 202612,
    ) = TimelineMediaProjection(
        id = id,
        cloudId = cloudId,
        localContentUri = if (cloudId == null) "content://$id" else null,
        yearMonth = yearMonth,
        ratio = 1.5f,
        isVideo = false,
        durationMs = null,
        hasThumbnails = true,
        syncStatus = syncStatus,
        sortTimestamp = 1_000L,
    )
}

private fun AlbumDetailViewModel.clearForTest() {
    viewModelScope.cancel()
}
