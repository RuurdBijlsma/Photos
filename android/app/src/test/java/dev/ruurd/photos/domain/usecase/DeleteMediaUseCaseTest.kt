package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.PendingAlbumAdditionEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.image.MemoryCacheKeyRegistry
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.testing.FakeAlbumRepository
import dev.ruurd.photos.testing.FakeDeviceMediaDeleter
import dev.ruurd.photos.testing.FakeFullResFileStore
import dev.ruurd.photos.testing.FakeMediaDetailsRepository
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakePendingAlbumStore
import dev.ruurd.photos.testing.FakeShareFileStore
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class DeleteMediaUseCaseTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestAppDispatchers(testDispatcher)
    private val repository = FakeMediaRepository()
    private val uploadQueue = FakeUploadQueueStore()
    private val pendingAlbumStore = FakePendingAlbumStore(mediaLookup = { repository.items[it] })
    private val albumRepository = FakeAlbumRepository()
    private val deleter = FakeDeviceMediaDeleter()
    private val mutations = FakeMediaMutationRepository()
    private val details = FakeMediaDetailsRepository()
    private val fullRes = FakeFullResFileStore()
    private val shareCache = FakeShareFileStore()
    private val cacheKeys = MemoryCacheKeyRegistry()
    private val coordinator = FakeMediaRefreshCoordinator()

    private var online = true

    private fun TestScope.useCase() = DeleteMediaUseCase(
        mediaRepository = repository,
        mediaMutationRepository = mutations,
        uploadQueueStore = uploadQueue,
        deviceMediaDeleter = deleter,
        mediaDetailsRepository = details,
        fullResFileCache = fullRes,
        shareCache = shareCache,
        memoryCacheKeyRegistry = cacheKeys,
        mediaRefreshCoordinator = coordinator,
        dispatchers = dispatchers,
        isOnline = { online },
        appScope = this,
        pendingAlbumStore = pendingAlbumStore,
        albumRepository = albumRepository,
    )

    private fun media(
        id: String,
        syncStatus: SyncStatus,
        cloudId: String? = null,
        uri: String? = null,
    ) = MediaEntity(
        id = id,
        cloudId = cloudId,
        localContentUri = uri,
        bucketId = "camera",
        bucketName = "Camera",
        relativePath = "DCIM/Camera/",
        syncStatus = syncStatus,
        sizeBytes = 100L,
    )

    private fun queueRow(mediaId: String, status: UploadStatus) = UploadQueueEntity(
        mediaId = mediaId,
        localContentUri = "content://$mediaId",
        status = status,
    )

    @Test
    fun `device only deletes local only row, clears its queue entry, and prunes orphaned pending album rows`() = runTest(testDispatcher) {
        repository.upsert(media("local_1", SyncStatus.LOCAL_ONLY, uri = "content://local_1"))
        uploadQueue.put(queueRow("local_1", UploadStatus.QUEUED))
        pendingAlbumStore.insertAllIgnore(listOf(PendingAlbumAdditionEntity("local_1", "alb1", 10L)))
        deleter.existing += "content://local_1"
        coordinator.markLocalOverwriteStale("local_1")

        val outcome = useCase().delete(listOf("local_1"), DeleteMode.DEVICE_ONLY).getOrThrow()

        assertEquals(listOf("local_1"), outcome.removedMediaIds)
        assertNull(repository.getById("local_1"))
        assertNull(uploadQueue.getByMediaId("local_1"))
        assertTrue(pendingAlbumStore.getByAlbumId("alb1").isEmpty())
        assertEquals(1, pendingAlbumStore.pruneCalls)
        assertTrue(coordinator.staleLocalOverwriteIds.value.isEmpty())
        assertTrue(coordinator.mutatingMediaIds.value.isEmpty())
        assertTrue(coordinator.localCopiesRemovedBatches.isEmpty())
        assertEquals(listOf(listOf("content://local_1")), deleter.requests)
    }

    @Test
    fun `device only keeps a backed up item as cloud only`() = runTest(testDispatcher) {
        repository.upsert(media("cloud_abc", SyncStatus.SYNCED, cloudId = "abc", uri = "content://abc"))
        deleter.existing += "content://abc"

        val outcome = useCase().delete(listOf("cloud_abc"), DeleteMode.DEVICE_ONLY).getOrThrow()

        val updated = repository.getById("cloud_abc")
        assertNotNull(updated)
        assertEquals(SyncStatus.CLOUD_ONLY, updated?.syncStatus)
        assertEquals("abc", updated?.cloudId)
        assertNull(updated?.localContentUri)
        assertNull(updated?.bucketId)
        assertTrue(outcome.removedMediaIds.isEmpty())
        assertTrue(details.evictedCloudIds.isEmpty())
        assertTrue(fullRes.evictedCloudIds.isEmpty())
        assertTrue(mutations.softDeleted.isEmpty())
        assertEquals(listOf(setOf("abc")), coordinator.localCopiesRemovedBatches)
    }

    @Test
    fun `device only ignores cloud only rows without asking for consent`() = runTest(testDispatcher) {
        repository.upsert(media("cloud_abc", SyncStatus.CLOUD_ONLY, cloudId = "abc"))

        val outcome = useCase().delete(listOf("cloud_abc"), DeleteMode.DEVICE_ONLY).getOrThrow()

        assertTrue(deleter.requests.isEmpty())
        assertTrue(outcome.removedMediaIds.isEmpty())
        assertNotNull(repository.getById("cloud_abc"))
    }

    @Test
    fun `device only deletes one duplicate local sibling, reassigns pending album rows, and keeps the other`() = runTest(testDispatcher) {
        repository.upsert(media("cloud_abc", SyncStatus.SYNCED, cloudId = "abc", uri = "content://a"))
        repository.upsert(media("local_b", SyncStatus.SYNCED, cloudId = "abc", uri = "content://b"))
        pendingAlbumStore.insertAllIgnore(listOf(PendingAlbumAdditionEntity("cloud_abc", "alb1", 10L)))
        deleter.existing += "content://a"

        val outcome = useCase().delete(listOf("cloud_abc"), DeleteMode.DEVICE_ONLY).getOrThrow()

        assertEquals(listOf("cloud_abc"), outcome.removedMediaIds)
        assertNull(repository.getById("cloud_abc"))
        assertEquals(SyncStatus.SYNCED, repository.getById("local_b")?.syncStatus)
        assertEquals(listOf("local_b"), pendingAlbumStore.getByAlbumId("alb1").map { it.mediaId })
        assertEquals(listOf(setOf("abc")), coordinator.localCopiesRemovedBatches)
    }

    @Test
    fun `device only leaves exactly one cloud only row when all siblings are selected`() = runTest(testDispatcher) {
        repository.upsert(media("cloud_abc", SyncStatus.SYNCED, cloudId = "abc", uri = "content://a"))
        repository.upsert(media("local_b", SyncStatus.SYNCED, cloudId = "abc", uri = "content://b"))
        deleter.existing += setOf("content://a", "content://b")
        deleter.chunkSize = 1

        useCase().delete(listOf("cloud_abc", "local_b"), DeleteMode.DEVICE_ONLY).getOrThrow()

        val remaining = repository.items.values.filter { it.cloudId == "abc" }
        assertEquals(1, remaining.size)
        assertEquals(SyncStatus.CLOUD_ONLY, remaining.single().syncStatus)
        assertNull(remaining.single().localContentUri)
    }

    @Test
    fun `device only across chunks keeps surviving sibling synced when second chunk is denied`() = runTest(testDispatcher) {
        repository.upsert(media("cloud_abc", SyncStatus.SYNCED, cloudId = "abc", uri = "content://a"))
        repository.upsert(media("local_b", SyncStatus.SYNCED, cloudId = "abc", uri = "content://b"))
        deleter.existing += setOf("content://a", "content://b")
        deleter.chunkSize = 1
        deleter.approvedChunks = 1

        val outcome = useCase().delete(listOf("cloud_abc", "local_b"), DeleteMode.DEVICE_ONLY).getOrThrow()

        assertTrue(outcome.cancelled)
        assertEquals(listOf("cloud_abc"), outcome.removedMediaIds)
        assertNull(repository.getById("cloud_abc"))
        val remaining = repository.items.values.filter { it.cloudId == "abc" }
        assertEquals(1, remaining.size)
        assertEquals("local_b", remaining.single().id)
        assertEquals(SyncStatus.SYNCED, remaining.single().syncStatus)
        assertEquals("content://b", remaining.single().localContentUri)
    }

    @Test
    fun `device only reuses an existing cloud only row instead of adding another`() = runTest(testDispatcher) {
        repository.upsert(media("cloud_abc", SyncStatus.CLOUD_ONLY, cloudId = "abc"))
        repository.upsert(media("local_b", SyncStatus.SYNCED, cloudId = "abc", uri = "content://b"))
        deleter.existing += "content://b"

        val outcome = useCase().delete(listOf("local_b"), DeleteMode.DEVICE_ONLY).getOrThrow()

        assertEquals(listOf("local_b"), outcome.removedMediaIds)
        assertEquals(1, repository.items.values.count { it.cloudId == "abc" })
        assertEquals(SyncStatus.CLOUD_ONLY, repository.getById("cloud_abc")?.syncStatus)
    }

    @Test
    fun `server only bins cloud ids, syncs albums, and reverts local copies`() = runTest(testDispatcher) {
        repository.upsert(media("cloud_abc", SyncStatus.CLOUD_ONLY, cloudId = "abc"))
        repository.upsert(media("local_def", SyncStatus.SYNCED, cloudId = "def", uri = "content://def"))
        repository.upsert(media("local_ghi", SyncStatus.LOCAL_ONLY, uri = "content://ghi"))
        uploadQueue.put(queueRow("local_ghi", UploadStatus.QUEUED))

        val outcome = useCase()
            .delete(listOf("cloud_abc", "local_def", "local_ghi"), DeleteMode.SERVER_ONLY)
            .getOrThrow()

        assertEquals(listOf(listOf("abc", "def")), mutations.softDeleted)
        assertEquals(listOf(listOf("abc", "def")), albumRepository.deletedCloudIdBatches)
        assertNull(repository.getById("cloud_abc"))
        val reverted = repository.getById("local_def")
        assertEquals(SyncStatus.LOCAL_ONLY, reverted?.syncStatus)
        assertNull(reverted?.cloudId)
        assertTrue(reverted?.autoBackupSuppressed == true)
        assertEquals("content://def", reverted?.localContentUri)
        assertNotNull(repository.getById("local_ghi"))
        assertNotNull(uploadQueue.getByMediaId("local_ghi"))
        assertEquals(listOf("cloud_abc"), outcome.removedMediaIds)
        assertEquals(mapOf("local_def" to "def"), outcome.revertedLinks)
        assertEquals(listOf("abc", "def"), details.evictedCloudIds)
        assertEquals(listOf("abc", "def"), fullRes.evictedCloudIds)
        assertEquals(listOf("abc", "def"), coordinator.cloudChanges.single().second.toList())
    }

    @Test
    fun `server only skips the request when nothing has a cloud id`() = runTest(testDispatcher) {
        repository.upsert(media("local_ghi", SyncStatus.LOCAL_ONLY, uri = "content://ghi"))

        val outcome = useCase().delete(listOf("local_ghi"), DeleteMode.SERVER_ONLY).getOrThrow()

        assertTrue(mutations.softDeleted.isEmpty())
        assertTrue(albumRepository.deletedCloudIdBatches.isEmpty())
        assertNotNull(repository.getById("local_ghi"))
        assertTrue(outcome.deletedCloudIds.isEmpty())
    }

    @Test
    fun `everywhere refuses to start while offline`() = runTest(testDispatcher) {
        online = false
        repository.upsert(media("local_def", SyncStatus.SYNCED, cloudId = "def", uri = "content://def"))

        val result = useCase().delete(listOf("local_def"), DeleteMode.EVERYWHERE)

        assertTrue(result.exceptionOrNull() is DeleteOfflineException)
        assertTrue(deleter.requests.isEmpty())
        assertTrue(mutations.softDeleted.isEmpty())
        assertEquals("content://def", repository.getById("local_def")?.localContentUri)
    }

    @Test
    fun `everywhere keeps the committed device deletion when the server call then fails`() = runTest(testDispatcher) {
        repository.upsert(media("local_def", SyncStatus.SYNCED, cloudId = "def", uri = "content://def"))
        deleter.existing += "content://def"
        mutations.softDeleteFailure = IOException("offline")

        val result = useCase().delete(listOf("local_def"), DeleteMode.EVERYWHERE)

        assertTrue(result.isFailure)
        val updated = repository.getById("local_def")
        assertEquals(SyncStatus.CLOUD_ONLY, updated?.syncStatus)
        assertNull(updated?.localContentUri)
    }

    @Test
    fun `everywhere deletes from the server, device, and albums`() = runTest(testDispatcher) {
        repository.upsert(media("local_def", SyncStatus.SYNCED, cloudId = "def", uri = "content://def"))
        deleter.existing += "content://def"

        val outcome = useCase().delete(listOf("local_def"), DeleteMode.EVERYWHERE).getOrThrow()

        assertEquals(listOf(listOf("def")), mutations.softDeleted)
        assertEquals(listOf(listOf("def")), albumRepository.deletedCloudIdBatches)
        assertNull(repository.getById("local_def"))
        assertEquals(listOf("def"), outcome.deletedCloudIds)
        assertEquals(listOf("local_def"), outcome.removedMediaIds)
    }

    @Test
    fun `everywhere stops at the server step when a chunk is denied`() = runTest(testDispatcher) {
        repository.upsert(media("local_a", SyncStatus.SYNCED, cloudId = "a", uri = "content://a"))
        repository.upsert(media("local_b", SyncStatus.SYNCED, cloudId = "b", uri = "content://b"))
        deleter.existing += setOf("content://a", "content://b")
        deleter.chunkSize = 1
        deleter.approvedChunks = 1

        val outcome = useCase().delete(listOf("local_a", "local_b"), DeleteMode.EVERYWHERE).getOrThrow()

        assertTrue(outcome.cancelled)
        assertTrue(mutations.softDeleted.isEmpty())
        assertEquals(SyncStatus.CLOUD_ONLY, repository.getById("local_a")?.syncStatus)
        assertNull(repository.getById("local_a")?.localContentUri)
        assertEquals("content://b", repository.getById("local_b")?.localContentUri)
    }

    @Test
    fun `everywhere reverts an unselected local sibling to local only`() = runTest(testDispatcher) {
        repository.upsert(media("cloud_abc", SyncStatus.SYNCED, cloudId = "abc", uri = "content://a"))
        repository.upsert(media("local_b", SyncStatus.SYNCED, cloudId = "abc", uri = "content://b"))
        deleter.existing += "content://a"

        val outcome = useCase().delete(listOf("cloud_abc"), DeleteMode.EVERYWHERE).getOrThrow()

        assertEquals(listOf(listOf("abc")), mutations.softDeleted)
        assertNull(repository.getById("cloud_abc"))
        val sibling = repository.getById("local_b")
        assertEquals(SyncStatus.LOCAL_ONLY, sibling?.syncStatus)
        assertNull(sibling?.cloudId)
        assertTrue(sibling?.autoBackupSuppressed == true)
        assertEquals("content://b", sibling?.localContentUri)
        assertEquals(mapOf("local_b" to "abc"), outcome.revertedLinks)
    }

    @Test
    fun `a denied prompt keeps the rows, queue entries, and stale flags that were not confirmed`() = runTest(testDispatcher) {
        repository.upsert(media("local_1", SyncStatus.LOCAL_ONLY, uri = "content://1"))
        repository.upsert(media("local_2", SyncStatus.LOCAL_ONLY, uri = "content://2"))
        uploadQueue.put(queueRow("local_1", UploadStatus.QUEUED))
        uploadQueue.put(queueRow("local_2", UploadStatus.QUEUED))
        coordinator.markLocalOverwriteStale("local_1")
        coordinator.markLocalOverwriteStale("local_2")
        deleter.existing += setOf("content://1", "content://2")
        deleter.chunkSize = 1
        deleter.approvedChunks = 1

        val outcome = useCase().delete(listOf("local_1", "local_2"), DeleteMode.DEVICE_ONLY).getOrThrow()

        assertTrue(outcome.cancelled)
        assertEquals(listOf("local_1"), outcome.removedMediaIds)
        assertNull(repository.getById("local_1"))
        assertNull(uploadQueue.getByMediaId("local_1"))
        assertNotNull(repository.getById("local_2"))
        assertNotNull(uploadQueue.getByMediaId("local_2"))
        assertEquals(setOf("local_2"), coordinator.staleLocalOverwriteIds.value)
    }

    @Test
    fun `items mid transfer are skipped and their temporary mutation lock is released`() = runTest(testDispatcher) {
        repository.upsert(media("local_1", SyncStatus.LOCAL_ONLY, uri = "content://1"))
        uploadQueue.put(queueRow("local_1", UploadStatus.UPLOADED_PENDING_SYNC))

        val outcome = useCase().delete(listOf("local_1"), DeleteMode.DEVICE_ONLY).getOrThrow()

        assertEquals(listOf("local_1"), outcome.skippedMediaIds)
        assertTrue(deleter.requests.isEmpty())
        assertNotNull(repository.getById("local_1"))
        assertNotNull(uploadQueue.getByMediaId("local_1"))
        assertTrue(coordinator.mutatingMediaIds.value.isEmpty())
    }

    @Test
    fun `an item being edited is skipped`() = runTest(testDispatcher) {
        repository.upsert(media("local_1", SyncStatus.LOCAL_ONLY, uri = "content://1"))
        coordinator.startMutation("local_1")

        val outcome = useCase().delete(listOf("local_1"), DeleteMode.DEVICE_ONLY).getOrThrow()

        assertEquals(listOf("local_1"), outcome.skippedMediaIds)
        assertTrue(deleter.requests.isEmpty())
    }

    @Test
    fun `an empty selection does nothing`() = runTest(testDispatcher) {
        val outcome = useCase().delete(emptyList(), DeleteMode.EVERYWHERE).getOrThrow()

        assertTrue(outcome.deletedCloudIds.isEmpty())
        assertTrue(outcome.removedMediaIds.isEmpty())
        assertFalse(outcome.cancelled)
        assertTrue(mutations.softDeleted.isEmpty())
    }

    @Test
    fun `undo restores server items, reconnects reverted links, drops duplicate cloud rows, and refreshes albums`() = runTest(testDispatcher) {
        repository.upsert(media("cloud_abc", SyncStatus.CLOUD_ONLY, cloudId = "abc"))
        repository.upsert(media("local_def", SyncStatus.SYNCED, cloudId = "def", uri = "content://def"))

        val useCase = useCase()
        val outcome = useCase.delete(listOf("cloud_abc", "local_def"), DeleteMode.SERVER_ONLY).getOrThrow()

        // Simulate a sync inserting a stray CLOUD_ONLY row for def before undo re-links local_def.
        repository.upsert(media("cloud_def", SyncStatus.CLOUD_ONLY, cloudId = "def"))

        useCase.undo(outcome).getOrThrow()

        assertEquals(listOf(listOf("abc", "def")), mutations.restored)
        assertNull(repository.getById("cloud_def"))
        val relinked = repository.getById("local_def")
        assertNotNull(relinked)
        assertEquals(SyncStatus.SYNCED, relinked?.syncStatus)
        assertEquals("def", relinked?.cloudId)
        assertFalse(relinked?.autoBackupSuppressed ?: true)
        assertEquals(1, coordinator.syncNowAndAwaitCalls)
        assertEquals(1, albumRepository.refreshCachedCalls)
        assertTrue(coordinator.cloudChanges.any { (upserted, _) -> upserted.toList() == listOf("abc", "def") })
    }

    @Test
    fun `undo refuses when offline and leaves Room untouched`() = runTest(testDispatcher) {
        repository.upsert(media("local_def", SyncStatus.SYNCED, cloudId = "def", uri = "content://def"))
        val useCase = useCase()
        val outcome = useCase.delete(listOf("local_def"), DeleteMode.SERVER_ONLY).getOrThrow()

        online = false
        val result = useCase.undo(outcome)

        assertTrue(result.exceptionOrNull() is DeleteOfflineException)
        assertTrue(mutations.restored.isEmpty())
        val row = repository.getById("local_def")
        assertEquals(SyncStatus.LOCAL_ONLY, row?.syncStatus)
        assertTrue(row?.autoBackupSuppressed == true)
        assertEquals(0, albumRepository.refreshCachedCalls)
    }

    @Test
    fun `undo leaves Room untouched when server restore fails`() = runTest(testDispatcher) {
        repository.upsert(media("local_def", SyncStatus.SYNCED, cloudId = "def", uri = "content://def"))
        val useCase = useCase()
        val outcome = useCase.delete(listOf("local_def"), DeleteMode.SERVER_ONLY).getOrThrow()

        mutations.restoreFailure = IOException("server error")
        val result = useCase.undo(outcome)

        assertTrue(result.isFailure)
        val row = repository.getById("local_def")
        assertEquals(SyncStatus.LOCAL_ONLY, row?.syncStatus)
        assertTrue(row?.autoBackupSuppressed == true)
        assertEquals(0, coordinator.syncNowAndAwaitCalls)
        assertEquals(0, albumRepository.refreshCachedCalls)
    }

    private class FakeMediaMutationRepository : MediaMutationRepository {
        val softDeleted = mutableListOf<List<String>>()
        val restored = mutableListOf<List<String>>()
        var softDeleteFailure: Exception? = null
        var restoreFailure: Exception? = null

        override suspend fun updateItem(
            cloudId: String,
            request: UpdateMediaItemRequestDto,
        ): Result<String> = Result.success(cloudId)

        override suspend fun reprocess(cloudId: String): Result<Unit> = Result.success(Unit)

        override suspend fun softDelete(cloudIds: List<String>): Result<Unit> {
            softDeleted += cloudIds
            return softDeleteFailure?.let { Result.failure(it) } ?: Result.success(Unit)
        }

        override suspend fun restore(cloudIds: List<String>): Result<Unit> {
            restored += cloudIds
            return restoreFailure?.let { Result.failure(it) } ?: Result.success(Unit)
        }

        override suspend fun hardDelete(
            cloudIds: List<String>,
            onChunkConfirmed: suspend (List<String>) -> Unit,
        ): Result<Unit> = Result.success(Unit)
    }
}
