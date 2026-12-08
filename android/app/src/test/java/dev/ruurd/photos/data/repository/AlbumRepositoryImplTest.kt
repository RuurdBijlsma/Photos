package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.AlbumEntity
import dev.ruurd.photos.core.database.entity.AlbumMediaItemEntity
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.PendingAlbumAdditionEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.dto.AddMediaToAlbumRequestDto
import dev.ruurd.photos.core.network.dto.AlbumDto
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.CreateAlbumRequestDto
import dev.ruurd.photos.core.network.dto.ReorderMediaRequestDto
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.core.network.dto.UserAlbumDto
import dev.ruurd.photos.core.network.proto.AlbumInfo
import dev.ruurd.photos.core.network.proto.CollaboratorSummary
import dev.ruurd.photos.core.network.proto.FullAlbumMediaResponse
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.AlbumAccessLostException
import dev.ruurd.photos.domain.repository.BackupWorkConstraints
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.UploadWorkPolicy
import dev.ruurd.photos.domain.repository.UploadWorkState
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import dev.ruurd.photos.testing.FakeAlbumDao
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakePendingAlbumStore
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.StubPhotosApiService
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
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
class AlbumRepositoryImplTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private class FakeAlbumApiService : StubPhotosApiService() {
        var albumsResponse: () -> Response<List<UserAlbumDto>> = { Response.success(emptyList()) }
        var albumMediaResponse: (String) -> Response<FullAlbumMediaResponse> = {
            Response.error(404, "".toResponseBody())
        }
        var createAlbumResponse: (CreateAlbumRequestDto) -> Response<AlbumDto> = { req ->
            Response.success(
                AlbumDto(
                    id = "alb_new",
                    ownerId = 1,
                    name = req.name,
                    description = req.description,
                    isPublic = req.isPublic,
                    sortMode = AlbumSort.DateAsc,
                    mediaCount = req.mediaItemIds.size,
                ),
            )
        }
        val createdRequests = mutableListOf<CreateAlbumRequestDto>()
        val addedMediaCalls = mutableListOf<Pair<String, List<String>>>()
        val removedMediaCalls = mutableListOf<Pair<String, String>>()
        val reorderCalls = mutableListOf<Pair<String, ReorderMediaRequestDto>>()
        val removedCollaborators = mutableListOf<Pair<String, Long>>()

        override suspend fun getUserAlbums(
            sortField: AlbumSortField,
            sortDirection: SortDirection,
        ): Response<List<UserAlbumDto>> = albumsResponse()

        override suspend fun getAlbumMedia(albumId: String): Response<FullAlbumMediaResponse> =
            albumMediaResponse(albumId)

        override suspend fun createAlbum(request: CreateAlbumRequestDto): Response<AlbumDto> {
            createdRequests += request
            return createAlbumResponse(request)
        }

        override suspend fun addMediaToAlbum(
            albumId: String,
            request: AddMediaToAlbumRequestDto,
        ): Response<Unit> {
            addedMediaCalls += albumId to request.mediaItemIds
            return Response.success(Unit)
        }

        override suspend fun removeMediaFromAlbum(
            albumId: String,
            mediaItemIds: String,
        ): Response<Unit> {
            removedMediaCalls += albumId to mediaItemIds
            return Response.success(Unit)
        }

        override suspend fun reorderAlbumMedia(
            albumId: String,
            request: ReorderMediaRequestDto,
        ): Response<Unit> {
            reorderCalls += albumId to request
            return Response.success(Unit)
        }

