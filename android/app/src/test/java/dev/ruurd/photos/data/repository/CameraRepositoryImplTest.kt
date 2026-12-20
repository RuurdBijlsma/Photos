package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.network.proto.CameraInfo
import dev.ruurd.photos.core.network.proto.FullCameraPhotosResponse
import dev.ruurd.photos.core.network.proto.ListCameraResponse
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.CameraSummary
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.StubPhotosApiService
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class CameraRepositoryImplTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private class FakeCameraApi : StubPhotosApiService() {
        var listResponse: () -> Response<ListCameraResponse> = {
            Response.success(ListCameraResponse.getDefaultInstance())
        }
        var photosResponse: (String, String) -> Response<FullCameraPhotosResponse> = { _, _ ->
            Response.success(FullCameraPhotosResponse.getDefaultInstance())
        }
        val photoRequests = mutableListOf<Pair<String, String>>()

        override suspend fun listCameras(): Response<ListCameraResponse> = listResponse()

        override suspend fun getCameraPhotos(
            make: String,
            model: String,
        ): Response<FullCameraPhotosResponse> {
            photoRequests += make to model
            return photosResponse(make, model)
        }
    }

    private fun cameraInfo(
        make: String,
        model: String,
        photoCount: Int,
        thumbnailId: String,
    ): CameraInfo = CameraInfo.newBuilder()
        .setMake(make)
        .setModel(model)
        .setPhotoCount(photoCount)
        .setThumbnailId(thumbnailId)
        .build()

    @Test
    fun `getCameras enriches non-blank covers from preferred Room rows and leaves absent covers false`() = runTest(testDispatcher) {
        val backing = FakeMediaRepository()
        val requestedBatches = mutableListOf<List<String>>()
        val mediaRepository = object : MediaRepository by backing {
            override suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity> {
                requestedBatches += cloudIds
                return backing.getAllByCloudIds(cloudIds)
            }
        }
        backing.upsertAll(
            listOf(
                MediaEntity(
                    id = "cloud_c1",
                    cloudId = "c1",
                    localContentUri = null,
                    syncStatus = SyncStatus.CLOUD_ONLY,
                    hasThumbnails = false,
                ),
                MediaEntity(
                    id = "local_b",
                    cloudId = "c1",
                    localContentUri = null,
                    syncStatus = SyncStatus.SYNCED,
                    hasThumbnails = true,
                ),
                MediaEntity(
                    id = "local_z",
                    cloudId = "c1",
                    localContentUri = "content://z",
                    syncStatus = SyncStatus.SYNCED,
                    hasThumbnails = true,
                ),
                // Lowest-id SYNCED row with a phone copy must win deterministically.
                MediaEntity(
                    id = "local_a",
                    cloudId = "c1",
                    localContentUri = "content://a",
                    syncStatus = SyncStatus.SYNCED,
                    hasThumbnails = true,
                ),
            ),
        )
        val api = FakeCameraApi().apply {
            listResponse = {
                Response.success(
                    ListCameraResponse.newBuilder()
                        .addCameras(cameraInfo("Apple", "iPhone", 5, "c1"))
                        .addCameras(cameraInfo("Canon", "EOS", 2, "c2"))
                        .addCameras(cameraInfo("Blank", "X", 1, ""))
                        .build(),
                )
            }
        }
        val repository = CameraRepositoryImpl(
            apiService = api,
            mediaRepository = mediaRepository,
            hydrator = RemoteMediaHydrator(mediaRepository, dispatchers),
            dispatchers = dispatchers,
        )

        val cameras = repository.getCameras().getOrThrow()

        assertEquals(listOf(listOf("c1", "c2")), requestedBatches)
        assertEquals(
            listOf(
                CameraSummary(
                    make = "Apple",
                    model = "iPhone",
                    photoCount = 5,
                    thumbnailId = "c1",
                    coverHasThumbnails = true,
                    coverLocalContentUri = "content://a",
                ),
                CameraSummary(
                    make = "Canon",
                    model = "EOS",
                    photoCount = 2,
                    thumbnailId = "c2",
                    coverHasThumbnails = false,
                    coverLocalContentUri = null,
                ),
                CameraSummary(
                    make = "Blank",
                    model = "X",
                    photoCount = 1,
                    thumbnailId = "",
                    coverHasThumbnails = false,
                    coverLocalContentUri = null,
                ),
            ),
            cameras,
        )
    }

    @Test
    fun `getCameras fails on a non-success response`() = runTest(testDispatcher) {
        val api = FakeCameraApi().apply {
            listResponse = { Response.error(500, "".toResponseBody()) }
        }
        val backing = FakeMediaRepository()
        val repository = CameraRepositoryImpl(
            apiService = api,
            mediaRepository = backing,
            hydrator = RemoteMediaHydrator(backing, dispatchers),
            dispatchers = dispatchers,
        )

        val failure = repository.getCameras().exceptionOrNull() as MutationException

        assertEquals(500, failure.httpCode)
    }

    @Test
    fun `getCameraPhotos guards blank make or model without calling the API`() = runTest(testDispatcher) {
        val api = FakeCameraApi()
        val backing = FakeMediaRepository()
        val repository = CameraRepositoryImpl(
            apiService = api,
            mediaRepository = backing,
            hydrator = RemoteMediaHydrator(backing, dispatchers),
            dispatchers = dispatchers,
        )

        val blankMake = repository.getCameraPhotos(" ", "iPhone").getOrThrow()
        val blankModel = repository.getCameraPhotos("Apple", "").getOrThrow()

        assertTrue(api.photoRequests.isEmpty())
        assertTrue(blankMake.itemsList.isEmpty())
        assertTrue(blankModel.itemsList.isEmpty())
    }

    @Test
    fun `getCameraPhotos returns server items on success`() = runTest(testDispatcher) {
        val api = FakeCameraApi().apply {
            photosResponse = { _, _ ->
                Response.success(
                    FullCameraPhotosResponse.newBuilder()
                        .setCamera(cameraInfo("Apple", "iPhone", 1, "c1"))
                        .addItems(SimpleTimelineItem.newBuilder().setId("c1").build())
                        .build(),
                )
            }
        }
        val backing = FakeMediaRepository()
        val repository = CameraRepositoryImpl(
            apiService = api,
            mediaRepository = backing,
            hydrator = RemoteMediaHydrator(backing, dispatchers),
            dispatchers = dispatchers,
        )

        val response = repository.getCameraPhotos("Apple", "iPhone").getOrThrow()

        assertEquals(listOf("c1"), response.itemsList.map { it.id })
        assertEquals(listOf("Apple" to "iPhone"), api.photoRequests)
    }

    @Test
    fun `getCameraPhotos treats HTTP 404 as an empty camera`() = runTest(testDispatcher) {
        val api = FakeCameraApi().apply {
            photosResponse = { _, _ -> Response.error(404, "".toResponseBody()) }
        }
        val backing = FakeMediaRepository()
        val repository = CameraRepositoryImpl(
            apiService = api,
            mediaRepository = backing,
            hydrator = RemoteMediaHydrator(backing, dispatchers),
            dispatchers = dispatchers,
        )

        val response = repository.getCameraPhotos("Apple", "iPhone").getOrThrow()

        assertTrue(response.itemsList.isEmpty())
        assertEquals(0, response.camera.photoCount)
        assertEquals("Apple", response.camera.make)
        assertEquals("iPhone", response.camera.model)
    }

    @Test
    fun `getCameraPhotos returns failure on non-404 errors`() = runTest(testDispatcher) {
        val api = FakeCameraApi().apply {
            photosResponse = { _, _ -> Response.error(503, "".toResponseBody()) }
        }
        val backing = FakeMediaRepository()
        val repository = CameraRepositoryImpl(
            apiService = api,
            mediaRepository = backing,
            hydrator = RemoteMediaHydrator(backing, dispatchers),
            dispatchers = dispatchers,
        )

        val failure = repository.getCameraPhotos("Apple", "iPhone").exceptionOrNull() as MutationException

        assertEquals(503, failure.httpCode)
    }
}
