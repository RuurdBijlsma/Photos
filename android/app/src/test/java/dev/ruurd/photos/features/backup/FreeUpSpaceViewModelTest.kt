package dev.ruurd.photos.features.backup

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.image.MemoryCacheKeyRegistry
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.domain.model.MediaAccess
import dev.ruurd.photos.domain.model.MediaAccessState
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.FreeUpSpaceUseCase
import dev.ruurd.photos.testing.FakeDeviceMediaDeleter
import dev.ruurd.photos.testing.FakeFullResFileStore
import dev.ruurd.photos.testing.FakeLocalMediaStore
import dev.ruurd.photos.testing.FakeMediaDetailsRepository
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeShareFileStore
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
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
class FreeUpSpaceViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private val repository = FakeMediaRepository()
    private val uploadQueue = FakeUploadQueueStore()
    private val localStore = FakeLocalMediaStore()
    private val coordinator = FakeMediaRefreshCoordinator()
    private val deleter = FakeDeviceMediaDeleter()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.createViewModel(): FreeUpSpaceViewModel {
        val deleteMediaUseCase = DeleteMediaUseCase(
            mediaRepository = repository,
            mediaMutationRepository = NoopMediaMutationRepository,
            uploadQueueStore = uploadQueue,
            deviceMediaDeleter = deleter,
            mediaDetailsRepository = FakeMediaDetailsRepository(),
            fullResFileCache = FakeFullResFileStore(),
            shareCache = FakeShareFileStore(),
            memoryCacheKeyRegistry = MemoryCacheKeyRegistry(),
            mediaRefreshCoordinator = coordinator,
            dispatchers = dispatchers,
            isOnline = { true },
            appScope = this,
        )
        val freeUpSpaceUseCase = FreeUpSpaceUseCase(
            mediaRepository = repository,
            uploadQueueStore = uploadQueue,
            localMediaStore = localStore,
            mediaAccess = { MediaAccessState(MediaAccess.FULL, MediaAccess.FULL) },
            mediaRefreshCoordinator = coordinator,
            deleteMediaUseCase = deleteMediaUseCase,
            dispatchers = dispatchers,
        )
        return FreeUpSpaceViewModel(freeUpSpaceUseCase = freeUpSpaceUseCase)
    }

    private fun syncedMedia(id: String, sizeBytes: Long) = MediaEntity(
        id = id,
        cloudId = "cloud-$id",
        localContentUri = "content://$id",
        bucketId = "camera",
        bucketName = "Camera",
        relativePath = "DCIM/Camera/",
        syncStatus = SyncStatus.SYNCED,
        sizeBytes = sizeBytes,
    )

    @Test
    fun `initial scan populates reclaimable items and freeUpSpace clears them and rescans`() = testScope.runTest {
        repository.upsert(syncedMedia("local_1", sizeBytes = 400L))
        repository.upsert(syncedMedia("local_2", sizeBytes = 600L))
        localStore.existing = setOf("content://local_1", "content://local_2")
        deleter.existing += setOf("content://local_1", "content://local_2")

        val viewModel = createViewModel()
        runCurrent()

        val scanned = viewModel.uiState.value
        assertFalse(scanned.isScanning)
        assertEquals(2, scanned.scan.items.size)
        assertEquals(1_000L, scanned.scan.reclaimableBytes)

        // Simulate MediaStore dropping the URIs once deleted.
        localStore.existing = emptySet()
        viewModel.freeUpSpace()
        runCurrent()

        val after = viewModel.uiState.value
        assertFalse(after.isDeleting)
        assertFalse(after.isScanning)
        assertTrue(after.hasCompleted)
        assertFalse(after.wasCancelled)
        assertEquals(2, after.completedItems)
        assertEquals(1_000L, after.freedBytes)
        assertTrue(after.scan.items.isEmpty())
        assertNull(after.errorMessage)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `denying the first chunk records zero freed bytes and preserves remaining candidates`() = testScope.runTest {
        repository.upsert(syncedMedia("local_1", sizeBytes = 500L))
        localStore.existing = setOf("content://local_1")
        deleter.existing += "content://local_1"
        deleter.approvedChunks = 0

        val viewModel = createViewModel()
        runCurrent()

        viewModel.freeUpSpace()
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state.hasCompleted)
        assertTrue(state.wasCancelled)
        assertEquals(0, state.completedItems)
        assertEquals(0L, state.freedBytes)
        assertEquals(1, state.scan.items.size)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `partial approval reports freed bytes for approved chunk and leaves remainder`() = testScope.runTest {
        repository.upsert(syncedMedia("local_1", sizeBytes = 300L))
        repository.upsert(syncedMedia("local_2", sizeBytes = 700L))
        localStore.existing = setOf("content://local_1", "content://local_2")
        deleter.existing += setOf("content://local_1", "content://local_2")
        deleter.chunkSize = 1
        deleter.approvedChunks = 1

        val viewModel = createViewModel()
        runCurrent()

        localStore.existing = setOf("content://local_2")
        viewModel.freeUpSpace()
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state.hasCompleted)
        assertTrue(state.wasCancelled)
        assertEquals(1, state.completedItems)
        assertEquals(300L, state.freedBytes)
        assertEquals(listOf("local_2"), state.scan.items.map { it.mediaId })

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `consent failure surfaces error message without marking completed`() = testScope.runTest {
        repository.upsert(syncedMedia("local_1", sizeBytes = 500L))
        localStore.existing = setOf("content://local_1")
        deleter.failure = IOException("failed")

        val viewModel = createViewModel()
        runCurrent()

        viewModel.freeUpSpace()
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.isDeleting)
        assertFalse(state.hasCompleted)
        assertNotNull(state.errorMessage)

        viewModel.viewModelScope.cancel()
    }

    private object NoopMediaMutationRepository : MediaMutationRepository {
        override suspend fun updateItem(
            cloudId: String,
            request: UpdateMediaItemRequestDto,
        ): Result<String> = Result.success(cloudId)

        override suspend fun reprocess(cloudId: String): Result<Unit> = Result.success(Unit)

        override suspend fun softDelete(cloudIds: List<String>): Result<Unit> = Result.success(Unit)

        override suspend fun restore(cloudIds: List<String>): Result<Unit> = Result.success(Unit)

        override suspend fun hardDelete(
            cloudIds: List<String>,
            onChunkConfirmed: suspend (List<String>) -> Unit,
        ): Result<Unit> = Result.success(Unit)
    }
}
