package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.PersonMedia
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakePeopleRepository
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PersonProjectionSourceTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private fun person(id: String = "p1") = Person(
        id = id,
        name = "Ada",
        photoCount = 2,
        faceThumbId = null,
        faceClusterIds = persistentListOf(),
    )

    private fun item(id: String, sortTimestamp: Long, timezoneOffsetMinutes: Int = 0) = SimpleTimelineItem.newBuilder()
        .setId(id)
        .setRatio(1.5f)
        .setSortTimestamp(sortTimestamp)
        .setTimezoneOffsetMinutes(timezoneOffsetMinutes)
        .setHasThumbnails(true)
        .build()

    private fun source(
        repo: FakePeopleRepository,
        mediaRepo: FakeMediaRepository = FakeMediaRepository(),
        scope: kotlinx.coroutines.CoroutineScope,
    ) = PersonProjectionSource(
        personId = "p1",
        peopleRepository = repo,
        hydrator = RemoteMediaHydrator(mediaRepo, dispatchers),
        scope = scope,
        dispatchers = dispatchers,
    )

    @Test
    fun `maps cached media to hydrated BY_MONTH items and keeps Loading while uncached`() = runTest(testDispatcher) {
        val repo = FakePeopleRepository()
        val mediaRepo = FakeMediaRepository()
        mediaRepo.upsert(
            MediaEntity(
                id = "local_1",
                cloudId = "c1",
                localContentUri = "content://media/1",
                yearMonth = 202606,
                sortTimestamp = 1_000L,
                ratio = 1.5f,
                hasThumbnails = true,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        val cached = PersonMedia(
            person = person(),
            items = persistentListOf(
                item("c2", sortTimestamp = 2_000L),
                item("c1", sortTimestamp = 1_000L),
            ),
        )
        // Keep the uncached refresh pending so the state stays Loading instead of resolving
        // to the failed-refresh empty list (covered by its own test below).
        val gate = CompletableDeferred<Result<PersonMedia>>()
        repo.refreshPersonMediaHandler = { _, _ -> gate.await() }
        val source = source(repo, mediaRepo, backgroundScope)
        assertTrue(source.state.value is TimelineProjectionState.Loading)

        val job = launch { source.state.collect {} }
        runCurrent()
        assertTrue(source.state.value is TimelineProjectionState.Loading)
        assertEquals(listOf("p1" to false), repo.refreshPersonMediaCalls)

        repo.personMedia.value = mapOf("p1" to cached)
        runCurrent()

        val loaded = source.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("local_1", "cloud_c2"), loaded.items.map { it.id })
        assertEquals("content://media/1", loaded.items.first().localContentUri)
        job.cancel()
        gate.complete(Result.success(cached))
    }

    @Test
    fun `does not refresh when the cache already has the person`() = runTest(testDispatcher) {
        val repo = FakePeopleRepository().apply {
            personMedia.value = mapOf(
                "p1" to PersonMedia(person = person(), items = persistentListOf(item("c1", 1_000L))),
            )
        }
        val source = source(repo, scope = backgroundScope)

        val job = launch { source.state.collect {} }
        runCurrent()

        assertTrue(repo.refreshPersonMediaCalls.isEmpty())
        val loaded = source.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c1"), loaded.items.map { it.id })
        job.cancel()
    }

    @Test
    fun `failed uncached refresh emits Loaded empty list and still hydrates if cache arrives later`() = runTest(testDispatcher) {
        val repo = FakePeopleRepository().apply {
            refreshPersonMediaHandler = { _, _ -> Result.failure(java.io.IOException("offline")) }
        }
        val source = source(repo, scope = backgroundScope)

        val job = launch { source.state.collect {} }
        runCurrent()

        val empty = source.state.value as TimelineProjectionState.Loaded
        assertTrue(empty.items.isEmpty())

        repo.personMedia.value = mapOf(
            "p1" to PersonMedia(person = person(), items = persistentListOf(item("c1", 1_000L))),
        )
        runCurrent()

        val loaded = source.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c1"), loaded.items.map { it.id })
        job.cancel()
    }

    @Test
    fun `stops observing after subscribers leave`() = runTest(testDispatcher) {
        val repo = FakePeopleRepository()
        val source = source(repo, scope = backgroundScope)

        val job = launch { source.state.collect {} }
        runCurrent()
        assertEquals(0, repo.observePersonMediaCompletions)

        job.cancel()
        advanceTimeBy(5_001L)
        runCurrent()
        assertEquals(1, repo.observePersonMediaCompletions)
    }
}
