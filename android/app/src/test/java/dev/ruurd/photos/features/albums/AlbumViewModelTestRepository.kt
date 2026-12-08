package dev.ruurd.photos.features.albums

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
import dev.ruurd.photos.domain.model.AlbumCollaboratorInfo
import dev.ruurd.photos.domain.model.AlbumHydratedMedia
import dev.ruurd.photos.domain.model.AlbumRefreshResult
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.CreateAlbumOutcome
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.testing.FakeAlbumRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

internal class AlbumViewModelTestRepository : AlbumRepository by FakeAlbumRepository() {
    val albums = MutableStateFlow<List<AlbumSummary>>(emptyList())
    val album = MutableStateFlow<AlbumSummary?>(null)
    val media = MutableStateFlow(AlbumHydratedMedia())
    val observedSorts = mutableListOf<Pair<AlbumSortField, SortDirection>>()
    val syncCalls = mutableListOf<Pair<AlbumSortField, SortDirection>>()
    var createCalls = 0
    var createResult: Result<CreateAlbumOutcome> = Result.success(CreateAlbumOutcome("created"))
    var refreshCalls = 0
    var refreshResult: Result<AlbumRefreshResult> = Result.success(
        AlbumRefreshResult(AlbumEntity(id = "album", ownerId = 1, name = "Album")),
    )
    var candidateUsers: List<SmallUserDto> = emptyList()
    var removeResult: Result<Unit> = Result.success(Unit)
    var lastRemovedIds: List<String>? = null
    var reorderResult: Result<Unit> = Result.success(Unit)
    var lastReorderedCloudIds: List<String>? = null
    val collaboratorMutations = mutableListOf<Triple<Int, AlbumRole, String>>()
    val removedCollaborators = mutableListOf<Pair<Long, Boolean>>()

    override fun observeAlbums(
        sortField: AlbumSortField,
        sortDirection: SortDirection,
    ): Flow<List<AlbumSummary>> {
        observedSorts += sortField to sortDirection
        return albums
    }

    override fun observeAlbum(albumId: String): Flow<AlbumSummary?> = album

    override fun observeAlbumMedia(albumId: String): Flow<AlbumHydratedMedia> = media

    override suspend fun syncAlbums(
        sortField: AlbumSortField,
        sortDirection: SortDirection,
    ): Result<List<AlbumSummary>> {
        syncCalls += sortField to sortDirection
        return Result.success(albums.value)
    }

    override suspend fun createAlbum(
        name: String,
        description: String?,
        isPublic: Boolean,
        mediaIds: List<String>,
    ): Result<CreateAlbumOutcome> {
        createCalls++
        return createResult
    }

    override suspend fun refreshAlbum(albumId: String): Result<AlbumRefreshResult> {
        refreshCalls++
        return refreshResult
    }

    override suspend fun removeMediaFromAlbum(
        albumId: String,
        mediaIds: List<String>,
    ): Result<Unit> {
        lastRemovedIds = mediaIds
        return removeResult
    }

    override suspend fun reorderMedia(albumId: String, orderedCloudIds: List<String>): Result<Unit> {
        lastReorderedCloudIds = orderedCloudIds
        return reorderResult
    }

    override suspend fun listUsers(): Result<List<SmallUserDto>> = Result.success(candidateUsers)

    override suspend fun addCollaborator(
        albumId: String,
        userId: Int,
        role: AlbumRole,
    ): Result<AlbumCollaboratorDto> {
        collaboratorMutations += Triple(userId, role, albumId)
        return Result.success(AlbumCollaboratorDto(albumId = albumId, userId = userId, role = role))
    }

    override suspend fun removeCollaborator(
        albumId: String,
        collaboratorId: Long,
        isSelf: Boolean,
    ): Result<Unit> {
        removedCollaborators += collaboratorId to isSelf
        return Result.success(Unit)
    }
}
