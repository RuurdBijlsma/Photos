package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.CloudItemsChange
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.network.dto.DayOfWeekBucketDto
import dev.ruurd.photos.core.network.dto.ExploreMediaItemDto
import dev.ruurd.photos.core.network.dto.HistogramResponseDto
import dev.ruurd.photos.core.network.dto.PaginatedExploreTableResponseDto
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.core.network.dto.VisitedLocationDto
import dev.ruurd.photos.core.network.dto.WeekOfYearBucketDto
import dev.ruurd.photos.core.network.proto.LocationDetailsResponse
import dev.ruurd.photos.core.network.proto.LocationMediaItem
import dev.ruurd.photos.core.network.proto.VisitedLocation
import dev.ruurd.photos.domain.model.ExploreSortField
import dev.ruurd.photos.domain.model.LocationNotFoundException
import dev.ruurd.photos.domain.repository.ExploreRepository
import dev.ruurd.photos.testing.StubPhotosApiService
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ExploreRepositoryImplTest {

    private class FakeRefreshCoordinator : MediaRefreshCoordinator {
        val cloudChanges = MutableSharedFlow<CloudItemsChange>(extraBufferCapacity = 16)
        val redirects = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 16)

        override val cloudItemsChanges: Flow<CloudItemsChange> = cloudChanges
        override val redirectedMediaIds: Flow<Pair<String, String>> = redirects

        override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
            cloudChanges.tryEmit(CloudItemsChange(upserted.toSet(), deleted.toSet()))
        }

        override fun onItemIdRedirected(oldMediaId: String, newMediaId: String) {
            redirects.tryEmit(oldMediaId to newMediaId)
        }
    }

    private fun createRepo(
        scope: TestScope,
        api: StubPhotosApiService,
        coordinator: FakeRefreshCoordinator = FakeRefreshCoordinator(),
    ): ExploreRepositoryImpl {
        val dispatchers = TestAppDispatchers(UnconfinedTestDispatcher(scope.testScheduler))
        return ExploreRepositoryImpl(
            apiService = api,
            mediaRefreshCoordinator = coordinator,
            scope = scope.backgroundScope,
            dispatchers = dispatchers,
        )
    }

    private fun visitedDto(
        id: String = "place:1",
        name: String = "Amsterdam",
    ) = VisitedLocationDto(
        id = id,
        name = name,
        admin1 = "North Holland",
        countryCode = "NL",
        countryName = "Netherlands",
        photoCount = 2,
        thumbnailId = "thumb",
    )

    private fun detailsResponse(
        locationKey: String,
        itemIds: List<String> = listOf("cloud-a"),
        thumbnailId: String? = null,
        hasThumbnails: Boolean = false,
    ): Response<LocationDetailsResponse> = Response.success(
        LocationDetailsResponse.newBuilder()
            .setLocation(
                VisitedLocation.newBuilder()
                    .setId(locationKey)
                    .setName("Place $locationKey")
                    .setCountryCode("NL")
                    .setCountryName("Netherlands")
                    .setPhotoCount(itemIds.size.toLong())
                    .apply { if (thumbnailId != null) setThumbnailId(thumbnailId) }
                    .build(),
            )
            .addAllItems(
                itemIds.map { id ->
                    LocationMediaItem.newBuilder()
                        .setId(id)
                        .setRatio(1.5f)
                        .setHasThumbnails(hasThumbnails)
                        .setSortTimestamp(123L)
                        .setTimezoneOffsetMinutes(60)
                        .build()
                },
            )
            .build(),
    )

    private fun <T> httpError(code: Int): Response<T> = Response.error(code, "".toResponseBody("text/plain".toMediaType()))

    @Test
    fun `ensureVisitedPlacesLoaded single-flights concurrent calls and reuses cache`() = runTest {
        val calls = AtomicInteger(0)
        val api = object : StubPhotosApiService() {
            override suspend fun getVisitedPlaces(): Response<List<VisitedLocationDto>> {
                calls.incrementAndGet()
                delay(100)
                return Response.success(
                    listOf(
                        visitedDto(id = "place:1", name = "Amsterdam"),
                        visitedDto(id = "place:2", name = "Leiden"),
                    ),
                )
            }
        }
        val repo = createRepo(this, api)

        val first = async { repo.ensureVisitedPlacesLoaded() }
        val second = async { repo.ensureVisitedPlacesLoaded() }
        advanceUntilIdle()

        val firstResult = first.await().getOrThrow()
        val secondResult = second.await().getOrThrow()
        assertEquals(firstResult, secondResult)
        assertEquals(1, calls.get())
        assertEquals(listOf("Amsterdam", "Leiden"), repo.visitedPlaces.value?.map { it.name })

        val third = repo.ensureVisitedPlacesLoaded().getOrThrow()
        assertEquals(1, calls.get())
        assertEquals(firstResult, third)
    }

    @Test
    fun `ensureHistogramsLoaded single-flights normalizes and refreshes on force`() = runTest {
        val calls = AtomicInteger(0)
        val api = object : StubPhotosApiService() {
            override suspend fun getExploreHistograms(): Response<HistogramResponseDto> {
                calls.incrementAndGet()
                delay(100)
                return Response.success(
                    HistogramResponseDto(
                        dayOfWeek = listOf(DayOfWeekBucketDto(day = 1, label = "Monday", count = 2)),
                        weekOfYear = listOf(
                            WeekOfYearBucketDto(week = 52, count = 3),
                            WeekOfYearBucketDto(week = 53, count = 4),
                        ),
                    ),
                )
            }
        }
        val repo = createRepo(this, api)

        val first = async { repo.ensureHistogramsLoaded() }
        val second = async { repo.ensureHistogramsLoaded() }
        advanceUntilIdle()

        assertEquals(first.await().getOrThrow(), second.await().getOrThrow())
        assertEquals(1, calls.get())
        val histograms = repo.histograms.value!!
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 0), histograms.dayOfWeek.map { it.key })
        assertEquals(7L, histograms.weekOfYear.last().count)

        repo.ensureHistogramsLoaded(force = true).getOrThrow()
        assertEquals(2, calls.get())

        repo.ensureHistogramsLoaded().getOrThrow()
        assertEquals(2, calls.get())
    }

    @Test
    fun `visited places and histograms failure keeps cache and dirty state`() = runTest {
        val visitedCalls = AtomicInteger(0)
        val histogramCalls = AtomicInteger(0)
        var shouldFail = false
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getVisitedPlaces(): Response<List<VisitedLocationDto>> {
                val call = visitedCalls.incrementAndGet()
                if (shouldFail) return httpError(503)
                return Response.success(listOf(visitedDto(id = "place:$call", name = "Place $call")))
            }

            override suspend fun getExploreHistograms(): Response<HistogramResponseDto> {
                val call = histogramCalls.incrementAndGet()
                if (shouldFail) return httpError(503)
                return Response.success(
                    HistogramResponseDto(
                        dayOfWeek = listOf(DayOfWeekBucketDto(day = 1, count = call.toLong())),
                    ),
                )
            }
        }
        val repo = createRepo(this, api, coordinator)

        val initialPlaces = repo.ensureVisitedPlacesLoaded().getOrThrow()
        val initialHistograms = repo.ensureHistogramsLoaded().getOrThrow()
        assertEquals(1, visitedCalls.get())
        assertEquals(1, histogramCalls.get())

        coordinator.onCloudItemsChanged(upserted = setOf("cloud-a"), deleted = emptyList())
        advanceUntilIdle()

        shouldFail = true
        assertTrue(repo.ensureVisitedPlacesLoaded().isFailure)
        assertTrue(repo.ensureHistogramsLoaded().isFailure)
        assertEquals(initialPlaces, repo.visitedPlaces.value)
        assertEquals(initialHistograms, repo.histograms.value)
        assertEquals(2, visitedCalls.get())
        assertEquals(2, histogramCalls.get())
        assertTrue(repo.ensureVisitedPlacesLoaded(force = true).isFailure)
        assertTrue(repo.ensureHistogramsLoaded(force = true).isFailure)
        assertEquals(initialPlaces, repo.visitedPlaces.value)
        assertEquals(initialHistograms, repo.histograms.value)
        assertEquals(3, visitedCalls.get())
        assertEquals(3, histogramCalls.get())

        shouldFail = false
        assertEquals("Place 4", repo.ensureVisitedPlacesLoaded().getOrThrow().single().name)
        assertEquals(4, visitedCalls.get())
        assertEquals(4L, repo.ensureHistogramsLoaded().getOrThrow().dayOfWeek.first().count)
        assertEquals(4, histogramCalls.get())
    }

    @Test
    fun `initial HTTP failure returns failure and leaves flows null`() = runTest {
        val api = object : StubPhotosApiService() {
            override suspend fun getVisitedPlaces(): Response<List<VisitedLocationDto>> = httpError(500)

            override suspend fun getExploreHistograms(): Response<HistogramResponseDto> = httpError(500)
        }
        val repo = createRepo(this, api)

        assertTrue(repo.ensureVisitedPlacesLoaded().isFailure)
        assertTrue(repo.ensureHistogramsLoaded().isFailure)
        assertNull(repo.visitedPlaces.value)
        assertNull(repo.histograms.value)
    }

    @Test
    fun `getLocationDetails caches in bounded LRU by location key`() = runTest {
        val calls = AtomicInteger(0)
        val api = object : StubPhotosApiService() {
            override suspend fun getLocationDetails(locationKey: String): Response<LocationDetailsResponse> {
                calls.incrementAndGet()
                return detailsResponse(locationKey)
            }
        }
        val repo = createRepo(this, api)

        for (key in 0 until ExploreRepository.MAX_CACHED_LOCATIONS) {
            val details = repo.getLocationDetails(key.toString()).getOrThrow()
            assertEquals(key.toString(), details.location.id)
        }
        assertEquals(10, calls.get())

        repo.getLocationDetails("5").getOrThrow()
        assertEquals(10, calls.get())

        repo.getLocationDetails("10").getOrThrow()
        assertEquals(11, calls.get())

        repo.getLocationDetails("5").getOrThrow()
        assertEquals(11, calls.get())

        repo.getLocationDetails("0").getOrThrow()
        assertEquals(12, calls.get())
    }

    @Test
    fun `getLocationDetails dirty cache refetches and force bypasses cache`() = runTest {
        val calls = AtomicInteger(0)
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getLocationDetails(locationKey: String): Response<LocationDetailsResponse> {
                val call = calls.incrementAndGet()
                return detailsResponse(locationKey, itemIds = listOf("item-$call"))
            }
        }
        val repo = createRepo(this, api, coordinator)

        val first = repo.getLocationDetails("place:1").getOrThrow()
        assertEquals("item-1", first.items.single().id)
        assertEquals(1, calls.get())

        val forced = repo.getLocationDetails("place:1", force = true).getOrThrow()
        assertEquals("item-2", forced.items.single().id)
        assertEquals(2, calls.get())

        coordinator.onCloudItemsChanged(upserted = setOf("cloud-x"), deleted = emptyList())
        advanceUntilIdle()
        assertEquals(2, calls.get())

        val refreshed = repo.getLocationDetails("place:1").getOrThrow()
        assertEquals("item-3", refreshed.items.single().id)
        assertEquals(3, calls.get())

        val cached = repo.getLocationDetails("place:1").getOrThrow()
        assertEquals("item-3", cached.items.single().id)
        assertEquals(3, calls.get())
    }

    @Test
    fun `getLocationDetails maps 404 to LocationNotFoundException and evicts cache`() = runTest {
        val calls = AtomicInteger(0)
        var status = 200
        val api = object : StubPhotosApiService() {
            override suspend fun getLocationDetails(locationKey: String): Response<LocationDetailsResponse> {
                calls.incrementAndGet()
                return if (status == 200) {
                    detailsResponse(locationKey)
                } else {
                    httpError(status)
                }
            }
        }
        val repo = createRepo(this, api)

        repo.getLocationDetails("place:1").getOrThrow()
        assertEquals(1, calls.get())

        status = 503
        assertTrue(repo.getLocationDetails("place:1", force = true).isFailure)
        assertEquals(2, calls.get())
        // Cached entry survives non-404 failure.
        status = 200
        assertEquals("place:1", repo.getLocationDetails("place:1").getOrThrow().location.id)
        assertEquals(2, calls.get())

        status = 404
        val notFound = repo.getLocationDetails("place:1", force = true)
        assertEquals(3, calls.get())
        assertTrue(notFound.exceptionOrNull() is LocationNotFoundException)

        val again = repo.getLocationDetails("place:1")
        assertEquals(4, calls.get())
        assertTrue(again.exceptionOrNull() is LocationNotFoundException)
    }

    @Test
    fun `cloud deletions prune cached details immediately and upserts refetch on next open`() = runTest {
        val detailsCalls = AtomicInteger(0)
        val visitedCalls = AtomicInteger(0)
        val histogramCalls = AtomicInteger(0)
        var failDetails = false
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getLocationDetails(locationKey: String): Response<LocationDetailsResponse> {
                val call = detailsCalls.incrementAndGet()
                if (failDetails) return httpError(503)
                return detailsResponse(locationKey, itemIds = if (call == 1) listOf("a", "b") else listOf("b"))
            }

            override suspend fun getVisitedPlaces(): Response<List<VisitedLocationDto>> {
                visitedCalls.incrementAndGet()
                return Response.success(listOf(visitedDto()))
            }

            override suspend fun getExploreHistograms(): Response<HistogramResponseDto> {
                histogramCalls.incrementAndGet()
                return Response.success(HistogramResponseDto())
            }
        }
        val repo = createRepo(this, api, coordinator)

        repo.ensureVisitedPlacesLoaded().getOrThrow()
        repo.ensureHistogramsLoaded().getOrThrow()
        repo.getLocationDetails("place:1").getOrThrow()
        assertEquals(1, visitedCalls.get())
        assertEquals(1, histogramCalls.get())
        assertEquals(1, detailsCalls.get())

        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = setOf("a"))
        advanceUntilIdle()

        failDetails = true
        assertTrue(repo.getLocationDetails("place:1").isFailure)
        assertEquals(2, detailsCalls.get())
        failDetails = false
        val pruned = repo.getLocationDetails("place:1").getOrThrow()
        assertEquals(listOf("b"), pruned.items.map { it.id })
        assertEquals(1L, pruned.location.photoCount)
        assertEquals(3, detailsCalls.get())

        assertEquals(1, repo.ensureVisitedPlacesLoaded().getOrThrow().size)
        assertEquals(7, repo.ensureHistogramsLoaded().getOrThrow().dayOfWeek.size)
        assertEquals(2, visitedCalls.get())
        assertEquals(2, histogramCalls.get())
    }

    @Test
    fun `redirectedMediaIds rewrites cloud_ pairs clears hasThumbnails without marking dirty`() = runTest {
        val calls = AtomicInteger(0)
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getLocationDetails(locationKey: String): Response<LocationDetailsResponse> {
                calls.incrementAndGet()
                return detailsResponse(
                    locationKey,
                    itemIds = listOf("old", "cloud_nested", "local-1", "keep"),
                    thumbnailId = "old",
                    hasThumbnails = true,
                )
            }
        }
        val repo = createRepo(this, api, coordinator)

        repo.getLocationDetails("place:1").getOrThrow()
        assertEquals(1, calls.get())

        coordinator.onItemIdRedirected("cloud_old", "cloud_new")
        coordinator.onItemIdRedirected("cloud_cloud_nested", "cloud_cloud_renamed")
        coordinator.onItemIdRedirected("local-1", "cloud_new")
        coordinator.onItemIdRedirected("cloud_keep", "local-2")
        advanceUntilIdle()

        val result = repo.getLocationDetails("place:1").getOrThrow()
        assertEquals(1, calls.get())
        assertEquals(listOf("new", "cloud_renamed", "local-1", "keep"), result.items.map { it.id })
        assertFalse(result.items[0].hasThumbnails)
        assertFalse(result.items[1].hasThumbnails)
        assertTrue(result.items[2].hasThumbnails)
        assertTrue(result.items[3].hasThumbnails)
        assertEquals("new", result.location.thumbnailId)
    }

    @Test
    fun `mid-flight cloud change keeps dirty state and does not resurrect deleted items`() = runTest {
        val detailsCalls = AtomicInteger(0)
        val visitedCalls = AtomicInteger(0)
        val histogramCalls = AtomicInteger(0)
        val releaseStale = CompletableDeferred<Unit>()
        var blockStaleRefresh = false
        var failDetails = false
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getLocationDetails(locationKey: String): Response<LocationDetailsResponse> {
                val call = detailsCalls.incrementAndGet()
                if (failDetails) return httpError(503)
                if (blockStaleRefresh && call == 2) {
                    releaseStale.await()
                    return detailsResponse(locationKey, itemIds = listOf("a", "b"))
                }
                return detailsResponse(
                    locationKey,
                    itemIds = if (call == 1) listOf("a", "b") else listOf("b"),
                )
            }

            override suspend fun getVisitedPlaces(): Response<List<VisitedLocationDto>> {
                val call = visitedCalls.incrementAndGet()
                if (blockStaleRefresh && call == 2) {
                    releaseStale.await()
                    return Response.success(listOf(visitedDto(id = "place:stale", name = "Stale")))
                }
                return Response.success(listOf(visitedDto(id = "place:$call", name = "Place $call")))
            }

            override suspend fun getExploreHistograms(): Response<HistogramResponseDto> {
                val call = histogramCalls.incrementAndGet()
                if (blockStaleRefresh && call == 2) {
                    releaseStale.await()
                    return Response.success(
                        HistogramResponseDto(dayOfWeek = listOf(DayOfWeekBucketDto(day = 1, count = 99))),
                    )
                }
                return Response.success(
                    HistogramResponseDto(dayOfWeek = listOf(DayOfWeekBucketDto(day = 1, count = call.toLong()))),
                )
            }
        }
        val repo = createRepo(this, api, coordinator)

        val initialPlaces = repo.ensureVisitedPlacesLoaded().getOrThrow()
        val initialHistograms = repo.ensureHistogramsLoaded().getOrThrow()
        repo.getLocationDetails("place:1").getOrThrow()

        blockStaleRefresh = true
        val stalePlaces = async { repo.ensureVisitedPlacesLoaded(force = true) }
        val staleHistograms = async { repo.ensureHistogramsLoaded(force = true) }
        val staleDetails = async { repo.getLocationDetails("place:1", force = true) }
        runCurrent()

        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = setOf("a"))
        advanceUntilIdle()

        releaseStale.complete(Unit)
        stalePlaces.await().getOrThrow()
        staleHistograms.await().getOrThrow()
        staleDetails.await().getOrThrow()

        assertEquals(initialPlaces, repo.visitedPlaces.value)
        assertEquals(initialHistograms, repo.histograms.value)

        blockStaleRefresh = false
        failDetails = true
        assertTrue(repo.getLocationDetails("place:1").isFailure)
        assertEquals(3, detailsCalls.get())
        failDetails = false
        val refreshed = repo.getLocationDetails("place:1").getOrThrow()
        assertEquals(listOf("b"), refreshed.items.map { it.id })
        assertEquals(1L, refreshed.location.photoCount)
        assertEquals(4, detailsCalls.get())

        assertEquals("Place 3", repo.ensureVisitedPlacesLoaded().getOrThrow().single().name)
        assertEquals(3, visitedCalls.get())
        assertEquals(3L, repo.ensureHistogramsLoaded().getOrThrow().dayOfWeek.first().count)
        assertEquals(3, histogramCalls.get())
    }

    @Test
    fun `getExploreTable sends sort and maps page to domain`() = runTest {
        var capturedLimit: Int? = null
        var capturedOffset: Int? = null
        var capturedSort: List<String>? = null
        var capturedIncludeTotal: Boolean? = null
        var fail = false
        val api = object : StubPhotosApiService() {
            override suspend fun getExploreTable(
                limit: Int?,
                offset: Int?,
                sort: List<String>?,
                includeTotal: Boolean?,
            ): Response<PaginatedExploreTableResponseDto> {
                capturedLimit = limit
                capturedOffset = offset
                capturedSort = sort
                capturedIncludeTotal = includeTotal
                if (fail) return httpError(500)
                return Response.success(
                    PaginatedExploreTableResponseDto(
                        data = listOf(
                            ExploreMediaItemDto(
                                id = "abc",
                                takenAtLocal = "2025-03-04T05:06:07",
                                durationMs = 1500,
                                ratio = 1.5f,
                                sortTimestamp = 123L,
                                timezoneOffsetMinutes = 60,
                            ),
                        ),
                        total = 1,
                        limit = 50,
                        offset = 100,
                    ),
                )
            }
        }
        val repo = createRepo(this, api)

        val page = repo.getExploreTable(
            sortField = ExploreSortField.TEMPERATURE,
            direction = SortDirection.Desc,
            limit = 50,
            offset = 100,
        ).getOrThrow()

        assertEquals(50, capturedLimit)
        assertEquals(100, capturedOffset)
        assertEquals(listOf("temperature:desc"), capturedSort)
        assertEquals(false, capturedIncludeTotal)
        assertEquals(1500L, page.items.single().durationMs)
        assertEquals(1.5f, page.items.single().ratio)
        assertEquals(123L, page.items.single().sortTimestamp)
        assertEquals(60, page.items.single().timezoneOffsetMinutes)
        assertEquals(1L, page.total)
        assertEquals(50, page.limit)
        assertEquals(100, page.offset)

        repo.getExploreTable().getOrThrow()
        assertEquals(50, capturedLimit)
        assertEquals(0, capturedOffset)
        assertEquals(listOf("takenAtLocal:desc"), capturedSort)
        assertNull(capturedIncludeTotal)

        fail = true
        assertTrue(repo.getExploreTable().isFailure)
    }

    @Test
    fun `clearInMemoryState cancels in-flight fetch nulls flows and clears caches`() = runTest {
        val visitedCalls = AtomicInteger(0)
        val histogramCalls = AtomicInteger(0)
        val detailsCalls = AtomicInteger(0)
        val secondVisitedCancelled = AtomicBoolean(false)
        var hangSecondVisited = false
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getVisitedPlaces(): Response<List<VisitedLocationDto>> {
                val call = visitedCalls.incrementAndGet()
                if (hangSecondVisited && call == 2) {
                    try {
                        awaitCancellation()
                    } finally {
                        secondVisitedCancelled.set(true)
                    }
                }
                return Response.success(listOf(visitedDto(id = "place:$call", name = "Place $call")))
            }

            override suspend fun getExploreHistograms(): Response<HistogramResponseDto> {
                val call = histogramCalls.incrementAndGet()
                return Response.success(
                    HistogramResponseDto(
                        dayOfWeek = listOf(DayOfWeekBucketDto(day = 1, count = call.toLong())),
                    ),
                )
            }

            override suspend fun getLocationDetails(locationKey: String): Response<LocationDetailsResponse> {
                val call = detailsCalls.incrementAndGet()
                return detailsResponse(locationKey, itemIds = listOf("item-$call"))
            }
        }
        val repo = createRepo(this, api, coordinator)

        repo.ensureVisitedPlacesLoaded().getOrThrow()
        repo.ensureHistogramsLoaded().getOrThrow()
        repo.getLocationDetails("place:1").getOrThrow()
        assertEquals(1, visitedCalls.get())
        assertEquals(1, histogramCalls.get())
        assertEquals(1, detailsCalls.get())

        hangSecondVisited = true
        coordinator.onCloudItemsChanged(upserted = setOf("cloud-x"), deleted = emptyList())
        advanceUntilIdle()

        val inFlight = async { repo.ensureVisitedPlacesLoaded() }
        runCurrent()
        assertEquals(2, visitedCalls.get())

        repo.clearInMemoryState()
        advanceUntilIdle()

        assertTrue(inFlight.await().isFailure)
        assertTrue(secondVisitedCancelled.get())
        assertNull(repo.visitedPlaces.value)
        assertNull(repo.histograms.value)

        coordinator.onCloudItemsChanged(upserted = setOf("cloud-late"), deleted = emptyList())
        advanceUntilIdle()
        assertNull(repo.visitedPlaces.value)
        assertNull(repo.histograms.value)

        hangSecondVisited = false
        assertEquals("Place 3", repo.ensureVisitedPlacesLoaded().getOrThrow().single().name)
        assertEquals(3, visitedCalls.get())
        assertEquals(2L, repo.ensureHistogramsLoaded().getOrThrow().dayOfWeek.first().count)
        assertEquals(2, histogramCalls.get())
        val freshDetails = repo.getLocationDetails("place:1").getOrThrow()
        assertEquals("item-2", freshDetails.items.single().id)
        assertEquals(2, detailsCalls.get())
    }
}
