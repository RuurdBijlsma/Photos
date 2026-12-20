package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.image.MemoryCacheKeyRegistry
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.domain.model.MediaAccess
import dev.ruurd.photos.domain.model.MediaAccessState
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.testing.FakeDeviceMediaDeleter
import dev.ruurd.photos.testing.FakeFullResFileStore
import dev.ruurd.photos.testing.FakeLocalMediaStore
import dev.ruurd.photos.testing.FakeMediaDetailsRepository
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeShareFileStore
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FreeUpSpaceUseCaseTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestAppDispatchers(testDispatcher)
    private val repository = FakeMediaRepository()
    private val uploadQueue = FakeUploadQueueStore()
    private val localStore = FakeLocalMediaStore()
    private val coordinator = FakeMediaRefreshCoordinator()
    private val deleter = FakeDeviceMediaDeleter()
    private val mutations = FakeMediaMutationRepository()

    private var access = MediaAccessState(images = MediaAccess.FULL, videos = MediaAccess.FULL)

    private fun TestScope.useCase(): FreeUpSpaceUseCase {
        val deleteMediaUseCase = DeleteMediaUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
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
        return FreeUpSpaceUseCase(
            mediaRepository = repository,
            uploadQueueStore = uploadQueue,
            localMediaStore = localStore,
            mediaAccess = { access },
            mediaRefreshCoordinator = coordinator,
            deleteMediaUseCase = deleteMediaUseCase,
            dispatchers = dispatchers,
        )
    }

    private fun media(
        id: String,
        uri: String? = "content://$id",
        sizeBytes: Long = 100L,
        isVideo: Boolean = false,
        syncStatus: SyncStatus = SyncStatus.SYNCED,
        cloudId: String? = "cloud-$id",
    ) = MediaEntity(
        id = id,
        cloudId = cloudId,
        localContentUri = uri,
        bucketId = "camera",
        bucketName = "Camera",
        relativePath = "DCIM/Camera/",
        syncStatus = syncStatus,
        sizeBytes = sizeBytes,
        isVideo = isVideo,
    )

    @Test
    fun `full access uses the bulk queries and only keeps existing uris`() = runTest(testDispatcher) {
        repository.upsert(media("local_a", sizeBytes = 10))
        repository.upsert(media("local_b", sizeBytes = 20))
        repository.upsert(media("local_c", sizeBytes = 40))
        localStore.existing = setOf("content://local_a", "content://local_c")

        val scan = useCase().scan()

        assertEquals(listOf("local_a", "local_c"), scan.items.map { it.mediaId })
        assertEquals(50L, scan.reclaimableBytes)
        assertEquals(1, localStore.bulkQueries)
        assertEquals(0, localStore.perUriQueries)
    }

    @Test
    fun `partial access falls back to per uri existence checks`() = runTest(testDispatcher) {
        access = MediaAccessState(images = MediaAccess.PARTIAL, videos = MediaAccess.PARTIAL)
        repository.upsert(media("local_a"))
        repository.upsert(media("local_b"))
        localStore.perUriExisting = setOf("content://local_b")

        val scan = useCase().scan()

        assertEquals(listOf("local_b"), scan.items.map { it.mediaId })
        assertEquals(0, localStore.bulkQueries)
        assertEquals(1, localStore.perUriQueries)
    }

    @Test
    fun `none access skips mediastore queries and returns empty scan`() = runTest(testDispatcher) {
        access = MediaAccessState(images = MediaAccess.NONE, videos = MediaAccess.NONE)
        repository.upsert(media("local_a"))
        repository.upsert(media("local_v", isVideo = true))
        localStore.existing = setOf("content://local_a", "content://local_v")

        val scan = useCase().scan()

        assertTrue(scan.items.isEmpty())
        assertEquals(0L, scan.reclaimableBytes)
        assertEquals(0, localStore.bulkQueries)
        assertEquals(0, localStore.perUriQueries)
    }

    @Test
    fun `only backed up rows with a phone copy are candidates`() = runTest(testDispatcher) {
        repository.upsert(media("local_synced"))
        repository.upsert(media("local_only", syncStatus = SyncStatus.LOCAL_ONLY, cloudId = null))
        repository.upsert(media("cloud_only", uri = null, syncStatus = SyncStatus.CLOUD_ONLY))
        localStore.existing = setOf("content://local_synced", "content://local_only", "content://cloud_only")

        val scan = useCase().scan()

        assertEquals(listOf("local_synced"), scan.items.map { it.mediaId })
    }

    @Test
    fun `items mid transfer or being edited are not candidates`() = runTest(testDispatcher) {
        repository.upsert(media("local_uploading"))
        repository.upsert(media("local_queued"))
        repository.upsert(media("local_editing"))
        uploadQueue.put(UploadQueueEntity("local_uploading", "content://local_uploading", status = UploadStatus.UPLOADING))
        uploadQueue.put(UploadQueueEntity("local_queued", "content://local_queued", status = UploadStatus.QUEUED))
        coordinator.startMutation("local_editing")
        localStore.existing = setOf("content://local_uploading", "content://local_queued", "content://local_editing")

        val scan = useCase().scan()

        // A queued upload has no bytes server-side yet, so deleting it is safe.
        assertEquals(listOf("local_queued"), scan.items.map { it.mediaId })
    }

    @Test
    fun `an empty library scans to nothing without querying mediastore`() = runTest(testDispatcher) {
        val scan = useCase().scan()

        assertTrue(scan.items.isEmpty())
        assertEquals(0L, scan.reclaimableBytes)
        assertEquals(0, localStore.bulkQueries)
    }

    @Test
    fun `free up space deletes the phone copies and keeps the cloud items`() = runTest(testDispatcher) {
        repository.upsert(media("local_a"))
        deleter.existing += "content://local_a"

        val outcome = useCase().freeUpSpace(listOf("local_a")).getOrThrow()

        assertTrue(outcome.removedMediaIds.isEmpty())
        val updated = repository.getById("local_a")
        assertEquals(SyncStatus.CLOUD_ONLY, updated?.syncStatus)
        assertNull(updated?.localContentUri)
        assertTrue(mutations.softDeleted.isEmpty())
    }

    private class FakeMediaMutationRepository : MediaMutationRepository {
        val softDeleted = mutableListOf<List<String>>()

        override suspend fun updateItem(
            cloudId: String,
            request: UpdateMediaItemRequestDto,
        ): Result<String> = Result.success(cloudId)

        override suspend fun reprocess(cloudId: String): Result<Unit> = Result.success(Unit)

        override suspend fun softDelete(cloudIds: List<String>): Result<Unit> {
            softDeleted += cloudIds
            return Result.success(Unit)
        }

        override suspend fun restore(cloudIds: List<String>): Result<Unit> = Result.success(Unit)

        override suspend fun hardDelete(
            cloudIds: List<String>,
            onChunkConfirmed: suspend (List<String>) -> Unit,
        ): Result<Unit> = Result.success(Unit)
    }
}
