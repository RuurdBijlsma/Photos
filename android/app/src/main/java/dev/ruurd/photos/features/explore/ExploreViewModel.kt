package dev.ruurd.photos.features.explore

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.data.repository.RemoteTimelineProjectionSource
import dev.ruurd.photos.domain.model.ExploreHistograms
import dev.ruurd.photos.domain.model.ExploreMediaItem
import dev.ruurd.photos.domain.model.ExploreSortField
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.toRemoteMediaSeed
import dev.ruurd.photos.domain.repository.ExploreRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException

@Immutable
data class ExploreProjectionRef(
    val projectionId: String,
    val localContentUri: String? = null,
)

@Immutable
data class ExploreUiState(
    val histograms: ExploreHistograms? = null,
    val isHistogramsLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val histogramsErrorMessage: String? = null,
    val sortField: ExploreSortField = ExploreSortField.DATE,
    val sortDirection: SortDirection = ExploreSortField.DATE.defaultDirection,
    val tableItems: ImmutableList<ExploreMediaItem> = persistentListOf(),
    val tableTotal: Long = 0L,
    val isTableLoading: Boolean = false,
    val isTableLoadingMore: Boolean = false,
    val hasMoreTableItems: Boolean = false,
    val hasLoadedTableOnce: Boolean = false,
    val tableErrorMessage: String? = null,
    val projectionRefsByCloudId: ImmutableMap<String, ExploreProjectionRef> = persistentMapOf(),
    val serverUrl: String = "",
    val isOnline: Boolean = true,
)

private data class ExploreTableMeta(
    val sortField: ExploreSortField = ExploreSortField.DATE,
    val sortDirection: SortDirection = ExploreSortField.DATE.defaultDirection,
    val items: ImmutableList<ExploreMediaItem> = persistentListOf(),
    val total: Long = 0L,
    val hasMore: Boolean = false,
    val hasLoadedOnce: Boolean = false,
)

private data class HistogramsSlice(
    val histograms: ExploreHistograms?,
    val isLoading: Boolean,
    val isRefreshing: Boolean,
    val errorMessage: String?,
)

private data class TableSlice(
    val meta: ExploreTableMeta,
    val isLoading: Boolean,
    val isLoadingMore: Boolean,
    val isRefreshing: Boolean,
    val errorMessage: String?,
)

/**
 * Session-scoped Explore state shared across tab switches and cleared on sign-out.
 * Intentionally performs no network calls in [init] so cold start is unaffected.
 */
