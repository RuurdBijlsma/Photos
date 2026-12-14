package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.dao.AlbumDao
import dev.ruurd.photos.core.database.dao.AlbumSummaryRow
import dev.ruurd.photos.core.database.dao.HydratedAlbumMediaRow
import dev.ruurd.photos.core.database.entity.AlbumEntity
import dev.ruurd.photos.core.database.entity.AlbumMediaItemEntity
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.database.entity.PendingAlbumAdditionEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.AddCollaboratorRequestDto
import dev.ruurd.photos.core.network.dto.AddMediaToAlbumRequestDto
import dev.ruurd.photos.core.network.dto.AlbumCollaboratorDto
import dev.ruurd.photos.core.network.dto.AlbumDto
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.CreateAlbumRequestDto
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.ReorderMediaRequestDto
import dev.ruurd.photos.core.network.dto.SmallUserDto
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.core.network.dto.UpdateAlbumRequestDto
import dev.ruurd.photos.core.network.dto.UserAlbumDto
import dev.ruurd.photos.core.network.proto.AlbumInfo
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.AddMediaToAlbumOutcome
import dev.ruurd.photos.domain.model.AlbumAccessLostException
import dev.ruurd.photos.domain.model.AlbumCollaboratorInfo
import dev.ruurd.photos.domain.model.AlbumHydratedMedia
import dev.ruurd.photos.domain.model.AlbumRefreshResult
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.CreateAlbumOutcome
import dev.ruurd.photos.domain.model.parseServerTimestampMs
import dev.ruurd.photos.domain.model.wallClockLocalDateTime
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.PendingAlbumStore
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import retrofit2.Response

