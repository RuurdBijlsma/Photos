package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.network.dto.CheckHashesRequestDto
import dev.ruurd.photos.core.network.dto.CheckHashesResponseDto
import dev.ruurd.photos.core.network.dto.SystemStatsDto
import dev.ruurd.photos.core.network.dto.TrashBatchRequestDto
import dev.ruurd.photos.core.network.proto.OrderedMediaResponse
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.PassTwoReconciler
import dev.ruurd.photos.testing.FakeAlbumRepository
import dev.ruurd.photos.testing.FakeFullResFileStore
import dev.ruurd.photos.testing.FakeMediaDetailsRepository
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeShareFileStore
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.StubPhotosApiService
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class BinRepositoryImplTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private fun errorResponse(code: Int, body: String): Response<Unit> = Response.error(code, body.toResponseBody("application/json".toMediaType()))

    private fun createRepository(
        api: StubPhotosApiService,
        mediaRepository: MediaRepository = FakeMediaRepository(),
        coordinator: MediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
        mediaDetailsRepository: FakeMediaDetailsRepository = FakeMediaDetailsRepository(),
        fullResFileCache: FakeFullResFileStore = FakeFullResFileStore(),
        shareCache: FakeShareFileStore = FakeShareFileStore(),
        uploadQueueStore: UploadQueueStore = FakeUploadQueueStore(),
        albumRepository: AlbumRepository? = FakeAlbumRepository(),
        appScope: CoroutineScope? = null,
    ): BinRepositoryImpl = BinRepositoryImpl(
        apiService = api,
        mediaMutationRepository = MediaMutationRepositoryImpl(api),
        mediaRepository = mediaRepository,
        mediaRefreshCoordinator = coordinator,
        mediaDetailsRepository = mediaDetailsRepository,
        fullResFileCache = fullResFileCache,
        shareCache = shareCache,
        uploadQueueStore = uploadQueueStore,
        passTwoReconciler = PassTwoReconciler(mediaRepository, coordinator),
        albumRepository = albumRepository,
        dispatchers = dispatchers,
        appScope = appScope,
    )

    private fun localRow(
        id: String,
        uri: String,
        hash: String,
    ): MediaEntity = MediaEntity(
        id = id,
        localContentUri = uri,
        bucketId = "camera",
        bucketName = "Camera",
        relativePath = "DCIM/Camera/$id.jpg",
        autoBackupSuppressed = true,
        sizeBytes = 100L,
        ratio = 1.5f,
        sortTimestamp = 1_700_000_000_000L,
        yearMonth = 202311,
        syncStatus = SyncStatus.LOCAL_ONLY,
        blake3Hash = hash,
    )

    @Test
    fun `getTrashItems returns server items and surfaces HTTP failures`() = runTest(testDispatcher) {
        var nextResponse = Response.success(
            OrderedMediaResponse.newBuilder()
                .addItems(SimpleTimelineItem.newBuilder().setId("c1").build())
                .build(),
        )
        val api = object : StubPhotosApiService() {
            override suspend fun getTrash(): Response<OrderedMediaResponse> = nextResponse
        }
        val repository = createRepository(api)

        val items = repository.getTrashItems().getOrThrow()
        assertEquals(listOf("c1"), items.map { it.id })

        nextResponse = Response.error(500, "".toResponseBody())
        val failure = repository.getTrashItems().exceptionOrNull() as MutationException
        assertEquals(500, failure.httpCode)
    }

    @Test
    fun `refreshSystemStats updates allowFileDeletion and clearSessionState resets it`() = runTest(testDispatcher) {
        var nextResponse = Response.success(SystemStatsDto(allowFileDeletion = true))
        val api = object : StubPhotosApiService() {
            override suspend fun getSystemStats(): Response<SystemStatsDto> = nextResponse
        }
        val repository = createRepository(api)
        assertFalse(repository.allowFileDeletion.value)

        repository.refreshSystemStats().getOrThrow()
        assertTrue(repository.allowFileDeletion.value)

        nextResponse = Response.error(500, "".toResponseBody())
        assertTrue(repository.refreshSystemStats().isFailure)
        assertTrue(repository.allowFileDeletion.value)

        nextResponse = Response.success(SystemStatsDto(allowFileDeletion = false))
        repository.refreshSystemStats().getOrThrow()
        assertFalse(repository.allowFileDeletion.value)

        nextResponse = Response.success(SystemStatsDto(allowFileDeletion = true))
        repository.refreshSystemStats().getOrThrow()
        repository.clearSessionState()
        assertFalse(repository.allowFileDeletion.value)
    }

    @Test
    fun `hardDelete evicts only confirmed chunks and resets allowFileDeletion on 403`() = runTest(testDispatcher) {
        val hardDeleteRequests = mutableListOf<List<String>>()
        val api = object : StubPhotosApiService() {
            override suspend fun getSystemStats(): Response<SystemStatsDto> = Response.success(SystemStatsDto(allowFileDeletion = true))

            override suspend fun hardDeleteMedia(request: TrashBatchRequestDto): Response<Unit> {
                hardDeleteRequests += request.ids
                return if (hardDeleteRequests.size == 1) {
                    Response.success(Unit)
                } else {
                    errorResponse(403, """{"error":"File deletion not permitted."}""")
                }
            }
        }
        val backing = FakeMediaRepository().apply {
            upsert(
                MediaEntity(
                    id = "local_keep",
                    localContentUri = "content://keep",
                    syncStatus = SyncStatus.LOCAL_ONLY,
                    autoBackupSuppressed = true,
                ),
            )
            upsert(MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY))
        }
        val details = FakeMediaDetailsRepository()
        val fullRes = FakeFullResFileStore()
        val share = FakeShareFileStore()
        val repository = createRepository(
            api = api,
            mediaRepository = backing,
            mediaDetailsRepository = details,
            fullResFileCache = fullRes,
            shareCache = share,
        )
        repository.refreshSystemStats().getOrThrow()
        assertTrue(repository.allowFileDeletion.value)
        val emitted = mutableListOf<Set<String>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.removedBinCloudIds.collect { emitted += it }
        }
        val ids = (1..1001).map { "c$it" }

        val result = repository.hardDelete(ids)
        advanceUntilIdle()

        val failure = result.exceptionOrNull() as MutationException
        assertEquals(403, failure.httpCode)
        assertFalse(repository.allowFileDeletion.value)
        assertEquals(listOf(500, 500), hardDeleteRequests.map { it.size })
        assertEquals(ids.take(500), details.evictedCloudIds)
        assertEquals(ids.take(500), fullRes.evictedCloudIds)
        assertEquals(ids.take(500), share.evictedIds)
        assertEquals(listOf(ids.take(500).toSet()), emitted)
        assertNotNull(backing.getById("local_keep"))
        assertTrue(
            backing.items.values.any {
                it.id == "local_keep" && it.syncStatus == SyncStatus.LOCAL_ONLY && it.autoBackupSuppressed
            },
        )
        assertNotNull(backing.getById("cloud_c1"))
    }

    @Test
    fun `restore re-links confirmed cloud ids before pruning and syncing`() = runTest(testDispatcher) {
        val events = mutableListOf<String>()
        val backing = FakeMediaRepository().apply {
            upsert(localRow("local_1", "content://1", "hash-1"))
            upsert(localRow("local_active", "content://2", "hash-active"))
            upsert(localRow("local_queued", "content://3", "hash-queued").copy(autoBackupSuppressed = false))
        }
        val baseCoordinator = FakeMediaRefreshCoordinator().apply { startMutation("local_active") }
        val coordinator = object : MediaRefreshCoordinator by baseCoordinator {
            override fun invalidateCloudItems(cloudIds: Collection<String>) {
                events += "invalidate"
                baseCoordinator.invalidateCloudItems(cloudIds)
            }

            override suspend fun syncNowAndAwait() {
                events += "syncAndAwait"
                baseCoordinator.syncNowAndAwait()
            }

            override fun syncNow() {
                events += "syncNow"
                baseCoordinator.syncNow()
            }
        }
        val uploadQueue = FakeUploadQueueStore()
        val uploadQueueStore = object : UploadQueueStore by uploadQueue {
            override suspend fun pruneOrphaned() {
                events += "prune"
                uploadQueue.pruneOrphaned()
            }
        }
        val albumRepository = object : FakeAlbumRepository() {
            override suspend fun refreshCachedAlbums() {
                events += "album"
                super.refreshCachedAlbums()
            }
        }
        val checkHashesRequests = mutableListOf<List<String>>()
        val api = object : StubPhotosApiService() {
            override suspend fun restoreMedia(request: TrashBatchRequestDto): Response<Unit> {
                events += "restore:${request.ids.size}"
                return Response.success(Unit)
            }

            override suspend fun checkHashes(request: CheckHashesRequestDto): Response<CheckHashesResponseDto> {
                checkHashesRequests += request.hashes
                events += "checkHashes"
                return Response.success(
                    CheckHashesResponseDto(
                        hashes = mapOf(
                            "hash-1" to listOf("other", "c1"),
                            "hash-active" to listOf("c1"),
                        ),
                    ),
                )
            }
        }
        val repository = createRepository(
            api = api,
            mediaRepository = backing,
            coordinator = coordinator,
            uploadQueueStore = uploadQueueStore,
            albumRepository = albumRepository,
        )
        val emitted = mutableListOf<Set<String>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.removedBinCloudIds.collect { emitted += it }
        }
        val ids = (1..1001).map { "c$it" }

        val result = repository.restore(ids)
        advanceUntilIdle()

        assertTrue(result.isSuccess)
        assertEquals(listOf(listOf("hash-1")), checkHashesRequests)
        val relinked = backing.getById("local_1")!!
        assertEquals(SyncStatus.SYNCED, relinked.syncStatus)
        assertEquals("c1", relinked.cloudId)
        assertFalse(relinked.autoBackupSuppressed)
        val active = backing.getById("local_active")!!
        assertEquals(SyncStatus.LOCAL_ONLY, active.syncStatus)
        assertNull(active.cloudId)
        val queued = backing.getById("local_queued")!!
        assertEquals(SyncStatus.LOCAL_ONLY, queued.syncStatus)
        assertNull(queued.cloudId)
        assertEquals(
            listOf(
                "restore:500",
                "restore:500",
                "restore:1",
                "invalidate",
                "checkHashes",
                "prune",
                "syncAndAwait",
                "album",
            ),
            events,
        )
        assertEquals(1, baseCoordinator.syncNowAndAwaitCalls)
        assertEquals(1, albumRepository.refreshCachedCalls)
        assertEquals(ids.chunked(500).map { it.toSet() }, emitted)
        assertTrue(
            baseCoordinator.cloudChanges.any { (upserted, deleted) ->
                upserted.toList() == ids && deleted.isEmpty()
            },
        )
    }

    @Test
    fun `restore isolates post-commit failures and falls back to syncNow`() = runTest(testDispatcher) {
        val backing = FakeMediaRepository().apply {
            upsert(localRow("local_1", "content://1", "hash-1"))
        }
        val baseCoordinator = FakeMediaRefreshCoordinator()
        var syncAndAwaitAttempts = 0
        var fallbackSyncNowCalls = 0
        val coordinator = object : MediaRefreshCoordinator by baseCoordinator {
            override fun invalidateCloudItems(cloudIds: Collection<String>): Unit = throw IllegalStateException("invalidate")

            override suspend fun syncNowAndAwait() {
                syncAndAwaitAttempts++
                throw IllegalStateException("sync await")
            }

            override fun syncNow() {
                fallbackSyncNowCalls++
                throw IllegalStateException("sync")
            }
        }
        var pruneCalls = 0
        val uploadQueueStore = object : UploadQueueStore by FakeUploadQueueStore() {
            override suspend fun pruneOrphaned() {
                pruneCalls++
                throw IllegalStateException("prune")
            }
        }
        var albumRefreshCalls = 0
        val albumRepository = object : AlbumRepository by FakeAlbumRepository() {
            override suspend fun refreshCachedAlbums() {
                albumRefreshCalls++
                throw IllegalStateException("album")
            }
        }
        var checkHashesCalls = 0
        val api = object : StubPhotosApiService() {
            override suspend fun restoreMedia(request: TrashBatchRequestDto): Response<Unit> = Response.success(Unit)

            override suspend fun checkHashes(request: CheckHashesRequestDto): Response<CheckHashesResponseDto> {
                checkHashesCalls++
                throw IOException("offline")
            }
        }
        val repository = createRepository(
            api = api,
            mediaRepository = backing,
            coordinator = coordinator,
            uploadQueueStore = uploadQueueStore,
            albumRepository = albumRepository,
        )
        val emitted = mutableListOf<Set<String>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.removedBinCloudIds.collect { emitted += it }
        }

        val result = repository.restore(listOf("c1"))
        advanceUntilIdle()

        assertTrue(result.isSuccess)
        assertEquals(listOf(setOf("c1")), emitted)
        assertEquals(1, checkHashesCalls)
        assertEquals(1, pruneCalls)
        assertEquals(1, syncAndAwaitAttempts)
        assertEquals(1, fallbackSyncNowCalls)
        assertEquals(1, albumRefreshCalls)
        assertEquals(SyncStatus.LOCAL_ONLY, backing.getById("local_1")?.syncStatus)
    }

    @Test
    fun `restore reconciles confirmed chunks before returning a later chunk failure`() = runTest(testDispatcher) {
        val restoreRequests = mutableListOf<List<String>>()
        val api = object : StubPhotosApiService() {
            override suspend fun restoreMedia(request: TrashBatchRequestDto): Response<Unit> {
                restoreRequests += request.ids
                return if (restoreRequests.size == 1) {
                    Response.success(Unit)
                } else {
                    errorResponse(500, "")
                }
            }
        }
        val coordinator = FakeMediaRefreshCoordinator()
        val albumRepository = FakeAlbumRepository()
        val repository = createRepository(
            api = api,
            coordinator = coordinator,
            albumRepository = albumRepository,
        )
        val emitted = mutableListOf<Set<String>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.removedBinCloudIds.collect { emitted += it }
        }
        val ids = (1..1001).map { "c$it" }

        val result = repository.restore(ids)
        advanceUntilIdle()

        val failure = result.exceptionOrNull() as MutationException
        assertEquals(500, failure.httpCode)
        assertEquals(listOf(500, 500), restoreRequests.map { it.size })
        assertEquals(listOf(ids.take(500).toSet()), emitted)
        assertEquals(1, coordinator.syncNowAndAwaitCalls)
        assertEquals(1, albumRepository.refreshCachedCalls)
        assertTrue(
            coordinator.cloudChanges.any { (upserted, _) ->
                upserted.toList() == ids.take(500)
            },
        )
    }

    @Test
    fun `restore finishes reconciling confirmed chunks when the caller is cancelled`() = runTest(testDispatcher) {
        val backing = FakeMediaRepository().apply {
            upsert(localRow("local_1", "content://1", "hash-1"))
        }
        val coordinator = FakeMediaRefreshCoordinator()
        val albumRepository = FakeAlbumRepository()
        val api = object : StubPhotosApiService() {
            override suspend fun restoreMedia(request: TrashBatchRequestDto): Response<Unit> = Response.success(Unit)

            override suspend fun checkHashes(request: CheckHashesRequestDto): Response<CheckHashesResponseDto> = Response.success(
                CheckHashesResponseDto(hashes = mapOf("hash-1" to listOf("c1"))),
            )
        }
        val repository = createRepository(
            api = api,
            mediaRepository = backing,
            coordinator = coordinator,
            albumRepository = albumRepository,
            appScope = backgroundScope,
        )
        lateinit var restoreJob: Job
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.removedBinCloudIds.collect {
                // Mirrors ViewerSource.Bin auto-dismissing the viewer on last-item restore.
                restoreJob.cancel()
            }
        }

        restoreJob = launch { repository.restore(listOf("c1")) }
        advanceUntilIdle()
        // Reconciliation is detached into `appScope` (here: backgroundScope) so it survives the
        // cancelled caller. advanceUntilIdle stops once only background work remains, so drain it.
        runCurrent()

        assertTrue(restoreJob.isCancelled)
        assertEquals(SyncStatus.SYNCED, backing.getById("local_1")?.syncStatus)
        assertEquals("c1", backing.getById("local_1")?.cloudId)
        assertEquals(1, coordinator.syncNowAndAwaitCalls)
        assertEquals(1, albumRepository.refreshCachedCalls)
    }

    @Test
    fun `restore re-links multiple matched rows in a single Room transaction`() = runTest(testDispatcher) {
        val backing = FakeMediaRepository().apply {
            upsert(localRow("local_1", "content://1", "hash-1"))
            upsert(localRow("local_2", "content://2", "hash-2"))
            upsert(localRow("local_3", "content://3", "hash-3"))
        }
        val api = object : StubPhotosApiService() {
            override suspend fun restoreMedia(request: TrashBatchRequestDto): Response<Unit> = Response.success(Unit)

            override suspend fun checkHashes(request: CheckHashesRequestDto): Response<CheckHashesResponseDto> = Response.success(
                CheckHashesResponseDto(
                    hashes = mapOf(
                        "hash-1" to listOf("c1"),
                        "hash-2" to listOf("c2"),
                        "hash-3" to listOf("c3"),
                    ),
                ),
            )
        }
        val repository = createRepository(api = api, mediaRepository = backing)

        val result = repository.restore(listOf("c1", "c2", "c3"))
        advanceUntilIdle()

        assertTrue(result.isSuccess)
        assertEquals(1, backing.transactionCount)
        assertEquals(SyncStatus.SYNCED, backing.getById("local_1")?.syncStatus)
        assertEquals(SyncStatus.SYNCED, backing.getById("local_2")?.syncStatus)
        assertEquals(SyncStatus.SYNCED, backing.getById("local_3")?.syncStatus)
    }

    @Test
    fun `restore keeps earlier checkHashes matches when a later chunk fails`() = runTest(testDispatcher) {
        val backing = FakeMediaRepository().apply {
            (1..501).forEach { i ->
                upsert(localRow("local_$i", "content://$i", "hash-$i"))
            }
        }
        val checkHashesCalls = mutableListOf<List<String>>()
        var firstChunkHash: String? = null
        val api = object : StubPhotosApiService() {
            override suspend fun restoreMedia(request: TrashBatchRequestDto): Response<Unit> = Response.success(Unit)

            override suspend fun checkHashes(request: CheckHashesRequestDto): Response<CheckHashesResponseDto> {
                checkHashesCalls += request.hashes
                return if (checkHashesCalls.size == 1) {
                    val matchedHash = request.hashes.first().also { firstChunkHash = it }
                    Response.success(
                        CheckHashesResponseDto(hashes = mapOf(matchedHash to listOf("c1"))),
                    )
                } else {
                    Response.error(500, "".toResponseBody())
                }
            }
        }
        val repository = createRepository(api = api, mediaRepository = backing)

        val result = repository.restore(listOf("c1"))
        advanceUntilIdle()

        assertTrue(result.isSuccess)
        assertEquals(listOf(500, 1), checkHashesCalls.map { it.size })
        val matchedRow = backing.items.values.first { it.blake3Hash == firstChunkHash }
        assertEquals(SyncStatus.SYNCED, matchedRow.syncStatus)
        assertEquals("c1", matchedRow.cloudId)
        assertFalse(matchedRow.autoBackupSuppressed)
    }
}
