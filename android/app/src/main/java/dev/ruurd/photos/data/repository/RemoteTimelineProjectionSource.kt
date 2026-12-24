package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.CloudItemsChange
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.database.entity.toTimelineProjection
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * Screen-owned [TimelineProjectionSource] for remote collection screens (Cameras, Bin, People,
 * Search, Map, Places, Explore). Backed by a mutable projection updated by the collection's
 * ViewModel and kept synchronized off the main thread with [MediaRefreshCoordinator] deletions,
 * upserts, `CLOUD_ONLY` redirects, and in-place `SYNCED` rotations.
 */
class RemoteTimelineProjectionSource(
    private val mediaRepository: MediaRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
    @Volatile
    private var groupingMode: TimelineGroupingMode = TimelineGroupingMode.FLAT,
    private val linkLocalCopies: Boolean = true,
    private val removeOnCloudDelete: Boolean = true,
    private val hydrator: RemoteMediaHydrator = RemoteMediaHydrator(mediaRepository, dispatchers),
) : TimelineProjectionSource {

    private val _state = MutableStateFlow<TimelineProjectionState>(TimelineProjectionState.Loading)
    override val state: StateFlow<TimelineProjectionState> = _state.asStateFlow()

    private val hydrateEpoch = AtomicLong(0L)
    private val stateEpoch = AtomicLong(0L)
    private val stateLock = Any()
    private val mutationMutex = Mutex()
    private var observerJob: Job? = null

    init {
        ensureStarted()
    }

    override fun ensureStarted() {
        if (observerJob?.isActive == true) return
        observerJob = scope.launch(dispatchers.default) {
            launch {
                mediaRefreshCoordinator.cloudItemsChanges.collect { change ->
                    handleCloudItemsChange(change)
                }
            }
            launch {
                mediaRefreshCoordinator.redirectedMediaIds.collect { (oldId, newId) ->
                    handleRedirect(oldId = oldId, newId = newId)
                }
            }
            launch {
                mediaRefreshCoordinator.localCopiesRemoved.collect { cloudIds ->
                    handleLocalCopiesRemoved(cloudIds)
                }
            }
        }
    }

    fun setLoading() {
        synchronized(stateLock) {
            hydrateEpoch.incrementAndGet()
            stateEpoch.incrementAndGet()
            _state.value = TimelineProjectionState.Loading
        }
    }

    fun currentHydrateToken(): Long = hydrateEpoch.get()

    suspend fun setGroupingMode(mode: TimelineGroupingMode) {
        mutationMutex.withLock {
            if (groupingMode == mode) return
            groupingMode = mode
            val current = _state.value as? TimelineProjectionState.Loaded ?: return
            synchronized(stateLock) {
                stateEpoch.incrementAndGet()
                _state.value = TimelineProjectionState.Loaded(
                    items = finalizeItems(current.items),
                    groupingMode = mode,
                )
            }
        }
    }

    fun setItems(items: ImmutableList<TimelineMediaProjection>) {
        synchronized(stateLock) {
            hydrateEpoch.incrementAndGet()
            stateEpoch.incrementAndGet()
            _state.value = TimelineProjectionState.Loaded(items, groupingMode)
        }
    }

    suspend fun hydrateAndSet(items: List<SimpleTimelineItem>) {
        val token = hydrateEpoch.incrementAndGet()
        val mode = groupingMode
        val hydrated = hydrator.hydrate(
            items = items,
            groupingMode = mode,
            linkLocalCopies = linkLocalCopies,
        )
        mutationMutex.withLock {
            synchronized(stateLock) {
                if (hydrateEpoch.get() == token) {
                    stateEpoch.incrementAndGet()
                    val resolvedMode = groupingMode
                    val finalized = if (resolvedMode == mode) hydrated else finalizeItems(hydrated)
                    _state.value = TimelineProjectionState.Loaded(finalized, resolvedMode)
                }
            }
        }
    }

    suspend fun appendHydratedPage(
        newItems: List<TimelineMediaProjection>,
        expectedToken: Long,
    ): Boolean {
        if (newItems.isEmpty()) return false
        mutationMutex.withLock {
            synchronized(stateLock) {
                if (hydrateEpoch.get() != expectedToken) return false
                val current = _state.value as? TimelineProjectionState.Loaded ?: return false
                val combined = ArrayList<TimelineMediaProjection>(current.items.size + newItems.size)
                combined.addAll(current.items)
                combined.addAll(newItems)
                val resolvedMode = groupingMode
                stateEpoch.incrementAndGet()
                _state.value = TimelineProjectionState.Loaded(
                    items = finalizeItems(combined),
                    groupingMode = resolvedMode,
                )
                return true
            }
        }
    }

    suspend fun hydrateAndSetSeeds(items: List<RemoteMediaSeed>) {
        val token = hydrateEpoch.incrementAndGet()
        val mode = groupingMode
        val hydrated = hydrator.hydrateSeeds(
            items = items,
            groupingMode = mode,
            linkLocalCopies = linkLocalCopies,
        )
        mutationMutex.withLock {
            synchronized(stateLock) {
                if (hydrateEpoch.get() == token) {
                    stateEpoch.incrementAndGet()
                    val resolvedMode = groupingMode
                    val finalized = if (resolvedMode == mode) hydrated else finalizeItems(hydrated)
                    _state.value = TimelineProjectionState.Loaded(finalized, resolvedMode)
                }
            }
        }
    }

    private suspend fun handleCloudItemsChange(change: CloudItemsChange) {
        if (change.isEmpty) return
        mutationMutex.withLock {
            val epoch = stateEpoch.get()
            val current = _state.value as? TimelineProjectionState.Loaded ?: return
            val existingItems = current.items
            if (existingItems.isEmpty()) return

            var working: List<TimelineMediaProjection> = existingItems
            var modified = false

            if (removeOnCloudDelete && change.deleted.isNotEmpty()) {
                val filtered = working.filter { item -> item.cloudId !in change.deleted }
                if (filtered.size != working.size) {
                    working = filtered
                    modified = true
                }
            }

            if (linkLocalCopies && change.upserted.isNotEmpty() && working.isNotEmpty()) {
                val targetCloudIds = expandWithRedirects(change.upserted)
                val refreshed = refreshCloudIdsFromRoom(working, targetCloudIds)
                if (refreshed != null) {
                    working = refreshed
                    modified = true
                }
            }

            if (modified) {
                synchronized(stateLock) {
                    if (stateEpoch.get() == epoch) {
                        val mode = groupingMode
                        _state.value = TimelineProjectionState.Loaded(finalizeItems(working), mode)
                    }
                }
            }
        }
    }

    private suspend fun handleLocalCopiesRemoved(cloudIds: Set<String>) {
        if (!linkLocalCopies || cloudIds.isEmpty()) return
        mutationMutex.withLock {
            val epoch = stateEpoch.get()
            val current = _state.value as? TimelineProjectionState.Loaded ?: return
            if (current.items.isEmpty()) return
            val targetCloudIds = expandWithRedirects(cloudIds)
            val refreshed = refreshCloudIdsFromRoom(current.items, targetCloudIds) ?: return
            synchronized(stateLock) {
                if (stateEpoch.get() == epoch) {
                    val mode = groupingMode
                    _state.value = TimelineProjectionState.Loaded(finalizeItems(refreshed), mode)
                }
            }
        }
    }

    private fun expandWithRedirects(cloudIds: Set<String>): Set<String> = HashSet<String>(cloudIds.size * 2).apply {
        addAll(cloudIds)
        for (oldCloudId in cloudIds) {
            mediaRefreshCoordinator.resolveRedirect("cloud_$oldCloudId")
                ?.removePrefix("cloud_")
                ?.takeIf { it.isNotEmpty() }
                ?.let(::add)
        }
    }

    private suspend fun refreshCloudIdsFromRoom(
        existingItems: List<TimelineMediaProjection>,
        targetCloudIds: Set<String>,
    ): List<TimelineMediaProjection>? {
        val affected = existingItems.filter { item -> item.cloudId in targetCloudIds }
        if (affected.isEmpty()) return null
        val cloudIdsToFetch = affected.mapNotNullTo(LinkedHashSet()) { it.cloudId }.toList()
        val rowsByCloud = if (cloudIdsToFetch.isNotEmpty()) {
            withContext(dispatchers.io) {
                mediaRepository.getAllByCloudIds(cloudIdsToFetch)
            }
        } else {
            emptyList()
        }
        val preferredByCloudId = hydrator.indexPreferredByCloudId(rowsByCloud)

        // Only fall back to ID lookup for rows whose cloudId changed in Room (e.g. in-place
        // SYNCED rotation) instead of issuing a second full-batch SQLite query on every sync.
        val missingIds = affected.mapNotNullTo(LinkedHashSet()) { item ->
            if (item.cloudId?.let(preferredByCloudId::get) == null) item.id else null
        }.toList()
        val byIdMap = if (missingIds.isNotEmpty()) {
            withContext(dispatchers.io) {
                mediaRepository.getByIds(missingIds)
            }.associateBy { it.id }
        } else {
            emptyMap()
        }

        var anyUpsertApplied = false
        val refreshed = existingItems.map { item ->
            if (item.cloudId !in targetCloudIds) {
                item
            } else {
                val entity = item.cloudId?.let(preferredByCloudId::get)
                    ?: byIdMap[item.id]?.takeIf { it.cloudId != null }
                val replacement = entity?.toTimelineProjection()
                if (replacement != null && replacement != item) {
                    anyUpsertApplied = true
                    replacement
                } else {
                    item
                }
            }
        }
        return if (anyUpsertApplied) refreshed else null
    }

    private suspend fun handleRedirect(oldId: String, newId: String) {
        if (oldId == newId) return
        mutationMutex.withLock {
            val epoch = stateEpoch.get()
            val current = _state.value as? TimelineProjectionState.Loaded ?: return
            val existingItems = current.items
            if (existingItems.none { it.id == oldId || it.id == newId }) return

            val newCloudId = newId.removePrefix("cloud_").takeIf { newId.startsWith("cloud_") }
            val resolvedEntity = if (linkLocalCopies) {
                val (cloudRows, idRow) = withContext(dispatchers.io) {
                    val byCloud = if (newCloudId != null) {
                        mediaRepository.getAllByCloudIds(listOf(newCloudId))
                    } else {
                        emptyList()
                    }
                    val byId = mediaRepository.getById(newId)
                    byCloud to byId
                }
                val preferred = if (newCloudId != null) {
                    hydrator.indexPreferredByCloudId(cloudRows)[newCloudId]
                } else {
                    null
                }
                preferred ?: idRow
            } else {
                null
            }

            val updated = existingItems.map { item ->
                if (item.id != oldId && item.id != newId) {
                    item
                } else {
                    resolvedEntity?.toTimelineProjection() ?: item.copy(
                        id = newId,
                        cloudId = newCloudId ?: item.cloudId,
                        hasThumbnails = false,
                    )
                }
            }

            if (updated != existingItems) {
                synchronized(stateLock) {
                    if (stateEpoch.get() == epoch) {
                        val mode = groupingMode
                        _state.value = TimelineProjectionState.Loaded(finalizeItems(updated), mode)
                    }
                }
            }
        }
    }

    private fun finalizeItems(items: List<TimelineMediaProjection>): ImmutableList<TimelineMediaProjection> {
        val deduped = if (items.size <= 1) {
            items
        } else {
            val seen = HashSet<String>((items.size * 4) / 3 + 1)
            items.filter { seen.add(it.cloudId ?: it.id) }
        }
        return when (groupingMode) {
            TimelineGroupingMode.FLAT -> deduped.toImmutableList()
            TimelineGroupingMode.BY_MONTH -> hydrator.sortByMonth(deduped)
        }
    }
}
