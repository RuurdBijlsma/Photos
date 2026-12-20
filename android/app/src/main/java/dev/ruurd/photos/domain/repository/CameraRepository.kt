package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.core.network.proto.FullCameraPhotosResponse
import dev.ruurd.photos.domain.model.CameraSummary

interface CameraRepository {
    /** `GET /api/camera`, enriching each cover's `thumbnailId` from Room when available. */
    suspend fun getCameras(): Result<List<CameraSummary>>

    /** `GET /api/camera/{make}/{model}`; an empty camera (`404`) is an empty item list. */
    suspend fun getCameraPhotos(make: String, model: String): Result<FullCameraPhotosResponse>

    /** No in-memory state to clear; kept so session cleanup can call every remote repository. */
    fun clearSessionState()
}
