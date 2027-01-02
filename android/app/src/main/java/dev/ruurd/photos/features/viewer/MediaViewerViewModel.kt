package dev.ruurd.photos.features.viewer

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaFileSharer
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.database.entity.toTimelineProjection
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.MediaImageCacheEvictor
import dev.ruurd.photos.core.image.MediaImageRevisions
import dev.ruurd.photos.core.network.VideoPreferencesSource
import dev.ruurd.photos.core.permissions.MediaWriteConsent
import dev.ruurd.photos.data.datasource.local.LocalMediaInfoSource
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.domain.model.VideoQuality
import dev.ruurd.photos.domain.model.VideoUnavailableReason
import dev.ruurd.photos.domain.repository.BinRepository
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.EditMediaDateTimeUseCase
import dev.ruurd.photos.domain.usecase.EditMediaLocationUseCase
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import dev.ruurd.photos.domain.usecase.RotateMediaUseCase
import dev.ruurd.photos.features.viewer.components.LocalMotionPhotoReaderSource
import dev.ruurd.photos.features.viewer.components.MotionPhotoCacheStore
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDateTime

class MediaViewerViewModel(
    initialMediaId: String,
    private val timelineProjectionStore: TimelineProjectionSource,
    private val mediaRepository: MediaRepository,
    private val mediaDetailsRepository: MediaDetailsRepository,
    fullResFileCache: FullResFileStore,
    localMediaInfoReader: LocalMediaInfoSource,
    localMotionPhotoReader: LocalMotionPhotoReaderSource? = null,
    private val motionPhotoCache: MotionPhotoCacheStore? = null,
    private val mediaFileSharer: MediaFileSharer,
    private val dispatchers: AppDispatchers,
    videoPreferencesStore: VideoPreferencesSource = InMemoryVideoPreferencesSource(),
    isUnmeteredWithoutDataSaverProvider: () -> Boolean = { true },
    private val mediaRefreshCoordinator: MediaRefreshCoordinator? = null,
    mediaMutationRepository: MediaMutationRepository? = null,
    rotateMediaUseCase: RotateMediaUseCase? = null,
    editMediaDateTimeUseCase: EditMediaDateTimeUseCase? = null,
    editMediaLocationUseCase: EditMediaLocationUseCase? = null,
    hasLocationPermissionProvider: () -> Boolean = { true },
    mediaWriteConsent: MediaWriteConsent? = null,
    imageCacheEvictor: MediaImageCacheEvictor? = null,
    mediaImageRevisions: MediaImageRevisions? = null,
    private val uploadQueueStore: UploadQueueStore? = null,
    private val enqueueBackupUseCase: EnqueueBackupUseCase? = null,
    private val deleteMediaUseCase: DeleteMediaUseCase? = null,
    isOnlineProvider: () -> Boolean = { true },
    /** Application-scoped coroutine scope, so a commit survives the viewer being dismissed. */
    appScope: CoroutineScope? = null,
    /**
     * The main Photos timeline projection, passed only for non-Timeline viewers: an item that is
     * reachable there can be jumped to from the viewer's top pill.
     */
    private val mainTimelineProjectionSource: TimelineProjectionSource? = null,
    /** Explicit opt-out for sources such as `ViewerSource.Bin` where jumping to Timeline makes no sense. */
    private val allowJumpToTimeline: Boolean = true,
    private val binRepository: BinRepository? = null,
    private val isBinMode: Boolean = false,
    sourceAlbumId: String? = null,
    sourcePersonId: String? = null,
) : ViewModel() {

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val rawInitialMediaId = initialMediaId
    private val effectiveInitialMediaId =
        mediaRefreshCoordinator?.resolveRedirect(initialMediaId) ?: initialMediaId

    private val _uiState = MutableStateFlow(
        MediaViewerUiState(
            activeMediaId = effectiveInitialMediaId,
            videoPreferences = videoPreferencesStore.preferences.value,
            isBinMode = isBinMode,
            allowPermanentDelete = isBinMode && binRepository?.allowFileDeletion?.value == true,
            sourceAlbumId = sourceAlbumId,
            sourcePersonId = sourcePersonId,
        ),
    )
    val uiState: StateFlow<MediaViewerUiState> = _uiState.asStateFlow()

    private val metadataLoader = ViewerMetadataLoader(
        scope = viewModelScope,
        uiState = _uiState,
        mediaRepository = mediaRepository,
        mediaDetailsRepository = mediaDetailsRepository,
        fullResFileCache = fullResFileCache,
        localMediaInfoReader = localMediaInfoReader,
        dispatchers = dispatchers,
        localMotionPhotoReader = localMotionPhotoReader,
    )

    private val videoStateCoordinator = ViewerVideoStateCoordinator(
        scope = viewModelScope,
        uiState = _uiState,
        videoPreferencesStore = videoPreferencesStore,
        isUnmeteredWithoutDataSaverProvider = isUnmeteredWithoutDataSaverProvider,
    )

    private val rotationCoordinator = ViewerRotationCoordinator(
        viewModelScope = viewModelScope,
        commitScope = appScope ?: viewModelScope,
        uiState = _uiState,
        messages = _messages,
        mediaDetailsRepository = mediaDetailsRepository,
        mediaRefreshCoordinator = mediaRefreshCoordinator,
        mediaMutationRepository = mediaMutationRepository,
        rotateMediaUseCase = rotateMediaUseCase,
        mediaWriteConsent = mediaWriteConsent,
        imageCacheEvictor = imageCacheEvictor,
        mediaImageRevisions = mediaImageRevisions,
        uploadQueueStore = uploadQueueStore,
        isOnlineProvider = isOnlineProvider,
        isTransferringProvider = { mediaId -> mediaId in _uiState.value.activeTransferIds },
    )

    private val dateTimeCoordinator = ViewerDateTimeCoordinator(
        viewModelScope = viewModelScope,
        commitScope = appScope ?: viewModelScope,
        uiState = _uiState,
        messages = _messages,
        mediaDetailsRepository = mediaDetailsRepository,
        mediaRefreshCoordinator = mediaRefreshCoordinator,
        editMediaDateTimeUseCase = editMediaDateTimeUseCase,
        mediaWriteConsent = mediaWriteConsent,
        imageCacheEvictor = imageCacheEvictor,
        uploadQueueStore = uploadQueueStore,
        isOnlineProvider = isOnlineProvider,
        isTransferringProvider = { mediaId -> mediaId in _uiState.value.activeTransferIds },
        onLocalMutationChanged = rotationCoordinator::updateLocalMutatingId,
        onLocalStaleOverwriteChanged = rotationCoordinator::updateLocalStaleOverwriteId,
        onLocalImageRevisionBump = rotationCoordinator::bumpLocalImageRevision,
        onLocalFileBytesModified = { mediaId -> onImageRevisionsChanged(setOf(mediaId)) },
        onFullResRefreshNeeded = metadataLoader::requestFullRes,
    )

    private val locationCoordinator = ViewerLocationCoordinator(
        viewModelScope = viewModelScope,
        commitScope = appScope ?: viewModelScope,
        uiState = _uiState,
        messages = _messages,
        mediaDetailsRepository = mediaDetailsRepository,
        mediaRefreshCoordinator = mediaRefreshCoordinator,
        editMediaLocationUseCase = editMediaLocationUseCase,
        mediaWriteConsent = mediaWriteConsent,
        imageCacheEvictor = imageCacheEvictor,
        uploadQueueStore = uploadQueueStore,
        isOnlineProvider = isOnlineProvider,
        isTransferringProvider = { mediaId -> mediaId in _uiState.value.activeTransferIds },
        hasLocationPermissionProvider = hasLocationPermissionProvider,
        onLocalMutationChanged = rotationCoordinator::updateLocalMutatingId,
        onLocalStaleOverwriteChanged = rotationCoordinator::updateLocalStaleOverwriteId,
        onLocalImageRevisionBump = rotationCoordinator::bumpLocalImageRevision,
        onLocalFileBytesModified = { mediaId -> onImageRevisionsChanged(setOf(mediaId)) },
        onFullResRefreshNeeded = metadataLoader::requestFullRes,
    )

    private val captionCoordinator = ViewerCaptionCoordinator(
        viewModelScope = viewModelScope,
        commitScope = appScope ?: viewModelScope,
        uiState = _uiState,
        messages = _messages,
        mediaDetailsRepository = mediaDetailsRepository,
        mediaRefreshCoordinator = mediaRefreshCoordinator,
        mediaMutationRepository = mediaMutationRepository,
        isOnlineProvider = isOnlineProvider,
    )

    private val cacheEvictScope = appScope ?: viewModelScope
    private var hasUserToggledChrome = false
    private var hasResolvedInitialChrome = false
    private var observerJob: Job? = null
    private val localMutatingIds = MutableStateFlow<Set<String>>(emptySet())

    /** IDs of the main timeline, so eligibility is an O(1) lookup instead of an O(N) scan. */
    private val mainTimelineIds = MutableStateFlow<Set<String>>(emptySet())
    private var lastMappedMainItems: ImmutableList<TimelineMediaProjection>? = null

    init {
        timelineProjectionStore.ensureStarted()

        _uiState.update {
            it.copy(
                mutatingIds = rotationCoordinator.mutatingIdsSource.value.toPersistentSet(),
                localOverwriteFailedIds = rotationCoordinator.staleOverwriteSource.value.toPersistentSet(),
                imageRevisionById = rotationCoordinator.imageRevisionsSource.value,
            )
        }

        seedInitialProjection()
        startObservers()
    }

    /**
     * Pauses projection/Room/coordinator collectors when this viewer is suspended behind pushed
     * routes so subscription-scoped sources (`AlbumProjectionSource`, `DeviceFolderProjectionSource`)
     * can release their Room queries and unmounted ViewModels stop scanning projection lists.
     */
    fun setActive(active: Boolean) {
        if (active) {
            if (observerJob?.isActive == true) return
            timelineProjectionStore.ensureStarted()
            metadataLoader.evictStaleDetails(mediaDetailsRepository)
            startObservers()
        } else {
            observerJob?.cancel()
            observerJob = null
            metadataLoader.cancelNonEssentialWork()
        }
    }

    private fun startObservers() {
        observerJob?.cancel()
        observerJob = viewModelScope.launch {
            videoStateCoordinator.observePreferences(this)
            observeCoordinatorFlows(this)
            observeUploadTransfers(this)
            observeUnownedMediaIds(this)
            observeProjectionUpdates(this)
            if (isBinMode) {
                binRepository?.let { repository ->
                    launch {
                        repository.allowFileDeletion.collect { allowed ->
                            _uiState.update { it.copy(allowPermanentDelete = allowed) }
                        }
                    }
                }
            }
            startMainTimelineTracking(this)
            mediaRefreshCoordinator?.let { coordinator ->
                launch {
                    coordinator.changedCloudIds.collect(metadataLoader::invalidateCloudIds)
                }
                launch {
                    coordinator.redirectedMediaIds.collect { (oldId, newId) ->
                        rotationCoordinator.recordRedirect(oldId, newId)
                        var itemToReload: TimelineMediaProjection? = null
                        _uiState.update { current ->
                            itemToReload = null
                            if (current.activeMediaId != oldId) {
                                current
                            } else {
                                val newIdx = current.items.indexOfFirst { it.id == newId }
                                if (newIdx >= 0) {
                                    val newItem = current.items[newIdx]
                                    if (needsActiveInfoReload(current, newItem, idChanged = true)) {
                                        itemToReload = newItem
                                    }
                                    current.copy(activeMediaId = newId, initialIndex = newIdx)
                                } else {
                                    current
                                }
                            }
                        }
                        itemToReload?.let(metadataLoader::loadActiveItemInfo)
                        refreshCanJumpToTimeline()
                    }
                }
            }
        }
    }

    private fun startMainTimelineTracking(scope: CoroutineScope) {
        if (!allowJumpToTimeline) return
        val source = mainTimelineProjectionSource ?: return
        source.ensureStarted()
        val sharedIds = source.itemIds
        if (sharedIds != null) {
            scope.launch {
                sharedIds.collect { ids ->
                    mainTimelineIds.value = ids
                    refreshCanJumpToTimeline()
                }
            }
        } else {
            scope.launch(dispatchers.default) {
                source.state.collectLatest { state ->
                    if (state !is TimelineProjectionState.Loaded) return@collectLatest
                    if (state.items !== lastMappedMainItems) {
                        lastMappedMainItems = state.items
                        mainTimelineIds.value = state.items.mapTo(
                            HashSet((state.items.size * 4) / 3 + 1),
                        ) { it.id }
                    }
                    refreshCanJumpToTimeline()
                }
            }
        }
        scope.launch {
            _uiState.map { it.activeMediaId }.distinctUntilChanged()
                .collect { refreshCanJumpToTimeline() }
        }
    }

    private fun refreshCanJumpToTimeline() {
        val activeId = _uiState.value.activeMediaId
        val canJump = allowJumpToTimeline && mainTimelineProjectionSource != null && isInMainTimeline(activeId)
        _uiState.update { if (it.canJumpToTimeline == canJump) it else it.copy(canJumpToTimeline = canJump) }
    }

    private fun isInMainTimeline(mediaId: String): Boolean {
        val ids = mainTimelineIds.value
        if (ids.isEmpty()) return false
        if (mediaId in ids) return true
        val redirectedId = rotationCoordinator.resolveRedirectChain(mediaId) ?: return false
        return redirectedId in ids
    }

    private fun observeCoordinatorFlows(scope: CoroutineScope) {
        scope.launch {
            rotationCoordinator.mutatingIdsSource.collect(::updateMutatingIds)
        }
        scope.launch {
            rotationCoordinator.staleOverwriteSource.collect { ids ->
                _uiState.update { it.copy(localOverwriteFailedIds = ids.toPersistentSet()) }
            }
        }
        scope.launch {
            rotationCoordinator.imageRevisionsSource.collect { revisions ->
                val previous = _uiState.value.imageRevisionById
                val changedIds = revisions.entries
                    .filter { (mediaId, revision) -> (previous[mediaId] ?: 0) != revision }
                    .mapTo(HashSet(revisions.size)) { it.key }
                _uiState.update { it.copy(imageRevisionById = revisions) }
                if (changedIds.isNotEmpty()) onImageRevisionsChanged(changedIds)
            }
        }
    }

    private fun updateMutatingIds(rotationIds: Set<String>) {
        val merged = (rotationIds + localMutatingIds.value).toPersistentSet()
        _uiState.update { if (it.mutatingIds == merged) it else it.copy(mutatingIds = merged) }
    }

    private fun setLocalMutating(mediaId: String, busy: Boolean) {
        localMutatingIds.update { if (busy) it + mediaId else it - mediaId }
        updateMutatingIds(rotationCoordinator.mutatingIdsSource.value)
    }

    /** An in-place mutation replaced the file: cached motion bytes and XMP probes are stale now. */
    private fun onImageRevisionsChanged(changedIds: Set<String>) {
        val state = _uiState.value
        val uris = changedIds.mapNotNull { mediaId -> state.items.firstOrNull { it.id == mediaId }?.localContentUri }
        val cache = motionPhotoCache
        if (cache != null && uris.isNotEmpty()) {
            cacheEvictScope.launch(dispatchers.io) { uris.forEach { cache.evict(it) } }
        }
        metadataLoader.onImageRevisionBump(changedIds)
    }

    private fun observeUploadTransfers(scope: CoroutineScope) {
        val store = uploadQueueStore ?: return
        scope.launch {
            store.observeActiveTransferMediaIds().collect { ids ->
                _uiState.update { it.copy(activeTransferIds = ids.toPersistentSet()) }
            }
        }
        scope.launch {
            store.observeQueuedOrActiveMediaIds().collect { ids ->
                _uiState.update { it.copy(queuedOrActiveIds = ids.toPersistentSet()) }
            }
        }
    }

    private fun observeUnownedMediaIds(scope: CoroutineScope) {
        scope.launch {
            timelineProjectionStore.unownedMediaIds.collect { ids ->
                _uiState.update { it.copy(unownedMediaIds = ids.toPersistentSet()) }
            }
        }
    }

    private fun seedInitialProjection() {
        val currentStore = timelineProjectionStore.state.value
        val staleIds = rotationCoordinator.staleOverwriteSource.value
        val initialUnowned = timelineProjectionStore.unownedMediaIds.value.toPersistentSet()
        if (currentStore is TimelineProjectionState.Loaded) {
            val effectiveIdx = currentStore.items.indexOfFirst { it.id == effectiveInitialMediaId }
            val fallbackIdx = if (effectiveIdx < 0 && effectiveInitialMediaId != rawInitialMediaId) {
                currentStore.items.indexOfFirst { it.id == rawInitialMediaId }
            } else {
                -1
            }
            val idx = if (effectiveIdx >= 0) effectiveIdx else fallbackIdx
            val resolvedActiveId = if (effectiveIdx < 0 && fallbackIdx >= 0) {
                rawInitialMediaId
            } else {
                effectiveInitialMediaId
            }
            val initialItem = currentStore.items.getOrNull(idx)
            val initialDetails = initialItem?.cloudId?.let(mediaDetailsRepository::peek)
            hasResolvedInitialChrome = true
            _uiState.update {
                it.copy(
                    items = currentStore.items,
                    activeMediaId = resolvedActiveId,
                    initialIndex = idx.coerceAtLeast(0),
                    isChromeVisible = initialItem?.isVideo != true,
                    isActiveItemMissing = currentStore.items.isEmpty() || idx < 0,
                    isProjectionLoading = false,
                    unownedMediaIds = initialUnowned,
                    detailsById = if (initialDetails != null) {
                        persistentMapOf(resolvedActiveId to initialDetails)
                    } else {
                        persistentMapOf()
                    },
                )
            }
            if (initialItem != null) {
                metadataLoader.loadActiveItemInfo(initialItem)
                if (initialItem.id in staleIds) {
                    metadataLoader.requestFullRes(initialItem)
                }
            }
        } else {
            _uiState.update { it.copy(isProjectionLoading = true) }
            viewModelScope.launch(dispatchers.io) {
                val entity = mediaRepository.getById(effectiveInitialMediaId)
                    ?: mediaRepository.getById(rawInitialMediaId)
                    ?: return@launch
                if (timelineProjectionStore.state.value !is TimelineProjectionState.Loading) {
                    return@launch
                }
                val fallbackProjection = entity.toTimelineProjection()
                var usedFallback = false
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
                        usedFallback = true
                        current.copy(
                            items = persistentListOf(fallbackProjection),
                            activeMediaId = fallbackProjection.id,
                            initialIndex = 0,
                            isChromeVisible = nextChrome,
                            isActiveItemMissing = false,
                            isProjectionLoading = true,
                        )
                    } else {
                        current.copy(isChromeVisible = nextChrome)
                    }
                }
                if (usedFallback) {
                    metadataLoader.loadActiveItemInfo(fallbackProjection)
                    if (fallbackProjection.id in rotationCoordinator.staleOverwriteSource.value) {
                        metadataLoader.requestFullRes(fallbackProjection)
                    }
                }
            }
        }
    }

    private fun observeProjectionUpdates(scope: CoroutineScope) {
        scope.launch(dispatchers.default) {
            timelineProjectionStore.state.collectLatest { state ->
                if (state !is TimelineProjectionState.Loaded) return@collectLatest
                val latestUnowned = timelineProjectionStore.unownedMediaIds.value.toPersistentSet()
                var itemToReload: TimelineMediaProjection? = null
                _uiState.update { current ->
                    itemToReload = null
                    if (state.items.isEmpty()) {
                        return@update current.copy(
                            items = state.items,
                            initialIndex = 0,
                            isActiveItemMissing = true,
                            isProjectionLoading = false,
                            unownedMediaIds = latestUnowned,
                        )
                    }

                    val activeIdx = state.items.indexOfFirst { it.id == current.activeMediaId }
                    val redirectedNewId = if (activeIdx < 0) {
                        rotationCoordinator.resolveRedirectChain(current.activeMediaId)
                    } else {
                        null
                    }
                    val resolvedIdx = if (activeIdx >= 0) {
                        activeIdx
                    } else {
                        redirectedNewId?.let { newId -> state.items.indexOfFirst { it.id == newId } }
                            ?: -1
                    }
                    val resolvedChrome =
                        if (!hasUserToggledChrome && !hasResolvedInitialChrome && resolvedIdx >= 0) {
                            hasResolvedInitialChrome = true
                            !state.items[resolvedIdx].isVideo
                        } else {
                            current.isChromeVisible
                        }
                    if (resolvedIdx >= 0) {
                        val resolvedItem = state.items[resolvedIdx]
                        val resolvedId = resolvedItem.id
                        val prevItem = current.items.firstOrNull { it.id == current.activeMediaId }
                        val idChanged = resolvedId != current.activeMediaId
                        val gainedCloudId = prevItem != null &&
                            prevItem.cloudId == null &&
                            resolvedItem.cloudId != null
                        val gainedLocalUri = prevItem != null &&
                            prevItem.localContentUri == null &&
                            resolvedItem.localContentUri != null
                        if (prevItem == null || idChanged || gainedCloudId || gainedLocalUri) {
                            if (needsActiveInfoReload(
                                    state = current,
                                    item = resolvedItem,
                                    idChanged = idChanged || prevItem == null,
                                )
                            ) {
                                itemToReload = resolvedItem
                            }
                        }
                        current.copy(
                            items = state.items,
                            activeMediaId = resolvedId,
                            initialIndex = resolvedIdx,
                            isChromeVisible = resolvedChrome,
                            isActiveItemMissing = false,
                            isProjectionLoading = false,
                            unownedMediaIds = latestUnowned,
                        )
                    } else {
                        val clampedIdx = current.initialIndex.coerceIn(0, state.items.lastIndex)
                        val fallbackItem = state.items[clampedIdx]
                        if (fallbackItem.id != current.activeMediaId) {
                            itemToReload = fallbackItem
                        }
                        current.copy(
                            items = state.items,
                            activeMediaId = fallbackItem.id,
                            initialIndex = clampedIdx,
                            isChromeVisible = resolvedChrome,
                            isActiveItemMissing = false,
                            isProjectionLoading = false,
                            unownedMediaIds = latestUnowned,
                        )
                    }
                }
                itemToReload?.let(metadataLoader::loadActiveItemInfo)
            }
        }
    }

    private fun needsActiveInfoReload(
        state: MediaViewerUiState,
        item: TimelineMediaProjection,
        idChanged: Boolean,
    ): Boolean = if (item.cloudId != null) {
        state.detailsById[item.id]?.cloudId != item.cloudId ||
            (
                item.localContentUri != null &&
                    !state.localInfoById.containsKey(item.id) &&
                    state.detailsById[item.id] == null
                )
    } else {
        idChanged && !state.localInfoById.containsKey(item.id)
    }

    fun onPageChanged(mediaId: String) {
        rotationCoordinator.flushPendingRotation()
        dateTimeCoordinator.dismissEditorIfNotSaving()
        locationCoordinator.dismissEditorIfNotSaving()
        captionCoordinator.dismissEditorIfNotSaving()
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
            metadataLoader.onPageSwitched(newActiveItem)
        }
    }

    fun onSettledPage(mediaId: String) {
        metadataLoader.onSettledPage(
            mediaId = mediaId,
            hasLocalOverwriteFailure = { it in _uiState.value.localOverwriteFailedIds },
        )
    }

    fun markMotionFailed(mediaId: String) {
        _uiState.update { current ->
            if (mediaId in current.failedMotionIds) {
                current
            } else {
                current.copy(failedMotionIds = (current.failedMotionIds + mediaId).toPersistentSet())
            }
        }
    }

    fun retryActiveItemIfNeeded() {
        val state = _uiState.value
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return
        if (item.isVideo && item.id in state.videoErrorById) {
            videoStateCoordinator.retryPlayback(item.id)
        }
        val cloudId = item.cloudId ?: return
        val hasFreshDetails = state.detailsById[item.id]?.cloudId == cloudId &&
            item.id !in state.failedDetailsIds
        if (!hasFreshDetails && !metadataLoader.isActiveInfoLoading) {
            metadataLoader.loadActiveItemInfo(item)
        }
        if (item.localContentUri == null || item.id in state.localOverwriteFailedIds) {
            metadataLoader.requestFullRes(item)
        }
        if (item.id in state.localOverwriteFailedIds) {
            rotationCoordinator.retryLocalOverwriteIfPermitted(item)
        }
    }

    fun requestFullRes(item: TimelineMediaProjection) = metadataLoader.requestFullRes(item)

    suspend fun shareIntent(): Intent? {
        val state = _uiState.value
        if (state.isSharing) return null
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return null
        val preferCloud = item.id in state.localOverwriteFailedIds
        _uiState.update { it.copy(isSharing = true) }
        return try {
            mediaFileSharer.shareIntent(
                item = item,
                details = state.activeDetails,
                localInfo = state.activeLocalInfo,
                preferCloud = preferCloud,
            )
        } finally {
            _uiState.update { it.copy(isSharing = false) }
        }
    }

    suspend fun copyToClipboard(): Boolean {
        val state = _uiState.value
        if (state.isCopying) return false
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return false
        val preferCloud = item.id in state.localOverwriteFailedIds
        _uiState.update { it.copy(isCopying = true) }
        return try {
            mediaFileSharer.copyToClipboard(
                item = item,
                details = state.activeDetails,
                localInfo = state.activeLocalInfo,
                preferCloud = preferCloud,
            )
        } finally {
            _uiState.update { it.copy(isCopying = false) }
        }
    }

    suspend fun wallpaperIntent(): Intent? {
        val state = _uiState.value
        if (state.isSettingWallpaper) return null
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return null
        if (!MediaMutationPolicy.isWallpaperVisible(item, state.activeDetails)) return null
        val preferCloud = item.id in state.localOverwriteFailedIds
        _uiState.update { it.copy(isSettingWallpaper = true) }
        return try {
            mediaFileSharer.wallpaperIntent(
                item = item,
                details = state.activeDetails,
                localInfo = state.activeLocalInfo,
                preferCloud = preferCloud,
            )
        } finally {
            _uiState.update { it.copy(isSettingWallpaper = false) }
        }
    }

    fun toggleChrome() {
        hasUserToggledChrome = true
        _uiState.update { it.copy(isChromeVisible = !it.isChromeVisible) }
    }

    fun isUnmeteredWithoutDataSaver(): Boolean = videoStateCoordinator.isUnmeteredWithoutDataSaver()

    fun toggleVideoMute() = videoStateCoordinator.toggleMute()

    fun toggleVideoLoop() = videoStateCoordinator.toggleLoop()

    fun setVideoPlaybackSpeed(speed: Float) = videoStateCoordinator.setPlaybackSpeed(speed)

    fun selectVideoQuality(mediaId: String, quality: VideoQuality) = videoStateCoordinator.selectQuality(mediaId, quality)

    fun onLocalVideoFailed(mediaId: String) = videoStateCoordinator.onLocalVideoFailed(mediaId)

    fun onCloudVideoFallbackTo480p(mediaId: String) = videoStateCoordinator.onCloudFallbackTo480p(mediaId)

    fun onCloudVideoError(mediaId: String, reason: VideoUnavailableReason) = videoStateCoordinator.onCloudError(mediaId, reason)

    fun retryVideoPlayback(mediaId: String) = videoStateCoordinator.retryPlayback(mediaId)

    fun rotateActiveItem() = rotationCoordinator.rotateActiveItem()

    fun cancelPendingRotation(mediaId: String) = rotationCoordinator.cancelPendingRotation(mediaId)

    suspend fun deleteActiveItem(mode: DeleteMode): Result<DeleteMediaUseCase.Outcome>? {
        val useCase = deleteMediaUseCase ?: return null
        val item = _uiState.value.items.firstOrNull { it.id == _uiState.value.activeMediaId } ?: return null
        item.localContentUri?.let { uri -> motionPhotoCache?.evict(uri) }
        return useCase.delete(listOf(item.id), mode)
    }

    suspend fun restoreActiveItem(): Result<Unit>? = mutateActiveBinItem { cloudIds ->
        binRepository?.restore(cloudIds)
    }

    suspend fun hardDeleteActiveItem(): Result<Unit>? = mutateActiveBinItem { cloudIds ->
        binRepository?.hardDelete(cloudIds)
    }

    private suspend fun mutateActiveBinItem(
        block: suspend (List<String>) -> Result<Unit>?,
    ): Result<Unit>? {
        if (!isBinMode) return null
        val state = _uiState.value
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return null
        val cloudId = item.cloudId ?: return null
        if (item.id in state.mutatingIds) return null
        setLocalMutating(item.id, true)
        return try {
            block(listOf(cloudId))
        } finally {
            setLocalMutating(item.id, false)
        }
    }

    fun flushPendingRotation() = rotationCoordinator.flushPendingRotation()

    fun retryLocalOverwrite(mediaId: String) = rotationCoordinator.retryLocalOverwrite(mediaId)

    fun reprocessActiveItem() = rotationCoordinator.reprocessActiveItem()

    /** Manual "Back up" from the viewer; no-op for items that are not a local-only row. */
    fun backUpActiveItem() {
        val useCase = enqueueBackupUseCase ?: return
        val state = _uiState.value
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return
        if (!MediaMutationPolicy.isBackUpVisible(item, item.id in state.queuedOrActiveIds)) return
        viewModelScope.launch { useCase.enqueueManual(listOf(item.id)) }
    }

    fun openDateTimeEditor(mediaId: String? = null, focusTimezone: Boolean = false) = dateTimeCoordinator.openEditor(mediaId = mediaId, focusTimezone = focusTimezone)

    fun dismissDateTimeEditor() = dateTimeCoordinator.dismissEditor()

    fun saveDateTimeEdit(editedDateTime: LocalDateTime, editedOffsetSeconds: Int?) = dateTimeCoordinator.saveEdit(
        editedDateTime = editedDateTime,
        editedOffsetSeconds = editedOffsetSeconds,
    )

    fun openLocationEditor(mediaId: String? = null) = locationCoordinator.openEditor(mediaId)

    fun dismissLocationEditor() = locationCoordinator.dismissEditor()

    fun saveLocationEdit(latitude: Double?, longitude: Double?) = locationCoordinator.saveEdit(latitude, longitude)

    fun onLocationPermissionGranted() = metadataLoader.reloadActiveItemInfo()

    fun openCaptionEditor(mediaId: String? = null) = captionCoordinator.openEditor(mediaId)

    fun dismissCaptionEditor() = captionCoordinator.dismissEditor()

    fun saveCaptionEdit(editedCaption: String?) = captionCoordinator.saveEdit(editedCaption)

    override fun onCleared() {
        rotationCoordinator.flushPendingRotation()
    }
}
