package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.core.database.entity.AlbumEntity
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.network.dto.AlbumCollaboratorDto
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.SmallUserDto
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.AddMediaToAlbumOutcome
import dev.ruurd.photos.domain.model.AlbumHydratedMedia
import dev.ruurd.photos.domain.model.AlbumRefreshResult
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.CreateAlbumOutcome
import kotlinx.coroutines.flow.Flow

interface AlbumRepository {
    fun observeAlbums(
        sortField: AlbumSortField = AlbumSortField.UpdatedAt,
        sortDirection: SortDirection = SortDirection.Desc,
    ): Flow<List<AlbumSummary>>

    fun observeAlbum(albumId: String): Flow<AlbumSummary?>

    fun observeAlbumMedia(albumId: String): Flow<AlbumHydratedMedia>

    suspend fun getAlbum(albumId: String): AlbumEntity?

    suspend fun syncAlbums(
        sortField: AlbumSortField = AlbumSortField.UpdatedAt,
        sortDirection: SortDirection = SortDirection.Desc,
    ): Result<List<AlbumSummary>>

    suspend fun refreshAlbum(albumId: String): Result<AlbumRefreshResult>

    suspend fun createAlbum(
        name: String,
        description: String? = null,
        isPublic: Boolean = false,
        mediaIds: List<String> = emptyList(),
    ): Result<CreateAlbumOutcome>

    suspend fun updateAlbum(
        albumId: String,
        name: String? = null,
        description: PatchField<String> = PatchField.Ignore,
        thumbnailId: PatchField<String> = PatchField.Ignore,
        isPublic: Boolean? = null,
    ): Result<AlbumEntity>

    suspend fun deleteAlbum(albumId: String): Result<Unit>

    suspend fun addMediaToAlbum(
        albumId: String,
        mediaIds: List<String>,
    ): Result<AddMediaToAlbumOutcome>

    suspend fun removeMediaFromAlbum(
        albumId: String,
        mediaIds: List<String>,
    ): Result<Unit>

    /** Album ids that already contain any of [mediaIds] (server or pending additions). */
    suspend fun albumIdsContaining(mediaIds: List<String>): Set<String>

    suspend fun changeSortMode(albumId: String, sortMode: AlbumSort): Result<Unit>

    suspend fun reorderMedia(albumId: String, orderedCloudIds: List<String>): Result<Unit>

    suspend fun getSortedMedia(albumId: String, sortMode: AlbumSort): Result<List<SimpleTimelineItem>>

    suspend fun listUsers(): Result<List<SmallUserDto>>

    suspend fun addCollaborator(
        albumId: String,
        userId: Int,
        role: AlbumRole,
    ): Result<AlbumCollaboratorDto>

    suspend fun removeCollaborator(
        albumId: String,
        collaboratorId: Long,
        isSelf: Boolean = false,
    ): Result<Unit>

    suspend fun onCloudMediaRotated(oldCloudId: String, newCloudId: String, newRatio: Float) = Unit

    suspend fun onCloudMediaDeleted(cloudIds: List<String>) = Unit

    suspend fun refreshCachedAlbums() = Unit

    suspend fun clearAll()
}
