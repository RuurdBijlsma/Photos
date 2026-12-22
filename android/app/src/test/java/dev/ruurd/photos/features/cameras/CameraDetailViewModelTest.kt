package dev.ruurd.photos.features.cameras

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.proto.CameraInfo
import dev.ruurd.photos.core.network.proto.FullCameraPhotosResponse
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.domain.model.CameraSummary
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.repository.CameraRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class CameraDetailViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val dispatchers = TestAppDispatchers(testDispatcher)
    private val createdViewModels = mutableListOf<CameraDetailViewModel>()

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
    fun `empty 404 camera resolves to Loaded empty list with no error and keeps route identity`() = testScope.runTest {
        val repo = FakeCameraRepository(
            photosResults = mutableListOf(
                Result.success(
                    FullCameraPhotosResponse.newBuilder()
                        .setCamera(
                            CameraInfo.newBuilder()
                                .setMake("Google")
                                .setModel("Pixel 8 Pro")
                                .setPhotoCount(0)
                                .setThumbnailId(""),
                        )
                        .build(),
                ),
            ),
        )
        val viewModel = createViewModel(repo, make = "Google", model = "Pixel 8 Pro")
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val projection = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(projection.items.isEmpty())
        assertFalse(viewModel.uiState.value.isLoading)
        assertNull(viewModel.uiState.value.errorMessage)
        assertEquals("Google", viewModel.uiState.value.make)
        assertEquals("Pixel 8 Pro", viewModel.uiState.value.model)
        assertEquals(0, viewModel.uiState.value.itemCount)
    }

    @Test
    fun `initial network error unblocks projection to Loaded empty list and sets error message`() = testScope.runTest {
        val repo = FakeCameraRepository(
            photosResults = mutableListOf(
                Result.failure(IOException("timeout")),
            ),
        )
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val projection = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(projection.items.isEmpty())
        assertFalse(viewModel.uiState.value.isLoading)
        assertTrue(viewModel.uiState.value.errorMessage?.isNotBlank() == true)
    }

    @Test
    fun `offline initial load unblocks projection and reloads automatically on reconnect`() = testScope.runTest {
        val online = MutableStateFlow(false)
        val repo = FakeCameraRepository(
            photosResults = mutableListOf(
                Result.success(photosResponse("Google", "Pixel 8 Pro", listOf("c1"))),
            ),
        )
        val viewModel = createViewModel(repo, isOnlineFlow = online)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val offlineProjection = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertTrue(offlineProjection.items.isEmpty())
        assertTrue(viewModel.uiState.value.errorMessage?.contains("offline", ignoreCase = true) == true)
        assertEquals(0, repo.getCameraPhotosCalls)

        online.value = true
        runCurrent()

        val loaded = viewModel.projectionSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c1"), loaded.items.map { it.id })
        assertNull(viewModel.uiState.value.errorMessage)
        assertEquals(1, repo.getCameraPhotosCalls)
    }

    @Test
    fun `coalesces back-to-back upserted events into a single refresh`() = testScope.runTest {
        val repo = FakeCameraRepository(
            photosResults = mutableListOf(
                Result.success(photosResponse("Google", "Pixel 8 Pro", listOf("c1"))),
                Result.success(photosResponse("Google", "Pixel 8 Pro", listOf("c1", "c2"))),
            ),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val viewModel = createViewModel(repo, coordinator = coordinator)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        assertEquals(1, repo.getCameraPhotosCalls)

        coordinator.invalidateCloudItems(listOf("c2"))
        advanceTimeBy(100L)
        coordinator.onCloudItemsChanged(upserted = listOf("c2"), deleted = emptyList())
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(1, repo.getCameraPhotosCalls)

        advanceTimeBy(200L)
        runCurrent()
        assertEquals(2, repo.getCameraPhotosCalls)
        assertEquals(2, viewModel.uiState.value.itemCount)
    }

    @Test
    fun `manual refresh queued behind background refresh preserves userTriggered error snackbar`() = testScope.runTest {
        val bgGate = CompletableDeferred<Unit>()
        var callIndex = 0
        val repo = object : CameraRepository {
            override suspend fun getCameras(): Result<List<CameraSummary>> = Result.success(emptyList())

            override suspend fun getCameraPhotos(
                make: String,
                model: String,
            ): Result<FullCameraPhotosResponse> {
                callIndex++
                return when (callIndex) {
                    1 -> Result.success(photosResponse(make, model, listOf("c1")))

                    2 -> {
                        bgGate.await()
                        Result.success(photosResponse(make, model, listOf("c1")))
                    }

                    else -> Result.failure(IOException("failed"))
                }
            }

            override fun clearSessionState() = Unit
        }
        val coordinator = FakeMediaRefreshCoordinator()
        val messages = mutableListOf<String>()
        val viewModel = createViewModel(repo, coordinator = coordinator)
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        runCurrent()

        coordinator.invalidateCloudItems(listOf("c1"))
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(2, callIndex)

        viewModel.refresh()
        runCurrent()

        bgGate.complete(Unit)
        runCurrent()

        assertEquals(3, callIndex)
        assertEquals(1, messages.size)
        assertEquals(1, viewModel.uiState.value.itemCount)
    }

    @Test
    fun `skips rehydration and preserves layout instance when refreshed server list is unchanged`() = testScope.runTest {
        val backing = FakeMediaRepository()
        var cloudLookupCalls = 0
        val spyMediaRepo = object : MediaRepository by backing {
            override suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity> {
                cloudLookupCalls++
                return backing.getAllByCloudIds(cloudIds)
            }
        }
        val response = photosResponse("Google", "Pixel 8 Pro", listOf("c1", "c2"))
        val repo = FakeCameraRepository(
            photosResults = mutableListOf(Result.success(response), Result.success(response)),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val viewModel = createViewModel(
            repository = repo,
            coordinator = coordinator,
            mediaRepo = spyMediaRepo,
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val initialLayout = viewModel.uiState.value.layout
        val initialLookups = cloudLookupCalls
        assertEquals(1, repo.getCameraPhotosCalls)
        assertEquals(1, initialLookups)

        // Unrelated upsert triggers GET /api/camera, but unchanged items skip hydration & layout.
        coordinator.invalidateCloudItems(listOf("other_camera_photo"))
        advanceTimeBy(300L)
        runCurrent()

        assertEquals(2, repo.getCameraPhotosCalls)
        assertEquals(initialLookups, cloudLookupCalls)
        assertSame(initialLayout, viewModel.uiState.value.layout)
    }

    @Test
    fun `clears remote fingerprint on delete so undo returning identical list restores item`() = testScope.runTest {
        val response = photosResponse("Google", "Pixel 8 Pro", listOf("c1", "c2"))
        val repo = FakeCameraRepository(
            photosResults = mutableListOf(Result.success(response), Result.success(response)),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val viewModel = createViewModel(repo, coordinator = coordinator)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        assertEquals(2, viewModel.uiState.value.itemCount)

        // Local delete drops c1; Undo emits upserted and server returns the same [c1, c2] list.
        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = listOf("c1"))
        runCurrent()
        assertEquals(1, viewModel.uiState.value.itemCount)

        coordinator.invalidateCloudItems(listOf("c1"))
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(2, repo.getCameraPhotosCalls)
        assertEquals(2, viewModel.uiState.value.itemCount)
    }

    @Test
    fun `defers background upserted refresh while off-screen until subscriber attaches`() = testScope.runTest {
        val repo = FakeCameraRepository(
            photosResults = mutableListOf(
                Result.success(photosResponse("Google", "Pixel 8 Pro", listOf("c1"))),
                Result.success(photosResponse("Google", "Pixel 8 Pro", listOf("c1", "c2"))),
            ),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val viewModel = createViewModel(repo, coordinator = coordinator)
        runCurrent()
        assertEquals(1, repo.getCameraPhotosCalls)

        coordinator.invalidateCloudItems(listOf("c2"))
        advanceTimeBy(400L)
        runCurrent()
        assertEquals(1, repo.getCameraPhotosCalls)

        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        assertEquals(2, repo.getCameraPhotosCalls)
        assertEquals(2, viewModel.uiState.value.itemCount)
    }

    @Test
    fun `grid scale defaults to normal squares and preview and commit update the camera scale`() = testScope.runTest {
        val repo = FakeCameraRepository(
            photosResults = mutableListOf(
                Result.success(photosResponse("Google", "Pixel 8 Pro", listOf("c1"))),
            ),
        )
        val prefs = InMemoryGridScalePreferencesSource()
        val viewModel = createViewModel(
            repo,
            make = "Google",
            model = "Pixel 8 Pro",
            gridScalePreferencesSource = prefs,
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals(TimelineGridScale.NORMAL_SQUARES, viewModel.uiState.value.layout.gridScale)

        viewModel.previewGridScale(TimelineGridScale.SMALL_SQUARES)
        runCurrent()
        assertEquals(TimelineGridScale.SMALL_SQUARES, viewModel.uiState.value.layout.gridScale)

        viewModel.commitGridScale(TimelineGridScale.JUSTIFIED_BIG)
        runCurrent()
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, prefs.preferences.value.gridScale(GridScaleViewer.CAMERA))
    }

    private fun createViewModel(
        repository: CameraRepository,
        make: String = "Google",
        model: String = "Pixel 8 Pro",
        isOnlineFlow: MutableStateFlow<Boolean> = MutableStateFlow(true),
        coordinator: FakeMediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
        mediaRepo: MediaRepository = FakeMediaRepository(),
        gridScalePreferencesSource: InMemoryGridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
    ): CameraDetailViewModel = CameraDetailViewModel(
        make = make,
        model = model,
        cameraRepository = repository,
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
    ).also { createdViewModels += it }

    private fun photosResponse(
        make: String,
        model: String,
        ids: List<String>,
    ): FullCameraPhotosResponse = FullCameraPhotosResponse.newBuilder()
        .setCamera(
            CameraInfo.newBuilder()
                .setMake(make)
                .setModel(model)
                .setPhotoCount(ids.size)
                .setThumbnailId(ids.firstOrNull().orEmpty()),
        )
        .addAllItems(
            ids.mapIndexed { index, id ->
                SimpleTimelineItem.newBuilder()
                    .setId(id)
                    .setRatio(1.5f)
                    .setSortTimestamp((ids.size - index) * 1_000L)
                    .setHasThumbnails(true)
                    .build()
            },
        )
        .build()

    private class FakeCameraRepository(
        private val photosResults: MutableList<Result<FullCameraPhotosResponse>> = mutableListOf(),
    ) : CameraRepository {
        var getCameraPhotosCalls = 0
            private set

        override suspend fun getCameras(): Result<List<CameraSummary>> = Result.success(emptyList())

        override suspend fun getCameraPhotos(
            make: String,
            model: String,
        ): Result<FullCameraPhotosResponse> {
            getCameraPhotosCalls++
            return if (photosResults.isNotEmpty()) {
                photosResults.removeAt(0)
            } else {
                Result.success(FullCameraPhotosResponse.getDefaultInstance())
            }
        }

        override fun clearSessionState() = Unit
    }
}
