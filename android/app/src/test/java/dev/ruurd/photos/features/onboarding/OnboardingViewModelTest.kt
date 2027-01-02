package dev.ruurd.photos.features.onboarding

import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.domain.repository.BackupWorkConstraints
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.UploadWorkPolicy
import dev.ruurd.photos.domain.repository.UploadWorkState
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeUploadQueueStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeBackupPreferencesSource(
        initial: BackupPreferences = BackupPreferences(),
    ) : BackupPreferencesSource {
        private val state = MutableStateFlow(initial)
        override val preferences: StateFlow<BackupPreferences> = state

        override suspend fun current(): BackupPreferences = state.value
        override suspend fun setAutoBackupEnabled(enabled: Boolean) {
            state.value = state.value.copy(isAutoBackupEnabled = enabled)
        }

        override suspend fun setWifiOnly(enabled: Boolean) {
            state.value = state.value.copy(wifiOnly = enabled)
        }

        override suspend fun setWhileChargingOnly(enabled: Boolean) {
            state.value = state.value.copy(whileChargingOnly = enabled)
        }

        override suspend fun setAllowRoaming(enabled: Boolean) {
            state.value = state.value.copy(allowRoaming = enabled)
        }
    }

    private class RecordingScheduler : BackupWorkScheduler {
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

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `turning backup on in onboarding persists preference and queues auto backup`() = runTest(testDispatcher) {
        val preferencesSource = FakeBackupPreferencesSource()
        val mediaRepository = FakeMediaRepository().apply {
            folderBackupEnabled["cam"] = true
            upsert(
                MediaEntity(
                    id = "local_1",
                    localContentUri = "content://media/local_1",
                    bucketId = "cam",
                    sizeBytes = 1024L,
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            )
        }
        val queue = FakeUploadQueueStore()
        val scheduler = RecordingScheduler()
        val viewModel = OnboardingViewModel(
            backupPreferencesSource = preferencesSource,
            enqueueBackupUseCase = EnqueueBackupUseCase(
                mediaRepository = mediaRepository,
                uploadQueueStore = queue,
                backupPreferencesSource = preferencesSource,
                backupWorkScheduler = scheduler,
            ),
        )

        viewModel.setAutoBackupEnabled(true)
        viewModel.setWifiOnly(false)
        viewModel.setWhileChargingOnly(true)
        advanceUntilIdle()

        val prefs = preferencesSource.preferences.value
        assertTrue(prefs.isAutoBackupEnabled)
        assertFalse(prefs.wifiOnly)
        assertTrue(prefs.whileChargingOnly)
        assertEquals(1, scheduler.enqueueCount)
        assertEquals(setOf("local_1"), queue.rows.keys)
    }

    @Test
    fun `leaving backup off makes no upload work`() = runTest(testDispatcher) {
        val preferencesSource = FakeBackupPreferencesSource()
        val scheduler = RecordingScheduler()
        val viewModel = OnboardingViewModel(
            backupPreferencesSource = preferencesSource,
            enqueueBackupUseCase = EnqueueBackupUseCase(
                mediaRepository = FakeMediaRepository(),
                uploadQueueStore = FakeUploadQueueStore(),
                backupPreferencesSource = preferencesSource,
                backupWorkScheduler = scheduler,
            ),
        )

        viewModel.setAutoBackupEnabled(false)
        advanceUntilIdle()

        assertFalse(preferencesSource.preferences.value.isAutoBackupEnabled)
        assertEquals(0, scheduler.enqueueCount)
    }
}
