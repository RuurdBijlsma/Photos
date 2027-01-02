package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.CloudItemsChange
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.dao.DailyCardDao
import dev.ruurd.photos.core.database.dao.HashedLocalRowRef
import dev.ruurd.photos.core.database.dao.LocalRowRef
import dev.ruurd.photos.core.database.entity.DailyCardEntity
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.network.dto.DailyCardResponseDto
import dev.ruurd.photos.core.network.dto.ValidateMediaRequestDto
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.testing.StubPhotosApiService
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class DailyCardRepositoryImplTest {

    private class FakeDailyCardDao : DailyCardDao {
        private val rows = MutableStateFlow<List<DailyCardEntity>>(emptyList())
        val deleteBeforeCalls = mutableListOf<String>()
        var clearAllCalls = 0

        override fun observeForDate(date: String): Flow<List<DailyCardEntity>> = rows.map { list ->
            list.filter { it.cacheDate == date }.sortedWith(compareBy({ it.sortOrder }, { it.id }))
        }

        override suspend fun getForDate(date: String): List<DailyCardEntity> = rows.value
            .filter { it.cacheDate == date }
            .sortedWith(compareBy({ it.sortOrder }, { it.id }))

        override suspend fun getById(id: Int): DailyCardEntity? = rows.value.firstOrNull { it.id == id }

        override suspend fun countForDate(date: String): Int = rows.value.count { it.cacheDate == date }

        override suspend fun deleteForDate(date: String) {
            rows.value = rows.value.filterNot { it.cacheDate == date }
        }

        override suspend fun upsertAll(cards: List<DailyCardEntity>) {
            val byId = rows.value.associateBy { it.id }.toMutableMap()
            cards.forEach { byId[it.id] = it }
            rows.value = byId.values.toList()
        }

        override suspend fun deleteBefore(minDate: String) {
            deleteBeforeCalls += minDate
            rows.value = rows.value.filterNot { it.cacheDate < minDate }
        }

        override suspend fun clearAll() {
            clearAllCalls++
            rows.value = emptyList()
        }
    }

    private class FakeMediaRepository : MediaRepository {
        val byCloudId = mutableMapOf<String, List<MediaEntity>>()
        override fun getTimelineStage1(limitMonths: Int): Flow<List<TimelineMediaProjection>> = emptyFlow()
        override fun getTimelineStage2(): Flow<List<TimelineMediaProjection>> = emptyFlow()
        override fun getTimelineMonthCounts(): Flow<Map<YearMonth, Int>> = emptyFlow()
        override suspend fun getById(id: String): MediaEntity? = null
        override suspend fun getByIds(ids: List<String>): List<MediaEntity> = emptyList()
        override suspend fun getByLocalContentUris(uris: List<String>): List<MediaEntity> = emptyList()
        override suspend fun getAllByCloudId(cloudId: String): List<MediaEntity> = byCloudId[cloudId].orEmpty()
        override suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity> = cloudIds.flatMap { byCloudId[it].orEmpty() }
        override suspend fun getLocalRows(isVideo: Boolean): List<MediaEntity> = emptyList()
        override suspend fun getLocalRowRefs(isVideo: Boolean): List<LocalRowRef> = emptyList()
        override suspend fun findBySizesAndStatus(sizeBytes: List<Long>, syncStatus: SyncStatus): List<MediaEntity> = emptyList()
        override suspend fun getAllCloudIds(): List<String> = emptyList()
        override fun getTimelineByBucket(bucketId: String): Flow<List<TimelineMediaProjection>> = emptyFlow()
        override suspend fun getAutoBackupCandidates(): List<MediaEntity> = emptyList()
        override suspend fun getSyncedWithLocalUri(): List<MediaEntity> = emptyList()
        override suspend fun getHashedLocalOnlyRows(): List<HashedLocalRowRef> = emptyList()
        override suspend fun updateBlake3Hash(id: String, hash: String?) = Unit
        override suspend fun clearAutoBackupSuppressed(ids: List<String>) = Unit
        override suspend fun upsert(media: MediaEntity) = Unit
        override suspend fun upsertAll(mediaList: List<MediaEntity>) = Unit
        override suspend fun deleteById(id: String) = Unit
        override suspend fun transitionToLocalOnlyByCloudIds(cloudIds: List<String>) = Unit
        override suspend fun deleteCloudOnlyByCloudIds(cloudIds: List<String>) = Unit
        override suspend fun clearAll() = Unit
        override suspend fun <T> withTransaction(block: suspend () -> T): T = block()
    }

    private class FakeRefreshCoordinator : MediaRefreshCoordinator {
        val cloudChanges = MutableSharedFlow<CloudItemsChange>(extraBufferCapacity = 16)
        override val cloudItemsChanges: Flow<CloudItemsChange> = cloudChanges
        override val redirectedMediaIds: Flow<Pair<String, String>> = emptyFlow()
        override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
            cloudChanges.tryEmit(CloudItemsChange(upserted.toSet(), deleted.toSet()))
        }
        override fun onItemIdRedirected(oldMediaId: String, newMediaId: String) = Unit
    }

    private fun cardDto(
        id: Int,
        cardType: String = "on_this_day",
        itemIds: List<String> = listOf("m1"),
        thumbId: String? = itemIds.firstOrNull(),
    ): DailyCardResponseDto {
        val itemsJson = itemIds.joinToString(",") {
            """{"id":"$it","ratio":1.5,"hasThumbnails":true,"isVideo":false}"""
        }
        return DailyCardResponseDto(
            id = id,
            cardDate = "2026-12-30",
            cardType = cardType,
            title = "Card $id",
            subtitle = "Sub $id",
            thumbnailMediaItemId = thumbId,
            payload = Json.parseToJsonElement("""{"mediaItems":[$itemsJson]}""").jsonObject,
        )
    }

    private fun createRepo(
        scope: TestScope,
        dao: FakeDailyCardDao,
        api: StubPhotosApiService,
        coordinator: FakeRefreshCoordinator = FakeRefreshCoordinator(),
        online: () -> Boolean = { true },
        initialDate: LocalDate = LocalDate.of(2026, 12, 30),
    ): DailyCardRepositoryImpl {
        val dispatchers = TestAppDispatchers(UnconfinedTestDispatcher(scope.testScheduler))
        return DailyCardRepositoryImpl(
            dailyCardDao = dao,
            mediaRepository = FakeMediaRepository(),
            apiService = api,
            mediaRefreshCoordinator = coordinator,
            isOnline = online,
            scope = scope.backgroundScope,
            dispatchers = dispatchers,
            clockMs = { 1234L },
            initialDate = initialDate,
        )
    }

    @Test
    fun `empty response suppresses repeat fetches for the same day`() = runTest {
        val calls = AtomicInteger(0)
        val dao = FakeDailyCardDao()
        val api = object : StubPhotosApiService() {
            override suspend fun getDailyCards(date: String?): Response<List<DailyCardResponseDto>> {
                calls.incrementAndGet()
                return Response.success(emptyList())
            }
        }
        val repo = createRepo(this, dao, api)
        val date = LocalDate.of(2026, 12, 30)

        repo.ensureLoadedForDate(date)
        repo.ensureLoadedForDate(date)
        assertEquals(1, calls.get())
        assertEquals(1, dao.deleteBeforeCalls.size)

        repo.ensureLoadedForDate(date.plusDays(1))
        assertEquals(2, calls.get())
        assertEquals(2, dao.deleteBeforeCalls.size)
    }

    @Test
    fun `same-day refresh keeps cached cards without refetching`() = runTest {
        var calls = 0
        val dao = FakeDailyCardDao()
        val api = object : StubPhotosApiService() {
            override suspend fun getDailyCards(date: String?): Response<List<DailyCardResponseDto>> {
                calls++
                return Response.success(listOf(cardDto(calls)))
            }
        }
        val repo = createRepo(this, dao, api)
        val date = LocalDate.of(2026, 12, 30)

        repo.ensureLoadedForDate(date)
        runCurrent()
        assertEquals(listOf(1), repo.todayCards.value.map { it.id })

        repo.ensureLoadedForDate(date)
        runCurrent()
        assertEquals(1, calls)
        assertEquals(listOf(1), repo.todayCards.value.map { it.id })
    }

    @Test
    fun `single flight deduplicates concurrent fetches for the same date`() = runTest {
        val calls = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val dao = FakeDailyCardDao()
        val api = object : StubPhotosApiService() {
            override suspend fun getDailyCards(date: String?): Response<List<DailyCardResponseDto>> {
                calls.incrementAndGet()
                gate.await()
                return Response.success(listOf(cardDto(1)))
            }
        }
        val repo = createRepo(this, dao, api)
        val date = LocalDate.of(2026, 12, 30)

        val a = async { repo.ensureLoadedForDate(date) }
        val b = async { repo.ensureLoadedForDate(date) }
        gate.complete(Unit)
        a.await()
        b.await()
        runCurrent()

        assertEquals(1, calls.get())
        assertEquals(1, repo.todayCards.value.size)
    }

    @Test
    fun `midnight rollover prunes previous day and loads new day`() = runTest {
        val fetchedDates = mutableListOf<String?>()
        val dao = FakeDailyCardDao()
        val api = object : StubPhotosApiService() {
            override suspend fun getDailyCards(date: String?): Response<List<DailyCardResponseDto>> {
                fetchedDates += date
                val id = if (date == "2026-12-30") 1 else 2
                return Response.success(listOf(cardDto(id)))
            }
        }
        val repo = createRepo(this, dao, api, initialDate = LocalDate.of(2026, 12, 30))

        repo.ensureLoadedForDate(LocalDate.of(2026, 12, 30))
        runCurrent()
        assertEquals(listOf(1), repo.todayCards.value.map { it.id })

        repo.ensureLoadedForDate(LocalDate.of(2026, 12, 31))
        runCurrent()
        assertEquals(listOf(2), repo.todayCards.value.map { it.id })
        assertEquals(listOf("2026-12-30", "2026-12-31"), fetchedDates)
        assertEquals(listOf("2026-12-30", "2026-12-31"), dao.deleteBeforeCalls)
    }

    @Test
    fun `validateMedia filters soft-deleted items across carousel and getCardById`() = runTest {
        val dao = FakeDailyCardDao()
        val api = object : StubPhotosApiService() {
            override suspend fun getDailyCards(date: String?): Response<List<DailyCardResponseDto>> = Response.success(listOf(cardDto(10, itemIds = listOf("m1", "m2"))))

            override suspend fun validateDailyCardMedia(
                request: ValidateMediaRequestDto,
            ): Response<List<String>> = Response.success(listOf("m2"))
        }
        val repo = createRepo(this, dao, api)

        repo.ensureLoadedForDate(LocalDate.of(2026, 12, 30))
        repo.validateTodayCardsIfOnline()
        runCurrent()

        val summary = repo.todayCards.value.single()
        assertEquals("m2", summary.thumbnailMediaItemId)
        assertEquals(1, summary.itemCount)

        val detail = repo.getCardById(10)
        assertNotNull(detail)
        assertEquals(listOf("m2"), detail?.items?.map { it.id })
    }

    @Test
    fun `validateMedia failure preserves cached cards`() = runTest {
        val dao = FakeDailyCardDao()
        val api = object : StubPhotosApiService() {
            override suspend fun getDailyCards(date: String?): Response<List<DailyCardResponseDto>> = Response.success(listOf(cardDto(10, itemIds = listOf("m1"))))

            override suspend fun validateDailyCardMedia(
                request: ValidateMediaRequestDto,
            ): Response<List<String>> = Response.error(500, "boom".toResponseBody("text/plain".toMediaType()))
        }
        val repo = createRepo(this, dao, api)

        repo.ensureLoadedForDate(LocalDate.of(2026, 12, 30))
        repo.validateTodayCardsIfOnline()
        runCurrent()

        assertEquals(1, repo.todayCards.value.size)
    }

    @Test
    fun `fetch failure does not mark the date fetched so the next call retries`() = runTest {
        var shouldFail = true
        var calls = 0
        val dao = FakeDailyCardDao()
        val api = object : StubPhotosApiService() {
            override suspend fun getDailyCards(date: String?): Response<List<DailyCardResponseDto>> {
                calls++
                if (shouldFail) {
                    return Response.error(500, "boom".toResponseBody("text/plain".toMediaType()))
                }
                return Response.success(listOf(cardDto(10)))
            }
        }
        val repo = createRepo(this, dao, api)
        val date = LocalDate.of(2026, 12, 30)

        // A failing fetch must not set lastFetchedDate: the next call retries.
        repo.ensureLoadedForDate(date)
        assertEquals(1, calls)
        assertTrue(repo.todayCards.value.isEmpty())

        shouldFail = false
        repo.ensureLoadedForDate(date)
        runCurrent()
        assertEquals(2, calls)
        assertEquals(1, repo.todayCards.value.size)
    }

    @Test
    fun `offline fetch is skipped until online and cached cards are retained`() = runTest {
        var online = false
        var calls = 0
        val dao = FakeDailyCardDao()
        val api = object : StubPhotosApiService() {
            override suspend fun getDailyCards(date: String?): Response<List<DailyCardResponseDto>> {
                calls++
                return Response.success(listOf(cardDto(10)))
            }
        }
        val repo = createRepo(this, dao, api, online = { online })
        val date = LocalDate.of(2026, 12, 30)

        repo.ensureLoadedForDate(date)
        assertEquals(0, calls)
        assertTrue(repo.todayCards.value.isEmpty())

        online = true
        repo.ensureLoadedForDate(date)
        runCurrent()
        assertEquals(1, calls)
        assertEquals(1, repo.todayCards.value.size)

        online = false
        repo.ensureLoadedForDate(date)
        assertEquals(1, calls)
        assertEquals(1, repo.todayCards.value.size)
    }

    @Test
    fun `clearInMemoryState resets the fetch and prune gates`() = runTest {
        var calls = 0
        val dao = FakeDailyCardDao()
        val api = object : StubPhotosApiService() {
            override suspend fun getDailyCards(date: String?): Response<List<DailyCardResponseDto>> {
                calls++
                return Response.success(listOf(cardDto(10)))
            }
        }
        val repo = createRepo(this, dao, api)
        val date = LocalDate.of(2026, 12, 30)

        repo.ensureLoadedForDate(date)
        repo.ensureLoadedForDate(date)
        assertEquals(1, calls)
        assertEquals(1, dao.deleteBeforeCalls.size)

        repo.clearInMemoryState()
        // Sign-out also wipes the Room rows (AppContainer.clearSessionData); both gates must reopen.
        dao.clearAll()
        repo.ensureLoadedForDate(date)
        assertEquals(2, calls)
        assertEquals(2, dao.deleteBeforeCalls.size)
    }

    @Test
    fun `MediaRefreshCoordinator deletion removes deleted items and drops empty cards`() = runTest {
        val dao = FakeDailyCardDao()
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getDailyCards(date: String?): Response<List<DailyCardResponseDto>> = Response.success(listOf(cardDto(10, itemIds = listOf("m1"))))
        }
        val repo = createRepo(this, dao, api, coordinator = coordinator)

        repo.ensureLoadedForDate(LocalDate.of(2026, 12, 30))
        runCurrent()
        assertEquals(1, repo.todayCards.value.size)

        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = listOf("m1"))
        runCurrent()

        assertTrue(repo.todayCards.value.isEmpty())
        assertNull(repo.getCardById(10))

        repo.clearInMemoryState()
        assertNotNull(repo.getCardById(10))
    }
}
