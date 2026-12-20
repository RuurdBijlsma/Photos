package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.toTimelineProjection
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.ShareFileStore
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.data.datasource.local.LocalFileOverwriteHelper
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.testing.FakeMediaRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId

class EditMediaDateTimeUseCaseTest {

    @Test
    fun `cloud-only edit sends partial PUT, evicts caches, invalidates coordinator, and syncs`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsert(
            MediaEntity(
                id = "cloud_c1",
                cloudId = "c1",
                syncStatus = SyncStatus.CLOUD_ONLY,
                sortTimestamp = 1_000L,
                yearMonth = 202611,
            ),
        )
        val mutations = FakeDateTimeMutationRepository()
        val fullRes = FakeDateTimeFullResStore()
        val shareCache = FakeDateTimeShareStore()
        val detailsRepo = FakeDateTimeDetailsRepository()
        val coordinator = FakeDateTimeRefreshCoordinator()

        val useCase = EditMediaDateTimeUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeDateTimeOverwriteHelper(),
            fullResFileCache = fullRes,
            shareCache = shareCache,
            mediaDetailsRepository = detailsRepo,
            mediaRefreshCoordinator = coordinator,
        )

        val initial = LocalDateTime.of(2026, 11, 29, 10, 0, 5)
        val edited = LocalDateTime.of(2025, 8, 15, 10, 0, 5)

        val outcome = useCase.commit(
            item = repository.getById("cloud_c1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1", fileName = "one.jpg"),
            initialDateTime = initial,
            editedDateTime = edited,
            initialOffsetSeconds = 3600,
            editedOffsetSeconds = 3600,
        ).getOrThrow()

        assertFalse(outcome.skippedNoOp)
        assertEquals("2025-08-15T10:00:05", mutations.lastRequest?.takenAtLocal)
        assertEquals(PatchField.Ignore, mutations.lastRequest?.timezoneOffsetSeconds)
        assertEquals(listOf("c1"), fullRes.evictedCloudIds)
        assertEquals(listOf("c1", "cloud_c1"), shareCache.evictedIds)
        assertEquals(listOf("c1"), detailsRepo.evictedCloudIds)
        assertEquals(listOf("c1"), coordinator.invalidatedCloudIds)
        assertEquals(1, coordinator.syncCalls)
    }

    @Test
    fun `cloud-only no-op edit skips network call and cache eviction`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsert(
            MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY),
        )
        val mutations = FakeDateTimeMutationRepository()
        val coordinator = FakeDateTimeRefreshCoordinator()
        val useCase = EditMediaDateTimeUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeDateTimeOverwriteHelper(),
            fullResFileCache = FakeDateTimeFullResStore(),
            mediaRefreshCoordinator = coordinator,
        )

        val dt = LocalDateTime.of(2026, 11, 29, 10, 0, 5)
        val outcome = useCase.commit(
            item = repository.getById("cloud_c1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1"),
            initialDateTime = dt,
            editedDateTime = dt,
            initialOffsetSeconds = 3600,
            editedOffsetSeconds = 3600,
        ).getOrThrow()

        assertTrue(outcome.skippedNoOp)
        assertNull(mutations.lastRequest)
        assertEquals(0, coordinator.syncCalls)
    }

    @Test
    fun `synced photo checks consent before PUT, overwrites local file, and clears hash`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/1",
                sizeBytes = 100L,
                blake3Hash = "oldhash",
                autoBackupSuppressed = true,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val mutations = FakeDateTimeMutationRepository()
        val overwrite = FakeDateTimeOverwriteHelper(overwriteSize = 2048L)
        val fullRes = FakeDateTimeFullResStore()
        val shareCache = FakeDateTimeShareStore()
        val coordinator = FakeDateTimeRefreshCoordinator()

        val useCase = EditMediaDateTimeUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = overwrite,
            fullResFileCache = fullRes,
            shareCache = shareCache,
            mediaRefreshCoordinator = coordinator,
        )

        val initial = LocalDateTime.of(2026, 11, 29, 10, 0, 0)
        val outcome = useCase.commit(
            item = repository.getById("local_1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1", fileName = "photo.jpg"),
            initialDateTime = initial,
            editedDateTime = initial,
            initialOffsetSeconds = 3600,
            editedOffsetSeconds = 7200,
            verifyWriteConsent = { true },
        ).getOrThrow()

        assertNull(mutations.lastRequest?.takenAtLocal)
        assertEquals(PatchField.Value(7200), mutations.lastRequest?.timezoneOffsetSeconds)
        assertTrue(outcome.localOverwriteSucceeded)
        assertEquals(2048L, outcome.updatedSizeBytes)
        assertEquals("content://media/1", overwrite.overwrittenUri)
        assertEquals(listOf("c1"), fullRes.evictedCloudIds)
        assertEquals(listOf("c1", "local_1"), shareCache.evictedIds)
        assertEquals(listOf("local_1"), coordinator.clearedStaleIds)
        assertEquals(1, coordinator.syncCalls)

        val row = repository.getById("local_1")!!
        assertEquals(2048L, row.sizeBytes)
        assertNull(row.blake3Hash)
        assertFalse(row.autoBackupSuppressed)
    }

    @Test
    fun `synced photo aborts before PUT when write consent is denied`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/1",
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val mutations = FakeDateTimeMutationRepository()
        val useCase = EditMediaDateTimeUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeDateTimeOverwriteHelper(),
            fullResFileCache = FakeDateTimeFullResStore(),
        )

        val result = useCase.commit(
            item = repository.getById("local_1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1"),
            initialDateTime = LocalDateTime.of(2026, 11, 29, 10, 0, 0),
            editedDateTime = LocalDateTime.of(2026, 11, 30, 10, 0, 0),
            initialOffsetSeconds = 3600,
            editedOffsetSeconds = 3600,
            verifyWriteConsent = { false },
        )

        assertTrue(result.exceptionOrNull() is WriteConsentDeniedException)
        assertNull(mutations.lastRequest)
    }

    @Test
    fun `synced photo marks stale when post-PUT local overwrite fails`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/1",
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val coordinator = FakeDateTimeRefreshCoordinator()
        val useCase = EditMediaDateTimeUseCase(
            mediaRepository = repository,
            mediaMutationRepository = FakeDateTimeMutationRepository(),
            localFileOverwriteHelper = FakeDateTimeOverwriteHelper(overwriteSize = null),
            fullResFileCache = FakeDateTimeFullResStore(),
            mediaRefreshCoordinator = coordinator,
        )

        val outcome = useCase.commit(
            item = repository.getById("local_1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1", fileName = "photo.jpg"),
            initialDateTime = LocalDateTime.of(2026, 11, 29, 10, 0, 0),
            editedDateTime = LocalDateTime.of(2026, 11, 30, 10, 0, 0),
            initialOffsetSeconds = 3600,
            editedOffsetSeconds = 3600,
        ).getOrThrow()

        assertFalse(outcome.localOverwriteSucceeded)
        assertEquals(listOf("local_1"), coordinator.markedStaleIds)
        assertEquals(1, coordinator.syncCalls)
    }

    @Test
    fun `synced video sends PUT and skips local overwrite`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsert(
            MediaEntity(
                id = "local_v1",
                cloudId = "v1",
                localContentUri = "content://media/video/1",
                isVideo = true,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val mutations = FakeDateTimeMutationRepository()
        val overwrite = FakeDateTimeOverwriteHelper(overwriteSize = 9999L)
        val fullRes = FakeDateTimeFullResStore()
        val shareCache = FakeDateTimeShareStore()
        val coordinator = FakeDateTimeRefreshCoordinator()

        val useCase = EditMediaDateTimeUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = overwrite,
            fullResFileCache = fullRes,
            shareCache = shareCache,
            mediaRefreshCoordinator = coordinator,
        )

        val outcome = useCase.commit(
            item = repository.getById("local_v1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "v1", isVideo = true, fileName = "clip.mp4"),
            initialDateTime = LocalDateTime.of(2026, 11, 29, 10, 0, 0),
            editedDateTime = LocalDateTime.of(2026, 11, 28, 10, 0, 0),
            initialOffsetSeconds = 3600,
            editedOffsetSeconds = 3600,
            verifyWriteConsent = { false }, // Should not be asked for synced videos.
        ).getOrThrow()

        assertTrue(outcome.localOverwriteSucceeded)
        assertNull(overwrite.overwrittenUri)
        assertTrue(fullRes.evictedCloudIds.isEmpty())
        assertEquals(listOf("v1", "local_v1"), shareCache.evictedIds)
        assertEquals("2026-11-28T10:00:00", mutations.lastRequest?.takenAtLocal)
        assertEquals(1, coordinator.syncCalls)
    }

    @Test
    fun `local-only photo writes EXIF datetime and system offset and updates Room`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/1",
                sortTimestamp = 1_000L,
                timezoneOffsetMinutes = 0,
                yearMonth = 202611,
                sizeBytes = 100L,
                blake3Hash = "oldhash",
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val overwrite = FakeDateTimeOverwriteHelper(dateTimeSize = 4096L)
        val shareCache = FakeDateTimeShareStore()
        val zone = ZoneId.of("Europe/Amsterdam")

        val useCase = EditMediaDateTimeUseCase(
            mediaRepository = repository,
            mediaMutationRepository = FakeDateTimeMutationRepository(),
            localFileOverwriteHelper = overwrite,
            fullResFileCache = FakeDateTimeFullResStore(),
            shareCache = shareCache,
            zoneProvider = { zone },
        )

        val edited = LocalDateTime.of(2024, 7, 15, 18, 30, 45)
        val expectedInstant = edited.atZone(zone).toInstant().toEpochMilli()

        val outcome = useCase.commit(
            item = repository.getById("local_1")!!.toTimelineProjection(),
            details = null,
            initialDateTime = LocalDateTime.of(2026, 11, 29, 10, 0, 0),
            editedDateTime = edited,
            initialOffsetSeconds = null,
            editedOffsetSeconds = null,
        ).getOrThrow()

        assertEquals("2024:07:15 18:30:45", overwrite.writtenExifDateTime)
        // July in Europe/Amsterdam is CEST (+02:00).
        assertEquals("+02:00", overwrite.writtenExifOffset)
        assertEquals(expectedInstant, outcome.updatedSortTimestamp)
        assertEquals(120, outcome.updatedTimezoneOffsetMinutes)
        assertEquals(202407, outcome.updatedYearMonth)
        assertEquals(4096L, outcome.updatedSizeBytes)
        assertEquals(listOf("local_1"), shareCache.evictedIds)

        val row = repository.getById("local_1")!!
        assertEquals(expectedInstant, row.sortTimestamp)
        assertEquals(120, row.timezoneOffsetMinutes)
        assertEquals(202407, row.yearMonth)
        assertEquals(4096L, row.sizeBytes)
        assertNull(row.blake3Hash)
    }

    @Test
    fun `missing server item and local-only video fail cleanly`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsertAll(
            listOf(
                MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY),
                MediaEntity(
                    id = "local_v1",
                    localContentUri = "content://media/video/1",
                    isVideo = true,
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            ),
        )
        val mutations = FakeDateTimeMutationRepository()
        val useCase = EditMediaDateTimeUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeDateTimeOverwriteHelper(),
            fullResFileCache = FakeDateTimeFullResStore(),
        )

        val missingResult = useCase.commit(
            item = repository.getById("cloud_c1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1", missingSince = "2026-01-01"),
            initialDateTime = LocalDateTime.of(2026, 11, 29, 10, 0, 0),
            editedDateTime = LocalDateTime.of(2026, 11, 30, 10, 0, 0),
            initialOffsetSeconds = 0,
            editedOffsetSeconds = 0,
        )
        assertTrue(missingResult.isFailure)
        assertNull(mutations.lastRequest)

        val localVideoResult = useCase.commit(
            item = repository.getById("local_v1")!!.toTimelineProjection(),
            details = null,
            initialDateTime = LocalDateTime.of(2026, 11, 29, 10, 0, 0),
            editedDateTime = LocalDateTime.of(2026, 11, 30, 10, 0, 0),
            initialOffsetSeconds = null,
            editedOffsetSeconds = null,
        )
        assertTrue(localVideoResult.isFailure)
    }
}

