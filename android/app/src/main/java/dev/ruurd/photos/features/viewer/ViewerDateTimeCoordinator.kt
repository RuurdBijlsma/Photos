package dev.ruurd.photos.features.viewer

import androidx.core.net.toUri
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.image.MediaImageCacheEvictor
import dev.ruurd.photos.core.permissions.MediaWriteConsent
import dev.ruurd.photos.data.repository.MutationException
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.MediaInfoFormat
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.EditMediaDateTimeUseCase
import dev.ruurd.photos.domain.usecase.WriteConsentDeniedException
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates opening, validating, committing, and refreshing state for the date/time and
 * timezone offset editor dialog.
 */
internal class ViewerDateTimeCoordinator(
    private val viewModelScope: CoroutineScope,
    private val commitScope: CoroutineScope,
    private val uiState: MutableStateFlow<MediaViewerUiState>,
    private val messages: MutableSharedFlow<String>,
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator?,
    private val editMediaDateTimeUseCase: EditMediaDateTimeUseCase?,
    private val mediaWriteConsent: MediaWriteConsent?,
    private val imageCacheEvictor: MediaImageCacheEvictor?,
    private val uploadQueueStore: UploadQueueStore? = null,
    private val isOnlineProvider: () -> Boolean,
    private val isTransferringProvider: (mediaId: String) -> Boolean = { false },
    private val onLocalMutationChanged: (mediaId: String, active: Boolean) -> Unit = { _, _ -> },
    private val onLocalStaleOverwriteChanged: (mediaId: String, stale: Boolean) -> Unit = { _, _ -> },
    private val onLocalImageRevisionBump: (mediaId: String) -> Unit = {},
    private val onLocalFileBytesModified: (mediaId: String) -> Unit = {},
    private val onFullResRefreshNeeded: (TimelineMediaProjection) -> Unit = {},
) {
    private val grantedConsentIds = ConcurrentHashMap.newKeySet<String>()

    fun openEditor(mediaId: String? = null, focusTimezone: Boolean = false) {
        val state = uiState.value
        val targetId = mediaId ?: state.activeMediaId
        val item = state.items.firstOrNull { it.id == targetId } ?: return
        if (item.id in state.mutatingIds || (state.pendingRotationById[item.id] ?: 0) != 0) return

        val details = state.detailsFor(item)
        val localInfo = state.localInfoById[item.id]
        val isOnline = isOnlineProvider()
        val isOwned = state.isOwned(item.id)
        if (!MediaMutationPolicy.canEditDateTime(
                item,
                details,
                localInfo,
                isOnline,
                isTransferring = isTransferringProvider(item.id),
                isOwned = isOwned,
            )
        ) {
            messages.tryEmit(
                if (!isOwned) {
                    "Can't edit date & time for another user's item"
                } else if (isTransferringProvider(item.id)) {
                    "Wait for the upload to finish before editing date & time"
                } else if (item.cloudId != null && !isOnline) {
                    "Connect to the internet to edit date & time"
                } else {
                    "Can't edit date & time for this item"
                },
            )
            return
        }

        val initialDateTime = MediaInfoFormat.resolveLocalDateTime(details, item, localInfo)
            ?: LocalDateTime.now()
        val canEditTimezone = MediaMutationPolicy.canEditTimezone(
            item,
            details,
            localInfo,
            isOnline,
            isTransferring = isTransferringProvider(item.id),
            isOwned = isOwned,
        )
        val initialOffsetSeconds = if (canEditTimezone) {
            details?.timezoneOffsetSeconds
                ?: item.takeIf { it.cloudId != null }?.timezoneOffsetMinutes?.times(60)
        } else {
            null
        }

        uiState.update { current ->
            current.copy(
                dateTimeEditState = DateTimeEditState(
                    mediaId = item.id,
                    cloudId = item.cloudId,
                    syncStatus = item.syncStatus,
                    isVideo = item.isVideo,
                    initialDateTime = initialDateTime,
                    initialOffsetSeconds = initialOffsetSeconds,
                    timezoneName = details?.timezoneName,
                    canEditTimezone = canEditTimezone,
                    focusTimezone = focusTimezone && canEditTimezone,
                ),
            )
        }
    }

    fun dismissEditor() {
        val currentEdit = uiState.value.dateTimeEditState ?: return
        if (currentEdit.isSaving) return
        uiState.update { it.copy(dateTimeEditState = null) }
    }

    fun dismissEditorIfNotSaving() {
        val currentEdit = uiState.value.dateTimeEditState ?: return
        if (!currentEdit.isSaving) {
            uiState.update { it.copy(dateTimeEditState = null) }
        }
    }

    fun saveEdit(editedDateTime: LocalDateTime, editedOffsetSeconds: Int?) {
        val editState = uiState.value.dateTimeEditState ?: return
        if (editState.isSaving) return

        val state = uiState.value
        val item = state.items.firstOrNull { it.id == editState.mediaId } ?: run {
            uiState.update { it.copy(dateTimeEditState = null) }
            return
        }
        if (item.id in state.mutatingIds) return
        if (isTransferringProvider(item.id)) {
            uiState.update {
                it.copy(
                    dateTimeEditState = editState.copy(
                        isSaving = false,
                        errorMessage = UPLOAD_IN_PROGRESS_MESSAGE,
                    ),
                )
            }
            return
        }
        val dateTimeChanged = editedDateTime != editState.initialDateTime
        val timezoneChanged = editState.canEditTimezone &&
            editedOffsetSeconds != null &&
            editedOffsetSeconds != editState.initialOffsetSeconds
        if (!dateTimeChanged && !timezoneChanged) {
            uiState.update { it.copy(dateTimeEditState = null) }
            return
        }

        val useCase = editMediaDateTimeUseCase ?: run {
            uiState.update {
                it.copy(
                    dateTimeEditState = editState.copy(
                        isSaving = false,
                        errorMessage = "Date & time editing is unavailable",
                    ),
                )
            }
            return
        }

        val details = state.detailsFor(item)
        val wasStale = item.id in state.localOverwriteFailedIds
        uiState.update {
            it.copy(dateTimeEditState = editState.copy(isSaving = true, errorMessage = null))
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
                    initialDateTime = editState.initialDateTime,
                    editedDateTime = editedDateTime,
                    initialOffsetSeconds = editState.initialOffsetSeconds,
                    editedOffsetSeconds = editedOffsetSeconds,
                    verifyWriteConsent = { uri -> requestAndAwaitWriteConsent(item.id, uri) },
                ).also { result ->
                    val outcome = result.getOrNull()
                    if (outcome != null && !outcome.skippedNoOp && !item.isVideo && item.localContentUri != null && outcome.localOverwriteSucceeded) {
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
                        editedDateTime = editedDateTime,
                        editedOffsetSeconds = editedOffsetSeconds,
                        dateTimeChanged = dateTimeChanged,
                        timezoneChanged = timezoneChanged,
                        wasStale = wasStale,
                        outcome = outcome,
                    )
                }
                .onFailure { error ->
                    val errorText = formatDateTimeEditError(error, item.isVideo)
                    uiState.update { current ->
                        val activeEdit = current.dateTimeEditState
                        if (activeEdit?.mediaId == item.id) {
                            current.copy(
                                dateTimeEditState = activeEdit.copy(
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
        editedDateTime: LocalDateTime,
        editedOffsetSeconds: Int?,
        dateTimeChanged: Boolean,
        timezoneChanged: Boolean,
        wasStale: Boolean,
        outcome: EditMediaDateTimeUseCase.Outcome,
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

            val nextItems = if (outcome.updatedSortTimestamp != null ||
                outcome.updatedTimezoneOffsetMinutes != null ||
                outcome.updatedYearMonth != null
            ) {
                current.items.map { entry ->
                    if (entry.id == item.id) {
                        entry.copy(
                            sortTimestamp = outcome.updatedSortTimestamp ?: entry.sortTimestamp,
                            timezoneOffsetMinutes = outcome.updatedTimezoneOffsetMinutes
                                ?: entry.timezoneOffsetMinutes,
                            yearMonth = outcome.updatedYearMonth ?: entry.yearMonth,
                        )
                    } else {
                        entry
                    }
                }.toImmutableList()
            } else {
                current.items
            }

            val nextDetails = when {
                freshDetails != null && nextItems.any { it.id == item.id } ->
                    (current.detailsById + (item.id to freshDetails)).toPersistentMap()

                details != null && nextItems.any { it.id == item.id } -> {
                    val patched = details.copy(
                        takenAtLocal = if (dateTimeChanged) {
                            MediaMutationPolicy.formatTakenAtLocal(editedDateTime)
                        } else {
                            details.takenAtLocal
                        },
                        timezoneOffsetSeconds = if (timezoneChanged) {
                            editedOffsetSeconds
                        } else {
                            details.timezoneOffsetSeconds
                        },
                        sizeBytes = outcome.updatedSizeBytes ?: details.sizeBytes,
                    )
                    (current.detailsById + (item.id to patched)).toPersistentMap()
                }

                else -> current.detailsById
            }

            val existingLocalInfo = current.localInfoById[item.id]
            val nextLocalInfo = if (existingLocalInfo != null) {
                val updatedLocalInfo = existingLocalInfo.copy(
                    dateTakenMs = outcome.updatedSortTimestamp ?: existingLocalInfo.dateTakenMs,
                    sizeBytes = outcome.updatedSizeBytes ?: existingLocalInfo.sizeBytes,
                )
                (current.localInfoById + (item.id to updatedLocalInfo)).toPersistentMap()
            } else {
                current.localInfoById
            }

            current.copy(
                items = nextItems,
                dateTimeEditState = if (current.dateTimeEditState?.mediaId == item.id) {
                    null
                } else {
                    current.dateTimeEditState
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
            "Wait for the upload to finish before editing date & time"
        const val GENERIC_SERVER_INTERNAL_ERROR = "An unexpected internal error occurred."

        fun formatDateTimeEditError(error: Throwable, isVideo: Boolean): String = when (error) {
            is ActiveUploadInProgressException -> UPLOAD_IN_PROGRESS_MESSAGE

            is WriteConsentDeniedException ->
                "Permission required to update device copy"

            is MutationException -> {
                val detail = error.message?.takeIf { it.isNotBlank() }
                when {
                    error.httpCode == 500 &&
                        isVideo &&
                        detail.equals(GENERIC_SERVER_INTERNAL_ERROR, ignoreCase = true) ->
                        "Server couldn't update this video's date (some containers like .mkv, .avi, or .webm don't support embedded date tags)"

                    detail != null &&
                        !detail.equals(GENERIC_SERVER_INTERNAL_ERROR, ignoreCase = true) ->
                        detail

                    else -> "Server couldn't update date & time"
                }
            }

            is IOException ->
                "Couldn't reach the server. Check your connection and try again."

            else -> error.message?.takeIf { it.isNotBlank() } ?: "Couldn't update date & time"
        }
    }
}
