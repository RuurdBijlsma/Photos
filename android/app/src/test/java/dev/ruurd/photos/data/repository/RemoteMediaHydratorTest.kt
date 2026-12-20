package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteMediaHydratorTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val dispatchers = TestAppDispatchers(testDispatcher)

    @Test
    fun `hydrates more than 500 items with single deduplicated cloud id lookup`() = testScope.runTest {
        val backing = FakeMediaRepository()
        val requestedBatches = mutableListOf<List<String>>()
        val trackingRepo = object : MediaRepository by backing {
            override suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity> {
                requestedBatches += cloudIds
                return cloudIds.chunked(500).flatMap { chunk -> backing.getAllByCloudIds(chunk) }
            }
        }
        backing.upsert(
            MediaEntity(
                id = "local_001",
                cloudId = "c0001",
                localContentUri = "content://media/1",
                ratio = 1.5f,
                sortTimestamp = 10_000L,
                yearMonth = 202611,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val items = (1..650).map { index ->
            val cloudId = "c${index.toString().padStart(4, '0')}"
            simpleItem(id = cloudId, sortTimestamp = index * 1000L)
        } + simpleItem(id = "c0001", sortTimestamp = 1000L) // duplicate cloudId

        val hydrator = RemoteMediaHydrator(trackingRepo, dispatchers)
        val hydrated = hydrator.hydrate(items, groupingMode = TimelineGroupingMode.FLAT)

        assertEquals(650, hydrated.size)
        assertEquals(1, requestedBatches.size)
        assertEquals(650, requestedBatches.single().size)
        assertEquals("local_001", hydrated.first().id)
        assertEquals("content://media/1", hydrated.first().localContentUri)
        assertEquals("cloud_c0650", hydrated.last().id)
    }

    @Test
    fun `collapses duplicate synced copies deterministically matching AlbumDao`() = testScope.runTest {
        val repo = FakeMediaRepository()
        // Duplicate rows sharing cloudId "c1":
        // 1. CLOUD_ONLY row
        // 2. SYNCED row without local URI
        // 3. SYNCED row with local URI and higher id ("local_b")
        // 4. SYNCED row with local URI and lowest id ("local_a") -> must win!
        repo.upsertAll(
            listOf(
                MediaEntity(
                    id = "cloud_c1",
                    cloudId = "c1",
                    localContentUri = null,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                    yearMonth = 202611,
                    sortTimestamp = 1000L,
                ),
                MediaEntity(
                    id = "local_0",
                    cloudId = "c1",
                    localContentUri = null,
                    syncStatus = SyncStatus.SYNCED,
                    yearMonth = 202611,
                    sortTimestamp = 1000L,
                ),
                MediaEntity(
                    id = "local_b",
                    cloudId = "c1",
                    localContentUri = "content://media/b",
                    syncStatus = SyncStatus.SYNCED,
                    yearMonth = 202611,
                    sortTimestamp = 1000L,
                ),
                MediaEntity(
                    id = "local_a",
                    cloudId = "c1",
                    localContentUri = "content://media/a",
                    syncStatus = SyncStatus.SYNCED,
                    yearMonth = 202611,
                    sortTimestamp = 1000L,
                ),
            ),
        )

        val hydrator = RemoteMediaHydrator(repo, dispatchers)
        val hydrated = hydrator.hydrate(listOf(simpleItem(id = "c1", sortTimestamp = 1000L)))

        assertEquals(1, hydrated.size)
        assertEquals("local_a", hydrated.single().id)
        assertEquals("content://media/a", hydrated.single().localContentUri)
        assertEquals(SyncStatus.SYNCED, hydrated.single().syncStatus)
    }

    @Test
    fun `falls back to cloud_id CLOUD_ONLY projection when absent from Room`() = testScope.runTest {
        val repo = FakeMediaRepository()
        val hydrator = RemoteMediaHydrator(repo, dispatchers)

        // 2026-03-01T00:30:00Z with -120 min offset -> 2026-02-28T22:30 -> yearMonth 202602
        val ts = Instant.parse("2026-03-01T00:30:00Z").toEpochMilli()
        val hydrated = hydrator.hydrate(
            listOf(
                simpleItem(
                    id = "unowned_99",
                    sortTimestamp = ts,
                    timezoneOffsetMinutes = -120,
                    ratio = 0.75f,
                    isVideo = true,
                    durationMs = 4200,
                    hasThumbnails = true,
                ),
            ),
        )

        val item = hydrated.single()
        assertEquals("cloud_unowned_99", item.id)
        assertEquals("unowned_99", item.cloudId)
        assertNull(item.localContentUri)
        assertEquals(202602, item.yearMonth)
        assertEquals(0.75f, item.ratio)
        assertEquals(true, item.isVideo)
        assertEquals(4200, item.durationMs)
        assertEquals(true, item.hasThumbnails)
        assertEquals(SyncStatus.CLOUD_ONLY, item.syncStatus)
    }

    @Test
    fun `linkLocalCopies false ignores Room synced rows for Bin`() = testScope.runTest {
        val repo = FakeMediaRepository()
        repo.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/1",
                syncStatus = SyncStatus.SYNCED,
                yearMonth = 202611,
                sortTimestamp = 5000L,
            ),
        )
        val queryCount = object {
            var calls = 0
        }
        val spyRepo = object : MediaRepository by repo {
            override suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity> {
                queryCount.calls++
                return repo.getAllByCloudIds(cloudIds)
            }
        }

        val hydrator = RemoteMediaHydrator(spyRepo, dispatchers)
        val hydrated = hydrator.hydrate(
            items = listOf(simpleItem(id = "c1", sortTimestamp = 5000L)),
            groupingMode = TimelineGroupingMode.FLAT,
            linkLocalCopies = false,
        )

        assertEquals(0, queryCount.calls)
        val item = hydrated.single()
        assertEquals("cloud_c1", item.id)
        assertNull(item.localContentUri)
        assertEquals(SyncStatus.CLOUD_ONLY, item.syncStatus)
    }

    @Test
    fun `preserves caller order for FLAT and sorts contiguously for BY_MONTH`() = testScope.runTest {
        val repo = FakeMediaRepository()
        val hydrator = RemoteMediaHydrator(repo, dispatchers)

        val janTs = Instant.parse("2026-01-15T12:00:00Z").toEpochMilli()
        val marTs = Instant.parse("2026-03-01T00:30:00Z").toEpochMilli() // +0 offset -> 202603
        val febCrossTzTs = Instant.parse("2026-03-01T00:45:00Z").toEpochMilli() // -120 offset -> 202602

        // Caller order intentionally puts older/relevancy item first, and places a higher UTC timestamp
        // whose local wall clock is February between March items.
        val items = listOf(
            simpleItem(id = "jan", sortTimestamp = janTs, timezoneOffsetMinutes = 0),
            simpleItem(id = "feb_tz", sortTimestamp = febCrossTzTs, timezoneOffsetMinutes = -120),
            simpleItem(id = "mar_a", sortTimestamp = marTs, timezoneOffsetMinutes = 0),
            simpleItem(id = "mar_b", sortTimestamp = marTs, timezoneOffsetMinutes = 0),
        )

        val flat = hydrator.hydrate(items, groupingMode = TimelineGroupingMode.FLAT)
        assertEquals(
            listOf("cloud_jan", "cloud_feb_tz", "cloud_mar_a", "cloud_mar_b"),
            flat.map { it.id },
        )

        val byMonth = hydrator.hydrate(items, groupingMode = TimelineGroupingMode.BY_MONTH)
        assertEquals(
            listOf("cloud_mar_b", "cloud_mar_a", "cloud_feb_tz", "cloud_jan"),
            byMonth.map { it.id },
        )
    }

    private fun simpleItem(
        id: String,
        sortTimestamp: Long = 0L,
        timezoneOffsetMinutes: Int = 0,
        ratio: Float = 1.5f,
        isVideo: Boolean = false,
        durationMs: Int? = null,
        hasThumbnails: Boolean = true,
    ): SimpleTimelineItem = SimpleTimelineItem.newBuilder()
        .setId(id)
        .setIsVideo(isVideo)
        .setHasThumbnails(hasThumbnails)
        .setRatio(ratio)
        .setSortTimestamp(sortTimestamp)
        .setTimezoneOffsetMinutes(timezoneOffsetMinutes)
        .apply { if (durationMs != null) setDurationMs(durationMs) }
        .build()
}