class ExploreViewModel(
    private val exploreRepository: ExploreRepository,
    mediaRepository: MediaRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val remoteMediaHydrator: RemoteMediaHydrator,
    private val dispatchers: AppDispatchers,
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    serverUrlFlow: StateFlow<String> = MutableStateFlow(""),
    private val pageSize: Int = ExploreRepository.DEFAULT_EXPLORE_TABLE_LIMIT,
) : ViewModel() {

    /**
     * Screen-owned `FLAT` projection source keeping `ViewerSource.Explore` strictly aligned with
     * the active metric sort order while linking `SYNCED` local copies and tracking deletions /
     * redirects from [MediaRefreshCoordinator].
     */
    val projectionSource: RemoteTimelineProjectionSource = RemoteTimelineProjectionSource(
        mediaRepository = mediaRepository,
        mediaRefreshCoordinator = mediaRefreshCoordinator,
        scope = viewModelScope,
        dispatchers = dispatchers,
        groupingMode = TimelineGroupingMode.FLAT,
        linkLocalCopies = true,
        removeOnCloudDelete = true,
        hydrator = remoteMediaHydrator,
    )

    private val isHistogramsLoadingState = MutableStateFlow(false)
    private val isHistogramsRefreshingState = MutableStateFlow(false)
    private val histogramsErrorState = MutableStateFlow<String?>(null)

    private val tableMetaState = MutableStateFlow(ExploreTableMeta())
    private val isTableLoadingState = MutableStateFlow(false)
    private val isTableLoadingMoreState = MutableStateFlow(false)
    private val isTableRefreshingState = MutableStateFlow(false)
    private val tableErrorState = MutableStateFlow<String?>(null)
    private val projectionRefsState =
        MutableStateFlow<ImmutableMap<String, ExploreProjectionRef>>(persistentMapOf())

    private val isUiActive = MutableStateFlow(false)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var hasOpened = false
    private var hasLoadedHistogramsOnce = false
    private var histogramsDirty = false
    private var refreshPending = false
    private var pendingForce = false
    private var pendingUserTriggered = false

    private var tableDirty = false
    private var nextOffset = 0
    private var requestGeneration = 0L
    private var pendingSortRollback: SortRollback? = null
    private var tableLoadJob: Job? = null

    private val uiSharingStarted = SharingStarted { subscriptionCount ->
        channelFlow {
            launch {
                subscriptionCount.collect { count -> isUiActive.value = count > 0 }
            }
            SharingStarted.WhileSubscribed(5_000)
                .command(subscriptionCount)
                .collect(::send)
        }
    }

    private val histogramsSliceFlow = combine(
        exploreRepository.histograms,
        isHistogramsLoadingState,
        isHistogramsRefreshingState,
        histogramsErrorState,
        ::HistogramsSlice,
    )

    private val tableSliceFlow = combine(
        tableMetaState,
        isTableLoadingState,
        isTableLoadingMoreState,
        isTableRefreshingState,
        tableErrorState,
        ::TableSlice,
    )

    val uiState: StateFlow<ExploreUiState> = combine(
        histogramsSliceFlow,
        tableSliceFlow,
        projectionRefsState,
        serverUrlFlow,
        isOnlineFlow,
    ) { histogramsSlice, tableSlice, projectionRefs, serverUrl, isOnline ->
        ExploreUiState(
            histograms = histogramsSlice.histograms,
            isHistogramsLoading = histogramsSlice.isLoading,
            isRefreshing = histogramsSlice.isRefreshing || tableSlice.isRefreshing,
            histogramsErrorMessage = histogramsSlice.errorMessage,
            sortField = tableSlice.meta.sortField,
            sortDirection = tableSlice.meta.sortDirection,
            tableItems = tableSlice.meta.items,
            tableTotal = tableSlice.meta.total,
            isTableLoading = tableSlice.isLoading,
            isTableLoadingMore = tableSlice.isLoadingMore,
            hasMoreTableItems = tableSlice.meta.hasMore,
            hasLoadedTableOnce = tableSlice.meta.hasLoadedOnce,
            tableErrorMessage = tableSlice.errorMessage,
            projectionRefsByCloudId = projectionRefs,
            serverUrl = serverUrl,
            isOnline = isOnline,
        )
    }.stateIn(
        scope = viewModelScope,
        started = uiSharingStarted,
        initialValue = ExploreUiState(
            histograms = exploreRepository.histograms.value,
            serverUrl = serverUrlFlow.value,
            isOnline = isOnlineFlow.value,
        ),
    )

    init {
        viewModelScope.launch(dispatchers.default) {
            projectionSource.state.collect { projState ->
                if (projState is TimelineProjectionState.Loaded) {
                    val refs = buildMap<String, ExploreProjectionRef>(projState.items.size) {
                        for (item in projState.items) {
                            val cid = item.cloudId ?: continue
                            put(cid, ExploreProjectionRef(item.id, item.localContentUri))
                        }
                    }.toImmutableMap()
                    projectionRefsState.value = refs
                }
            }
        }

        viewModelScope.launch {
            mediaRefreshCoordinator.cloudItemsChanges.collect { change ->
                if (change.isEmpty) return@collect
                histogramsDirty = true
                tableDirty = true
                if (change.deleted.isNotEmpty()) {
                    pruneDeletedTableItems(change.deleted)
                }
            }
        }

        viewModelScope.launch {
            mediaRefreshCoordinator.redirectedMediaIds.collect { (oldMediaId, newMediaId) ->
                if (!oldMediaId.startsWith(CLOUD_ID_PREFIX) ||
                    !newMediaId.startsWith(CLOUD_ID_PREFIX)
                ) {
                    return@collect
                }
                val oldId = oldMediaId.removePrefix(CLOUD_ID_PREFIX)
                val newId = newMediaId.removePrefix(CLOUD_ID_PREFIX)
                if (oldId.isEmpty() || newId.isEmpty() || oldId == newId) return@collect
                rewriteRedirectedTableItem(oldId = oldId, newId = newId)
            }
        }

        viewModelScope.launch {
            isOnlineFlow.collect { online ->
                if (!hasOpened) return@collect
                if (online) {
                    if (isUiActive.value) {
                        if (needsHistogramLoad() && !isHistogramsLoadingState.value) {
                            launchHistogramLoad(force = histogramsDirty, userTriggered = false)
                        }
                        if (needsTableLoad() && !isTableLoadingState.value && !isTableLoadingMoreState.value) {
                            launchTableFirstPage(
                                sortField = tableMetaState.value.sortField,
                                sortDirection = tableMetaState.value.sortDirection,
                                userTriggered = false,
                                clearOnLoading = tableMetaState.value.items.isEmpty(),
                            )
                        }
                    }
                } else {
                    if (exploreRepository.histograms.value == null) {
                        histogramsErrorState.value = OFFLINE_LOAD_MESSAGE
                    }
                    if (tableMetaState.value.items.isEmpty()) {
                        tableErrorState.value = TABLE_OFFLINE_LOAD_MESSAGE
                    }
                }
            }
        }
    }

    fun ensureLoaded() {
        hasOpened = true
        if (!isOnlineFlow.value) {
            if (exploreRepository.histograms.value == null) {
                histogramsErrorState.value = OFFLINE_LOAD_MESSAGE
            }
            if (tableMetaState.value.items.isEmpty()) {
                tableErrorState.value = TABLE_OFFLINE_LOAD_MESSAGE
            }
            return
        }
        if (!isHistogramsLoadingState.value && needsHistogramLoad()) {
            launchHistogramLoad(force = histogramsDirty, userTriggered = false)
        }
        if (!isTableLoadingState.value && !isTableLoadingMoreState.value && needsTableLoad()) {
            launchTableFirstPage(
                sortField = tableMetaState.value.sortField,
                sortDirection = tableMetaState.value.sortDirection,
                userTriggered = false,
                clearOnLoading = tableMetaState.value.items.isEmpty(),
            )
        }
    }

    fun onResume() {
        if (!hasOpened || !isOnlineFlow.value) return
        if (!isHistogramsLoadingState.value && needsHistogramLoad()) {
            launchHistogramLoad(force = histogramsDirty, userTriggered = false)
        }
        if (!isTableLoadingState.value && !isTableLoadingMoreState.value && needsTableLoad()) {
            launchTableFirstPage(
                sortField = tableMetaState.value.sortField,
                sortDirection = tableMetaState.value.sortDirection,
                userTriggered = false,
                clearOnLoading = tableMetaState.value.items.isEmpty(),
            )
        }
    }

    fun refresh() {
        hasOpened = true
        if (!isOnlineFlow.value) {
            if (exploreRepository.histograms.value == null) {
                histogramsErrorState.value = OFFLINE_LOAD_MESSAGE
            }
            if (tableMetaState.value.items.isEmpty()) {
                tableErrorState.value = TABLE_OFFLINE_LOAD_MESSAGE
            }
            if (exploreRepository.histograms.value != null || tableMetaState.value.items.isNotEmpty()) {
                _messages.tryEmit(OFFLINE_REFRESH_MESSAGE)
            }
            return
        }
        launchHistogramLoad(force = true, userTriggered = true)
        launchTableFirstPage(
            sortField = tableMetaState.value.sortField,
            sortDirection = tableMetaState.value.sortDirection,
            userTriggered = true,
            clearOnLoading = false,
        )
    }

    fun retryHistograms() {
        hasOpened = true
        if (!isOnlineFlow.value) {
            if (exploreRepository.histograms.value == null) {
                histogramsErrorState.value = OFFLINE_LOAD_MESSAGE
            } else {
                _messages.tryEmit(OFFLINE_REFRESH_MESSAGE)
            }
            return
        }
        launchHistogramLoad(force = histogramsDirty, userTriggered = true)
    }

    fun retryTable() {
        hasOpened = true
        if (!isOnlineFlow.value) {
            if (tableMetaState.value.items.isEmpty()) {
                tableErrorState.value = TABLE_OFFLINE_LOAD_MESSAGE
            } else {
                _messages.tryEmit(OFFLINE_REFRESH_MESSAGE)
            }
            return
        }
        launchTableFirstPage(
            sortField = tableMetaState.value.sortField,
            sortDirection = tableMetaState.value.sortDirection,
            userTriggered = tableMetaState.value.items.isNotEmpty(),
            clearOnLoading = tableMetaState.value.items.isEmpty(),
        )
    }

    fun onSortFieldClicked(field: ExploreSortField) {
        hasOpened = true
        val current = tableMetaState.value
        val nextDirection = if (field == current.sortField) {
            if (current.sortDirection == SortDirection.Asc) SortDirection.Desc else SortDirection.Asc
        } else {
            field.defaultDirection
        }
        if (!isOnlineFlow.value) {
            if (current.items.isEmpty()) {
                tableMetaState.value = current.copy(
                    sortField = field,
                    sortDirection = nextDirection,
                )
                isTableLoadingState.value = false
                tableErrorState.value = TABLE_OFFLINE_LOAD_MESSAGE
            } else {
                _messages.tryEmit(OFFLINE_REFRESH_MESSAGE)
            }
            return
        }
        tableLoadJob?.cancel()
        requestGeneration++
        tableErrorState.value = null
        isTableLoadingMoreState.value = false
        isTableRefreshingState.value = false
        // Keep existing rows visible (and projectionSource Loaded) while fetching the new sort
        // order so the LazyColumn does not collapse and a failed request can roll back cleanly.
        val keepExistingItems = current.items.isNotEmpty()
        if (keepExistingItems) {
            if (pendingSortRollback == null) {
                pendingSortRollback = SortRollback(
                    sortField = current.sortField,
                    sortDirection = current.sortDirection,
                    offset = nextOffset,
                    hasMore = current.hasMore,
                    tableDirty = tableDirty,
                )
            }
            tableMetaState.value = current.copy(
                sortField = field,
                sortDirection = nextDirection,
            )
        } else {
            pendingSortRollback = null
            nextOffset = 0
            tableMetaState.value = ExploreTableMeta(
                sortField = field,
                sortDirection = nextDirection,
                items = persistentListOf(),
                total = 0L,
                hasMore = false,
                hasLoadedOnce = false,
            )
        }
        launchTableFirstPage(
            sortField = field,
            sortDirection = nextDirection,
            userTriggered = keepExistingItems,
            clearOnLoading = !keepExistingItems,
            showLoading = true,
        )
    }

    fun loadMore() {
        val current = tableMetaState.value
        if (
            isTableLoadingState.value ||
            isTableLoadingMoreState.value ||
            !current.hasMore ||
            !current.hasLoadedOnce ||
            !isOnlineFlow.value
        ) {
            return
        }
        val generation = ++requestGeneration
        val offsetToFetch = nextOffset
        val hydrateToken = projectionSource.currentHydrateToken()
        val sortField = current.sortField
        val sortDirection = current.sortDirection
        isTableLoadingMoreState.value = true

        tableLoadJob = viewModelScope.launch {
            try {
                exploreRepository.getExploreTable(
                    sortField = sortField,
                    direction = sortDirection,
                    limit = pageSize,
                    offset = offsetToFetch,
                    includeTotal = false,
                ).fold(
                    onSuccess = { page ->
                        if (generation != requestGeneration) return@fold
                        if (page.items.isNotEmpty()) {
                            val hydrated = remoteMediaHydrator.hydrateSeeds(
                                items = page.items.map(ExploreMediaItem::toRemoteMediaSeed),
                                groupingMode = TimelineGroupingMode.FLAT,
                                linkLocalCopies = true,
                            )
                            if (generation != requestGeneration) return@fold
                            val appended = projectionSource.appendHydratedPage(
                                newItems = hydrated,
                                expectedToken = hydrateToken,
                            )
                            if (!appended) return@fold
                        }
                        // Advance offset by raw server page size before deduping, only after commit.
                        nextOffset += page.items.size
                        val latest = tableMetaState.value
                        val effectiveTotal = if (page.total > 0L) page.total else latest.total
                        val hasMore = page.items.isNotEmpty() && nextOffset < effectiveTotal
                        val merged = dedupeExploreItems(latest.items, page.items)
                        tableMetaState.value = latest.copy(
                            items = merged,
                            total = effectiveTotal,
                            hasMore = hasMore,
                            hasLoadedOnce = true,
                        )
                    },
                    onFailure = { error ->
                        if (generation != requestGeneration) return@fold
                        if (error is CancellationException) throw error
                        _messages.tryEmit(
                            if (error is IOException) {
                                TABLE_LOAD_MORE_OFFLINE_MESSAGE
                            } else {
                                TABLE_LOAD_MORE_ERROR_MESSAGE
                            },
                        )
                    },
                )
            } finally {
                if (generation == requestGeneration) {
                    isTableLoadingMoreState.value = false
                }
            }
        }
    }

    /** Resolves a bare `cloudId` from [ExploreMediaItem.id] to its hydrated projection ID. */
    fun resolveProjectionId(cloudId: String): String? {
        val loaded = projectionSource.state.value as? TimelineProjectionState.Loaded ?: return null
        val resolvedCloudId = mediaRefreshCoordinator.resolveRedirect("$CLOUD_ID_PREFIX$cloudId")
            ?.removePrefix(CLOUD_ID_PREFIX)
            ?.takeIf { it.isNotEmpty() }
            ?: cloudId
        return loaded.items.firstOrNull { it.cloudId == resolvedCloudId }?.id
    }

    /** Resolves a hydrated projection ID (`SYNCED` surrogate ID or `"cloud_<id>"`) back to its `cloudId`. */
    fun resolveCloudId(projectionId: String): String? {
        val loaded = projectionSource.state.value as? TimelineProjectionState.Loaded
        val match = loaded?.items?.firstOrNull { it.id == projectionId }?.cloudId
        return match ?: projectionId.removePrefix(CLOUD_ID_PREFIX)
            .takeIf { projectionId.startsWith(CLOUD_ID_PREFIX) && it.isNotEmpty() }
    }

    private fun needsHistogramLoad(): Boolean = !hasLoadedHistogramsOnce ||
        histogramsDirty ||
        histogramsErrorState.value != null ||
        exploreRepository.histograms.value == null

    private fun needsTableLoad(): Boolean = !tableMetaState.value.hasLoadedOnce ||
        tableDirty ||
        tableErrorState.value != null

    private fun launchTableFirstPage(
        sortField: ExploreSortField,
        sortDirection: SortDirection,
        userTriggered: Boolean,
        clearOnLoading: Boolean,
        showLoading: Boolean = clearOnLoading,
    ) {
        tableLoadJob?.cancel()
        val generation = ++requestGeneration
        isTableLoadingMoreState.value = false
        tableErrorState.value = null
        if (clearOnLoading) {
            isTableLoadingState.value = true
            isTableRefreshingState.value = false
            projectionSource.setLoading()
        } else if (showLoading) {
            isTableLoadingState.value = true
            isTableRefreshingState.value = false
        } else if (userTriggered) {
            isTableRefreshingState.value = true
        } else if (tableMetaState.value.items.isEmpty()) {
            isTableLoadingState.value = true
        }

        tableLoadJob = viewModelScope.launch {
            try {
                exploreRepository.getExploreTable(
                    sortField = sortField,
                    direction = sortDirection,
                    limit = pageSize,
                    offset = 0,
                ).fold(
                    onSuccess = { page ->
                        if (generation != requestGeneration) return@fold
                        val deduped = dedupeExploreItems(emptyList(), page.items)
                        val loadedOffset = page.items.size
                        val hasMore = page.items.isNotEmpty() && loadedOffset < page.total
                        projectionSource.hydrateAndSetSeeds(
                            deduped.map(ExploreMediaItem::toRemoteMediaSeed),
                        )
                        if (generation != requestGeneration) return@fold
                        pendingSortRollback = null
                        nextOffset = loadedOffset
                        tableDirty = false
                        tableErrorState.value = null
                        tableMetaState.value = ExploreTableMeta(
                            sortField = sortField,
                            sortDirection = sortDirection,
                            items = deduped,
                            total = page.total,
                            hasMore = hasMore,
                            hasLoadedOnce = true,
                        )
                    },
                    onFailure = { error ->
                        if (generation != requestGeneration) return@fold
                        if (error is CancellationException) throw error
                        val rollback = pendingSortRollback
                        pendingSortRollback = null
                        if (rollback != null) {
                            val latest = tableMetaState.value
                            nextOffset = rollback.offset
                            tableDirty = rollback.tableDirty
                            tableMetaState.value = latest.copy(
                                sortField = rollback.sortField,
                                sortDirection = rollback.sortDirection,
                                hasMore = rollback.hasMore && latest.items.size < latest.total,
                            )
                        }
                        val message = if (error is IOException) {
                            TABLE_SERVER_UNREACHABLE_MESSAGE
                        } else {
                            TABLE_LOAD_ERROR_MESSAGE
                        }
                        if (tableMetaState.value.items.isEmpty()) {
                            tableErrorState.value = message
                        } else if (userTriggered) {
                            _messages.tryEmit(message)
                        }
                    },
                )
            } finally {
                if (generation == requestGeneration) {
                    isTableLoadingState.value = false
                    isTableRefreshingState.value = false
                }
            }
        }
    }

    private fun pruneDeletedTableItems(deletedCloudIds: Set<String>) {
        val current = tableMetaState.value
        if (current.items.isEmpty()) return
        val updated = current.items.filterNot { it.id in deletedCloudIds }
        val removedCount = current.items.size - updated.size
        if (removedCount == 0) return
        nextOffset = (nextOffset - removedCount).coerceAtLeast(0)
        pendingSortRollback = pendingSortRollback?.let { rollback ->
            rollback.copy(offset = (rollback.offset - removedCount).coerceAtLeast(0))
        }
        val updatedTotal = (current.total - removedCount).coerceAtLeast(updated.size.toLong())
        tableMetaState.value = current.copy(
            items = updated.toImmutableList(),
            total = updatedTotal,
            hasMore = current.hasMore && updated.size < updatedTotal,
        )
    }

    private fun rewriteRedirectedTableItem(oldId: String, newId: String) {
        val current = tableMetaState.value
        if (current.items.none { it.id == oldId }) return
        val rewritten = current.items.map { item ->
            if (item.id == oldId) item.copy(id = newId, hasThumbnails = false) else item
        }
        val deduped = dedupeExploreItems(emptyList(), rewritten)
        tableMetaState.value = current.copy(items = deduped)
    }

    private fun launchHistogramLoad(
        force: Boolean,
        userTriggered: Boolean,
    ) {
        if (isHistogramsLoadingState.value) {
            refreshPending = true
            if (force) pendingForce = true
            if (userTriggered) {
                pendingUserTriggered = true
                isHistogramsRefreshingState.value = true
            }
            return
        }
        viewModelScope.launch {
            loadHistogramsInternal(force = force, userTriggered = userTriggered)
        }
    }

    private suspend fun loadHistogramsInternal(
        force: Boolean,
        userTriggered: Boolean,
    ) {
        var currentForce = force
        var currentUserTriggered = userTriggered
        isHistogramsLoadingState.value = true
        if (currentUserTriggered) {
            isHistogramsRefreshingState.value = true
        }
        try {
            do {
                refreshPending = false
                pendingForce = false
                pendingUserTriggered = false
                exploreRepository.ensureHistogramsLoaded(force = currentForce).fold(
                    onSuccess = {
                        hasLoadedHistogramsOnce = true
                        histogramsDirty = false
                        histogramsErrorState.value = null
                    },
                    onFailure = { error ->
                        if (error is CancellationException) throw error
                        val message = if (error is IOException) {
                            SERVER_UNREACHABLE_MESSAGE
                        } else {
                            LOAD_ERROR_MESSAGE
                        }
                        if (exploreRepository.histograms.value == null) {
                            histogramsErrorState.value = message
                        } else if (currentUserTriggered) {
                            _messages.tryEmit(message)
                        }
                    },
                )
                currentForce = pendingForce
                currentUserTriggered = pendingUserTriggered
            } while (refreshPending && isOnlineFlow.value)
        } finally {
            refreshPending = false
            pendingForce = false
            pendingUserTriggered = false
            isHistogramsLoadingState.value = false
            isHistogramsRefreshingState.value = false
        }
    }

    private fun dedupeExploreItems(
        existing: List<ExploreMediaItem>,
        incoming: List<ExploreMediaItem>,
    ): ImmutableList<ExploreMediaItem> {
        val seen = HashSet<String>(((existing.size + incoming.size) * 4) / 3 + 1)
        val result = ArrayList<ExploreMediaItem>(existing.size + incoming.size)
        for (item in existing) {
            if (seen.add(item.id)) result += item
        }
        for (item in incoming) {
            if (seen.add(item.id)) result += item
        }
        return result.toImmutableList()
    }

    private data class SortRollback(
        val sortField: ExploreSortField,
        val sortDirection: SortDirection,
        val offset: Int,
        val hasMore: Boolean,
        val tableDirty: Boolean,
    )

    companion object {
        private const val CLOUD_ID_PREFIX = "cloud_"

        const val OFFLINE_LOAD_MESSAGE = "You're offline. Connect to load activity histograms."
        const val OFFLINE_REFRESH_MESSAGE = "You're offline. Connect to refresh Explore."
        const val SERVER_UNREACHABLE_MESSAGE = "Couldn't reach server. Check your connection and try again."
        const val LOAD_ERROR_MESSAGE = "Couldn't load activity histograms."

        const val TABLE_OFFLINE_LOAD_MESSAGE = "You're offline. Connect to browse the media catalog."
        const val TABLE_SERVER_UNREACHABLE_MESSAGE = "Couldn't reach server. Check your connection and try again."
        const val TABLE_LOAD_ERROR_MESSAGE = "Couldn't load media catalog."
        const val TABLE_LOAD_MORE_OFFLINE_MESSAGE = "Couldn't reach server to load more items."
        const val TABLE_LOAD_MORE_ERROR_MESSAGE = "Couldn't load more catalog items."
    }
}
