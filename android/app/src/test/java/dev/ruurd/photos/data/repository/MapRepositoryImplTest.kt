package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.CloudItemsChange
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.network.proto.MapPhotoItem
import dev.ruurd.photos.core.network.proto.MapPhotosResponse
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.MapPhotoPoint
import dev.ruurd.photos.testing.StubPhotosApiService
import dev.ruurd.photos.testing.TestAppDispatchers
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
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class MapRepositoryImplTest {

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
    ): MapRepositoryImpl {
        val dispatchers = TestAppDispatchers(UnconfinedTestDispatcher(scope.testScheduler))
        return MapRepositoryImpl(
            apiService = api,
            mediaRefreshCoordinator = coordinator,
            scope = scope.backgroundScope,
            dispatchers = dispatchers,
        )
    }

    private fun mapPhotoItem(
        id: String,
        lat: Double = 52.37,
        lon: Double = 4.90,
        isVideo: Boolean = false,
        hasThumbnails: Boolean = true,
        durationMs: Int? = null,
        ratio: Float = 1.5f,
        sortTimestamp: Long = 0L,
        timezoneOffsetMinutes: Int = 0,
    ): MapPhotoItem {
        val itemBuilder = SimpleTimelineItem.newBuilder()
            .setId(id)
            .setIsVideo(isVideo)
            .setHasThumbnails(hasThumbnails)
            .setRatio(ratio)
        if (durationMs != null) itemBuilder.setDurationMs(durationMs)
        if (sortTimestamp != 0L) itemBuilder.setSortTimestamp(sortTimestamp)
        if (timezoneOffsetMinutes != 0) {
            itemBuilder.setTimezoneOffsetMinutes(timezoneOffsetMinutes)
        }
        return MapPhotoItem.newBuilder()
            .setLatitude(lat)
            .setLongitude(lon)
            .setItem(itemBuilder.build())
            .build()
    }

    private fun httpError(code: Int): Response<MapPhotosResponse> = Response.error(code, "".toResponseBody("text/plain".toMediaType()))

    @Test
    fun `ensureLoaded single-flights concurrent calls and reuses cache`() = runTest {
        val calls = AtomicInteger(0)
        val receivedTimestampsFlags = mutableListOf<Boolean>()
        val api = object : StubPhotosApiService() {
            override suspend fun getGeoPhotos(
                startDate: String?,
                endDate: String?,
                includeTimestamps: Boolean,
            ): Response<MapPhotosResponse> {
                calls.incrementAndGet()
                receivedTimestampsFlags += includeTimestamps
                delay(100)
                return Response.success(
                    MapPhotosResponse.newBuilder()
                        .addItems(mapPhotoItem("cloud-1"))
                        .build(),
                )
            }
        }
        val repo = createRepo(this, api)

        val first = async { repo.ensureLoaded() }
        val second = async { repo.ensureLoaded() }
        advanceUntilIdle()

        val firstResult = first.await().getOrThrow()
        val secondResult = second.await().getOrThrow()
        val cachedResult = repo.ensureLoaded().getOrThrow()

        assertEquals(1, calls.get())
        assertEquals(listOf(true), receivedTimestampsFlags)
        assertEquals(firstResult, secondResult)
        assertEquals(firstResult, cachedResult)
        assertFalse(repo.isDirty.value)
    }

    @Test
    fun `ensureLoaded maps compact points, precomputes yearMonth, normalizes ratios, skips blanks`() = runTest {
        val marchUtcCrossingToApril = Instant.parse("2025-03-31T23:30:00Z").toEpochMilli()
        val api = object : StubPhotosApiService() {
            override suspend fun getGeoPhotos(
                startDate: String?,
                endDate: String?,
                includeTimestamps: Boolean,
            ): Response<MapPhotosResponse> = Response.success(
                MapPhotosResponse.newBuilder()
                    .addItems(
                        mapPhotoItem(
                            id = "valid-video",
                            lat = 52.37,
                            lon = 4.91,
                            isVideo = true,
                            hasThumbnails = true,
                            durationMs = 4500,
                            ratio = 1.75f,
                            sortTimestamp = marchUtcCrossingToApril,
                            timezoneOffsetMinutes = 120,
                        ),
                    )
                    .addItems(mapPhotoItem(id = "zero-ratio", ratio = 0f))
                    .addItems(mapPhotoItem(id = "neg-ratio", ratio = -2f))
                    .addItems(mapPhotoItem(id = "nan-ratio", ratio = Float.NaN))
                    .addItems(mapPhotoItem(id = "inf-ratio", ratio = Float.POSITIVE_INFINITY))
                    .addItems(mapPhotoItem(id = "   "))
                    .addItems(MapPhotoItem.newBuilder().setLatitude(1.0).setLongitude(2.0).build())
                    .build(),
            )
        }
        val repo = createRepo(this, api)

        val points = repo.ensureLoaded().getOrThrow()

        assertEquals(5, points.size)
        assertEquals(
            MapPhotoPoint(
                cloudId = "valid-video",
                latitude = 52.37,
                longitude = 4.91,
                isVideo = true,
                hasThumbnails = true,
                durationMs = 4500,
                ratio = 1.75f,
                sortTimestamp = marchUtcCrossingToApril,
                timezoneOffsetMinutes = 120,
                yearMonth = 202504,
            ),
            points[0],
        )
        assertEquals(listOf(1f, 1f, 1f, 1f), points.drop(1).map { it.ratio })
        assertEquals(points, repo.points.value)
    }

    @Test
    fun `initial HTTP failure returns failure and leaves points null`() = runTest {
        val api = object : StubPhotosApiService() {
            override suspend fun getGeoPhotos(
                startDate: String?,
                endDate: String?,
                includeTimestamps: Boolean,
            ): Response<MapPhotosResponse> = httpError(500)
        }
        val repo = createRepo(this, api)

        val result = repo.ensureLoaded()

        assertTrue(result.isFailure)
        assertNull(repo.points.value)
        assertFalse(repo.isDirty.value)
    }

    @Test
    fun `upserted change marks cache dirty without refetching until next ensureLoaded`() = runTest {
        val calls = AtomicInteger(0)
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getGeoPhotos(
                startDate: String?,
                endDate: String?,
                includeTimestamps: Boolean,
            ): Response<MapPhotosResponse> {
                val call = calls.incrementAndGet()
                val items = if (call == 1) {
                    listOf(mapPhotoItem("cloud-a"))
                } else {
                    listOf(mapPhotoItem("cloud-a"), mapPhotoItem("cloud-b"))
                }
                return Response.success(
                    MapPhotosResponse.newBuilder().addAllItems(items).build(),
                )
            }
        }
        val repo = createRepo(this, api, coordinator)

        val initial = repo.ensureLoaded().getOrThrow()
        assertEquals(listOf("cloud-a"), initial.map { it.cloudId })
        assertEquals(1, calls.get())

        coordinator.onCloudItemsChanged(upserted = setOf("cloud-a"), deleted = emptyList())
        advanceUntilIdle()

        assertTrue(repo.isDirty.value)
        assertEquals(1, calls.get())
        assertEquals(listOf("cloud-a"), repo.points.value?.map { it.cloudId })

        val refreshed = repo.ensureLoaded().getOrThrow()
        assertEquals(2, calls.get())
        assertFalse(repo.isDirty.value)
        assertEquals(listOf("cloud-a", "cloud-b"), refreshed.map { it.cloudId })
    }

    @Test
    fun `force refresh refetches when clean and failure retains cache and dirty flag`() = runTest {
        val calls = AtomicInteger(0)
        var shouldFail = false
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getGeoPhotos(
                startDate: String?,
                endDate: String?,
                includeTimestamps: Boolean,
            ): Response<MapPhotosResponse> {
                val call = calls.incrementAndGet()
                if (shouldFail) return httpError(503)
                return Response.success(
                    MapPhotosResponse.newBuilder()
                        .addItems(mapPhotoItem("v$call"))
                        .build(),
                )
            }
        }
        val repo = createRepo(this, api, coordinator)

        assertEquals(listOf("v1"), repo.ensureLoaded().getOrThrow().map { it.cloudId })
        assertEquals(listOf("v2"), repo.ensureLoaded(force = true).getOrThrow().map { it.cloudId })
        assertEquals(2, calls.get())

        coordinator.onCloudItemsChanged(upserted = setOf("v2"), deleted = emptyList())
        advanceUntilIdle()
        assertTrue(repo.isDirty.value)

        shouldFail = true
        val fallback = repo.ensureLoaded(force = true).getOrThrow()

        assertEquals(3, calls.get())
        assertEquals(listOf("v2"), fallback.map { it.cloudId })
        assertEquals(listOf("v2"), repo.points.value?.map { it.cloudId })
        assertTrue(repo.isDirty.value)
    }

    @Test
    fun `deleted change removes matching cached points immediately`() = runTest {
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getGeoPhotos(
                startDate: String?,
                endDate: String?,
                includeTimestamps: Boolean,
            ): Response<MapPhotosResponse> = Response.success(
                MapPhotosResponse.newBuilder()
                    .addItems(mapPhotoItem("cloud-a"))
                    .addItems(mapPhotoItem("cloud-b"))
                    .build(),
            )
        }
        val repo = createRepo(this, api, coordinator)

        repo.ensureLoaded().getOrThrow()
        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = setOf("cloud-a"))
        advanceUntilIdle()

        assertEquals(listOf("cloud-b"), repo.points.value?.map { it.cloudId })
        assertFalse(repo.isDirty.value)
    }

    @Test
    fun `redirects rewrite only cloud_ to cloud_ pairs without marking dirty`() = runTest {
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getGeoPhotos(
                startDate: String?,
                endDate: String?,
                includeTimestamps: Boolean,
            ): Response<MapPhotosResponse> = Response.success(
                MapPhotosResponse.newBuilder()
                    .addItems(mapPhotoItem("old"))
                    .addItems(mapPhotoItem("cloud_nested"))
                    .addItems(mapPhotoItem("local-1"))
                    .addItems(mapPhotoItem("keep"))
                    .build(),
            )
        }
        val repo = createRepo(this, api, coordinator)

        repo.ensureLoaded().getOrThrow()

        coordinator.onItemIdRedirected("cloud_old", "cloud_new")
        coordinator.onItemIdRedirected("cloud_cloud_nested", "cloud_cloud_renamed")
        coordinator.onItemIdRedirected("local-1", "cloud_new")
        coordinator.onItemIdRedirected("cloud_keep", "local-2")
        advanceUntilIdle()

        assertEquals(
            listOf("new", "cloud_renamed", "local-1", "keep"),
            repo.points.value?.map { it.cloudId },
        )
        assertFalse(repo.isDirty.value)
    }

    @Test
    fun `clearInMemoryState cancels in-flight fetch, nulls points, and clears dirty`() = runTest {
        val calls = AtomicInteger(0)
        val firstCancelled = AtomicBoolean(false)
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun getGeoPhotos(
                startDate: String?,
                endDate: String?,
                includeTimestamps: Boolean,
            ): Response<MapPhotosResponse> {
                val call = calls.incrementAndGet()
                if (call == 1) {
                    return Response.success(
                        MapPhotosResponse.newBuilder()
                            .addItems(mapPhotoItem("before-clear"))
                            .build(),
                    )
                }
                if (call == 2) {
                    try {
                        awaitCancellation()
                    } finally {
                        firstCancelled.set(true)
                    }
                }
                return Response.success(
                    MapPhotosResponse.newBuilder()
                        .addItems(mapPhotoItem("after-clear"))
                        .build(),
                )
            }
        }
        val repo = createRepo(this, api, coordinator)

        repo.ensureLoaded().getOrThrow()
        coordinator.onCloudItemsChanged(upserted = setOf("before-clear"), deleted = emptyList())
        advanceUntilIdle()
        assertTrue(repo.isDirty.value)

        val inFlight = async { repo.ensureLoaded() }
        runCurrent()

        repo.clearInMemoryState()
        advanceUntilIdle()

        assertTrue(inFlight.await().isFailure)
        assertTrue(firstCancelled.get())
        assertNull(repo.points.value)
        assertFalse(repo.isDirty.value)

        val reloaded = repo.ensureLoaded().getOrThrow()
        assertEquals(3, calls.get())
        assertEquals(listOf("after-clear"), reloaded.map { it.cloudId })
    }
}
