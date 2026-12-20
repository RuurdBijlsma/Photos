package dev.ruurd.photos.domain.model

import androidx.compose.runtime.Immutable

/** A camera group from `GET /api/camera` with its Room-backed cover enrichment. */
@Immutable
data class CameraSummary(
    val make: String,
    val model: String,
    val photoCount: Int,
    val thumbnailId: String,
    val coverHasThumbnails: Boolean = false,
    val coverLocalContentUri: String? = null,
)
