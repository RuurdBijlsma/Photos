package dev.ruurd.photos.work

import android.net.Uri
import dev.ruurd.photos.core.common.Blake3Digest
import dev.ruurd.photos.core.common.Blake3Hasher
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadHistoryOutcome
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.CheckHashesRequestDto
import dev.ruurd.photos.core.network.dto.CheckHashesResponseDto
import dev.ruurd.photos.core.network.dto.MediaItemWithAlbumsDto
import dev.ruurd.photos.core.network.dto.TrashBatchRequestDto
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.core.network.dto.UpdateMediaItemResponseDto
import dev.ruurd.photos.core.network.proto.TimelineSyncResponse
import dev.ruurd.photos.core.network.tus.TusProgress
import dev.ruurd.photos.core.network.tus.TusUploadException
import dev.ruurd.photos.core.network.tus.TusUploadResult
import dev.ruurd.photos.core.network.tus.TusUploader
import dev.ruurd.photos.core.network.tus.UploadFile
import dev.ruurd.photos.core.network.tus.UploadSource
import dev.ruurd.photos.data.datasource.local.UploadFileResolver
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import dev.ruurd.photos.domain.repository.UploadHistoryStore
import dev.ruurd.photos.domain.usecase.PassTwoReconciler
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeUploadHistoryStore
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

