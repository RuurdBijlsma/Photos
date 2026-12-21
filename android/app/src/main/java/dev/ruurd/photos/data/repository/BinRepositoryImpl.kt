package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.MemoryCacheKeyRegistry
import dev.ruurd.photos.core.image.ShareFileStore
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.CheckHashesRequestDto
import dev.ruurd.photos.core.network.dto.SystemStatsDto
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.domain.repository.BinRepository
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.PassTwoReconciler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BinRepositoryImpl(
    private val apiService: PhotosApiService,
    private val mediaMutationRepository: MediaMutationRepository,
    private val mediaRepository: MediaRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val fullResFileCache: FullResFileStore,
    private val shareCache: ShareFileStore,
    private val uploadQueueStore: UploadQueueStore,
    private val passTwoReconciler: PassTwoReconciler,
    private val albumRepository: AlbumRepository?,
    private val dispatchers: AppDispatchers,
    private val appScope: CoroutineScope? = null,
    private val memoryCacheKeyRegistry: MemoryCacheKeyRegistry? = null,
) : BinRepository {

    private val _allowFileDeletion = MutableStateFlow(false)
    override val allowFileDeletion: StateFlow<Boolean> = _allowFileDeletion.asStateFlow()

    private val _removedBinCloudIds = MutableSharedFlow<Set<String>>(
        extraBufferCapacity = EVENT_BUFFER_SIZE,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val removedBinCloudIds: SharedFlow<Set<String>> = _removedBinCloudIds.asSharedFlow()

    override suspend fun getTrashItems(): Result<List<SimpleTimelineItem>> = withContext(dispatchers.io) {
        try {
            val response = apiService.getTrash()
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                Result.failure(httpFailure(response.code()))
            } else {
                Result.success(body.itemsList)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun refreshSystemStats(): Result<SystemStatsDto> = withContext(dispatchers.io) {
        try {
            val response = apiService.getSystemStats()
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                Result.failure(httpFailure(response.code()))
            } else {
                _allowFileDeletion.value = body.allowFileDeletion
                Result.success(body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun hardDelete(cloudIds: List<String>): Result<Unit> = withContext(dispatchers.io) {
        val distinctIds = cloudIds.distinct()
        if (distinctIds.isEmpty()) return@withContext Result.success(Unit)

        val result = mediaMutationRepository.hardDelete(distinctIds) { chunk ->
            mediaDetailsRepository.evict(chunk)
            fullResFileCache.evict(chunk)
            shareCache.evict(chunk)
            chunk.forEach { cloudId -> memoryCacheKeyRegistry?.remove("cloud_$cloudId") }
            _removedBinCloudIds.tryEmit(chunk.toSet())
        }
        val failure = result.exceptionOrNull()
        if (failure is MutationException && failure.httpCode == 403) {
            _allowFileDeletion.value = false
        }
        result
    }

    override suspend fun restore(cloudIds: List<String>): Result<Unit> = withContext(dispatchers.io) {
        val distinctIds = cloudIds.distinct()
        if (distinctIds.isEmpty()) return@withContext Result.success(Unit)

        val restoredCloudIds = mutableListOf<String>()
        var failure: Throwable? = null
        try {
            for (chunk in distinctIds.chunked(RESTORE_BATCH_SIZE)) {
                val result = mediaMutationRepository.restore(chunk)
                if (result.isFailure) {
                    failure = result.exceptionOrNull()
                    break
                }
                restoredCloudIds += chunk
                _removedBinCloudIds.tryEmit(chunk.toSet())
            }
        } finally {
            // `removedBinCloudIds` can auto-dismiss Bin's viewer on the last item and cancel the
            // caller's scope before reconciliation runs, so finish it outside the caller's job.
            if (restoredCloudIds.isNotEmpty()) {
                val snapshot = restoredCloudIds.toList()
                val scope = appScope
                if (scope != null) {
                    scope.async(dispatchers.io) {
                        reconcileRestoredItems(snapshot, scope)
                    }.await()
                } else {
                    withContext(NonCancellable) {
                        reconcileRestoredItems(snapshot, scope = null)
                    }
                }
            }
        }
        failure?.let { Result.failure(it) } ?: Result.success(Unit)
    }

    override fun clearSessionState() {
        _allowFileDeletion.value = false
    }

    /**
     * Every step here runs after the server already committed `deleted = false`, so a transient
     * failure must never surface as a failed restore that leaves items showing in Bin.
     */
    private suspend fun reconcileRestoredItems(
        restoredCloudIds: List<String>,
        scope: CoroutineScope?,
    ) {
        bestEffort { mediaRefreshCoordinator.invalidateCloudItems(restoredCloudIds) }
        bestEffort { relinkLocalHashes(restoredCloudIds.toSet()) }
        bestEffort { uploadQueueStore.pruneOrphaned() }
        try {
            mediaRefreshCoordinator.syncNowAndAwait()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            bestEffort { mediaRefreshCoordinator.syncNow() }
        }
        if (scope != null) {
            // Cached album refreshes hit `1 + N` sequential endpoints; keep them off restore's critical path.
            scope.launch(dispatchers.io) {
                bestEffort { albumRepository?.refreshCachedAlbums() }
            }
        } else {
            bestEffort { albumRepository?.refreshCachedAlbums() }
        }
    }

    private suspend fun relinkLocalHashes(restoredCloudIds: Set<String>) {
        val rows = mediaRepository.getHashedLocalOnlyRows()
            .filterNot { row -> mediaRefreshCoordinator.hasPendingOrActiveMutation(row.id) }
        if (rows.isEmpty()) return

        val hashes = rows.map { it.blake3Hash }.distinct()
        val matchesByHash = HashMap<String, List<String>>()
        for (chunk in hashes.chunked(CHECK_HASHES_BATCH_SIZE)) {
            val response = apiService.checkHashes(CheckHashesRequestDto(hashes = chunk))
            val body = response.body()
            if (!response.isSuccessful || body == null) break
            for ((hash, cloudIds) in body.hashes) {
                val restoredMatches = cloudIds.filter { it in restoredCloudIds }
                if (restoredMatches.isNotEmpty()) matchesByHash[hash] = restoredMatches
            }
        }
        if (matchesByHash.isEmpty()) return

        val redirects = mutableListOf<Pair<String, String>>()
        try {
            mediaRepository.withTransaction {
                for (row in rows) {
                    val cloudIds = matchesByHash[row.blake3Hash] ?: continue
                    passTwoReconciler.reconcileInTransaction(
                        mediaId = row.id,
                        cloudIds = cloudIds,
                        hash = row.blake3Hash,
                    ) { oldId, newId ->
                        mediaRefreshCoordinator.onItemIdRedirected(oldId, newId)
                        redirects += oldId to newId
                    }
                }
            }
        } catch (e: CancellationException) {
            redirects.forEach { (oldId, newId) ->
                mediaRefreshCoordinator.unredirect(oldId, newId)
            }
            throw e
        } catch (_: Exception) {
            redirects.forEach { (oldId, newId) ->
                mediaRefreshCoordinator.unredirect(oldId, newId)
            }
        }
    }

    private suspend fun bestEffort(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun httpFailure(code: Int): MutationException = MutationException("HTTP $code", httpCode = code)

    private companion object {
        const val RESTORE_BATCH_SIZE = 500
        const val CHECK_HASHES_BATCH_SIZE = 500
        const val EVENT_BUFFER_SIZE = 32
    }
}
