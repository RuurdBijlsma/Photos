package dev.ruurd.photos.domain.usecase

import android.content.Intent
import dev.ruurd.photos.core.common.MediaFileSharer
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.MediaShareItem
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.image.MemoryCacheKeyRegistry
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.repository.BackupWorkConstraints
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.UploadWorkPolicy
import dev.ruurd.photos.domain.repository.UploadWorkState
import dev.ruurd.photos.testing.FakeDeviceMediaDeleter
import dev.ruurd.photos.testing.FakeFullResFileStore
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakeShareFileStore
import dev.ruurd.photos.testing.FakeUploadQueueStore
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaSelectionUseCaseTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private fun projection(
        id: String,
        cloudId: String? = id.removePrefix("cloud_").takeIf { id.startsWith("cloud_") },
        localContentUri: String? = null,
    ): TimelineMediaProjection = TimelineMediaProjection(
        id = id,
        cloudId = cloudId,
        localContentUri = localContentUri,
        yearMonth = 202611,
        ratio = 1.5f,
        isVideo = false,
        durationMs = null,
        hasThumbnails = true,
        syncStatus = if (localContentUri == null) SyncStatus.CLOUD_ONLY else SyncStatus.SYNCED,
        sortTimestamp = 1000L,
    )

    private fun TestScope.useCase(
        repo: FakeMediaRepository = FakeMediaRepository(),
        details: MapMediaDetailsRepository = MapMediaDetailsRepository(emptyMap()),
        sharer: RecordingMediaFileSharer = RecordingMediaFileSharer(),
        coordinator: MediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
    ): MediaSelectionUseCase {
        val uploadQueue = FakeUploadQueueStore()
        return MediaSelectionUseCase(
            mediaRepository = repo,
            mediaDetailsRepository = details,
            mediaFileSharer = sharer,
            enqueueBackupUseCase = EnqueueBackupUseCase(
                mediaRepository = repo,
                uploadQueueStore = uploadQueue,
                backupPreferencesSource = object : BackupPreferencesSource {
                    override val preferences: StateFlow<BackupPreferences> = MutableStateFlow(BackupPreferences())
                    override suspend fun setAutoBackupEnabled(enabled: Boolean) = Unit
                    override suspend fun setWifiOnly(enabled: Boolean) = Unit
                    override suspend fun setWhileChargingOnly(enabled: Boolean) = Unit
                    override suspend fun setAllowRoaming(enabled: Boolean) = Unit
                },
                backupWorkScheduler = object : BackupWorkScheduler {
                    override suspend fun currentUploadWorkState(): UploadWorkState = UploadWorkState.NONE
                    override suspend fun enqueueUpload(
                        policy: UploadWorkPolicy,
                        constraints: BackupWorkConstraints,
                        foregroundManual: Boolean,
                        overrideAutoConstraints: Boolean,
                    ) = Unit

                    override fun ensureLocalScanScheduled() = Unit
                    override suspend fun cancelAllWork() = Unit
                },
            ),
            deleteMediaUseCase = DeleteMediaUseCase(
                mediaRepository = repo,
                mediaMutationRepository = object : MediaMutationRepository {
                    override suspend fun updateItem(
                        cloudId: String,
                        request: UpdateMediaItemRequestDto,
                    ): Result<String> = Result.success(cloudId)

                    override suspend fun reprocess(cloudId: String): Result<Unit> = Result.success(Unit)
                    override suspend fun softDelete(cloudIds: List<String>): Result<Unit> = Result.success(Unit)
                    override suspend fun restore(cloudIds: List<String>): Result<Unit> = Result.success(Unit)

                    override suspend fun hardDelete(
                        cloudIds: List<String>,
                        onChunkConfirmed: suspend (List<String>) -> Unit,
                    ): Result<Unit> = Result.success(Unit)
                },
                uploadQueueStore = uploadQueue,
                deviceMediaDeleter = FakeDeviceMediaDeleter(),
                mediaDetailsRepository = details,
                fullResFileCache = FakeFullResFileStore(),
                shareCache = FakeShareFileStore(),
                memoryCacheKeyRegistry = MemoryCacheKeyRegistry(),
                mediaRefreshCoordinator = coordinator,
                dispatchers = dispatchers,
                isOnline = { true },
                appScope = backgroundScope,
            ),
            dispatchers = dispatchers,
            mediaRefreshCoordinator = coordinator,
        )
    }

    @Test
    fun `shareProjections shares cloud-only items absent from Room and fetches cloud details`() = testScope.runTest {
        val repo = FakeMediaRepository()
        val details = MapMediaDetailsRepository(
            mapOf("c1" to MediaDetails(cloudId = "c1", fileName = "one.jpg", mimeType = "image/jpeg")),
        )
        val sharer = RecordingMediaFileSharer()
        val useCase = useCase(repo = repo, details = details, sharer = sharer)

        assertNull(useCase.shareProjections(listOf(projection("cloud_c1"))))

        val shared = requireNotNull(sharer.shared)
        assertEquals(1, shared.size)
        assertEquals("cloud_c1", shared.single().item.id)
        assertEquals("one.jpg", shared.single().details?.fileName)
        assertEquals(listOf("c1"), details.requested)
    }

    @Test
    fun `shareProjections filters missing cloud items and sourceless projections and empty input`() = testScope.runTest {
        val details = MapMediaDetailsRepository(
            mapOf(
                "c1" to MediaDetails(
                    cloudId = "c1",
                    missingSince = "2026-01-01T00:00:00Z",
                ),
            ),
        )
        val sharer = RecordingMediaFileSharer()
        val useCase = useCase(details = details, sharer = sharer)

        assertNull(useCase.shareProjections(emptyList()))
        assertNull(useCase.share(emptyList()))
        assertNull(
            useCase.shareProjections(
                listOf(
                    projection("cloud_c1"),
                    projection(id = "local_1", cloudId = null, localContentUri = null),
                ),
            ),
        )
        assertNull(sharer.shared)
    }

    @Test
    fun `share shares Room rows locally and prefers cloud details when local overwrite is stale`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/1",
                yearMonth = 202611,
                sortTimestamp = 1000L,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val details = MapMediaDetailsRepository(
            mapOf("c1" to MediaDetails(cloudId = "c1", fileName = "one.jpg", mimeType = "image/jpeg")),
        )
        val sharer = RecordingMediaFileSharer()
        val coordinator = FakeMediaRefreshCoordinator()
        val useCase = useCase(repo = repo, details = details, sharer = sharer, coordinator = coordinator)

        useCase.share(listOf("local_1"))

        val localShare = requireNotNull(sharer.shared).single()
        assertEquals("local_1", localShare.item.id)
        assertNull(localShare.details)
        assertFalse(localShare.preferCloud)
        assertTrue(details.requested.isEmpty())

        coordinator.markLocalOverwriteStale("local_1")
        useCase.share(listOf("local_1"))

        val cloudShare = requireNotNull(sharer.shared).single()
        assertTrue(cloudShare.preferCloud)
        assertEquals("one.jpg", cloudShare.details?.fileName)
        assertEquals(listOf("c1"), details.requested)
    }
}

private class RecordingMediaFileSharer : MediaFileSharer {
    var shared: List<MediaShareItem>? = null

    override suspend fun shareIntent(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        preferCloud: Boolean,
    ): Intent? = null

    override suspend fun shareMultipleIntent(items: List<MediaShareItem>): Intent? {
        shared = items
        return null
    }

    override suspend fun copyToClipboard(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        preferCloud: Boolean,
    ): Boolean = false

    override suspend fun wallpaperIntent(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        preferCloud: Boolean,
    ): Intent? = null
}

private class MapMediaDetailsRepository(
    private val items: Map<String, MediaDetails>,
) : MediaDetailsRepository {
    val requested = mutableListOf<String>()

    override fun peek(cloudId: String): MediaDetails? = items[cloudId]

    override suspend fun get(cloudId: String): MediaDetails? {
        requested += cloudId
        return items[cloudId]
    }

    override fun evict(cloudIds: Collection<String>) = Unit

    override fun clear() = Unit
}
