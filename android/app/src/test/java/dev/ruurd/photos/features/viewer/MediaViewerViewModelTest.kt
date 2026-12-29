package dev.ruurd.photos.features.viewer

import android.content.ContentResolver
import android.content.Intent
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.DefaultMediaRefreshCoordinator
import dev.ruurd.photos.core.common.MediaFileSharer
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.MediaImageRevisions
import dev.ruurd.photos.core.image.MemoryCacheKeyRegistry
import dev.ruurd.photos.core.network.dto.GpsEditDto
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.data.datasource.local.LocalFileOverwriteHelper
import dev.ruurd.photos.data.datasource.local.LocalMediaInfoSource
import dev.ruurd.photos.data.repository.MutationException
import dev.ruurd.photos.data.repository.TimelineProjectionStore
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.domain.model.PlaceDetails
import dev.ruurd.photos.domain.model.VideoQuality
import dev.ruurd.photos.domain.model.VideoUnavailableReason
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.EditMediaDateTimeUseCase
import dev.ruurd.photos.domain.usecase.EditMediaLocationUseCase
import dev.ruurd.photos.domain.usecase.PassTwoReconciler
import dev.ruurd.photos.domain.usecase.RotateMediaUseCase
import dev.ruurd.photos.features.viewer.components.LocalMotionPhotoReaderSource
import dev.ruurd.photos.features.viewer.components.LocalMotionVideo
import dev.ruurd.photos.features.viewer.components.MotionPhotoCacheStore
import dev.ruurd.photos.testing.FakeBinRepository
import dev.ruurd.photos.testing.FakeDeviceMediaDeleter
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeShareFileStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class MediaViewerViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private val dispatchers = TestAppDispatchers(testDispatcher)

    private val detailsRepository = FakeMediaDetailsRepository(
        mapOf(
            "c1" to MediaDetails(
                cloudId = "c1",
                fileName = "one.jpg",
                mimeType = "image/jpeg",
                takenAtLocal = "2026-11-29T14:20:37",
                timezoneOffsetSeconds = 3600,
                timezoneName = "Europe/Amsterdam",
            ),
            "c1b" to MediaDetails(
                cloudId = "c1b",
                fileName = "one.jpg",
                mimeType = "image/jpeg",
                orientation = 6,
            ),
            "c2" to MediaDetails(cloudId = "c2", fileName = "two.jpg", mimeType = "image/jpeg"),
            "c3" to MediaDetails(cloudId = "c3", fileName = "three.jpg", mimeType = "image/jpeg"),
        ),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initializes with warm store and anchors initial page`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(id = "p1", sortTimestamp = 3000L, yearMonth = 202611),
                MediaEntity(id = "p2", sortTimestamp = 2000L, yearMonth = 202611),
                MediaEntity(id = "p3", sortTimestamp = 1000L, yearMonth = 202611),
            ),
        )

        val store = TimelineProjectionStore(
            mediaRepository = repo,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        val viewModel = MediaViewerViewModel(
            initialMediaId = "p2",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals("p2", state.activeMediaId)
        assertEquals(3, state.items.size)
        assertEquals(1, state.initialIndex)

        // Page change updates activeMediaId and initialIndex
        viewModel.onPageChanged("p3")
        assertEquals("p3", viewModel.uiState.value.activeMediaId)
        assertEquals(2, viewModel.uiState.value.initialIndex)

        // Chrome toggle
        assertTrue(viewModel.uiState.value.isChromeVisible)
        viewModel.toggleChrome()
        assertFalse(viewModel.uiState.value.isChromeVisible)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `re-anchors initialIndex when store transitions from Loading fallback to Loaded`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(id = "p1", sortTimestamp = 3000L, yearMonth = 202611),
                MediaEntity(id = "p2", sortTimestamp = 2000L, yearMonth = 202611),
                MediaEntity(id = "p3", sortTimestamp = 1000L, yearMonth = 202611),
            ),
        )

        // Store has not collected yet -> starts in Loading
        val store = TimelineProjectionStore(
            mediaRepository = repo,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )

        val viewModel = MediaViewerViewModel(
            initialMediaId = "p2",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals("p2", state.activeMediaId)
        assertEquals(3, state.items.size)
        assertEquals(1, state.initialIndex)
        assertFalse(state.isActiveItemMissing)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `loads unowned shared album item details immediately when projection transitions from Loading to Loaded`() = testScope.runTest {
        val repo = FakeMediaRepository()
        val projectionFlow =
            MutableStateFlow<TimelineProjectionState>(TimelineProjectionState.Loading)
        val unownedFlow = MutableStateFlow<Set<String>>(emptySet())
        val source = object : TimelineProjectionSource {
            override val state: StateFlow<TimelineProjectionState> = projectionFlow
            override val unownedMediaIds: StateFlow<Set<String>> = unownedFlow
        }
        val localDetailsRepo = FakeMediaDetailsRepository(
            mapOf(
                "c1" to MediaDetails(
                    cloudId = "c1",
                    fileName = "shared.jpg",
                    mimeType = "image/jpeg",
                ),
            ),
        )

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = source,
            mediaRepository = repo,
            mediaDetailsRepository = localDetailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()

        assertTrue(viewModel.uiState.value.isProjectionLoading)
        assertFalse(viewModel.uiState.value.isActiveItemMissing)
        assertTrue(localDetailsRepo.requested.isEmpty())

        unownedFlow.value = setOf("cloud_c1")
        projectionFlow.value = TimelineProjectionState.Loaded(
            persistentListOf(
                TimelineMediaProjection(
                    id = "cloud_c1",
                    cloudId = "c1",
                    localContentUri = null,
                    yearMonth = 202611,
                    ratio = 1.5f,
                    isVideo = false,
                    durationMs = null,
                    hasThumbnails = true,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
            ),
        )
        runCurrent()

        val loaded = viewModel.uiState.value
        assertFalse(loaded.isProjectionLoading)
        assertFalse(loaded.isActiveItemMissing)
        assertFalse(loaded.isOwned("cloud_c1"))
        assertEquals(listOf("c1"), localDetailsRepo.requested)
        assertEquals("shared.jpg", loaded.activeDetails?.fileName)
        assertFalse(
            MediaMutationPolicy.canRotate(
                item = loaded.items.single(),
                details = loaded.activeDetails,
                localInfo = null,
                isOnline = true,
                isOwned = loaded.isOwned("cloud_c1"),
            ),
        )

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `keeps activeMediaId anchored when newer items are prepended`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(id = "p1", sortTimestamp = 3000L, yearMonth = 202611),
                MediaEntity(id = "p2", sortTimestamp = 2000L, yearMonth = 202611),
                MediaEntity(id = "p3", sortTimestamp = 1000L, yearMonth = 202611),
            ),
        )

        val store = TimelineProjectionStore(
            mediaRepository = repo,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        val viewModel = MediaViewerViewModel(
            initialMediaId = "p2",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()
        assertEquals(1, viewModel.uiState.value.initialIndex)

        // Prepend a newer item -> p2 shifts from index 1 to index 2
        repo.upsert(MediaEntity(id = "p0", sortTimestamp = 4000L, yearMonth = 202611))
        runCurrent()

        val updated = viewModel.uiState.value
        assertEquals("p2", updated.activeMediaId)
        assertEquals(4, updated.items.size)
        assertEquals(2, updated.initialIndex)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `clamps to neighbor when active item is deleted and flags missing when library empties`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(id = "p1", sortTimestamp = 3000L, yearMonth = 202611),
                MediaEntity(id = "p2", sortTimestamp = 2000L, yearMonth = 202611),
            ),
        )

        val store = TimelineProjectionStore(
            mediaRepository = repo,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        val viewModel = MediaViewerViewModel(
            initialMediaId = "p2",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()

        repo.deleteById("p2")
        runCurrent()

        val clamped = viewModel.uiState.value
        assertEquals("p1", clamped.activeMediaId)
        assertEquals(0, clamped.initialIndex)
        assertFalse(clamped.isActiveItemMissing)

        repo.deleteById("p1")
        runCurrent()

        assertTrue(viewModel.uiState.value.isActiveItemMissing)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `loads active details immediately and prefetches neighbors on settle`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(id = "p1", cloudId = "c1", sortTimestamp = 3000L, yearMonth = 202611),
                MediaEntity(id = "p2", cloudId = "c2", sortTimestamp = 2000L, yearMonth = 202611),
                MediaEntity(id = "p3", cloudId = "c3", sortTimestamp = 1000L, yearMonth = 202611),
            ),
        )

        val store = TimelineProjectionStore(
            mediaRepository = repo,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        val localDetailsRepo = FakeMediaDetailsRepository(
            mapOf(
                "c1" to MediaDetails(cloudId = "c1", fileName = "one.jpg", mimeType = "image/jpeg"),
                "c2" to MediaDetails(cloudId = "c2", fileName = "two.jpg", mimeType = "image/jpeg"),
                "c3" to MediaDetails(cloudId = "c3", fileName = "three.jpg", mimeType = "image/jpeg"),
            ),
        )
        val fullResStore = FakeFullResFileStore()

        val viewModel = MediaViewerViewModel(
            initialMediaId = "p2",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = localDetailsRepo,
            fullResFileCache = fullResStore,
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()

        // Active page details load immediately without waiting for onSettledPage.
        assertEquals("c2", viewModel.uiState.value.activeDetails?.cloudId)
        assertEquals(listOf("c2"), localDetailsRepo.requested)

        viewModel.onSettledPage("p2")
        runCurrent()

        assertEquals("c1", viewModel.uiState.value.detailsById["p1"]?.cloudId)
        assertEquals("c3", viewModel.uiState.value.detailsById["p3"]?.cloudId)
        assertTrue(localDetailsRepo.requested.containsAll(listOf("c2", "c1", "c3")))
        assertEquals(listOf("c2"), fullResStore.requestedCloudIds)

        // Swiping to a prefetched neighbor keeps its details available immediately.
        viewModel.onPageChanged("p3")
        assertEquals("c3", viewModel.uiState.value.activeDetails?.cloudId)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `swiping away cancels pending settle neighbor prefetch`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(id = "p1", cloudId = "c1", sortTimestamp = 3000L, yearMonth = 202611),
                MediaEntity(id = "p2", cloudId = "c2", sortTimestamp = 2000L, yearMonth = 202611),
                MediaEntity(id = "p3", cloudId = "c3", sortTimestamp = 1000L, yearMonth = 202611),
                MediaEntity(id = "p4", cloudId = "c4", sortTimestamp = 500L, yearMonth = 202611),
            ),
        )

        val store = TimelineProjectionStore(
            mediaRepository = repo,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        val slowDetailsRepo = FakeMediaDetailsRepository(
            items = mapOf(
                "c1" to MediaDetails(cloudId = "c1"),
                "c2" to MediaDetails(cloudId = "c2"),
                "c3" to MediaDetails(cloudId = "c3"),
                "c4" to MediaDetails(cloudId = "c4"),
            ),
            delayMs = 500L,
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "p2",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = slowDetailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        advanceTimeBy(500L)
        runCurrent()

        viewModel.onSettledPage("p2")
        advanceTimeBy(100L)
        runCurrent()

        // Swipe to p3 before p2's neighbor prefetch finishes: c1 should never be published.
        viewModel.onPageChanged("p3")
        advanceTimeBy(500L)
        runCurrent()

        assertNull(viewModel.uiState.value.detailsById["p1"])
        assertEquals("c3", viewModel.uiState.value.activeDetails?.cloudId)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `synced item skips local exif read when server details succeed and falls back when offline`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(
                    id = "local_1",
                    cloudId = "c1",
                    localContentUri = "content://media/external/images/media/1",
                    syncStatus = SyncStatus.SYNCED,
                    sortTimestamp = 3000L,
                    yearMonth = 202611,
                ),
                MediaEntity(
                    id = "local_2",
                    cloudId = "c_missing",
                    localContentUri = "content://media/external/images/media/2",
                    syncStatus = SyncStatus.SYNCED,
                    sortTimestamp = 2000L,
                    yearMonth = 202611,
                ),
            ),
        )

        val store = TimelineProjectionStore(
            mediaRepository = repo,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        val localSource = FakeLocalMediaInfoSource(
            LocalMediaInfo(fileName = "local_fallback.jpg", sizeBytes = 4096L),
        )
        val fullResStore = FakeFullResFileStore()
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            localMediaInfoReader = localSource,
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()

        assertTrue(localSource.requestedUris.isEmpty())

        viewModel.onSettledPage("local_1")
        runCurrent()
        assertTrue(fullResStore.requestedCloudIds.isEmpty())

        // local_2 has no server details (offline/missing) -> falls back to local EXIF/MediaStore.
        assertEquals(listOf("content://media/external/images/media/2"), localSource.requestedUris)
        assertEquals("local_fallback.jpg", viewModel.uiState.value.localInfoById["local_2"]?.fileName)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `reloads active details when pass two merges open local-only item into cloud row`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(
                    id = "cloud_c1",
                    cloudId = "c1",
                    sortTimestamp = 3000L,
                    yearMonth = 202611,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
                MediaEntity(
                    id = "local_1",
                    localContentUri = "content://media/external/images/media/1",
                    sortTimestamp = 2000L,
                    yearMonth = 202611,
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val detailsRepo = FakeMediaDetailsRepository(
            mapOf("c1" to MediaDetails(cloudId = "c1", fileName = "merged.jpg", mimeType = "image/jpeg")),
        )
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            scope = backgroundScope,
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(
                LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg"),
            ),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
        )
        runCurrent()

        assertNull(viewModel.uiState.value.activeDetails)
        assertTrue(detailsRepo.requested.isEmpty())

        PassTwoReconciler(repo, coordinator).reconcile("local_1", listOf("c1"), "hash-1")
        runCurrent()

        assertEquals("cloud_c1", viewModel.uiState.value.activeMediaId)
        assertEquals("merged.jpg", viewModel.uiState.value.activeDetails?.fileName)
        assertEquals(listOf("c1"), detailsRepo.requested)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `reloads active details when pass two links cloudId onto open local-only row in place`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val detailsRepo = FakeMediaDetailsRepository(
            mapOf("c1" to MediaDetails(cloudId = "c1", fileName = "linked.jpg", mimeType = "image/jpeg")),
        )
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            scope = backgroundScope,
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(
                LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg"),
            ),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
        )
        runCurrent()

        assertTrue(detailsRepo.requested.isEmpty())

        PassTwoReconciler(repo, coordinator).reconcile("local_1", listOf("c1"), "hash-1")
        runCurrent()

        assertEquals("local_1", viewModel.uiState.value.activeMediaId)
        assertEquals("linked.jpg", viewModel.uiState.value.activeDetails?.fileName)
        assertEquals(listOf("c1"), detailsRepo.requested)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `opening directly on video hides chrome initially and supports video preferences`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "v1",
                cloudId = "c1",
                isVideo = true,
                durationMs = 15_000,
                hasThumbnails = true,
                sortTimestamp = 3000L,
                yearMonth = 202611,
            ),
        )
        val store = TimelineProjectionStore(
            mediaRepository = repo,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        val viewModel = MediaViewerViewModel(
            initialMediaId = "v1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            videoPreferencesStore = InMemoryVideoPreferencesSource(),
        )
        runCurrent()

        assertFalse(viewModel.uiState.value.isChromeVisible)

        viewModel.toggleVideoMute()
        viewModel.toggleVideoLoop()
        viewModel.setVideoPlaybackSpeed(1.5f)
        runCurrent()

        val prefs = viewModel.uiState.value.videoPreferences
        assertTrue(prefs.isMuted)
        assertTrue(prefs.isLoopEnabled)
        assertEquals(1.5f, prefs.playbackSpeed, 0.001f)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `handles local fallback, 480p fallback, quality selection, and error retry`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(
                    id = "v_synced",
                    cloudId = "c1",
                    localContentUri = "content://media/external/video/1",
                    isVideo = true,
                    hasThumbnails = true,
                    syncStatus = SyncStatus.SYNCED,
                    sortTimestamp = 3000L,
                    yearMonth = 202611,
                ),
                MediaEntity(
                    id = "v_local",
                    cloudId = null,
                    localContentUri = "content://media/external/video/2",
                    isVideo = true,
                    syncStatus = SyncStatus.LOCAL_ONLY,
                    sortTimestamp = 2000L,
                    yearMonth = 202611,
                ),
            ),
        )
        val store = TimelineProjectionStore(
            mediaRepository = repo,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        val viewModel = MediaViewerViewModel(
            initialMediaId = "v_synced",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            videoPreferencesStore = InMemoryVideoPreferencesSource(),
        )
        runCurrent()

        // Synced video falls back to cloud when local URI fails; local-only sets an error.
        viewModel.onLocalVideoFailed("v_synced")
        viewModel.onLocalVideoFailed("v_local")
        assertTrue("v_synced" in viewModel.uiState.value.localVideoFallbackIds)
        assertNull(viewModel.uiState.value.videoErrorById["v_synced"])
        assertEquals(
            VideoUnavailableReason.PLAYBACK_FAILED,
            viewModel.uiState.value.videoErrorById["v_local"],
        )

        // Cloud original failure triggers transient 480p override without changing saved pref.
        viewModel.onCloudVideoFallbackTo480p("v_synced")
        assertEquals(VideoQuality.P480, viewModel.uiState.value.transientVideoQualityById["v_synced"])
        assertTrue("v_synced" in viewModel.uiState.value.videoUnavailableOriginalIds)
        assertEquals(VideoQuality.AUTO, viewModel.uiState.value.videoPreferences.preferredQuality)

        // Cloud error and retry clear videoErrorById.
        viewModel.onCloudVideoError("v_synced", VideoUnavailableReason.OFFLINE)
        assertEquals(VideoUnavailableReason.OFFLINE, viewModel.uiState.value.videoErrorById["v_synced"])
        viewModel.retryActiveItemIfNeeded()
        assertNull(viewModel.uiState.value.videoErrorById["v_synced"])

        // Selecting a quality persists preference and clears transient override.
        viewModel.selectVideoQuality("v_synced", VideoQuality.P144)
        runCurrent()
        assertNull(viewModel.uiState.value.transientVideoQualityById["v_synced"])
        assertEquals(VideoQuality.P144, viewModel.uiState.value.videoPreferences.preferredQuality)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `rotate tap turns optimistically and commits once after the debounce`() = testScope.runTest {
        val repo = rotationRepository()
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()
        val oldFile = tempFolder.newFile("old.jpg").apply { writeBytes(ByteArray(100)) }
        val newFile = tempFolder.newFile("new.jpg").apply { writeBytes(ByteArray(200)) }
        val fullResStore = FakeFullResFileStore(mapOf("c1" to oldFile, "c1b" to newFile))
        val mutations = FakeRotationMutationRepository("c1b")
        val viewModel = createRotationViewModel(repo, store, mutations, fullResStore)
        runCurrent()

        viewModel.onSettledPage("cloud_c1")
        runCurrent()
        assertEquals(oldFile, viewModel.uiState.value.fullResFiles["cloud_c1"])

        viewModel.rotateActiveItem()
        assertEquals(90, viewModel.uiState.value.pendingRotationById["cloud_c1"])
        assertEquals(0, mutations.updateCalls)

        advanceTimeBy(2_501L)
        runCurrent()

        assertEquals(1, mutations.updateCalls)
        assertEquals("cloud_c1b", viewModel.uiState.value.activeMediaId)
        assertTrue(viewModel.uiState.value.pendingRotationById.isEmpty())
        assertTrue(viewModel.uiState.value.mutatingIds.isEmpty())
        assertEquals(6, viewModel.uiState.value.detailsById["cloud_c1b"]?.orientation)
        assertNull(viewModel.uiState.value.fullResFiles["cloud_c1"])
        assertEquals(newFile, viewModel.uiState.value.fullResFiles["cloud_c1b"])
        assertEquals("c1b", repo.getById("cloud_c1b")?.cloudId)
        assertNull(repo.getById("cloud_c1"))

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `four rotate taps cancel out without a request`() = testScope.runTest {
        val repo = rotationRepository()
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()
        val mutations = FakeRotationMutationRepository("c1b")
        val viewModel = createRotationViewModel(repo, store, mutations)
        runCurrent()

        repeat(4) { viewModel.rotateActiveItem() }
        assertEquals(0, viewModel.uiState.value.pendingRotationById["cloud_c1"])

        advanceTimeBy(2_501L)
        runCurrent()

        assertEquals(0, mutations.updateCalls)
        assertTrue(viewModel.uiState.value.pendingRotationById.isEmpty())

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `cancelPendingRotation discards debounce and releases upload lock without calling PUT`() = testScope.runTest {
        val repo = rotationRepository()
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            scope = backgroundScope,
        )
        val mutations = FakeRotationMutationRepository("c1b")
        val viewModel = createRotationViewModel(
            repo = repo,
            store = store,
            mutations = mutations,
            coordinator = coordinator,
        )
        runCurrent()

        viewModel.rotateActiveItem()
        assertEquals(90, viewModel.uiState.value.pendingRotationById["cloud_c1"])
        assertTrue(coordinator.hasPendingOrActiveMutation("cloud_c1"))

        viewModel.cancelPendingRotation("cloud_c1")
        advanceTimeBy(3_000L)
        runCurrent()

        assertTrue(viewModel.uiState.value.pendingRotationById.isEmpty())
        assertFalse(coordinator.hasPendingOrActiveMutation("cloud_c1"))
        assertEquals(0, mutations.updateCalls)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `deleteActiveItem removes last item and marks viewer missing`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "cloud_c1",
                cloudId = "c1",
                sortTimestamp = 1000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            scope = backgroundScope,
        )
        val deleteUseCase = DeleteMediaUseCase(
            mediaRepository = repo,
            mediaMutationRepository = FakeRotationMutationRepository("c1"),
            uploadQueueStore = FakeUploadQueueStore(),
            deviceMediaDeleter = FakeDeviceMediaDeleter(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            shareCache = FakeShareFileStore(),
            memoryCacheKeyRegistry = MemoryCacheKeyRegistry(),
            mediaRefreshCoordinator = coordinator,
            dispatchers = dispatchers,
            isOnline = { true },
            appScope = backgroundScope,
        )

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
            deleteMediaUseCase = deleteUseCase,
            appScope = backgroundScope,
        )
        runCurrent()

        val outcome = viewModel.deleteActiveItem(DeleteMode.SERVER_ONLY)!!.getOrThrow()
        runCurrent()

        assertEquals(listOf("c1"), outcome.deletedCloudIds)
        assertTrue(viewModel.uiState.value.items.isEmpty())
        assertTrue(viewModel.uiState.value.isActiveItemMissing)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `pending rotation locks coordinator during debounce and releases immediately on fourth tap`() = testScope.runTest {
        val repo = rotationRepository()
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()
        val fullResStore = FakeFullResFileStore()
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            scope = backgroundScope,
        )
        val gate = CompletableDeferred<String?>()
        val mutations = FakeRotationMutationRepository(newCloudId = "c1b", gate = gate)
        val viewModel = createRotationViewModel(
            repo = repo,
            store = store,
            mutations = mutations,
            fullResStore = fullResStore,
            coordinator = coordinator,
        )
        runCurrent()

        assertFalse(coordinator.hasPendingOrActiveMutation("cloud_c1"))

        // Taps 1..3 hold the upload lock; tap 4 (returning to 0 degrees) releases it immediately.
        viewModel.rotateActiveItem()
        assertTrue(coordinator.hasPendingOrActiveMutation("cloud_c1"))
        viewModel.rotateActiveItem()
        viewModel.rotateActiveItem()
        assertTrue(coordinator.hasPendingOrActiveMutation("cloud_c1"))
        viewModel.rotateActiveItem()
        assertFalse(coordinator.hasPendingOrActiveMutation("cloud_c1"))

        advanceTimeBy(2_501L)
        runCurrent()
        assertFalse(coordinator.hasPendingOrActiveMutation("cloud_c1"))

        // A real rotation keeps the lock continuously across debounce -> in-flight commit.
        viewModel.rotateActiveItem()
        assertTrue(coordinator.hasPendingOrActiveMutation("cloud_c1"))
        advanceTimeBy(2_501L)
        runCurrent()
        assertTrue(coordinator.hasPendingOrActiveMutation("cloud_c1"))

        gate.complete("c1b")
        runCurrent()
        assertFalse(coordinator.hasPendingOrActiveMutation("cloud_c1"))
        assertFalse(coordinator.hasPendingOrActiveMutation("cloud_c1b"))

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `flush commits a pending rotation immediately`() = testScope.runTest {
        val repo = rotationRepository()
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()
        val mutations = FakeRotationMutationRepository("c1b")
        val viewModel = createRotationViewModel(repo, store, mutations)
        runCurrent()

        viewModel.rotateActiveItem()
        viewModel.flushPendingRotation()
        runCurrent()

        assertEquals(1, mutations.updateCalls)
        assertEquals("cloud_c1b", viewModel.uiState.value.activeMediaId)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `reopening viewer while rotate is in flight blocks duplicate PUT and follows redirect`() = testScope.runTest {
        val repo = rotationRepository()
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val fullResStore = FakeFullResFileStore()
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            scope = backgroundScope,
        )
        val gate = CompletableDeferred<String?>()
        val mutations = FakeRotationMutationRepository(newCloudId = "c1b", gate = gate)

        val firstVm = createRotationViewModel(
            repo = repo,
            store = store,
            mutations = mutations,
            fullResStore = fullResStore,
            coordinator = coordinator,
        )
        runCurrent()

        firstVm.rotateActiveItem()
        firstVm.flushPendingRotation()
        firstVm.viewModelScope.cancel()
        runCurrent()

        // Viewer reopens while PUT is still in flight on appScope.
        val reopenedVm = createRotationViewModel(
            repo = repo,
            store = store,
            mutations = mutations,
            fullResStore = fullResStore,
            coordinator = coordinator,
        )
        runCurrent()

        assertTrue("cloud_c1" in reopenedVm.uiState.value.mutatingIds)
        reopenedVm.rotateActiveItem()
        assertEquals(1, mutations.updateCalls)

        gate.complete("c1b")
        runCurrent()

        assertEquals("cloud_c1b", reopenedVm.uiState.value.activeMediaId)
        assertTrue(reopenedVm.uiState.value.mutatingIds.isEmpty())

        reopenedVm.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `reopening viewer while cloud-only rotation warm-up is downloading stays open and redirects`() = testScope.runTest {
        val repo = rotationRepository()
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val warmUpGate = CompletableDeferred<File?>()
        val newFile = tempFolder.newFile("c1b_warm.jpg").apply { writeBytes(ByteArray(250)) }
        val fullResStore = FakeFullResFileStore(getGateByCloudId = mapOf("c1b" to warmUpGate))
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            scope = backgroundScope,
        )
        val mutations = FakeRotationMutationRepository(newCloudId = "c1b")

        val firstVm = createRotationViewModel(
            repo = repo,
            store = store,
            mutations = mutations,
            fullResStore = fullResStore,
            coordinator = coordinator,
        )
        runCurrent()

        firstVm.rotateActiveItem()
        firstVm.flushPendingRotation()
        firstVm.viewModelScope.cancel()
        runCurrent()

        // PUT returned "c1b" and warmUpOriginal("c1b") is still downloading while Room has "cloud_c1".
        val reopenedVm = createRotationViewModel(
            repo = repo,
            store = store,
            mutations = mutations,
            fullResStore = fullResStore,
            coordinator = coordinator,
        )
        runCurrent()

        assertFalse(reopenedVm.uiState.value.isActiveItemMissing)
        assertEquals("cloud_c1", reopenedVm.uiState.value.activeMediaId)
        assertTrue("cloud_c1" in reopenedVm.uiState.value.mutatingIds)

        warmUpGate.complete(newFile)
        runCurrent()

        assertFalse(reopenedVm.uiState.value.isActiveItemMissing)
        assertEquals("cloud_c1b", reopenedVm.uiState.value.activeMediaId)
        assertTrue(reopenedVm.uiState.value.mutatingIds.isEmpty())

        reopenedVm.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `failed synced local overwrite marks item stale, prefers cloud on share-copy, and retry heals it`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/external/images/media/1",
                ratio = 2f,
                sortTimestamp = 1000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val rotatedCloudFile = tempFolder.newFile("c1b.jpg").apply { writeBytes(ByteArray(300)) }
        val fullResStore = FakeFullResFileStore(mapOf("c1b" to rotatedCloudFile))
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            scope = backgroundScope,
        )
        val overwrite = FakeRotationOverwriteHelper(overwriteResult = null)
        val revisions = MediaImageRevisions()
        val mutations = FakeRotationMutationRepository("c1b")
        val sharer = FakeMediaFileSharer()

        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = sharer,
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
            mediaMutationRepository = mutations,
            rotateMediaUseCase = RotateMediaUseCase(
                mediaRepository = repo,
                mediaMutationRepository = mutations,
                localFileOverwriteHelper = overwrite,
                fullResFileCache = fullResStore,
            ),
            mediaImageRevisions = revisions,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.rotateActiveItem()
        viewModel.flushPendingRotation()
        runCurrent()

        assertTrue("local_1" in viewModel.uiState.value.localOverwriteFailedIds)
        assertEquals(rotatedCloudFile, viewModel.uiState.value.fullResFiles["local_1"])

        viewModel.shareIntent()
        viewModel.copyToClipboard()
        assertEquals(true, sharer.lastSharePreferCloud)
        assertEquals(true, sharer.lastCopyPreferCloud)

        // Retry after connection stabilizes
        overwrite.overwriteResult = 300L
        viewModel.retryLocalOverwrite("local_1")
        runCurrent()

        assertFalse("local_1" in viewModel.uiState.value.localOverwriteFailedIds)
        assertNull(viewModel.uiState.value.fullResFiles["local_1"])
        assertEquals(300L, repo.getById("local_1")?.sizeBytes)

        viewModel.shareIntent()
        viewModel.copyToClipboard()
        assertEquals(false, sharer.lastSharePreferCloud)
        assertEquals(false, sharer.lastCopyPreferCloud)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `a failed rotate drops the optimistic turn`() = testScope.runTest {
        val repo = rotationRepository()
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()
        val mutations = FakeRotationMutationRepository(newCloudId = null)
        val viewModel = createRotationViewModel(repo, store, mutations)
        runCurrent()

        viewModel.rotateActiveItem()
        viewModel.flushPendingRotation()
        runCurrent()

        assertEquals(1, mutations.updateCalls)
        assertEquals("cloud_c1", viewModel.uiState.value.activeMediaId)
        assertTrue(viewModel.uiState.value.pendingRotationById.isEmpty())
        assertTrue(viewModel.uiState.value.mutatingIds.isEmpty())

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `local-only rotate updates orientation and image revision for subsequent turns`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                ratio = 2f,
                sortTimestamp = 1000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()
        val overwrite = FakeRotationOverwriteHelper()
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(
                LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg", orientation = 1),
            ),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            rotateMediaUseCase = RotateMediaUseCase(
                mediaRepository = repo,
                mediaMutationRepository = FakeRotationMutationRepository(null),
                localFileOverwriteHelper = overwrite,
                fullResFileCache = FakeFullResFileStore(),
            ),
            appScope = backgroundScope,
        )
        runCurrent()

        // First 90-degree turn: orientation 1 -> 6
        viewModel.rotateActiveItem()
        advanceTimeBy(2_501L)
        runCurrent()
        assertEquals(6, overwrite.writtenOrientations.last())
        assertEquals(6, viewModel.uiState.value.localInfoById["local_1"]?.orientation)
        assertEquals(1, viewModel.uiState.value.imageRevisionById["local_1"])

        // Second 90-degree turn: orientation 6 -> 3
        viewModel.rotateActiveItem()
        advanceTimeBy(2_501L)
        runCurrent()
        assertEquals(3, overwrite.writtenOrientations.last())
        assertEquals(3, viewModel.uiState.value.localInfoById["local_1"]?.orientation)
        assertEquals(2, viewModel.uiState.value.imageRevisionById["local_1"])

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `settled page probes local XMP and publishes motionVideosById`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                ratio = 1f,
                sortTimestamp = 1000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()
        val reader = FakeMotionPhotoReader { LocalMotionVideo(startOffset = 100L, length = 50L, targetMs = null) }
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            localMotionPhotoReader = reader,
        )
        runCurrent()

        viewModel.onSettledPage("local_1")
        runCurrent()

        assertEquals(listOf("content://media/external/images/media/1"), reader.readUris)
        assertEquals(
            LocalMotionVideo(startOffset = 100L, length = 50L, targetMs = null),
            viewModel.uiState.value.motionVideosById["local_1"],
        )

        // Re-settling the same page and revision does not probe again.
        viewModel.onSettledPage("local_1")
        runCurrent()
        assertEquals(1, reader.readUris.size)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `imageRevision bump evicts cached motion bytes and re-probes the settled page`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                ratio = 1f,
                sortTimestamp = 1000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()
        val reader = FakeMotionPhotoReader { LocalMotionVideo(startOffset = 100L, length = 50L, targetMs = null) }
        val cache = FakeMotionPhotoCacheStore()
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(
                LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg", orientation = 1),
            ),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            localMotionPhotoReader = reader,
            motionPhotoCache = cache,
            rotateMediaUseCase = RotateMediaUseCase(
                mediaRepository = repo,
                mediaMutationRepository = FakeRotationMutationRepository(null),
                localFileOverwriteHelper = FakeRotationOverwriteHelper(),
                fullResFileCache = FakeFullResFileStore(),
            ),
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.onSettledPage("local_1")
        runCurrent()
        assertEquals(1, reader.readUris.size)

        viewModel.rotateActiveItem()
        advanceTimeBy(2_501L)
        runCurrent()

        assertEquals(1, viewModel.uiState.value.imageRevisionById["local_1"])
        assertEquals(listOf("content://media/external/images/media/1"), cache.evictedUris)
        // The bump invalidated the probe, so the settled page re-probed by itself.
        assertEquals(2, reader.readUris.size)

        // A further settle at the same revision does not probe a third time.
        viewModel.onSettledPage("local_1")
        runCurrent()
        assertEquals(2, reader.readUris.size)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `date-time edit on local photo evicts motion cache and re-probes the settled page`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                ratio = 1f,
                sortTimestamp = 1_700_000_000_000L,
                yearMonth = 202311,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()
        val reader = FakeMotionPhotoReader { LocalMotionVideo(startOffset = 100L, length = 50L, targetMs = null) }
        val cache = FakeMotionPhotoCacheStore()
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(
                LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg", orientation = 1),
            ),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            localMotionPhotoReader = reader,
            motionPhotoCache = cache,
            editMediaDateTimeUseCase = EditMediaDateTimeUseCase(
                mediaRepository = repo,
                mediaMutationRepository = FakeRotationMutationRepository(null),
                localFileOverwriteHelper = FakeRotationOverwriteHelper(),
                fullResFileCache = FakeFullResFileStore(),
            ),
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.onSettledPage("local_1")
        runCurrent()
        assertEquals(1, reader.readUris.size)

        viewModel.openDateTimeEditor()
        viewModel.saveDateTimeEdit(
            editedDateTime = LocalDateTime.of(2024, 1, 15, 10, 30, 0),
            editedOffsetSeconds = null,
        )
        runCurrent()

        assertEquals(listOf("content://media/external/images/media/1"), cache.evictedUris)
        assertEquals(2, reader.readUris.size)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `markMotionFailed adds the item to failedMotionIds once`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(id = "p1", sortTimestamp = 2000L, yearMonth = 202611),
                MediaEntity(id = "p2", sortTimestamp = 1000L, yearMonth = 202611),
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()
        val viewModel = MediaViewerViewModel(
            initialMediaId = "p1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()

        viewModel.markMotionFailed("p1")
        viewModel.markMotionFailed("p1")

        assertEquals(persistentSetOf("p1"), viewModel.uiState.value.failedMotionIds)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `active transfer blocks rotate and date-time edits while queued allows them`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                ratio = 2f,
                sortTimestamp = 1000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val uploadQueue = FakeUploadQueueStore()
        uploadQueue.upsert(
            UploadQueueEntity(
                mediaId = "local_1",
                localContentUri = "content://media/external/images/media/1",
                status = UploadStatus.UPLOADING,
            ),
        )
        val overwrite = FakeRotationOverwriteHelper()
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(
                LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg", orientation = 1),
            ),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            rotateMediaUseCase = RotateMediaUseCase(
                mediaRepository = repo,
                mediaMutationRepository = FakeRotationMutationRepository(null),
                localFileOverwriteHelper = overwrite,
                fullResFileCache = FakeFullResFileStore(),
            ),
            editMediaDateTimeUseCase = EditMediaDateTimeUseCase(
                mediaRepository = repo,
                mediaMutationRepository = FakeRotationMutationRepository(null),
                localFileOverwriteHelper = overwrite,
                fullResFileCache = FakeFullResFileStore(),
            ),
            uploadQueueStore = uploadQueue,
            appScope = backgroundScope,
        )
        runCurrent()

        assertTrue("local_1" in viewModel.uiState.value.activeTransferIds)
        viewModel.rotateActiveItem()
        viewModel.openDateTimeEditor()
        assertTrue(viewModel.uiState.value.pendingRotationById.isEmpty())
        assertTrue(overwrite.writtenOrientations.isEmpty())
        assertNull(viewModel.uiState.value.dateTimeEditState)

        // Dropping back to QUEUED lifts the lock immediately.
        uploadQueue.upsert(
            UploadQueueEntity(
                mediaId = "local_1",
                localContentUri = "content://media/external/images/media/1",
                status = UploadStatus.QUEUED,
            ),
        )
        runCurrent()

        assertFalse("local_1" in viewModel.uiState.value.activeTransferIds)
        viewModel.openDateTimeEditor()
        assertNotNull(viewModel.uiState.value.dateTimeEditState)
        viewModel.dismissDateTimeEditor()

        viewModel.rotateActiveItem()
        advanceTimeBy(2_501L)
        runCurrent()
        assertEquals(listOf(6), overwrite.writtenOrientations)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `db transfer check blocks rotate and date-time save even before activeTransferIds flow updates`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                ratio = 2f,
                sortTimestamp = 1000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val uploadQueue = FakeUploadQueueStore(emitFlowUpdates = false)
        uploadQueue.upsert(
            UploadQueueEntity(
                mediaId = "local_1",
                localContentUri = "content://media/external/images/media/1",
                status = UploadStatus.QUEUED,
            ),
        )
        val overwrite = FakeRotationOverwriteHelper()
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(
                LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg", orientation = 1),
            ),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            rotateMediaUseCase = RotateMediaUseCase(
                mediaRepository = repo,
                mediaMutationRepository = FakeRotationMutationRepository(null),
                localFileOverwriteHelper = overwrite,
                fullResFileCache = FakeFullResFileStore(),
            ),
            editMediaDateTimeUseCase = EditMediaDateTimeUseCase(
                mediaRepository = repo,
                mediaMutationRepository = FakeRotationMutationRepository(null),
                localFileOverwriteHelper = overwrite,
                fullResFileCache = FakeFullResFileStore(),
            ),
            uploadQueueStore = uploadQueue,
            appScope = backgroundScope,
        )
        runCurrent()

        // Open editor while QUEUED, then transition DB row to HASHING without emitting Flow yet.
        viewModel.openDateTimeEditor()
        assertNotNull(viewModel.uiState.value.dateTimeEditState)
        uploadQueue.upsert(
            UploadQueueEntity(
                mediaId = "local_1",
                localContentUri = "content://media/external/images/media/1",
                status = UploadStatus.HASHING,
            ),
        )
        assertFalse("local_1" in viewModel.uiState.value.activeTransferIds)

        viewModel.saveDateTimeEdit(
            editedDateTime = LocalDateTime.of(2026, 11, 20, 12, 0, 0),
            editedOffsetSeconds = null,
        )
        runCurrent()

        val editState = viewModel.uiState.value.dateTimeEditState
        assertNotNull(editState)
        assertFalse(editState!!.isSaving)
        assertTrue(editState.errorMessage!!.contains("upload", ignoreCase = true))
        assertTrue(overwrite.writtenDateTimes.isEmpty())
        assertTrue(viewModel.uiState.value.mutatingIds.isEmpty())
        viewModel.dismissDateTimeEditor()

        // Same stale-Flow window for rotate commit.
        viewModel.rotateActiveItem()
        viewModel.flushPendingRotation()
        runCurrent()

        assertTrue(overwrite.writtenOrientations.isEmpty())
        assertTrue(viewModel.uiState.value.pendingRotationById.isEmpty())
        assertTrue(viewModel.uiState.value.mutatingIds.isEmpty())

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `openDateTimeEditor preserves seconds and disables timezone editing for local-only items`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(
                    id = "cloud_c1",
                    cloudId = "c1",
                    sortTimestamp = 3000L,
                    yearMonth = 202611,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
                MediaEntity(
                    id = "local_only",
                    cloudId = null,
                    localContentUri = "content://media/external/images/media/9",
                    sortTimestamp = LocalDateTime.of(2026, 11, 10, 9, 8, 42)
                        .toInstant(ZoneOffset.UTC)
                        .toEpochMilli(),
                    timezoneOffsetMinutes = 0,
                    yearMonth = 202611,
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(
                LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg"),
            ),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()

        viewModel.openDateTimeEditor(focusTimezone = true)
        val cloudEdit = viewModel.uiState.value.dateTimeEditState
        assertNotNull(cloudEdit)
        assertEquals(LocalDateTime.of(2026, 11, 29, 14, 20, 37), cloudEdit!!.initialDateTime)
        assertEquals(3600, cloudEdit.initialOffsetSeconds)
        assertTrue(cloudEdit.canEditTimezone)
        assertTrue(cloudEdit.focusTimezone)

        viewModel.onPageChanged("local_only")
        runCurrent()
        assertNull(viewModel.uiState.value.dateTimeEditState)

        viewModel.openDateTimeEditor(focusTimezone = true)
        val localEdit = viewModel.uiState.value.dateTimeEditState
        assertNotNull(localEdit)
        assertEquals(42, localEdit!!.initialDateTime.second)
        assertFalse(localEdit.canEditTimezone)
        assertFalse(localEdit.focusTimezone)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveDateTimeEdit keeps activeMediaId anchored when list reorders across months`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(
                    id = "cloud_c2",
                    cloudId = "c2",
                    sortTimestamp = 3_000_000L,
                    yearMonth = 202611,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
                MediaEntity(
                    id = "cloud_c1",
                    cloudId = "c1",
                    sortTimestamp = 2_000_000L,
                    yearMonth = 202611,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
                MediaEntity(
                    id = "cloud_c3",
                    cloudId = "c3",
                    sortTimestamp = 1_000_000L,
                    yearMonth = 202610,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val fullResStore = FakeFullResFileStore()
        val updatedDetailsRepo = FakeMutableMediaDetailsRepository(
            mutableMapOf(
                "c1" to MediaDetails(
                    cloudId = "c1",
                    fileName = "one.jpg",
                    mimeType = "image/jpeg",
                    takenAtLocal = "2026-11-29T14:20:37",
                    timezoneOffsetSeconds = 3600,
                ),
            ),
        )
        val mutations = FakeRotationMutationRepository(newCloudId = "c1")
        lateinit var coordinator: DefaultMediaRefreshCoordinator
        coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = updatedDetailsRepo,
            fullResFileCache = fullResStore,
            scope = backgroundScope,
            syncRunner = {
                // Simulate server delta sync updating Room to an earlier month, reordering c1 last.
                updatedDetailsRepo.store["c1"] = MediaDetails(
                    cloudId = "c1",
                    fileName = "one.jpg",
                    mimeType = "image/jpeg",
                    takenAtLocal = "2025-07-01T14:20:37",
                    timezoneOffsetSeconds = 3600,
                )
                repo.upsert(
                    repo.getById("cloud_c1")!!.copy(
                        sortTimestamp = 500_000L,
                        yearMonth = 202507,
                    ),
                )
            },
        )
        val editUseCase = EditMediaDateTimeUseCase(
            mediaRepository = repo,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeRotationOverwriteHelper(),
            fullResFileCache = fullResStore,
            mediaDetailsRepository = updatedDetailsRepo,
            mediaRefreshCoordinator = coordinator,
        )

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = updatedDetailsRepo,
            fullResFileCache = fullResStore,
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
            mediaMutationRepository = mutations,
            editMediaDateTimeUseCase = editUseCase,
            appScope = backgroundScope,
        )
        runCurrent()
        assertEquals(1, viewModel.uiState.value.initialIndex)

        viewModel.openDateTimeEditor()
        viewModel.saveDateTimeEdit(
            editedDateTime = LocalDateTime.of(2025, 7, 1, 14, 20, 37),
            editedOffsetSeconds = 3600,
        )
        runCurrent()

        assertNull(viewModel.uiState.value.dateTimeEditState)
        assertEquals("cloud_c1", viewModel.uiState.value.activeMediaId)
        assertEquals(2, viewModel.uiState.value.initialIndex)
        assertFalse(viewModel.uiState.value.isActiveItemMissing)
        assertEquals(
            "2025-07-01T14:20:37",
            viewModel.uiState.value.detailsById["cloud_c1"]?.takenAtLocal,
        )

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveDateTimeEdit surfaces server error on unsupported video container without closing dialog`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "cloud_v1",
                cloudId = "v1",
                isVideo = true,
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val detailsRepo = FakeMediaDetailsRepository(
            mapOf(
                "v1" to MediaDetails(
                    cloudId = "v1",
                    isVideo = true,
                    fileName = "clip.mkv",
                    mimeType = "video/x-matroska",
                    takenAtLocal = "2026-11-29T12:00:00",
                ),
            ),
        )
        val mutations = FakeRotationMutationRepository(
            failure = MutationException("An unexpected internal error occurred.", httpCode = 500),
        )
        val editUseCase = EditMediaDateTimeUseCase(
            mediaRepository = repo,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeRotationOverwriteHelper(),
            fullResFileCache = FakeFullResFileStore(),
        )

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_v1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaMutationRepository = mutations,
            editMediaDateTimeUseCase = editUseCase,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openDateTimeEditor()
        viewModel.saveDateTimeEdit(
            editedDateTime = LocalDateTime.of(2026, 11, 28, 12, 0, 0),
            editedOffsetSeconds = 0,
        )
        runCurrent()

        val editState = viewModel.uiState.value.dateTimeEditState
        assertNotNull(editState)
        assertFalse(editState!!.isSaving)
        assertTrue(editState.errorMessage!!.contains(".mkv"))
        assertTrue(viewModel.uiState.value.mutatingIds.isEmpty())

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `openLocationEditor uses server place for cloud items and sets initial coords`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "cloud_c1",
                cloudId = "c1",
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val detailsRepo = FakeMediaDetailsRepository(
            mapOf(
                "c1" to MediaDetails(
                    cloudId = "c1",
                    place = PlaceDetails(52.3676, 4.9041, name = "Amsterdam"),
                ),
            ),
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openLocationEditor()
        val editState = viewModel.uiState.value.locationEditState
        assertNotNull(editState)
        assertEquals("cloud_c1", editState!!.mediaId)
        assertEquals(52.3676, editState.initialLatitude!!, 0.0)
        assertEquals(4.9041, editState.initialLongitude!!, 0.0)
        assertFalse(editState.isSaving)

        viewModel.onPageChanged("anything")
        assertNull(viewModel.uiState.value.locationEditState)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveLocationEdit on cloud-only item updates details and closes picker`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "cloud_c1",
                cloudId = "c1",
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val detailsRepo = FakeMutableMediaDetailsRepository(
            mutableMapOf(
                "c1" to MediaDetails(
                    cloudId = "c1",
                    place = PlaceDetails(52.0, 4.0, name = "Amsterdam"),
                ),
            ),
        )
        val mutations = FakeRotationMutationRepository(newCloudId = "c1")
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repo,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeRotationOverwriteHelper(),
            fullResFileCache = FakeFullResFileStore(),
            mediaDetailsRepository = detailsRepo,
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaMutationRepository = mutations,
            editMediaLocationUseCase = useCase,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openLocationEditor()
        assertEquals(52.0, viewModel.uiState.value.locationEditState?.initialLatitude!!, 0.0)
        assertEquals(4.0, viewModel.uiState.value.locationEditState?.initialLongitude!!, 0.0)

        detailsRepo.store["c1"] = MediaDetails(
            cloudId = "c1",
            place = PlaceDetails(53.0, 5.0, name = "Utrecht"),
        )
        viewModel.saveLocationEdit(53.0, 5.0)
        runCurrent()

        assertNull(viewModel.uiState.value.locationEditState)
        assertEquals(53.0, viewModel.uiState.value.detailsById["cloud_c1"]?.place?.latitude!!, 0.0)
        assertFalse("cloud_c1" in viewModel.uiState.value.mutatingIds)
        assertEquals(
            PatchField.Value(GpsEditDto(53.0, 5.0)),
            mutations.updatedRequests.single().gps,
        )

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveLocationEdit on local-only item updates localInfo immediately`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                sortTimestamp = 1000L,
                yearMonth = 202611,
                sizeBytes = 100L,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val source = FakeLocalMediaInfoSource(
            LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg"),
        )
        val overwrite = FakeRotationOverwriteHelper(writeGpsSize = 2048L)
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repo,
            mediaMutationRepository = FakeRotationMutationRepository(),
            localFileOverwriteHelper = overwrite,
            fullResFileCache = FakeFullResFileStore(),
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = source,
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            editMediaLocationUseCase = useCase,
            hasLocationPermissionProvider = { true },
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openLocationEditor()
        assertNotNull(viewModel.uiState.value.locationEditState)
        viewModel.saveLocationEdit(52.3676, 4.9041)
        runCurrent()

        assertEquals(
            listOf(Triple("content://media/external/images/media/1", 52.3676, 4.9041)),
            overwrite.writtenGps,
        )
        assertEquals(2048L, repo.getById("local_1")?.sizeBytes)
        val localInfo = viewModel.uiState.value.localInfoById["local_1"]
        assertEquals(52.3676, localInfo?.latitude!!, 0.0)
        assertEquals(4.9041, localInfo.longitude!!, 0.0)
        assertEquals(2048L, localInfo.sizeBytes)
        assertNull(viewModel.uiState.value.locationEditState)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveLocationEdit remove clears localInfo coordinates`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                sortTimestamp = 1000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val source = FakeLocalMediaInfoSource(
            LocalMediaInfo(
                fileName = "local.jpg",
                mimeType = "image/jpeg",
                latitude = 52.0,
                longitude = 4.0,
            ),
        )
        val overwrite = FakeRotationOverwriteHelper()
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repo,
            mediaMutationRepository = FakeRotationMutationRepository(),
            localFileOverwriteHelper = overwrite,
            fullResFileCache = FakeFullResFileStore(),
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = source,
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            editMediaLocationUseCase = useCase,
            hasLocationPermissionProvider = { true },
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openLocationEditor()
        assertEquals(52.0, viewModel.uiState.value.locationEditState?.initialLatitude!!, 0.0)
        assertEquals(4.0, viewModel.uiState.value.locationEditState?.initialLongitude!!, 0.0)
        viewModel.saveLocationEdit(null, null)
        runCurrent()

        assertEquals(
            listOf("content://media/external/images/media/1"),
            overwrite.removedGpsUris,
        )
        val localInfo = viewModel.uiState.value.localInfoById["local_1"]
        assertNull(localInfo?.latitude)
        assertNull(localInfo?.longitude)
        assertNull(viewModel.uiState.value.locationEditState)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveLocationEdit rejects active upload checked directly against Room even before flow updates`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                sortTimestamp = 1000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val uploadQueue = FakeUploadQueueStore(emitFlowUpdates = false)
        uploadQueue.upsert(
            UploadQueueEntity(
                mediaId = "local_1",
                localContentUri = "content://media/external/images/media/1",
                status = UploadStatus.QUEUED,
            ),
        )
        val overwrite = FakeRotationOverwriteHelper()
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repo,
            mediaMutationRepository = FakeRotationMutationRepository(),
            localFileOverwriteHelper = overwrite,
            fullResFileCache = FakeFullResFileStore(),
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(
                LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg"),
            ),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            editMediaLocationUseCase = useCase,
            hasLocationPermissionProvider = { true },
            uploadQueueStore = uploadQueue,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openLocationEditor()
        assertNotNull(viewModel.uiState.value.locationEditState)
        uploadQueue.upsert(
            UploadQueueEntity(
                mediaId = "local_1",
                localContentUri = "content://media/external/images/media/1",
                status = UploadStatus.HASHING,
            ),
        )
        assertFalse("local_1" in viewModel.uiState.value.activeTransferIds)

        viewModel.saveLocationEdit(52.0, 4.0)
        runCurrent()

        val editState = viewModel.uiState.value.locationEditState
        assertNotNull(editState)
        assertFalse(editState!!.isSaving)
        assertTrue(editState.errorMessage!!.contains("upload", ignoreCase = true))
        assertTrue(overwrite.writtenGps.isEmpty())
        assertTrue(viewModel.uiState.value.mutatingIds.isEmpty())

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveLocationEdit no-op closes picker without calling use case`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "cloud_c1",
                cloudId = "c1",
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val detailsRepo = FakeMediaDetailsRepository(
            mapOf(
                "c1" to MediaDetails(
                    cloudId = "c1",
                    place = PlaceDetails(52.0, 4.0, name = "Amsterdam"),
                ),
            ),
        )
        val mutations = FakeRotationMutationRepository(newCloudId = "c1")
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repo,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeRotationOverwriteHelper(),
            fullResFileCache = FakeFullResFileStore(),
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaMutationRepository = mutations,
            editMediaLocationUseCase = useCase,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openLocationEditor()
        assertNotNull(viewModel.uiState.value.locationEditState)
        viewModel.saveLocationEdit(52.0, 4.0)
        runCurrent()

        assertNull(viewModel.uiState.value.locationEditState)
        assertEquals(0, mutations.updateCalls)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `openLocationEditor blocks local-only without ACCESS_MEDIA_LOCATION`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                sortTimestamp = 1000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(
                LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg"),
            ),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            hasLocationPermissionProvider = { false },
            appScope = backgroundScope,
        )
        runCurrent()

        val messages = mutableListOf<String>()
        val collectJob = backgroundScope.launch {
            viewModel.messages.collect { messages += it }
        }
        runCurrent()

        viewModel.openLocationEditor()
        runCurrent()

        assertNull(viewModel.uiState.value.locationEditState)
        assertEquals(listOf("Allow location access to edit location"), messages)

        collectJob.cancel()
        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `onLocationPermissionGranted reloads local info and publishes coordinates`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                sortTimestamp = 1000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val source = FakeLocalMediaInfoSource(
            LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg"),
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = source,
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            appScope = backgroundScope,
        )
        runCurrent()
        viewModel.onSettledPage("local_1")
        runCurrent()
        assertNull(viewModel.uiState.value.localInfoById["local_1"]?.latitude)

        source.response = LocalMediaInfo(
            fileName = "local.jpg",
            mimeType = "image/jpeg",
            latitude = 52.0,
            longitude = 4.0,
        )
        viewModel.onLocationPermissionGranted()
        runCurrent()

        assertEquals(52.0, viewModel.uiState.value.localInfoById["local_1"]?.latitude!!, 0.0)
        assertTrue(source.requestedUris.size >= 2)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `openLocationEditor is ignored while a location commit holds mutatingIds`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "cloud_c1",
                cloudId = "c1",
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val gate = CompletableDeferred<String?>()
        val mutations = FakeRotationMutationRepository(gate = gate)
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repo,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeRotationOverwriteHelper(),
            fullResFileCache = FakeFullResFileStore(),
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaMutationRepository = mutations,
            editMediaLocationUseCase = useCase,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openLocationEditor()
        viewModel.saveLocationEdit(52.0, 4.0)
        runCurrent()

        assertTrue("cloud_c1" in viewModel.uiState.value.mutatingIds)
        val savingState = viewModel.uiState.value.locationEditState
        assertNotNull(savingState)
        assertTrue(savingState!!.isSaving)
        viewModel.openLocationEditor()
        assertEquals(savingState, viewModel.uiState.value.locationEditState)

        gate.complete("c1")
        runCurrent()

        assertFalse("cloud_c1" in viewModel.uiState.value.mutatingIds)
        assertNull(viewModel.uiState.value.locationEditState)
        assertEquals(1, mutations.updateCalls)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveCaptionEdit trims text, clears blanks, patches details in place, and skips no-ops`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "cloud_c1",
                cloudId = "c1",
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val detailsRepo = FakeMediaDetailsRepository(
            mapOf(
                "c1" to MediaDetails(
                    cloudId = "c1",
                    fileName = "one.jpg",
                    mimeType = "image/jpeg",
                    userCaption = "Old caption",
                ),
            ),
        )
        val mutations = FakeRotationMutationRepository(newCloudId = "c1")
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaMutationRepository = mutations,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openCaptionEditor()
        assertEquals("Old caption", viewModel.uiState.value.captionEditState?.initialCaption)
        viewModel.saveCaptionEdit("Old caption")
        runCurrent()
        assertNull(viewModel.uiState.value.captionEditState)
        assertEquals(0, mutations.updateCalls)

        viewModel.openCaptionEditor()
        viewModel.saveCaptionEdit("  New caption  ")
        runCurrent()
        assertNull(viewModel.uiState.value.captionEditState)
        assertEquals(1, mutations.updateCalls)
        assertEquals(PatchField.Value("New caption"), mutations.updatedRequests[0].userCaption)
        assertEquals("New caption", viewModel.uiState.value.detailsById["cloud_c1"]?.userCaption)

        viewModel.openCaptionEditor()
        viewModel.saveCaptionEdit("   ")
        runCurrent()
        assertNull(viewModel.uiState.value.captionEditState)
        assertEquals(PatchField.SetNull, mutations.updatedRequests[1].userCaption)
        assertNull(viewModel.uiState.value.detailsById["cloud_c1"]?.userCaption)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveCaptionEdit evicts cached details and invalidates cloud items`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "cloud_c1",
                cloudId = "c1",
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val detailsRepo = FakeMediaDetailsRepository(
            mapOf(
                "c1" to MediaDetails(
                    cloudId = "c1",
                    fileName = "one.jpg",
                    mimeType = "image/jpeg",
                    userCaption = "Old caption",
                ),
            ),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val mutations = FakeRotationMutationRepository(newCloudId = "c1")
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
            mediaMutationRepository = mutations,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openCaptionEditor()
        viewModel.saveCaptionEdit("Updated caption")
        runCurrent()

        assertEquals(PatchField.Value("Updated caption"), mutations.updatedRequests.single().userCaption)
        assertEquals(listOf("c1"), detailsRepo.evictedCloudIds)
        assertTrue(coordinator.cloudChanges.any { (upserted, _) -> "c1" in upserted })

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveCaptionEdit keeps active details populated while coordinator triggers refetch`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "cloud_c1",
                cloudId = "c1",
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val refetchGate = CompletableDeferred<Unit>()
        val backingDetails = mutableMapOf(
            "c1" to MediaDetails(
                cloudId = "c1",
                fileName = "one.jpg",
                mimeType = "image/jpeg",
                userCaption = "Old caption",
            ),
        )
        var fetchCalls = 0
        val gatedDetailsRepo = object : MediaDetailsRepository {
            override fun peek(cloudId: String): MediaDetails? = backingDetails[cloudId]

            override suspend fun get(cloudId: String): MediaDetails? {
                fetchCalls++
                if (fetchCalls > 1) {
                    refetchGate.await()
                }
                return backingDetails[cloudId]
            }

            override fun evict(cloudIds: Collection<String>) {
                cloudIds.forEach(backingDetails::remove)
            }

            override fun clear() {
                backingDetails.clear()
            }
        }
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = gatedDetailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            scope = backgroundScope,
        )
        val mutations = FakeRotationMutationRepository(newCloudId = "c1")
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = gatedDetailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
            mediaMutationRepository = mutations,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openCaptionEditor()
        viewModel.saveCaptionEdit("Updated caption")
        runCurrent()

        // While the follow-up /item refetch is still suspended, detailsById must stay populated
        // with the patched caption so MediaInfoPanel does not collapse or flash.
        assertEquals("Updated caption", viewModel.uiState.value.detailsById["cloud_c1"]?.userCaption)

        backingDetails["c1"] = MediaDetails(
            cloudId = "c1",
            fileName = "one.jpg",
            mimeType = "image/jpeg",
            userCaption = "Updated caption",
        )
        refetchGate.complete(Unit)
        runCurrent()

        assertEquals("Updated caption", viewModel.uiState.value.detailsById["cloud_c1"]?.userCaption)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveCaptionEdit retains dialog and surfaces error without evicting on failure`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "cloud_c1",
                cloudId = "c1",
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val detailsRepo = FakeMediaDetailsRepository(
            mapOf(
                "c1" to MediaDetails(
                    cloudId = "c1",
                    fileName = "one.jpg",
                    mimeType = "image/jpeg",
                    userCaption = "Old caption",
                ),
            ),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val mutations = FakeRotationMutationRepository(
            failure = MutationException("Caption is too long", httpCode = 422),
        )
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepo,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
            mediaMutationRepository = mutations,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openCaptionEditor()
        viewModel.saveCaptionEdit("New caption")
        runCurrent()

        val editState = viewModel.uiState.value.captionEditState
        assertNotNull(editState)
        assertFalse(editState!!.isSaving)
        assertEquals("Caption is too long", editState.errorMessage)
        assertEquals(1, mutations.updateCalls)
        assertTrue(detailsRepo.evictedCloudIds.isEmpty())
        assertTrue(coordinator.cloudChanges.isEmpty())
        assertEquals("Old caption", viewModel.uiState.value.detailsById["cloud_c1"]?.userCaption)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `saveDateTimeEdit marks synced photo stale when post-PUT local overwrite fails`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/external/images/media/1",
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val rotatedFile = tempFolder.newFile("c1_dt.jpg").apply { writeBytes(ByteArray(120)) }
        val fullResStore = FakeFullResFileStore(mapOf("c1" to rotatedFile))
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            scope = backgroundScope,
        )
        val mutations = FakeRotationMutationRepository(newCloudId = "c1")
        val editUseCase = EditMediaDateTimeUseCase(
            mediaRepository = repo,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeRotationOverwriteHelper(overwriteResult = null),
            fullResFileCache = fullResStore,
            mediaDetailsRepository = detailsRepository,
            mediaRefreshCoordinator = coordinator,
        )

        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
            mediaMutationRepository = mutations,
            editMediaDateTimeUseCase = editUseCase,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openDateTimeEditor()
        viewModel.saveDateTimeEdit(
            editedDateTime = LocalDateTime.of(2026, 11, 20, 14, 20, 37),
            editedOffsetSeconds = 3600,
        )
        runCurrent()

        assertNull(viewModel.uiState.value.dateTimeEditState)
        assertTrue("local_1" in viewModel.uiState.value.localOverwriteFailedIds)
        assertEquals(rotatedFile, viewModel.uiState.value.fullResFiles["local_1"])

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `cancelling viewer mid-save keeps mutation lock until background commit completes`() = testScope.runTest {
        val repo = rotationRepository()
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val fullResStore = FakeFullResFileStore()
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            scope = backgroundScope,
        )
        val gate = CompletableDeferred<String?>()
        val mutations = FakeRotationMutationRepository(newCloudId = "c1", gate = gate)
        val editUseCase = EditMediaDateTimeUseCase(
            mediaRepository = repo,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeRotationOverwriteHelper(),
            fullResFileCache = fullResStore,
            mediaDetailsRepository = detailsRepository,
            mediaRefreshCoordinator = coordinator,
        )

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
            mediaMutationRepository = mutations,
            editMediaDateTimeUseCase = editUseCase,
            appScope = backgroundScope,
        )
        runCurrent()

        viewModel.openDateTimeEditor()
        viewModel.saveDateTimeEdit(
            editedDateTime = LocalDateTime.of(2026, 11, 20, 14, 20, 37),
            editedOffsetSeconds = 3600,
        )
        runCurrent()

        assertTrue("cloud_c1" in coordinator.mutatingMediaIds.value)

        // Closing the viewer mid-flight cancels viewModelScope, not commitScope.
        viewModel.viewModelScope.cancel()
        runCurrent()

        assertTrue("cloud_c1" in coordinator.mutatingMediaIds.value)

        gate.complete("c1")
        runCurrent()

        assertFalse("cloud_c1" in coordinator.mutatingMediaIds.value)

        store.stop()
    }

    @Test
    fun `saveDateTimeEdit bumps image revision when healing a previously stale local overwrite`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/external/images/media/1",
                sortTimestamp = 2000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val store = TimelineProjectionStore(repo, backgroundScope, dispatchers)
        runCurrent()

        val fullResStore = FakeFullResFileStore()
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            scope = backgroundScope,
        )
        coordinator.markLocalOverwriteStale("local_1")

        val mutations = FakeRotationMutationRepository(newCloudId = "c1")
        val editUseCase = EditMediaDateTimeUseCase(
            mediaRepository = repo,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeRotationOverwriteHelper(overwriteResult = 512L),
            fullResFileCache = fullResStore,
            mediaDetailsRepository = detailsRepository,
            mediaRefreshCoordinator = coordinator,
        )

        val viewModel = MediaViewerViewModel(
            initialMediaId = "local_1",
            timelineProjectionStore = store,
            mediaRepository = repo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
            mediaMutationRepository = mutations,
            editMediaDateTimeUseCase = editUseCase,
            appScope = backgroundScope,
        )
        runCurrent()

        assertTrue("local_1" in viewModel.uiState.value.localOverwriteFailedIds)

        viewModel.openDateTimeEditor()
        viewModel.saveDateTimeEdit(
            editedDateTime = LocalDateTime.of(2026, 11, 20, 14, 20, 37),
            editedOffsetSeconds = 3600,
        )
        runCurrent()

        assertFalse("local_1" in viewModel.uiState.value.localOverwriteFailedIds)
        assertEquals(1, viewModel.uiState.value.imageRevisionById["local_1"])
        assertEquals(512L, repo.getById("local_1")?.sizeBytes)

        viewModel.viewModelScope.cancel()
        store.stop()
    }

    @Test
    fun `canJumpToTimeline stays false for timeline viewers even when the item is in the grid`() = testScope.runTest {
        val source = FakeProjectionSource()
        source.emit("cloud_c1")

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()

        assertFalse(viewModel.uiState.value.canJumpToTimeline)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `canJumpToTimeline is true for a folder viewer item that is in the main timeline`() = testScope.runTest {
        val source = FakeProjectionSource()
        source.emit("cloud_c1")
        val mainTimeline = FakeProjectionSource()

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mainTimelineProjectionSource = mainTimeline,
        )
        runCurrent()

        // Main timeline still loading: nothing proves the item is reachable yet.
        assertFalse(viewModel.uiState.value.canJumpToTimeline)
        assertEquals(1, mainTimeline.ensureStartedCount)

        mainTimeline.emit("cloud_c1")
        runCurrent()

        assertTrue(viewModel.uiState.value.canJumpToTimeline)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `canJumpToTimeline is false for unowned shared and unbacked-up local items`() = testScope.runTest {
        val source = FakeProjectionSource()
        source.emit("cloud_shared", "local_1")
        val mainTimeline = FakeProjectionSource()
        mainTimeline.emit("cloud_owned")

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_shared",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mainTimelineProjectionSource = mainTimeline,
        )
        runCurrent()

        assertFalse(viewModel.uiState.value.canJumpToTimeline)

        viewModel.onPageChanged("local_1")
        runCurrent()

        assertEquals("local_1", viewModel.uiState.value.activeMediaId)
        assertFalse(viewModel.uiState.value.canJumpToTimeline)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `canJumpToTimeline resolves an id redirect against the main timeline`() = testScope.runTest {
        val source = FakeProjectionSource()
        source.emit("cloud_old")
        val mainTimeline = FakeProjectionSource()
        mainTimeline.emit("cloud_new")
        val fullResStore = FakeFullResFileStore()
        val coordinator = DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            scope = backgroundScope,
        )

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_old",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = fullResStore,
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
            mainTimelineProjectionSource = mainTimeline,
        )
        runCurrent()

        assertFalse(viewModel.uiState.value.canJumpToTimeline)

        coordinator.onItemIdRedirected(oldMediaId = "cloud_old", newMediaId = "cloud_new")
        runCurrent()

        assertEquals("cloud_old", viewModel.uiState.value.activeMediaId)
        assertTrue(viewModel.uiState.value.canJumpToTimeline)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `allowJumpToTimeline false never advertises or tracks the main timeline`() = testScope.runTest {
        val source = FakeProjectionSource()
        source.emit("cloud_c1")
        val mainTimeline = FakeProjectionSource()
        mainTimeline.emit("cloud_c1")

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            mainTimelineProjectionSource = mainTimeline,
            allowJumpToTimeline = false,
        )
        runCurrent()

        assertFalse(viewModel.uiState.value.canJumpToTimeline)
        assertEquals(0, mainTimeline.ensureStartedCount)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `late Room fallback does not overwrite projection that finished loading first`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "cloud_c1",
                cloudId = "c1",
                localContentUri = null,
                yearMonth = 202611,
                sortTimestamp = 1000L,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        val gate = CompletableDeferred<Unit>()
        val gatedRepo = object : MediaRepository by repo {
            override suspend fun getById(id: String): MediaEntity? {
                gate.await()
                return repo.getById(id)
            }
        }
        val projectionFlow = MutableStateFlow<TimelineProjectionState>(TimelineProjectionState.Loading)
        val source = object : TimelineProjectionSource {
            override val state: StateFlow<TimelineProjectionState> = projectionFlow
        }

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = source,
            mediaRepository = gatedRepo,
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()
        assertTrue(viewModel.uiState.value.isProjectionLoading)

        projectionFlow.value = TimelineProjectionState.Loaded(
            persistentListOf(
                TimelineMediaProjection(
                    id = "cloud_c1",
                    cloudId = "c1",
                    localContentUri = null,
                    yearMonth = 202611,
                    ratio = 1.5f,
                    isVideo = false,
                    durationMs = null,
                    hasThumbnails = true,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
                TimelineMediaProjection(
                    id = "cloud_c2",
                    cloudId = "c2",
                    localContentUri = null,
                    yearMonth = 202611,
                    ratio = 1.5f,
                    isVideo = false,
                    durationMs = null,
                    hasThumbnails = true,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
            ),
        )
        runCurrent()
        assertEquals(2, viewModel.uiState.value.items.size)
        assertFalse(viewModel.uiState.value.isProjectionLoading)

        gate.complete(Unit)
        runCurrent()
        assertEquals(2, viewModel.uiState.value.items.size)
        assertEquals("cloud_c1", viewModel.uiState.value.activeMediaId)
        assertFalse(viewModel.uiState.value.isProjectionLoading)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `bin mode reflects allowFileDeletion and never advertises timeline jump`() = testScope.runTest {
        val source = FakeProjectionSource()
        source.emit("cloud_c1")
        val binRepo = FakeBinRepository(initialAllowFileDeletion = true)

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            allowJumpToTimeline = false,
            binRepository = binRepo,
            isBinMode = true,
        )
        runCurrent()

        assertTrue(viewModel.uiState.value.isBinMode)
        assertTrue(viewModel.uiState.value.allowPermanentDelete)
        assertFalse(viewModel.uiState.value.canJumpToTimeline)

        binRepo.setAllowFileDeletion(false)
        runCurrent()
        assertFalse(viewModel.uiState.value.allowPermanentDelete)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `sourceAlbumId surfaces in ui state so the panel can inert the current album row`() = testScope.runTest {
        val source = FakeProjectionSource()
        source.emit("cloud_c1")

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            sourceAlbumId = "album-1",
        )
        runCurrent()

        assertEquals("album-1", viewModel.uiState.value.sourceAlbumId)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `sourcePersonId surfaces in ui state so the panel can inert the current person tile`() = testScope.runTest {
        val source = FakeProjectionSource()
        source.emit("cloud_c1")

        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            sourcePersonId = "person-1",
        )
        runCurrent()

        assertEquals("person-1", viewModel.uiState.value.sourcePersonId)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `restoreActiveItem guards duplicate submits while mutation is in flight`() = testScope.runTest {
        val source = FakeProjectionSource()
        source.emit("cloud_c1", "cloud_c2")
        val gate = CompletableDeferred<Unit>()
        val binRepo = FakeBinRepository(initialAllowFileDeletion = true).apply {
            restoreGate = gate
        }
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            allowJumpToTimeline = false,
            binRepository = binRepo,
            isBinMode = true,
        )
        runCurrent()

        val pending = async { viewModel.restoreActiveItem() }
        runCurrent()

        assertTrue("cloud_c1" in viewModel.uiState.value.mutatingIds)
        assertEquals(listOf(listOf("c1")), binRepo.restoreCalls)
        assertNull(viewModel.restoreActiveItem())
        assertEquals(1, binRepo.restoreCalls.size)

        gate.complete(Unit)
        runCurrent()

        assertTrue(pending.await()!!.isSuccess)
        assertFalse("cloud_c1" in viewModel.uiState.value.mutatingIds)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `hardDeleteActiveItem guards duplicate submits while mutation is in flight`() = testScope.runTest {
        val source = FakeProjectionSource()
        source.emit("cloud_c1", "cloud_c2")
        val gate = CompletableDeferred<Unit>()
        val binRepo = FakeBinRepository(initialAllowFileDeletion = true).apply {
            hardDeleteGate = gate
        }
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            allowJumpToTimeline = false,
            binRepository = binRepo,
            isBinMode = true,
        )
        runCurrent()

        val pending = async { viewModel.hardDeleteActiveItem() }
        runCurrent()

        assertTrue("cloud_c1" in viewModel.uiState.value.mutatingIds)
        assertEquals(listOf(listOf("c1")), binRepo.hardDeleteCalls)
        assertNull(viewModel.hardDeleteActiveItem())
        assertEquals(1, binRepo.hardDeleteCalls.size)

        gate.complete(Unit)
        runCurrent()

        assertTrue(pending.await()!!.isSuccess)
        assertFalse("cloud_c1" in viewModel.uiState.value.mutatingIds)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `hardDeleteActiveItem advances to the next bin item and flags missing when the bin empties`() = testScope.runTest {
        val source = FakeProjectionSource()
        source.emit("cloud_c1", "cloud_c2")
        val binRepo = FakeBinRepository(initialAllowFileDeletion = true)
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c1",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
            allowJumpToTimeline = false,
            binRepository = binRepo,
            isBinMode = true,
        )
        runCurrent()

        val result = viewModel.hardDeleteActiveItem()
        runCurrent()
        assertTrue(result!!.isSuccess)
        assertEquals(listOf(listOf("c1")), binRepo.hardDeleteCalls)

        // BinViewModel drops the removed id from the shared projection.
        source.emit("cloud_c2")
        runCurrent()
        assertEquals("cloud_c2", viewModel.uiState.value.activeMediaId)
        assertFalse(viewModel.uiState.value.isActiveItemMissing)

        source.emit()
        runCurrent()
        assertTrue(viewModel.uiState.value.isActiveItemMissing)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `restored person viewer resolves initial item through Loading to Loaded without transient missing state`() = testScope.runTest {
        val source = FakeProjectionSource()
        val viewModel = MediaViewerViewModel(
            initialMediaId = "cloud_c2",
            timelineProjectionStore = source,
            mediaRepository = FakeMediaRepository(),
            mediaDetailsRepository = detailsRepository,
            fullResFileCache = FakeFullResFileStore(),
            localMediaInfoReader = FakeLocalMediaInfoSource(),
            mediaFileSharer = FakeMediaFileSharer(),
            dispatchers = dispatchers,
        )
        runCurrent()

        val loading = viewModel.uiState.value
        assertTrue(loading.isProjectionLoading)
        assertFalse(loading.isActiveItemMissing)
        assertEquals("cloud_c2", loading.activeMediaId)

        source.emit("cloud_c3", "cloud_c2", "cloud_c1")
        runCurrent()

        val loaded = viewModel.uiState.value
        assertFalse(loaded.isProjectionLoading)
        assertFalse(loaded.isActiveItemMissing)
        assertEquals("cloud_c2", loaded.activeMediaId)
        assertEquals(1, loaded.initialIndex)
        assertEquals(listOf("cloud_c3", "cloud_c2", "cloud_c1"), loaded.items.map { it.id })

        source.emit()
        runCurrent()
        assertTrue(viewModel.uiState.value.isActiveItemMissing)

        viewModel.viewModelScope.cancel()
    }

    private suspend fun rotationRepository(): FakeMediaRepository {
        val repo = FakeMediaRepository()
        repo.upsertAll(
            listOf(
                MediaEntity(
                    id = "cloud_c1",
                    cloudId = "c1",
                    ratio = 2f,
                    sortTimestamp = 1000L,
                    yearMonth = 202611,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
            ),
        )
        return repo
    }

    private fun TestScope.createRotationViewModel(
        repo: FakeMediaRepository,
        store: TimelineProjectionStore,
        mutations: FakeRotationMutationRepository,
        fullResStore: FullResFileStore = FakeFullResFileStore(),
        coordinator: MediaRefreshCoordinator? = null,
    ): MediaViewerViewModel = MediaViewerViewModel(
        initialMediaId = "cloud_c1",
        timelineProjectionStore = store,
        mediaRepository = repo,
        mediaDetailsRepository = detailsRepository,
        fullResFileCache = fullResStore,
        localMediaInfoReader = FakeLocalMediaInfoSource(),
        mediaFileSharer = FakeMediaFileSharer(),
        dispatchers = dispatchers,
        mediaRefreshCoordinator = coordinator,
        mediaMutationRepository = mutations,
        rotateMediaUseCase = RotateMediaUseCase(
            mediaRepository = repo,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeRotationOverwriteHelper(),
            fullResFileCache = fullResStore,
        ),
        appScope = backgroundScope,
    )
}

private class FakeUploadQueueStore(
    private val emitFlowUpdates: Boolean = true,
) : UploadQueueStore {
    private val entries = linkedMapOf<String, UploadQueueEntity>()
    private val flow = MutableStateFlow<List<UploadQueueEntity>>(emptyList())

    override fun observeAll(): Flow<List<UploadQueueEntity>> = flow

    override fun observeActiveTransferMediaIds(): Flow<Set<String>> = flow
        .map { list -> list.filter { it.status.isActiveTransfer }.mapTo(HashSet()) { it.mediaId } }
        .distinctUntilChanged()

    override fun observeQueuedOrActiveMediaIds(): Flow<Set<String>> = flow
        .map { list ->
            list.filter { it.status == UploadStatus.QUEUED || it.status.isActiveTransfer }
                .mapTo(HashSet()) { it.mediaId }
        }
        .distinctUntilChanged()

    override suspend fun getNextQueued(): UploadQueueEntity? = entries.values
        .filter { it.status == UploadStatus.QUEUED }
        .sortedWith(compareByDescending<UploadQueueEntity> { it.isManual }.thenBy { it.createdAtMs })
        .firstOrNull()

    override suspend fun getByStatus(status: UploadStatus): List<UploadQueueEntity> = entries.values.filter { it.status == status }

    override suspend fun getByMediaId(mediaId: String): UploadQueueEntity? = entries[mediaId]

    override suspend fun getAllMediaIds(): Set<String> = entries.keys.toSet()

    override suspend fun upsert(entry: UploadQueueEntity) {
        entries[entry.mediaId] = entry
        if (emitFlowUpdates) {
            flow.value = entries.values.toList()
        }
    }

    override suspend fun upsertAll(entries: List<UploadQueueEntity>) {
        entries.forEach { this.entries[it.mediaId] = it }
        if (emitFlowUpdates) {
            flow.value = this.entries.values.toList()
        }
    }

    override suspend fun deleteByMediaIds(mediaIds: Collection<String>) {
        mediaIds.forEach(entries::remove)
        if (emitFlowUpdates) {
            flow.value = entries.values.toList()
        }
    }

    override suspend fun updateSyncPasses(mediaId: String, passes: Int) {
        entries[mediaId]?.let { existing ->
            entries[mediaId] = existing.copy(syncPassesSinceUpload = passes)
            if (emitFlowUpdates) {
                flow.value = entries.values.toList()
            }
        }
    }

    override suspend fun updateStatus(
        mediaId: String,
        status: UploadStatus,
        lastError: String?,
        updatedAtMs: Long,
    ) {
        entries[mediaId]?.let { existing ->
            entries[mediaId] = existing.copy(
                status = status,
                lastError = lastError,
                updatedAtMs = updatedAtMs,
            )
            if (emitFlowUpdates) {
                flow.value = entries.values.toList()
            }
        }
    }

    override suspend fun deleteQueuedAutoByBucket(bucketId: String) = Unit

    override suspend fun pruneOrphaned() = Unit

    override suspend fun clearAll() {
        entries.clear()
        if (emitFlowUpdates) {
            flow.value = emptyList()
        }
    }
}

private class FakeMediaDetailsRepository(
    private val items: Map<String, MediaDetails> = emptyMap(),
    private val delayMs: Long = 0L,
) : MediaDetailsRepository {
    val requested = mutableListOf<String>()
    val evictedCloudIds = mutableListOf<String>()

    override fun peek(cloudId: String): MediaDetails? = if (delayMs == 0L) items[cloudId] else null

    override suspend fun get(cloudId: String): MediaDetails? {
        requested += cloudId
        if (delayMs > 0L) delay(delayMs)
        return items[cloudId]
    }

    override fun evict(cloudIds: Collection<String>) {
        evictedCloudIds += cloudIds
    }

    override fun clear() = Unit
}

private class FakeMutableMediaDetailsRepository(
    val store: MutableMap<String, MediaDetails>,
) : MediaDetailsRepository {
    override fun peek(cloudId: String): MediaDetails? = store[cloudId]

    override suspend fun get(cloudId: String): MediaDetails? = store[cloudId]

    override fun evict(cloudIds: Collection<String>) {
        // Keep backing store mutable for the test syncRunner, simulating a fresh server fetch.
    }

    override fun clear() {
        store.clear()
    }
}

private class FakeFullResFileStore(
    private val filesByCloudId: Map<String, File> = emptyMap(),
    private val getGateByCloudId: Map<String, CompletableDeferred<File?>> = emptyMap(),
) : FullResFileStore {
    val requestedCloudIds = mutableListOf<String>()

    override fun peek(cloudId: String): File? = filesByCloudId[cloudId]

    override suspend fun get(cloudId: String, fileName: String?): File? {
        requestedCloudIds += cloudId
        getGateByCloudId[cloudId]?.let { return it.await() }
        return filesByCloudId[cloudId]
    }

    override suspend fun evict(cloudId: String) = Unit

    override suspend fun clear() = Unit
}

private class FakeLocalMediaInfoSource(
    var response: LocalMediaInfo? = null,
) : LocalMediaInfoSource {
    val requestedUris = mutableListOf<String>()

    override suspend fun read(contentUri: String, isVideo: Boolean): LocalMediaInfo? {
        requestedUris += contentUri
        return response
    }
}

private class FakeMediaFileSharer : MediaFileSharer {
    var lastSharePreferCloud: Boolean? = null
    var lastCopyPreferCloud: Boolean? = null

    override suspend fun shareIntent(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        preferCloud: Boolean,
    ): Intent? {
        lastSharePreferCloud = preferCloud
        return null
    }

    override suspend fun shareMultipleIntent(items: List<dev.ruurd.photos.core.common.MediaShareItem>): Intent? = null

    override suspend fun copyToClipboard(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        preferCloud: Boolean,
    ): Boolean {
        lastCopyPreferCloud = preferCloud
        return false
    }

    override suspend fun wallpaperIntent(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        preferCloud: Boolean,
    ): Intent? = null
}

private class FakeRotationMutationRepository(
    private val newCloudId: String? = null,
    private val gate: CompletableDeferred<String?>? = null,
    private val failure: Throwable? = null,
) : MediaMutationRepository {
    var updateCalls = 0
    val updatedRequests = mutableListOf<UpdateMediaItemRequestDto>()

    override suspend fun updateItem(
        cloudId: String,
        request: UpdateMediaItemRequestDto,
    ): Result<String> {
        updateCalls++
        updatedRequests += request
        if (failure != null) return Result.failure(failure)
        val resolved = if (gate != null) gate.await() else newCloudId
        return resolved?.let { Result.success(it) } ?: Result.failure(IOException("offline"))
    }

    override suspend fun reprocess(cloudId: String): Result<Unit> = Result.success(Unit)

    override suspend fun softDelete(cloudIds: List<String>): Result<Unit> = Result.success(Unit)

    override suspend fun restore(cloudIds: List<String>): Result<Unit> = Result.success(Unit)

    override suspend fun hardDelete(
        cloudIds: List<String>,
        onChunkConfirmed: suspend (List<String>) -> Unit,
    ): Result<Unit> = Result.success(Unit)
}

private class FakeRotationOverwriteHelper(
    var overwriteResult: Long? = 100L,
    var writeGpsSize: Long? = 100L,
    var removeGpsSize: Long? = 100L,
) : LocalFileOverwriteHelper {
    val writtenOrientations = mutableListOf<Int>()
    val writtenDateTimes = mutableListOf<String>()
    val writtenGps = mutableListOf<Triple<String, Double, Double>>()
    val removedGpsUris = mutableListOf<String>()

    override suspend fun writeOrientation(contentUri: String, orientation: Int): Long {
        writtenOrientations += orientation
        return 100L
    }

    override suspend fun writeDateTime(
        contentUri: String,
        exifDateTime: String,
        exifOffset: String,
    ): Long {
        writtenDateTimes += exifDateTime
        return 100L
    }

    override suspend fun writeGps(contentUri: String, latitude: Double, longitude: Double): Long? {
        writtenGps += Triple(contentUri, latitude, longitude)
        return writeGpsSize
    }

    override suspend fun removeGps(contentUri: String): Long? {
        removedGpsUris += contentUri
        return removeGpsSize
    }

    override suspend fun overwriteFromCloud(
        cloudId: String,
        contentUri: String,
        fileName: String?,
    ): Long? = overwriteResult
}

private class FakeProjectionSource : TimelineProjectionSource {
    private val stateFlow = MutableStateFlow<TimelineProjectionState>(TimelineProjectionState.Loading)
    override val state: StateFlow<TimelineProjectionState> = stateFlow
    var ensureStartedCount = 0
        private set

    override fun ensureStarted() {
        ensureStartedCount++
    }

    fun emit(vararg ids: String) {
        stateFlow.value = TimelineProjectionState.Loaded(
            ids.map { id ->
                TimelineMediaProjection(
                    id = id,
                    cloudId = id.removePrefix("cloud_").takeIf { id.startsWith("cloud_") },
                    localContentUri = null,
                    yearMonth = 202611,
                    ratio = 1f,
                    isVideo = false,
                    durationMs = null,
                    hasThumbnails = true,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                )
            }.toPersistentList(),
        )
    }
}

private class FakeMotionPhotoReader(
    private val onRead: (String) -> LocalMotionVideo?,
) : LocalMotionPhotoReaderSource {
    val readUris = mutableListOf<String>()

    override suspend fun read(uriString: String): LocalMotionVideo? {
        readUris += uriString
        return onRead(uriString)
    }
}

private class FakeMotionPhotoCacheStore : MotionPhotoCacheStore {
    val evictedUris = mutableListOf<String>()

    override suspend fun copyLocalRange(
        contentResolver: ContentResolver,
        uri: String,
        startOffset: Long,
        length: Long,
    ): File? = null

    override suspend fun evict(uri: String) {
        evictedUris += uri
    }

    override suspend fun clear() = Unit
}
