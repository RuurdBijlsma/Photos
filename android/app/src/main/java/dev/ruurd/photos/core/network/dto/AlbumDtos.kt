package dev.ruurd.photos.core.network.dto

import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.database.entity.AlbumSort
import kotlinx.serialization.Serializable

/** Query parameter for `GET /api/album`. Serializes as camelCase (`updatedAt`, `latestPhoto`, `name`). */
@Serializable
enum class AlbumSortField(val wireValue: String) {
    UpdatedAt("updatedAt"),
    LatestPhoto("latestPhoto"),
    Name("name"),
    ;

    override fun toString(): String = wireValue
}

/** Query parameter for `GET /api/album`. Serializes as lowercase (`asc`, `desc`). */
@Serializable
enum class SortDirection(val wireValue: String) {
    Desc("desc"),
    Asc("asc"),
    ;

    override fun toString(): String = wireValue
}

@Serializable
data class AlbumDto(
    val id: String = "",
    val ownerId: Int = 0,
    val name: String = "",
    val thumbnailId: String? = null,
    val description: String? = null,
    val isPublic: Boolean = false,
    val sortMode: AlbumSort = AlbumSort.DateAsc,
    val mediaCount: Int = 0,
    val latestMediaItemTimestamp: String? = null,
    val earliestMediaItemTimestamp: String? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
)

@Serializable
data class UserAlbumDto(
    val id: String = "",
    val ownerId: Int = 0,
    val name: String = "",
    val thumbnailId: String? = null,
    val description: String? = null,
    val isPublic: Boolean = false,
    val sortMode: AlbumSort = AlbumSort.DateAsc,
    val mediaCount: Int = 0,
    val latestMediaItemTimestamp: String? = null,
    val earliestMediaItemTimestamp: String? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
    val userRole: AlbumRole? = null,
)

/**
 * All fields except [description] are required: the shared Json instance uses
 * `encodeDefaults = false`, so a defaulted field would be dropped from the body and the server
 * rejects the request (it requires `isPublic` and `mediaItemIds`).
 */
@Serializable
data class CreateAlbumRequestDto(
    val name: String,
    val description: String? = null,
    val isPublic: Boolean,
    val mediaItemIds: List<String>,
)

/**
 * Partial update for `PUT /api/album/{albumId}`.
 *
 * Uses [PatchField] for [description] and [thumbnailId] so untouched fields stay omitted
 * (`encodeDefaults = false`) while explicit `SetNull` clears them.
 */
@Serializable
data class UpdateAlbumRequestDto(
    val name: String? = null,
    val description: PatchField<String> = PatchField.Ignore,
    val thumbnailId: PatchField<String> = PatchField.Ignore,
    val isPublic: Boolean? = null,
)

@Serializable
data class AddMediaToAlbumRequestDto(
    val mediaItemIds: List<String>,
)

@Serializable
data class ReorderMediaRequestDto(
    val mediaItemIds: List<String>,
    val sortMode: AlbumSort,
)

@Serializable
data class SmallUserDto(
    val id: Int = 0,
    val name: String = "",
    val avatarId: String? = null,
)

@Serializable
data class AddCollaboratorRequestDto(
    val userId: Int,
    val role: AlbumRole,
)

@Serializable
data class AlbumCollaboratorDto(
    val id: Long = 0L,
    val albumId: String = "",
    val userId: Int = 0,
    val role: AlbumRole = AlbumRole.Viewer,
    val addedAt: String = "",
)