private class FakeDateTimeMutationRepository(
    private val failure: Throwable? = null,
) : MediaMutationRepository {
    var lastRequest: UpdateMediaItemRequestDto? = null

    override suspend fun updateItem(
        cloudId: String,
        request: UpdateMediaItemRequestDto,
    ): Result<String> {
        lastRequest = request
        return failure?.let { Result.failure(it) } ?: Result.success(cloudId)
    }

    override suspend fun reprocess(cloudId: String): Result<Unit> = Result.success(Unit)

    override suspend fun softDelete(cloudIds: List<String>): Result<Unit> = Result.success(Unit)

    override suspend fun restore(cloudIds: List<String>): Result<Unit> = Result.success(Unit)

    override suspend fun hardDelete(
        cloudIds: List<String>,
        onChunkConfirmed: suspend (List<String>) -> Unit,
    ): Result<Unit> = Result.success(Unit)
}

private class FakeDateTimeOverwriteHelper(
    private val overwriteSize: Long? = 100L,
    private val dateTimeSize: Long? = 100L,
) : LocalFileOverwriteHelper {
    var overwrittenUri: String? = null
    var writtenExifDateTime: String? = null
    var writtenExifOffset: String? = null

    override suspend fun writeOrientation(contentUri: String, orientation: Int): Long? = 100L

    override suspend fun writeDateTime(
        contentUri: String,
        exifDateTime: String,
        exifOffset: String,
    ): Long? {
        writtenExifDateTime = exifDateTime
        writtenExifOffset = exifOffset
        return dateTimeSize
    }

    override suspend fun overwriteFromCloud(
        cloudId: String,
        contentUri: String,
        fileName: String?,
    ): Long? {
        overwrittenUri = contentUri
        return overwriteSize
    }
}

