package dev.ruurd.photos.features.backup

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadHistoryEntity
import dev.ruurd.photos.core.database.entity.UploadHistoryOutcome
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.discovery.LanScanEvent
import dev.ruurd.photos.data.datasource.local.LocalMediaInfoSource
import dev.ruurd.photos.domain.model.AuthState
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.User
import dev.ruurd.photos.domain.repository.AuthRepository
import dev.ruurd.photos.domain.repository.BackupWorkConstraints
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.UploadWorkPolicy
import dev.ruurd.photos.domain.repository.UploadWorkState
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeUploadHistoryStore
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

@OptIn(ExperimentalCoroutinesApi::class)
class UploadActivityViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private class FakeAuthRepository : AuthRepository {
        override val authState: StateFlow<AuthState> = MutableStateFlow(AuthState.Unauthenticated)
        override val isSessionActive: StateFlow<Boolean> = MutableStateFlow(true)
        override val serverUrl: StateFlow<String> = MutableStateFlow("http://localhost:5272")

        override suspend fun setServerUrl(url: String) = Unit
        override suspend fun testServerConnection(url: String): Result<Unit> = Result.success(Unit)
        override fun scanLocalServers(prioritizedHost: String?): Flow<LanScanEvent> = emptyFlow()
        override suspend fun login(email: String, password: String): Result<User> = Result.failure(UnsupportedOperationException())

