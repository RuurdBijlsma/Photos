package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.testing.FakeMediaRefreshCoordinator
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteTimelineProjectionSourceTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val dispatchers = TestAppDispatchers(testDispatcher)

    @Test
    fun `removes items on deletedCloudIds and ignores deletes when removeOnCloudDelete is false`() = testScope.runTest {
        val repo = FakeMediaRepository()
        val coordinator = FakeMediaRefreshCoordinator()
        val librarySource = RemoteTimelineProjectionSource(
            mediaRepository = repo,
            mediaRefreshCoordinator = coordinator,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        val binSource = RemoteTimelineProjectionSource(
            mediaRepository = repo,
            mediaRefreshCoordinator = coordinator,
            scope = backgroundScope,
            dispatchers = dispatchers,
            linkLocalCopies = false,
            removeOnCloudDelete = false,
        )
        runCurrent()

        assertTrue(librarySource.state.value is TimelineProjectionState.Loading)

        val initial = persistentListOf(cloudProj("c1"), cloudProj("c2"))
        librarySource.setItems(initial)
        binSource.setItems(initial)

        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = listOf("c1"))
        runCurrent()

        val loaded = librarySource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c2"), loaded.items.map { it.id })

        val binLoaded = binSource.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c1", "cloud_c2"), binLoaded.items.map { it.id })
    }

    @Test
    fun `refreshes items from Room on upsertedCloudIds and resorts BY_MONTH`() = testScope.runTest {
        val repo = FakeMediaRepository()
        val coordinator = FakeMediaRefreshCoordinator()
        val source = RemoteTimelineProjectionSource(
            mediaRepository = repo,
            mediaRefreshCoordinator = coordinator,
            scope = backgroundScope,
            dispatchers = dispatchers,
            groupingMode = TimelineGroupingMode.BY_MONTH,
        )
        runCurrent()

        source.hydrateAndSet(
            listOf(
                SimpleTimelineItem.newBuilder()
                    .setId("c2")
                    .setRatio(1.5f)
                    .setSortTimestamp(2_000L)
                    .setHasThumbnails(true)
                    .build(),
                SimpleTimelineItem.newBuilder()
                    .setId("c1")
                    .setRatio(1.5f)
                    .setSortTimestamp(1_000L)
                    .setHasThumbnails(false)
                    .build(),
            ),
        )

        // Room receives a local SYNCED match + newer capture date for c1 (moving it ahead of c2).
        repo.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/1",
                yearMonth = 202612,
                sortTimestamp = 5_000L,
                ratio = 1.5f,
                hasThumbnails = true,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        coordinator.onCloudItemsChanged(upserted = listOf("c1"), deleted = emptyList())
        runCurrent()

        val loaded = source.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("local_1", "cloud_c2"), loaded.items.map { it.id })
        assertEquals("content://media/1", loaded.items.first().localContentUri)
        assertTrue(loaded.items.first().hasThumbnails)
    }

    @Test
    fun `handles CLOUD_ONLY redirectedMediaIds swap updating id, ratio, and hasThumbnails`() = testScope.runTest {
        val repo = FakeMediaRepository()
        val coordinator = FakeMediaRefreshCoordinator()
        val source = RemoteTimelineProjectionSource(
            mediaRepository = repo,
            mediaRefreshCoordinator = coordinator,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        repo.upsert(
            MediaEntity(
                id = "cloud_old",
                cloudId = "old",
                ratio = 2.0f,
                yearMonth = 202611,
                sortTimestamp = 1_000L,
                hasThumbnails = true,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        source.setItems(persistentListOf(cloudProj("old", ratio = 2.0f, hasThumbnails = true)))

        // First emission fires before Room commits (matches RotateMediaUseCase pre-transaction callback).
        coordinator.redirectMutation(oldMediaId = "cloud_old", newMediaId = "cloud_new")
        runCurrent()

        val preCommit = (source.state.value as TimelineProjectionState.Loaded).items.single()
        assertEquals("cloud_new", preCommit.id)
        assertEquals("new", preCommit.cloudId)
        assertFalse(preCommit.hasThumbnails)

        // Room commits the rotated row with swapped aspect ratio, then second redirect fires.
        repo.deleteById("cloud_old")
        repo.upsert(
            MediaEntity(
                id = "cloud_new",
                cloudId = "new",
                ratio = 0.5f,
                yearMonth = 202611,
                sortTimestamp = 1_000L,
                hasThumbnails = false,
                syncStatus = SyncStatus.CLOUD_ONLY,
            ),
        )
        coordinator.redirectMutation(oldMediaId = "cloud_old", newMediaId = "cloud_new")
        runCurrent()

        val postCommit = (source.state.value as TimelineProjectionState.Loaded).items.single()
        assertEquals("cloud_new", postCommit.id)
        assertEquals("new", postCommit.cloudId)
        assertEquals(0.5f, postCommit.ratio)
        assertFalse(postCommit.hasThumbnails)
    }

    @Test
    fun `handles SYNCED rotation where id stays local_ and cloudId, ratio, hasThumbnails change in Room`() = testScope.runTest {
        val repo = FakeMediaRepository()
        val coordinator = FakeMediaRefreshCoordinator()
        val source = RemoteTimelineProjectionSource(
            mediaRepository = repo,
            mediaRefreshCoordinator = coordinator,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        val initialEntity = MediaEntity(
            id = "local_42",
            cloudId = "oldCloud",
            localContentUri = "content://media/42",
            ratio = 1.5f,
            yearMonth = 202611,
            sortTimestamp = 1_000L,
            hasThumbnails = true,
            syncStatus = SyncStatus.SYNCED,
        )
        repo.upsert(initialEntity)
        source.setItems(
            persistentListOf(
                TimelineMediaProjection(
                    id = "local_42",
                    cloudId = "oldCloud",
                    localContentUri = "content://media/42",
                    yearMonth = 202611,
                    ratio = 1.5f,
                    isVideo = false,
                    durationMs = null,
                    hasThumbnails = true,
                    syncStatus = SyncStatus.SYNCED,
                    sortTimestamp = 1_000L,
                ),
            ),
        )

        // RotateMediaUseCase.commitSynced keeps id = "local_42" and updates cloudId, ratio, hasThumbnails.
        repo.upsert(
            initialEntity.copy(
                cloudId = "newCloud",
                ratio = 1f / 1.5f,
                hasThumbnails = false,
            ),
        )
        coordinator.invalidateCloudItems(listOf("oldCloud"))
        runCurrent()

        val updated = (source.state.value as TimelineProjectionState.Loaded).items.single()
        assertEquals("local_42", updated.id)
        assertEquals("newCloud", updated.cloudId)
        assertEquals(1f / 1.5f, updated.ratio)
        assertFalse(updated.hasThumbnails)
    }

    @Test
    fun `stale cloud change completion does not overwrite concurrent hydrateAndSet`() = testScope.runTest {
        val backing = FakeMediaRepository()
        val oldQueryGate = CompletableDeferred<Unit>()
        val gatedRepo = object : MediaRepository by backing {
            override suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity> {
                if ("old_1" in cloudIds) {
                    oldQueryGate.await()
                }
                return backing.getAllByCloudIds(cloudIds)
            }
        }
        backing.upsert(
            MediaEntity(
                id = "local_old",
                cloudId = "old_1",
                localContentUri = "content://media/old",
                yearMonth = 202611,
                sortTimestamp = 1_000L,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val source = RemoteTimelineProjectionSource(
            mediaRepository = gatedRepo,
            mediaRefreshCoordinator = coordinator,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        source.setItems(persistentListOf(cloudProj("old_1")))
        coordinator.onCloudItemsChanged(upserted = listOf("old_1"), deleted = emptyList())
        runCurrent()

        val hydrateJob = launch {
            source.hydrateAndSet(
                listOf(
                    SimpleTimelineItem.newBuilder()
                        .setId("new_1")
                        .setRatio(1.5f)
                        .setSortTimestamp(2_000L)
                        .setHasThumbnails(true)
                        .build(),
                ),
            )
        }
        runCurrent()

        oldQueryGate.complete(Unit)
        hydrateJob.join()
        runCurrent()

        val loaded = source.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_new_1"), loaded.items.map { it.id })
    }

    @Test
    fun `rehydrates item as CLOUD_ONLY on localCopiesRemoved without emitting cloud changes`() = testScope.runTest {
        val repo = FakeMediaRepository()
        val coordinator = FakeMediaRefreshCoordinator()
        val source = RemoteTimelineProjectionSource(
            mediaRepository = repo,
            mediaRefreshCoordinator = coordinator,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        val synced = MediaEntity(
            id = "local_7",
            cloudId = "c7",
            localContentUri = "content://media/7",
            yearMonth = 202611,
            sortTimestamp = 1_000L,
            ratio = 1.5f,
            hasThumbnails = true,
            syncStatus = SyncStatus.SYNCED,
        )
        repo.upsert(synced)
        source.setItems(
            persistentListOf(
                TimelineMediaProjection(
                    id = "local_7",
                    cloudId = "c7",
                    localContentUri = "content://media/7",
                    yearMonth = 202611,
                    ratio = 1.5f,
                    isVideo = false,
                    durationMs = null,
                    hasThumbnails = true,
                    syncStatus = SyncStatus.SYNCED,
                    sortTimestamp = 1_000L,
                ),
            ),
        )

        // DEVICE_ONLY removal of the last local copy transitions the row to CLOUD_ONLY in Room.
        repo.upsert(synced.copy(localContentUri = null, syncStatus = SyncStatus.CLOUD_ONLY))
        coordinator.onLocalCopiesRemoved(listOf("c7"))
        runCurrent()

        val updated = (source.state.value as TimelineProjectionState.Loaded).items.single()
        assertEquals("local_7", updated.id)
        assertEquals("c7", updated.cloudId)
        assertEquals(SyncStatus.CLOUD_ONLY, updated.syncStatus)
        assertNull(updated.localContentUri)
        assertTrue(coordinator.cloudChanges.isEmpty())
    }

    @Test
    fun `promotes surviving SYNCED sibling on localCopiesRemoved and ignores when linkLocalCopies is false`() = testScope.runTest {
        val repo = FakeMediaRepository()
        val coordinator = FakeMediaRefreshCoordinator()
        val librarySource = RemoteTimelineProjectionSource(
            mediaRepository = repo,
            mediaRefreshCoordinator = coordinator,
            scope = backgroundScope,
            dispatchers = dispatchers,
            linkLocalCopies = true,
        )
        val unlinkedSource = RemoteTimelineProjectionSource(
            mediaRepository = repo,
            mediaRefreshCoordinator = coordinator,
            scope = backgroundScope,
            dispatchers = dispatchers,
            linkLocalCopies = false,
        )
        runCurrent()

        val initial = TimelineMediaProjection(
            id = "local_a",
            cloudId = "c1",
            localContentUri = "content://media/a",
            yearMonth = 202611,
            ratio = 1.5f,
            isVideo = false,
            durationMs = null,
            hasThumbnails = true,
            syncStatus = SyncStatus.SYNCED,
            sortTimestamp = 1_000L,
        )
        librarySource.setItems(persistentListOf(initial))
        unlinkedSource.setItems(persistentListOf(initial))

        // Duplicate sibling local_a deleted; local_b remains SYNCED.
        repo.upsert(
            MediaEntity(
                id = "local_b",
                cloudId = "c1",
                localContentUri = "content://media/b",
                yearMonth = 202611,
                sortTimestamp = 1_000L,
                ratio = 1.5f,
                hasThumbnails = true,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        coordinator.onLocalCopiesRemoved(listOf("c1"))
        runCurrent()

        val libraryItem = (librarySource.state.value as TimelineProjectionState.Loaded).items.single()
        assertEquals("local_b", libraryItem.id)
        assertEquals("content://media/b", libraryItem.localContentUri)
        assertEquals(SyncStatus.SYNCED, libraryItem.syncStatus)

        val unlinkedItem = (unlinkedSource.state.value as TimelineProjectionState.Loaded).items.single()
        assertEquals("local_a", unlinkedItem.id)
        assertEquals("content://media/a", unlinkedItem.localContentUri)
    }

    @Test
    fun `hydrateAndSet emits Loaded sorted BY_MONTH for cross-timezone month boundaries`() = testScope.runTest {
        val source = RemoteTimelineProjectionSource(
            mediaRepository = FakeMediaRepository(),
            mediaRefreshCoordinator = FakeMediaRefreshCoordinator(),
            scope = backgroundScope,
            dispatchers = dispatchers,
            groupingMode = TimelineGroupingMode.BY_MONTH,
        )
        runCurrent()
        assertTrue(source.state.value is TimelineProjectionState.Loading)

        source.hydrateAndSet(
            listOf(
                SimpleTimelineItem.newBuilder()
                    .setId("jan")
                    .setRatio(1.5f)
                    .setSortTimestamp(1_767_225_600_000L)
                    .setTimezoneOffsetMinutes(0)
                    .setHasThumbnails(true)
                    .build(),
                SimpleTimelineItem.newBuilder()
                    .setId("dec_tz")
                    .setRatio(1.5f)
                    .setSortTimestamp(1_767_225_600_000L)
                    .setTimezoneOffsetMinutes(-600)
                    .setHasThumbnails(true)
                    .build(),
                SimpleTimelineItem.newBuilder()
                    .setId("feb")
                    .setRatio(1.5f)
                    .setSortTimestamp(1_771_113_600_000L)
                    .setTimezoneOffsetMinutes(0)
                    .setHasThumbnails(true)
                    .build(),
            ),
        )

        val loaded = source.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_feb", "cloud_jan", "cloud_dec_tz"), loaded.items.map { it.id })
        assertEquals(loaded.items.size, loaded.items.map { it.yearMonth }.distinct().size)
    }

    @Test
    fun `stops observing coordinator after scope is cancelled`() = testScope.runTest {
        val repo = FakeMediaRepository()
        val coordinator = FakeMediaRefreshCoordinator()
        val scope = kotlinx.coroutines.CoroutineScope(testDispatcher + kotlinx.coroutines.Job())
        val source = RemoteTimelineProjectionSource(
            mediaRepository = repo,
            mediaRefreshCoordinator = coordinator,
            scope = scope,
            dispatchers = dispatchers,
        )
        runCurrent()
        source.setItems(persistentListOf(cloudProj("c1"), cloudProj("c2")))

        scope.cancel()
        runCurrent()
        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = listOf("c1"))
        runCurrent()

        val loaded = source.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c1", "cloud_c2"), loaded.items.map { it.id })
    }

    @Test
    fun `refreshCloudIdsFromRoom skips getByIds when getAllByCloudIds resolves all affected items`() = testScope.runTest {
        val backing = FakeMediaRepository()
        var getByIdsCalls = 0
        val spyRepo = object : MediaRepository by backing {
            override suspend fun getByIds(ids: List<String>): List<MediaEntity> {
                getByIdsCalls++
                return backing.getByIds(ids)
            }
        }
        backing.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/1",
                yearMonth = 202611,
                sortTimestamp = 1_000L,
                hasThumbnails = true,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val coordinator = FakeMediaRefreshCoordinator()
        val source = RemoteTimelineProjectionSource(
            mediaRepository = spyRepo,
            mediaRefreshCoordinator = coordinator,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )
        runCurrent()

        source.setItems(persistentListOf(cloudProj("c1", hasThumbnails = false)))
        coordinator.onCloudItemsChanged(upserted = listOf("c1"), deleted = emptyList())
        runCurrent()

        val updated = (source.state.value as TimelineProjectionState.Loaded).items.single()
        assertEquals("local_1", updated.id)
        assertTrue(updated.hasThumbnails)
        assertEquals(0, getByIdsCalls)
    }

    private fun cloudProj(
        cloudId: String,
        ratio: Float = 1.5f,
        hasThumbnails: Boolean = true,
    ): TimelineMediaProjection = TimelineMediaProjection(
        id = "cloud_$cloudId",
        cloudId = cloudId,
        localContentUri = null,
        yearMonth = 202611,
        ratio = ratio,
        isVideo = false,
        durationMs = null,
        hasThumbnails = hasThumbnails,
        syncStatus = SyncStatus.CLOUD_ONLY,
        sortTimestamp = 1_000L,
    )
}
