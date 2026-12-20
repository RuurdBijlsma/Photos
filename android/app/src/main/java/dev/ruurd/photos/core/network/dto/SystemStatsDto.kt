package dev.ruurd.photos.core.network.dto

import kotlinx.serialization.Serializable

/**
 * `GET /api/system/stats`. Only the flags the mobile client needs are modeled; the server's disk
 * and clustering fields are ignored by the shared JSON parser (`ignoreUnknownKeys = true`).
 */
@Serializable
data class SystemStatsDto(
    val allowFileDeletion: Boolean = false,
    val allowFileModifications: Boolean = false,
    val isIngesting: Boolean = false,
    val mediaFolderAvailable: Boolean = false,
)
