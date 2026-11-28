package dev.ruurd.photos.features.viewer

import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaFileSharer
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.database.entity.toTimelineProjection
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.MediaImageCacheEvictor
import dev.ruurd.photos.core.image.MediaImageRevisions
import dev.ruurd.photos.core.network.VideoPreferences
import dev.ruurd.photos.core.network.VideoPreferencesSource
import dev.ruurd.photos.core.permissions.MediaWriteConsent
import dev.ruurd.photos.data.datasource.local.LocalMediaInfoSource
import dev.ruurd.photos.domain.model.FullResEligibility
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.domain.model.VideoQuality
import dev.ruurd.photos.domain.model.VideoUnavailableReason
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.usecase.RotateMediaUseCase
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@Immutable
data class MediaViewerUiState(
    val items: ImmutableList<TimelineMediaProjection> = persistentListOf(),
    val activeMediaId: String,
    val initialIndex: Int = 0,
    val isChromeVisible: Boolean = true,
    val isActiveItemMissing: Boolean = false,
    val isProjectionLoading: Boolean = false,
    /** `GET /api/photos/{cloudId}/item` keyed by media id, warmed for active + neighbors. */
    val detailsById: ImmutableMap<String, MediaDetails> = persistentMapOf(),
    /** `MediaStore`/EXIF (or Room, for cloud-only items) fallbacks keyed by media id. */
    val localInfoById: ImmutableMap<String, LocalMediaInfo> = persistentMapOf(),
    /** Downloaded originals for cloud-only photos (or stale-local fallbacks), keyed by media id. */
    val fullResFiles: ImmutableMap<String, File> = persistentMapOf(),
    val loadingDetailsIds: ImmutableSet<String> = persistentSetOf(),
    val failedDetailsIds: ImmutableSet<String> = persistentSetOf(),
    val isSharing: Boolean = false,
    val isCopying: Boolean = false,
    val videoPreferences: VideoPreferences = VideoPreferences(),
    val transientVideoQualityById: ImmutableMap<String, VideoQuality> = persistentMapOf(),
    val localVideoFallbackIds: ImmutableSet<String> = persistentSetOf(),
    val videoUnavailableOriginalIds: ImmutableSet<String> = persistentSetOf(),
    val videoErrorById: ImmutableMap<String, VideoUnavailableReason> = persistentMapOf(),
    /** Clockwise degrees from Rotate taps that are not committed yet, keyed by media id. */
    val pendingRotationById: ImmutableMap<String, Int> = persistentMapOf(),
    /** Media ids with a rotate, overwrite retry, or reprocess request in flight. */
    val mutatingIds: ImmutableSet<String> = persistentSetOf(),
    /** `SYNCED` items whose server mutation succeeded while the local overwrite failed. */
    val localOverwriteFailedIds: ImmutableSet<String> = persistentSetOf(),
    /** Bumped after in-place mutations (`SYNCED`/`LOCAL_ONLY`) so Telephoto/Coil reload the file. */
    val imageRevisionById: ImmutableMap<String, Int> = persistentMapOf(),
) {
    val activeDetails: MediaDetails?
        get() = detailsById[activeMediaId]

    val activeLocalInfo: LocalMediaInfo?
        get() = localInfoById[activeMediaId]
}

