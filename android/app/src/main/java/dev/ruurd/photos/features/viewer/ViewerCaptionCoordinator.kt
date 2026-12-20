package dev.ruurd.photos.features.viewer

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.data.repository.MutationException
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Coordinates opening, saving, and closing the inline user-caption editor. Captions live only on
 * the server, so the save is a partial `PUT /api/photos/{cloudId}/item` while `detailsById` is
 * patched in place to keep the Media Info panel stable across the follow-up `/item` refresh.
 */
internal class ViewerCaptionCoordinator(
    private val viewModelScope: CoroutineScope,
    private val commitScope: CoroutineScope,
    private val uiState: MutableStateFlow<MediaViewerUiState>,
    private val messages: MutableSharedFlow<String>,
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator?,
    private val mediaMutationRepository: MediaMutationRepository?,
    private val isOnlineProvider: () -> Boolean,
) {
    fun openEditor(mediaId: String? = null) {
        val state = uiState.value
        val targetId = mediaId ?: state.activeMediaId
        val item = state.items.firstOrNull { it.id == targetId } ?: return
        val details = state.detailsFor(item)
        val isOnline = isOnlineProvider()
        val isOwned = state.isOwned(item.id)
        if (!MediaMutationPolicy.canEditCaption(item, details, isOnline, isOwned)) {
            messages.tryEmit(
                when {
                    !isOwned -> "Can't edit caption for another user's item"

                    item.cloudId != null && !isOnline ->
                        "Connect to the internet to edit caption"

                    else -> "Can't edit caption for this item"
                },
            )
            return
        }
        uiState.update { current ->
            current.copy(
                captionEditState = CaptionEditState(
                    mediaId = item.id,
                    initialCaption = details?.userCaption,
                ),
            )
        }
    }

    fun dismissEditor() {
        val current = uiState.value.captionEditState ?: return
        if (current.isSaving) return
        uiState.update { it.copy(captionEditState = null) }
    }

    fun dismissEditorIfNotSaving() {
        if (uiState.value.captionEditState?.isSaving == true) return
        uiState.update {
            if (it.captionEditState == null) it else it.copy(captionEditState = null)
        }
    }

    fun saveEdit(editedCaption: String?) {
        val editState = uiState.value.captionEditState ?: return
        if (editState.isSaving) return

        val state = uiState.value
        val item = state.items.firstOrNull { it.id == editState.mediaId } ?: run {
            uiState.update { it.copy(captionEditState = null) }
            return
        }
        val details = state.detailsFor(item)
        val isOnline = isOnlineProvider()
        if (!MediaMutationPolicy.canEditCaption(item, details, isOnline, state.isOwned(item.id))) {
            updateError(
                mediaId = item.id,
                message = if (!isOnline) {
                    "Connect to the internet to edit caption"
                } else {
                    "Can't edit caption for this item"
                },
            )
            return
        }

        val request = MediaMutationPolicy.buildCaptionUpdateRequest(
            initialCaption = editState.initialCaption,
            editedCaption = editedCaption,
        )
        if (request.userCaption == PatchField.Ignore) {
            uiState.update {
                if (it.captionEditState?.mediaId == item.id) {
                    it.copy(captionEditState = null)
                } else {
                    it
                }
            }
            return
        }

        val repository = mediaMutationRepository ?: run {
            updateError(item.id, "Caption editing is unavailable")
            return
        }
        val cloudId = item.cloudId ?: return
        val normalizedCaption = (request.userCaption as? PatchField.Value)?.value

        uiState.update { current ->
            val activeEdit = current.captionEditState
            if (activeEdit?.mediaId == item.id) {
                current.copy(
                    captionEditState = activeEdit.copy(isSaving = true, errorMessage = null),
                )
            } else {
                current
            }
        }

        // Run on commitScope so eviction and coordinator invalidation survive the viewer closing.
        val commitDeferred = commitScope.async {
            repository.updateItem(cloudId, request).also { result ->
                if (result.isSuccess) {
                    mediaDetailsRepository.evict(listOf(cloudId))
                    mediaRefreshCoordinator?.invalidateCloudItems(listOf(cloudId))
                }
            }
        }

        viewModelScope.launch {
            commitDeferred.await()
                .onSuccess {
                    uiState.update { current ->
                        val activeDetails = current.detailsById[item.id]
                            ?.takeIf { it.cloudId == cloudId }
                            ?: details
                        val patchedDetails = activeDetails?.copy(userCaption = normalizedCaption)
                        current.copy(
                            captionEditState = if (current.captionEditState?.mediaId == item.id) {
                                null
                            } else {
                                current.captionEditState
                            },
                            detailsById = if (patchedDetails != null) {
                                (current.detailsById + (item.id to patchedDetails)).toPersistentMap()
                            } else {
                                current.detailsById
                            },
                        )
                    }
                }
                .onFailure { error ->
                    updateError(item.id, formatCaptionEditError(error))
                }
        }
    }

    private fun updateError(mediaId: String, message: String) {
        uiState.update { current ->
            val activeEdit = current.captionEditState
            if (activeEdit?.mediaId == mediaId) {
                current.copy(
                    captionEditState = activeEdit.copy(
                        isSaving = false,
                        errorMessage = message,
                    ),
                )
            } else {
                current
            }
        }
    }

    private fun MediaViewerUiState.detailsFor(item: TimelineMediaProjection): MediaDetails? = detailsById[item.id]?.takeIf { it.cloudId == item.cloudId }

    private companion object {
        const val GENERIC_SERVER_INTERNAL_ERROR = "An unexpected internal error occurred."

        fun formatCaptionEditError(error: Throwable): String = when (error) {
            is MutationException -> {
                val detail = error.message?.takeIf { it.isNotBlank() }
                detail?.takeUnless { it.equals(GENERIC_SERVER_INTERNAL_ERROR, ignoreCase = true) }
                    ?: "Couldn't save caption"
            }

            is IOException ->
                "Couldn't reach the server. Check your connection and try again."

            else -> error.message?.takeIf { it.isNotBlank() } ?: "Couldn't save caption"
        }
    }
}
