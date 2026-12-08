package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.AlbumEntity
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.PendingAlbumAdditionEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.dto.AddMediaToAlbumRequestDto
import dev.ruurd.photos.data.repository.AlbumRepositoryImpl
import dev.ruurd.photos.domain.repository.BackupWorkConstraints
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.UploadWorkPolicy
import dev.ruurd.photos.domain.repository.UploadWorkState
import dev.ruurd.photos.testing.FakeAlbumDao
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakePendingAlbumStore
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.StubPhotosApiService
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PendingAlbumFlusherTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private class FakeApi : StubPhotosApiService() {
        val addCalls = mutableListOf<Pair<String, List<String>>>()
        val removeCalls = mutableListOf<Pair<String, String>>()
        var addHandler: suspend (String, List<String>) -> Response<Unit> = { _, _ ->
            Response.success(Unit)
        }

        override suspend fun addMediaToAlbum(
            albumId: String,
            request: AddMediaToAlbumRequestDto,
        ): Response<Unit> {
            addCalls += albumId to request.mediaItemIds
            return addHandler(albumId, request.mediaItemIds)
        }

        override suspend fun removeMediaFromAlbum(
            albumId: String,
            mediaItemIds: String,
        ): Response<Unit> {
            removeCalls += albumId to mediaItemIds
            return Response.success(Unit)
        }
    }

    private class FakeCoordinator : MediaRefreshCoordinator {
        val invalidated = mutableListOf<Set<String>>()

        override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
            invalidated += upserted.toSet()
        }
    }

    private class NoopPrefs : BackupPreferencesSource {
        override val preferences: StateFlow<BackupPreferences> = MutableStateFlow(BackupPreferences())
        override suspend fun setAutoBackupEnabled(enabled: Boolean) = Unit
        override suspend fun setWifiOnly(enabled: Boolean) = Unit
        override suspend fun setWhileChargingOnly(enabled: Boolean) = Unit
        override suspend fun setAllowRoaming(enabled: Boolean) = Unit
    }

    private class NoopScheduler : BackupWorkScheduler {
        override suspend fun currentUploadWorkState(): UploadWorkState = UploadWorkState.NONE
        override suspend fun enqueueUpload(
            policy: UploadWorkPolicy,
            constraints: BackupWorkConstraints,
            foregroundManual: Boolean,
            overrideAutoConstraints: Boolean,
        ) = Unit

        override fun ensureLocalScanScheduled() = Unit
        override suspend fun cancelAllWork() = Unit
    }

    private fun TestScope.flusher(
        pendingStore: FakePendingAlbumStore,
        api: FakeApi,
        coordinator: FakeCoordinator,
        sessionActive: () -> Boolean = { true },
        online: () -> Boolean = { true },
        mutex: Mutex = Mutex(),
        onFlushed: suspend (String) -> Unit = {},
    ) = PendingAlbumFlusher(
        pendingAlbumStore = pendingStore,
        apiService = api,
        mediaRefreshCoordinator = coordinator,
        isSessionActive = sessionActive,
        isOnline = online,
        appScope = backgroundScope,
        dispatchers = dispatchers,
        flushMutex = mutex,
        onAlbumFlushed = onFlushed,
    )

    @Test
    fun `batches per album, deletes by cloudId even after concurrent media_id reassignment, and refreshes album`() =
        runTest(testDispatcher) {
            val mediaRepo = FakeMediaRepository()
            mediaRepo.upsertAll(
                listOf(
                    MediaEntity(id = "local_1", cloudId = "c1", syncStatus = SyncStatus.SYNCED),
                    MediaEntity(id = "local_2", cloudId = "c2", syncStatus = SyncStatus.SYNCED),
                    MediaEntity(id = "local_only", cloudId = null, syncStatus = SyncStatus.LOCAL_ONLY),
                ),
            )
            val pendingStore = FakePendingAlbumStore(mediaLookup = { mediaRepo.items[it] })
            pendingStore.insertAllIgnore(
                listOf(
                    PendingAlbumAdditionEntity("local_1", "alb1", 10L),
                    PendingAlbumAdditionEntity("local_2", "alb1", 20L),
                    PendingAlbumAdditionEntity("local_only", "alb1", 30L),
                ),
            )

            val postGate = CompletableDeferred<Unit>()
            val api = FakeApi().apply {
                addHandler = { _, _ ->
                    postGate.await()
                    Response.success(Unit)
                }
            }
            val coordinator = FakeCoordinator()
            val refreshedAlbums = mutableListOf<String>()
            val flusher = flusher(pendingStore, api, coordinator) { refreshedAlbums += it }

            val flushJob = async { flusher.flush() }
            runCurrent()

            // While POST is in flight, PassTwoReconciler reassigns local_1 -> cloud_c1.
            mediaRepo.deleteById("local_1")
            mediaRepo.upsert(MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.SYNCED))
            pendingStore.reassignMediaId("local_1", "cloud_c1")

            postGate.complete(Unit)
            flushJob.await()

            assertEquals(listOf("alb1" to listOf("c1", "c2")), api.addCalls)
            assertEquals(listOf("local_only"), pendingStore.getByAlbumId("alb1").map { it.mediaId })
            assertEquals(listOf(setOf("c1", "c2")), coordinator.invalidated)
            assertEquals(listOf("alb1"), refreshedAlbums)
        }

    @Test
    fun `drops non-retryable 404 and 403 pending rows and triggers refresh`() =
        runTest(testDispatcher) {
            for (code in listOf(403, 404)) {
                val mediaRepo = FakeMediaRepository().apply {
                    upsert(MediaEntity(id = "local_1", cloudId = "c1", syncStatus = SyncStatus.SYNCED))
                }
                val pendingStore = FakePendingAlbumStore(mediaLookup = { mediaRepo.items[it] }).apply {
                    insertAllIgnore(listOf(PendingAlbumAdditionEntity("local_1", "alb1", 10L)))
                }
                val api = FakeApi().apply {
                    addHandler = { _, _ -> Response.error(code, "".toResponseBody()) }
                }
                val refreshed = mutableListOf<String>()
                flusher(pendingStore, api, FakeCoordinator()) { refreshed += it }.flush()

                assertTrue("HTTP $code should clear pending row", pendingStore.getByAlbumId("alb1").isEmpty())
                assertEquals(listOf("alb1"), refreshed)
            }
        }

    @Test
    fun `isolates transient 500 and IOException errors without throwing and keeps rows for retry`() =
        runTest(testDispatcher) {
            val mediaRepo = FakeMediaRepository().apply {
                upsert(MediaEntity(id = "local_1", cloudId = "c1", syncStatus = SyncStatus.SYNCED))
            }
            val pendingStore = FakePendingAlbumStore(mediaLookup = { mediaRepo.items[it] }).apply {
                insertAllIgnore(listOf(PendingAlbumAdditionEntity("local_1", "alb1", 10L)))
            }
            val api500 = FakeApi().apply {
                addHandler = { _, _ -> Response.error(500, "".toResponseBody()) }
            }
            val refreshed = mutableListOf<String>()
            flusher(pendingStore, api500, FakeCoordinator()) { refreshed += it }.flush()
            assertEquals(1, pendingStore.getByAlbumId("alb1").size)
            assertTrue(refreshed.isEmpty())

            val apiIo = FakeApi().apply {
                addHandler = { _, _ -> throw IOException("timeout") }
            }
            flusher(pendingStore, apiIo, FakeCoordinator()) { refreshed += it }.flush()
            assertEquals(1, pendingStore.getByAlbumId("alb1").size)
            assertTrue(refreshed.isEmpty())
        }

    @Test
    fun `skips flushing while offline or unauthenticated`() = runTest(testDispatcher) {
        val mediaRepo = FakeMediaRepository().apply {
            upsert(MediaEntity(id = "local_1", cloudId = "c1", syncStatus = SyncStatus.SYNCED))
        }
        val pendingStore = FakePendingAlbumStore(mediaLookup = { mediaRepo.items[it] }).apply {
            insertAllIgnore(listOf(PendingAlbumAdditionEntity("local_1", "alb1", 10L)))
        }
        val api = FakeApi()

        flusher(pendingStore, api, FakeCoordinator(), online = { false }).flush()
        flusher(pendingStore, api, FakeCoordinator(), sessionActive = { false }).flush()

        assertTrue(api.addCalls.isEmpty())
        assertEquals(1, pendingStore.getByAlbumId("alb1").size)
    }

    @Test
    fun `concurrent removeMediaFromAlbum waits on shared flushMutex so an in-flight POST cannot re-add it`() =
        runTest(testDispatcher) {
            val mediaRepo = FakeMediaRepository().apply {
                upsert(MediaEntity(id = "local_1", cloudId = "c1", syncStatus = SyncStatus.SYNCED))
            }
            lateinit var albumDao: FakeAlbumDao
            val pendingStore = FakePendingAlbumStore(
                mediaLookup = { mediaRepo.items[it] },
                albumExists = { it in albumDao.albums },
            )
            albumDao = FakeAlbumDao(mediaRepo, pendingStore)
            albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 1, name = "Album"))
            pendingStore.insertAllIgnore(listOf(PendingAlbumAdditionEntity("local_1", "alb1", 10L)))

            val postGate = CompletableDeferred<Unit>()
            val api = FakeApi().apply {
                addHandler = { _, _ ->
                    postGate.await()
                    Response.success(Unit)
                }
            }
            val coordinator = FakeCoordinator()
            val sharedMutex = Mutex()
            val enqueueBackup = EnqueueBackupUseCase(
                mediaRepository = mediaRepo,
                uploadQueueStore = FakeUploadQueueStore(),
                backupPreferencesSource = NoopPrefs(),
                backupWorkScheduler = NoopScheduler(),
            )
            val albumRepo = AlbumRepositoryImpl(
                albumDao = albumDao,
                pendingAlbumStore = pendingStore,
                mediaRepository = mediaRepo,
                apiService = api,
                enqueueBackupUseCase = enqueueBackup,
                mediaRefreshCoordinator = coordinator,
                dispatchers = dispatchers,
                flushMutex = sharedMutex,
            )
            val flusher = flusher(pendingStore, api, coordinator, mutex = sharedMutex)

            val flushJob = async { flusher.flush() }
            runCurrent()

            // Remove starts while flush holds sharedMutex: it waits for POST to finish, then sees
            // the pending row was flushed and issues DELETE /media/c1 to undo the in-flight add.
            val removeJob = async { albumRepo.removeMediaFromAlbum("alb1", listOf("local_1")) }
            runCurrent()
            assertTrue(api.removeCalls.isEmpty())

            postGate.complete(Unit)
            flushJob.await()
            val removeResult = removeJob.await()

            assertTrue(removeResult.isSuccess)
            assertEquals(listOf("alb1" to listOf("c1")), api.addCalls)
            assertEquals(listOf("alb1" to "c1"), api.removeCalls)
            assertTrue(pendingStore.getByAlbumId("alb1").isEmpty())
        }
}
