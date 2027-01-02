package dev.ruurd.photos.features.viewer

import androidx.core.net.toUri
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.image.MediaImageCacheEvictor
import dev.ruurd.photos.core.permissions.MediaWriteConsent
import dev.ruurd.photos.data.repository.MutationException
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.domain.model.PlaceDetails
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.EditMediaLocationUseCase
import dev.ruurd.photos.domain.usecase.WriteConsentDeniedException
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates opening, validating, committing, and refreshing state for the GPS location picker
 * dialog.
 */
internal class ViewerLocationCoordinator(
    private val viewModelScope: CoroutineScope,
    private val commitScope: CoroutineScope,
    private val uiState: MutableStateFlow<MediaViewerUiState>,
    private val messages: MutableSharedFlow<String>,
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator?,
    private val editMediaLocationUseCase: EditMediaLocationUseCase?,
    private val mediaWriteConsent: MediaWriteConsent?,
    private val imageCacheEvictor: MediaImageCacheEvictor?,
    private val uploadQueueStore: UploadQueueStore? = null,
    private val isOnlineProvider: () -> Boolean,
    private val isTransferringProvider: (mediaId: String) -> Boolean = { false },
    private val hasLocationPermissionProvider: () -> Boolean = { true },
    private val onLocalMutationChanged: (mediaId: String, active: Boolean) -> Unit = { _, _ -> },
    private val onLocalStaleOverwriteChanged: (mediaId: String, stale: Boolean) -> Unit = { _, _ -> },
    private val onLocalImageRevisionBump: (mediaId: String) -> Unit = {},
    private val onLocalFileBytesModified: (mediaId: String) -> Unit = {},
    private val onFullResRefreshNeeded: (TimelineMediaProjection) -> Unit = {},
) {
    private val grantedConsentIds = ConcurrentHashMap.newKeySet<String>()

    fun openEditor(mediaId: String? = null) {
        val state = uiState.value
        val targetId = mediaId ?: state.activeMediaId
        val item = state.items.firstOrNull { it.id == targetId } ?: return
        if (item.id in state.mutatingIds || (state.pendingRotationById[item.id] ?: 0) != 0) return

        val details = state.detailsFor(item)
        val localInfo = state.localInfoById[item.id]
        val isOnline = isOnlineProvider()
        val isOwned = state.isOwned(item.id)
        val isTransferring = isTransferringProvider(item.id)
        val hasLocationPermission = hasLocationPermissionProvider()
        if (!MediaMutationPolicy.canEditLocation(
                item = item,
                details = details,
                localInfo = localInfo,
                isOnline = isOnline,
                hasLocationPermission = hasLocationPermission,
                isTransferring = isTransferring,
                isOwned = isOwned,
            )
        ) {
            messages.tryEmit(
                when {
                    !isOwned -> "Can't edit location for another user's item"
                    isTransferring -> "Wait for the upload to finish before editing location"
                    item.cloudId != null && !isOnline -> "Connect to the internet to edit location"
                    !hasLocationPermission -> "Allow location access to edit location"
                    else -> "Can't edit location for this item"
                },
            )
            return
        }

        val place = details?.place
        val initialLatitude = place?.latitude ?: localInfo?.latitude
        val initialLongitude = place?.longitude ?: localInfo?.longitude
        uiState.update { current ->
            current.copy(
                locationEditState = LocationEditState(
                    mediaId = item.id,
                    initialLatitude = initialLatitude,
                    initialLongitude = initialLongitude,
                ),
            )
        }
    }

    fun dismissEditor() {
        val currentEdit = uiState.value.locationEditState ?: return
        if (currentEdit.isSaving) return
        uiState.update { it.copy(locationEditState = null) }
    }

    fun dismissEditorIfNotSaving() {
        val currentEdit = uiState.value.locationEditState ?: return
        if (!currentEdit.isSaving) {
            uiState.update { it.copy(locationEditState = null) }
        }
    }

    fun saveEdit(editedLatitude: Double?, editedLongitude: Double?) {
        val editState = uiState.value.locationEditState ?: return
        if (editState.isSaving) return

        val state = uiState.value
        val item = state.items.firstOrNull { it.id == editState.mediaId } ?: run {
            uiState.update { it.copy(locationEditState = null) }
            return
        }
        if (item.id in state.mutatingIds) return
        if (isTransferringProvider(item.id)) {
            uiState.update {
                it.copy(
                    locationEditState = editState.copy(
                        isSaving = false,
                        errorMessage = UPLOAD_IN_PROGRESS_MESSAGE,
                    ),
                )
            }
            return
        }
        val hasAttemptedCoordinates = editedLatitude != null || editedLongitude != null
        if (hasAttemptedCoordinates &&
            (
                editedLatitude == null ||
                    editedLongitude == null ||
                    !MediaMutationPolicy.isValidCoordinates(editedLatitude, editedLongitude)
                )
        ) {
            uiState.update {
                it.copy(
                    locationEditState = editState.copy(
                        errorMessage = "Enter a valid latitude and longitude",
                    ),
                )
            }
            return
        }
        if (
            MediaMutationPolicy.buildGpsUpdateRequest(
                initialLatitude = editState.initialLatitude,
                initialLongitude = editState.initialLongitude,
                editedLatitude = editedLatitude,
                editedLongitude = editedLongitude,
            ) == null
        ) {
            uiState.update { it.copy(locationEditState = null) }
            return
        }

        val useCase = editMediaLocationUseCase ?: run {
            uiState.update {
                it.copy(
                    locationEditState = editState.copy(
                        isSaving = false,
                        errorMessage = "Location editing is unavailable",
                    ),
                )
            }
            return
        }

        val details = state.detailsFor(item)
        val wasStale = item.id in state.localOverwriteFailedIds
        uiState.update {
            it.copy(locationEditState = editState.copy(isSaving = true, errorMessage = null))
        }
        startMutation(item.id)

        // Hold the mutation lock and run cache eviction on commitScope so closing the viewer
        // mid-flight never releases mutatingIds early or leaves stale grid thumbnails behind.
        val commitDeferred = commitScope.async {
            try {
                // Re-check against Room directly in case an upload transitioned to HASHING/UPLOADING
                // before the Flow emitted to activeTransferIds.
                if (uploadQueueStore?.getByMediaId(item.id)?.status?.isActiveTransfer == true) {
                    return@async Result.failure(ActiveUploadInProgressException())
                }
                useCase.commit(
                    item = item,
                    details = details,
                    initialLatitude = editState.initialLatitude,
                    initialLongitude = editState.initialLongitude,
                    editedLatitude = editedLatitude,
                    editedLongitude = editedLongitude,
                    verifyWriteConsent = { uri -> requestAndAwaitWriteConsent(item.id, uri) },
                ).also { result ->
                    val outcome = result.getOrNull()
                    if (outcome != null &&
                        !outcome.skippedNoOp &&
                        !item.isVideo &&
                        item.localContentUri != null &&
                        outcome.localOverwriteSucceeded
                    ) {
                        if (wasStale) {
                            try {
                                imageCacheEvictor?.evict(item)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Best-effort cache eviction after the commit already succeeded.
                            }
                        }
                        onLocalFileBytesModified(item.id)
                    }
                }
            } finally {
                finishMutation(item.id)
            }
        }

        viewModelScope.launch {
            commitDeferred.await()
                .onSuccess { outcome ->
                    onSaveSucceeded(
                        item = item,
                        details = details,
                        editedLatitude = editedLatitude,
                        editedLongitude = editedLongitude,
                        wasStale = wasStale,
                        outcome = outcome,
                    )
                }
                .onFailure { error ->
                    val errorText = formatLocationEditError(error, item.isVideo)
                    uiState.update { current ->
                        val activeEdit = current.locationEditState
                        if (activeEdit?.mediaId == item.id) {
                            current.copy(
                                locationEditState = activeEdit.copy(
                                    isSaving = false,
                                    errorMessage = errorText,
                                ),
                            )
                        } else {
                            current
                        }
                    }
                }
        }
    }

    private suspend fun onSaveSucceeded(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        editedLatitude: Double?,
        editedLongitude: Double?,
        wasStale: Boolean,
        outcome: EditMediaLocationUseCase.Outcome,
    ) {
        if (!outcome.localOverwriteSucceeded) {
            markLocalOverwriteStale(item.id)
            messages.tryEmit("Updated on the server, but this phone's copy wasn't updated")
        } else if (item.cloudId != null && !item.isVideo) {
            clearLocalOverwriteStale(item.id)
            if (wasStale) {
                onLocalImageRevisionBump(item.id)
            }
        }

        val cloudId = item.cloudId
        val freshDetails = if (cloudId != null) {
            try {
                mediaDetailsRepository.get(cloudId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        uiState.update { current ->
            val nextFullRes = if (cloudId != null) {
                (current.fullResFiles - item.id).toPersistentMap()
            } else {
                current.fullResFiles
            }

            val nextDetails = when {
                freshDetails != null && current.items.any { it.id == item.id } ->
                    (
                        current.detailsById + (
                            item.id to freshDetails.copy(
                                sizeBytes = outcome.updatedSizeBytes ?: freshDetails.sizeBytes,
                            )
                            )
                        ).toPersistentMap()

                details != null && current.items.any { it.id == item.id } -> {
                    val patched = details.copy(
                        place = if (editedLatitude != null && editedLongitude != null) {
                            PlaceDetails(
                                latitude = editedLatitude,
                                longitude = editedLongitude,
                            )
                        } else {
                            null
                        },
                        sizeBytes = outcome.updatedSizeBytes ?: details.sizeBytes,
                    )
                    (current.detailsById + (item.id to patched)).toPersistentMap()
                }

                else -> current.detailsById
            }

            val existingLocalInfo = current.localInfoById[item.id]
            val nextLocalInfo = if (
                existingLocalInfo == null ||
                outcome.skippedNoOp ||
                item.isVideo ||
                !outcome.localOverwriteSucceeded ||
                (cloudId != null && item.localContentUri == null)
            ) {
                current.localInfoById
            } else {
                val updatedLocalInfo = existingLocalInfo.copy(
                    latitude = editedLatitude,
                    longitude = editedLongitude,
                    sizeBytes = outcome.updatedSizeBytes ?: existingLocalInfo.sizeBytes,
                )
                (current.localInfoById + (item.id to updatedLocalInfo)).toPersistentMap()
            }

            current.copy(
                locationEditState = if (current.locationEditState?.mediaId == item.id) {
                    null
                } else {
                    current.locationEditState
                },
                fullResFiles = nextFullRes,
                detailsById = nextDetails,
                localInfoById = nextLocalInfo,
            )
        }

        if (cloudId != null && !item.isVideo && !outcome.skippedNoOp) {
            val currentItem = uiState.value.items.firstOrNull { it.id == item.id }
            if (currentItem != null &&
                currentItem.id == uiState.value.activeMediaId &&
                (currentItem.localContentUri == null || !outcome.localOverwriteSucceeded)
            ) {
                onFullResRefreshNeeded(currentItem)
            }
        }
    }

    private suspend fun requestAndAwaitWriteConsent(mediaId: String, contentUri: String): Boolean {
        val consent = mediaWriteConsent ?: return true
        if (mediaId in grantedConsentIds) return true
        val uri = contentUri.toUri()
        if (consent.hasPermission(uri)) {
            grantedConsentIds.add(mediaId)
            return true
        }
        val granted = consent.request(uri)
        if (granted) grantedConsentIds.add(mediaId)
        return granted
    }

    private fun startMutation(mediaId: String) {
        if (mediaRefreshCoordinator != null) {
            mediaRefreshCoordinator.startMutation(mediaId)
        } else {
            onLocalMutationChanged(mediaId, true)
        }
    }

    private fun finishMutation(mediaId: String) {
        if (mediaRefreshCoordinator != null) {
            mediaRefreshCoordinator.finishMutation(mediaId)
        } else {
            onLocalMutationChanged(mediaId, false)
        }
    }

    private fun markLocalOverwriteStale(mediaId: String) {
        if (mediaRefreshCoordinator != null) {
            mediaRefreshCoordinator.markLocalOverwriteStale(mediaId)
        } else {
            onLocalStaleOverwriteChanged(mediaId, true)
        }
    }

    private fun clearLocalOverwriteStale(mediaId: String) {
        if (mediaRefreshCoordinator != null) {
            mediaRefreshCoordinator.clearLocalOverwriteStale(mediaId)
        } else {
            onLocalStaleOverwriteChanged(mediaId, false)
        }
    }

    private fun MediaViewerUiState.detailsFor(item: TimelineMediaProjection): MediaDetails? = detailsById[item.id]?.takeIf { it.cloudId == item.cloudId }

    private class ActiveUploadInProgressException : Exception(UPLOAD_IN_PROGRESS_MESSAGE)

    private companion object {
        const val UPLOAD_IN_PROGRESS_MESSAGE =
            "Wait for the upload to finish before editing location"
        const val GENERIC_SERVER_INTERNAL_ERROR = "An unexpected internal error occurred."

        fun formatLocationEditError(error: Throwable, isVideo: Boolean): String = when (error) {
            is ActiveUploadInProgressException -> UPLOAD_IN_PROGRESS_MESSAGE

            is WriteConsentDeniedException ->
                "Permission required to update device copy"

            is MutationException -> {
                val detail = error.message?.takeIf { it.isNotBlank() }
                when {
                    error.httpCode == 500 &&
                        isVideo &&
                        detail.equals(GENERIC_SERVER_INTERNAL_ERROR, ignoreCase = true) ->
                        "Server couldn't update this video's location (some containers like .mkv, .avi, or .webm don't support embedded location tags)"

                    detail != null &&
                        !detail.equals(GENERIC_SERVER_INTERNAL_ERROR, ignoreCase = true) ->
                        detail

                    else -> "Server couldn't update location"
                }
            }

            is IOException ->
                "Couldn't reach the server. Check your connection and try again."

            else -> error.message?.takeIf { it.isNotBlank() } ?: "Couldn't update location"
        }
    }
}