private class FakeDateTimeFullResStore : FullResFileStore {
    val evictedCloudIds = mutableListOf<String>()

    override fun peek(cloudId: String): File? = null
    override suspend fun get(cloudId: String, fileName: String?): File? = null
    override suspend fun evict(cloudId: String) {
        evictedCloudIds += cloudId
    }

    override suspend fun clear() = Unit
}

private class FakeDateTimeShareStore : ShareFileStore {
    val evictedIds = mutableListOf<String>()

    override suspend fun evict(id: String) {
        evictedIds += id
    }
}

private class FakeDateTimeDetailsRepository : MediaDetailsRepository {
    val evictedCloudIds = mutableListOf<String>()

    override fun peek(cloudId: String): MediaDetails? = null
    override suspend fun get(cloudId: String): MediaDetails? = null
    override fun evict(cloudIds: Collection<String>) {
        evictedCloudIds += cloudIds
    }

    override fun clear() = Unit
}

private class FakeDateTimeRefreshCoordinator : MediaRefreshCoordinator {
    val invalidatedCloudIds = mutableListOf<String>()
    val markedStaleIds = mutableListOf<String>()
    val clearedStaleIds = mutableListOf<String>()
    var syncCalls = 0

    override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
        invalidatedCloudIds += upserted
    }

    override fun markLocalOverwriteStale(mediaId: String) {
        markedStaleIds += mediaId
    }

    override fun clearLocalOverwriteStale(mediaId: String) {
        clearedStaleIds += mediaId
    }

    override suspend fun syncNowAndAwait() {
        syncCalls++
    }
}
