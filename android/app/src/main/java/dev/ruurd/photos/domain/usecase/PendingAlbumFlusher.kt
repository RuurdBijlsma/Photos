package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.AddMediaToAlbumRequestDto
import dev.ruurd.photos.domain.repository.PendingAlbumStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Attaches reconciled `pending_album_addition` items (whose `media_item` row now carries a
 * `cloudId`) to their target server albums via `POST /api/album/{albumId}/media`.
 *
 * Serialized with [flushMutex] so concurrent triggers (post-sync, post-Pass-2, reconnect) and
 * `"Remove from album"` operations never interleave or re-add just-removed items. All
 * non-cancellation network/HTTP errors are isolated so flusher failures never fail
 * `SyncTimelineUseCase` or `UploadQueueRunner`.
 */
class PendingAlbumFlusher(
    private val pendingAlbumStore: PendingAlbumStore,
    private val apiService: PhotosApiService,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val isSessionActive: () -> Boolean,
    private val isOnline: () -> Boolean,
    private val appScope: CoroutineScope,
    private val dispatchers: AppDispatchers,
    private val flushMutex: Mutex = Mutex(),
    private val onAlbumFlushed: suspend (albumId: String) -> Unit = {},
) {
    /** Suspends until any active [flush] (or lock-holding remove) finishes before sign-out clears Room. */
    suspend fun awaitIdle() {
        flushMutex.withLock { }
    }

    /** Fires a background flush on [appScope] without blocking the caller or throwing. */
    fun triggerFlush(): Job? {
        if (!isSessionActive() || !isOnline()) return null
        return appScope.launch(dispatchers.io) {
            flush()
        }
    }

    suspend fun flush() = withContext(dispatchers.io) {
        try {
            flushMutex.withLock {
                flushLocked()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Isolate transient/unexpected errors so callers (SyncTimelineUseCase, UploadQueueRunner)
            // never fail or report SyncState.ERROR due to a background album attachment failure.
        }
    }

    private suspend fun flushLocked() {
        if (!isSessionActive() || !isOnline()) return

        val flushable = pendingAlbumStore.getFlushable()
        if (flushable.isEmpty()) return

        val byAlbum = flushable.groupBy { it.albumId }
        for ((albumId, entries) in byAlbum) {
            if (!isSessionActive() || !isOnline()) break

            val cloudIds = entries.map { it.cloudId }.distinct()
            val mediaIds = entries.map { it.mediaId }.distinct()
            var flushedAny = false
            var droppedForAccessLoss = false

            for (chunk in cloudIds.chunked(BATCH_SIZE)) {
                if (!isSessionActive() || !isOnline()) break
                try {
                    val response = apiService.addMediaToAlbum(
                        albumId = albumId,
                        request = AddMediaToAlbumRequestDto(mediaItemIds = chunk),
                    )
                    when {
                        response.isSuccessful -> {
                            pendingAlbumStore.deleteFlushedByCloudIds(albumId, chunk)
                            mediaRefreshCoordinator.invalidateCloudItems(chunk)
                            flushedAny = true
                        }

                        response.code() == 403 || response.code() == 404 -> {
                            // Album deleted or edit permission revoked; drop non-retryable rows.
                            pendingAlbumStore.deleteFlushedByCloudIds(albumId, chunk)
                            pendingAlbumStore.deleteByAlbumAndMediaIds(albumId, mediaIds)
                            droppedForAccessLoss = true
                            break
                        }

                        else -> {
                            // Transient 5xx/429/401: keep remaining rows queued for the next pass.
                            break
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Network/IO error: retain remaining rows for retry.
                    break
                }
            }

            if ((flushedAny || droppedForAccessLoss) && isSessionActive()) {
                try {
                    onAlbumFlushed(albumId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort refresh; items remain visible from album_media_item or next open.
                }
            }
        }
    }

    private companion object {
        const val BATCH_SIZE = 500
    }
}
