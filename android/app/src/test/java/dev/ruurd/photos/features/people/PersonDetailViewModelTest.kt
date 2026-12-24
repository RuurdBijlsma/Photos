package dev.ruurd.photos.features.people

import android.content.Intent
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.MediaFileSharer
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.MediaShareItem
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.image.MemoryCacheKeyRegistry
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.GridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.MonthHeaderUiItem
import dev.ruurd.photos.domain.model.PeopleInvalidation
import dev.ruurd.photos.domain.model.PeopleLoadState
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.PersonMedia
import dev.ruurd.photos.domain.model.PersonNotFoundException
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.repository.BackupWorkConstraints
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.repository.UploadWorkPolicy
import dev.ruurd.photos.domain.repository.UploadWorkState
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import dev.ruurd.photos.domain.usecase.MediaSelectionUseCase
import dev.ruurd.photos.testing.FakeDeviceMediaDeleter
import dev.ruurd.photos.testing.FakeFullResFileStore
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakePeopleRepository
import dev.ruurd.photos.testing.FakeShareFileStore
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PersonDetailViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val dispatchers = TestAppDispatchers(testDispatcher)
    private val createdViewModels = mutableListOf<PersonDetailViewModel>()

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
    fun `cached person renders immediately and identical silent refresh skips rehydration`() = testScope.runTest {
        val backing = FakeMediaRepository()
        val mediaRepo = CountingMediaRepository(backing)
        val cached = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a")),
            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
        )
        val gate = CompletableDeferred<Result<PersonMedia>>()
        val repo = FakePeopleRepository().apply {
            personMedia.value = mapOf("p1" to cached)
            refreshPersonMediaHandler = { _, _ -> gate.await() }
        }
        val viewModel = createViewModel(repo, mediaRepository = mediaRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals("Ada", viewModel.uiState.value.person?.displayName)
        assertEquals(listOf("cloud_c1"), viewModel.uiState.value.hydratedItems.map { it.id })
        assertEquals(listOf("p1" to true), repo.refreshPersonMediaCalls)
        assertTrue(viewModel.uiState.value.isRefreshing)
        assertEquals(1, mediaRepo.cloudLookupCalls)

        gate.complete(Result.success(cached))
        runCurrent()

        assertFalse(viewModel.uiState.value.isRefreshing)
        assertEquals(1, mediaRepo.cloudLookupCalls)
        assertEquals(listOf("cloud_c1"), viewModel.uiState.value.hydratedItems.map { it.id })
    }

    @Test
    fun `no cache loads sorted BY_MONTH items linking the canonical Room row`() = testScope.runTest {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(
                MediaEntity(
                    id = "local_1",
                    cloudId = "c1",
                    localContentUri = "content://media/1",
                    yearMonth = 202612,
                    sortTimestamp = 2_000L,
                    ratio = 1.5f,
                    hasThumbnails = true,
                    syncStatus = SyncStatus.SYNCED,
                ),
            )
        }
        val media = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a")),
            items = persistentListOf(
                item("c2", sortTimestamp = 1_000L),
                item("c1", sortTimestamp = 2_000L),
            ),
        )
        val repo = FakePeopleRepository().apply {
            refreshPersonMediaHandler = { _, _ -> Result.success(media) }
        }
        val viewModel = createViewModel(repo, mediaRepository = mediaRepo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
        assertEquals(listOf("local_1", "cloud_c2"), state.hydratedItems.map { it.id })
        assertEquals("content://media/1", state.hydratedItems.first().localContentUri)
        assertTrue(state.layout.rows.isNotEmpty())
        val projection = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("local_1", "cloud_c2"), projection.items.map { it.id })
    }

    @Test
    fun `empty person resolves to Loaded empty list without error`() = testScope.runTest {
        val repo = FakePeopleRepository().apply {
            refreshPersonMediaHandler = { _, _ ->
                Result.success(
                    PersonMedia(
                        person = person("p1", "Ada", clusters = listOf("cl_a"), photoCount = 0),
                        items = persistentListOf(),
                    ),
                )
            }
        }
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val projection = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(projection.items.isEmpty())
        assertFalse(viewModel.uiState.value.isLoading)
        assertNull(viewModel.uiState.value.errorMessage)
        assertFalse(viewModel.uiState.value.personMissing)
        assertEquals("Ada", viewModel.uiState.value.person?.displayName)
    }

    @Test
    fun `404 sets non-retryable missing state and clears stale items`() = testScope.runTest {
        val repo = FakePeopleRepository().apply {
            personMedia.value = mapOf(
                "p1" to PersonMedia(
                    person = person("p1", "Ada", clusters = listOf("cl_a")),
                    items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
                ),
            )
            refreshPersonMediaHandler = { _, _ -> Result.failure(PersonNotFoundException()) }
        }
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        advanceTimeBy(150L)
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state.personMissing)
        assertNull(state.person)
        assertNull(state.errorMessage)
        assertFalse(state.isLoading)
        assertTrue(state.hydratedItems.isEmpty())
        val projection = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(projection.items.isEmpty())

        viewModel.refresh()
        runCurrent()

        assertEquals(1, repo.refreshPersonMediaCalls.size)
        assertTrue(viewModel.uiState.value.personMissing)
    }

    @Test
    fun `network error on first load exposes retry and recovers`() = testScope.runTest {
        var attempts = 0
        val repo = FakePeopleRepository().apply {
            refreshPersonMediaHandler = { _, _ ->
                attempts++
                if (attempts == 1) {
                    Result.failure(IOException("timeout"))
                } else {
                    Result.success(
                        PersonMedia(
                            person = person("p1", "Ada", clusters = listOf("cl_a")),
                            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
                        ),
                    )
                }
            }
        }
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertFalse(viewModel.uiState.value.isLoading)
        assertNotNull(viewModel.uiState.value.errorMessage)
        assertTrue(viewModel.uiState.value.hydratedItems.isEmpty())
        val failedProjection = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(failedProjection.items.isEmpty())

        viewModel.refresh()
        runCurrent()
        advanceTimeBy(150L)
        runCurrent()

        assertEquals(listOf("cloud_c1"), viewModel.uiState.value.hydratedItems.map { it.id })
        assertNull(viewModel.uiState.value.errorMessage)
        assertEquals(2, attempts)
    }

    @Test
    fun `network error with cached person retains items and surfaces silent and manual feedback`() = testScope.runTest {
        val cached = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a")),
            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
        )
        val repo = FakePeopleRepository().apply {
            personMedia.value = mapOf("p1" to cached)
            refreshPersonMediaHandler = { _, _ -> Result.failure(IOException("offline")) }
        }
        val viewModel = createViewModel(repo)
        val events = Channel<PersonDetailEvent>(Channel.UNLIMITED)
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events.send(it) }
        }
        runCurrent()

        assertEquals("Ada", viewModel.uiState.value.person?.displayName)
        assertEquals(listOf("cloud_c1"), viewModel.uiState.value.hydratedItems.map { it.id })
        assertTrue(viewModel.uiState.value.isOfflineNotice)
        assertFalse(viewModel.uiState.value.isRefreshing)
        assertNull(events.tryReceive().getOrNull())

        viewModel.refresh()
        runCurrent()

        val event = events.tryReceive().getOrNull() as PersonDetailEvent.ShowMessage
        assertEquals("Couldn't reach server. Showing cached person.", event.message)
        assertEquals(listOf("cloud_c1"), viewModel.uiState.value.hydratedItems.map { it.id })
    }

    @Test
    fun `offline without cache shows connect message and refreshes on reconnect`() = testScope.runTest {
        val online = MutableStateFlow(false)
        val repo = FakePeopleRepository().apply {
            refreshPersonMediaHandler = { _, _ ->
                Result.success(
                    PersonMedia(
                        person = person("p1", "Ada", clusters = listOf("cl_a")),
                        items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
                    ),
                )
            }
        }
        val viewModel = createViewModel(repo, isOnlineFlow = online)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertTrue(viewModel.uiState.value.errorMessage?.contains("offline") == true)
        assertTrue(repo.refreshPersonMediaCalls.isEmpty())
        val offlineProjection = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(offlineProjection.items.isEmpty())

        online.value = true
        runCurrent()
        advanceTimeBy(150L)
        runCurrent()

        assertEquals(listOf("cloud_c1"), viewModel.uiState.value.hydratedItems.map { it.id })
        assertNull(viewModel.uiState.value.errorMessage)
        assertEquals(listOf("p1" to true), repo.refreshPersonMediaCalls)
    }

    @Test
    fun `null cache emission after load keeps the last snapshot for an open viewer`() = testScope.runTest {
        val cached = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a")),
            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
        )
        val repo = FakePeopleRepository().apply {
            personMedia.value = mapOf("p1" to cached)
            refreshPersonMediaHandler = { _, _ -> Result.success(cached) }
        }
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        repo.personMedia.value = emptyMap()
        runCurrent()

        assertEquals("Ada", viewModel.uiState.value.person?.displayName)
        assertEquals(listOf("cloud_c1"), viewModel.uiState.value.hydratedItems.map { it.id })
    }

    @Test
    fun `stale refresh response cannot overwrite newer generation`() = testScope.runTest {
        val gate = CompletableDeferred<Unit>()
        var attempts = 0
        val older = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a")),
            items = persistentListOf(item("old", sortTimestamp = 1_000L)),
        )
        val newer = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a")),
            items = persistentListOf(item("new", sortTimestamp = 2_000L)),
        )
        val repo = FakePeopleRepository().apply {
            refreshPersonMediaHandler = { _, _ ->
                attempts++
                if (attempts == 1) {
                    gate.await()
                    Result.success(older)
                } else {
                    Result.success(newer)
                }
            }
        }
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.refresh()
        runCurrent()
        assertEquals(listOf("cloud_new"), viewModel.uiState.value.hydratedItems.map { it.id })

        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf("cloud_new"), viewModel.uiState.value.hydratedItems.map { it.id })
        assertFalse(viewModel.uiState.value.isRefreshing)
    }

    @Test
    fun `cover update validates cluster, ignores current, respects offline and reports failure`() = testScope.runTest {
        val online = MutableStateFlow(true)
        var coverCalls = 0
        var coverResult: Result<Unit> = Result.success(Unit)
        val media = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a", "cl_b")),
            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
        )
        val repo = FakePeopleRepository().apply {
            personMedia.value = mapOf("p1" to media)
            refreshPersonMediaHandler = { _, _ -> Result.success(media) }
            updateCoverHandler = { _, _ ->
                coverCalls++
                coverResult
            }
        }
        val viewModel = createViewModel(repo, isOnlineFlow = online)
        val events = collectEvents(viewModel)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.updateCover("cl_a")
        viewModel.updateCover("unknown")
        runCurrent()
        assertEquals(0, coverCalls)

        online.value = false
        runCurrent()
        viewModel.updateCover("cl_b")
        runCurrent()
        assertEquals(0, coverCalls)
        assertEquals(
            "Connect to change the main photo.",
            (events.tryReceive().getOrNull() as PersonDetailEvent.ShowMessage).message,
        )

        online.value = true
        runCurrent()
        coverResult = Result.failure(IOException("boom"))
        viewModel.updateCover("cl_b")
        runCurrent()
        assertEquals(1, coverCalls)
        assertEquals(
            "Couldn't update main photo",
            (events.tryReceive().getOrNull() as PersonDetailEvent.ShowMessage).message,
        )
        assertFalse(viewModel.uiState.value.isUpdatingCover)
    }

    @Test
    fun `cover update is disabled while pending and succeeds once`() = testScope.runTest {
        val gate = CompletableDeferred<Unit>()
        var coverCalls = 0
        val media = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a", "cl_b")),
            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
        )
        val repo = FakePeopleRepository().apply {
            personMedia.value = mapOf("p1" to media)
            refreshPersonMediaHandler = { _, _ -> Result.success(media) }
            updateCoverHandler = { _, _ ->
                coverCalls++
                gate.await()
                Result.success(Unit)
            }
        }
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.updateCover("cl_b")
        runCurrent()
        assertTrue(viewModel.uiState.value.isUpdatingCover)
        viewModel.updateCover("cl_a")
        runCurrent()

        gate.complete(Unit)
        runCurrent()

        assertFalse(viewModel.uiState.value.isUpdatingCover)
        assertEquals(1, coverCalls)
    }

    @Test
    fun `unmerge is a no-op for a single cluster`() = testScope.runTest {
        var unmergeCalls = 0
        val media = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a")),
            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
        )
        val repo = FakePeopleRepository().apply {
            personMedia.value = mapOf("p1" to media)
            refreshPersonMediaHandler = { _, _ -> Result.success(media) }
            unmergeHandler = {
                unmergeCalls++
                Result.success(Unit)
            }
        }
        val viewModel = createViewModel(repo)
        val events = collectEvents(viewModel)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.unmerge()
        runCurrent()

        assertEquals(0, unmergeCalls)
        assertNull(events.tryReceive().getOrNull())
    }

    @Test
    fun `unmerge success navigates once and failure exposes inline error for retry`() = testScope.runTest {
        var unmergeCalls = 0
        var unmergeResult: Result<Unit> = Result.failure(IOException("boom"))
        val media = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a", "cl_b")),
            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
        )
        val repo = FakePeopleRepository().apply {
            personMedia.value = mapOf("p1" to media)
            refreshPersonMediaHandler = { _, _ -> Result.success(media) }
            unmergeHandler = {
                unmergeCalls++
                unmergeResult
            }
        }
        val viewModel = createViewModel(repo)
        val events = collectEvents(viewModel)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.unmerge()
        runCurrent()
        assertEquals(1, unmergeCalls)
        assertFalse(viewModel.uiState.value.isUnmerging)
        assertEquals("Ada", viewModel.uiState.value.person?.displayName)
        assertEquals("Couldn't separate people", viewModel.uiState.value.unmergeError)
        assertNull(events.tryReceive().getOrNull())

        viewModel.clearUnmergeError()
        runCurrent()
        assertNull(viewModel.uiState.value.unmergeError)

        unmergeResult = Result.success(Unit)
        viewModel.unmerge()
        runCurrent()
        assertEquals(2, unmergeCalls)
        assertEquals(PersonDetailEvent.NavigateToPeople, events.tryReceive().getOrNull())
        assertFalse(viewModel.uiState.value.isUnmerging)
        assertNull(viewModel.uiState.value.unmergeError)

        viewModel.unmerge()
        runCurrent()
        assertEquals(2, unmergeCalls)
        assertNull(events.tryReceive().getOrNull())
    }

    @Test
    fun `offline unmerge is blocked with inline error`() = testScope.runTest {
        val online = MutableStateFlow(true)
        var unmergeCalls = 0
        val media = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a", "cl_b")),
            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
        )
        val repo = FakePeopleRepository().apply {
            personMedia.value = mapOf("p1" to media)
            refreshPersonMediaHandler = { _, _ -> Result.success(media) }
            unmergeHandler = {
                unmergeCalls++
                Result.success(Unit)
            }
        }
        val viewModel = createViewModel(repo, isOnlineFlow = online)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        online.value = false
        runCurrent()
        viewModel.unmerge()
        runCurrent()

        assertEquals(0, unmergeCalls)
        assertEquals("Connect to separate people.", viewModel.uiState.value.unmergeError)
    }

    @Test
    fun `invalidation fences in-flight refresh so stale response cannot overwrite mutation`() = testScope.runTest {
        val refreshGate = CompletableDeferred<Result<PersonMedia>>()
        val initial = PersonMedia(
            person = person("p1", "Old Name", clusters = listOf("cl_a")),
            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
        )
        val updated = PersonMedia(
            person = person("p1", "New Name", clusters = listOf("cl_a")),
            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
        )
        val repo = FakePeopleRepository().apply {
            personMedia.value = mapOf("p1" to initial)
            refreshPersonMediaHandler = { _, _ -> refreshGate.await() }
        }
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        assertTrue(viewModel.uiState.value.isRefreshing)

        // Simulate post-mutation invalidation + cache update arriving while initial refresh is pending.
        repo.invalidations.emit(PeopleInvalidation(personId = "p1", revision = 1L))
        repo.personMedia.value = mapOf("p1" to updated)
        runCurrent()
        assertEquals("New Name", viewModel.uiState.value.person?.displayName)

        // Late pre-mutation response must not revert the header back to "Old Name".
        refreshGate.complete(Result.success(initial))
        runCurrent()

        assertEquals("New Name", viewModel.uiState.value.person?.displayName)
        assertFalse(viewModel.uiState.value.isRefreshing)
    }

    @Test
    fun `cross-timezone month-boundary items sort without duplicate month headers`() = testScope.runTest {
        // 2026-11-30T23:30:00Z = 1796081400000ms
        // In UTC+2 this is 2026-12-01 (yearMonth 202612); in UTC this is 2026-11-30 (yearMonth 202611).
        val novUtc = 1_796_081_400_000L
        val decUtc = novUtc + 3_600_000L // 2026-12-01T00:30:00Z
        val media = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a")),
            items = persistentListOf(
                item("utc_nov_plus2", sortTimestamp = novUtc, timezoneOffsetMinutes = 120),
                item("utc_dec_minus2", sortTimestamp = decUtc, timezoneOffsetMinutes = -120),
                item("utc_dec", sortTimestamp = decUtc, timezoneOffsetMinutes = 0),
            ),
        )
        val repo = FakePeopleRepository().apply {
            refreshPersonMediaHandler = { _, _ -> Result.success(media) }
        }
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val headerMonths = viewModel.uiState.value.layout.rows
            .filterIsInstance<MonthHeaderUiItem>()
            .map { it.yearMonth }
        assertEquals(headerMonths.distinct(), headerMonths)
        assertEquals(listOf(202612, 202611), headerMonths)
    }

    @Test
    fun `selection summary, share, back up, and delete use projection-backed ids`() = testScope.runTest {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(
                MediaEntity(
                    id = "cloud_c1",
                    cloudId = "c1",
                    yearMonth = 202612,
                    sortTimestamp = 2_000L,
                    ratio = 1.5f,
                    hasThumbnails = true,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
            )
            upsert(
                MediaEntity(
                    id = "cloud_c2",
                    cloudId = "c2",
                    yearMonth = 202612,
                    sortTimestamp = 1_000L,
                    ratio = 1.5f,
                    hasThumbnails = true,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
            )
        }
        val media = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a")),
            items = persistentListOf(
                item("c1", sortTimestamp = 2_000L),
                item("c2", sortTimestamp = 1_000L),
            ),
        )
        val repo = FakePeopleRepository().apply {
            refreshPersonMediaHandler = { _, _ -> Result.success(media) }
        }
        val sharer = RecordingSharer()
        val uploadQueue = FakeUploadQueueStore()
        val deletedCloudIds = mutableListOf<List<String>>()
        val selectionUseCase = selectionUseCase(
            mediaRepository = mediaRepo,
            sharer = sharer,
            uploadQueue = uploadQueue,
            deletedCloudIds = deletedCloudIds,
        )
        val viewModel = createViewModel(
            repo,
            mediaRepository = mediaRepo,
            selectionUseCase = selectionUseCase,
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.selectAll()
        val summary = viewModel.selectionSummary()
        assertTrue(summary.hasCloud)
        assertTrue(summary.hasOwnedCloud)
        assertFalse(summary.hasUnownedCloud)
        viewModel.shareSelection()
        assertEquals(listOf("cloud_c1", "cloud_c2"), sharer.shared?.map { it.item.id })

        viewModel.backUpSelection()
        runCurrent()
        assertTrue(uploadQueue.rows.isEmpty())

        val result = viewModel.deleteSelection(DeleteMode.SERVER_ONLY)
        runCurrent()
        assertNotNull(result)
        assertEquals(listOf("c1", "c2"), deletedCloudIds.flatten())
        assertFalse(viewModel.selection.state.value.isSelectionMode)
    }

    @Test
    fun `preview and commit grid scale persist independently for the person viewer`() = testScope.runTest {
        val preferences = InMemoryGridScalePreferencesSource()
        val backing = FakeMediaRepository()
        val media = PersonMedia(
            person = person("p1", "Ada", clusters = listOf("cl_a")),
            items = persistentListOf(item("c1", sortTimestamp = 1_000L)),
        )
        val repo = FakePeopleRepository().apply {
            refreshPersonMediaHandler = { _, _ -> Result.success(media) }
        }
        val viewModel = createViewModel(
            repo,
            mediaRepository = backing,
            gridScalePreferencesSource = preferences,
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        assertEquals(TimelineGridScale.JUSTIFIED_SMALL, viewModel.uiState.value.layout.gridScale)

        viewModel.previewGridScale(TimelineGridScale.SMALL_SQUARES)
        runCurrent()
        assertEquals(TimelineGridScale.SMALL_SQUARES, preferences.preferences.value.gridScale(GridScaleViewer.PERSON))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, preferences.preferences.value.gridScale(GridScaleViewer.TIMELINE))
        advanceTimeBy(200L)
        runCurrent()
        assertEquals(TimelineGridScale.SMALL_SQUARES, viewModel.uiState.value.layout.gridScale)

        viewModel.commitGridScale(TimelineGridScale.SMALL_SQUARES)
        runCurrent()
        assertEquals(TimelineGridScale.SMALL_SQUARES, preferences.preferences.value.gridScale(GridScaleViewer.PERSON))
    }

    @Test
    fun `rename collision where current person is deleted redirects to surviving person`() = testScope.runTest {
        val current = person("p1", "Ada", clusters = listOf("cl_a"), photoCount = 2)
        val existing = person("p2", "Bob", clusters = listOf("cl_b"), photoCount = 5)
        val media = PersonMedia(person = current, items = persistentListOf(item("c1", 1_000L)))
        var mergedPair: Pair<String, String>? = null
        val repo = FakePeopleRepository().apply {
            people.value = persistentListOf(existing, current)
            peopleLoadState.value = PeopleLoadState.Loaded
            personMedia.value = mapOf(current.id to media)
            refreshPersonMediaHandler = { _, _ -> Result.success(media) }
            mergeHandler = { sourceId, targetId ->
                mergedPair = sourceId to targetId
                Result.success(Unit)
            }
        }
        val viewModel = createViewModel(repo)
        val events = collectEvents(viewModel)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.requestRename()
        viewModel.onEditDraftChanged("Bob")
        viewModel.onConfirmEdit()
        runCurrent()
        assertTrue(viewModel.editState.value.dialog is PeopleEditDialog.Merge)

        viewModel.onConfirmEdit()
        runCurrent()

        assertEquals("p2" to "p1", mergedPair)
        assertEquals(PersonDetailEvent.RedirectToPerson("p2"), events.tryReceive().getOrNull())
    }

    @Test
    fun `rename collision where current person survives refreshes with message and no redirect`() = testScope.runTest {
        val current = person("p1", "Ada", clusters = listOf("cl_a"), photoCount = 6)
        val existing = person("p2", "Bob", clusters = listOf("cl_b"), photoCount = 5)
        val media = PersonMedia(person = current, items = persistentListOf(item("c1", 1_000L)))
        var mergedPair: Pair<String, String>? = null
        val repo = FakePeopleRepository().apply {
            people.value = persistentListOf(current, existing)
            peopleLoadState.value = PeopleLoadState.Loaded
            personMedia.value = mapOf(current.id to media)
            refreshPersonMediaHandler = { _, _ -> Result.success(media) }
            mergeHandler = { sourceId, targetId ->
                mergedPair = sourceId to targetId
                Result.success(Unit)
            }
        }
        val viewModel = createViewModel(repo)
        val events = collectEvents(viewModel)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.requestRename()
        viewModel.onEditDraftChanged("Bob")
        viewModel.onConfirmEdit()
        runCurrent()
        viewModel.onConfirmEdit()
        runCurrent()

        assertEquals("p1" to "p2", mergedPair)
        assertTrue(events.tryReceive().getOrNull() is PersonDetailEvent.ShowMessage)
    }

    private fun collectEvents(viewModel: PersonDetailViewModel): Channel<PersonDetailEvent> {
        val events = Channel<PersonDetailEvent>(Channel.UNLIMITED)
        testScope.backgroundScope.launch(UnconfinedTestDispatcher(testScope.testScheduler)) {
            viewModel.events.collect { events.send(it) }
        }
        return events
    }

    private fun createViewModel(
        repo: FakePeopleRepository,
        mediaRepository: MediaRepository = FakeMediaRepository(),
        selectionUseCase: MediaSelectionUseCase? = null,
        gridScalePreferencesSource: GridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
        isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
        serverUrlFlow: StateFlow<String> = MutableStateFlow("http://server"),
    ): PersonDetailViewModel {
        val viewModel = PersonDetailViewModel(
            personId = "p1",
            peopleRepository = repo,
            mediaRepository = mediaRepository,
            mediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
            remoteMediaHydrator = RemoteMediaHydrator(mediaRepository, dispatchers),
            calculateTimelineLayoutUseCase = CalculateTimelineLayoutUseCase(),
            uploadQueueStore = FakeUploadQueueStore(),
            dispatchers = dispatchers,
            selectionUseCase = selectionUseCase,
            isOnlineFlow = isOnlineFlow,
            serverUrlFlow = serverUrlFlow,
            initialWidthPx = 1080,
            initialDensity = 3f,
            gridScalePreferencesSource = gridScalePreferencesSource,
        )
        createdViewModels += viewModel
        return viewModel
    }

    private fun selectionUseCase(
        mediaRepository: FakeMediaRepository,
        sharer: RecordingSharer,
        uploadQueue: FakeUploadQueueStore,
        deletedCloudIds: MutableList<List<String>>,
    ): MediaSelectionUseCase {
        val details = object : MediaDetailsRepository {
            override fun peek(cloudId: String): MediaDetails? = null

            override suspend fun get(cloudId: String): MediaDetails? = null

            override fun evict(cloudIds: Collection<String>) = Unit

            override fun clear() = Unit
        }
        val coordinator = FakeMediaRefreshCoordinator()
        return MediaSelectionUseCase(
            mediaRepository = mediaRepository,
            mediaDetailsRepository = details,
            mediaFileSharer = sharer,
            enqueueBackupUseCase = EnqueueBackupUseCase(
                mediaRepository = mediaRepository,
                uploadQueueStore = uploadQueue,
                backupPreferencesSource = object : BackupPreferencesSource {
                    override val preferences: StateFlow<BackupPreferences> = MutableStateFlow(BackupPreferences())
                    override suspend fun setAutoBackupEnabled(enabled: Boolean) = Unit
                    override suspend fun setWifiOnly(enabled: Boolean) = Unit
                    override suspend fun setWhileChargingOnly(enabled: Boolean) = Unit
                    override suspend fun setAllowRoaming(enabled: Boolean) = Unit
                },
                backupWorkScheduler = object : BackupWorkScheduler {
                    override suspend fun currentUploadWorkState(): UploadWorkState = UploadWorkState.NONE

                    override suspend fun enqueueUpload(
                        policy: UploadWorkPolicy,
                        constraints: BackupWorkConstraints,
                        foregroundManual: Boolean,
                        overrideAutoConstraints: Boolean,
                    ) = Unit

                    override fun ensureLocalScanScheduled() = Unit
                    override suspend fun cancelAllWork() = Unit
                },
            ),
            deleteMediaUseCase = DeleteMediaUseCase(
                mediaRepository = mediaRepository,
                mediaMutationRepository = object : MediaMutationRepository {
                    override suspend fun updateItem(
                        cloudId: String,
                        request: UpdateMediaItemRequestDto,
                    ): Result<String> = Result.success(cloudId)

                    override suspend fun reprocess(cloudId: String): Result<Unit> = Result.success(Unit)

                    override suspend fun softDelete(cloudIds: List<String>): Result<Unit> {
                        deletedCloudIds += cloudIds
                        return Result.success(Unit)
                    }

                    override suspend fun restore(cloudIds: List<String>): Result<Unit> = Result.success(Unit)

                    override suspend fun hardDelete(
                        cloudIds: List<String>,
                        onChunkConfirmed: suspend (List<String>) -> Unit,
                    ): Result<Unit> = Result.success(Unit)
                },
                uploadQueueStore = uploadQueue,
                deviceMediaDeleter = FakeDeviceMediaDeleter(),
                mediaDetailsRepository = details,
                fullResFileCache = FakeFullResFileStore(),
                shareCache = FakeShareFileStore(),
                memoryCacheKeyRegistry = MemoryCacheKeyRegistry(),
                mediaRefreshCoordinator = coordinator,
                dispatchers = dispatchers,
                isOnline = { true },
                appScope = testScope.backgroundScope,
            ),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
        )
    }

    private fun person(
        id: String,
        name: String?,
        clusters: List<String>,
        photoCount: Int = 2,
        faceThumbId: String? = null,
    ): Person = Person(
        id = id,
        name = name,
        photoCount = photoCount,
        faceThumbId = faceThumbId,
        faceClusterIds = clusters.toImmutableList(),
    )

    private fun item(
        id: String,
        sortTimestamp: Long,
        timezoneOffsetMinutes: Int = 0,
    ): SimpleTimelineItem = SimpleTimelineItem.newBuilder()
        .setId(id)
        .setRatio(1.5f)
        .setSortTimestamp(sortTimestamp)
        .setTimezoneOffsetMinutes(timezoneOffsetMinutes)
        .setHasThumbnails(true)
        .build()

    private class CountingMediaRepository(
        private val backing: FakeMediaRepository,
    ) : MediaRepository by backing {
        var cloudLookupCalls = 0

        override suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity> {
            cloudLookupCalls++
            return backing.getAllByCloudIds(cloudIds)
        }
    }

    private class RecordingSharer : MediaFileSharer {
        var shared: List<MediaShareItem>? = null

        override suspend fun shareIntent(
            item: dev.ruurd.photos.core.database.entity.TimelineMediaProjection,
            details: MediaDetails?,
            localInfo: LocalMediaInfo?,
            preferCloud: Boolean,
        ): Intent? = null

        override suspend fun shareMultipleIntent(items: List<MediaShareItem>): Intent? {
            shared = items
            return null
        }

        override suspend fun copyToClipboard(
            item: dev.ruurd.photos.core.database.entity.TimelineMediaProjection,
            details: MediaDetails?,
            localInfo: LocalMediaInfo?,
            preferCloud: Boolean,
        ): Boolean = false

        override suspend fun wallpaperIntent(
            item: dev.ruurd.photos.core.database.entity.TimelineMediaProjection,
            details: MediaDetails?,
            localInfo: LocalMediaInfo?,
            preferCloud: Boolean,
        ): Intent? = null
    }
}