class MediaViewerViewModel(
    private val initialMediaId: String,
    private val timelineProjectionStore: TimelineProjectionSource,
    private val mediaRepository: MediaRepository,
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val fullResFileCache: FullResFileStore,
    private val localMediaInfoReader: LocalMediaInfoSource,
    private val mediaFileSharer: MediaFileSharer,
    private val dispatchers: AppDispatchers,
    private val videoPreferencesStore: VideoPreferencesSource = InMemoryVideoPreferencesSource(),
    private val isUnmeteredWithoutDataSaverProvider: () -> Boolean = { true },
    private val mediaRefreshCoordinator: MediaRefreshCoordinator? = null,
    private val mediaMutationRepository: MediaMutationRepository? = null,
    private val rotateMediaUseCase: RotateMediaUseCase? = null,
    private val mediaWriteConsent: MediaWriteConsent? = null,
    private val imageCacheEvictor: MediaImageCacheEvictor? = null,
    private val mediaImageRevisions: MediaImageRevisions? = null,
    private val isOnlineProvider: () -> Boolean = { true },
    /** Application-scoped coroutine scope, so a commit survives the viewer being dismissed. */
    private val appScope: CoroutineScope? = null,
) : ViewModel() {

    private val localMutatingIds = MutableStateFlow<Set<String>>(emptySet())
    private val localStaleOverwriteIds = MutableStateFlow<Set<String>>(emptySet())
    private val localImageRevisions = MutableStateFlow<ImmutableMap<String, Int>>(persistentMapOf())

    private val mutatingIdsSource: StateFlow<Set<String>> =
        mediaRefreshCoordinator?.mutatingMediaIds ?: localMutatingIds
    private val staleOverwriteSource: StateFlow<Set<String>> =
        mediaRefreshCoordinator?.staleLocalOverwriteIds ?: localStaleOverwriteIds
    private val imageRevisionsSource: StateFlow<ImmutableMap<String, Int>> =
        mediaImageRevisions?.revisions ?: localImageRevisions

    private val effectiveInitialMediaId =
        mediaRefreshCoordinator?.resolveRedirect(initialMediaId) ?: initialMediaId

    private val _uiState = MutableStateFlow(
        MediaViewerUiState(
            activeMediaId = effectiveInitialMediaId,
            videoPreferences = videoPreferencesStore.preferences.value,
            mutatingIds = mutatingIdsSource.value.toPersistentSet(),
            localOverwriteFailedIds = staleOverwriteSource.value.toPersistentSet(),
            imageRevisionById = imageRevisionsSource.value,
        ),
    )
    val uiState: StateFlow<MediaViewerUiState> = _uiState.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var currentItemInfoJob: Job? = null
    private var settleJob: Job? = null
    private val fullResJobs = ConcurrentHashMap<String, Job>()
    private var hasUserToggledChrome = false
    private var hasResolvedInitialChrome = false

    /** `oldMediaId -> newMediaId` after a CLOUD_ONLY rotate renamed the item in Room. */
    private val redirectedIds = ConcurrentHashMap<String, String>()
    private val pendingRotationJobs = ConcurrentHashMap<String, Job>()
    private val writeConsentJobs = ConcurrentHashMap<String, Deferred<Boolean>>()
    private val grantedConsentIds = ConcurrentHashMap.newKeySet<String>()

    init {
        viewModelScope.launch {
            videoPreferencesStore.preferences.collect { prefs ->
                _uiState.update { it.copy(videoPreferences = prefs) }
            }
        }

        viewModelScope.launch {
            mutatingIdsSource.collect { ids ->
                _uiState.update { it.copy(mutatingIds = ids.toPersistentSet()) }
            }
        }

        viewModelScope.launch {
            staleOverwriteSource.collect { ids ->
                _uiState.update { it.copy(localOverwriteFailedIds = ids.toPersistentSet()) }
            }
        }

        viewModelScope.launch {
            imageRevisionsSource.collect { revisions ->
                _uiState.update { it.copy(imageRevisionById = revisions) }
            }
        }

        // Frame 1 in 0ms: check if projection store is already loaded
        val currentStore = timelineProjectionStore.state.value
        if (currentStore is TimelineProjectionState.Loaded) {
            val idx = currentStore.items.indexOfFirst { it.id == effectiveInitialMediaId }
            val initialItem = currentStore.items.getOrNull(idx)
            val initialDetails = initialItem
                ?.cloudId
                ?.let(mediaDetailsRepository::peek)
            hasResolvedInitialChrome = true
            _uiState.value = MediaViewerUiState(
                items = currentStore.items,
                activeMediaId = effectiveInitialMediaId,
                initialIndex = idx.coerceAtLeast(0),
                isChromeVisible = initialItem?.isVideo != true,
                isActiveItemMissing = currentStore.items.isEmpty() || idx < 0,
                isProjectionLoading = false,
                detailsById = if (initialDetails != null) {
                    persistentMapOf(effectiveInitialMediaId to initialDetails)
                } else {
                    persistentMapOf()
                },
                videoPreferences = videoPreferencesStore.preferences.value,
                mutatingIds = mutatingIdsSource.value.toPersistentSet(),
                localOverwriteFailedIds = staleOverwriteSource.value.toPersistentSet(),
                imageRevisionById = imageRevisionsSource.value,
            )
            if (initialItem != null) {
                loadActiveItemInfo(initialItem)
                if (initialItem.id in staleOverwriteSource.value) {
                    requestFullRes(initialItem)
                }
            }
        } else {
            _uiState.value = MediaViewerUiState(
                activeMediaId = effectiveInitialMediaId,
                isProjectionLoading = true,
                videoPreferences = videoPreferencesStore.preferences.value,
                mutatingIds = mutatingIdsSource.value.toPersistentSet(),
                localOverwriteFailedIds = staleOverwriteSource.value.toPersistentSet(),
                imageRevisionById = imageRevisionsSource.value,
            )
            // Fallback while store is Loading: fetch single item from repository
            viewModelScope.launch(dispatchers.io) {
                val entity = mediaRepository.getById(effectiveInitialMediaId)
                if (entity != null) {
                    val fallbackProjection = entity.toTimelineProjection()
                    _uiState.update { current ->
                        val nextChrome = if (!hasUserToggledChrome && !hasResolvedInitialChrome) {
                            hasResolvedInitialChrome = true
                            !fallbackProjection.isVideo
                        } else {
                            current.isChromeVisible
                        }
                        if (current.items.isEmpty() &&
                            timelineProjectionStore.state.value is TimelineProjectionState.Loading
                        ) {
                            current.copy(
                                items = persistentListOf(fallbackProjection),
                                initialIndex = 0,
                                isChromeVisible = nextChrome,
                                isActiveItemMissing = false,
                                isProjectionLoading = true,
                            )
                        } else {
                            current.copy(isChromeVisible = nextChrome)
                        }
                    }
                    loadActiveItemInfo(fallbackProjection)
                    if (fallbackProjection.id in staleOverwriteSource.value) {
                        requestFullRes(fallbackProjection)
                    }
                }
            }
        }

        // Observe continuous Stage 2 emissions from TimelineProjectionSource
        viewModelScope.launch(dispatchers.default) {
            timelineProjectionStore.state.collectLatest { state ->
                if (state is TimelineProjectionState.Loaded) {
                    _uiState.update { current ->
                        if (state.items.isEmpty()) {
                            return@update current.copy(
                                items = state.items,
                                initialIndex = 0,
                                isActiveItemMissing = true,
                                isProjectionLoading = false,
                            )
                        }

                        val activeIdx = state.items.indexOfFirst { it.id == current.activeMediaId }
                        val redirectedNewId = if (activeIdx < 0) {
                            resolveRedirectChain(current.activeMediaId)
                        } else {
                            null
                        }
                        // A CLOUD_ONLY rotate renames the row in Room; follow the new id instead of
                        // treating the old one as deleted.
                        val resolvedIdx = if (activeIdx >= 0) {
                            activeIdx
                        } else {
                            redirectedNewId?.let { newId -> state.items.indexOfFirst { it.id == newId } }
                                ?: -1
                        }
                        val resolvedChrome = if (!hasUserToggledChrome && !hasResolvedInitialChrome && resolvedIdx >= 0) {
                            hasResolvedInitialChrome = true
                            !state.items[resolvedIdx].isVideo
                        } else {
                            current.isChromeVisible
                        }
                        if (resolvedIdx >= 0) {
                            val resolvedId = state.items[resolvedIdx].id
                            current.copy(
                                items = state.items,
                                activeMediaId = resolvedId,
                                initialIndex = resolvedIdx,
                                isChromeVisible = resolvedChrome,
                                isActiveItemMissing = false,
                                isProjectionLoading = false,
                            )
                        } else {
                            // Active item was deleted from Room while open: clamp to nearest index
                            val clampedIdx = current.initialIndex.coerceIn(0, state.items.lastIndex)
                            current.copy(
                                items = state.items,
                                activeMediaId = state.items[clampedIdx].id,
                                initialIndex = clampedIdx,
                                isChromeVisible = resolvedChrome,
                                isActiveItemMissing = false,
                                isProjectionLoading = false,
                            )
                        }
                    }
                }
            }
        }

        if (mediaRefreshCoordinator != null) {
            viewModelScope.launch {
                mediaRefreshCoordinator.changedCloudIds.collect(::invalidateCloudIds)
            }
            viewModelScope.launch {
                mediaRefreshCoordinator.redirectedMediaIds.collect { (oldId, newId) ->
                    redirectedIds[oldId] = newId
                    _uiState.update { current ->
                        if (current.activeMediaId != oldId) {
                            current
                        } else {
                            val newIdx = current.items.indexOfFirst { it.id == newId }
                            if (newIdx >= 0) {
                                current.copy(activeMediaId = newId, initialIndex = newIdx)
                            } else {
                                current
                            }
                        }
                    }
                }
            }
        }
    }

    fun onPageChanged(mediaId: String) {
        flushPendingRotation()
        var newActiveItem: TimelineMediaProjection? = null
        var changed = false

        _uiState.update { current ->
            if (current.activeMediaId != mediaId) {
                changed = true
                hasResolvedInitialChrome = true
                val newIndex = current.items.indexOfFirst { it.id == mediaId }
                val newItem = if (newIndex >= 0) current.items[newIndex] else null
                newActiveItem = newItem
                val peekedDetails = if (newItem != null && !current.detailsById.containsKey(mediaId)) {
                    newItem.cloudId?.let(mediaDetailsRepository::peek)
                } else {
                    null
                }
                current.copy(
                    activeMediaId = mediaId,
                    initialIndex = if (newIndex >= 0) newIndex else current.initialIndex,
                    detailsById = if (peekedDetails != null) {
                        (current.detailsById + (mediaId to peekedDetails)).toPersistentMap()
                    } else {
                        current.detailsById
                    },
                    videoErrorById = (current.videoErrorById - mediaId).toPersistentMap(),
                )
            } else {
                current
            }
        }

        if (changed) {
            val activeCloudId = newActiveItem?.cloudId
            cancelFullResExcept(activeCloudId)
            // Start/join active item fetch before cancelling settleJob so an already-in-flight
            // neighbor prefetch for this item is reused instead of aborted and restarted.
            newActiveItem?.let(::loadActiveItemInfo)
            settleJob?.cancel()
            settleJob = null
        }
    }

    /**
     * Called ~130 ms after the pager settles: requests full-res for cloud-only photos (or stale
     * synced photos whose local overwrite failed), warms neighbor `/item` + local fallbacks in
     * parallel, and trims out-of-window caches.
     */
    fun onSettledPage(mediaId: String) {
        settleJob?.cancel()
        settleJob = viewModelScope.launch {
            val item = _uiState.value.items.firstOrNull { it.id == mediaId } ?: return@launch

            if (currentItemInfoJob?.isActive != true) {
                loadActiveItemInfo(item)
            }
            if (item.localContentUri == null || item.id in _uiState.value.localOverwriteFailedIds) {
                requestFullRes(item)
            }
            prefetchNeighbors(mediaId)
            trimWindowCaches(mediaId)
        }
    }

    /** Retries `/item`, full-res download, video, or permitted stale local overwrite on reconnect. */
    fun retryActiveItemIfNeeded() {
        val state = _uiState.value
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return
        if (item.isVideo && item.id in state.videoErrorById) {
            retryVideoPlayback(item.id)
        }
        val cloudId = item.cloudId ?: return
        val hasFreshDetails = state.detailsById[item.id]?.cloudId == cloudId &&
            item.id !in state.failedDetailsIds
        if (!hasFreshDetails && currentItemInfoJob?.isActive != true) {
            loadActiveItemInfo(item)
        }
        if (item.localContentUri == null || item.id in state.localOverwriteFailedIds) {
            requestFullRes(item)
        }
        if (item.id in state.localOverwriteFailedIds) {
            val uri = item.localContentUri?.toUri()
            if (uri != null && mediaWriteConsent?.hasPermission(uri) == true) {
                retryLocalOverwrite(item.id)
            }
        }
    }

    /** Loads a cloud-only (or fallback) original, e.g. after settle or when pinching in early. */
    fun requestFullRes(item: TimelineMediaProjection) {
        val cloudId = item.cloudId ?: return
        if (item.isVideo || _uiState.value.fullResFiles.containsKey(item.id)) return
        if (fullResJobs.containsKey(cloudId)) return

        lateinit var launched: Job
        launched = viewModelScope.launch(dispatchers.io) {
            try {
                val details = mediaDetailsRepository.get(cloudId) ?: return@launch
                val eligible = FullResEligibility.shouldFetchFullRes(
                    isVideo = details.isVideo,
                    mimeType = details.mimeType,
                    missingSince = details.missingSince,
                )
                if (!eligible) return@launch
                val file = fullResFileCache.get(cloudId, details.fileName) ?: return@launch
                _uiState.update { state ->
                    if (state.items.none { it.id == item.id }) {
                        state
                    } else {
                        state.copy(
                            fullResFiles = (state.fullResFiles + (item.id to file)).toPersistentMap(),
                        )
                    }
                }
            } finally {
                fullResJobs.remove(cloudId, launched)
            }
        }
        fullResJobs[cloudId] = launched
    }

    suspend fun shareIntent(): Intent? {
        val state = _uiState.value
        if (state.isSharing) return null
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return null
        _uiState.update { it.copy(isSharing = true) }
        return try {
            mediaFileSharer.shareIntent(item, state.activeDetails, state.activeLocalInfo)
        } finally {
            _uiState.update { it.copy(isSharing = false) }
        }
    }

    suspend fun copyToClipboard(): Boolean {
        val state = _uiState.value
        if (state.isCopying) return false
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return false
        _uiState.update { it.copy(isCopying = true) }
        return try {
            mediaFileSharer.copyToClipboard(item, state.activeDetails, state.activeLocalInfo)
        } finally {
            _uiState.update { it.copy(isCopying = false) }
        }
    }

    fun toggleChrome() {
        hasUserToggledChrome = true
        _uiState.update { it.copy(isChromeVisible = !it.isChromeVisible) }
    }

    fun isUnmeteredWithoutDataSaver(): Boolean = isUnmeteredWithoutDataSaverProvider()

    fun toggleVideoMute() {
        val next = !_uiState.value.videoPreferences.isMuted
        viewModelScope.launch { videoPreferencesStore.setMuted(next) }
    }

    fun toggleVideoLoop() {
        val next = !_uiState.value.videoPreferences.isLoopEnabled
        viewModelScope.launch { videoPreferencesStore.setLoopEnabled(next) }
    }

    fun setVideoPlaybackSpeed(speed: Float) {
        viewModelScope.launch { videoPreferencesStore.setPlaybackSpeed(speed) }
    }

    fun selectVideoQuality(mediaId: String, quality: VideoQuality) {
        _uiState.update { current ->
            current.copy(
                transientVideoQualityById = (current.transientVideoQualityById - mediaId).toPersistentMap(),
                videoErrorById = (current.videoErrorById - mediaId).toPersistentMap(),
            )
        }
        viewModelScope.launch { videoPreferencesStore.setPreferredQuality(quality) }
    }

    fun onLocalVideoFailed(mediaId: String) {
        _uiState.update { current ->
            val item = current.items.firstOrNull { it.id == mediaId }
            if (item?.cloudId != null) {
                current.copy(
                    localVideoFallbackIds = (current.localVideoFallbackIds + mediaId).toPersistentSet(),
                    videoErrorById = (current.videoErrorById - mediaId).toPersistentMap(),
                )
            } else {
                current.copy(
                    videoErrorById = (current.videoErrorById + (mediaId to VideoUnavailableReason.PLAYBACK_FAILED))
                        .toPersistentMap(),
                )
            }
        }
    }

    fun onCloudVideoFallbackTo480p(mediaId: String) {
        _uiState.update { current ->
            current.copy(
                transientVideoQualityById = (current.transientVideoQualityById + (mediaId to VideoQuality.P480))
                    .toPersistentMap(),
                videoUnavailableOriginalIds = (current.videoUnavailableOriginalIds + mediaId).toPersistentSet(),
                videoErrorById = (current.videoErrorById - mediaId).toPersistentMap(),
            )
        }
    }

    fun onCloudVideoError(mediaId: String, reason: VideoUnavailableReason) {
        _uiState.update { current ->
            current.copy(
                videoErrorById = (current.videoErrorById + (mediaId to reason)).toPersistentMap(),
            )
        }
    }

    fun retryVideoPlayback(mediaId: String) {
        _uiState.update { current ->
            current.copy(
                videoErrorById = (current.videoErrorById - mediaId).toPersistentMap(),
            )
        }
    }

    // --- Rotate, overwrite retry & reprocess ----------------------------------------------

    /** Adds a quarter turn to the active photo and (re)starts the commit debounce. */
    fun rotateActiveItem() {
        val state = _uiState.value
        val item = state.activeItem() ?: return
        if (item.id in state.mutatingIds) return
        val details = state.detailsFor(item)
        val localInfo = state.localInfoById[item.id]
        if (!MediaMutationPolicy.canRotate(item, details, localInfo, isOnlineProvider())) {
            _messages.tryEmit("Can't rotate this photo")
            return
        }

        val degrees = ((state.pendingRotationById[item.id] ?: 0) + 90) % 360
        _uiState.update { current ->
            current.copy(
                pendingRotationById = (current.pendingRotationById + (item.id to degrees))
                    .toPersistentMap(),
            )
        }
        requestWriteConsent(item)
        scheduleRotationCommit(item.id)
    }

    /** Commits every pending rotation now; called on page change, close start, and disposal. */
    fun flushPendingRotation() {
        for (mediaId in pendingRotationJobs.keys.toList()) {
            pendingRotationJobs.remove(mediaId)?.cancel()
            commitRotation(mediaId)
        }
    }

    override fun onCleared() {
        flushPendingRotation()
        super.onCleared()
    }

    /** Retries overwriting the phone's copy after a `SYNCED` mutation succeeded on the server. */
    fun retryLocalOverwrite(mediaId: String) {
        val state = _uiState.value
        val item = state.items.firstOrNull { it.id == mediaId } ?: return
        val useCase = rotateMediaUseCase ?: return
        if (mediaId in state.mutatingIds) return
        if (!isOnlineProvider()) {
            _messages.tryEmit("Connect to the internet to update the device copy")
            return
        }
        if (item.localContentUri == null || item.cloudId == null) return

        val details = state.detailsFor(item)
        val localInfo = state.localInfoById[mediaId]

        startMutation(mediaId)
        requestWriteConsent(item)
        commitScope().launch {
            try {
                if (!awaitWriteConsent(mediaId)) {
                    _messages.tryEmit("Permission required to update device copy")
                    return@launch
                }
                useCase.retryLocalOverwrite(item, details)
                    .onSuccess { newSizeBytes ->
                        clearLocalOverwriteStale(mediaId)
                        imageCacheEvictor?.evict(item)
                        if (mediaImageRevisions == null) {
                            localImageRevisions.update { current ->
                                (current + (mediaId to ((current[mediaId] ?: 0) + 1)))
                                    .toPersistentMap()
                            }
                        }
                        _uiState.update { current ->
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
                        _messages.tryEmit("Device copy updated")
                    }
                    .onFailure {
                        _messages.tryEmit("Couldn't update device copy")
                    }
            } finally {
                finishMutation(mediaId)
            }
        }
    }

    /** Asks the server to re-run ingest for the active item and refreshes its metadata. */
    fun reprocessActiveItem() {
        val state = _uiState.value
        val item = state.activeItem() ?: return
        val cloudId = item.cloudId ?: return
        val repository = mediaMutationRepository ?: return
        if (item.id in state.mutatingIds) return
        if (!MediaMutationPolicy.canReprocess(item, state.detailsFor(item), isOnlineProvider())) {
            _messages.tryEmit("Can't reprocess this item")
            return
        }

        startMutation(item.id)
        commitScope().launch {
            try {
                repository.reprocess(cloudId)
                    .onSuccess {
                        mediaRefreshCoordinator?.invalidateCloudItems(listOf(cloudId))
                        mediaRefreshCoordinator?.syncNow()
                    }
                    .onFailure { _messages.tryEmit("Couldn't reprocess this item") }
            } finally {
                finishMutation(item.id)
            }
        }
    }

    private fun scheduleRotationCommit(mediaId: String) {
        pendingRotationJobs.remove(mediaId)?.cancel()
        pendingRotationJobs[mediaId] = viewModelScope.launch {
            delay(ROTATION_DEBOUNCE_MS)
            pendingRotationJobs.remove(mediaId)
            commitRotation(mediaId)
        }
    }

    private fun commitRotation(mediaId: String) {
        val state = _uiState.value
        val item = state.items.firstOrNull { it.id == mediaId } ?: return
        val degrees = state.pendingRotationById[mediaId] ?: return
        if (mediaId in state.mutatingIds) return
        // Four taps are back where the photo started, so there is nothing to send.
        if (degrees == 0) {
            clearPendingRotation(mediaId)
            return
        }
        val useCase = rotateMediaUseCase ?: return

        val details = state.detailsFor(item)
        val localInfo = state.localInfoById[mediaId]
        val baseOrientation = MediaMutationPolicy.baseOrientation(details, localInfo)
        val targetOrientation = MediaMutationPolicy.rotatedOrientationByDegrees(baseOrientation, degrees)
        val newRatio = MediaMutationPolicy.rotatedRatio(item.ratio, degrees)

        startMutation(mediaId)
        commitScope().launch {
            try {
                if (!awaitWriteConsent(mediaId)) {
                    clearPendingRotation(mediaId)
                    _messages.tryEmit("Rotation cancelled")
                    return@launch
                }
                useCase.commit(
                    item = item,
                    details = details,
                    targetOrientation = targetOrientation,
                    newRatio = newRatio,
                    onIdRedirect = { oldId, newId ->
                        redirectedIds[oldId] = newId
                        redirectMutation(oldId, newId)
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
                        _messages.tryEmit("Couldn't rotate this photo")
                    }
            } finally {
                finishMutation(mediaId, redirectedIds[mediaId])
            }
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

        // Evict Coil & MemoryCacheKeyRegistry before clearing the optimistic preview turn or
        // bumping imageRevisionById so re-composed tiles/pages never read the pre-rotation decode.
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

        val fallbackUpdatedSize = outcome.updatedSizeBytes ?: outcome.warmedFullResFile?.length()?.takeIf { it > 0L }

        _uiState.update { current ->
            // Drop the old/evicted fullRes entry and bind the freshly warmed rotated original when
            // the viewer should read from cloud/full_res_cache (cloud-only or failed local overwrite).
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
                pendingRotationById = (current.pendingRotationById - mediaId - newMediaId).toPersistentMap(),
                fullResFiles = nextFullRes,
                detailsById = nextDetails,
                localInfoById = nextLocalInfo,
            )
        }

        if (!outcome.localOverwriteSucceeded) {
            _messages.tryEmit("Updated on the server, but this phone's copy wasn't updated")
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
                _uiState.update { current ->
                    if (current.items.none { it.id == newMediaId }) {
                        current
                    } else {
                        current.copy(
                            detailsById = (current.detailsById + (newMediaId to freshDetails)).toPersistentMap(),
                        )
                    }
                }
            }
        }
    }

    private fun clearPendingRotation(mediaId: String) {
        _uiState.update { current ->
            current.copy(
                pendingRotationById = (current.pendingRotationById - mediaId).toPersistentMap(),
            )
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

    private fun resolveRedirectChain(mediaId: String): String? {
        mediaRefreshCoordinator?.resolveRedirect(mediaId)?.let { return it }
        var current = redirectedIds[mediaId] ?: return null
        repeat(16) {
            current = redirectedIds[current] ?: return current
        }
        return current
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
        writeConsentJobs[item.id] = commitScope().async { consent.request(uri) }
    }

    private suspend fun awaitWriteConsent(mediaId: String): Boolean {
        val deferred = writeConsentJobs.remove(mediaId) ?: return true
        return deferred.await().also { granted ->
            if (granted) grantedConsentIds.add(mediaId)
        }
    }

    private fun commitScope(): CoroutineScope = appScope ?: viewModelScope

    private fun MediaViewerUiState.activeItem(): TimelineMediaProjection? = items.firstOrNull { it.id == activeMediaId }

    private fun MediaViewerUiState.detailsFor(item: TimelineMediaProjection): MediaDetails? = detailsById[item.id]?.takeIf { it.cloudId == item.cloudId }

    private fun invalidateCloudIds(changedCloudIds: Set<String>) {
        if (changedCloudIds.isEmpty()) return
        var activeToReload: TimelineMediaProjection? = null

        _uiState.update { current ->
            val affectedIds = buildSet {
                for (item in current.items) {
                    if (item.cloudId in changedCloudIds) add(item.id)
                }
                for ((mediaId, details) in current.detailsById) {
                    if (details.cloudId in changedCloudIds) add(mediaId)
                }
            }
            if (affectedIds.isEmpty()) return@update current

            if (current.activeMediaId in affectedIds) {
                activeToReload = current.items.firstOrNull { it.id == current.activeMediaId }
            }
            current.copy(
                detailsById = current.detailsById.filterKeys { it !in affectedIds }.toPersistentMap(),
                loadingDetailsIds = current.loadingDetailsIds.filter { it !in affectedIds }.toPersistentSet(),
                failedDetailsIds = current.failedDetailsIds.filter { it !in affectedIds }.toPersistentSet(),
            )
        }

        activeToReload?.let(::loadActiveItemInfo)
    }

    private fun loadActiveItemInfo(item: TimelineMediaProjection) {
        currentItemInfoJob?.cancel()
        currentItemInfoJob = viewModelScope.launch {
            loadInfoForItem(item)
        }
    }

    private fun cancelFullResExcept(activeCloudId: String?) {
        val iterator = fullResJobs.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key != activeCloudId) {
                entry.value.cancel()
                iterator.remove()
            }
        }
    }

    private suspend fun loadInfoForItem(item: TimelineMediaProjection) {
        val cloudId = item.cloudId
        val peeked = cloudId?.let(mediaDetailsRepository::peek)
        if (peeked != null) {
            publishItemInfo(
                mediaId = item.id,
                details = peeked,
                localInfo = null,
                isLoading = false,
                hasFailed = false,
            )
        } else if (cloudId != null) {
            publishLoadingState(item.id, isLoading = true)
        }

        val details = cloudId?.let { mediaDetailsRepository.get(it) }
        val localInfo = readLocalInfo(item, hasDetails = details != null)
        publishItemInfo(
            mediaId = item.id,
            details = details,
            localInfo = localInfo,
            isLoading = false,
            hasFailed = cloudId != null && details == null,
        )
    }

    private fun publishLoadingState(mediaId: String, isLoading: Boolean) {
        _uiState.update { current ->
            if (current.items.none { it.id == mediaId }) return@update current
            val nextLoading = if (isLoading) {
                (current.loadingDetailsIds + mediaId).toPersistentSet()
            } else {
                (current.loadingDetailsIds - mediaId).toPersistentSet()
            }
            val nextFailed = if (isLoading) {
                (current.failedDetailsIds - mediaId).toPersistentSet()
            } else {
                current.failedDetailsIds
            }
            current.copy(loadingDetailsIds = nextLoading, failedDetailsIds = nextFailed)
        }
    }

    private fun publishItemInfo(
        mediaId: String,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        isLoading: Boolean,
        hasFailed: Boolean,
    ) {
        _uiState.update { current ->
            if (current.items.none { it.id == mediaId }) return@update current
            val nextDetails = if (details != null && current.detailsById[mediaId] != details) {
                (current.detailsById + (mediaId to details)).toPersistentMap()
            } else {
                current.detailsById
            }
            val nextLocalInfo = if (localInfo != null && current.localInfoById[mediaId] != localInfo) {
                (current.localInfoById + (mediaId to localInfo)).toPersistentMap()
            } else {
                current.localInfoById
            }
            val nextLoading = if (isLoading) {
                (current.loadingDetailsIds + mediaId).toPersistentSet()
            } else {
                (current.loadingDetailsIds - mediaId).toPersistentSet()
            }
            val nextFailed = if (hasFailed) {
                (current.failedDetailsIds + mediaId).toPersistentSet()
            } else {
                (current.failedDetailsIds - mediaId).toPersistentSet()
            }
            current.copy(
                detailsById = nextDetails,
                localInfoById = nextLocalInfo,
                loadingDetailsIds = nextLoading,
                failedDetailsIds = nextFailed,
            )
        }
    }

    private suspend fun readLocalInfo(
        item: TimelineMediaProjection,
        hasDetails: Boolean,
    ): LocalMediaInfo? {
        if (hasDetails) return null
        item.localContentUri?.let { uri ->
            return localMediaInfoReader.read(uri, item.isVideo)
        }
        // Cloud-only and offline: Room still knows the size, duration and capture time.
        val entity = mediaRepository.getById(item.id) ?: return null
        return LocalMediaInfo(
            sizeBytes = entity.sizeBytes.takeIf { it > 0L },
            durationMs = entity.durationMs?.toLong(),
            dateTakenMs = entity.sortTimestamp.takeIf { it > 0L },
        )
    }

    private suspend fun prefetchNeighbors(mediaId: String) {
        val items = _uiState.value.items
        val index = items.indexOfFirst { it.id == mediaId }
        if (index < 0) return
        coroutineScope {
            listOf(index - 1, index + 1)
                .filter { it in items.indices }
                .forEach { neighborIdx ->
                    val neighbor = items[neighborIdx]
                    launch { loadInfoForItem(neighbor) }
                }
        }
    }

    /** Keeps in-memory info/file maps bounded around the settled page; disk files stay cached. */
    private fun trimWindowCaches(mediaId: String) {
        val items = _uiState.value.items
        val index = items.indexOfFirst { it.id == mediaId }
        if (index < 0) return
        val fullResKeep = ((index - 1)..(index + 1)).mapNotNull { items.getOrNull(it)?.id }.toSet()
        val infoKeep = ((index - 2)..(index + 2)).mapNotNull { items.getOrNull(it)?.id }.toSet()
        _uiState.update { current ->
            val nextFullRes = if (current.fullResFiles.keys.all { it in fullResKeep }) {
                current.fullResFiles
            } else {
                current.fullResFiles.filterKeys { it in fullResKeep }.toPersistentMap()
            }
            val nextDetails = if (current.detailsById.keys.all { it in infoKeep }) {
                current.detailsById
            } else {
                current.detailsById.filterKeys { it in infoKeep }.toPersistentMap()
            }
            val nextLocalInfo = if (current.localInfoById.keys.all { it in infoKeep }) {
                current.localInfoById
            } else {
                current.localInfoById.filterKeys { it in infoKeep }.toPersistentMap()
            }
            val nextLoading = current.loadingDetailsIds.filter { it in infoKeep }.toPersistentSet()
            val nextFailed = current.failedDetailsIds.filter { it in infoKeep }.toPersistentSet()
            val nextTransientQuality = current.transientVideoQualityById.filterKeys { it in infoKeep }.toPersistentMap()
            val nextLocalFallbacks = current.localVideoFallbackIds.filter { it in infoKeep }.toPersistentSet()
            val nextUnavailableOriginals = current.videoUnavailableOriginalIds.filter { it in infoKeep }.toPersistentSet()
            val nextVideoErrors = current.videoErrorById.filterKeys { it in infoKeep }.toPersistentMap()
            current.copy(
                fullResFiles = nextFullRes,
                detailsById = nextDetails,
                localInfoById = nextLocalInfo,
                loadingDetailsIds = nextLoading,
                failedDetailsIds = nextFailed,
                transientVideoQualityById = nextTransientQuality,
                localVideoFallbackIds = nextLocalFallbacks,
                videoUnavailableOriginalIds = nextUnavailableOriginals,
                videoErrorById = nextVideoErrors,
            )
        }
    }
}

class InMemoryVideoPreferencesSource(
    initial: VideoPreferences = VideoPreferences(),
) : VideoPreferencesSource {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<VideoPreferences> = _preferences.asStateFlow()

    override suspend fun setLoopEnabled(enabled: Boolean) {
        _preferences.value = _preferences.value.copy(isLoopEnabled = enabled)
    }

    override suspend fun setPlaybackSpeed(speed: Float) {
        _preferences.value = _preferences.value.copy(playbackSpeed = speed.coerceIn(0.25f, 3.0f))
    }

    override suspend fun setMuted(muted: Boolean) {
        _preferences.value = _preferences.value.copy(isMuted = muted)
    }

    override suspend fun setPreferredQuality(quality: VideoQuality) {
        _preferences.value = _preferences.value.copy(preferredQuality = quality)
    }
}

/** Rotate taps inside this window collapse into one `PUT`. */
private const val ROTATION_DEBOUNCE_MS = 2500L