        override suspend fun removeCollaborator(
            albumId: String,
            collaboratorId: Long,
        ): Response<Unit> {
            removedCollaborators += albumId to collaboratorId
            return Response.success(Unit)
        }
    }

    private class FakeCoordinator : MediaRefreshCoordinator {
        val invalidated = mutableListOf<Set<String>>()

        override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
            invalidated += upserted.toSet()
        }
    }

    private class FakeBackupPrefs : BackupPreferencesSource {
        override val preferences: StateFlow<BackupPreferences> = MutableStateFlow(BackupPreferences())
        override suspend fun setAutoBackupEnabled(enabled: Boolean) = Unit
        override suspend fun setWifiOnly(enabled: Boolean) = Unit
        override suspend fun setWhileChargingOnly(enabled: Boolean) = Unit
        override suspend fun setAllowRoaming(enabled: Boolean) = Unit
    }

    private class FakeScheduler : BackupWorkScheduler {
        var manualEnqueues = 0

        override suspend fun currentUploadWorkState(): UploadWorkState = UploadWorkState.NONE

        override suspend fun enqueueUpload(
            policy: UploadWorkPolicy,
            constraints: BackupWorkConstraints,
            foregroundManual: Boolean,
            overrideAutoConstraints: Boolean,
        ) {
            if (foregroundManual) manualEnqueues++
        }

        override fun ensureLocalScanScheduled() = Unit
        override suspend fun cancelAllWork() = Unit
    }

    private class Harness(
        val api: FakeAlbumApiService,
        val mediaRepo: FakeMediaRepository,
        val coordinator: FakeCoordinator,
        val uploadQueue: FakeUploadQueueStore,
        val scheduler: FakeScheduler,
        val flushMutex: Mutex,
        val albumDao: FakeAlbumDao,
        val pendingStore: FakePendingAlbumStore,
    )

    private fun createHarness(currentUserId: Int = 1): Pair<Harness, AlbumRepositoryImpl> {
        val mediaRepo = FakeMediaRepository()
        val api = FakeAlbumApiService()
        val coordinator = FakeCoordinator()
        val uploadQueue = FakeUploadQueueStore()
        val scheduler = FakeScheduler()
        val flushMutex = Mutex()
        lateinit var albumDao: FakeAlbumDao
        val pendingStore = FakePendingAlbumStore(
            mediaLookup = { mediaRepo.items[it] },
            albumExists = { it in albumDao.albums },
        )
        albumDao = FakeAlbumDao(mediaRepo, pendingStore)
        val enqueueBackup = EnqueueBackupUseCase(
            mediaRepository = mediaRepo,
            uploadQueueStore = uploadQueue,
            backupPreferencesSource = FakeBackupPrefs(),
            backupWorkScheduler = scheduler,
            nowMs = { 5_000L },
        )
        val repo = AlbumRepositoryImpl(
            albumDao = albumDao,
            pendingAlbumStore = pendingStore,
            mediaRepository = mediaRepo,
            apiService = api,
            enqueueBackupUseCase = enqueueBackup,
            mediaRefreshCoordinator = coordinator,
            dispatchers = dispatchers,
            currentUserIdProvider = { currentUserId },
            flushMutex = flushMutex,
            nowMs = { 5_000L },
        )
        val h = Harness(
            api = api,
            mediaRepo = mediaRepo,
            coordinator = coordinator,
            uploadQueue = uploadQueue,
            scheduler = scheduler,
            flushMutex = flushMutex,
            albumDao = albumDao,
            pendingStore = pendingStore,
        )
        return h to repo
    }

    @Test
    fun `observeAlbumMedia collapses duplicate synced copies and resolves unowned shared items`() =
        runTest(testDispatcher) {
            val (h, repo) = createHarness()
            h.albumDao.upsertAlbum(
                AlbumEntity(id = "alb1", ownerId = 2, name = "Shared", sortMode = AlbumSort.DateAsc),
            )
            // Duplicate local copies sharing cloudId "c1" plus a second unowned item "c2".
            h.mediaRepo.upsertAll(
                listOf(
                    MediaEntity(
                        id = "local_2",
                        cloudId = "c1",
                        localContentUri = "content://media/2",
                        yearMonth = 202605,
                        sortTimestamp = 1_000L,
                        syncStatus = SyncStatus.SYNCED,
                    ),
                    MediaEntity(
                        id = "local_1",
                        cloudId = "c1",
                        localContentUri = "content://media/1",
                        yearMonth = 202605,
                        sortTimestamp = 1_000L,
                        syncStatus = SyncStatus.SYNCED,
                    ),
                ),
            )
            h.albumDao.upsertAlbumMedia(
                listOf(
                    AlbumMediaItemEntity(
                        albumId = "alb1",
                        cloudId = "c1",
                        position = 0,
                        ratio = 1.5f,
                        isVideo = false,
                        sortTimestamp = 1_000L,
                    ),
                    AlbumMediaItemEntity(
                        albumId = "alb1",
                        cloudId = "c2",
                        position = 1,
                        ratio = 0.75f,
                        isVideo = false,
                        sortTimestamp = 2_000L,
                        timezoneOffsetMinutes = 60,
                    ),
                ),
            )

            val initial = repo.observeAlbumMedia("alb1").first()
            assertEquals(2, initial.items.size)
            assertEquals("local_1", initial.items[0].id)
            assertEquals("cloud_c2", initial.items[1].id)
            assertEquals(setOf("cloud_c2"), initial.unownedMediaIds)

            // Updating media_item only (e.g. hasThumbnails) reactively re-emits AlbumHydratedMedia.
            h.mediaRepo.upsert(h.mediaRepo.getById("local_1")!!.copy(hasThumbnails = true))
            val updated = repo.observeAlbumMedia("alb1").first()
            assertTrue(updated.items[0].hasThumbnails)
        }

    @Test
    fun `BY_MONTH sorts all hydrated items by yearMonth then sortTimestamp so cross-timezone months stay contiguous`() =
        runTest(testDispatcher) {
            val (h, repo) = createHarness()
            h.albumDao.upsertAlbum(
                AlbumEntity(id = "alb1", ownerId = 1, name = "Travel", sortMode = AlbumSort.DateAsc),
            )
            h.mediaRepo.upsert(
                MediaEntity(
                    id = "local_pending",
                    localContentUri = "content://media/p",
                    yearMonth = 202610,
                    sortTimestamp = 1_793_492_000_000L,
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            )
            h.pendingStore.insertAllIgnore(
                listOf(PendingAlbumAdditionEntity("local_pending", "alb1", 100L)),
            )
            h.albumDao.upsertAlbumMedia(
                listOf(
                    AlbumMediaItemEntity(
                        albumId = "alb1",
                        cloudId = "c_nov",
                        position = 0,
                        ratio = 1f,
                        isVideo = false,
                        sortTimestamp = 1_793_489_400_000L, // 2026-10-31T23:30:00Z
                        timezoneOffsetMinutes = 120, // -> 2026-11-01 01:30 -> 202611
                    ),
                    AlbumMediaItemEntity(
                        albumId = "alb1",
                        cloudId = "c_oct",
                        position = 1,
                        ratio = 1f,
                        isVideo = false,
                        sortTimestamp = 1_793_493_000_000L, // 2026-11-01T00:30:00Z
                        timezoneOffsetMinutes = -120, // -> 2026-10-31 22:30 -> 202610
                    ),
                ),
            )

            val hydrated = repo.observeAlbumMedia("alb1").first()
            assertEquals(listOf("local_pending", "cloud_c_oct", "cloud_c_nov"), hydrated.items.map { it.id })
            assertEquals(listOf(202610, 202610, 202611), hydrated.items.map { it.yearMonth })
        }

    @Test
    fun `FLAT ordering places pending items first for AddedDesc and last for AddedAsc and None`() =
        runTest(testDispatcher) {
            val (h, repo) = createHarness()
            h.mediaRepo.upsert(
                MediaEntity(
                    id = "local_p",
                    localContentUri = "content://media/p",
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            )
            h.albumDao.upsertAlbum(
                AlbumEntity(id = "alb1", ownerId = 1, name = "Flat", sortMode = AlbumSort.AddedDesc),
            )
            h.albumDao.upsertAlbumMedia(
                listOf(
                    AlbumMediaItemEntity("alb1", "c1", position = 0, ratio = 1f, isVideo = false),
                    AlbumMediaItemEntity("alb1", "c2", position = 1, ratio = 1f, isVideo = false),
                ),
            )
            h.pendingStore.insertAllIgnore(listOf(PendingAlbumAdditionEntity("local_p", "alb1", 999L)))

            val addedDesc = repo.observeAlbumMedia("alb1").first()
            assertEquals(listOf("local_p", "cloud_c1", "cloud_c2"), addedDesc.items.map { it.id })

            h.albumDao.upsertAlbum(
                AlbumEntity(id = "alb1", ownerId = 1, name = "Flat", sortMode = AlbumSort.AddedAsc),
            )
            val addedAsc = repo.observeAlbumMedia("alb1").first()
            assertEquals(listOf("cloud_c1", "cloud_c2", "local_p"), addedAsc.items.map { it.id })

            h.albumDao.upsertAlbum(
                AlbumEntity(id = "alb1", ownerId = 1, name = "Flat", sortMode = AlbumSort.None),
            )
            val manual = repo.observeAlbumMedia("alb1").first()
            assertEquals(listOf("cloud_c1", "cloud_c2", "local_p"), manual.items.map { it.id })
        }

    @Test
    fun `syncAlbums prunes deleted albums and cascades their cached items and pending additions`() =
        runTest(testDispatcher) {
            val (h, repo) = createHarness()
            h.albumDao.upsertAlbums(
                listOf(
                    AlbumEntity(id = "keep", ownerId = 1, name = "Keep"),
                    AlbumEntity(id = "stale", ownerId = 1, name = "Stale"),
                ),
            )
            h.albumDao.upsertAlbumMedia(
                listOf(
                    AlbumMediaItemEntity("stale", "c1", position = 0, ratio = 1f, isVideo = false),
                ),
            )
            h.mediaRepo.upsert(
                MediaEntity(id = "local_1", localContentUri = "content://1", syncStatus = SyncStatus.LOCAL_ONLY),
            )
            h.pendingStore.insertAllIgnore(listOf(PendingAlbumAdditionEntity("local_1", "stale", 10L)))

            h.api.albumsResponse = {
                Response.success(
                    listOf(
                        UserAlbumDto(
                            id = "keep",
                            ownerId = 1,
                            name = "Keep Updated",
                            userRole = AlbumRole.Owner,
                        ),
                    ),
                )
            }

            val synced = repo.syncAlbums().getOrThrow()

            assertEquals(listOf("keep"), synced.map { it.id })
            assertNull(h.albumDao.getAlbum("stale"))
            assertTrue(h.albumDao.getAlbumMediaCloudIds("stale").isEmpty())
            assertTrue(h.pendingStore.getByAlbumId("stale").isEmpty())
            assertEquals("Keep Updated", h.albumDao.getAlbum("keep")?.name)
        }

    @Test
    fun `refreshAlbum deletes local album on 404 or 403 and preserves cached rows on network error`() =
        runTest(testDispatcher) {
            val (h, repo) = createHarness()
            h.albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 2, name = "Shared"))
            h.albumDao.upsertAlbumMedia(
                listOf(AlbumMediaItemEntity("alb1", "c1", position = 0, ratio = 1f, isVideo = false)),
            )

            h.api.albumMediaResponse = { throw IOException("offline") }
            val offlineResult = repo.refreshAlbum("alb1")
            assertTrue(offlineResult.isFailure)
            assertNotNull(h.albumDao.getAlbum("alb1"))
            assertEquals(listOf("c1"), h.albumDao.getAlbumMediaCloudIds("alb1"))

            h.api.albumMediaResponse = { Response.error(403, "".toResponseBody()) }
            val forbiddenResult = repo.refreshAlbum("alb1")
            assertTrue(forbiddenResult.exceptionOrNull() is AlbumAccessLostException)
            assertNull(h.albumDao.getAlbum("alb1"))
            assertTrue(h.albumDao.getAlbumMediaCloudIds("alb1").isEmpty())
        }

    @Test
    fun `refreshAlbum derives userRole from ownerId or collaborator list`() =
        runTest(testDispatcher) {
            val (h, repo) = createHarness(currentUserId = 42)
            h.api.albumMediaResponse = {
                Response.success(
                    FullAlbumMediaResponse.newBuilder()
                        .setAlbum(
                            AlbumInfo.newBuilder()
                                .setId("alb_shared")
                                .setName("Trip")
                                .setOwnerId(1)
                                .setCreatedAt("2026-06-01T10:00:00Z")
                                .setSortMode("DateDesc")
                                .setFirstDate("2026-05-01 08:00:00 UTC")
                                .setLastDate("2026-05-10 18:00:00 UTC")
                                .addCollaborators(
                                    CollaboratorSummary.newBuilder()
                                        .setId(99L)
                                        .setUserId(42)
                                        .setName("Guest")
                                        .setRole("contributor")
                                        .build(),
                                )
                                .build(),
                        )
                        .addItems(
                            SimpleTimelineItem.newBuilder()
                                .setId("c1")
                                .setRatio(1.5f)
                                .setSortTimestamp(1_700_000_000_000L)
                                .setTimezoneOffsetMinutes(120)
                                .build(),
                        )
                        .build(),
                )
            }

            val result = repo.refreshAlbum("alb_shared").getOrThrow()

            assertEquals(AlbumRole.Contributor, result.album.userRole)
            assertEquals(AlbumSort.DateDesc, result.album.sortMode)
            assertEquals(1, result.collaborators.size)
            assertEquals(listOf("c1"), h.albumDao.getAlbumMediaCloudIds("alb_shared"))
        }

    @Test
    fun `createAlbum validates blank name and queues LOCAL_ONLY items while sending cloudIds immediately`() =
        runTest(testDispatcher) {
            val (h, repo) = createHarness()
            assertTrue(repo.createAlbum("   ").isFailure)

            h.mediaRepo.upsertAll(
                listOf(
                    MediaEntity(
                        id = "local_only",
                        localContentUri = "content://media/local_only",
                        syncStatus = SyncStatus.LOCAL_ONLY,
                    ),
                    MediaEntity(
                        id = "cloud_c1",
                        cloudId = "c1",
                        syncStatus = SyncStatus.CLOUD_ONLY,
                    ),
                ),
            )

            val outcome = repo.createAlbum(
                name = "  Road Trip ",
                description = "  ",
                mediaIds = listOf("local_only", "cloud_c1"),
            ).getOrThrow()

            assertEquals("alb_new", outcome.albumId)
            assertEquals(1, outcome.addedCloudCount)
            assertEquals(1, outcome.queuedLocalCount)
            assertEquals(listOf("c1"), h.api.createdRequests.single().mediaItemIds)
            assertEquals("Road Trip", h.api.createdRequests.single().name)
            assertNull(h.api.createdRequests.single().description)
            assertEquals(listOf("local_only"), h.pendingStore.getByAlbumId("alb_new").map { it.mediaId })
            assertTrue("local_only" in h.uploadQueue.rows)
            assertEquals(1, h.scheduler.manualEnqueues)
        }

    @Test
    fun `removeMediaFromAlbum drops pending additions locally and deletes server items`() =
        runTest(testDispatcher) {
            val (h, repo) = createHarness()
            h.albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 1, name = "Album", mediaCount = 1))
            h.mediaRepo.upsertAll(
                listOf(
                    MediaEntity(
                        id = "local_pending",
                        localContentUri = "content://media/p",
                        syncStatus = SyncStatus.LOCAL_ONLY,
                    ),
                    MediaEntity(
                        id = "local_just_linked",
                        cloudId = "c_not_in_album_yet",
                        localContentUri = "content://media/jl",
                        syncStatus = SyncStatus.SYNCED,
                    ),
                    MediaEntity(
                        id = "cloud_c1",
                        cloudId = "c1",
                        syncStatus = SyncStatus.CLOUD_ONLY,
                    ),
                ),
            )
            h.albumDao.upsertAlbumMedia(
                listOf(AlbumMediaItemEntity("alb1", "c1", position = 0, ratio = 1f, isVideo = false)),
            )
            h.pendingStore.insertAllIgnore(
                listOf(
                    PendingAlbumAdditionEntity("local_pending", "alb1", 10L),
                    PendingAlbumAdditionEntity("local_just_linked", "alb1", 20L),
                ),
            )

            repo.removeMediaFromAlbum("alb1", listOf("local_pending", "local_just_linked", "cloud_c1"))
                .getOrThrow()

            assertTrue(h.pendingStore.getByAlbumId("alb1").isEmpty())
            assertEquals(listOf("alb1" to "c1"), h.api.removedMediaCalls)
            assertTrue(h.albumDao.getAlbumMediaCloudIds("alb1").isEmpty())
            assertTrue(h.coordinator.invalidated.any { "c1" in it })
        }

    @Test
    fun `changeSortMode passes empty list for sorted modes and current ids for None`() =
        runTest(testDispatcher) {
            val (h, repo) = createHarness()
            h.albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 1, name = "Album"))
            h.albumDao.upsertAlbumMedia(
                listOf(
                    AlbumMediaItemEntity("alb1", "c1", position = 0, ratio = 1f, isVideo = false),
                    AlbumMediaItemEntity("alb1", "c2", position = 1, ratio = 1f, isVideo = false),
                ),
            )

            repo.changeSortMode("alb1", AlbumSort.DateDesc).getOrThrow()
            assertEquals(emptyList<String>(), h.api.reorderCalls.last().second.mediaItemIds)
            assertEquals(AlbumSort.DateDesc, h.api.reorderCalls.last().second.sortMode)

            repo.changeSortMode("alb1", AlbumSort.None).getOrThrow()
            assertEquals(listOf("c1", "c2"), h.api.reorderCalls.last().second.mediaItemIds)
            assertEquals(AlbumSort.None, h.api.reorderCalls.last().second.sortMode)
        }

    @Test
    fun `removeCollaborator with isSelf true deletes the album locally`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 2, name = "Shared"))

        repo.removeCollaborator(albumId = "alb1", collaboratorId = 77L, isSelf = true).getOrThrow()

        assertEquals(listOf("alb1" to 77L), h.api.removedCollaborators)
        assertNull(h.albumDao.getAlbum("alb1"))
    }
}
