package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.toTimelineProjection
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.ShareFileStore
import dev.ruurd.photos.core.network.dto.GpsEditDto
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.data.datasource.local.LocalFileOverwriteHelper
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.testing.FakeMediaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EditMediaLocationUseCaseTest {

    @Test
    fun `cloud-only edit sends partial gps PUT, evicts caches, invalidates coordinator, and syncs`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsert(
            MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY),
        )
        val mutations = FakeLocationMutationRepository()
        val fullRes = FakeLocationFullResStore()
        val shareCache = FakeLocationShareStore()
        val detailsRepo = FakeLocationDetailsRepository()
        val coordinator = FakeLocationRefreshCoordinator()

        val useCase = EditMediaLocationUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeLocationOverwriteHelper(),
            fullResFileCache = fullRes,
            shareCache = shareCache,
            mediaDetailsRepository = detailsRepo,
            mediaRefreshCoordinator = coordinator,
        )

        val outcome = useCase.commit(
            item = repository.getById("cloud_c1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1", fileName = "one.jpg"),
            initialLatitude = null,
            initialLongitude = null,
            editedLatitude = 52.3676,
            editedLongitude = 4.9041,
        ).getOrThrow()

        assertFalse(outcome.skippedNoOp)
        assertEquals(PatchField.Value(GpsEditDto(52.3676, 4.9041)), mutations.lastRequest?.gps)
        assertEquals(PatchField.Ignore, mutations.lastRequest?.userCaption)
        assertEquals(PatchField.Ignore, mutations.lastRequest?.timezoneOffsetSeconds)
        assertNull(mutations.lastRequest?.takenAtLocal)
        assertEquals(listOf("c1"), fullRes.evictedCloudIds)
        assertEquals(listOf("c1", "cloud_c1"), shareCache.evictedIds)
        assertEquals(listOf("c1"), detailsRepo.evictedCloudIds)
        assertEquals(listOf("c1"), coordinator.invalidatedCloudIds)
        assertEquals(1, coordinator.syncCalls)
        assertEquals(52.3676, outcome.updatedLatitude)
        assertEquals(4.9041, outcome.updatedLongitude)
    }

    @Test
    fun `cloud-only remove sends SetNull and no-op skips PUT and evictions`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsert(
            MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY),
        )
        val mutations = FakeLocationMutationRepository()
        val fullRes = FakeLocationFullResStore()
        val shareCache = FakeLocationShareStore()
        val coordinator = FakeLocationRefreshCoordinator()
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeLocationOverwriteHelper(),
            fullResFileCache = fullRes,
            shareCache = shareCache,
            mediaRefreshCoordinator = coordinator,
        )
        val item = repository.getById("cloud_c1")!!.toTimelineProjection()

        useCase.commit(
            item = item,
            details = MediaDetails(cloudId = "c1"),
            initialLatitude = 52.0,
            initialLongitude = 4.0,
            editedLatitude = null,
            editedLongitude = null,
        ).getOrThrow()
        assertEquals(PatchField.SetNull, mutations.lastRequest?.gps)
        assertEquals(listOf("c1"), fullRes.evictedCloudIds)

        mutations.lastRequest = null
        val noOpFullRes = FakeLocationFullResStore()
        val noOpShare = FakeLocationShareStore()
        val noOp = EditMediaLocationUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeLocationOverwriteHelper(),
            fullResFileCache = noOpFullRes,
            shareCache = noOpShare,
            mediaRefreshCoordinator = coordinator,
        ).commit(
            item = item,
            details = MediaDetails(cloudId = "c1"),
            initialLatitude = 52.0,
            initialLongitude = 4.0,
            editedLatitude = 52.0,
            editedLongitude = 4.0,
        ).getOrThrow()

        assertTrue(noOp.skippedNoOp)
        assertNull(mutations.lastRequest)
        assertTrue(noOpFullRes.evictedCloudIds.isEmpty())
        assertTrue(noOpShare.evictedIds.isEmpty())
        assertEquals(1, coordinator.syncCalls)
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
        val mutations = FakeLocationMutationRepository()
        val overwrite = FakeLocationOverwriteHelper()
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = overwrite,
            fullResFileCache = FakeLocationFullResStore(),
        )

        val result = useCase.commit(
            item = repository.getById("local_1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1"),
            initialLatitude = null,
            initialLongitude = null,
            editedLatitude = 52.0,
            editedLongitude = 4.0,
            verifyWriteConsent = { false },
        )

        assertTrue(result.exceptionOrNull() is WriteConsentDeniedException)
        assertNull(mutations.lastRequest)
        assertNull(overwrite.overwrittenUri)
    }

    @Test
    fun `synced photo requests consent before PUT, overwrites from cloud, and updates Room`() = runTest {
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
        val events = mutableListOf<String>()
        val mutations = FakeLocationMutationRepository(events = events)
        val overwrite = FakeLocationOverwriteHelper(overwriteSize = 4096L)
        val fullRes = FakeLocationFullResStore()
        val shareCache = FakeLocationShareStore()
        val coordinator = FakeLocationRefreshCoordinator()

        val useCase = EditMediaLocationUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = overwrite,
            fullResFileCache = fullRes,
            shareCache = shareCache,
            mediaRefreshCoordinator = coordinator,
        )

        val outcome = useCase.commit(
            item = repository.getById("local_1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1", fileName = "photo.jpg"),
            initialLatitude = 52.0,
            initialLongitude = 4.0,
            editedLatitude = 53.0,
            editedLongitude = 5.0,
            verifyWriteConsent = {
                events += "consent"
                true
            },
        ).getOrThrow()

        assertEquals(listOf("consent", "put"), events)
        assertEquals(PatchField.Value(GpsEditDto(53.0, 5.0)), mutations.lastRequest?.gps)
        assertTrue(outcome.localOverwriteSucceeded)
        assertEquals(4096L, outcome.updatedSizeBytes)
        assertEquals("content://media/1", overwrite.overwrittenUri)
        assertEquals(listOf("c1"), fullRes.evictedCloudIds)
        assertEquals(listOf("c1", "local_1"), shareCache.evictedIds)
        assertEquals(listOf("local_1"), coordinator.clearedStaleIds)
        assertEquals(1, coordinator.syncCalls)

        val row = repository.getById("local_1")!!
        assertEquals(4096L, row.sizeBytes)
        assertFalse(row.autoBackupSuppressed)
        assertNull(row.blake3Hash)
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
        val coordinator = FakeLocationRefreshCoordinator()
        val mutations = FakeLocationMutationRepository()
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = FakeLocationOverwriteHelper(overwriteSize = null),
            fullResFileCache = FakeLocationFullResStore(),
            mediaRefreshCoordinator = coordinator,
        )

        val outcome = useCase.commit(
            item = repository.getById("local_1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1", fileName = "photo.jpg"),
            initialLatitude = null,
            initialLongitude = null,
            editedLatitude = 52.0,
            editedLongitude = 4.0,
        ).getOrThrow()

        assertFalse(outcome.localOverwriteSucceeded)
        assertEquals(listOf("local_1"), coordinator.markedStaleIds)
        assertEquals(1, coordinator.syncCalls)
        assertEquals(PatchField.Value(GpsEditDto(52.0, 4.0)), mutations.lastRequest?.gps)
    }

    @Test
    fun `synced video sends PUT and skips consent, overwrite, and full-res eviction`() = runTest {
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
        val mutations = FakeLocationMutationRepository()
        val overwrite = FakeLocationOverwriteHelper(overwriteSize = 9999L)
        val fullRes = FakeLocationFullResStore()
        val shareCache = FakeLocationShareStore()
        val coordinator = FakeLocationRefreshCoordinator()
        val useCase = EditMediaLocationUseCase(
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
            initialLatitude = null,
            initialLongitude = null,
            editedLatitude = 52.0,
            editedLongitude = 4.0,
            verifyWriteConsent = { error("must not be asked") },
        ).getOrThrow()

        assertTrue(outcome.localOverwriteSucceeded)
        assertNull(overwrite.overwrittenUri)
        assertTrue(fullRes.evictedCloudIds.isEmpty())
        assertEquals(listOf("v1", "local_v1"), shareCache.evictedIds)
        assertEquals(PatchField.Value(GpsEditDto(52.0, 4.0)), mutations.lastRequest?.gps)
        assertEquals(1, coordinator.syncCalls)
    }

    @Test
    fun `local-only photo writes gps and updates Room`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/1",
                sizeBytes = 100L,
                blake3Hash = "old",
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val overwrite = FakeLocationOverwriteHelper(writeGpsSize = 2048L)
        val shareCache = FakeLocationShareStore()
        val mutations = FakeLocationMutationRepository()
        val coordinator = FakeLocationRefreshCoordinator()
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = overwrite,
            fullResFileCache = FakeLocationFullResStore(),
            shareCache = shareCache,
            mediaRefreshCoordinator = coordinator,
        )

        val outcome = useCase.commit(
            item = repository.getById("local_1")!!.toTimelineProjection(),
            details = null,
            initialLatitude = null,
            initialLongitude = null,
            editedLatitude = 52.3676,
            editedLongitude = 4.9041,
        ).getOrThrow()

        assertEquals(Triple("content://media/1", 52.3676, 4.9041), overwrite.writtenGps)
        assertEquals(2048L, outcome.updatedSizeBytes)
        assertEquals(52.3676, outcome.updatedLatitude)
        assertEquals(4.9041, outcome.updatedLongitude)
        assertEquals(listOf("local_1"), shareCache.evictedIds)
        assertNull(mutations.lastRequest)
        assertEquals(0, coordinator.syncCalls)

        val row = repository.getById("local_1")!!
        assertEquals(2048L, row.sizeBytes)
        assertNull(row.blake3Hash)
    }

    @Test
    fun `local-only remove clears gps and no-op skips write`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsert(
            MediaEntity(
                id = "local_1",
                localContentUri = "content://media/1",
                syncStatus = SyncStatus.LOCAL_ONLY,
            ),
        )
        val overwrite = FakeLocationOverwriteHelper(removeGpsSize = 1024L)
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repository,
            mediaMutationRepository = FakeLocationMutationRepository(),
            localFileOverwriteHelper = overwrite,
            fullResFileCache = FakeLocationFullResStore(),
        )
        val item = repository.getById("local_1")!!.toTimelineProjection()

        val removed = useCase.commit(
            item = item,
            details = null,
            initialLatitude = 52.0,
            initialLongitude = 4.0,
            editedLatitude = null,
            editedLongitude = null,
        ).getOrThrow()
        assertEquals(listOf("content://media/1"), overwrite.removedGpsUris)
        assertNull(removed.updatedLatitude)
        assertNull(removed.updatedLongitude)
        assertEquals(1024L, removed.updatedSizeBytes)

        val noOp = useCase.commit(
            item = item,
            details = null,
            initialLatitude = 52.0,
            initialLongitude = 4.0,
            editedLatitude = 52.0,
            editedLongitude = 4.0,
        ).getOrThrow()
        assertTrue(noOp.skippedNoOp)
        assertNull(overwrite.writtenGps)
        assertEquals(1, overwrite.removedGpsUris.size)
    }

    @Test
    fun `invalid coordinates, missing server item, local-only video, and cancellation behave cleanly`() = runTest {
        val repository = FakeMediaRepository()
        repository.upsertAll(
            listOf(
                MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY),
                MediaEntity(
                    id = "local_1",
                    localContentUri = "content://media/1",
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
                MediaEntity(
                    id = "local_v1",
                    localContentUri = "content://media/video/1",
                    isVideo = true,
                    syncStatus = SyncStatus.LOCAL_ONLY,
                ),
            ),
        )
        val mutations = FakeLocationMutationRepository()
        val overwrite = FakeLocationOverwriteHelper()
        val useCase = EditMediaLocationUseCase(
            mediaRepository = repository,
            mediaMutationRepository = mutations,
            localFileOverwriteHelper = overwrite,
            fullResFileCache = FakeLocationFullResStore(),
        )

        val invalid = useCase.commit(
            item = repository.getById("cloud_c1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1"),
            initialLatitude = null,
            initialLongitude = null,
            editedLatitude = 91.0,
            editedLongitude = 4.0,
        )
        assertTrue(invalid.isFailure)
        assertNull(mutations.lastRequest)

        val missing = useCase.commit(
            item = repository.getById("cloud_c1")!!.toTimelineProjection(),
            details = MediaDetails(cloudId = "c1", missingSince = "2026-01-01"),
            initialLatitude = null,
            initialLongitude = null,
            editedLatitude = 52.0,
            editedLongitude = 4.0,
        )
        assertTrue(missing.isFailure)
        assertNull(mutations.lastRequest)

        val localVideo = useCase.commit(
            item = repository.getById("local_v1")!!.toTimelineProjection(),
            details = null,
            initialLatitude = null,
            initialLongitude = null,
            editedLatitude = 52.0,
            editedLongitude = 4.0,
        )
        assertTrue(localVideo.isFailure)
        assertNull(overwrite.writtenGps)

        overwrite.writeGpsError = CancellationException("cancelled")
        val cancelled = runCatching {
            useCase.commit(
                item = repository.getById("local_1")!!.toTimelineProjection(),
                details = null,
                initialLatitude = null,
                initialLongitude = null,
                editedLatitude = 52.0,
                editedLongitude = 4.0,
            ).getOrThrow()
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
    }
}

