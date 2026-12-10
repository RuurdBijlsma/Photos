package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.database.AppDatabase
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.domain.model.LocalMediaFile
import dev.ruurd.photos.domain.model.MediaAccess
import dev.ruurd.photos.domain.model.MediaAccessState
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import dev.ruurd.photos.domain.repository.LocalMediaStore
import dev.ruurd.photos.domain.repository.ScanStateStore
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class ScanLocalMediaUseCaseTest {

    private val testDispatcher = StandardTestDispatcher()

    private val dispatchers = TestAppDispatchers(testDispatcher)

    private class FakeLocalMediaStore(
        var images: List<Pair<Long, LocalMediaFile>> = emptyList(),
        var videos: List<Pair<Long, LocalMediaFile>> = emptyList(),
        var generation: Long = 1L,
        var version: String = "v1",
        var liveImageUrisOverride: Set<String>? = null,
        var queryImagesGate: CompletableDeferred<Unit>? = null,
    ) : LocalMediaStore {
        val lastModifiedAfterRequests = mutableListOf<Long?>()

        fun setImageFiles(files: List<LocalMediaFile>, itemGeneration: Long = generation) {
            images = files.map { itemGeneration to it }
        }

        override suspend fun queryImages(modifiedAfterGeneration: Long?): List<LocalMediaFile> {
            lastModifiedAfterRequests.add(modifiedAfterGeneration)
            queryImagesGate?.await()
            return if (modifiedAfterGeneration == null) {
                images.map { it.second }
            } else {
                images.filter { it.first > modifiedAfterGeneration }.map { it.second }
            }
        }

        override suspend fun queryVideos(modifiedAfterGeneration: Long?): List<LocalMediaFile> = if (modifiedAfterGeneration == null) {
            videos.map { it.second }
        } else {
            videos.filter { it.first > modifiedAfterGeneration }.map { it.second }
        }

        override suspend fun queryImageUris(): Set<String> = liveImageUrisOverride ?: images.mapTo(HashSet()) { it.second.contentUri }

        override suspend fun queryVideoUris(): Set<String> = videos.mapTo(HashSet()) { it.second.contentUri }

        override suspend fun existingUris(contentUris: List<String>): Set<String> {
            val known = (images.map { it.second.contentUri } + videos.map { it.second.contentUri }).toHashSet()
            return contentUris.filterTo(HashSet()) { it in known }
        }

        override suspend fun generation(): Long = generation

        override suspend fun version(): String = version

        override fun observeChanges(): Flow<Unit> = emptyFlow()
    }

    private class FakeScanStateStore : ScanStateStore {
        var signature: String? = null
        override val hasScanSignature = MutableStateFlow(false)

        override suspend fun lastScanSignature(): String? = signature
        override suspend fun setLastScanSignature(signature: String) {
            this.signature = signature
            hasScanSignature.value = true
        }
    }

    private class FakeDeviceFolderRepository(
        private val onBackupChanged: ((bucketId: String, enabled: Boolean) -> Unit)? = null,
    ) : DeviceFolderRepository {
        val folders = mutableMapOf<String, DeviceFolderEntity>()

        override fun observeAllFolders(): Flow<List<DeviceFolderEntity>> = MutableStateFlow(folders.values.toList())

        override fun observeFolderSummaries(): Flow<List<DeviceFolderSummary>> = emptyFlow()

        override suspend fun getFolder(bucketId: String): DeviceFolderEntity? = folders[bucketId]

        override suspend fun upsertAll(folders: List<DeviceFolderEntity>) {
            folders.forEach {
                this.folders[it.bucketId] = it
                onBackupChanged?.invoke(it.bucketId, it.backupEnabled)
            }
        }

        override suspend fun setBackupEnabled(bucketId: String, enabled: Boolean) {
            folders[bucketId]?.let { folders[bucketId] = it.copy(backupEnabled = enabled) }
            onBackupChanged?.invoke(bucketId, enabled)
        }
    }

    private fun file(
        id: Long,
        relativePath: String = "DCIM/Camera/",
        bucketId: String = "camera",
        width: Int = 4000,
        height: Int = 3000,
        dateTakenMs: Long = 1_730_000_000_000L,
        isVideo: Boolean = false,
    ) = LocalMediaFile(
        mediaStoreId = id,
        contentUri = "content://media/external/media/$id",
        bucketId = bucketId,
        bucketName = relativePath.trimEnd('/').substringAfterLast('/'),
        relativePath = relativePath,
        sizeBytes = 1_000L + id,
        width = width,
        height = height,
        orientation = 0,
        dateTakenMs = dateTakenMs,
        mimeType = if (isVideo) "video/mp4" else "image/jpeg",
        isVideo = isVideo,
        durationMs = if (isVideo) 5_000 else null,
    )

    private fun useCase(
        store: FakeLocalMediaStore,
        repo: FakeMediaRepository,
        folders: FakeDeviceFolderRepository,
        scanState: FakeScanStateStore = FakeScanStateStore(),
        uploadQueueStore: UploadQueueStore? = null,
        zoneProvider: () -> ZoneId = { ZoneId.of("UTC") },
    ) = ScanLocalMediaUseCase(
        localMediaStore = store,
        mediaRepository = repo,
        deviceFolderRepository = folders,
        scanStateStore = scanState,
        dispatchers = dispatchers,
        uploadQueueStore = uploadQueueStore,
        zoneProvider = zoneProvider,
    )

    private fun cloudOnly(
        cloudId: String,
        sizeBytes: Long,
        ratio: Float = 4000f / 3000f,
        sortTimestamp: Long = 1_730_000_000_000L,
    ) = MediaEntity(
        id = "cloud_$cloudId",
        cloudId = cloudId,
        sizeBytes = sizeBytes,
        ratio = ratio,
        sortTimestamp = sortTimestamp,
        syncStatus = SyncStatus.CLOUD_ONLY,
    )

    @Test
    fun `camera folder is registered and its files appear in timeline`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val folders = FakeDeviceFolderRepository(onBackupChanged = repo::setFolderBackupEnabled)
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1))) }

        val result = useCase(store, repo, folders)(fullAccess()).getOrThrow()

        assertEquals(1, result.scanned)
        assertEquals(0, result.deduplicated)

        val folder = folders.folders.getValue("camera")
        assertTrue(folder.backupEnabled)

        val row = repo.items.getValue("local_1")
        assertEquals(SyncStatus.LOCAL_ONLY, row.syncStatus)
        assertEquals("camera", row.bucketId)
        assertEquals(1_730_000_000_000L, row.sortTimestamp)
        assertEquals(listOf("local_1"), repo.getTimelineStage2().first().map { it.id })
    }

    @Test
    fun `screenshot folder is registered with backup off and stays out of timeline`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val folders = FakeDeviceFolderRepository(onBackupChanged = repo::setFolderBackupEnabled)
        val store = FakeLocalMediaStore().apply {
            setImageFiles(listOf(file(2, relativePath = "DCIM/Screenshots/", bucketId = "shots")))
        }

        useCase(store, repo, folders)(fullAccess()).getOrThrow()

        assertFalse(folders.folders.getValue("shots").backupEnabled)
        assertTrue(repo.getTimelineStage2().first().isEmpty())
    }

    @Test
    fun `existing folder flags are not overwritten by rediscovery`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val folders = FakeDeviceFolderRepository(onBackupChanged = repo::setFolderBackupEnabled).apply {
            folders["camera"] = DeviceFolderEntity(
                bucketId = "camera",
                displayName = "Camera",
                relativePath = "DCIM/Camera/",
                backupEnabled = false,
            )
            repo.setFolderBackupEnabled("camera", false)
        }
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(3))) }

        useCase(store, repo, folders)(fullAccess()).getOrThrow()

        assertFalse(folders.folders.getValue("camera").backupEnabled)
        assertTrue(repo.getTimelineStage2().first().isEmpty())
    }

    @Test
    fun `pass 1 links a matching cloud row without hashing`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(cloudOnly("a1B2c3D4e5", sizeBytes = 1_001L))
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1))) }

        val result = useCase(store, repo, FakeDeviceFolderRepository())(fullAccess()).getOrThrow()

        assertEquals(1, result.deduplicated)
        assertNull(repo.getById("local_1"))

        val synced = repo.getByCloudId("a1B2c3D4e5")!!
        assertEquals(SyncStatus.SYNCED, synced.syncStatus)
        assertEquals("content://media/external/media/1", synced.localContentUri)
        assertEquals("camera", synced.bucketId)
        assertEquals(listOf(synced.id), repo.getTimelineStage2().first().map { it.id })
    }

    @Test
    fun `pass 1 prefers camera copy over non-camera duplicate folder`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(cloudOnly("c1", sizeBytes = 1_001L))
        val hiddenCopy = file(1, relativePath = "Download/", bucketId = "downloads")
            .copy(sizeBytes = 1_001L)
        val cameraCopy = file(2, relativePath = "DCIM/Camera/", bucketId = "camera")
            .copy(sizeBytes = 1_001L)
        // Download appears before Camera in the cursor
        val store = FakeLocalMediaStore().apply {
            setImageFiles(listOf(hiddenCopy, cameraCopy))
        }

        val result = useCase(store, repo, FakeDeviceFolderRepository())(fullAccess()).getOrThrow()

        assertEquals(1, result.deduplicated)

        val synced = repo.getByCloudId("c1")!!
        assertEquals(SyncStatus.SYNCED, synced.syncStatus)
        assertEquals("content://media/external/media/2", synced.localContentUri)
        assertEquals("camera", synced.bucketId)

        val hiddenRow = repo.getById("local_1")!!
        assertEquals(SyncStatus.LOCAL_ONLY, hiddenRow.syncStatus)
    }

    @Test
    fun `pass 1 tolerates a timezone-offset timestamp`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(
            cloudOnly("tz", sizeBytes = 1_001L, sortTimestamp = 1_730_000_000_000L + 2 * 3_600_000L),
        )
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1))) }

        val result = useCase(store, repo, FakeDeviceFolderRepository())(fullAccess()).getOrThrow()

        assertEquals(1, result.deduplicated)
        assertEquals(SyncStatus.SYNCED, repo.getByCloudId("tz")!!.syncStatus)
    }

    @Test
    fun `pass 1 ignores a size collision with a different aspect ratio`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(cloudOnly("other", sizeBytes = 1_001L, ratio = 0.75f))
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1))) }

        val result = useCase(store, repo, FakeDeviceFolderRepository())(fullAccess()).getOrThrow()

        assertEquals(0, result.deduplicated)
        assertNotNull(repo.getById("local_1"))
        assertEquals(SyncStatus.CLOUD_ONLY, repo.getByCloudId("other")!!.syncStatus)
    }

    @Test
    fun `rescanning a synced copy keeps server metadata and stays visible in timeline`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/external/media/1",
                bucketId = "old",
                sizeBytes = 9_999L,
                ratio = 1.777f,
                durationMs = 12_345,
                sortTimestamp = 1_600_000_000_000L,
                yearMonth = 202009,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val store = FakeLocalMediaStore().apply {
            setImageFiles(
                listOf(
                    file(
                        id = 1,
                        relativePath = "DCIM/Screenshots/",
                        bucketId = "shots",
                        width = 0,
                        height = 0,
                    ),
                ),
            )
        }

        useCase(store, repo, FakeDeviceFolderRepository())(fullAccess()).getOrThrow()

        val row = repo.getById("local_1")!!
        assertEquals("shots", row.bucketId)
        assertEquals(9_999L, row.sizeBytes)
        assertEquals(1.777f, row.ratio, 0.0001f)
        assertEquals(12_345, row.durationMs)
        assertEquals(1_600_000_000_000L, row.sortTimestamp)
        assertEquals(202009, row.yearMonth)
        assertEquals(SyncStatus.SYNCED, row.syncStatus)
        assertEquals(listOf("local_1"), repo.getTimelineStage2().first().map { it.id })
    }

    @Test
    fun `moving a synced file to a new MediaStore URI re-links it to the cloud row`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/external/media/1",
                bucketId = "camera",
                sizeBytes = 1_002L,
                ratio = 4000f / 3000f,
                sortTimestamp = 1_730_000_000_000L,
                yearMonth = 202410,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        // Old URI 1 is gone; same file now lives at URI 2 with matching size/ratio/timestamp.
        val movedFile = file(2).copy(sizeBytes = 1_002L)
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(movedFile)) }

        val result = useCase(store, repo, FakeDeviceFolderRepository())(fullAccess()).getOrThrow()

        assertEquals(1, result.removed)
        assertEquals(1, result.deduplicated)
        assertNull(repo.getById("local_2"))

        val synced = repo.getByCloudId("c1")!!
        assertEquals("content://media/external/media/2", synced.localContentUri)
        assertEquals(SyncStatus.SYNCED, synced.syncStatus)
    }

    @Test
    fun `removing a sibling copy while rescanning updates the remaining copy`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_gone",
                cloudId = "c1",
                localContentUri = "content://media/external/media/99",
                bucketId = "camera",
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        repo.upsert(
            MediaEntity(
                id = "local_keep",
                cloudId = "c1",
                localContentUri = "content://media/external/media/1",
                bucketId = "old_bucket",
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val store = FakeLocalMediaStore().apply {
            setImageFiles(listOf(file(1, relativePath = "DCIM/NewFolder/", bucketId = "new_bucket")))
        }

        useCase(store, repo, FakeDeviceFolderRepository())(fullAccess()).getOrThrow()

        assertNull(repo.getById("local_gone"))
        val kept = repo.getById("local_keep")!!
        assertEquals(SyncStatus.SYNCED, kept.syncStatus)
        assertEquals("new_bucket", kept.bucketId)
        assertEquals(listOf("local_keep"), repo.getTimelineStage2().first().map { it.id })
    }

    @Test
    fun `rescanning a local row keeps auto backup suppression and refreshes timezone offset`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/external/media/1",
                autoBackupSuppressed = true,
                sortTimestamp = 1_600_000_000_000L,
                timezoneOffsetMinutes = 0,
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1))) }

        useCase(
            store = store,
            repo = repo,
            folders = FakeDeviceFolderRepository(),
            zoneProvider = { ZoneId.of("Europe/Amsterdam") },
        )(fullAccess()).getOrThrow()

        val row = repo.getById("local_1")!!
        assertTrue(row.autoBackupSuppressed)
        assertEquals(1_730_000_000_000L, row.sortTimestamp)
        // 1_730_000_000_000L is 2024-10-27T03:33:20Z, after DST ended (CET -> UTC+1, 60 minutes).
        assertEquals(60, row.timezoneOffsetMinutes)
    }

    @Test
    fun `zone provider is read on each scan instead of being cached at construction`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val folders = FakeDeviceFolderRepository()
        // 2024-10-31T23:23Z is October in UTC, November in Europe/Amsterdam (UTC+1).
        val timestamp = 1_730_417_000_000L
        var currentZone = ZoneId.of("UTC")
        val store = FakeLocalMediaStore().apply {
            setImageFiles(listOf(file(1, dateTakenMs = timestamp)))
        }
        val scan = useCase(store, repo, folders) { currentZone }

        scan(fullAccess()).getOrThrow()
        assertEquals(202410, repo.getById("local_1")!!.yearMonth)

        currentZone = ZoneId.of("Europe/Amsterdam")
        store.setImageFiles(
            listOf(file(1, dateTakenMs = timestamp), file(2, dateTakenMs = timestamp)),
            itemGeneration = 2L,
        )
        store.generation = 2L
        scan(fullAccess()).getOrThrow()

        assertEquals(202411, repo.getById("local_2")!!.yearMonth)
    }

    @Test
    fun `partial access never deletes rows missing from the cursor`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_old",
                localContentUri = "content://media/external/media/99",
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1))) }

        val result = useCase(store, repo, FakeDeviceFolderRepository())(
            MediaAccessState(images = MediaAccess.PARTIAL, videos = MediaAccess.PARTIAL),
        ).getOrThrow()

        assertEquals(0, result.removed)
        assertNotNull(repo.getById("local_old"))
    }

    @Test
    fun `an empty cursor with local rows is not trusted`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_old",
                localContentUri = "content://media/external/media/99",
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )

        val result = useCase(FakeLocalMediaStore(), repo, FakeDeviceFolderRepository())(fullAccess())
            .getOrThrow()

        assertEquals(0, result.removed)
        assertNotNull(repo.getById("local_old"))
    }

    @Test
    fun `full access drops a local-only row whose file is gone and prunes its upload queue entry`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_gone",
                localContentUri = "content://media/external/media/99",
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val uploadQueue = FakeUploadQueueStore().apply {
            isOrphaned = { id -> repo.items[id]?.syncStatus != SyncStatus.LOCAL_ONLY }
            put(
                UploadQueueEntity(
                    mediaId = "local_gone",
                    localContentUri = "content://media/external/media/99",
                    status = UploadStatus.FAILED,
                    lastError = "Previous error",
                ),
            )
        }
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1))) }

        val result = useCase(
            store = store,
            repo = repo,
            folders = FakeDeviceFolderRepository(),
            uploadQueueStore = uploadQueue,
        )(fullAccess()).getOrThrow()

        assertEquals(1, result.removed)
        assertNull(repo.getById("local_gone"))
        assertTrue(uploadQueue.rows.isEmpty())
    }

    @Test
    fun `incremental scan prunes upload queue entries on removal and pass 1 deduplication`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val uploadQueue = FakeUploadQueueStore().apply {
            isOrphaned = { id -> repo.items[id]?.syncStatus != SyncStatus.LOCAL_ONLY }
        }
        val store = FakeLocalMediaStore().apply {
            images = listOf(1L to file(1), 1L to file(2))
        }
        val scanState = FakeScanStateStore()
        val scan = useCase(store, repo, FakeDeviceFolderRepository(), scanState, uploadQueue)

        // Initial scan at generation 1 discovers local_1 and local_2.
        scan(fullAccess()).getOrThrow()
        uploadQueue.put(
            UploadQueueEntity(
                mediaId = "local_2",
                localContentUri = file(2).contentUri,
                status = UploadStatus.FAILED,
            ),
        )

        // File 2 is deleted and file 3 arrives matching an existing CLOUD_ONLY row via Pass 1.
        repo.upsert(cloudOnly("c3", sizeBytes = 1_003L))
        store.images = listOf(1L to file(1), 2L to file(3))
        store.generation = 2L

        val result = scan(fullAccess()).getOrThrow()

        assertEquals(1, result.removed)
        assertEquals(1, result.deduplicated)
        assertNull(repo.getById("local_2"))
        assertNull(uploadQueue.rows["local_2"])
    }

    @Test
    fun `full access keeps the cloud row when the last local copy disappears`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_gone",
                cloudId = "c1",
                localContentUri = "content://media/external/media/99",
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1))) }

        useCase(store, repo, FakeDeviceFolderRepository())(fullAccess()).getOrThrow()

        val row = repo.getByCloudId("c1")!!
        assertEquals(SyncStatus.CLOUD_ONLY, row.syncStatus)
        assertNull(row.localContentUri)
        assertEquals(listOf(row.id), repo.getTimelineStage2().first().map { it.id })
    }

    @Test
    fun `full access removes one sibling copy while keeping the remaining synced copy`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_gone",
                cloudId = "c1",
                localContentUri = "content://media/external/media/99",
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        repo.upsert(
            MediaEntity(
                id = "local_keep",
                cloudId = "c1",
                localContentUri = "content://media/external/media/1",
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1))) }

        useCase(store, repo, FakeDeviceFolderRepository())(fullAccess()).getOrThrow()

        assertNull(repo.getById("local_gone"))
        assertEquals(SyncStatus.SYNCED, repo.getById("local_keep")!!.syncStatus)
        assertEquals(listOf("local_keep"), repo.getTimelineStage2().first().map { it.id })
    }

    @Test
    fun `no access does nothing at all`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1))) }

        val result = useCase(store, repo, FakeDeviceFolderRepository())(MediaAccessState()).getOrThrow()

        assertEquals(0, result.scanned)
        assertTrue(repo.items.isEmpty())
    }

    @Test
    fun `unchanged media store generation skips the scan`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1)), itemGeneration = 1L) }
        val scanState = FakeScanStateStore()
        val scan = useCase(store, repo, FakeDeviceFolderRepository(), scanState)

        assertEquals(1, scan(fullAccess()).getOrThrow().scanned)
        assertEquals("${AppDatabase.VERSION}|v1|FULL|FULL|UTC|1", scanState.signature)

        // Same generation: the added file is not picked up because MediaStore did not change.
        store.setImageFiles(listOf(file(1), file(2)), itemGeneration = 1L)
        assertEquals(0, scan(fullAccess()).getOrThrow().scanned)
        assertNull(repo.getById("local_2"))

        // Generation bumps: incremental scan queries only items modified after generation 1.
        store.generation = 2L
        store.images = listOf(1L to file(1), 2L to file(2))
        val incrementalResult = scan(fullAccess()).getOrThrow()
        assertEquals(1, incrementalResult.scanned)
        assertEquals(listOf(null, 1L), store.lastModifiedAfterRequests)
        assertNotNull(repo.getById("local_2"))
    }

    @Test
    fun `concurrent scans serialize and skip duplicate work`() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val repo = FakeMediaRepository()
        val store = FakeLocalMediaStore(
            images = listOf(2L to file(1), 2L to file(2)),
            generation = 2L,
            queryImagesGate = gate,
        )
        val scanState = FakeScanStateStore()
        val scan = useCase(store, repo, FakeDeviceFolderRepository(), scanState)

        val first = async { scan(fullAccess()) }
        runCurrent()

        val second = async { scan(fullAccess()) }
        runCurrent()
        assertEquals(1, store.lastModifiedAfterRequests.size)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, first.await().getOrThrow().scanned)
        assertEquals(0, second.await().getOrThrow().scanned)
        assertEquals(1, store.lastModifiedAfterRequests.size)
        assertEquals("${AppDatabase.VERSION}|v1|FULL|FULL|UTC|2", scanState.signature)
    }

    @Test
    fun `incremental scan picks up a photo after IS_PENDING clears across generation bumps`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeLocalMediaStore().apply {
            setImageFiles(listOf(file(1)), itemGeneration = 1L)
            generation = 1L
        }
        val scanState = FakeScanStateStore()
        val scan = useCase(store, repo, FakeDeviceFolderRepository(), scanState)

        // Initial scan at generation 1.
        assertEquals(1, scan(fullAccess()).getOrThrow().scanned)
        assertEquals("${AppDatabase.VERSION}|v1|FULL|FULL|UTC|1", scanState.signature)

        // Camera inserts file 2 with IS_PENDING = 1: generation bumps to 2, no visible delta.
        store.generation = 2L
        val pendingResult = scan(fullAccess()).getOrThrow()
        assertEquals(0, pendingResult.scanned)
        assertNull(repo.getById("local_2"))
        assertEquals("${AppDatabase.VERSION}|v1|FULL|FULL|UTC|2", scanState.signature)

        // Camera finishes writing and sets IS_PENDING = 0: generation bumps to 3.
        store.generation = 3L
        store.images = listOf(1L to file(1), 3L to file(2))
        val publishedResult = scan(fullAccess()).getOrThrow()

        assertEquals(1, publishedResult.scanned)
        assertEquals(listOf(null, 1L, 2L), store.lastModifiedAfterRequests)
        val added = repo.getById("local_2")
        assertNotNull(added)
        assertEquals(SyncStatus.LOCAL_ONLY, added!!.syncStatus)
        assertEquals("${AppDatabase.VERSION}|v1|FULL|FULL|UTC|3", scanState.signature)
    }

    @Test
    fun `incremental scan skips a modified file that disappears before the live uri check`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeLocalMediaStore().apply {
            setImageFiles(listOf(file(1)), itemGeneration = 1L)
            generation = 1L
        }
        val scanState = FakeScanStateStore()
        val scan = useCase(store, repo, FakeDeviceFolderRepository(), scanState)

        assertEquals(1, scan(fullAccess()).getOrThrow().scanned)

        // queryImages sees file(2), but by the time queryImageUris runs only file(1) is live.
        store.generation = 2L
        store.images = listOf(1L to file(1), 2L to file(2))
        store.liveImageUrisOverride = setOf(file(1).contentUri)

        val result = scan(fullAccess()).getOrThrow()

        assertEquals(0, result.scanned)
        assertEquals(0, result.removed)
        assertNotNull(repo.getById("local_1"))
        assertNull(repo.getById("local_2"))
    }

    @Test
    fun `incremental scan detects deleted local files via live uri check`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeLocalMediaStore().apply {
            images = listOf(1L to file(1), 1L to file(2))
        }
        val scanState = FakeScanStateStore()
        val scan = useCase(store, repo, FakeDeviceFolderRepository(), scanState)

        assertEquals(2, scan(fullAccess()).getOrThrow().scanned)

        // File 2 is deleted and generation bumps to 2 with no new additions.
        store.images = listOf(1L to file(1))
        store.generation = 2L
        val result = scan(fullAccess()).getOrThrow()

        assertEquals(0, result.scanned)
        assertEquals(1, result.removed)
        assertNotNull(repo.getById("local_1"))
        assertNull(repo.getById("local_2"))
    }

    @Test
    fun `media store version change forces a full scan`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeLocalMediaStore().apply {
            images = listOf(1L to file(1))
        }
        val scanState = FakeScanStateStore()
        val scan = useCase(store, repo, FakeDeviceFolderRepository(), scanState)

        scan(fullAccess()).getOrThrow()

        store.version = "v2"
        store.generation = 2L
        store.images = listOf(1L to file(1), 2L to file(2))
        val result = scan(fullAccess()).getOrThrow()

        assertEquals(2, result.scanned)
        assertEquals(listOf(null, null), store.lastModifiedAfterRequests)
    }

    @Test
    fun `partial access always scans and never records a signature`() = runTest(testDispatcher) {
        val repo = FakeMediaRepository()
        val store = FakeLocalMediaStore().apply { setImageFiles(listOf(file(1))) }
        val scanState = FakeScanStateStore()
        val scan = useCase(store, repo, FakeDeviceFolderRepository(), scanState)
        val partial = MediaAccessState(MediaAccess.PARTIAL, MediaAccess.PARTIAL)

        assertEquals(1, scan(partial).getOrThrow().scanned)
        assertNull(scanState.signature)
        assertEquals(1, scan(partial).getOrThrow().scanned)
    }

    private fun fullAccess() = MediaAccessState(MediaAccess.FULL, MediaAccess.FULL)
}
