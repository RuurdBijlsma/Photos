package dev.ruurd.photos.core.network.dto

import kotlinx.serialization.Serializable

/** `POST /api/upload/check-hashes`; the server keys on BLAKE3 lowercase hex. */
@Serializable
data class CheckHashesRequestDto(
    val hashes: List<String>,
)

/** Requested hash -> the non-deleted media item ids that have it. */
@Serializable
data class CheckHashesResponseDto(
    val hashes: Map<String, List<String>> = emptyMap(),
)