@OptIn(ExperimentalCoroutinesApi::class)
class UploadQueueRunnerTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private class FakeDeviceFolderRepository(
        folders: List<DeviceFolderEntity> = emptyList(),
    ) : DeviceFolderRepository {
        val map = folders.associateBy { it.bucketId }.toMutableMap()

        override fun observeAllFolders(): Flow<List<DeviceFolderEntity>> = emptyFlow()

        override fun observeFolderSummaries(): Flow<List<DeviceFolderSummary>> = emptyFlow()

        override suspend fun getFolder(bucketId: String): DeviceFolderEntity? = map[bucketId]

        override suspend fun upsertAll(folders: List<DeviceFolderEntity>) {
            folders.forEach { map[it.bucketId] = it }
        }

        override suspend fun setBackupEnabled(bucketId: String, enabled: Boolean) {
            map[bucketId]?.let { map[bucketId] = it.copy(backupEnabled = enabled) }
        }
    }

    private class FakeBackupPreferencesSource(
        var currentPrefs: BackupPreferences = BackupPreferences(wifiOnly = false, allowRoaming = true),
    ) : BackupPreferencesSource {
        override val preferences: StateFlow<BackupPreferences> = MutableStateFlow(currentPrefs)

        override suspend fun current(): BackupPreferences = currentPrefs

        override suspend fun setAutoBackupEnabled(enabled: Boolean) {
            currentPrefs = currentPrefs.copy(isAutoBackupEnabled = enabled)
        }

        override suspend fun setWifiOnly(enabled: Boolean) {
            currentPrefs = currentPrefs.copy(wifiOnly = enabled)
        }

        override suspend fun setWhileChargingOnly(enabled: Boolean) {
            currentPrefs = currentPrefs.copy(whileChargingOnly = enabled)
        }

        override suspend fun setAllowRoaming(enabled: Boolean) {
            currentPrefs = currentPrefs.copy(allowRoaming = enabled)
        }
    }

    private class FakeMediaRefreshCoordinator : MediaRefreshCoordinator {
        val mutating = mutableSetOf<String>()
        var syncCalls = 0
        var onSync: suspend () -> Unit = {}

        override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) = Unit

        override fun hasPendingOrActiveMutation(mediaId: String): Boolean = mediaId in mutating

        override suspend fun syncNowAndAwait() {
            syncCalls++
            onSync()
        }
    }

    private class FakeBlake3Hasher(
        var handler: suspend (String) -> Blake3Digest = { Blake3Digest("hash_$it", 1024L) },
    ) : Blake3Hasher {
        val calls = mutableListOf<String>()

        override suspend fun hash(uri: Uri): Blake3Digest = error("Not used on JVM")

        override suspend fun hash(contentUri: String): Blake3Digest {
            calls += contentUri
            return handler(contentUri)
        }
    }

    private class FakePhotosApiService(
        var checkHashesHandler: suspend (List<String>) -> Response<CheckHashesResponseDto> = {
            Response.success(CheckHashesResponseDto())
        },
    ) : PhotosApiService {
        val checkedHashes = mutableListOf<List<String>>()

        override suspend fun login(request: RequestBody): Response<ResponseBody> = Response.success(null)

        override suspend fun getMe(): Response<ResponseBody> = Response.success(null)

        override suspend fun getTimelineSync(since: Long?): Response<TimelineSyncResponse> = Response.success(TimelineSyncResponse.getDefaultInstance())

        override suspend fun getMediaItem(cloudId: String): Response<MediaItemWithAlbumsDto> = Response.success(MediaItemWithAlbumsDto())

        override suspend fun updateMediaItem(
            cloudId: String,
            request: UpdateMediaItemRequestDto,
        ): Response<UpdateMediaItemResponseDto> = Response.success(UpdateMediaItemResponseDto())

        override suspend fun reprocessMediaItem(cloudId: String): Response<Unit> = Response.success(Unit)

        override suspend fun softDeleteMedia(request: TrashBatchRequestDto): Response<Unit> = Response.success(Unit)

        override suspend fun restoreMedia(request: TrashBatchRequestDto): Response<Unit> = Response.success(Unit)

        override suspend fun checkHashes(request: CheckHashesRequestDto): Response<CheckHashesResponseDto> {
            checkedHashes += request.hashes
            return checkHashesHandler(request.hashes)
        }

        override suspend fun getUploadJwt(): Response<ResponseBody> = Response.success("".toResponseBody())
    }

    private class FakeUploadFileResolver(
        var lengthProvider: (String) -> Long = { 1024L },
    ) : UploadFileResolver {
        override fun resolve(mediaId: String, contentUri: String, isVideo: Boolean): UploadFile {
            val length = lengthProvider(mediaId)
            return UploadFile(
                filename = "$mediaId.jpg",
                mimeType = "image/jpeg",
                source = object : UploadSource {
                    override val lengthBytes: Long = length
                    override fun openStream(offset: Long): InputStream = ByteArrayInputStream(ByteArray(0))
                },
            )
        }
    }

    private class FakeTusUploader(
        var handler: suspend (UploadQueueEntity, suspend (TusProgress) -> Unit) -> TusUploadResult = { entry, onProgress ->
            val url = entry.tusUploadUrl ?: "http://localhost/api/files/${entry.mediaId}"
            onProgress(TusProgress(url, entry.totalBytes, entry.totalBytes))
            TusUploadResult.Completed(url, entry.totalBytes)
        },
    ) : TusUploader {
        val uploadedEntries = mutableListOf<UploadQueueEntity>()

        override suspend fun upload(
            entry: UploadQueueEntity,
            file: UploadFile,
            onProgress: suspend (TusProgress) -> Unit,
        ): TusUploadResult {
            uploadedEntries += entry
            return handler(entry, onProgress)
        }
    }

    private fun localMedia(
        id: String = "local_1",
        bucketId: String = "cam",
        sizeBytes: Long = 1024L,
        blake3Hash: String? = null,
        autoBackupSuppressed: Boolean = false,
    ) = MediaEntity(
        id = id,
        localContentUri = "content://media/$id",
        bucketId = bucketId,
        bucketName = "Camera",
        sizeBytes = sizeBytes,
        blake3Hash = blake3Hash,
        autoBackupSuppressed = autoBackupSuppressed,
        syncStatus = SyncStatus.LOCAL_ONLY,
    )

    private fun queuedEntry(
        mediaId: String = "local_1",
        isManual: Boolean = false,
        blake3Hash: String? = null,
        totalBytes: Long = 1024L,
        bytesUploaded: Long = 0L,
        tusUploadUrl: String? = null,
        attempts: Int = 0,
        createdAtMs: Long = 0L,
        status: UploadStatus = UploadStatus.QUEUED,
    ) = UploadQueueEntity(
        mediaId = mediaId,
        localContentUri = "content://media/$mediaId",
        blake3Hash = blake3Hash,
        totalBytes = totalBytes,
        bytesUploaded = bytesUploaded,
        tusUploadUrl = tusUploadUrl,
        isManual = isManual,
        attempts = attempts,
        createdAtMs = createdAtMs,
        status = status,
    )

    private fun runner(
        isAuthenticated: () -> Boolean = { true },
        mediaRepo: FakeMediaRepository = FakeMediaRepository(),
        folders: FakeDeviceFolderRepository = FakeDeviceFolderRepository(
            listOf(DeviceFolderEntity("cam", "Camera", "DCIM/Camera/", backupEnabled = true)),
        ),
        queue: FakeUploadQueueStore = FakeUploadQueueStore(),
        prefs: FakeBackupPreferencesSource = FakeBackupPreferencesSource(),
        constraintsMatch: () -> Boolean = { true },
        coordinator: FakeMediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
        hasher: FakeBlake3Hasher = FakeBlake3Hasher(),
        api: FakePhotosApiService = FakePhotosApiService(),
        files: FakeUploadFileResolver = FakeUploadFileResolver(),
        tus: FakeTusUploader = FakeTusUploader(),
        uploadHistoryStore: UploadHistoryStore? = null,
    ): UploadQueueRunner = UploadQueueRunner(
        isAuthenticated = isAuthenticated,
        mediaRepository = mediaRepo,
        deviceFolderRepository = folders,
        uploadQueueStore = queue,
        backupPreferencesSource = prefs,
        constraintChecker = BackupConstraintChecker { constraintsMatch() },
        mediaRefreshCoordinator = coordinator,
        blake3Hasher = hasher,
        apiService = api,
        passTwoReconciler = PassTwoReconciler(mediaRepo, coordinator),
        uploadFileResolver = files,
        tusUploader = tus,
        dispatchers = dispatchers,
        nowMs = { 10_000L },
        uploadHistoryStore = uploadHistoryStore,
    )

    @Test
    fun `hashing then check-hashes hit reconciles via pass two and records DEDUPLICATED history`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1"))
            upsert(MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY))
        }
        val queue = FakeUploadQueueStore().apply { put(queuedEntry("local_1", isManual = true)) }
        val history = FakeUploadHistoryStore()
        val api = FakePhotosApiService { hashes ->
            Response.success(CheckHashesResponseDto(hashes = mapOf(hashes.single() to listOf("c1"))))
        }
        val tus = FakeTusUploader()
        val coordinator = FakeMediaRefreshCoordinator()

        val outcome = runner(
            mediaRepo = mediaRepo,
            queue = queue,
            api = api,
            tus = tus,
            coordinator = coordinator,
            uploadHistoryStore = history,
        ).runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertTrue(tus.uploadedEntries.isEmpty())
        assertTrue(queue.rows.isEmpty())
        assertEquals(SyncStatus.SYNCED, mediaRepo.getById("cloud_c1")!!.syncStatus)
        assertNull(mediaRepo.getById("local_1"))
        assertEquals(0, coordinator.syncCalls)

        assertEquals(1, history.entries.size)
        val entry = history.entries.single()
        assertEquals("cloud_c1", entry.mediaId)
        assertEquals("c1", entry.cloudId)
        assertEquals("local_1.jpg", entry.fileName)
        assertEquals("Camera", entry.bucketName)
        assertEquals(UploadHistoryOutcome.DEDUPLICATED, entry.outcome)
        assertTrue(entry.isManual)
    }

    @Test
    fun `hashing then check-hashes miss runs TUS upload, persists fileName, marks UPLOADED_PENDING_SYNC, and syncs`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply { upsert(localMedia("local_1")) }
        val queue = FakeUploadQueueStore().apply { put(queuedEntry("local_1", isManual = true)) }
        val coordinator = FakeMediaRefreshCoordinator()
        val tus = FakeTusUploader()

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, coordinator = coordinator, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertEquals(1, tus.uploadedEntries.size)
        val row = queue.rows.getValue("local_1")
        assertEquals("local_1.jpg", row.fileName)
        assertEquals(UploadStatus.UPLOADED_PENDING_SYNC, row.status)
        assertEquals("http://localhost/api/files/local_1", row.tusUploadUrl)
        assertEquals(1024L, row.bytesUploaded)
        assertEquals("hash_content://media/local_1", mediaRepo.getById("local_1")!!.blake3Hash)
        // One sync right after the upload, then 5 backoff retries before giving up for this batch.
        assertEquals(6, coordinator.syncCalls)
    }

    @Test
    fun `post-upload sync keeps retrying until the uploaded file is reconciled`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply { upsert(localMedia("local_1")) }
        val queue = FakeUploadQueueStore().apply { put(queuedEntry("local_1")) }
        val coordinator = FakeMediaRefreshCoordinator().apply {
            onSync = {
                // The server only exposes the file once its metadata ingest commits.
                if (syncCalls == 2) queue.deleteByMediaIds(listOf("local_1"))
            }
        }

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, coordinator = coordinator)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertNull(queue.rows["local_1"])
        assertEquals(2, coordinator.syncCalls)
    }

    @Test
    fun `post-upload sync retries stop once this batch's uploads reconcile, not other pending rows`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1"))
            upsert(localMedia("local_old"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_1"))
            put(
                queuedEntry(
                    "local_old",
                    blake3Hash = "old_hash",
                    status = UploadStatus.UPLOADED_PENDING_SYNC,
                ),
            )
        }
        val coordinator = FakeMediaRefreshCoordinator().apply {
            onSync = {
                if (syncCalls == 2) queue.deleteByMediaIds(listOf("local_1"))
            }
        }

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, coordinator = coordinator)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertEquals(UploadStatus.UPLOADED_PENDING_SYNC, queue.rows.getValue("local_old").status)
        assertEquals(2, coordinator.syncCalls)
    }

    @Test
    fun `manual uploads drain before older auto uploads`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_auto"))
            upsert(localMedia("local_manual"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_auto", isManual = false, createdAtMs = 100L))
            put(queuedEntry("local_manual", isManual = true, createdAtMs = 200L))
        }
        val tus = FakeTusUploader()

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertEquals(listOf("local_manual", "local_auto"), tus.uploadedEntries.map { it.mediaId })
    }

    @Test
    fun `overrideAutoConstraints uploads eligible auto rows when auto backup is off or constraints unmet`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_eligible"))
            upsert(localMedia("local_suppressed", autoBackupSuppressed = true))
            upsert(localMedia("local_disabled_folder", bucketId = "shots"))
        }
        val folders = FakeDeviceFolderRepository(
            listOf(
                DeviceFolderEntity("cam", "Camera", "DCIM/Camera/", backupEnabled = true),
                DeviceFolderEntity("shots", "Screenshots", "Pictures/Screenshots/", backupEnabled = false),
            ),
        )
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_eligible", isManual = false))
            put(queuedEntry("local_suppressed", isManual = false))
            put(queuedEntry("local_disabled_folder", isManual = false))
        }
        val prefs = FakeBackupPreferencesSource(BackupPreferences(isAutoBackupEnabled = false))
        val tus = FakeTusUploader()

        val outcome = runner(
            mediaRepo = mediaRepo,
            folders = folders,
            queue = queue,
            prefs = prefs,
            constraintsMatch = { false },
            tus = tus,
        ).runBatch(overrideAutoConstraints = true)

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertEquals(listOf("local_eligible"), tus.uploadedEntries.map { it.mediaId })
        assertEquals(UploadStatus.UPLOADED_PENDING_SYNC, queue.rows.getValue("local_eligible").status)
        assertNull(queue.rows["local_suppressed"])
        assertNull(queue.rows["local_disabled_folder"])
    }

    @Test
    fun `hasPendingOrActiveMutation skips mutated item, drains others, and returns RETRY`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1"))
            upsert(localMedia("local_2"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_1"))
            put(queuedEntry("local_2"))
        }
        val coordinator = FakeMediaRefreshCoordinator().apply {
            mutating += "local_1"
        }
        val tus = FakeTusUploader()

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, coordinator = coordinator, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.RETRY, outcome)
        assertEquals(UploadStatus.QUEUED, queue.rows.getValue("local_1").status)
        assertEquals(UploadStatus.UPLOADED_PENDING_SYNC, queue.rows.getValue("local_2").status)
        assertEquals(listOf("local_2"), tus.uploadedEntries.map { it.mediaId })
    }

    @Test
    fun `mutation starting during hashing discards digest and reverts to QUEUED`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply { upsert(localMedia("local_1")) }
        val queue = FakeUploadQueueStore().apply { put(queuedEntry("local_1")) }
        val coordinator = FakeMediaRefreshCoordinator()
        val hasher = FakeBlake3Hasher {
            coordinator.mutating += "local_1"
            Blake3Digest("concurrent_hash", 1024L)
        }
        val tus = FakeTusUploader()

        val outcome = runner(
            mediaRepo = mediaRepo,
            queue = queue,
            coordinator = coordinator,
            hasher = hasher,
            tus = tus,
        ).runBatch()

        assertEquals(UploadBatchOutcome.RETRY, outcome)
        assertTrue(tus.uploadedEntries.isEmpty())
        assertNull(mediaRepo.getById("local_1")!!.blake3Hash)
        assertNull(queue.rows.getValue("local_1").blake3Hash)
        assertEquals(UploadStatus.QUEUED, queue.rows.getValue("local_1").status)
    }

    @Test
    fun `mutation starting during checkHashes prevents UPLOADING and reverts to QUEUED`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply { upsert(localMedia("local_1")) }
        val queue = FakeUploadQueueStore().apply { put(queuedEntry("local_1")) }
        val coordinator = FakeMediaRefreshCoordinator()
        val api = FakePhotosApiService {
            coordinator.mutating += "local_1"
            Response.success(CheckHashesResponseDto())
        }
        val tus = FakeTusUploader()

        val outcome = runner(
            mediaRepo = mediaRepo,
            queue = queue,
            coordinator = coordinator,
            api = api,
            tus = tus,
        ).runBatch()

        assertEquals(UploadBatchOutcome.RETRY, outcome)
        assertTrue(tus.uploadedEntries.isEmpty())
        assertEquals(UploadStatus.QUEUED, queue.rows.getValue("local_1").status)
    }

    @Test
    fun `manual item blocked by mutation keeps RETRY precedence over unmet auto constraints`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_manual"))
            upsert(localMedia("local_auto"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_manual", isManual = true))
            put(queuedEntry("local_auto", isManual = false))
        }
        val coordinator = FakeMediaRefreshCoordinator().apply {
            mutating += "local_manual"
        }

        val outcome = runner(
            mediaRepo = mediaRepo,
            queue = queue,
            constraintsMatch = { false },
            coordinator = coordinator,
        ).runBatch()

        assertEquals(UploadBatchOutcome.RETRY, outcome)
        assertEquals(UploadStatus.QUEUED, queue.rows.getValue("local_manual").status)
        assertEquals(UploadStatus.QUEUED, queue.rows.getValue("local_auto").status)
    }

    @Test
    fun `stale hash or size mismatch resets tusUploadUrl and bytesUploaded and re-hashes`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1", sizeBytes = 2048L, blake3Hash = null))
        }
        val queue = FakeUploadQueueStore().apply {
            put(
                queuedEntry(
                    mediaId = "local_1",
                    blake3Hash = "old_hash",
                    totalBytes = 1024L,
                    bytesUploaded = 512L,
                    tusUploadUrl = "http://localhost/api/files/old",
                ),
            )
        }
        val hasher = FakeBlake3Hasher { Blake3Digest("new_hash", 2048L) }
        val tus = FakeTusUploader()

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, hasher = hasher, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertEquals(listOf("content://media/local_1"), hasher.calls)
        val passedToTus = tus.uploadedEntries.single()
        assertNull(passedToTus.tusUploadUrl)
        assertEquals(0L, passedToTus.bytesUploaded)
        assertEquals("new_hash", passedToTus.blake3Hash)
        assertEquals(2048L, passedToTus.totalBytes)
    }

    @Test
    fun `valid existing hash skips hashing and resumes existing TUS session`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1", sizeBytes = 1024L, blake3Hash = "existing_hash"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(
                queuedEntry(
                    mediaId = "local_1",
                    blake3Hash = "existing_hash",
                    totalBytes = 1024L,
                    bytesUploaded = 512L,
                    tusUploadUrl = "http://localhost/api/files/resume-1",
                ),
            )
        }
        val hasher = FakeBlake3Hasher()
        val tus = FakeTusUploader()

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, hasher = hasher, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertTrue(hasher.calls.isEmpty())
        val passedToTus = tus.uploadedEntries.single()
        assertEquals("http://localhost/api/files/resume-1", passedToTus.tusUploadUrl)
        assertEquals(512L, passedToTus.bytesUploaded)
    }

    @Test
    fun `matching hash resumes TUS even when MediaStore size differs from stream length`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1", sizeBytes = 1000L, blake3Hash = "existing_hash"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(
                queuedEntry(
                    mediaId = "local_1",
                    blake3Hash = "existing_hash",
                    totalBytes = 1024L,
                    bytesUploaded = 512L,
                    tusUploadUrl = "http://localhost/api/files/resume-1",
                ),
            )
        }
        val hasher = FakeBlake3Hasher()
        val tus = FakeTusUploader()

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, hasher = hasher, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertTrue(hasher.calls.isEmpty())
        val passedToTus = tus.uploadedEntries.single()
        assertEquals("http://localhost/api/files/resume-1", passedToTus.tusUploadUrl)
        assertEquals(512L, passedToTus.bytesUploaded)
    }

    @Test
    fun `on-disk size change resets TUS session and re-hashes even if MediaStore has not rescanned`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1", sizeBytes = 1024L, blake3Hash = "stale_hash"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(
                queuedEntry(
                    mediaId = "local_1",
                    blake3Hash = "stale_hash",
                    totalBytes = 1024L,
                    bytesUploaded = 512L,
                    tusUploadUrl = "http://localhost/api/files/old",
                ),
            )
        }
        val files = FakeUploadFileResolver { 2048L }
        val hasher = FakeBlake3Hasher { Blake3Digest("new_hash", 2048L) }
        val tus = FakeTusUploader()

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, hasher = hasher, files = files, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertEquals(listOf("content://media/local_1"), hasher.calls)
        val passedToTus = tus.uploadedEntries.single()
        assertNull(passedToTus.tusUploadUrl)
        assertEquals(0L, passedToTus.bytesUploaded)
        assertEquals("new_hash", passedToTus.blake3Hash)
        assertEquals(2048L, passedToTus.totalBytes)
    }

    @Test
    fun `folder backupEnabled false deletes auto row but keeps manual upload`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_auto", bucketId = "shots"))
            upsert(localMedia("local_manual", bucketId = "shots"))
        }
        val folders = FakeDeviceFolderRepository(
            listOf(DeviceFolderEntity("shots", "Screenshots", "Pictures/Screenshots/", backupEnabled = false)),
        )
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_auto", isManual = false))
            put(queuedEntry("local_manual", isManual = true))
        }
        val tus = FakeTusUploader()

        val outcome = runner(mediaRepo = mediaRepo, folders = folders, queue = queue, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertNull(queue.rows["local_auto"])
        assertEquals(UploadStatus.UPLOADED_PENDING_SYNC, queue.rows.getValue("local_manual").status)
    }

    @Test
    fun `constraint mismatch on auto item breaks batch and returns CONSTRAINTS_UNMET without deleting row`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_manual"))
            upsert(localMedia("local_auto"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_manual", isManual = true))
            put(queuedEntry("local_auto", isManual = false))
        }
        val tus = FakeTusUploader()

        val outcome = runner(
            mediaRepo = mediaRepo,
            queue = queue,
            constraintsMatch = { false },
            tus = tus,
        ).runBatch()

        assertEquals(UploadBatchOutcome.CONSTRAINTS_UNMET, outcome)
        assertEquals(listOf("local_manual"), tus.uploadedEntries.map { it.mediaId })
        assertEquals(UploadStatus.UPLOADED_PENDING_SYNC, queue.rows.getValue("local_manual").status)
        assertEquals(UploadStatus.QUEUED, queue.rows.getValue("local_auto").status)
    }

    @Test
    fun `transient IOException increments attempts, breaks batch, and returns RETRY`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1"))
            upsert(localMedia("local_2"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_1", attempts = 0))
            put(queuedEntry("local_2", attempts = 0))
        }
        val tus = FakeTusUploader { _, _ -> throw IOException("connection reset") }

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.RETRY, outcome)
        assertEquals(listOf("local_1"), tus.uploadedEntries.map { it.mediaId })
        val first = queue.rows.getValue("local_1")
        assertEquals(UploadStatus.QUEUED, first.status)
        assertEquals(1, first.attempts)
        assertEquals("connection reset", first.lastError)
        assertEquals(0, queue.rows.getValue("local_2").attempts)
    }

    @Test
    fun `http 401 is treated as transient retry rather than permanently failing the item`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply { upsert(localMedia("local_1")) }
        val queue = FakeUploadQueueStore().apply { put(queuedEntry("local_1")) }
        val tus = FakeTusUploader { _, _ -> throw TusUploadException("TUS create failed: HTTP 401", httpCode = 401) }

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.RETRY, outcome)
        val row = queue.rows.getValue("local_1")
        assertEquals(UploadStatus.QUEUED, row.status)
        assertEquals(1, row.attempts)
    }

    @Test
    fun `transient failure reaching MAX_ATTEMPTS marks row FAILED`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply { upsert(localMedia("local_1")) }
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_1", attempts = UploadQueueRunner.MAX_ATTEMPTS - 1))
        }
        val tus = FakeTusUploader { _, _ -> throw TusUploadException("server error", httpCode = 503) }

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.RETRY, outcome)
        val row = queue.rows.getValue("local_1")
        assertEquals(UploadStatus.FAILED, row.status)
        assertEquals(UploadQueueRunner.MAX_ATTEMPTS, row.attempts)
    }

    @Test
    fun `permanent 4xx error marks item FAILED and continues draining queue`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_bad"))
            upsert(localMedia("local_good"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_bad"))
            put(queuedEntry("local_good"))
        }
        val tus = FakeTusUploader { entry, onProgress ->
            if (entry.mediaId == "local_bad") {
                throw TusUploadException("TUS create failed: HTTP 415", httpCode = 415)
            }
            val url = "http://localhost/api/files/${entry.mediaId}"
            onProgress(TusProgress(url, entry.totalBytes, entry.totalBytes))
            TusUploadResult.Completed(url, entry.totalBytes)
        }

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertEquals(UploadStatus.FAILED, queue.rows.getValue("local_bad").status)
        assertEquals("TUS create failed: HTTP 415", queue.rows.getValue("local_bad").lastError)
        assertEquals(UploadStatus.UPLOADED_PENDING_SYNC, queue.rows.getValue("local_good").status)
    }

    @Test
    fun `FileNotFoundException, SecurityException, and empty files delete stale queue rows and continue`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_missing"))
            upsert(localMedia("local_denied"))
            upsert(localMedia("local_empty"))
            upsert(localMedia("local_good"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_missing"))
            put(queuedEntry("local_denied"))
            put(queuedEntry("local_empty"))
            put(queuedEntry("local_good"))
        }
        val hasher = FakeBlake3Hasher { uri ->
            when {
                uri.endsWith("local_missing") -> throw FileNotFoundException("gone")
                uri.endsWith("local_denied") -> throw SecurityException("revoked")
                uri.endsWith("local_empty") -> Blake3Digest("empty", 0L)
                else -> Blake3Digest("hash_$uri", 1024L)
            }
        }

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, hasher = hasher)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertNull(queue.rows["local_missing"])
        assertNull(queue.rows["local_denied"])
        assertNull(queue.rows["local_empty"])
        assertEquals(UploadStatus.UPLOADED_PENDING_SYNC, queue.rows.getValue("local_good").status)
    }

    @Test
    fun `interrupted HASHING or UPLOADING rows are recovered to QUEUED on batch start`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply { upsert(localMedia("local_1")) }
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_1", status = UploadStatus.UPLOADING, blake3Hash = "hash_content://media/local_1"))
        }

        val outcome = runner(mediaRepo = mediaRepo, queue = queue)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertEquals(UploadStatus.UPLOADED_PENDING_SYNC, queue.rows.getValue("local_1").status)
    }

    @Test
    fun `drains items queued while post-upload sync is running`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1"))
            upsert(localMedia("local_2"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(queuedEntry("local_1"))
        }
        val tus = FakeTusUploader()
        val coordinator = FakeMediaRefreshCoordinator().apply {
            var enqueuedDuringSync = false
            onSync = {
                if (!enqueuedDuringSync) {
                    enqueuedDuringSync = true
                    queue.put(queuedEntry("local_2", createdAtMs = 500L))
                }
                // Reconcile like the real sync, so the post-upload retries do not run.
                queue.deleteByMediaIds(
                    queue.getByStatus(UploadStatus.UPLOADED_PENDING_SYNC).map { it.mediaId },
                )
            }
        }

        val outcome = runner(mediaRepo = mediaRepo, queue = queue, coordinator = coordinator, tus = tus)
            .runBatch()

        assertEquals(UploadBatchOutcome.SUCCESS, outcome)
        assertEquals(listOf("local_1", "local_2"), tus.uploadedEntries.map { it.mediaId })
        assertTrue(queue.rows.isEmpty())
        assertEquals(2, coordinator.syncCalls)
    }

    @Test
    fun `cancellation mid-upload reverts active row back to QUEUED`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply { upsert(localMedia("local_1")) }
        val queue = FakeUploadQueueStore().apply { put(queuedEntry("local_1")) }
        val started = CompletableDeferred<Unit>()
        val tus = FakeTusUploader { _, _ ->
            started.complete(Unit)
            awaitCancellation()
        }
        val r = runner(mediaRepo = mediaRepo, queue = queue, tus = tus)

        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                r.runBatch()
            } catch (_: CancellationException) {
                // Expected
            }
        }
        started.await()
        assertEquals(UploadStatus.UPLOADING, queue.rows.getValue("local_1").status)

        job.cancel()
        advanceUntilIdle()

        assertEquals(UploadStatus.QUEUED, queue.rows.getValue("local_1").status)
    }

    @Test
    fun `cancellation during sign-out does not resurrect cleared queue rows`() = runTest(testDispatcher) {
        var authenticated = true
        val mediaRepo = FakeMediaRepository().apply { upsert(localMedia("local_1")) }
        val queue = FakeUploadQueueStore().apply { put(queuedEntry("local_1")) }
        val started = CompletableDeferred<Unit>()
        val tus = FakeTusUploader { _, _ ->
            started.complete(Unit)
            awaitCancellation()
        }
        val r = runner(
            isAuthenticated = { authenticated },
            mediaRepo = mediaRepo,
            queue = queue,
            tus = tus,
        )

        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                r.runBatch()
            } catch (_: CancellationException) {
                // Expected
            }
        }
        started.await()

        authenticated = false
        job.cancel()
        r.awaitIdle()
        queue.clearAll()
        advanceUntilIdle()

        assertTrue(queue.rows.isEmpty())
    }
}