private class FakeLocationMutationRepository(
    private val events: MutableList<String>? = null,
    private val failure: Throwable? = null,
) : MediaMutationRepository {
    var lastRequest: UpdateMediaItemRequestDto? = null

    override suspend fun updateItem(
        cloudId: String,
        request: UpdateMediaItemRequestDto,
    ): Result<String> {
        lastRequest = request
        events?.add("put")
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

private class FakeLocationOverwriteHelper(
    private val overwriteSize: Long? = 100L,
    private val writeGpsSize: Long? = 100L,
    private val removeGpsSize: Long? = 100L,
) : LocalFileOverwriteHelper {
    var overwrittenUri: String? = null
    var writtenGps: Triple<String, Double, Double>? = null
    val removedGpsUris = mutableListOf<String>()
    var writeGpsError: Throwable? = null

    override suspend fun writeOrientation(contentUri: String, orientation: Int): Long? = 100L

    override suspend fun writeGps(contentUri: String, latitude: Double, longitude: Double): Long? {
        writeGpsError?.let { throw it }
        writtenGps = Triple(contentUri, latitude, longitude)
        return writeGpsSize
    }

    override suspend fun removeGps(contentUri: String): Long? {
        removedGpsUris += contentUri
        return removeGpsSize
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

private class FakeLocationFullResStore : FullResFileStore {
    val evictedCloudIds = mutableListOf<String>()

    override fun peek(cloudId: String): File? = null
    override suspend fun get(cloudId: String, fileName: String?): File? = null
    override suspend fun evict(cloudId: String) {
        evictedCloudIds += cloudId
    }

    override suspend fun clear() = Unit
}

private class FakeLocationShareStore : ShareFileStore {
    val evictedIds = mutableListOf<String>()

    override suspend fun evict(id: String) {
        evictedIds += id
    }
}

private class FakeLocationDetailsRepository : MediaDetailsRepository {
    val evictedCloudIds = mutableListOf<String>()

    override fun peek(cloudId: String): MediaDetails? = null
    override suspend fun get(cloudId: String): MediaDetails? = null
    override fun evict(cloudIds: Collection<String>) {
        evictedCloudIds += cloudIds
    }

    override fun clear() = Unit
}

private class FakeLocationRefreshCoordinator : MediaRefreshCoordinator {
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
