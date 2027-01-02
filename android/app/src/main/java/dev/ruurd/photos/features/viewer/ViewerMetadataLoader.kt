package dev.ruurd.photos.features.viewer

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.data.datasource.local.LocalMediaInfoSource
import dev.ruurd.photos.domain.model.FullResEligibility
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.features.viewer.components.LocalMotionPhotoReaderSource
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads `/item` metadata, local EXIF/MediaStore fallbacks, and full-res originals for the active
 * viewer item and its immediate neighbors, keeping in-memory maps trimmed to the current window.
 */
internal class ViewerMetadataLoader(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<MediaViewerUiState>,
    private val mediaRepository: MediaRepository,
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val fullResFileCache: FullResFileStore,
    private val localMediaInfoReader: LocalMediaInfoSource,
    private val dispatchers: AppDispatchers,
    private val localMotionPhotoReader: LocalMotionPhotoReaderSource? = null,
) {
    private var currentItemInfoJob: Job? = null
    private var settleJob: Job? = null
    private val fullResJobs = ConcurrentHashMap<String, Job>()
    private val motionProbeJobs = ConcurrentHashMap<String, Job>()
    private var settledMediaId: String? = null

    /** Per-item probe identity (`uri#imageRevision`); a changed key re-probes, an equal one skips. */
    private val motionProbeKeys = ConcurrentHashMap<String, String>()

    val isActiveInfoLoading: Boolean
        get() = currentItemInfoJob?.isActive == true

    fun loadActiveItemInfo(item: TimelineMediaProjection) {
        currentItemInfoJob?.cancel()
        currentItemInfoJob = scope.launch {
            loadInfoForItem(item)
        }
    }

    /** Re-reads the active item's info; used after `ACCESS_MEDIA_LOCATION` is granted. */
    fun reloadActiveItemInfo() {
        val state = uiState.value
        val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return
        loadActiveItemInfo(item)
    }

    fun onPageSwitched(newActiveItem: TimelineMediaProjection?) {
        cancelFullResExcept(newActiveItem?.cloudId)
        // Start/join active item fetch before cancelling settleJob so an already-in-flight
        // neighbor prefetch for this item is reused instead of aborted and restarted.
        newActiveItem?.let(::loadActiveItemInfo)
        settleJob?.cancel()
        settleJob = null
    }

    /** Stops background settle prefetches and full-res downloads while the viewer is unmounted. */
    fun cancelNonEssentialWork() {
        settleJob?.cancel()
        settleJob = null
        currentItemInfoJob?.cancel()
        currentItemInfoJob = null
        cancelFullResExcept(activeCloudId = null)
        val probeIterator = motionProbeJobs.entries.iterator()
        while (probeIterator.hasNext()) {
            probeIterator.next().value.cancel()
            probeIterator.remove()
        }
        uiState.update { current ->
            if (current.loadingDetailsIds.isEmpty()) {
                current
            } else {
                current.copy(loadingDetailsIds = persistentSetOf())
            }
        }
    }

    /** Drops details evicted from [mediaDetailsRepository] while this viewer was suspended. */
    fun evictStaleDetails(mediaDetailsRepository: MediaDetailsRepository) {
        var activeToReload: TimelineMediaProjection? = null
        uiState.update { current ->
            val staleIds = current.detailsById.entries
                .filter { (_, details) -> mediaDetailsRepository.peek(details.cloudId) == null }
                .map { it.key }
                .toSet()
            if (staleIds.isEmpty()) return@update current
            if (current.activeMediaId in staleIds) {
                activeToReload = current.items.firstOrNull { it.id == current.activeMediaId }
            }
            current.copy(
                detailsById = current.detailsById.filterKeys { it !in staleIds }.toPersistentMap(),
                loadingDetailsIds = current.loadingDetailsIds.filter { it !in staleIds }.toPersistentSet(),
                failedDetailsIds = current.failedDetailsIds.filter { it !in staleIds }.toPersistentSet(),
            )
        }
        activeToReload?.let(::loadActiveItemInfo)
    }

    fun onSettledPage(
        mediaId: String,
        hasLocalOverwriteFailure: (String) -> Boolean,
    ) {
        settledMediaId = mediaId
        settleJob?.cancel()
        settleJob = scope.launch {
            val item = uiState.value.items.firstOrNull { it.id == mediaId } ?: return@launch

            if (currentItemInfoJob?.isActive != true) {
                loadActiveItemInfo(item)
            }
            if (item.localContentUri == null || hasLocalOverwriteFailure(item.id)) {
                requestFullRes(item)
            }
            probeMotion(item)
            prefetchNeighbors(mediaId)
            trimWindowCaches(mediaId)
        }
    }

    /**
     * In-place mutations replaced the file: drop the probed result and cached-range bookkeeping so
     * the next probe (or the settled page right now) reads the new file's XMP.
     */
    fun onImageRevisionBump(mediaIds: Set<String>) {
        invalidateMotionProbes(mediaIds)
        val settledId = settledMediaId ?: return
        if (settledId !in mediaIds) return
        uiState.value.items.firstOrNull { it.id == settledId }?.let(::probeMotion)
    }

    fun invalidateMotionProbes(mediaIds: Set<String>) {
        if (mediaIds.isEmpty()) return
        mediaIds.forEach(motionProbeKeys::remove)
        uiState.update { current ->
            if (current.motionVideosById.keys.none { it in mediaIds }) {
                current
            } else {
                current.copy(
                    motionVideosById = current.motionVideosById.filterKeys { it !in mediaIds }.toPersistentMap(),
                )
            }
        }
    }

    /** Reads the settled/neighbor item's XMP on IO and publishes the motion range (or null). */
    private fun probeMotion(item: TimelineMediaProjection) {
        val reader = localMotionPhotoReader ?: return
        if (item.isVideo) return
        val uri = item.localContentUri ?: return
        val revision = uiState.value.imageRevisionById[item.id] ?: 0
        val probeKey = "$uri#$revision"
        if (motionProbeKeys[item.id] == probeKey) return
        motionProbeKeys[item.id] = probeKey
        motionProbeJobs.remove(item.id)?.cancel()
        lateinit var launched: Job
        launched = scope.launch(dispatchers.io) {
            try {
                val video = reader.read(uri)
                uiState.update { current ->
                    // A newer probe (or a vanished item) supersedes this result.
                    if (motionProbeKeys[item.id] != probeKey || current.items.none { it.id == item.id }) {
                        current
                    } else {
                        current.copy(motionVideosById = (current.motionVideosById + (item.id to video)).toPersistentMap())
                    }
                }
            } catch (e: CancellationException) {
                motionProbeKeys.remove(item.id, probeKey)
                throw e
            } finally {
                motionProbeJobs.remove(item.id, launched)
            }
        }
        motionProbeJobs[item.id] = launched
    }

    fun requestFullRes(item: TimelineMediaProjection) {
        val cloudId = item.cloudId ?: return
        if (item.isVideo || uiState.value.fullResFiles.containsKey(item.id)) return
        if (fullResJobs.containsKey(cloudId)) return

        lateinit var launched: Job
        launched = scope.launch(dispatchers.io) {
            try {
                val details = mediaDetailsRepository.get(cloudId) ?: return@launch
                val eligible = FullResEligibility.shouldFetchFullRes(
                    isVideo = details.isVideo,
                    mimeType = details.mimeType,
                    missingSince = details.missingSince,
                )
                if (!eligible) return@launch
                val file = fullResFileCache.get(cloudId, details.fileName) ?: return@launch
                uiState.update { state ->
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

    fun invalidateCloudIds(changedCloudIds: Set<String>) {
        if (changedCloudIds.isEmpty()) return
        var activeToReload: TimelineMediaProjection? = null

        uiState.update { current ->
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
            // Keep the active item's details visible until loadActiveItemInfo replaces them so
            // in-place edits (e.g. caption/date saves) never collapse the Info panel mid-refetch.
            val evictNow = if (activeToReload != null) {
                affectedIds - current.activeMediaId
            } else {
                affectedIds
            }
            current.copy(
                detailsById = current.detailsById.filterKeys { it !in evictNow }.toPersistentMap(),
                loadingDetailsIds = current.loadingDetailsIds.filter { it !in affectedIds }.toPersistentSet(),
                failedDetailsIds = current.failedDetailsIds.filter { it !in affectedIds }.toPersistentSet(),
            )
        }

        activeToReload?.let(::loadActiveItemInfo)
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
        uiState.update { current ->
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
        uiState.update { current ->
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
        val entity = mediaRepository.getById(item.id)
        if (entity != null) {
            return LocalMediaInfo(
                sizeBytes = entity.sizeBytes.takeIf { it > 0L },
                durationMs = entity.durationMs?.toLong(),
                dateTakenMs = entity.sortTimestamp.takeIf { it > 0L },
            )
        }
        val fallbackDateTakenMs = item.sortTimestamp.takeIf { it > 0L }
        val fallbackDurationMs = item.durationMs?.toLong()
        if (fallbackDateTakenMs == null && fallbackDurationMs == null) return null
        return LocalMediaInfo(
            durationMs = fallbackDurationMs,
            dateTakenMs = fallbackDateTakenMs,
        )
    }

    private suspend fun prefetchNeighbors(mediaId: String) {
        val items = uiState.value.items
        val index = items.indexOfFirst { it.id == mediaId }
        if (index < 0) return
        coroutineScope {
            listOf(index - 1, index + 1)
                .filter { it in items.indices }
                .forEach { neighborIdx ->
                    val neighbor = items[neighborIdx]
                    launch {
                        loadInfoForItem(neighbor)
                        probeMotion(neighbor)
                    }
                }
        }
    }

    /** Keeps in-memory info/file maps bounded around the settled page; disk files stay cached. */
    private fun trimWindowCaches(mediaId: String) {
        val items = uiState.value.items
        val index = items.indexOfFirst { it.id == mediaId }
        if (index < 0) return
        val fullResKeep = ((index - 1)..(index + 1)).mapNotNull { items.getOrNull(it)?.id }.toSet()
        val infoKeep = ((index - 2)..(index + 2)).mapNotNull { items.getOrNull(it)?.id }.toSet()
        // Probe keys leave with the window so a re-settle re-probes instead of trusting a trimmed entry.
        for (staleId in motionProbeKeys.keys.toList()) {
            if (staleId !in infoKeep) motionProbeKeys.remove(staleId)
        }
        uiState.update { current ->
            val nextMotionVideos = if (current.motionVideosById.keys.all { it in infoKeep }) {
                current.motionVideosById
            } else {
                current.motionVideosById.filterKeys { it in infoKeep }.toPersistentMap()
            }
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
            current.copy(
                fullResFiles = nextFullRes,
                detailsById = nextDetails,
                localInfoById = nextLocalInfo,
                motionVideosById = nextMotionVideos,
                loadingDetailsIds = current.loadingDetailsIds.filter { it in infoKeep }.toPersistentSet(),
                failedDetailsIds = current.failedDetailsIds.filter { it in infoKeep }.toPersistentSet(),
                transientVideoQualityById = current.transientVideoQualityById
                    .filterKeys { it in infoKeep }
                    .toPersistentMap(),
                localVideoFallbackIds = current.localVideoFallbackIds.filter { it in infoKeep }.toPersistentSet(),
                videoUnavailableOriginalIds = current.videoUnavailableOriginalIds
                    .filter { it in infoKeep }
                    .toPersistentSet(),
                videoErrorById = current.videoErrorById.filterKeys { it in infoKeep }.toPersistentMap(),
            )
        }
    }
}
