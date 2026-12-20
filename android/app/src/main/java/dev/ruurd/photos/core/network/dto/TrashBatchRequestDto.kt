package dev.ruurd.photos.core.network.dto

import kotlinx.serialization.Serializable

/**
 * `DELETE /api/trash/soft-delete`, `POST /api/trash/restore`, and `DELETE /api/trash/hard-delete`
 * share this body; the server keys on its `cloudId`, never Room's surrogate `id`.
 */
@Serializable
data class TrashBatchRequestDto(
    val ids: List<String>,
)
