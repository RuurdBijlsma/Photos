package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.domain.repository.BackupNetworkType
import dev.ruurd.photos.domain.repository.BackupWorkConstraints
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.UploadWorkPolicy
import dev.ruurd.photos.domain.repository.UploadWorkState
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeUploadQueueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnqueueBackupUseCaseTest {

    private class FakeBackupPreferencesSource(
        initial: BackupPreferences = BackupPreferences(isAutoBackupEnabled = true),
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

    private class FakeBackupWorkScheduler(
        var uploadState: UploadWorkState = UploadWorkState.NONE,
        var pendingAutoSuccessor: Boolean = false,
    ) : BackupWorkScheduler {
        data class EnqueuedCall(
            val policy: UploadWorkPolicy,
            val constraints: BackupWorkConstraints,
            val foregroundManual: Boolean,
            val overrideAutoConstraints: Boolean,
        )

        val enqueuedCalls = mutableListOf<EnqueuedCall>()
        var localScanScheduledCount = 0
        var cancelAllCalls = 0

        override suspend fun currentUploadWorkState(): UploadWorkState = uploadState

        override suspend fun hasPendingAutoUploadSuccessor(): Boolean = pendingAutoSuccessor

        override suspend fun enqueueUpload(
            policy: UploadWorkPolicy,
            constraints: BackupWorkConstraints,
            foregroundManual: Boolean,
            overrideAutoConstraints: Boolean,
        ) {
            enqueuedCalls += EnqueuedCall(
                policy = policy,
                constraints = constraints,
                foregroundManual = foregroundManual,
                overrideAutoConstraints = overrideAutoConstraints,
            )
        }

        override fun ensureLocalScanScheduled() {
            localScanScheduledCount++
        }

        override suspend fun cancelAllWork() {
            cancelAllCalls++
        }
    }

    private fun localMedia(
        id: String,
        bucketId: String = "cam",
        autoBackupSuppressed: Boolean = false,
        syncStatus: SyncStatus = SyncStatus.LOCAL_ONLY,
        sortTimestamp: Long = 0L,
    ) = MediaEntity(
        id = id,
        localContentUri = if (syncStatus == SyncStatus.CLOUD_ONLY) null else "content://media/$id",
        cloudId = if (syncStatus == SyncStatus.LOCAL_ONLY) null else "cloud_$id",
        bucketId = bucketId,
        sizeBytes = 2048L,
        sortTimestamp = sortTimestamp,
        autoBackupSuppressed = autoBackupSuppressed,
        syncStatus = syncStatus,
    )

    @Test
    fun `constraint mapping maps wifiOnly, charging, and roaming accurately`() {
        assertEquals(
            BackupWorkConstraints(BackupNetworkType.UNMETERED, requiresCharging = true),
            BackupPreferences(
                wifiOnly = true,
                whileChargingOnly = true,
                allowRoaming = true,
            ).toBackupWorkConstraints(),
        )
        assertEquals(
            BackupWorkConstraints(BackupNetworkType.NOT_ROAMING, requiresCharging = false),
            BackupPreferences(
                wifiOnly = false,
                whileChargingOnly = false,
                allowRoaming = false,
            ).toBackupWorkConstraints(),
        )
        assertEquals(
            BackupWorkConstraints(BackupNetworkType.CONNECTED, requiresCharging = false),
            BackupPreferences(
                wifiOnly = false,
                whileChargingOnly = false,
                allowRoaming = true,
            ).toBackupWorkConstraints(),
        )
    }

    @Test
    fun `auto backup skips when disabled globally`() = runTest {
        val mediaRepo = FakeMediaRepository().apply {
            folderBackupEnabled["cam"] = true
            upsert(localMedia("local_1"))
        }
        val queue = FakeUploadQueueStore()
        val prefs = FakeBackupPreferencesSource(BackupPreferences(isAutoBackupEnabled = false))
        val scheduler = FakeBackupWorkScheduler()

        EnqueueBackupUseCase(mediaRepo, queue, prefs, scheduler).enqueueAutoBackup()

        assertTrue(queue.rows.isEmpty())
        assertTrue(scheduler.enqueuedCalls.isEmpty())
    }

    @Test
    fun `auto backup respects autoBackupSuppressed and does not requeue failed rows`() = runTest {
        val mediaRepo = FakeMediaRepository().apply {
            folderBackupEnabled["cam"] = true
            folderBackupEnabled["shots"] = false
            upsert(localMedia("local_eligible"))
            upsert(localMedia("local_suppressed", autoBackupSuppressed = true))
            upsert(localMedia("local_disabled_folder", bucketId = "shots"))
            upsert(localMedia("local_failed"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(
                UploadQueueEntity(
                    mediaId = "local_failed",
                    localContentUri = "content://media/local_failed",
                    status = UploadStatus.FAILED,
                    lastError = "415 Unsupported Media Type",
                ),
            )
        }
        val prefs = FakeBackupPreferencesSource(
            BackupPreferences(
                isAutoBackupEnabled = true,
                wifiOnly = false,
                allowRoaming = false,
            ),
        )
        val scheduler = FakeBackupWorkScheduler()

        EnqueueBackupUseCase(mediaRepo, queue, prefs, scheduler, nowMs = { 1234L }).enqueueAutoBackup()

        assertEquals(setOf("local_eligible", "local_failed"), queue.rows.keys)
        val queued = queue.rows.getValue("local_eligible")
        assertEquals(UploadStatus.QUEUED, queued.status)
        assertFalse(queued.isManual)
        assertEquals(1234L, queued.createdAtMs)
        // Existing FAILED row must not be reset back to QUEUED by auto-backup.
        assertEquals(UploadStatus.FAILED, queue.rows.getValue("local_failed").status)

        assertEquals(1, scheduler.enqueuedCalls.size)
        assertEquals(UploadWorkPolicy.KEEP, scheduler.enqueuedCalls.single().policy)
        assertEquals(
            BackupWorkConstraints(BackupNetworkType.NOT_ROAMING, requiresCharging = false),
            scheduler.enqueuedCalls.single().constraints,
        )
        assertFalse(scheduler.enqueuedCalls.single().foregroundManual)
        assertFalse(scheduler.enqueuedCalls.single().overrideAutoConstraints)
    }

    @Test
    fun `auto backup appends successor when worker is RUNNING and preserves sort order`() = runTest {
        val mediaRepo = FakeMediaRepository().apply {
            folderBackupEnabled["cam"] = true
            upsert(localMedia("local_newer", sortTimestamp = 200L))
            upsert(localMedia("local_older", sortTimestamp = 100L))
        }
        val queue = FakeUploadQueueStore()
        val scheduler = FakeBackupWorkScheduler(uploadState = UploadWorkState.RUNNING)

        EnqueueBackupUseCase(
            mediaRepo,
            queue,
            FakeBackupPreferencesSource(),
            scheduler,
            nowMs = { 1000L },
        ).enqueueAutoBackup()

        assertEquals(1000L, queue.rows.getValue("local_older").createdAtMs)
        assertEquals(1001L, queue.rows.getValue("local_newer").createdAtMs)
        assertEquals(UploadWorkPolicy.APPEND_OR_REPLACE, scheduler.enqueuedCalls.single().policy)
        assertFalse(scheduler.enqueuedCalls.single().foregroundManual)
        assertFalse(scheduler.enqueuedCalls.single().overrideAutoConstraints)
    }

    @Test
    fun `enqueueManual clears autoBackupSuppressed and uses REPLACE when ENQUEUED or NONE`() = runTest {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1", bucketId = "shots", autoBackupSuppressed = true))
            upsert(localMedia("cloud_2", syncStatus = SyncStatus.CLOUD_ONLY))
        }
        val queue = FakeUploadQueueStore()
        val prefs = FakeBackupPreferencesSource()
        val scheduler = FakeBackupWorkScheduler(uploadState = UploadWorkState.ENQUEUED)

        EnqueueBackupUseCase(mediaRepo, queue, prefs, scheduler, nowMs = { 5000L })
            .enqueueManual(listOf("local_1", "cloud_2"))

        assertFalse(mediaRepo.getById("local_1")!!.autoBackupSuppressed)
        assertNull(queue.rows["cloud_2"])
        val entry = queue.rows.getValue("local_1")
        assertTrue(entry.isManual)
        assertEquals(UploadStatus.QUEUED, entry.status)

        val call = scheduler.enqueuedCalls.single()
        assertEquals(UploadWorkPolicy.REPLACE, call.policy)
        assertEquals(
            BackupWorkConstraints(BackupNetworkType.CONNECTED, requiresCharging = false),
            call.constraints,
        )
        assertTrue(call.foregroundManual)
        assertFalse(call.overrideAutoConstraints)
    }

    @Test
    fun `enqueueManual uses APPEND_OR_REPLACE when worker is already RUNNING without auto successor`() = runTest {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1"))
            upsert(localMedia("local_2"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(
                UploadQueueEntity(
                    mediaId = "local_1",
                    localContentUri = "content://media/local_1",
                    status = UploadStatus.UPLOADING,
                ),
            )
        }
        val scheduler = FakeBackupWorkScheduler(
            uploadState = UploadWorkState.RUNNING,
            pendingAutoSuccessor = false,
        )

        EnqueueBackupUseCase(mediaRepo, queue, FakeBackupPreferencesSource(), scheduler)
            .enqueueManual(listOf("local_1", "local_2"))

        // Active transfer must not be overwritten, while local_2 is queued as manual.
        assertEquals(UploadStatus.UPLOADING, queue.rows.getValue("local_1").status)
        assertEquals(UploadStatus.QUEUED, queue.rows.getValue("local_2").status)
        assertTrue(queue.rows.getValue("local_2").isManual)

        val call = scheduler.enqueuedCalls.single()
        assertEquals(UploadWorkPolicy.APPEND_OR_REPLACE, call.policy)
        assertTrue(call.foregroundManual)
        assertFalse(call.overrideAutoConstraints)
    }

    @Test
    fun `enqueueManual replaces chain when RUNNING worker has a pending auto successor`() = runTest {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_2"))
        }
        val queue = FakeUploadQueueStore()
        val scheduler = FakeBackupWorkScheduler(
            uploadState = UploadWorkState.RUNNING,
            pendingAutoSuccessor = true,
        )

        EnqueueBackupUseCase(mediaRepo, queue, FakeBackupPreferencesSource(), scheduler)
            .enqueueManual(listOf("local_2"))

        val call = scheduler.enqueuedCalls.single()
        assertEquals(UploadWorkPolicy.REPLACE, call.policy)
        assertEquals(
            BackupWorkConstraints(BackupNetworkType.CONNECTED, requiresCharging = false),
            call.constraints,
        )
        assertTrue(call.foregroundManual)
        assertFalse(call.overrideAutoConstraints)
    }

    @Test
    fun `backUpNow queues candidates with auto backup off and never resurrects suppressed rows`() = runTest {
        val mediaRepo = FakeMediaRepository().apply {
            folderBackupEnabled["cam"] = true
            upsert(localMedia("local_1"))
            upsert(localMedia("local_suppressed", autoBackupSuppressed = true))
        }
        val queue = FakeUploadQueueStore()
        val prefs = FakeBackupPreferencesSource(BackupPreferences(isAutoBackupEnabled = false))
        val scheduler = FakeBackupWorkScheduler()

        EnqueueBackupUseCase(mediaRepo, queue, prefs, scheduler).backUpNow()

        assertEquals(setOf("local_1"), queue.rows.keys)
        assertEquals(UploadStatus.QUEUED, queue.rows.getValue("local_1").status)
        assertTrue(mediaRepo.getById("local_suppressed")!!.autoBackupSuppressed)
        val call = scheduler.enqueuedCalls.single()
        assertEquals(UploadWorkPolicy.REPLACE, call.policy)
        assertEquals(
            BackupWorkConstraints(BackupNetworkType.CONNECTED, requiresCharging = false),
            call.constraints,
        )
        assertTrue(call.foregroundManual)
        assertTrue(call.overrideAutoConstraints)
    }

    @Test
    fun `retryFailed requeues failed rows and respects RUNNING vs ENQUEUED policy`() = runTest {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1", autoBackupSuppressed = true))
        }
        val queue = FakeUploadQueueStore().apply {
            put(
                UploadQueueEntity(
                    mediaId = "local_1",
                    localContentUri = "content://media/local_1",
                    status = UploadStatus.FAILED,
                    attempts = 5,
                    syncPassesSinceUpload = 5,
                    lastError = "timeout",
                    tusUploadUrl = "http://localhost/files/1",
                    bytesUploaded = 512L,
                ),
            )
        }
        val scheduler = FakeBackupWorkScheduler(uploadState = UploadWorkState.NONE)

        EnqueueBackupUseCase(mediaRepo, queue, FakeBackupPreferencesSource(), scheduler, nowMs = { 9000L })
            .retryFailed()

        assertFalse(mediaRepo.getById("local_1")!!.autoBackupSuppressed)
        val retried = queue.rows.getValue("local_1")
        assertEquals(UploadStatus.QUEUED, retried.status)
        assertEquals(0, retried.attempts)
        assertEquals(0, retried.syncPassesSinceUpload)
        assertNull(retried.lastError)
        assertEquals("http://localhost/files/1", retried.tusUploadUrl)
        assertEquals(512L, retried.bytesUploaded)
        assertEquals(9000L, retried.updatedAtMs)
        assertEquals(UploadWorkPolicy.REPLACE, scheduler.enqueuedCalls.single().policy)
        assertTrue(scheduler.enqueuedCalls.single().overrideAutoConstraints)
    }

    @Test
    fun `retryItem requeues a single failed entry as manual and clears suppression`() = runTest {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("local_1", autoBackupSuppressed = true))
            upsert(localMedia("local_2"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(
                UploadQueueEntity(
                    mediaId = "local_1",
                    localContentUri = "content://media/local_1",
                    status = UploadStatus.FAILED,
                    isManual = false,
                    attempts = 3,
                    lastError = "timeout",
                ),
            )
            put(
                UploadQueueEntity(
                    mediaId = "local_2",
                    localContentUri = "content://media/local_2",
                    status = UploadStatus.FAILED,
                    lastError = "HTTP 415",
                ),
            )
        }
        val scheduler = FakeBackupWorkScheduler()

        EnqueueBackupUseCase(mediaRepo, queue, FakeBackupPreferencesSource(), scheduler, nowMs = { 7000L })
            .retryItem("local_1")

        assertFalse(mediaRepo.getById("local_1")!!.autoBackupSuppressed)
        val retried = queue.rows.getValue("local_1")
        assertEquals(UploadStatus.QUEUED, retried.status)
        assertTrue(retried.isManual)
        assertEquals(0, retried.attempts)
        assertNull(retried.lastError)
        assertEquals(7000L, retried.updatedAtMs)
        // Other failed items stay untouched.
        assertEquals(UploadStatus.FAILED, queue.rows.getValue("local_2").status)
        assertEquals(1, scheduler.enqueuedCalls.size)
    }

    @Test
    fun `dismissQueueItem deletes failed or queued rows, suppresses auto items, and spares active transfers`() = runTest {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(localMedia("auto_failed"))
            upsert(localMedia("manual_failed"))
            upsert(localMedia("active_uploading"))
        }
        val queue = FakeUploadQueueStore().apply {
            put(
                UploadQueueEntity(
                    mediaId = "auto_failed",
                    localContentUri = "content://media/auto_failed",
                    status = UploadStatus.FAILED,
                    isManual = false,
                ),
            )
            put(
                UploadQueueEntity(
                    mediaId = "manual_failed",
                    localContentUri = "content://media/manual_failed",
                    status = UploadStatus.FAILED,
                    isManual = true,
                ),
            )
            put(
                UploadQueueEntity(
                    mediaId = "active_uploading",
                    localContentUri = "content://media/active_uploading",
                    status = UploadStatus.UPLOADING,
                    isManual = false,
                ),
            )
        }
        val useCase = EnqueueBackupUseCase(mediaRepo, queue, FakeBackupPreferencesSource(), FakeBackupWorkScheduler())

        useCase.dismissQueueItem("auto_failed")
        useCase.dismissQueueItem("manual_failed")
        useCase.dismissQueueItem("active_uploading")

        assertNull(queue.rows["auto_failed"])
        assertTrue(mediaRepo.getById("auto_failed")!!.autoBackupSuppressed)

        assertNull(queue.rows["manual_failed"])
        assertFalse(mediaRepo.getById("manual_failed")!!.autoBackupSuppressed)

        assertEquals(UploadStatus.UPLOADING, queue.rows.getValue("active_uploading").status)
    }
}
