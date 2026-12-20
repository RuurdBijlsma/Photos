package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.proto.CameraInfo
import dev.ruurd.photos.core.network.proto.FullCameraPhotosResponse
import dev.ruurd.photos.domain.model.CameraSummary
import dev.ruurd.photos.domain.repository.CameraRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

class CameraRepositoryImpl(
    private val apiService: PhotosApiService,
    private val mediaRepository: MediaRepository,
    private val hydrator: RemoteMediaHydrator,
    private val dispatchers: AppDispatchers,
) : CameraRepository {

    override suspend fun getCameras(): Result<List<CameraSummary>> = withContext(dispatchers.io) {
        try {
            val response = apiService.listCameras()
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(httpFailure(response.code()))
            }

            val thumbnailIds = body.camerasList
                .map { it.thumbnailId.takeIf(String::isNotBlank) }
                .filterNotNull()
                .distinct()
            val preferredByCloudId = if (thumbnailIds.isEmpty()) {
                emptyMap()
            } else {
                hydrator.indexPreferredByCloudId(mediaRepository.getAllByCloudIds(thumbnailIds))
            }

            val summaries = body.camerasList.map { info ->
                val cover = info.thumbnailId
                    .takeIf(String::isNotBlank)
                    ?.let(preferredByCloudId::get)
                CameraSummary(
                    make = info.make,
                    model = info.model,
                    photoCount = info.photoCount,
                    thumbnailId = info.thumbnailId,
                    coverHasThumbnails = cover?.hasThumbnails == true,
                    coverLocalContentUri = cover?.localContentUri,
                )
            }
            Result.success(summaries)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getCameraPhotos(
        make: String,
        model: String,
    ): Result<FullCameraPhotosResponse> = withContext(dispatchers.io) {
        if (make.isBlank() || model.isBlank()) {
            return@withContext Result.success(emptyPhotosResponse(make, model))
        }
        try {
            val response = apiService.getCameraPhotos(make, model)
            if (response.code() == 404) {
                return@withContext Result.success(emptyPhotosResponse(make, model))
            }
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(httpFailure(response.code()))
            }
            Result.success(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override fun clearSessionState() = Unit

    private fun httpFailure(code: Int): MutationException = MutationException("HTTP $code", httpCode = code)

    private fun emptyPhotosResponse(make: String, model: String): FullCameraPhotosResponse = FullCameraPhotosResponse.newBuilder()
        .setCamera(
            CameraInfo.newBuilder()
                .setMake(make)
                .setModel(model)
                .setPhotoCount(0)
                .setThumbnailId(""),
        )
        .build()
}
