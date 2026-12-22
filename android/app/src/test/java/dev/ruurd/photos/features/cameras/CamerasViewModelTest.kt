package dev.ruurd.photos.features.cameras

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.network.CollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.CollectionViewScreen
import dev.ruurd.photos.core.network.InMemoryCollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.core.network.proto.FullCameraPhotosResponse
import dev.ruurd.photos.domain.model.CameraSummary
import dev.ruurd.photos.domain.repository.CameraRepository
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class CamerasViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val createdViewModels = mutableListOf<CamerasViewModel>()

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
    fun `sortCameras sorts by photo count, make, and model with case-insensitive tie-breakers`() {
        val cameras = listOf(
            CameraSummary(make = "sony", model = "A7 IV", photoCount = 10, thumbnailId = "t1"),
            CameraSummary(make = "Apple", model = "iPhone 15", photoCount = 20, thumbnailId = "t2"),
            CameraSummary(make = "Canon", model = "a1", photoCount = 10, thumbnailId = "t3"),
            CameraSummary(make = "apple", model = "iPhone 14", photoCount = 10, thumbnailId = "t4"),
        )

        assertEquals(
            listOf("iPhone 15", "a1", "A7 IV", "iPhone 14"),
            sortCameras(cameras, CameraSortField.PHOTO_COUNT, SortDirection.Desc).map { it.model },
        )
        assertEquals(
            listOf("a1", "A7 IV", "iPhone 14", "iPhone 15"),
            sortCameras(cameras, CameraSortField.PHOTO_COUNT, SortDirection.Asc).map { it.model },
        )
        assertEquals(
            listOf("iPhone 14", "iPhone 15", "a1", "A7 IV"),
            sortCameras(cameras, CameraSortField.MAKE, SortDirection.Asc).map { it.model },
        )
        assertEquals(
            listOf("A7 IV", "a1", "iPhone 14", "iPhone 15"),
            sortCameras(cameras, CameraSortField.MAKE, SortDirection.Desc).map { it.model },
        )
        assertEquals(
            listOf("a1", "A7 IV", "iPhone 14", "iPhone 15"),
            sortCameras(cameras, CameraSortField.MODEL, SortDirection.Asc).map { it.model },
        )
        assertEquals(
            listOf("iPhone 15", "iPhone 14", "A7 IV", "a1"),
            sortCameras(cameras, CameraSortField.MODEL, SortDirection.Desc).map { it.model },
        )
    }

    @Test
    fun `setSortField uses natural default direction and toggles when re-selected`() = testScope.runTest {
        val repo = FakeCameraRepository()
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals(CameraSortField.PHOTO_COUNT, viewModel.uiState.value.sortField)
        assertEquals(SortDirection.Desc, viewModel.uiState.value.sortDirection)

        viewModel.setSortField(CameraSortField.PHOTO_COUNT)
        runCurrent()
        assertEquals(SortDirection.Asc, viewModel.uiState.value.sortDirection)

        viewModel.setSortField(CameraSortField.MAKE)
        runCurrent()
        assertEquals(CameraSortField.MAKE, viewModel.uiState.value.sortField)
        assertEquals(SortDirection.Asc, viewModel.uiState.value.sortDirection)

        viewModel.setSortField(CameraSortField.MAKE)
        runCurrent()
        assertEquals(SortDirection.Desc, viewModel.uiState.value.sortDirection)

        viewModel.toggleSortDirection()
        runCurrent()
        assertEquals(SortDirection.Asc, viewModel.uiState.value.sortDirection)
    }

    @Test
    fun `offline initial state sets error and automatically loads when online`() = testScope.runTest {
        val online = MutableStateFlow(false)
        val repo = FakeCameraRepository(
            listResults = mutableListOf(
                Result.success(listOf(CameraSummary("Google", "Pixel 8", 5, "c1"))),
            ),
        )
        val viewModel = createViewModel(repo, isOnlineFlow = online)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertFalse(viewModel.uiState.value.isLoading)
        assertTrue(viewModel.uiState.value.cameras.isEmpty())
        assertTrue(viewModel.uiState.value.errorMessage?.contains("offline", ignoreCase = true) == true)
        assertEquals(0, repo.getCamerasCalls)

        online.value = true
        runCurrent()

        assertEquals(1, repo.getCamerasCalls)
        assertNull(viewModel.uiState.value.errorMessage)
        assertEquals(listOf("Pixel 8"), viewModel.uiState.value.cameras.map { it.model })
    }

    @Test
    fun `refresh keeps cached cameras on failure and emits message only for user-triggered refresh`() = testScope.runTest {
        val repo = FakeCameraRepository(
            listResults = mutableListOf(
                Result.success(listOf(CameraSummary("Sony", "A7 III", 12, "c1"))),
                Result.failure(IOException("boom")),
                Result.failure(IOException("still down")),
            ),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val messages = mutableListOf<String>()
        val viewModel = createViewModel(repo, coordinator = coordinator)
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        runCurrent()

        assertEquals(listOf("A7 III"), viewModel.uiState.value.cameras.map { it.model })

        // Background invalidation failure should not emit a snackbar.
        coordinator.onCloudItemsChanged(upserted = listOf("c1"), deleted = emptyList())
        advanceTimeBy(300L)
        runCurrent()

        assertEquals(2, repo.getCamerasCalls)
        assertEquals(listOf("A7 III"), viewModel.uiState.value.cameras.map { it.model })
        assertNull(viewModel.uiState.value.errorMessage)
        assertTrue(messages.isEmpty())

        // User-triggered failure emits a snackbar while keeping cached list visible.
        viewModel.refresh()
        runCurrent()

        assertEquals(3, repo.getCamerasCalls)
        assertEquals(listOf("A7 III"), viewModel.uiState.value.cameras.map { it.model })
        assertEquals(1, messages.size)
    }

    @Test
    fun `queued manual refresh behind background refresh preserves error message`() = testScope.runTest {
        val firstGate = CompletableDeferred<Unit>()
        var callIndex = 0
        val repo = object : CameraRepository {
            override suspend fun getCameras(): Result<List<CameraSummary>> {
                callIndex++
                return when (callIndex) {
                    1 -> Result.success(listOf(CameraSummary("Sony", "A7 III", 4, "c1")))

                    2 -> {
                        firstGate.await()
                        Result.success(listOf(CameraSummary("Sony", "A7 III", 3, "c1")))
                    }

                    else -> Result.failure(IOException("server error"))
                }
            }

            override suspend fun getCameraPhotos(
                make: String,
                model: String,
            ): Result<FullCameraPhotosResponse> = Result.success(FullCameraPhotosResponse.getDefaultInstance())

            override fun clearSessionState() = Unit
        }
        val coordinator = FakeMediaRefreshCoordinator()
        val messages = mutableListOf<String>()
        val viewModel = createViewModel(repo, coordinator = coordinator)
        backgroundScope.launch { viewModel.uiState.collect {} }
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        runCurrent()

        // Start a background refresh and hold it open.
        coordinator.onCloudItemsChanged(upserted = listOf("c1"), deleted = emptyList())
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(2, callIndex)

        // Another invalidation while in flight queues a follow-up refresh.
        coordinator.onCloudItemsChanged(upserted = listOf("c1"), deleted = emptyList())
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(2, callIndex)

        // Manual refresh queues behind the in-flight background refresh.
        viewModel.refresh()
        runCurrent()

        firstGate.complete(Unit)
        runCurrent()

        assertEquals(3, callIndex)
        assertEquals(1, messages.size)
    }

    @Test
    fun `debounces cloud invalidations and ignores localCopiesRemoved`() = testScope.runTest {
        val repo = FakeCameraRepository(
            listResults = mutableListOf(
                Result.success(listOf(CameraSummary("Canon", "R6", 8, "c1"))),
                Result.success(listOf(CameraSummary("Canon", "R6", 7, "c1"))),
            ),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val viewModel = createViewModel(repo, coordinator = coordinator)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        assertEquals(1, repo.getCamerasCalls)

        // DEVICE_ONLY local copy removals do not change server counts or cover IDs.
        coordinator.onLocalCopiesRemoved(listOf("c2"))
        advanceTimeBy(400L)
        runCurrent()
        assertEquals(1, repo.getCamerasCalls)

        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = listOf("c1"))
        advanceTimeBy(100L)
        coordinator.onCloudItemsChanged(upserted = listOf("c2"), deleted = emptyList())
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(1, repo.getCamerasCalls)

        advanceTimeBy(200L)
        runCurrent()
        assertEquals(2, repo.getCamerasCalls)
        assertEquals(7, viewModel.uiState.value.cameras.single().photoCount)
    }

    @Test
    fun `defers cloud invalidation refresh while off-screen until subscriber reattaches`() = testScope.runTest {
        val repo = FakeCameraRepository(
            listResults = mutableListOf(
                Result.success(listOf(CameraSummary("Canon", "R6", 8, "c1"))),
                Result.success(listOf(CameraSummary("Canon", "R6", 6, "c1"))),
            ),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val viewModel = createViewModel(repo, coordinator = coordinator)
        runCurrent()
        assertEquals(1, repo.getCamerasCalls)

        // No collector attached (route buried in back stack): refresh is deferred.
        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = listOf("c1"))
        advanceTimeBy(400L)
        runCurrent()
        assertEquals(1, repo.getCamerasCalls)

        // Returning to CamerasRoute attaches a collector and triggers the deferred refresh once.
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        assertEquals(2, repo.getCamerasCalls)
        assertEquals(6, viewModel.uiState.value.cameras.single().photoCount)
    }

    @Test
    fun `search filters filteredCameras by model or make while keeping cameras intact`() = testScope.runTest {
        val repo = FakeCameraRepository(
            listResults = mutableListOf(
                Result.success(
                    listOf(
                        CameraSummary("Google", "Pixel 8 Pro", 20, "c1"),
                        CameraSummary("OnePlus", "ONEPLUS A6013", 10, "c2"),
                        CameraSummary("samsung", "Galaxy Nexus", 5, "c3"),
                    ),
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals(3, viewModel.uiState.value.filteredCameras.size)

        viewModel.openSearch()
        viewModel.onSearchQueryChanged("  oneplus ")
        runCurrent()
        assertTrue(viewModel.uiState.value.isSearchActive)
        assertEquals(listOf("ONEPLUS A6013"), viewModel.uiState.value.filteredCameras.map { it.model })
        assertEquals(3, viewModel.uiState.value.cameras.size)

        viewModel.onSearchQueryChanged("pixel")
        runCurrent()
        assertEquals(listOf("Pixel 8 Pro"), viewModel.uiState.value.filteredCameras.map { it.model })

        viewModel.closeSearch()
        runCurrent()
        assertFalse(viewModel.uiState.value.isSearchActive)
        assertEquals("", viewModel.uiState.value.searchQuery)
        assertEquals(3, viewModel.uiState.value.filteredCameras.size)
    }

    @Test
    fun `toggleViewMode switches between grid and list layouts`() = testScope.runTest {
        val repo = FakeCameraRepository()
        val viewModel = createViewModel(repo)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertFalse(viewModel.uiState.value.isListView)
        viewModel.toggleViewMode()
        runCurrent()
        assertTrue(viewModel.uiState.value.isListView)
        viewModel.toggleViewMode()
        runCurrent()
        assertFalse(viewModel.uiState.value.isListView)
    }

    @Test
    fun `view mode is restored from preferences and toggle persists it`() = testScope.runTest {
        val source = InMemoryCollectionViewModePreferencesSource()
        source.setListView(CollectionViewScreen.CAMERAS, true)
        val viewModel = createViewModel(
            FakeCameraRepository(),
            collectionViewModePreferencesSource = source,
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertTrue(viewModel.uiState.value.isListView)

        viewModel.toggleViewMode()
        runCurrent()
        assertFalse(viewModel.uiState.value.isListView)
        assertFalse(source.preferences.value.isListView(CollectionViewScreen.CAMERAS))
    }

    private fun createViewModel(
        repository: CameraRepository,
        isOnlineFlow: MutableStateFlow<Boolean> = MutableStateFlow(true),
        coordinator: FakeMediaRefreshCoordinator? = null,
        collectionViewModePreferencesSource: CollectionViewModePreferencesSource =
            InMemoryCollectionViewModePreferencesSource(),
    ): CamerasViewModel = CamerasViewModel(
        cameraRepository = repository,
        isOnlineFlow = isOnlineFlow,
        serverUrlFlow = MutableStateFlow("http://example.test"),
        mediaRefreshCoordinator = coordinator,
        refreshDebounceMs = 250L,
        collectionViewModePreferencesSource = collectionViewModePreferencesSource,
    ).also { createdViewModels += it }

    private class FakeCameraRepository(
        private val listResults: MutableList<Result<List<CameraSummary>>> = mutableListOf(),
    ) : CameraRepository {
        var getCamerasCalls = 0
            private set

        override suspend fun getCameras(): Result<List<CameraSummary>> {
            getCamerasCalls++
            return if (listResults.isNotEmpty()) {
                listResults.removeAt(0)
            } else {
                Result.success(emptyList())
            }
        }

        override suspend fun getCameraPhotos(
            make: String,
            model: String,
        ): Result<FullCameraPhotosResponse> = Result.success(FullCameraPhotosResponse.getDefaultInstance())

        override fun clearSessionState() = Unit
    }
}
