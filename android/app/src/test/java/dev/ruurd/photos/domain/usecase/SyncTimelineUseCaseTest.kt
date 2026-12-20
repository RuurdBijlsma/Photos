package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.PendingAlbumAdditionEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadHistoryOutcome
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.network.SyncTimestampStore
import dev.ruurd.photos.core.network.dto.AddMediaToAlbumRequestDto
import dev.ruurd.photos.core.network.dto.CheckHashesRequestDto
import dev.ruurd.photos.core.network.dto.CheckHashesResponseDto
import dev.ruurd.photos.core.network.proto.CompactTimelineItem
import dev.ruurd.photos.core.network.proto.TimelineSyncResponse
import dev.ruurd.photos.domain.model.SyncState
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.domain.repository.UploadHistoryStore
import dev.ruurd.photos.testing.FakeAlbumRepository
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakePendingAlbumStore
import dev.ruurd.photos.testing.FakeUploadHistoryStore
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class SyncTimelineUseCaseTest {

    private val testDispatcher = StandardTestDispatcher()

    private val dispatchers = TestAppDispatchers(testDispatcher)

    private class FakeSyncTimestampStore : SyncTimestampStore {
        override val latestSyncTimestamp = MutableStateFlow(0L)
        var onSetTimestamp: (() -> Unit)? = null

        override suspend fun setLatestSyncTimestamp(timestamp: Long) {
            onSetTimestamp?.invoke()
            latestSyncTimestamp.value = timestamp
        }
    }

    private class FakePhotosApiService : dev.ruurd.photos.testing.StubPhotosApiService() {
        var response: Response<TimelineSyncResponse> =
            Response.success(TimelineSyncResponse.getDefaultInstance())
        var lastRequestedSince: Long? = null

        override suspend fun getTimelineSync(since: Long?): Response<TimelineSyncResponse> {
            lastRequestedSince = since
            return response
        }

        var checkHashesResponse: (List<String>) -> Response<CheckHashesResponseDto> = {
            Response.success(CheckHashesResponseDto())
        }
        val checkHashesRequests = mutableListOf<List<String>>()

        override suspend fun checkHashes(request: CheckHashesRequestDto): Response<CheckHashesResponseDto> {
            checkHashesRequests += request.hashes
            return checkHashesResponse(request.hashes)
        }

        val addedAlbumMediaCalls = mutableListOf<Pair<String, List<String>>>()

        override suspend fun addMediaToAlbum(
            albumId: String,
            request: AddMediaToAlbumRequestDto,
        ): Response<Unit> {
            addedAlbumMediaCalls += albumId to request.mediaItemIds
            return Response.success(Unit)
        }
    }

    private fun item(
        id: String,
        sortTimestamp: Long = 1_730_000_000_000L,
        isMotionPhoto: Boolean = false,
        motionPhotoPresentationTimestampUs: Long? = null,
    ) = CompactTimelineItem.newBuilder()
        .setId(id)
        .setSortTimestamp(sortTimestamp)
        .setRatio(1.5f)
        .setIsVideo(false)
        .setHasThumbnails(true)
        .setSizeBytes(1024L)
        .setTimezoneOffsetMinutes(120)
        .setIsMotionPhoto(isMotionPhoto)
        .apply { motionPhotoPresentationTimestampUs?.let(::setMotionPhotoPresentationTimestampUs) }
        .build()

    private class FakeMediaRefreshCoordinator : MediaRefreshCoordinator {
        val upserted = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val redirected = mutableListOf<Pair<String, String>>()
        val unredirected = mutableListOf<Pair<String, String>>()
        var onRedirect: (() -> Unit)? = null

        override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
            this.upserted += upserted
            this.deleted += deleted
        }

        override fun onItemIdRedirected(oldMediaId: String, newMediaId: String) {
            redirected += oldMediaId to newMediaId
            onRedirect?.invoke()
        }

        override fun unredirect(oldMediaId: String, newMediaId: String) {
            unredirected += oldMediaId to newMediaId
        }
    }

    private fun useCase(
        api: FakePhotosApiService,
        repo: FakeMediaRepository,
        store: FakeSyncTimestampStore,
        uploadStore: FakeUploadQueueStore = FakeUploadQueueStore(),
        coordinator: FakeMediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
        nowMs: () -> Long = { 0L },
        uploadHistoryStore: UploadHistoryStore? = null,
        albumRepository: AlbumRepository? = null,
        pendingAlbumFlusher: PendingAlbumFlusher? = null,
    ) = SyncTimelineUseCase(
        apiService = api,
        mediaRepository = repo,
        sessionManager = store,
        dispatchers = dispatchers,
        mediaRefreshCoordinator = coordinator,
        uploadQueueStore = uploadStore,
        passTwoReconciler = PassTwoReconciler(repo, coordinator),
        nowMs = nowMs,
        uploadHistoryStore = uploadHistoryStore,
        albumRepository = albumRepository,
        pendingAlbumFlusher = pendingAlbumFlusher,
    )

    @Test
    fun `full snapshot upserts cloud items and persists the sync timestamp`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeSyncTimestampStore()
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(true)
                    .setSyncTimestamp(1_730_000_005_000L)
                    .addUpserted(item("a1B2c3D4e5"))
                    .build(),
            )
        }

        val useCase = useCase(api, repo, store)
        val result = useCase()

        assertTrue(result.isSuccess)
        assertNull(api.lastRequestedSince)

        val saved = repo.getByCloudId("a1B2c3D4e5")!!
        assertEquals(SyncStatus.CLOUD_ONLY, saved.syncStatus)
        assertNull(saved.localContentUri)
        assertEquals(1.5f, saved.ratio)
        assertEquals(202410, saved.yearMonth)
        assertEquals(listOf("cloud_a1B2c3D4e5"), repo.getTimelineStage2().first().map { it.id })

        assertEquals(1_730_000_005_000L, store.latestSyncTimestamp.value)
        assertEquals(SyncState.IDLE, useCase.syncState.value)
    }

    @Test
    fun `full snapshot maps motion photo metadata into the entity`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(true)
                    .setSyncTimestamp(1_730_000_005_000L)
                    .addUpserted(
                        item(
                            id = "motionItem1",
                            isMotionPhoto = true,
                            motionPhotoPresentationTimestampUs = 1_500_000L,
                        ),
                    )
                    .build(),
            )
        }

        val result = useCase(api, repo, FakeSyncTimestampStore())()

        assertTrue(result.isSuccess)
        val saved = repo.getByCloudId("motionItem1")!!
        assertTrue(saved.isMotionPhoto)
        assertEquals(1_500_000L, saved.motionPhotoPresentationTimestampUs)
    }

    @Test
    fun `full snapshot maps static items as non-motion`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(true)
                    .setSyncTimestamp(1_730_000_005_000L)
                    .addUpserted(item("staticItem1"))
                    .build(),
            )
        }

        val result = useCase(api, repo, FakeSyncTimestampStore())()

        assertTrue(result.isSuccess)
        val saved = repo.getByCloudId("staticItem1")!!
        assertEquals(false, saved.isMotionPhoto)
        assertNull(saved.motionPhotoPresentationTimestampUs)
    }

    @Test
    fun `sync links matching local-only rows via pass 1 without creating duplicates`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.folderBackupEnabled["camera"] = true
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                bucketId = "camera",
                bucketName = "Camera",
                relativePath = "DCIM/Camera/",
                sizeBytes = 1024L,
                ratio = 1.5f,
                sortTimestamp = 1_730_000_000_000L + 3_600_000L,
                yearMonth = 202410,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(true)
                    .setSyncTimestamp(1_730_000_005_000L)
                    .addUpserted(item("a1B2c3D4e5"))
                    .addUpserted(item("secondCloud"))
                    .build(),
            )
        }

        val result = useCase(api, repo, FakeSyncTimestampStore())()

        assertTrue(result.isSuccess)
        assertEquals(2, repo.items.size)
        assertNull(repo.getById("cloud_a1B2c3D4e5"))

        val synced = repo.getById("local_1")!!
        assertEquals(SyncStatus.SYNCED, synced.syncStatus)
        assertEquals("a1B2c3D4e5", synced.cloudId)
        assertEquals("content://media/external/images/media/1", synced.localContentUri)
        assertEquals(1_730_000_000_000L, synced.sortTimestamp)

        val second = repo.getById("cloud_secondCloud")!!
        assertEquals(SyncStatus.CLOUD_ONLY, second.syncStatus)
    }

    @Test
    fun `pass 1 links the first matching local copy by id when duplicates exist`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.folderBackupEnabled["downloads"] = false
        repo.folderBackupEnabled["camera"] = true
        repo.upsert(
            MediaEntity(
                id = "local_1_download",
                localContentUri = "content://media/external/images/media/1",
                bucketId = "downloads",
                bucketName = "Download",
                relativePath = "Download/",
                sizeBytes = 1024L,
                ratio = 1.5f,
                sortTimestamp = 1_730_000_000_000L,
                yearMonth = 202410,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        repo.upsert(
            MediaEntity(
                id = "local_2_camera",
                localContentUri = "content://media/external/images/media/2",
                bucketId = "camera",
                bucketName = "Camera",
                relativePath = "DCIM/Camera/",
                sizeBytes = 1024L,
                ratio = 1.5f,
                sortTimestamp = 1_730_000_000_000L,
                yearMonth = 202410,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(true)
                    .setSyncTimestamp(1_730_000_005_000L)
                    .addUpserted(item("c1"))
                    .build(),
            )
        }

        val result = useCase(api, repo, FakeSyncTimestampStore())()

        assertTrue(result.isSuccess)

        val downloadRow = repo.getById("local_1_download")!!
        assertEquals(SyncStatus.SYNCED, downloadRow.syncStatus)
        assertEquals("c1", downloadRow.cloudId)

        val cameraRow = repo.getById("local_2_camera")!!
        assertEquals(SyncStatus.LOCAL_ONLY, cameraRow.syncStatus)
        assertNull(cameraRow.cloudId)
    }

    @Test
    fun `delta sync uses a 60 second overlap and applies upserts and deletions`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeSyncTimestampStore().apply {
            latestSyncTimestamp.value = 1_730_000_100_000L
        }
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(false)
                    .setSyncTimestamp(1_730_000_200_000L)
                    .addDeletedIds("staleCloudOnly")
                    .addDeletedIds("staleSynced")
                    .addUpserted(item("keepMe"))
                    .build(),
            )
        }

        repo.upsert(MediaEntity(id = "cloud_staleCloudOnly", cloudId = "staleCloudOnly"))
        repo.upsert(
            MediaEntity(
                id = "local_staleSynced",
                cloudId = "staleSynced",
                localContentUri = "content://media/external/images/media/2",
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        repo.upsert(
            MediaEntity(
                id = "local_keepMe",
                cloudId = "keepMe",
                localContentUri = "content://media/external/images/media/3",
                ratio = 1f,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        repo.upsert(
            MediaEntity(
                id = "local_keepMeDup",
                cloudId = "keepMe",
                localContentUri = "content://media/external/images/media/9",
                ratio = 1f,
                syncStatus = SyncStatus.SYNCED,
            ),
        )

        val albumRepo = FakeAlbumRepository()
        val result = useCase(api, repo, store, albumRepository = albumRepo)()

        assertTrue(result.isSuccess)
        assertEquals(1_730_000_040_000L, api.lastRequestedSince)

        assertNull(repo.getByCloudId("staleCloudOnly"))
        assertEquals(listOf(listOf("staleCloudOnly", "staleSynced")), albumRepo.deletedCloudIdBatches)

        val reverted = repo.getById("local_staleSynced")!!
        assertEquals(SyncStatus.LOCAL_ONLY, reverted.syncStatus)
        assertNull(reverted.cloudId)
        assertEquals(true, reverted.autoBackupSuppressed)

        val updated = repo.getById("local_keepMe")!!
        assertEquals(1.5f, updated.ratio)
        assertEquals("content://media/external/images/media/3", updated.localContentUri)
        assertEquals(SyncStatus.SYNCED, updated.syncStatus)

        val updatedDup = repo.getById("local_keepMeDup")!!
        assertEquals(1.5f, updatedDup.ratio)
        assertEquals(SyncStatus.SYNCED, updatedDup.syncStatus)

        assertEquals(1_730_000_200_000L, store.latestSyncTimestamp.value)
    }

    @Test
    fun `triggers pendingAlbumFlusher after pass 1 links a pending local item`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/images/media/1",
                sizeBytes = 1024L,
                ratio = 1.5f,
                sortTimestamp = 1_730_000_000_000L,
                yearMonth = 202410,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val pendingStore = FakePendingAlbumStore(mediaLookup = { repo.items[it] }).apply {
            insertAllIgnore(listOf(PendingAlbumAdditionEntity("local_1", "alb1", 10L)))
        }
        val coordinator = FakeMediaRefreshCoordinator()
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(false)
                    .setSyncTimestamp(1_730_000_100_000L)
                    .addUpserted(item("c_pass1"))
                    .build(),
            )
        }
        val flusher = PendingAlbumFlusher(
            pendingAlbumStore = pendingStore,
            apiService = api,
            mediaRefreshCoordinator = coordinator,
            isSessionActive = { true },
            isOnline = { true },
            appScope = backgroundScope,
            dispatchers = dispatchers,
        )

        useCase(
            api = api,
            repo = repo,
            store = FakeSyncTimestampStore(),
            coordinator = coordinator,
            pendingAlbumFlusher = flusher,
        )().getOrThrow()
        runCurrent()

        assertEquals(listOf("alb1" to listOf("c_pass1")), api.addedAlbumMediaCalls)
        assertTrue(pendingStore.getByAlbumId("alb1").isEmpty())
    }

    @Test
    fun `full snapshot reconciles rows missing from the snapshot`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeSyncTimestampStore()
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(true)
                    .setSyncTimestamp(1_730_000_300_000L)
                    .addUpserted(item("stillOnServer"))
                    .build(),
            )
        }

        repo.upsert(MediaEntity(id = "cloud_gone", cloudId = "gone"))
        repo.upsert(
            MediaEntity(
                id = "local_gone",
                cloudId = "goneLocal",
                localContentUri = "content://media/external/images/media/4",
                syncStatus = SyncStatus.SYNCED,
            ),
        )

        val albumRepo = FakeAlbumRepository()
        val result = useCase(api, repo, store, albumRepository = albumRepo)()

        assertTrue(result.isSuccess)
        assertNull(repo.getByCloudId("gone"))
        assertEquals(SyncStatus.LOCAL_ONLY, repo.getById("local_gone")!!.syncStatus)
        assertEquals(true, repo.getById("local_gone")!!.autoBackupSuppressed)
        assertNotNull(repo.getByCloudId("stillOnServer"))
        assertEquals(listOf(setOf("gone", "goneLocal")), listOf(albumRepo.deletedCloudIdBatches.single().toSet()))
    }

    @Test
    fun `local row visibility follows its device folder backup state after a cloud deletion`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.folderBackupEnabled["shots"] = false
        repo.upsert(
            MediaEntity(
                id = "local_shot",
                cloudId = "c9",
                localContentUri = "content://media/external/images/media/9",
                bucketId = "shots",
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        // SYNCED item is visible even when its folder's backup is off.
        assertEquals(listOf("local_shot"), repo.getTimelineStage2().first().map { it.id })

        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setSyncTimestamp(1_730_000_400_000L)
                    .addDeletedIds("c9")
                    .build(),
            )
        }

        val result = useCase(api, repo, FakeSyncTimestampStore())()

        assertTrue(result.isSuccess)
        val reverted = repo.getById("local_shot")!!
        assertEquals(SyncStatus.LOCAL_ONLY, reverted.syncStatus)
        assertTrue(repo.getTimelineStage2().first().none { it.id == "local_shot" })

        repo.setFolderBackupEnabled("shots", true)
        assertEquals(listOf("local_shot"), repo.getTimelineStage2().first().map { it.id })
    }

    @Test
    fun `no-op delta sync skips the write transaction`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeSyncTimestampStore()
        repo.upsert(MediaEntity(id = "cloud_existing", cloudId = "existing"))
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(false)
                    .setSyncTimestamp(1_730_000_500_000L)
                    .build(),
            )
        }

        val result = useCase(api, repo, store)()

        assertTrue(result.isSuccess)
        assertEquals(1_730_000_500_000L, store.latestSyncTimestamp.value)
        assertEquals(0, repo.transactionCount)
        assertEquals(0, repo.getAllCloudIdsCalls)
    }

    @Test
    fun `server error fails the sync and keeps the stored timestamp`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeSyncTimestampStore()
        val api = FakePhotosApiService().apply {
            response = Response.error(503, "".toResponseBody())
        }

        val useCase = useCase(api, repo, store)
        val result = useCase()

        assertTrue(result.isFailure)
        assertEquals(SyncState.SERVER_UNREACHABLE, useCase.syncState.value)
        assertEquals(0L, store.latestSyncTimestamp.value)
        assertTrue(repo.items.isEmpty())
    }

    private fun pendingRow(
        mediaId: String = "local_1",
        hash: String = "hash-1",
        updatedAtMs: Long = 0L,
        passes: Int = 0,
        fileName: String? = "IMG_001.jpg",
        isManual: Boolean = false,
    ) = UploadQueueEntity(
        mediaId = mediaId,
        localContentUri = "content://media/external/images/media/1",
        blake3Hash = hash,
        totalBytes = 1024L,
        status = UploadStatus.UPLOADED_PENDING_SYNC,
        syncPassesSinceUpload = passes,
        updatedAtMs = updatedAtMs,
        fileName = fileName,
        isManual = isManual,
    )

    private fun localPendingRow(
        id: String = "local_1",
        hash: String? = "hash-1",
    ) = MediaEntity(
        id = id,
        localContentUri = "content://media/external/images/media/1",
        bucketId = "camera",
        bucketName = "Camera",
        relativePath = "DCIM/Camera/",
        sizeBytes = 1024L,
        ratio = 1.5f,
        sortTimestamp = 1_730_000_000_000L,
        yearMonth = 202410,
        syncStatus = SyncStatus.LOCAL_ONLY,
        blake3Hash = hash,
    )

    private fun emptyDelta(syncTimestamp: Long = 1_730_000_600_000L) = Response.success(
        TimelineSyncResponse.newBuilder()
            .setIsFullSnapshot(false)
            .setSyncTimestamp(syncTimestamp)
            .build(),
    )

    private fun hashMatch(vararg cloudIds: String) = Response.success(
        CheckHashesResponseDto(hashes = mapOf("hash-1" to cloudIds.toList())),
    )

    @Test
    fun `pending uploads are reconciled after an empty delta and recorded in history`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository().apply { upsert(localPendingRow()) }
        val uploads = FakeUploadQueueStore().apply { put(pendingRow(isManual = true)) }
        val history = FakeUploadHistoryStore()
        val api = FakePhotosApiService().apply {
            response = emptyDelta()
            checkHashesResponse = { hashMatch("c1") }
        }

        val result = useCase(
            api = api,
            repo = repo,
            store = FakeSyncTimestampStore(),
            uploadStore = uploads,
            nowMs = { 55_000L },
            uploadHistoryStore = history,
        )()

        assertTrue(result.isSuccess)
        assertEquals(listOf(listOf("hash-1")), api.checkHashesRequests)
        assertEquals(1, repo.transactionCount)

        val linked = repo.getById("local_1")!!
        assertEquals(SyncStatus.SYNCED, linked.syncStatus)
        assertEquals("c1", linked.cloudId)
        assertTrue(uploads.rows.isEmpty())

        assertEquals(1, history.entries.size)
        val entry = history.entries.single()
        assertEquals("local_1", entry.mediaId)
        assertEquals("c1", entry.cloudId)
        assertEquals("IMG_001.jpg", entry.fileName)
        assertEquals("Camera", entry.bucketName)
        assertEquals(1024L, entry.sizeBytes)
        assertTrue(entry.isManual)
        assertEquals(UploadHistoryOutcome.UPLOADED, entry.outcome)
        assertEquals(55_000L, entry.completedAtMs)
    }

    @Test
    fun `records UPLOADED history when pending upload reconciles via pass 1`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository().apply { upsert(localPendingRow(hash = "hash-1")) }
        val uploads = FakeUploadQueueStore().apply {
            put(pendingRow())
            isOrphaned = { mediaId -> repo.items[mediaId]?.syncStatus != SyncStatus.LOCAL_ONLY }
        }
        val history = FakeUploadHistoryStore()
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(false)
                    .setSyncTimestamp(1_730_000_600_000L)
                    .addUpserted(item("c_pass1"))
                    .build(),
            )
            checkHashesResponse = { Response.success(CheckHashesResponseDto()) }
        }

        val result = useCase(
            api = api,
            repo = repo,
            store = FakeSyncTimestampStore(),
            uploadStore = uploads,
            nowMs = { 77_000L },
            uploadHistoryStore = history,
        )()

        assertTrue(result.isSuccess)
        assertTrue(uploads.rows.isEmpty())
        assertEquals(1, history.entries.size)
        val entry = history.entries.single()
        assertEquals("c_pass1", entry.cloudId)
        assertEquals(UploadHistoryOutcome.UPLOADED, entry.outcome)
        assertEquals(77_000L, entry.completedAtMs)
    }

    @Test
    fun `check-hashes failure keeps the delta, the queue row, and the pass counter`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository().apply { upsert(localPendingRow()) }
        val uploads = FakeUploadQueueStore().apply { put(pendingRow()) }
        val history = FakeUploadHistoryStore()
        val api = FakePhotosApiService().apply {
            response = emptyDelta()
            checkHashesResponse = { Response.error(500, "".toResponseBody()) }
        }
        val store = FakeSyncTimestampStore()

        val result = useCase(api, repo, store, uploads, uploadHistoryStore = history)()

        assertTrue(result.isSuccess)
        assertEquals(1_730_000_600_000L, store.latestSyncTimestamp.value)
        assertEquals(0, uploads.rows.getValue("local_1").syncPassesSinceUpload)
        assertEquals(SyncStatus.LOCAL_ONLY, repo.getById("local_1")!!.syncStatus)
        assertTrue(history.entries.isEmpty())
    }

    @Test
    fun `full snapshot does not delete a cloud item matched by check-hashes`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository().apply {
            upsert(MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY))
            upsert(localPendingRow())
        }
        val uploads = FakeUploadQueueStore().apply { put(pendingRow()) }
        val history = FakeUploadHistoryStore()
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(true)
                    .setSyncTimestamp(1_730_000_600_000L)
                    .build(),
            )
            checkHashesResponse = { hashMatch("c1") }
        }

        val result = useCase(api, repo, FakeSyncTimestampStore(), uploads, uploadHistoryStore = history)()

        assertTrue(result.isSuccess)
        val merged = repo.getById("cloud_c1")!!
        assertEquals(SyncStatus.SYNCED, merged.syncStatus)
        assertEquals("content://media/external/images/media/1", merged.localContentUri)
        assertNull(repo.getById("local_1"))
        assertTrue(uploads.rows.isEmpty())
        assertEquals("cloud_c1", history.entries.single().mediaId)
    }

    @Test
    fun `outer transaction failure skips and rolls back pass two redirects`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository().apply {
            upsert(MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY))
            upsert(localPendingRow())
        }
        val uploads = FakeUploadQueueStore().apply { put(pendingRow()) }
        val api = FakePhotosApiService().apply {
            response = emptyDelta()
            checkHashesResponse = { hashMatch("c1") }
        }
        val coordinator = FakeMediaRefreshCoordinator()
        val store = FakeSyncTimestampStore().apply {
            onSetTimestamp = { error("disk full") }
        }

        val failureBeforeEmit = useCase(api, repo, store, uploads, coordinator)()
        assertTrue(failureBeforeEmit.isFailure)
        assertTrue(coordinator.redirected.isEmpty())
        assertTrue(coordinator.unredirected.isEmpty())

        val repoAfter = FakeMediaRepository().apply {
            upsert(MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY))
            upsert(localPendingRow())
        }
        val uploadsAfter = FakeUploadQueueStore().apply { put(pendingRow()) }
        val coordinatorAfter = FakeMediaRefreshCoordinator().apply {
            onRedirect = { error("commit failed") }
        }
        val commitFailureStore = FakeSyncTimestampStore()
        val failureAfterEmit = useCase(
            api = api,
            repo = repoAfter,
            store = commitFailureStore,
            uploadStore = uploadsAfter,
            coordinator = coordinatorAfter,
        )()
        assertTrue(failureAfterEmit.isFailure)
        assertEquals(listOf("local_1" to "cloud_c1"), coordinatorAfter.redirected)
        assertEquals(listOf("local_1" to "cloud_c1"), coordinatorAfter.unredirected)
    }

    @Test
    fun `queue rows whose media item is no longer local-only are pruned`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository().apply { upsert(localPendingRow(hash = null)) }
        val uploads = FakeUploadQueueStore().apply {
            put(pendingRow(mediaId = "local_1").copy(status = UploadStatus.UPLOADING))
            isOrphaned = { mediaId -> repo.items[mediaId]?.syncStatus != SyncStatus.LOCAL_ONLY }
        }
        val api = FakePhotosApiService().apply {
            response = Response.success(
                TimelineSyncResponse.newBuilder()
                    .setIsFullSnapshot(true)
                    .setSyncTimestamp(1_730_000_600_000L)
                    .addUpserted(item("c1"))
                    .build(),
            )
        }

        val result = useCase(api, repo, FakeSyncTimestampStore(), uploads)()

        assertTrue(result.isSuccess)
        assertEquals(SyncStatus.SYNCED, repo.getById("local_1")!!.syncStatus)
        assertTrue(uploads.rows.isEmpty())
    }

    @Test
    fun `a pending upload counts a pass once it is old enough`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository().apply { upsert(localPendingRow()) }
        val uploads = FakeUploadQueueStore().apply { put(pendingRow(updatedAtMs = 0L, passes = 0)) }
        val api = FakePhotosApiService().apply {
            response = emptyDelta()
            checkHashesResponse = { hashMatch() }
        }

        val result = useCase(api, repo, FakeSyncTimestampStore(), uploads, nowMs = { 2 * 60 * 60_000L })()

        assertTrue(result.isSuccess)
        val row = uploads.rows.getValue("local_1")
        assertEquals(1, row.syncPassesSinceUpload)
        assertEquals(UploadStatus.UPLOADED_PENDING_SYNC, row.status)
    }

    @Test
    fun `a pending upload fails once it is old and has survived five passes`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository().apply { upsert(localPendingRow()) }
        val uploads = FakeUploadQueueStore().apply { put(pendingRow(updatedAtMs = 0L, passes = 4)) }
        val api = FakePhotosApiService().apply {
            response = emptyDelta()
            checkHashesResponse = { hashMatch() }
        }

        useCase(api, repo, FakeSyncTimestampStore(), uploads, nowMs = { 2 * 60 * 60_000L })()

        val row = uploads.rows.getValue("local_1")
        assertEquals(UploadStatus.FAILED, row.status)
        assertEquals("Uploaded file never appeared on the server", row.lastError)
    }

    @Test
    fun `a day old pending upload fails without waiting for five passes`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository().apply { upsert(localPendingRow()) }
        val uploads = FakeUploadQueueStore().apply { put(pendingRow(updatedAtMs = 0L, passes = 1)) }
        val api = FakePhotosApiService().apply {
            response = emptyDelta()
            checkHashesResponse = { hashMatch() }
        }

        useCase(api, repo, FakeSyncTimestampStore(), uploads, nowMs = { 25 * 60 * 60_000L })()

        assertEquals(UploadStatus.FAILED, uploads.rows.getValue("local_1").status)
    }
}