        override suspend fun logout(): Result<Unit> = Result.success(Unit)
        override suspend fun fetchCurrentUser(): Result<User> = Result.failure(UnsupportedOperationException())
    }

    private class FakePreferences : BackupPreferencesSource {
        override val preferences: StateFlow<BackupPreferences> = MutableStateFlow(BackupPreferences())
        override suspend fun setAutoBackupEnabled(enabled: Boolean) = Unit
        override suspend fun setWifiOnly(enabled: Boolean) = Unit
        override suspend fun setWhileChargingOnly(enabled: Boolean) = Unit
        override suspend fun setAllowRoaming(enabled: Boolean) = Unit
    }

    private class FakeScheduler : BackupWorkScheduler {
        var enqueueCount = 0

        override suspend fun currentUploadWorkState(): UploadWorkState = UploadWorkState.NONE
        override suspend fun enqueueUpload(
            policy: UploadWorkPolicy,
            constraints: BackupWorkConstraints,
            foregroundManual: Boolean,
            overrideAutoConstraints: Boolean,
        ) {
            enqueueCount++
        }

        override fun ensureLocalScanScheduled() = Unit
        override suspend fun cancelAllWork() = Unit
    }

    private class FakeLocalMediaInfo(
        private val displayNames: Map<String, String> = emptyMap(),
    ) : LocalMediaInfoSource {
        val queriedUris = mutableListOf<String>()

        override suspend fun read(contentUri: String, isVideo: Boolean): LocalMediaInfo? = null

        override suspend fun readDisplayName(contentUri: String): String? {
            queriedUris += contentUri
            return displayNames[contentUri]
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `aggregates active, failed, and history items and resolves missing filenames`() = testScope.runTest {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(
                MediaEntity(
                    id = "local_1",
                    localContentUri = "content://media/1",
                    bucketName = "Camera",
                    isVideo = false,
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            )
            upsert(
                MediaEntity(
                    id = "local_2",
                    localContentUri = "content://media/2",
                    bucketName = "Screenshots",
                    isVideo = true,
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            )
            upsert(
                MediaEntity(
                    id = "local_3",
                    localContentUri = "content://media/3",
                    bucketName = "Camera",
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            )
        }
        val queue = FakeUploadQueueStore(mediaRepo.items::get).apply {
            put(
                UploadQueueEntity(
                    mediaId = "local_1",
                    localContentUri = "content://media/1",
                    fileName = "IMG_001.jpg",
                    totalBytes = 1000L,
                    bytesUploaded = 500L,
                    status = UploadStatus.UPLOADING,
                ),
            )
            put(
                UploadQueueEntity(
                    mediaId = "local_2",
                    localContentUri = "content://media/2",
                    fileName = null,
                    totalBytes = 2000L,
                    status = UploadStatus.QUEUED,
                ),
            )
            put(
                UploadQueueEntity(
                    mediaId = "local_3",
                    localContentUri = "content://media/3",
                    fileName = "IMG_003.jpg",
                    totalBytes = 3000L,
                    attempts = 2,
                    status = UploadStatus.FAILED,
                    lastError = "TUS create failed: HTTP 415",
                ),
            )
        }
        val history = FakeUploadHistoryStore().apply {
            record(
                UploadHistoryEntity(
                    mediaId = "cloud_c1",
                    cloudId = "c1",
                    fileName = "DONE.jpg",
                    bucketName = "Camera",
                    sizeBytes = 4096L,
                    outcome = UploadHistoryOutcome.UPLOADED,
                    completedAtMs = 99_000L,
                ),
            )
        }
        val localInfo = FakeLocalMediaInfo(
            displayNames = mapOf("content://media/2" to "Screen_2026.mp4"),
        )
        val viewModel = UploadActivityViewModel(
            authRepository = FakeAuthRepository(),
            uploadQueueStore = queue,
            uploadHistoryStore = history,
            localMediaInfoSource = localInfo,
            enqueueBackupUseCase = EnqueueBackupUseCase(mediaRepo, queue, FakePreferences(), FakeScheduler()),
            dispatchers = dispatchers,
            nowMs = { 100_000L },
        )

        val collectJob = launch { viewModel.uiState.collect {} }
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertEquals(2, state.activeItems.size)
        assertEquals("IMG_001.jpg", state.activeItems[0].fileName)
        assertEquals(0.5f, state.activeItems[0].progress)
        // Missing fileName on QUEUED row was resolved from LocalMediaInfoSource.
        assertEquals("Screen_2026.mp4", state.activeItems[1].fileName)
        assertTrue(state.activeItems[1].isVideo)
        assertEquals(listOf("content://media/2"), localInfo.queriedUris)

        assertEquals(1, state.activeInFlightCount)
        assertEquals(1, state.queuedCount)
        assertEquals(500L, state.activeUploadedBytes)
        assertEquals(3000L, state.activeTotalBytes)

        assertEquals(1, state.failedItems.size)
        assertEquals("Unsupported media format", state.failedItems[0].errorSummary)
        assertEquals("TUS create failed: HTTP 415", state.failedItems[0].rawError)

        assertEquals(1, state.historyItems.size)
        assertEquals("DONE.jpg", state.historyItems[0].fileName)
        assertEquals("Backed up", state.historyItems[0].outcomeLabel)
        assertEquals("Just now", state.historyItems[0].completedAtLabel)

        collectJob.cancel()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `filter, retry, dismiss, and history deletion actions update state`() = testScope.runTest {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(MediaEntity(id = "local_1", localContentUri = "content://media/1", syncStatus = SyncStatus.LOCAL_ONLY))
            upsert(MediaEntity(id = "local_2", localContentUri = "content://media/2", syncStatus = SyncStatus.LOCAL_ONLY))
        }
        val queue = FakeUploadQueueStore(mediaRepo.items::get).apply {
            put(
                UploadQueueEntity(
                    mediaId = "local_1",
                    localContentUri = "content://media/1",
                    fileName = "one.jpg",
                    status = UploadStatus.FAILED,
                    lastError = "timeout",
                ),
            )
            put(
                UploadQueueEntity(
                    mediaId = "local_2",
                    localContentUri = "content://media/2",
                    fileName = "two.jpg",
                    status = UploadStatus.FAILED,
                    isManual = false,
                    lastError = "HTTP 415",
                ),
            )
        }
        val history = FakeUploadHistoryStore().apply {
            recordAll(
                listOf(
                    UploadHistoryEntity(mediaId = "c1", fileName = "h1.jpg", completedAtMs = 100L),
                    UploadHistoryEntity(mediaId = "c2", fileName = "h2.jpg", completedAtMs = 200L),
                ),
            )
        }
        val scheduler = FakeScheduler()
        val viewModel = UploadActivityViewModel(
            authRepository = FakeAuthRepository(),
            uploadQueueStore = queue,
            uploadHistoryStore = history,
            localMediaInfoSource = FakeLocalMediaInfo(),
            enqueueBackupUseCase = EnqueueBackupUseCase(mediaRepo, queue, FakePreferences(), scheduler),
            dispatchers = dispatchers,
        )

        val collectJob = launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.selectFilter(UploadActivityFilter.FAILED)
        runCurrent()
        assertEquals(UploadActivityFilter.FAILED, viewModel.uiState.value.selectedFilter)

        viewModel.retryItem("local_1")
        runCurrent()
        assertEquals(UploadStatus.QUEUED, queue.rows.getValue("local_1").status)
        assertEquals(1, scheduler.enqueueCount)

        viewModel.dismissQueueItem("local_2")
        runCurrent()
        assertNull(queue.rows["local_2"])
        assertTrue(mediaRepo.getById("local_2")!!.autoBackupSuppressed)

        val firstHistoryId = viewModel.uiState.value.historyItems.first().historyId
        viewModel.deleteHistoryItem(firstHistoryId)
        runCurrent()
        assertEquals(1, viewModel.uiState.value.historyItems.size)

        viewModel.clearHistory()
        runCurrent()
        assertTrue(viewModel.uiState.value.historyItems.isEmpty())

        collectJob.cancel()
        viewModel.viewModelScope.cancel()
    }
}
