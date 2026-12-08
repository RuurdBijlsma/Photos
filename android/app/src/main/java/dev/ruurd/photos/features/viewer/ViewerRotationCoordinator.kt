package dev.ruurd.photos.features.viewer

import androidx.core.net.toUri
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.image.MediaImageCacheEvictor
import dev.ruurd.photos.core.image.MediaImageRevisions
import dev.ruurd.photos.core.permissions.MediaWriteConsent
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.RotateMediaUseCase
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Handles debounced optimistic rotation, OS write-consent gating, server/local commits,
 * ID redirect tracking, local-overwrite retries, and reprocess requests.
 */
internal class ViewerRotationCoordinator(
    private val viewModelScope: CoroutineScope,
    private val commitScope: CoroutineScope,
    private val uiState: MutableStateFlow<MediaViewerUiState>,
    private val messages: MutableSharedFlow<String>,
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator?,
    private val mediaMutationRepository: MediaMutationRepository?,
    private val rotateMediaUseCase: RotateMediaUseCase?,
    private val mediaWriteConsent: MediaWriteConsent?,
    private val imageCacheEvictor: MediaImageCacheEvictor?,
    private val mediaImageRevisions: MediaImageRevisions?,
    private val uploadQueueStore: UploadQueueStore? = null,
    private val isOnlineProvider: () -> Boolean,
    private val isTransferringProvider: (mediaId: String) -> Boolean = { false },
) {
    private val localMutatingIds = MutableStateFlow<Set<String>>(emptySet())
    private val localStaleOverwriteIds = MutableStateFlow<Set<String>>(emptySet())
    private val localImageRevisions = MutableStateFlow<ImmutableMap<String, Int>>(persistentMapOf())

    val mutatingIdsSource: StateFlow<Set<String>> =
        mediaRefreshCoordinator?.mutatingMediaIds ?: localMutatingIds
    val staleOverwriteSource: StateFlow<Set<String>> =
        mediaRefreshCoordinator?.staleLocalOverwriteIds ?: localStaleOverwriteIds
    val imageRevisionsSource: StateFlow<ImmutableMap<String, Int>> =
        mediaImageRevisions?.revisions ?: localImageRevisions

    private val redirectedIds = ConcurrentHashMap<String, String>()
    private val pendingRotationJobs = ConcurrentHashMap<String, Job>()
    private val writeConsentJobs = ConcurrentHashMap<String, Deferred<Boolean>>()
    private val grantedConsentIds = ConcurrentHashMap.newKeySet<String>()

    fun recordRedirect(oldId: String, newId: String) {
        redirectedIds[oldId] = newId
    }

    fun resolveRedirectChain(mediaId: String): String? {
        mediaRefreshCoordinator?.resolveRedirect(mediaId)?.let { return it }
        var current = redirectedIds[mediaId] ?: return null
        repeat(MAX_REDIRECT_HOPS) {
            current = redirectedIds[current] ?: return current
        }
        return current
    }

    fun rotateActiveItem() {
        val state = uiState.value
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return
        if (item.id in state.mutatingIds) return
        val details = state.detailsFor(item)
        val localInfo = state.localInfoById[item.id]
        if (!MediaMutationPolicy.canRotate(
                item,
                details,
                localInfo,
                isOnlineProvider(),
                isTransferring = isTransferringProvider(item.id),
                isOwned = state.isOwned(item.id),
            )
        ) {
            messages.tryEmit("Can't rotate this photo")
            return
        }

        val degrees = ((state.pendingRotationById[item.id] ?: 0) + 90) % 360
        uiState.update { current ->
            current.copy(
                pendingRotationById = (current.pendingRotationById + (item.id to degrees))
                    .toPersistentMap(),
            )
        }
        if (degrees != 0) {
            requestWriteConsent(item)
        }
        scheduleRotationCommit(item.id, hasRotation = degrees != 0)
    }

    fun flushPendingRotation() {
        for (mediaId in pendingRotationJobs.keys.toList()) {
            pendingRotationJobs.remove(mediaId)?.cancel()
            commitRotation(mediaId)
        }
    }

    /** Discards a debounced edit before the user commits a deletion from the viewer. */
    fun cancelPendingRotation(mediaId: String) {
        pendingRotationJobs.remove(mediaId)?.cancel()
        clearPendingRotation(mediaId)
    }

    fun retryLocalOverwriteIfPermitted(item: TimelineMediaProjection) {
        val uri = item.localContentUri?.toUri() ?: return
        if (mediaWriteConsent?.hasPermission(uri) == true) {
            retryLocalOverwrite(item.id)
        }
    }

    fun retryLocalOverwrite(mediaId: String) {
        val state = uiState.value
        val item = state.items.firstOrNull { it.id == mediaId } ?: return
        val useCase = rotateMediaUseCase ?: return
        if (mediaId in state.mutatingIds) return
        if ((state.pendingRotationById[mediaId] ?: 0) != 0) {
            // Committing the pending rotation already downloads and overwrites the device copy.
            flushPendingRotation()
            return
        }
        if (!isOnlineProvider()) {
            messages.tryEmit("Connect to the internet to update the device copy")
            return
        }
        if (item.localContentUri == null || item.cloudId == null) return

        val details = state.detailsFor(item)
        val localInfo = state.localInfoById[mediaId]

        startMutation(mediaId)
        requestWriteConsent(item)
        commitScope.launch {
            try {
                if (!awaitWriteConsent(mediaId)) {
                    messages.tryEmit("Permission required to update device copy")
                    return@launch
                }
                useCase.retryLocalOverwrite(item, details)
                    .onSuccess { newSizeBytes ->
                        clearLocalOverwriteStale(mediaId)
                        imageCacheEvictor?.evict(item)
                        bumpLocalImageRevision(mediaId)
                        uiState.update { current ->
                            val nextLocalInfo = localInfo?.copy(sizeBytes = newSizeBytes)
                            current.copy(
                                fullResFiles = (current.fullResFiles - mediaId).toPersistentMap(),
                                localInfoById = if (nextLocalInfo != null) {
                                    (current.localInfoById + (mediaId to nextLocalInfo)).toPersistentMap()
                                } else {
                                    current.localInfoById
                                },
                            )
                        }
                        messages.tryEmit("Device copy updated")
                    }
                    .onFailure {
                        messages.tryEmit("Couldn't update device copy")
                    }
            } finally {
                finishMutation(mediaId)
            }
        }
    }

    fun reprocessActiveItem() {
        val state = uiState.value
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return
        val cloudId = item.cloudId ?: return
        val repository = mediaMutationRepository ?: return
        if (item.id in state.mutatingIds) return
        if ((state.pendingRotationById[item.id] ?: 0) != 0) return
        if (!MediaMutationPolicy.canReprocess(
                item,
                state.detailsFor(item),
                isOnlineProvider(),
                isOwned = state.isOwned(item.id),
            )
        ) {
            messages.tryEmit("Can't reprocess this item")
            return
        }

        startMutation(item.id)
        commitScope.launch {
            try {
                repository.reprocess(cloudId)
                    .onSuccess {
                        mediaRefreshCoordinator?.invalidateCloudItems(listOf(cloudId))
                        mediaRefreshCoordinator?.syncNow()
                    }
                    .onFailure { messages.tryEmit("Couldn't reprocess this item") }
            } finally {
                finishMutation(item.id)
            }
        }
    }

    private fun scheduleRotationCommit(mediaId: String, hasRotation: Boolean) {
        // Uploads must not start while the debounce could still rewrite these bytes; a 4th tap
        // returning to 0 degrees releases the upload lock immediately.
        mediaRefreshCoordinator?.setPendingRotation(mediaId, pending = hasRotation)
        pendingRotationJobs.remove(mediaId)?.cancel()
        pendingRotationJobs[mediaId] = viewModelScope.launch {
            delay(ROTATION_DEBOUNCE_MS)
            pendingRotationJobs.remove(mediaId)
            commitRotation(mediaId)
        }
    }

    private fun commitRotation(mediaId: String) {
        val state = uiState.value
        val item = state.items.firstOrNull { it.id == mediaId } ?: run {
            clearPendingRotation(mediaId)
            return
        }
        val degrees = state.pendingRotationById[mediaId] ?: run {
            clearPendingRotation(mediaId)
            return
        }
        if (degrees == 0) {
            clearPendingRotation(mediaId)
            return
        }
        if (mediaId in state.mutatingIds) {
            clearPendingRotation(mediaId)
            return
        }
        if (isTransferringProvider(mediaId)) {
            // The dialog/debounce opened before the upload started; never rewrite bytes mid-transfer.
            clearPendingRotation(mediaId)
            messages.tryEmit("Wait for the upload to finish before rotating")
            return
        }
        val useCase = rotateMediaUseCase ?: run {
            clearPendingRotation(mediaId)
            return
        }

        val details = state.detailsFor(item)
        val localInfo = state.localInfoById[mediaId]
        val baseOrientation = MediaMutationPolicy.baseOrientation(details, localInfo)
        val targetOrientation = MediaMutationPolicy.rotatedOrientationByDegrees(baseOrientation, degrees)
        val newRatio = MediaMutationPolicy.rotatedRatio(item.ratio, degrees)

        // Acquire mutatingMediaIds before releasing pendingRotation so hasPendingOrActiveMutation
        // never observes a gap on a background upload thread.
        startMutation(mediaId)
        mediaRefreshCoordinator?.setPendingRotation(mediaId, pending = false)
        commitScope.launch {
            try {
                // Re-check against Room directly in case an upload transitioned to HASHING/UPLOADING
                // before the Flow emitted to activeTransferIds.
                if (uploadQueueStore?.getByMediaId(mediaId)?.status?.isActiveTransfer == true) {
                    clearPendingRotation(mediaId)
                    messages.tryEmit("Wait for the upload to finish before rotating")
                    return@launch
                }
                if (!awaitWriteConsent(mediaId)) {
                    clearPendingRotation(mediaId)
                    messages.tryEmit("Rotation cancelled")
                    return@launch
                }
                useCase.commit(
                    item = item,
                    details = details,
                    targetOrientation = targetOrientation,
                    newRatio = newRatio,
                    onIdRedirect = { oldId, newId, newCloudId, warmedFile ->
                        redirectedIds[oldId] = newId
                        redirectMutation(oldId, newId)
                        prePopulateRedirectedState(
                            newMediaId = newId,
                            newCloudId = newCloudId,
                            warmedFile = warmedFile,
                            details = details,
                            localInfo = localInfo,
                            targetOrientation = targetOrientation,
                        )
                    },
                )
                    .onSuccess { outcome ->
                        onRotationCommitted(
                            mediaId = mediaId,
                            item = item,
                            details = details,
                            localInfo = localInfo,
                            targetOrientation = targetOrientation,
                            newRatio = newRatio,
                            outcome = outcome,
                        )
                    }
                    .onFailure {
                        clearPendingRotation(mediaId)
                        messages.tryEmit("Couldn't rotate this photo")
                    }
            } finally {
                finishMutation(mediaId, redirectedIds[mediaId])
            }
        }
    }

    private fun prePopulateRedirectedState(
        newMediaId: String,
        newCloudId: String,
        warmedFile: File?,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        targetOrientation: Int,
    ) {
        val warmedSize = warmedFile?.length()?.takeIf { it > 0L }
        uiState.update { current ->
            val nextFullRes = if (warmedFile != null) {
                (current.fullResFiles + (newMediaId to warmedFile)).toPersistentMap()
            } else {
                current.fullResFiles
            }
            val nextDetails = if (details != null) {
                (
                    current.detailsById + (
                        newMediaId to details.copy(
                            cloudId = newCloudId,
                            orientation = targetOrientation,
                            sizeBytes = warmedSize ?: details.sizeBytes,
                        )
                        )
                    ).toPersistentMap()
            } else {
                current.detailsById
            }
            val nextLocalInfo = if (localInfo != null) {
                (
                    current.localInfoById + (
                        newMediaId to localInfo.copy(
                            orientation = targetOrientation,
                            sizeBytes = warmedSize ?: localInfo.sizeBytes,
                        )
                        )
                    ).toPersistentMap()
            } else {
                current.localInfoById
            }
            current.copy(
                fullResFiles = nextFullRes,
                detailsById = nextDetails,
                localInfoById = nextLocalInfo,
            )
        }
    }

    private suspend fun onRotationCommitted(
        mediaId: String,
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        targetOrientation: Int,
        newRatio: Float,
        outcome: RotateMediaUseCase.Outcome,
    ) {
        val newMediaId = outcome.newMediaId
        val newCloudId = outcome.newCloudId
        if (newMediaId != mediaId) {
            redirectedIds[mediaId] = newMediaId
            redirectMutation(mediaId, newMediaId)
        }

        if (outcome.localOverwriteSucceeded) {
            clearLocalOverwriteStale(mediaId)
        } else {
            markLocalOverwriteStale(mediaId)
        }

        imageCacheEvictor?.evict(item)
        if (newMediaId != mediaId) {
            imageCacheEvictor?.evict(
                item.copy(id = newMediaId, cloudId = newCloudId, hasThumbnails = false),
            )
        }
        if (mediaImageRevisions == null) {
            localImageRevisions.update { current ->
                val nextRevision = (current[mediaId] ?: 0) + 1
                (current - mediaId + (newMediaId to nextRevision)).toPersistentMap()
            }
        }

        val fallbackUpdatedSize = outcome.updatedSizeBytes
            ?: outcome.warmedFullResFile?.length()?.takeIf { it > 0L }

        uiState.update { current ->
            val cleanedFullRes = current.fullResFiles - mediaId
            val shouldBindWarmed = outcome.warmedFullResFile != null &&
                (item.localContentUri == null || !outcome.localOverwriteSucceeded)
            val nextFullRes = if (shouldBindWarmed) {
                (cleanedFullRes + (newMediaId to outcome.warmedFullResFile!!)).toPersistentMap()
            } else {
                cleanedFullRes.toPersistentMap()
            }

            val nextDetails = if (details != null) {
                (
                    current.detailsById - mediaId + (
                        newMediaId to details.copy(
                            cloudId = newCloudId ?: details.cloudId,
                            orientation = targetOrientation,
                            sizeBytes = fallbackUpdatedSize ?: details.sizeBytes,
                        )
                        )
                    ).toPersistentMap()
            } else {
                current.detailsById
            }

            val nextLocalInfo = if (localInfo != null) {
                (
                    current.localInfoById - mediaId + (
                        newMediaId to localInfo.copy(
                            orientation = targetOrientation,
                            sizeBytes = fallbackUpdatedSize ?: localInfo.sizeBytes,
                        )
                        )
                    ).toPersistentMap()
            } else {
                current.localInfoById
            }

            val nextItems = current.items.map { entry ->
                when (entry.id) {
                    mediaId -> entry.copy(
                        id = newMediaId,
                        cloudId = newCloudId,
                        ratio = newRatio,
                        hasThumbnails = if (newCloudId != null) false else entry.hasThumbnails,
                    )

                    newMediaId -> entry.copy(
                        cloudId = newCloudId,
                        ratio = newRatio,
                        hasThumbnails = if (newCloudId != null) false else entry.hasThumbnails,
                    )

                    else -> entry
                }
            }.toImmutableList()

            current.copy(
                items = nextItems,
                activeMediaId = if (current.activeMediaId == mediaId) newMediaId else current.activeMediaId,
                pendingRotationById = (current.pendingRotationById - mediaId - newMediaId)
                    .toPersistentMap(),
                fullResFiles = nextFullRes,
                detailsById = nextDetails,
                localInfoById = nextLocalInfo,
            )
        }

        if (!outcome.localOverwriteSucceeded) {
            messages.tryEmit("Updated on the server, but this phone's copy wasn't updated")
        }

        val oldCloudId = item.cloudId
        if (oldCloudId != null) {
            mediaDetailsRepository.evict(listOf(oldCloudId))
            mediaRefreshCoordinator?.invalidateCloudItems(listOf(oldCloudId))
        }

        if (newCloudId != null) {
            val freshDetails = try {
                mediaDetailsRepository.get(newCloudId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (freshDetails != null) {
                uiState.update { current ->
                    if (current.items.none { it.id == newMediaId }) {
                        current
                    } else {
                        current.copy(
                            detailsById = (current.detailsById + (newMediaId to freshDetails))
                                .toPersistentMap(),
                        )
                    }
                }
            }
        }
    }

    private fun clearPendingRotation(mediaId: String) {
        mediaRefreshCoordinator?.setPendingRotation(mediaId, pending = false)
        writeConsentJobs.remove(mediaId)?.cancel()
        uiState.update { current ->
            current.copy(
                pendingRotationById = (current.pendingRotationById - mediaId).toPersistentMap(),
            )
        }
    }

    internal fun updateLocalMutatingId(mediaId: String, active: Boolean) {
        localMutatingIds.update { if (active) it + mediaId else it - mediaId }
    }

    internal fun updateLocalStaleOverwriteId(mediaId: String, stale: Boolean) {
        localStaleOverwriteIds.update { if (stale) it + mediaId else it - mediaId }
    }

    internal fun bumpLocalImageRevision(mediaId: String) {
        if (mediaImageRevisions == null) {
            localImageRevisions.update { current ->
                (current + (mediaId to ((current[mediaId] ?: 0) + 1))).toPersistentMap()
            }
        }
    }

    private fun startMutation(mediaId: String) {
        if (mediaRefreshCoordinator != null) {
            mediaRefreshCoordinator.startMutation(mediaId)
        } else {
            localMutatingIds.update { it + mediaId }
        }
    }

    private fun redirectMutation(oldMediaId: String, newMediaId: String) {
        if (mediaRefreshCoordinator != null) {
            mediaRefreshCoordinator.redirectMutation(oldMediaId, newMediaId)
        } else {
            localMutatingIds.update { it + newMediaId }
        }
    }

    private fun finishMutation(vararg mediaIds: String?) {
        if (mediaRefreshCoordinator != null) {
            mediaRefreshCoordinator.finishMutation(*mediaIds)
        } else {
            val toRemove = mediaIds.filterNotNull().filter { it.isNotBlank() }.toSet()
            if (toRemove.isNotEmpty()) {
                localMutatingIds.update { it - toRemove }
            }
        }
    }

    private fun markLocalOverwriteStale(mediaId: String) {
        if (mediaRefreshCoordinator != null) {
            mediaRefreshCoordinator.markLocalOverwriteStale(mediaId)
        } else {
            localStaleOverwriteIds.update { it + mediaId }
        }
    }

    private fun clearLocalOverwriteStale(mediaId: String) {
        if (mediaRefreshCoordinator != null) {
            mediaRefreshCoordinator.clearLocalOverwriteStale(mediaId)
        } else {
            localStaleOverwriteIds.update { it - mediaId }
        }
    }

    private fun requestWriteConsent(item: TimelineMediaProjection) {
        if (item.syncStatus == SyncStatus.CLOUD_ONLY) return
        val consent = mediaWriteConsent ?: return
        val uri = item.localContentUri?.toUri() ?: return
        if (item.id in grantedConsentIds || writeConsentJobs.containsKey(item.id)) return
        if (consent.hasPermission(uri)) {
            grantedConsentIds.add(item.id)
            return
        }
        writeConsentJobs[item.id] = commitScope.async { consent.request(uri) }
    }

    private suspend fun awaitWriteConsent(mediaId: String): Boolean {
        val deferred = writeConsentJobs.remove(mediaId) ?: return true
        return deferred.await().also { granted ->
            if (granted) grantedConsentIds.add(mediaId)
        }
    }

    private fun MediaViewerUiState.detailsFor(item: TimelineMediaProjection): MediaDetails? = detailsById[item.id]?.takeIf { it.cloudId == item.cloudId }

    private companion object {
        const val ROTATION_DEBOUNCE_MS = 2500L
        const val MAX_REDIRECT_HOPS = 16
    }
}