class AlbumRepositoryImpl(
    private val albumDao: AlbumDao,
    private val pendingAlbumStore: PendingAlbumStore,
    private val mediaRepository: MediaRepository,
    private val apiService: PhotosApiService,
    private val enqueueBackupUseCase: EnqueueBackupUseCase,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val dispatchers: AppDispatchers,
    private val currentUserIdProvider: () -> Int? = { null },
    private val flushMutex: Mutex = Mutex(),
    private val nowMs: () -> Long = System::currentTimeMillis,
) : AlbumRepository {

    override fun observeAlbums(
        sortField: AlbumSortField,
        sortDirection: SortDirection,
    ): Flow<List<AlbumSummary>> = albumDao.observeAlbumSummaries()
        .map { rows ->
            sortAlbumSummaries(
                albums = rows.map { it.toDomain() },
                sortField = sortField,
                sortDirection = sortDirection,
            )
        }
        .flowOn(dispatchers.io)

    override fun observeAlbum(albumId: String): Flow<AlbumSummary?> = albumDao.observeAlbumSummary(albumId)
        .map { it?.toDomain() }
        .flowOn(dispatchers.io)

    override fun observeAlbumMedia(albumId: String): Flow<AlbumHydratedMedia> = combine(
        albumDao.observeAlbum(albumId)
            .map { it?.sortMode ?: AlbumSort.DateAsc }
            .distinctUntilChanged(),
        albumDao.observeHydratedAlbumMedia(albumId),
    ) { sortMode, rows ->
        hydrateAlbumMediaRows(rows = rows, sortMode = sortMode)
    }.flowOn(dispatchers.io)

    override suspend fun getAlbum(albumId: String): AlbumEntity? = withContext(dispatchers.io) {
        albumDao.getAlbum(albumId)
    }

    override suspend fun syncAlbums(
        sortField: AlbumSortField,
        sortDirection: SortDirection,
    ): Result<List<AlbumSummary>> = withContext(dispatchers.io) {
        try {
            val response = apiService.getUserAlbums(sortField = sortField, sortDirection = sortDirection)
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(apiFailure(response))
            }

            val entities = body.map { it.toEntity(nowMs()) }
            val returnedIds = entities.mapTo(HashSet(entities.size)) { it.id }

            mediaRepository.withTransaction {
                val existingIds = albumDao.getAllAlbumIds()
                val staleIds = existingIds.filter { it !in returnedIds }
                if (staleIds.isNotEmpty()) {
                    staleIds.chunked(BATCH_SIZE).forEach { chunk ->
                        albumDao.deleteAlbumsByIds(chunk)
                    }
                }
                if (entities.isNotEmpty()) {
                    entities.chunked(BATCH_SIZE).forEach { chunk ->
                        albumDao.upsertAlbums(chunk)
                    }
                }
            }

            Result.success(
                sortAlbumSummaries(
                    albums = entities.map { it.toSummaryFallback() },
                    sortField = sortField,
                    sortDirection = sortDirection,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun refreshAlbum(albumId: String): Result<AlbumRefreshResult> = withContext(dispatchers.io) {
        try {
            val response = apiService.getAlbumMedia(albumId)
            if (response.code() == 403 || response.code() == 404) {
                mediaRepository.withTransaction {
                    albumDao.deleteAlbumById(albumId)
                }
                return@withContext Result.failure(AlbumAccessLostException(response.code()))
            }

            val body = response.body()
            if (!response.isSuccessful || body == null || !body.hasAlbum()) {
                return@withContext Result.failure(apiFailure(response))
            }

            val albumInfo = body.album
            val currentUserId = currentUserIdProvider()
            val collaborators = albumInfo.collaboratorsList.map { summary ->
                AlbumCollaboratorInfo(
                    id = summary.id,
                    userId = summary.userId,
                    name = summary.name,
                    role = AlbumRole.fromWire(summary.role) ?: AlbumRole.Viewer,
                    avatarId = if (summary.hasAvatarId()) summary.avatarId else null,
                )
            }

            val existing = albumDao.getAlbum(albumId)
            val entity = albumInfo.toEntity(
                itemCount = body.itemsCount,
                existing = existing,
                currentUserId = currentUserId,
                fallbackNowMs = nowMs(),
            )
            val mediaEntities = body.itemsList.mapIndexed { index, item ->
                item.toAlbumMediaEntity(albumId = albumId, position = index)
            }

            mediaRepository.withTransaction {
                albumDao.upsertAlbum(entity)
                albumDao.deleteAlbumMediaByAlbumId(albumId)
                if (mediaEntities.isNotEmpty()) {
                    mediaEntities.chunked(BATCH_SIZE).forEach { chunk ->
                        albumDao.upsertAlbumMedia(chunk)
                    }
                }
            }

            Result.success(AlbumRefreshResult(album = entity, collaborators = collaborators))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun createAlbum(
        name: String,
        description: String?,
        isPublic: Boolean,
        mediaIds: List<String>,
    ): Result<CreateAlbumOutcome> = withContext(dispatchers.io) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Album name cannot be blank"))
        }

        try {
            val resolved = resolveMediaTargets(mediaIds)
            val response = apiService.createAlbum(
                CreateAlbumRequestDto(
                    name = trimmedName,
                    description = description?.trim()?.ifEmpty { null },
                    isPublic = isPublic,
                    mediaItemIds = resolved.cloudIds,
                ),
            )
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(apiFailure(response))
            }

            val entity = body.toEntity(userRole = AlbumRole.Owner, fallbackNowMs = nowMs())
            val pendingResult = persistPendingAdditions(
                albumId = entity.id,
                candidateLocalIds = resolved.localOnlyIds,
                beforeInsertInTransaction = { albumDao.upsertAlbum(entity) },
            )

            val totalAddedCloud = resolved.cloudIds.size + pendingResult.addedCloudCount
            if (resolved.cloudIds.isNotEmpty()) {
                mediaRefreshCoordinator.invalidateCloudItems(resolved.cloudIds)
            }
            if (totalAddedCloud > 0) {
                bestEffort { refreshAlbum(entity.id) }
            }

            Result.success(
                CreateAlbumOutcome(
                    albumId = entity.id,
                    addedCloudCount = totalAddedCloud,
                    queuedLocalCount = pendingResult.queuedLocalCount,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun updateAlbum(
        albumId: String,
        name: String?,
        description: PatchField<String>,
        thumbnailId: PatchField<String>,
        isPublic: Boolean?,
    ): Result<AlbumEntity> = withContext(dispatchers.io) {
        val normalizedName = name?.trim()
        if (normalizedName != null && normalizedName.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Album name cannot be blank"))
        }

        try {
            val response = apiService.updateAlbum(
                albumId = albumId,
                request = UpdateAlbumRequestDto(
                    name = normalizedName,
                    description = description,
                    thumbnailId = thumbnailId,
                    isPublic = isPublic,
                ),
            )
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(apiFailure(response))
            }

            val existing = albumDao.getAlbum(albumId)
            val updated = body.toEntity(
                userRole = existing?.userRole ?: AlbumRole.Owner,
                fallbackNowMs = nowMs(),
            )
            albumDao.upsertAlbum(updated)
            Result.success(updated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun deleteAlbum(albumId: String): Result<Unit> = withContext(dispatchers.io) {
        try {
            val response = apiService.deleteAlbum(albumId)
            if (!response.isSuccessful && response.code() != 404) {
                return@withContext Result.failure(apiFailure(response))
            }
            mediaRepository.withTransaction {
                albumDao.deleteAlbumById(albumId)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun addMediaToAlbum(
        albumId: String,
        mediaIds: List<String>,
    ): Result<AddMediaToAlbumOutcome> = withContext(dispatchers.io) {
        if (mediaIds.isEmpty()) return@withContext Result.success(AddMediaToAlbumOutcome())
        try {
            val resolved = resolveMediaTargets(mediaIds)
            val existingCloudIds = albumDao.getAlbumMediaCloudIds(albumId).toHashSet()
            val existingPendingIds = pendingAlbumStore.getByAlbumId(albumId)
                .mapTo(HashSet()) { it.mediaId }

            val cloudIdsToAdd = resolved.cloudIds.filter { it !in existingCloudIds }
            val localOnlyIdsToAdd = resolved.localOnlyIds.filter { it !in existingPendingIds }

            if (cloudIdsToAdd.isNotEmpty()) {
                for (chunk in cloudIdsToAdd.chunked(BATCH_SIZE)) {
                    val response = apiService.addMediaToAlbum(
                        albumId = albumId,
                        request = AddMediaToAlbumRequestDto(mediaItemIds = chunk),
                    )
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(apiFailure(response))
                    }
                }
                mediaRefreshCoordinator.invalidateCloudItems(cloudIdsToAdd)
            }

            val pendingResult = persistPendingAdditions(
                albumId = albumId,
                candidateLocalIds = localOnlyIdsToAdd,
            )

            val totalAddedCloud = cloudIdsToAdd.size + pendingResult.addedCloudCount
            if (totalAddedCloud > 0) {
                bestEffort { refreshAlbum(albumId) }
            }

            Result.success(
                AddMediaToAlbumOutcome(
                    addedCloudCount = totalAddedCloud,
                    queuedLocalCount = pendingResult.queuedLocalCount,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun removeMediaFromAlbum(
        albumId: String,
        mediaIds: List<String>,
    ): Result<Unit> = withContext(dispatchers.io) {
        val distinctIds = mediaIds.distinct()
        if (distinctIds.isEmpty()) return@withContext Result.success(Unit)

        try {
            flushMutex.withLock {
                val pendingSet = pendingAlbumStore.getByAlbumId(albumId)
                    .mapTo(HashSet()) { it.mediaId }
                pendingAlbumStore.deleteByAlbumAndMediaIds(albumId, distinctIds)

                val serverCloudIds = albumDao.getAlbumMediaCloudIds(albumId).toHashSet()
                val rowsById = mediaRepository.getByIds(distinctIds).associateBy { it.id }

                val cloudIdsToRemove = LinkedHashSet<String>()
                for (mediaId in distinctIds) {
                    val row = rowsById[mediaId]
                    val cloudId = row?.cloudId
                        ?: mediaId.takeIf { it.startsWith(CLOUD_ID_PREFIX) }
                            ?.removePrefix(CLOUD_ID_PREFIX)
                            ?.takeIf { it.isNotEmpty() }
                    if (cloudId != null && (cloudId in serverCloudIds || mediaId !in pendingSet)) {
                        cloudIdsToRemove += cloudId
                    }
                }

                if (cloudIdsToRemove.isNotEmpty()) {
                    val cloudList = cloudIdsToRemove.toList()
                    for (chunk in cloudList.chunked(REMOVE_PATH_BATCH_SIZE)) {
                        val response = apiService.removeMediaFromAlbum(
                            albumId = albumId,
                            mediaItemIds = chunk.joinToString(","),
                        )
                        if (!response.isSuccessful) {
                            return@withLock Result.failure(apiFailure(response))
                        }
                    }

                    mediaRepository.withTransaction {
                        onCloudMediaDeletedInAlbum(albumId, cloudList)
                    }
                    mediaRefreshCoordinator.invalidateCloudItems(cloudList)
                    bestEffort { refreshAlbum(albumId) }
                }

                Result.success(Unit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun albumIdsContaining(mediaIds: List<String>): Set<String> = withContext(dispatchers.io) {
        val distinctIds = mediaIds.distinct()
        if (distinctIds.isEmpty()) return@withContext emptySet()

        val rowsById = mediaRepository.getByIds(distinctIds).associateBy { it.id }
        val itemCloudIds = HashMap<String, String?>(distinctIds.size)
        val cloudIds = LinkedHashSet<String>()
        for (mediaId in distinctIds) {
            val row = rowsById[mediaId]
            val cloudId = row?.cloudId
                ?: mediaId.takeIf { it.startsWith(CLOUD_ID_PREFIX) }
                    ?.removePrefix(CLOUD_ID_PREFIX)
                    ?.takeIf { it.isNotEmpty() }
            itemCloudIds[mediaId] = cloudId
            if (cloudId != null) cloudIds += cloudId
        }

        val serverCloudByAlbum = HashMap<String, HashSet<String>>()
        if (cloudIds.isNotEmpty()) {
            for (chunk in cloudIds.toList().chunked(BATCH_SIZE)) {
                for (membership in albumDao.getAlbumMembershipsForCloudIds(chunk)) {
                    serverCloudByAlbum.getOrPut(membership.albumId) { HashSet() }
                        .add(membership.cloudId)
                }
            }
        }

        val pendingMediaByAlbum = HashMap<String, HashSet<String>>()
        for (chunk in distinctIds.chunked(BATCH_SIZE)) {
            for (membership in albumDao.getPendingMembershipsForMediaIds(chunk)) {
                pendingMediaByAlbum.getOrPut(membership.albumId) { HashSet() }
                    .add(membership.mediaId)
            }
        }

        val candidateAlbumIds = LinkedHashSet<String>(serverCloudByAlbum.size + pendingMediaByAlbum.size)
        candidateAlbumIds += serverCloudByAlbum.keys
        candidateAlbumIds += pendingMediaByAlbum.keys

        candidateAlbumIds.filterTo(LinkedHashSet()) { albumId ->
            val albumCloudIds = serverCloudByAlbum[albumId]
            val albumPendingIds = pendingMediaByAlbum[albumId]
            distinctIds.all { mediaId ->
                val cloudId = itemCloudIds[mediaId]
                (cloudId != null && albumCloudIds?.contains(cloudId) == true) ||
                    (albumPendingIds?.contains(mediaId) == true)
            }
        }
    }

    override suspend fun changeSortMode(albumId: String, sortMode: AlbumSort): Result<Unit> = withContext(dispatchers.io) {
        try {
            val mediaItemIds = if (sortMode == AlbumSort.None) {
                albumDao.getAlbumMediaCloudIds(albumId)
            } else {
                emptyList()
            }
            val response = apiService.reorderAlbumMedia(
                albumId = albumId,
                request = ReorderMediaRequestDto(
                    mediaItemIds = mediaItemIds,
                    sortMode = sortMode,
                ),
            )
            if (!response.isSuccessful) {
                return@withContext Result.failure(apiFailure(response))
            }
            refreshAlbum(albumId).map { }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun reorderMedia(
        albumId: String,
        orderedCloudIds: List<String>,
    ): Result<Unit> = withContext(dispatchers.io) {
        try {
            val response = apiService.reorderAlbumMedia(
                albumId = albumId,
                request = ReorderMediaRequestDto(
                    mediaItemIds = orderedCloudIds,
                    sortMode = AlbumSort.None,
                ),
            )
            if (!response.isSuccessful) {
                return@withContext Result.failure(apiFailure(response))
            }
            refreshAlbum(albumId).map { }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getSortedMedia(
        albumId: String,
        sortMode: AlbumSort,
    ): Result<List<SimpleTimelineItem>> = withContext(dispatchers.io) {
        try {
            val response = apiService.getSortedAlbumMedia(albumId = albumId, sortMode = sortMode)
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(apiFailure(response))
            }
            Result.success(body.itemsList)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun listUsers(): Result<List<SmallUserDto>> = withContext(dispatchers.io) {
        try {
            val response = apiService.listUsers()
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(apiFailure(response))
            }
            Result.success(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun addCollaborator(
        albumId: String,
        userId: Int,
        role: AlbumRole,
    ): Result<AlbumCollaboratorDto> = withContext(dispatchers.io) {
        try {
            val response = apiService.addCollaborator(
                albumId = albumId,
                request = AddCollaboratorRequestDto(userId = userId, role = role),
            )
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(apiFailure(response))
            }
            Result.success(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun removeCollaborator(
        albumId: String,
        collaboratorId: Long,
        isSelf: Boolean,
    ): Result<Unit> = withContext(dispatchers.io) {
        try {
            val response = apiService.removeCollaborator(
                albumId = albumId,
                collaboratorId = collaboratorId,
            )
            if (!response.isSuccessful) {
                return@withContext Result.failure(apiFailure(response))
            }
            if (isSelf) {
                mediaRepository.withTransaction {
                    albumDao.deleteAlbumById(albumId)
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun onCloudMediaRotated(
        oldCloudId: String,
        newCloudId: String,
        newRatio: Float,
    ) {
        albumDao.deleteConflictingNewCloudId(oldCloudId = oldCloudId, newCloudId = newCloudId)
        albumDao.updateRotatedMedia(oldCloudId = oldCloudId, newCloudId = newCloudId, newRatio = newRatio)
        albumDao.updateRotatedThumbnail(oldCloudId = oldCloudId, newCloudId = newCloudId)
    }

    override suspend fun onCloudMediaDeleted(cloudIds: List<String>) {
        if (cloudIds.isEmpty()) return
        cloudIds.chunked(BATCH_SIZE).forEach { chunk ->
            val counts = albumDao.countMediaInAlbums(chunk)
            if (counts.isNotEmpty()) {
                albumDao.deleteMediaFromAllAlbums(chunk)
                for (count in counts) {
                    albumDao.decrementMediaCount(count.albumId, count.removedCount)
                }
            }
            albumDao.clearThumbnailIfIn(chunk)
        }
    }

    override suspend fun refreshCachedAlbums() {
        val cachedIds = withContext(dispatchers.io) {
            albumDao.getCachedAlbumIds()
        }
        bestEffort { syncAlbums() }
        for (albumId in cachedIds) {
            bestEffort { refreshAlbum(albumId) }
        }
    }

    override suspend fun clearAll() {
        withContext(dispatchers.io) {
            pendingAlbumStore.clearAll()
            albumDao.clearAllAlbumMedia()
            albumDao.clearAllAlbums()
        }
    }

    /**
     * Re-checks [candidateLocalIds] inside a Room transaction so a local row deleted or merged by
     * `PassTwoReconciler` during the preceding network call never creates an orphaned
     * `pending_album_addition` row, and any row that gained a `cloudId` mid-flight flushes right
     * away under [flushMutex].
     */
    private suspend fun persistPendingAdditions(
        albumId: String,
        candidateLocalIds: List<String>,
        beforeInsertInTransaction: (suspend () -> Unit)? = null,
    ): PersistedPendingResult {
        if (candidateLocalIds.isEmpty()) {
            if (beforeInsertInTransaction != null) {
                mediaRepository.withTransaction { beforeInsertInTransaction() }
            }
            return PersistedPendingResult()
        }

        val baseTime = nowMs()
        val stillLocalIds = LinkedHashSet<String>()
        val newlyLinked = LinkedHashMap<String, String>()

        mediaRepository.withTransaction {
            beforeInsertInTransaction?.invoke()
            val toInsert = mutableListOf<PendingAlbumAdditionEntity>()
            var index = 0
            for (localId in candidateLocalIds) {
                val row = mediaRepository.getById(localId)
                    ?: mediaRefreshCoordinator.resolveRedirect(localId)
                        ?.let { mediaRepository.getById(it) }
                    ?: continue

                val cloudId = row.cloudId
                when {
                    cloudId != null -> {
                        newlyLinked[row.id] = cloudId
                        toInsert += PendingAlbumAdditionEntity(
                            mediaId = row.id,
                            albumId = albumId,
                            createdAtMs = baseTime + index++,
                        )
                    }

                    row.syncStatus == SyncStatus.LOCAL_ONLY -> {
                        stillLocalIds += row.id
                        toInsert += PendingAlbumAdditionEntity(
                            mediaId = row.id,
                            albumId = albumId,
                            createdAtMs = baseTime + index++,
                        )
                    }
                }
            }
            if (toInsert.isNotEmpty()) {
                pendingAlbumStore.insertAllIgnore(toInsert)
            }
        }

        if (stillLocalIds.isNotEmpty()) {
            enqueueBackupUseCase.enqueueManual(stillLocalIds.toList())
        }

        var flushedCloudCount = 0
        if (newlyLinked.isNotEmpty()) {
            flushMutex.withLock {
                val stillPendingIds = pendingAlbumStore.getByAlbumId(albumId)
                    .mapTo(HashSet()) { it.mediaId }
                val cloudIdsToFlush = newlyLinked
                    .filterKeys { it in stillPendingIds }
                    .values
                    .distinct()
                for (chunk in cloudIdsToFlush.chunked(BATCH_SIZE)) {
                    val response = try {
                        apiService.addMediaToAlbum(
                            albumId = albumId,
                            request = AddMediaToAlbumRequestDto(mediaItemIds = chunk),
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        break
                    }
                    if (!response.isSuccessful) break
                    pendingAlbumStore.deleteFlushedByCloudIds(albumId, chunk)
                    mediaRefreshCoordinator.invalidateCloudItems(chunk)
                    flushedCloudCount += chunk.size
                }
            }
        }

        return PersistedPendingResult(
            addedCloudCount = flushedCloudCount,
            queuedLocalCount = stillLocalIds.size,
        )
    }

    private suspend inline fun bestEffort(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best-effort secondary refresh; callers inspect primary mutation Result.
        }
    }

    private suspend fun onCloudMediaDeletedInAlbum(albumId: String, cloudIds: List<String>) {
        cloudIds.chunked(BATCH_SIZE).forEach { chunk ->
            val removedCount = albumDao.deleteAlbumMediaByCloudIds(albumId = albumId, cloudIds = chunk)
            if (removedCount > 0) {
                albumDao.decrementMediaCount(albumId = albumId, removedCount = removedCount)
            }
        }
        val album = albumDao.getAlbum(albumId)
        if (album != null && album.thumbnailId != null && album.thumbnailId in cloudIds) {
            albumDao.upsertAlbum(album.copy(thumbnailId = null))
        }
    }

    private suspend fun resolveMediaTargets(mediaIds: List<String>): ResolvedMediaTargets {
        val distinctIds = mediaIds.distinct()
        val rowsById = mediaRepository.getByIds(distinctIds).associateBy { it.id }
        val cloudIds = LinkedHashSet<String>()
        val localOnlyIds = LinkedHashSet<String>()

        for (mediaId in distinctIds) {
            val row = rowsById[mediaId]
            when {
                row != null && row.cloudId != null -> cloudIds += row.cloudId

                row != null && row.syncStatus == SyncStatus.LOCAL_ONLY -> localOnlyIds += row.id

                row == null && mediaId.startsWith(CLOUD_ID_PREFIX) -> {
                    val extracted = mediaId.removePrefix(CLOUD_ID_PREFIX)
                    if (extracted.isNotEmpty()) cloudIds += extracted
                }
            }
        }

        return ResolvedMediaTargets(
            cloudIds = cloudIds.toList(),
            localOnlyIds = localOnlyIds.toList(),
        )
    }

    private fun apiFailure(response: Response<*>): MutationException = MutationException(
        message = "HTTP ${response.code()}",
        httpCode = response.code(),
    )

    private data class ResolvedMediaTargets(
        val cloudIds: List<String>,
        val localOnlyIds: List<String>,
    )

    private data class PersistedPendingResult(
        val addedCloudCount: Int = 0,
        val queuedLocalCount: Int = 0,
    )

    private companion object {
        const val BATCH_SIZE = 500
        const val REMOVE_PATH_BATCH_SIZE = 50
        const val CLOUD_ID_PREFIX = "cloud_"
    }
}

internal fun hydrateAlbumMediaRows(
    rows: List<HydratedAlbumMediaRow>,
    sortMode: AlbumSort,
): AlbumHydratedMedia {
    if (rows.isEmpty()) {
        return AlbumHydratedMedia(sortMode = sortMode)
    }

    data class Entry(
        val projection: TimelineMediaProjection,
        val isOwned: Boolean,
        val isPending: Boolean,
        val serverPosition: Int,
        val pendingCreatedAtMs: Long,
    )

    val seenKeys = HashSet<String>(rows.size)
    val entries = ArrayList<Entry>(rows.size)

    for (row in rows) {
        val dedupeKey = row.cloudId ?: row.id
        if (!seenKeys.add(dedupeKey)) continue

        val yearMonth = row.yearMonth ?: computeYearMonth(row.sortTimestamp, row.timezoneOffsetMinutes)
        val projection = TimelineMediaProjection(
            id = row.id,
            cloudId = row.cloudId,
            localContentUri = row.localContentUri,
            yearMonth = yearMonth,
            ratio = row.ratio,
            isVideo = row.isVideo,
            durationMs = row.durationMs,
            hasThumbnails = row.hasThumbnails,
            syncStatus = row.syncStatus,
            sortTimestamp = row.sortTimestamp,
            timezoneOffsetMinutes = row.timezoneOffsetMinutes,
        )
        entries += Entry(
            projection = projection,
            isOwned = row.isOwned,
            isPending = row.isPending,
            serverPosition = row.serverPosition,
            pendingCreatedAtMs = row.pendingCreatedAtMs,
        )
    }

    val sorted = when (sortMode) {
        AlbumSort.DateAsc -> entries.sortedWith(
            compareBy<Entry> { it.projection.yearMonth }
                .thenBy { it.projection.sortTimestamp }
                .thenBy { it.projection.id },
        )

        AlbumSort.DateDesc -> entries.sortedWith(
            compareByDescending<Entry> { it.projection.yearMonth }
                .thenByDescending { it.projection.sortTimestamp }
                .thenByDescending { it.projection.id },
        )

        AlbumSort.AddedDesc -> entries.sortedWith(
            compareByDescending<Entry> { it.isPending }
                .thenBy { if (it.isPending) -it.pendingCreatedAtMs else it.serverPosition.toLong() }
                .thenBy { it.projection.id },
        )

        AlbumSort.AddedAsc, AlbumSort.None -> entries.sortedWith(
            compareBy<Entry> { it.isPending }
                .thenBy { if (it.isPending) it.pendingCreatedAtMs else it.serverPosition.toLong() }
                .thenBy { it.projection.id },
        )
    }

    val unownedIds = HashSet<String>()
    val pendingIds = HashSet<String>()
    for (entry in sorted) {
        if (!entry.isOwned) unownedIds += entry.projection.id
        if (entry.isPending) pendingIds += entry.projection.id
    }

    return AlbumHydratedMedia(
        items = sorted.map { it.projection }.toImmutableList(),
        unownedMediaIds = unownedIds,
        pendingMediaIds = pendingIds,
        sortMode = sortMode,
    )
}

internal fun sortAlbumSummaries(
    albums: List<AlbumSummary>,
    sortField: AlbumSortField,
    sortDirection: SortDirection,
): List<AlbumSummary> {
    if (albums.size <= 1) return albums
    val asc = sortDirection == SortDirection.Asc
    val comparator = when (sortField) {
        AlbumSortField.UpdatedAt -> if (asc) {
            compareBy<AlbumSummary> { it.updatedAt }.thenBy { it.id }
        } else {
            compareByDescending<AlbumSummary> { it.updatedAt }.thenBy { it.id }
        }

        AlbumSortField.LatestPhoto -> if (asc) {
            compareBy<AlbumSummary, Long?>(nullsLast()) { it.latestTimestampMs }.thenBy { it.id }
        } else {
            compareBy<AlbumSummary, Long?>(nullsLast(reverseOrder())) { it.latestTimestampMs }.thenBy { it.id }
        }

        AlbumSortField.Name -> if (asc) {
            compareBy<AlbumSummary> { it.name.lowercase() }.thenBy { it.id }
        } else {
            compareByDescending<AlbumSummary> { it.name.lowercase() }.thenBy { it.id }
        }
    }
    return albums.sortedWith(comparator)
}

private fun computeYearMonth(sortTimestamp: Long, timezoneOffsetMinutes: Int): Int {
    if (sortTimestamp == 0L) return 0
    val local = wallClockLocalDateTime(sortTimestamp, timezoneOffsetMinutes)
    return local.year * 100 + local.monthValue
}

private fun AlbumSummaryRow.toDomain(): AlbumSummary = AlbumSummary(
    id = album.id,
    ownerId = album.ownerId,
    name = album.name,
    description = album.description,
    thumbnailId = album.thumbnailId,
    isPublic = album.isPublic,
    sortMode = album.sortMode,
    mediaCount = album.mediaCount,
    earliestTimestampMs = album.earliestTimestampMs,
    latestTimestampMs = album.latestTimestampMs,
    createdAt = album.createdAt,
    updatedAt = album.updatedAt,
    userRole = album.userRole,
    coverLocalContentUri = coverLocalContentUri,
    coverHasThumbnails = coverHasThumbnails,
    coverIsVideo = coverIsVideo,
    pendingCount = pendingCount,
    pendingCoverLocalUri = pendingCoverLocalUri,
    pendingCoverCloudId = pendingCoverCloudId,
    pendingCoverIsVideo = pendingCoverIsVideo,
    pendingCoverHasThumbnails = pendingCoverHasThumbnails,
)

private fun AlbumEntity.toSummaryFallback(): AlbumSummary = AlbumSummary(
    id = id,
    ownerId = ownerId,
    name = name,
    description = description,
    thumbnailId = thumbnailId,
    isPublic = isPublic,
    sortMode = sortMode,
    mediaCount = mediaCount,
    earliestTimestampMs = earliestTimestampMs,
    latestTimestampMs = latestTimestampMs,
    createdAt = createdAt,
    updatedAt = updatedAt,
    userRole = userRole,
)

private fun UserAlbumDto.toEntity(fallbackNowMs: Long): AlbumEntity = AlbumEntity(
    id = id,
    ownerId = ownerId,
    name = name,
    description = description,
    thumbnailId = thumbnailId,
    isPublic = isPublic,
    sortMode = sortMode,
    mediaCount = mediaCount,
    earliestTimestampMs = parseServerTimestampMs(earliestMediaItemTimestamp),
    latestTimestampMs = parseServerTimestampMs(latestMediaItemTimestamp),
    createdAt = parseServerTimestampMs(createdAt) ?: fallbackNowMs,
    updatedAt = parseServerTimestampMs(updatedAt) ?: fallbackNowMs,
    userRole = userRole,
)

private fun AlbumDto.toEntity(userRole: AlbumRole?, fallbackNowMs: Long): AlbumEntity = AlbumEntity(
    id = id,
    ownerId = ownerId,
    name = name,
    description = description,
    thumbnailId = thumbnailId,
    isPublic = isPublic,
    sortMode = sortMode,
    mediaCount = mediaCount,
    earliestTimestampMs = parseServerTimestampMs(earliestMediaItemTimestamp),
    latestTimestampMs = parseServerTimestampMs(latestMediaItemTimestamp),
    createdAt = parseServerTimestampMs(createdAt) ?: fallbackNowMs,
    updatedAt = parseServerTimestampMs(updatedAt) ?: fallbackNowMs,
    userRole = userRole,
)

private fun AlbumInfo.toEntity(
    itemCount: Int,
    existing: AlbumEntity?,
    currentUserId: Int?,
    fallbackNowMs: Long,
): AlbumEntity {
    val derivedRole = when {
        currentUserId != null && ownerId == currentUserId -> AlbumRole.Owner

        currentUserId != null ->
            collaboratorsList
                .firstOrNull { it.userId == currentUserId }
                ?.let { AlbumRole.fromWire(it.role) }
                ?: existing?.userRole

        else -> existing?.userRole
    }
    val parsedCreatedAt = parseServerTimestampMs(createdAt) ?: existing?.createdAt ?: fallbackNowMs
    return AlbumEntity(
        id = id,
        ownerId = ownerId,
        name = name,
        description = if (hasDescription()) description else null,
        thumbnailId = if (hasThumbnailId()) thumbnailId else null,
        isPublic = isPublic,
        sortMode = AlbumSort.fromWire(sortMode),
        mediaCount = itemCount,
        earliestTimestampMs = if (hasFirstDate()) parseServerTimestampMs(firstDate) else null,
        latestTimestampMs = if (hasLastDate()) parseServerTimestampMs(lastDate) else null,
        createdAt = parsedCreatedAt,
        updatedAt = existing?.updatedAt ?: parsedCreatedAt,
        userRole = derivedRole,
    )
}

private fun SimpleTimelineItem.toAlbumMediaEntity(
    albumId: String,
    position: Int,
): AlbumMediaItemEntity = AlbumMediaItemEntity(
    albumId = albumId,
    cloudId = id,
    position = position,
    ratio = ratio,
    isVideo = isVideo,
    durationMs = if (hasDurationMs()) durationMs else null,
    hasThumbnails = hasThumbnails,
    sortTimestamp = if (hasSortTimestamp()) sortTimestamp else 0L,
    timezoneOffsetMinutes = if (hasTimezoneOffsetMinutes()) timezoneOffsetMinutes else 0,
)
