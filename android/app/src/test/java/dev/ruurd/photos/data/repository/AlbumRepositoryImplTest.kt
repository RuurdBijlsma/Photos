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
import dev.ruurd.photos.core.network.dto.AddCollaboratorRequestDto
import dev.ruurd.photos.core.network.dto.AddMediaToAlbumRequestDto
import dev.ruurd.photos.core.network.dto.AlbumCollaboratorDto
import dev.ruurd.photos.core.network.dto.AlbumDto
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.CreateAlbumRequestDto
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.ReorderMediaRequestDto
import dev.ruurd.photos.core.network.dto.SmallUserDto
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.core.network.dto.UpdateAlbumRequestDto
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
import kotlinx.coroutines.runBlocking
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
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumRepositoryImplTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private fun successfulAlbumResponse(
        albumId: String,
        name: String = "Album",
        sortMode: String = "DateAsc",
        mediaIds: List<String> = emptyList(),
    ): Response<FullAlbumMediaResponse> {
        val response = FullAlbumMediaResponse.newBuilder()
            .setAlbum(
                AlbumInfo.newBuilder()
                    .setId(albumId)
                    .setName(name)
                    .setOwnerId(1)
                    .setCreatedAt("2026-06-01T10:00:00Z")
                    .setSortMode(sortMode)
                    .build(),
            )
        mediaIds.forEach { mediaId ->
            response.addItems(SimpleTimelineItem.newBuilder().setId(mediaId).build())
        }
        return Response.success(response.build())
    }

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
        var updateAlbumResponse: (String, UpdateAlbumRequestDto) -> Response<AlbumDto> = { id, req ->
            Response.success(
                AlbumDto(
                    id = id,
                    ownerId = 1,
                    name = req.name ?: "Updated",
                    description = (req.description as? PatchField.Value)?.value,
                    thumbnailId = (req.thumbnailId as? PatchField.Value)?.value,
                    isPublic = req.isPublic ?: false,
                ),
            )
        }
        var deleteAlbumResponse: (String) -> Response<Unit> = { Response.success(Unit) }
        var listUsersResponse: () -> Response<List<SmallUserDto>> = { Response.success(emptyList()) }
        var addCollaboratorResponse: (String, AddCollaboratorRequestDto) -> Response<AlbumCollaboratorDto> =
            { albumId, req ->
                Response.success(
                    AlbumCollaboratorDto(
                        id = 10L,
                        albumId = albumId,
                        userId = req.userId,
                        role = req.role,
                    ),
                )
            }
        var onAddMediaToAlbum: ((String, List<String>) -> Unit)? = null

        val createdRequests = mutableListOf<CreateAlbumRequestDto>()
        val updatedAlbumCalls = mutableListOf<Pair<String, UpdateAlbumRequestDto>>()
        val deletedAlbumIds = mutableListOf<String>()
        val addedMediaCalls = mutableListOf<Pair<String, List<String>>>()
        val removedMediaCalls = mutableListOf<Pair<String, String>>()
        val reorderCalls = mutableListOf<Pair<String, ReorderMediaRequestDto>>()
        val addedCollaborators = mutableListOf<Pair<String, AddCollaboratorRequestDto>>()
        val removedCollaborators = mutableListOf<Pair<String, Long>>()

        override suspend fun getUserAlbums(
            sortField: AlbumSortField,
            sortDirection: SortDirection,
        ): Response<List<UserAlbumDto>> = albumsResponse()

        override suspend fun getAlbumMedia(albumId: String): Response<FullAlbumMediaResponse> = albumMediaResponse(albumId)

        override suspend fun createAlbum(request: CreateAlbumRequestDto): Response<AlbumDto> {
            createdRequests += request
            return createAlbumResponse(request)
        }

        override suspend fun updateAlbum(
            albumId: String,
            request: UpdateAlbumRequestDto,
        ): Response<AlbumDto> {
            updatedAlbumCalls += albumId to request
            return updateAlbumResponse(albumId, request)
        }

        override suspend fun deleteAlbum(albumId: String): Response<Unit> {
            deletedAlbumIds += albumId
            return deleteAlbumResponse(albumId)
        }

        override suspend fun addMediaToAlbum(
            albumId: String,
            request: AddMediaToAlbumRequestDto,
        ): Response<Unit> {
            addedMediaCalls += albumId to request.mediaItemIds
            onAddMediaToAlbum?.invoke(albumId, request.mediaItemIds)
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

        override suspend fun listUsers(): Response<List<SmallUserDto>> = listUsersResponse()

        override suspend fun addCollaborator(
            albumId: String,
            request: AddCollaboratorRequestDto,
        ): Response<AlbumCollaboratorDto> {
            addedCollaborators += albumId to request
            return addCollaboratorResponse(albumId, request)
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
        val redirects = mutableMapOf<String, String>()

        override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
            invalidated += upserted.toSet()
        }

        override fun resolveRedirect(mediaId: String): String? = redirects[mediaId]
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
    fun `albumIdsContaining returns only albums containing all selected items`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.albumDao.upsertAlbum(
            AlbumEntity(id = "alb1", ownerId = 1, name = "Both", sortMode = AlbumSort.DateAsc),
        )
        h.albumDao.upsertAlbum(
            AlbumEntity(id = "alb2", ownerId = 1, name = "Partial", sortMode = AlbumSort.DateAsc),
        )
        h.mediaRepo.upsertAll(
            listOf(
                MediaEntity(
                    id = "local_synced",
                    cloudId = "c1",
                    localContentUri = "content://media/1",
                    yearMonth = 202605,
                    sortTimestamp = 1_000L,
                    syncStatus = SyncStatus.SYNCED,
                ),
                MediaEntity(
                    id = "local_only",
                    cloudId = null,
                    localContentUri = "content://media/2",
                    yearMonth = 202605,
                    sortTimestamp = 2_000L,
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            ),
        )
        // alb1 contains c1 (cloud) + local_only (pending); alb2 only contains local_only (pending).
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
            ),
        )
        h.pendingStore.insertAllIgnore(
            listOf(
                PendingAlbumAdditionEntity(
                    mediaId = "local_only",
                    albumId = "alb1",
                    createdAtMs = 5_000L,
                ),
                PendingAlbumAdditionEntity(
                    mediaId = "local_only",
                    albumId = "alb2",
                    createdAtMs = 5_000L,
                ),
            ),
        )

        // Both items are in alb1; alb2 only has one of them so it must remain addable.
        assertEquals(setOf("alb1"), repo.albumIdsContaining(listOf("local_synced", "local_only")))
        // Single item in both albums matches both.
        assertEquals(setOf("alb1", "alb2"), repo.albumIdsContaining(listOf("local_only")))
        // Including an item in neither album returns empty so every album can receive it.
        assertEquals(
            emptySet<String>(),
            repo.albumIdsContaining(listOf("local_synced", "local_only", "cloud_c9")),
        )
        assertEquals(emptySet<String>(), repo.albumIdsContaining(emptyList()))
    }

    @Test
    fun `addMediaToAlbum skips items already in album and adds remaining items`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.api.albumMediaResponse = { successfulAlbumResponse("alb1", mediaIds = listOf("c1", "c2")) }
        h.albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 1, name = "Album"))
        h.mediaRepo.upsertAll(
            listOf(
                MediaEntity(
                    id = "cloud_c1",
                    cloudId = "c1",
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
                MediaEntity(
                    id = "cloud_c2",
                    cloudId = "c2",
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
                MediaEntity(
                    id = "local_existing_pending",
                    localContentUri = "content://media/p1",
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
                MediaEntity(
                    id = "local_new",
                    localContentUri = "content://media/p2",
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            ),
        )
        h.albumDao.upsertAlbumMedia(
            listOf(AlbumMediaItemEntity("alb1", "c1", position = 0, ratio = 1f, isVideo = false)),
        )
        h.pendingStore.insertAllIgnore(
            listOf(PendingAlbumAdditionEntity("local_existing_pending", "alb1", 1_000L)),
        )

        val outcome = repo.addMediaToAlbum(
            albumId = "alb1",
            mediaIds = listOf("cloud_c1", "cloud_c2", "local_existing_pending", "local_new"),
        ).getOrThrow()

        assertEquals(1, outcome.addedCloudCount)
        assertEquals(1, outcome.queuedLocalCount)
        assertEquals(listOf("alb1" to listOf("c2")), h.api.addedMediaCalls)
        assertEquals(
            setOf("local_existing_pending", "local_new"),
            h.pendingStore.getByAlbumId("alb1").map { it.mediaId }.toSet(),
        )
        assertEquals(setOf("local_new"), h.uploadQueue.rows.keys)
        assertEquals(1, h.scheduler.manualEnqueues)
    }

    @Test
    fun `addMediaToAlbum returns zero counts without hitting network when all items are already in album`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 1, name = "Album"))
        h.mediaRepo.upsert(
            MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY),
        )
        h.albumDao.upsertAlbumMedia(
            listOf(AlbumMediaItemEntity("alb1", "c1", position = 0, ratio = 1f, isVideo = false)),
        )

        val outcome = repo.addMediaToAlbum("alb1", listOf("cloud_c1")).getOrThrow()

        assertEquals(0, outcome.addedCloudCount)
        assertEquals(0, outcome.queuedLocalCount)
        assertTrue(h.api.addedMediaCalls.isEmpty())
    }

    @Test
    fun `observeAlbumMedia collapses duplicate synced copies and resolves unowned shared items`() = runTest(testDispatcher) {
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
                    sortTimestamp = Instant.parse("2026-05-15T12:00:00Z").toEpochMilli(),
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
    fun `observeAlbumMedia computes yearMonth for pre-1970 negative timestamps`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.albumDao.upsertAlbum(
            AlbumEntity(id = "alb1", ownerId = 2, name = "Vintage", sortMode = AlbumSort.DateAsc),
        )
        val vintageEpochMs = Instant.parse("1965-06-15T12:00:00Z").toEpochMilli()
        h.albumDao.upsertAlbumMedia(
            listOf(
                AlbumMediaItemEntity(
                    albumId = "alb1",
                    cloudId = "c_vintage",
                    position = 0,
                    ratio = 1.5f,
                    isVideo = false,
                    sortTimestamp = vintageEpochMs,
                    timezoneOffsetMinutes = 0,
                ),
            ),
        )

        val hydrated = repo.observeAlbumMedia("alb1").first()
        assertEquals(196506, hydrated.items.single().yearMonth)
    }

    @Test
    fun `observeAlbum excludes pending items whose cloudId is already in album_media_item`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 1, name = "Album", mediaCount = 1))
        h.mediaRepo.upsertAll(
            listOf(
                MediaEntity(
                    id = "local_flushed",
                    cloudId = "c1",
                    localContentUri = "content://media/1",
                    syncStatus = SyncStatus.SYNCED,
                ),
                MediaEntity(
                    id = "local_only",
                    cloudId = null,
                    localContentUri = "content://media/2",
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            ),
        )
        h.albumDao.upsertAlbumMedia(
            listOf(AlbumMediaItemEntity("alb1", "c1", position = 0, ratio = 1f, isVideo = false)),
        )
        h.pendingStore.insertAllIgnore(
            listOf(
                PendingAlbumAdditionEntity("local_flushed", "alb1", 10L),
                PendingAlbumAdditionEntity("local_only", "alb1", 20L),
            ),
        )

        val summary = repo.observeAlbum("alb1").first()!!
        assertEquals(1, summary.pendingCount)
        assertEquals(2, summary.effectiveMediaCount)
        assertEquals("content://media/2", summary.pendingCoverLocalUri)
    }

    @Test
    fun `BY_MONTH sorts all hydrated items by yearMonth then sortTimestamp so cross-timezone months stay contiguous`() = runTest(testDispatcher) {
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
    fun `FLAT ordering places pending items first for AddedDesc and last for AddedAsc and None`() = runTest(testDispatcher) {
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
    fun `syncAlbums prunes deleted albums and cascades their cached items and pending additions`() = runTest(testDispatcher) {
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
    fun `refreshAlbum deletes local album on 404 or 403 and preserves cached rows on network error`() = runTest(testDispatcher) {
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
    fun `refreshAlbum clears date range bounds when emptied album omits firstDate and lastDate`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.albumDao.upsertAlbum(
            AlbumEntity(
                id = "alb1",
                ownerId = 1,
                name = "Trip",
                earliestTimestampMs = 1_000L,
                latestTimestampMs = 2_000L,
                mediaCount = 1,
            ),
        )
        h.api.albumMediaResponse = {
            Response.success(
                FullAlbumMediaResponse.newBuilder()
                    .setAlbum(
                        AlbumInfo.newBuilder()
                            .setId("alb1")
                            .setName("Trip")
                            .setOwnerId(1)
                            .setCreatedAt("2026-06-01T10:00:00Z")
                            .setSortMode("DateAsc")
                            .build(),
                    )
                    .build(),
            )
        }

        val refreshed = repo.refreshAlbum("alb1").getOrThrow()

        assertNull(refreshed.album.earliestTimestampMs)
        assertNull(refreshed.album.latestTimestampMs)
        assertEquals(0, refreshed.album.mediaCount)
    }

    @Test
    fun `refreshAlbum derives userRole from ownerId or collaborator list`() = runTest(testDispatcher) {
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
    fun `createAlbum validates blank name and queues LOCAL_ONLY items while sending cloudIds immediately`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        assertTrue(repo.createAlbum("   ").isFailure)
        h.api.albumMediaResponse = { successfulAlbumResponse("alb_new", "Road Trip") }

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
    fun `updateAlbum rejects blank name and applies partial PatchField updates`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.albumDao.upsertAlbum(
            AlbumEntity(
                id = "alb1",
                ownerId = 1,
                name = "Original",
                description = "Keep me",
                userRole = AlbumRole.Owner,
            ),
        )

        assertTrue(repo.updateAlbum("alb1", name = "   ").isFailure)
        assertTrue(h.api.updatedAlbumCalls.isEmpty())

        val updated = repo.updateAlbum(
            albumId = "alb1",
            name = " Renamed ",
            description = PatchField.SetNull,
            thumbnailId = PatchField.Value("c9"),
            isPublic = true,
        ).getOrThrow()

        val sent = h.api.updatedAlbumCalls.single().second
        assertEquals("Renamed", sent.name)
        assertEquals(PatchField.SetNull, sent.description)
        assertEquals(PatchField.Value("c9"), sent.thumbnailId)
        assertEquals(true, sent.isPublic)
        assertEquals("Renamed", updated.name)
        assertNull(updated.description)
        assertEquals("c9", updated.thumbnailId)
        assertTrue(updated.isPublic)
        assertEquals(AlbumRole.Owner, h.albumDao.getAlbum("alb1")?.userRole)
    }

    @Test
    fun `deleteAlbum deletes locally on 200 and 404`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 1, name = "One"))
        h.albumDao.upsertAlbum(AlbumEntity(id = "alb2", ownerId = 1, name = "Two"))

        repo.deleteAlbum("alb1").getOrThrow()
        assertNull(h.albumDao.getAlbum("alb1"))

        h.api.deleteAlbumResponse = { Response.error(404, "".toResponseBody()) }
        repo.deleteAlbum("alb2").getOrThrow()
        assertNull(h.albumDao.getAlbum("alb2"))
        assertEquals(listOf("alb1", "alb2"), h.api.deletedAlbumIds)
    }

    @Test
    fun `addMediaToAlbum sends owned, unowned cloud_ ids immediately and queues LOCAL_ONLY`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.api.albumMediaResponse = { successfulAlbumResponse("alb1") }
        h.albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 1, name = "Album"))
        h.mediaRepo.upsertAll(
            listOf(
                MediaEntity(
                    id = "local_synced",
                    cloudId = "c_synced",
                    localContentUri = "content://media/s",
                    syncStatus = SyncStatus.SYNCED,
                ),
                MediaEntity(
                    id = "local_only",
                    localContentUri = "content://media/lo",
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            ),
        )

        val outcome = repo.addMediaToAlbum(
            albumId = "alb1",
            mediaIds = listOf("local_synced", "cloud_c_unowned", "local_only"),
        ).getOrThrow()

        assertEquals(2, outcome.addedCloudCount)
        assertEquals(1, outcome.queuedLocalCount)
        assertEquals(
            listOf("alb1" to listOf("c_synced", "c_unowned")),
            h.api.addedMediaCalls,
        )
        assertTrue(h.coordinator.invalidated.any { it == setOf("c_synced", "c_unowned") })
        assertEquals(listOf("local_only"), h.pendingStore.getByAlbumId("alb1").map { it.mediaId })
        assertEquals(1, h.scheduler.manualEnqueues)
    }

    @Test
    fun `addMediaToAlbum skips deleted local item and flushes item merged mid-flight`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.api.albumMediaResponse = { successfulAlbumResponse("alb1") }
        h.albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 1, name = "Album"))
        h.mediaRepo.upsertAll(
            listOf(
                MediaEntity(
                    id = "cloud_c1",
                    cloudId = "c1",
                    syncStatus = SyncStatus.CLOUD_ONLY,
                ),
                MediaEntity(
                    id = "local_deleted",
                    localContentUri = "content://media/deleted",
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
                MediaEntity(
                    id = "local_merged",
                    localContentUri = "content://media/merged",
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
                MediaEntity(
                    id = "local_still",
                    localContentUri = "content://media/still",
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            ),
        )

        // Simulate concurrent deletion and PassTwoReconciler merge while cloud_c1 POST runs.
        var simulatedRace = false
        h.api.onAddMediaToAlbum = { _, _ ->
            if (!simulatedRace) {
                simulatedRace = true
                runBlocking {
                    h.mediaRepo.deleteById("local_deleted")
                    h.mediaRepo.deleteById("local_merged")
                    h.mediaRepo.upsert(
                        MediaEntity(
                            id = "cloud_c_merged",
                            cloudId = "c_merged",
                            localContentUri = "content://media/merged",
                            syncStatus = SyncStatus.SYNCED,
                        ),
                    )
                    h.coordinator.redirects["local_merged"] = "cloud_c_merged"
                }
            }
        }

        val outcome = repo.addMediaToAlbum(
            albumId = "alb1",
            mediaIds = listOf("cloud_c1", "local_deleted", "local_merged", "local_still"),
        ).getOrThrow()

        assertEquals(2, outcome.addedCloudCount)
        assertEquals(1, outcome.queuedLocalCount)
        assertEquals(
            listOf(
                "alb1" to listOf("c1"),
                "alb1" to listOf("c_merged"),
            ),
            h.api.addedMediaCalls,
        )
        // Only local_still remains in pending_album_addition; deleted & merged are not orphaned.
        assertEquals(listOf("local_still"), h.pendingStore.getByAlbumId("alb1").map { it.mediaId })
        assertEquals(setOf("local_still"), h.uploadQueue.rows.keys)
        assertEquals(1, h.scheduler.manualEnqueues)
    }

    @Test
    fun `removeMediaFromAlbum drops pending additions locally and deletes server items`() = runTest(testDispatcher) {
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
    fun `changeSortMode passes empty list for sorted modes and current ids for None`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.api.albumMediaResponse = {
            successfulAlbumResponse("alb1", sortMode = "DateDesc", mediaIds = listOf("c1", "c2"))
        }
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
    fun `reorderMedia submits AlbumSort None with orderedCloudIds`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.albumDao.upsertAlbum(AlbumEntity(id = "alb1", ownerId = 1, name = "Manual"))
        h.api.albumMediaResponse = {
            Response.success(
                FullAlbumMediaResponse.newBuilder()
                    .setAlbum(
                        AlbumInfo.newBuilder()
                            .setId("alb1")
                            .setName("Manual")
                            .setOwnerId(1)
                            .setCreatedAt("2026-06-01T10:00:00Z")
                            .setSortMode("None")
                            .build(),
                    )
                    .build(),
            )
        }

        repo.reorderMedia("alb1", listOf("c2", "c1")).getOrThrow()

        val (albumId, request) = h.api.reorderCalls.single()
        assertEquals("alb1", albumId)
        assertEquals(listOf("c2", "c1"), request.mediaItemIds)
        assertEquals(AlbumSort.None, request.sortMode)
    }

    @Test
    fun `listUsers and addCollaborator delegate to API`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.api.listUsersResponse = {
            Response.success(listOf(SmallUserDto(id = 7, name = "Alice", avatarId = "av1")))
        }

        val users = repo.listUsers().getOrThrow()
        assertEquals(listOf(SmallUserDto(id = 7, name = "Alice", avatarId = "av1")), users)

        val collab = repo.addCollaborator("alb1", userId = 7, role = AlbumRole.Contributor).getOrThrow()
        assertEquals(AlbumRole.Contributor, collab.role)
        assertEquals(7, collab.userId)
        assertEquals("alb1", h.api.addedCollaborators.single().first)
    }

    @Test
    fun `onCloudMediaRotated and onCloudMediaDeleted sync album rows, counts, and thumbnails`() = runTest(testDispatcher) {
        val (h, repo) = createHarness()
        h.albumDao.upsertAlbum(
            AlbumEntity(
                id = "alb1",
                ownerId = 1,
                name = "One",
                thumbnailId = "c_old",
                mediaCount = 2,
            ),
        )
        h.albumDao.upsertAlbumMedia(
            listOf(
                AlbumMediaItemEntity(
                    albumId = "alb1",
                    cloudId = "c_old",
                    position = 0,
                    ratio = 1.5f,
                    isVideo = false,
                    hasThumbnails = true,
                ),
                AlbumMediaItemEntity(
                    albumId = "alb1",
                    cloudId = "c_other",
                    position = 1,
                    ratio = 1f,
                    isVideo = false,
                    hasThumbnails = true,
                ),
            ),
        )

        repo.onCloudMediaRotated(oldCloudId = "c_old", newCloudId = "c_new", newRatio = 0.67f)

        assertEquals("c_new", h.albumDao.getAlbum("alb1")?.thumbnailId)
        val rotatedRow = h.albumDao.albumMedia["alb1" to "c_new"]!!
        assertEquals(0.67f, rotatedRow.ratio)
        assertFalse(rotatedRow.hasThumbnails)
        assertNull(h.albumDao.albumMedia["alb1" to "c_old"])

        repo.onCloudMediaDeleted(listOf("c_new"))

        assertNull(h.albumDao.getAlbum("alb1")?.thumbnailId)
        assertEquals(1, h.albumDao.getAlbum("alb1")?.mediaCount)
        assertEquals(listOf("c_other"), h.albumDao.getAlbumMediaCloudIds("alb1"))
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
