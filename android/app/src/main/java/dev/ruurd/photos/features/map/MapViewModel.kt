package dev.ruurd.photos.features.map

import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.CloudItemsChange
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.MediaSelectionController
import dev.ruurd.photos.core.common.SelectionSummary
import dev.ruurd.photos.core.common.selectedAnalyzedCloudIdsOf
import dev.ruurd.photos.core.common.selectionSummaryOf
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.database.entity.toTimelineProjection
import dev.ruurd.photos.core.network.GridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryMapPreferencesSource
import dev.ruurd.photos.core.network.MapPreferencesSource
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.data.repository.RemoteMediaSeed
import dev.ruurd.photos.data.repository.RemoteTimelineProjectionSource
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.MapBounds
import dev.ruurd.photos.domain.model.MapInitialCamera
import dev.ruurd.photos.domain.model.MapLayerMode
import dev.ruurd.photos.domain.model.MapPhotoPoint
import dev.ruurd.photos.domain.model.MapStylePreset
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.domain.model.buildMapPhotoFeatureCollection
import dev.ruurd.photos.domain.model.computeInitialMapCamera
import dev.ruurd.photos.domain.model.deriveMapMonthCounts
import dev.ruurd.photos.domain.model.filterMapPointsByBounds
import dev.ruurd.photos.domain.model.filterMapPointsByDateRange
import dev.ruurd.photos.domain.model.uploadTileStates
import dev.ruurd.photos.domain.repository.MapRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.MediaSelectionUseCase
import dev.ruurd.photos.domain.usecase.TimelineLayoutParams
import dev.ruurd.photos.features.map.components.MapMarkerThumbnailInfo
import dev.ruurd.photos.ui.components.DateRangeSelection
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.maplibre.geojson.FeatureCollection
import java.io.IOException
import java.time.YearMonth
import java.util.concurrent.atomic.AtomicLong

@Immutable
data class MapCameraCommand(
    val id: Long,
    val camera: MapInitialCamera,
    val animate: Boolean = true,
)

@Immutable
data class MapFeatureData(
    val generation: Long = 0L,
    val featureCollection: FeatureCollection? = null,
)

@Immutable
data class MapStackSheetState(
    val cloudIds: ImmutableSet<String>,
    val itemCount: Int,
    val isLoading: Boolean = true,
    val layout: TimelineLayoutIndex = TimelineLayoutIndex(),
)

@Immutable
data class MapUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isOnline: Boolean = true,
    val serverUrl: String = "",
    val totalCount: Int = 0,
    val filteredCount: Int = 0,
    val inViewCount: Int = 0,
    val availableMonths: ImmutableList<YearMonth> = persistentListOf(),
    val monthCounts: ImmutableMap<YearMonth, Int> = persistentMapOf(),
    val dateRange: DateRangeSelection = DateRangeSelection(),
    val stackSheet: MapStackSheetState? = null,
    val isGridLoading: Boolean = true,
    val layout: TimelineLayoutIndex = TimelineLayoutIndex(),
    val preferredStylePreset: MapStylePreset? = null,
    val layerMode: MapLayerMode = MapLayerMode.Default,
    val initialCamera: MapInitialCamera? = null,
    val isOfflineNoCache: Boolean = false,
    val isEmptyLibrary: Boolean = false,
    val blockingErrorMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class MapViewModel(
    private val focusLat: Double? = null,
    private val focusLon: Double? = null,
    private val focusBounds: MapBounds? = null,
    private val mapRepository: MapRepository,
    private val mediaRepository: MediaRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val remoteMediaHydrator: RemoteMediaHydrator,
    private val calculateTimelineLayoutUseCase: CalculateTimelineLayoutUseCase,
    uploadQueueStore: UploadQueueStore,
    private val dispatchers: AppDispatchers,
    private val mapPreferencesSource: MapPreferencesSource = InMemoryMapPreferencesSource(),
    private val gridScalePreferencesSource: GridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
    private val selectionUseCase: MediaSelectionUseCase? = null,
    val imageRevisions: StateFlow<ImmutableMap<String, Int>> = MutableStateFlow(persistentMapOf()),
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    serverUrlFlow: StateFlow<String> = MutableStateFlow(""),
    initialWidthPx: Int = 0,
    initialDensity: Float = 1f,
    private val cameraIdleDebounceMs: Long = CAMERA_IDLE_DEBOUNCE_MS,
) : ViewModel() {

    val projectionSource = RemoteTimelineProjectionSource(
        mediaRepository = mediaRepository,
        mediaRefreshCoordinator = mediaRefreshCoordinator,
        scope = viewModelScope,
        dispatchers = dispatchers,
        groupingMode = TimelineGroupingMode.BY_MONTH,
        linkLocalCopies = true,
        removeOnCloudDelete = true,
        hydrator = remoteMediaHydrator,
    )

    val selection = MediaSelectionController()

    private val viewport = MutableStateFlow(
        if (initialWidthPx > 0 && initialDensity > 0f) {
            Viewport(widthPx = initialWidthPx, density = initialDensity)
        } else {
            Viewport()
        },
    )

    private val dateRangeState = MutableStateFlow(DateRangeSelection())
    private val rawCameraBoundsState = MutableStateFlow<MapBounds?>(null)
    private val settledBoundsState = MutableStateFlow<MapBounds?>(null)
    private val stackSheetIdsState = MutableStateFlow<ImmutableSet<String>?>(null)
    private val isSheetShowingGridState = MutableStateFlow(false)
    private val needsProjectionHydrationState = MutableStateFlow(false)

    private val isLoadingState = MutableStateFlow(true)
    private val isRefreshingState = MutableStateFlow(false)
    private val isOfflineNoCacheState = MutableStateFlow(false)
    private val blockingErrorState = MutableStateFlow<String?>(null)
    private val hasLoadedOnceState = MutableStateFlow(false)

    private val initialCameraState = MutableStateFlow<MapInitialCamera?>(
        when {
            focusBounds != null -> computeInitialMapCamera(emptyList(), focusBounds = focusBounds)
            focusLat != null && focusLon != null -> computeInitialMapCamera(emptyList(), focusLat, focusLon)
            else -> null
        },
    )

    private val _cameraCommand = MutableStateFlow<MapCameraCommand?>(null)
    val cameraCommand: StateFlow<MapCameraCommand?> = _cameraCommand.asStateFlow()
    private val cameraCommandId = AtomicLong(0L)

    private val _featureData = MutableStateFlow(MapFeatureData())
    val featureData: StateFlow<MapFeatureData> = _featureData.asStateFlow()
    private val featureGeneration = AtomicLong(0L)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    // Hydrated projection map owned strictly by this ViewModel and cleared in onCleared().
    private val projectionMapMutex = Mutex()
    private val projectionSnapshotState = MutableStateFlow(ProjectionSnapshot())
    private val projectionVersion = AtomicLong(0L)

    @Volatile
    private var pointsByCloudId: Map<String, MapPhotoPoint> = emptyMap()
    private var lastHydratedPointIds: Set<String> = emptySet()
    private var loadInFlight = false
    private var pendingForceReload = false

    // Derived solely from loaded points so date-filter changes never recount all items' months.
    private val monthStatsState = mapRepository.points
        .mapLatest { points ->
            currentCoroutineContext().ensureActive()
            if (points == null) {
                MonthStats()
            } else {
                val monthCounts = deriveMapMonthCounts(points)
                MonthStats(
                    totalCount = points.size,
                    availableMonths = monthCounts.keys.toImmutableList(),
                    monthCounts = monthCounts,
                )
            }
        }
        .flowOn(dispatchers.default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, MonthStats())

    private val derivedPointsState = combine(
        mapRepository.points,
        dateRangeState,
    ) { points, dateRange ->
        points to dateRange
    }.mapLatest { (points, dateRange) ->
        currentCoroutineContext().ensureActive()
        if (points == null) {
            persistentListOf()
        } else {
            filterMapPointsByDateRange(
                points = points,
                startDate = dateRange.startDate,
                endDate = dateRange.endDate,
                startGranularity = dateRange.startGranularity,
                endGranularity = dateRange.endGranularity,
            )
        }
    }
        .flowOn(dispatchers.default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, persistentListOf())

    private val inViewPointsState = combine(
        derivedPointsState,
        settledBoundsState,
    ) { filtered, bounds ->
        filtered to bounds
    }.mapLatest { (filtered, bounds) ->
        currentCoroutineContext().ensureActive()
        if (bounds != null) {
            filterMapPointsByBounds(
                points = filtered,
                west = bounds.west,
                south = bounds.south,
                east = bounds.east,
                north = bounds.north,
            )
        } else {
            filtered
        }
    }
        .flowOn(dispatchers.default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, persistentListOf())

    private val viewportWithGridScale = combine(
        viewport,
        gridScalePreferencesSource.preferences
            .map { it.gridScale(GridScaleViewer.MAP) }
            .distinctUntilChanged(),
    ) { currentViewport, gridScale ->
        currentViewport to gridScale
    }

    private val layoutState = combine(
        projectionSource.state,
        viewportWithGridScale,
        isSheetShowingGridState,
    ) { projectionState, viewportWithScale, showingGrid ->
        Triple(projectionState, viewportWithScale, showingGrid)
    }.mapLatest { (projectionState, viewportWithScale, showingGrid) ->
        if (!showingGrid) {
            return@mapLatest LayoutResult(
                isGridLoading = projectionState !is TimelineProjectionState.Loaded,
                layout = TimelineLayoutIndex(),
            )
        }
        val (currentViewport, gridScale) = viewportWithScale
        currentCoroutineContext().ensureActive()
        val loaded = projectionState as? TimelineProjectionState.Loaded
        val items = loaded?.items ?: persistentListOf()
        if (loaded == null || currentViewport.widthPx <= 0) {
            LayoutResult(
                isGridLoading = true,
                layout = TimelineLayoutIndex(),
            )
        } else {
            val layout = calculateTimelineLayoutUseCase(
                media = items,
                params = TimelineLayoutParams(
                    containerWidthPx = currentViewport.widthPx,
                    density = currentViewport.density,
                    desiredRowHeightDp = CalculateTimelineLayoutUseCase.desiredRowHeightDp(
                        currentViewport.widthPx / currentViewport.density,
                        gridScale,
                    ),
                    groupingMode = TimelineGroupingMode.BY_MONTH,
                    gridScale = gridScale,
                ),
            )
            currentCoroutineContext().ensureActive()
            LayoutResult(
                isGridLoading = false,
                layout = layout,
            )
        }
    }
        .flowOn(dispatchers.default)

    private val stackSheetState = combine(
        stackSheetIdsState,
        derivedPointsState,
        projectionSnapshotState,
        viewportWithGridScale,
    ) { stackIds, filtered, snapshot, viewportWithScale ->
        if (stackIds == null) return@combine null
        StackSheetInput(
            stackIds = stackIds,
            filtered = filtered,
            snapshot = snapshot,
            viewport = viewportWithScale.first,
            gridScale = viewportWithScale.second,
        )
    }.mapLatest { input ->
        if (input == null) return@mapLatest null
        currentCoroutineContext().ensureActive()
        val stackPoints = input.filtered.filter { it.cloudId in input.stackIds }
        if (stackPoints.isEmpty()) {
            return@mapLatest MapStackSheetState(
                cloudIds = input.stackIds,
                itemCount = 0,
                isLoading = false,
            )
        }
        if (input.snapshot.byCloudId.isEmpty() || input.viewport.widthPx <= 0) {
            return@mapLatest MapStackSheetState(
                cloudIds = input.stackIds,
                itemCount = stackPoints.size,
                isLoading = true,
            )
        }
        val slice = buildSortedSlice(stackPoints, input.snapshot.byCloudId)
        val layout = calculateTimelineLayoutUseCase(
            media = slice,
            params = TimelineLayoutParams(
                containerWidthPx = input.viewport.widthPx,
                density = input.viewport.density,
                desiredRowHeightDp = CalculateTimelineLayoutUseCase.desiredRowHeightDp(
                    input.viewport.widthPx / input.viewport.density,
                    input.gridScale,
                ),
                groupingMode = TimelineGroupingMode.BY_MONTH,
                gridScale = input.gridScale,
            ),
        )
        currentCoroutineContext().ensureActive()
        MapStackSheetState(
            cloudIds = input.stackIds,
            itemCount = slice.size,
            isLoading = false,
            layout = layout,
        )
    }
        .flowOn(dispatchers.default)

    private val loadStatusState = combine(
        combine(isLoadingState, isRefreshingState) { loading, refreshing -> loading to refreshing },
        combine(isOfflineNoCacheState, blockingErrorState, hasLoadedOnceState) { offline, error, loaded ->
            Triple(offline, error, loaded)
        },
    ) { (loading, refreshing), (offline, error, loaded) ->
        LoadStatus(
            isLoading = loading,
            isRefreshing = refreshing,
            isOfflineNoCache = offline,
            blockingErrorMessage = error,
            hasLoadedOnce = loaded,
        )
    }

    val uiState: StateFlow<MapUiState> = combine(
        combine(monthStatsState, derivedPointsState, inViewPointsState) { monthStats, filtered, inView ->
            Triple(monthStats, filtered, inView)
        },
        combine(dateRangeState, stackSheetState) { dateRange, stackSheet -> dateRange to stackSheet },
        combine(layoutState, loadStatusState) { layout, status -> layout to status },
        combine(
            mapPreferencesSource.preferences,
            combine(isOnlineFlow, serverUrlFlow) { online, url -> online to url },
            initialCameraState,
        ) { prefs, (online, url), initialCamera ->
            Triple(prefs, online to url, initialCamera)
        },
    ) { (monthStats, filtered, inView), (dateRange, stackSheet), (layoutResult, status), (prefs, network, initialCamera) ->
        val (online, serverUrl) = network
        MapUiState(
            isLoading = status.isLoading,
            isRefreshing = status.isRefreshing,
            isOnline = online,
            serverUrl = serverUrl,
            totalCount = monthStats.totalCount,
            filteredCount = filtered.size,
            inViewCount = inView.size,
            availableMonths = monthStats.availableMonths,
            monthCounts = monthStats.monthCounts,
            dateRange = dateRange,
            stackSheet = stackSheet,
            isGridLoading = layoutResult.isGridLoading,
            layout = layoutResult.layout,
            preferredStylePreset = prefs.stylePreset,
            layerMode = prefs.layerMode,
            initialCamera = initialCamera,
            isOfflineNoCache = status.isOfflineNoCache,
            isEmptyLibrary = status.hasLoadedOnce && !status.isLoading && monthStats.totalCount == 0 &&
                status.blockingErrorMessage == null && !status.isOfflineNoCache,
            blockingErrorMessage = status.blockingErrorMessage,
        )
    }
        .onEach { state ->
            if (!state.isGridLoading && selection.state.value.isSelectionMode) {
                selection.pruneTo(state.layout.itemOffsets.keys)
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = MapUiState(initialCamera = initialCameraState.value),
        )

    val uploadStates: StateFlow<ImmutableMap<String, UploadTileState>> = uploadQueueStore.observeAll()
        .map(::uploadTileStates)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentMapOf())

    init {
        // Debounce raw camera-idle bounds before recomputing viewport counts / slices.
        viewModelScope.launch {
            rawCameraBoundsState
                .debounce(cameraIdleDebounceMs)
                .collect { bounds ->
                    settledBoundsState.value = bounds
                }
        }

        // Only rebuild the native MapLibre FeatureCollection when the filtered points change.
        viewModelScope.launch(dispatchers.default) {
            var lastPointsRef: ImmutableList<MapPhotoPoint>? = null
            derivedPointsState.collect { points ->
                if (points === lastPointsRef) return@collect
                if (lastPointsRef == null && !hasLoadedOnceState.value && mapRepository.points.value == null) {
                    return@collect
                }
                lastPointsRef = points
                val collection = buildMapPhotoFeatureCollection(points)
                _featureData.value = MapFeatureData(
                    generation = featureGeneration.incrementAndGet(),
                    featureCollection = collection,
                )
            }
        }

        // Index loaded points for O(1) marker lookup, and defer Room projection hydration until
        // the bottom sheet leaves peek, a stack sheet opens, or a marker opens the viewer.
        viewModelScope.launch {
            var lastIndexedRef: ImmutableList<MapPhotoPoint>? = null
            combine(
                mapRepository.points,
                needsProjectionHydrationState,
            ) { points, needsHydration ->
                points to needsHydration
            }.collect { (points, needsHydration) ->
                if (points == null) return@collect
                if (points !== lastIndexedRef) {
                    lastIndexedRef = points
                    pointsByCloudId = withContext(dispatchers.default) {
                        points.associateBy { it.cloudId }
                    }
                    if (initialCameraState.value == null && points.isNotEmpty()) {
                        initialCameraState.value = computeInitialMapCamera(
                            points = points,
                            focusLatitude = focusLat,
                            focusLongitude = focusLon,
                            focusBounds = focusBounds,
                        )
                    }
                }
                if (needsHydration) {
                    hydrateProjectionMapIfNeeded(points)
                }
            }
        }

        // Keep VM-owned projection map synced with deletions, upserts, local-copy removals, and redirects.
        viewModelScope.launch(dispatchers.default) {
            mediaRefreshCoordinator.cloudItemsChanges.collect { change ->
                handleCloudItemsChange(change)
            }
        }
        viewModelScope.launch(dispatchers.default) {
            mediaRefreshCoordinator.localCopiesRemoved.collect { cloudIds ->
                handleLocalCopiesRemoved(cloudIds)
            }
        }
        viewModelScope.launch(dispatchers.default) {
            mediaRefreshCoordinator.redirectedMediaIds.collect { (oldId, newId) ->
                handleRedirect(oldId = oldId, newId = newId)
            }
        }

        // Push sorted in-memory slice to RemoteTimelineProjectionSource only when the sheet is past peek.
        viewModelScope.launch(dispatchers.default) {
            combine(
                inViewPointsState,
                projectionSnapshotState,
                isSheetShowingGridState,
            ) { inView, snapshot, showingGrid ->
                Triple(inView, snapshot, showingGrid)
            }.collect { (inView, snapshot, showingGrid) ->
                if (!showingGrid) return@collect
                if (snapshot.byCloudId.isEmpty() && inView.isNotEmpty()) return@collect
                val slice = buildSortedSlice(inView, snapshot.byCloudId)
                projectionSource.setItems(slice)
            }
        }

        // Load on start and automatically recover when connectivity returns.
        viewModelScope.launch {
            isOnlineFlow.collect { online ->
                if (online &&
                    (
                        !hasLoadedOnceState.value ||
                            isOfflineNoCacheState.value ||
                            blockingErrorState.value != null ||
                            mapRepository.isDirty.value
                        )
                ) {
                    loadPoints(force = false, userTriggered = false)
                } else if (!online) {
                    if (mapRepository.points.value == null && !hasLoadedOnceState.value) {
                        isLoadingState.value = false
                        isOfflineNoCacheState.value = true
                        blockingErrorState.value = null
                        projectionSource.setItems(persistentListOf())
                    } else if (mapRepository.points.value != null) {
                        hasLoadedOnceState.value = true
                        isLoadingState.value = false
                        isOfflineNoCacheState.value = false
                        blockingErrorState.value = null
                    }
                }
            }
        }
    }

    fun onResume() {
        if (mapRepository.isDirty.value && isOnlineFlow.value) {
            viewModelScope.launch {
                loadPoints(force = false, userTriggered = false)
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            loadPoints(force = true, userTriggered = true)
        }
    }

    fun onCameraIdle(bounds: MapBounds) {
        if (rawCameraBoundsState.value != bounds) {
            rawCameraBoundsState.value = bounds
        }
    }

    fun setSheetShowingGrid(showingGrid: Boolean) {
        isSheetShowingGridState.value = showingGrid
        if (showingGrid) {
            needsProjectionHydrationState.value = true
        }
    }

    fun applyDateRange(selection: DateRangeSelection) {
        if (dateRangeState.value != selection) {
            dateRangeState.value = selection
            stackSheetIdsState.value = null
        }
    }

    fun clearDateRange() {
        applyDateRange(DateRangeSelection())
    }

    fun openStackSheet(cloudIds: Set<String>) {
        if (cloudIds.isEmpty()) return
        needsProjectionHydrationState.value = true
        stackSheetIdsState.value = cloudIds.toImmutableSet()
    }

    fun dismissStackSheet() {
        stackSheetIdsState.value = null
    }

    fun openStackItemInViewer(stackCloudIds: Set<String>) {
        val snapshot = projectionSnapshotState.value.byCloudId
        val targetPoints = derivedPointsState.value.filter { it.cloudId in stackCloudIds }
        val slice = buildSortedSlice(targetPoints, snapshot)
        if (slice.isNotEmpty()) {
            projectionSource.setItems(slice)
        }
        stackSheetIdsState.value = null
    }

    suspend fun prepareItemForViewer(cloudId: String): String {
        needsProjectionHydrationState.value = true
        val allPoints = mapRepository.points.value
        if (allPoints != null && projectionSnapshotState.value.byCloudId.isEmpty() && allPoints.isNotEmpty()) {
            hydrateProjectionMapIfNeeded(allPoints)
        }
        val snapshot = projectionSnapshotState.value.byCloudId
        val inView = inViewPointsState.value
        val targetPoints = if (inView.any { it.cloudId == cloudId }) {
            inView
        } else {
            val single = pointsByCloudId[cloudId]
            if (single != null) listOf(single) else emptyList()
        }
        val slice = buildSortedSlice(targetPoints, snapshot)
        if (slice.isNotEmpty()) {
            projectionSource.setItems(slice)
            return snapshot[cloudId]?.id ?: "$CLOUD_ID_PREFIX$cloudId"
        }
        val point = pointsByCloudId[cloudId]
        if (point != null) {
            val hydrated = remoteMediaHydrator.hydrateSeeds(
                items = listOf(point.toRemoteMediaSeed()),
                groupingMode = TimelineGroupingMode.BY_MONTH,
                linkLocalCopies = true,
            )
            if (hydrated.isNotEmpty()) {
                projectionSource.setItems(hydrated)
                return hydrated.first().id
            }
        }
        return "$CLOUD_ID_PREFIX$cloudId"
    }

    fun markerLookupFor(cloudId: String): MapMarkerThumbnailInfo? {
        val projection = projectionSnapshotState.value.byCloudId[cloudId]
        if (projection != null) {
            return MapMarkerThumbnailInfo(
                cloudId = cloudId,
                localContentUri = projection.localContentUri,
                isVideo = projection.isVideo,
                hasThumbnails = projection.hasThumbnails,
            )
        }
        val point = pointsByCloudId[cloudId] ?: return null
        return MapMarkerThumbnailInfo(
            cloudId = point.cloudId,
            localContentUri = null,
            isVideo = point.isVideo,
            hasThumbnails = point.hasThumbnails,
        )
    }

    fun setStylePreset(stylePreset: MapStylePreset?) {
        viewModelScope.launch {
            mapPreferencesSource.setStylePreset(stylePreset)
        }
    }

    fun setLayerMode(layerMode: MapLayerMode) {
        viewModelScope.launch {
            mapPreferencesSource.setLayerMode(layerMode)
        }
    }

    fun fitAll() {
        val points = derivedPointsState.value
        if (points.isEmpty()) return
        stackSheetIdsState.value = null
        _cameraCommand.value = MapCameraCommand(
            id = cameraCommandId.incrementAndGet(),
            camera = computeInitialMapCamera(points),
            animate = true,
        )
    }

    fun flyTo(latitude: Double, longitude: Double, zoom: Double = FOCUS_ZOOM) {
        stackSheetIdsState.value = null
        _cameraCommand.value = MapCameraCommand(
            id = cameraCommandId.incrementAndGet(),
            camera = MapInitialCamera.Center(latitude = latitude, longitude = longitude, zoom = zoom),
            animate = true,
        )
    }

    fun consumeCameraCommand(commandId: Long) {
        if (_cameraCommand.value?.id == commandId) {
            _cameraCommand.value = null
        }
    }

    fun onViewportChanged(widthPx: Int, density: Float) {
        if (widthPx <= 0 || density <= 0f) return
        val current = viewport.value
        if (current.widthPx != widthPx || current.density != density) {
            viewport.value = Viewport(widthPx, density)
        }
    }

    /** One pinch step: relayouts immediately, but keeps the disk write for [commitGridScale]. */
    fun previewGridScale(gridScale: TimelineGridScale) {
        if (gridScalePreferencesSource.preferences.value.gridScale(GridScaleViewer.MAP) != gridScale) {
            gridScalePreferencesSource.previewGridScale(GridScaleViewer.MAP, gridScale)
        }
    }

    /** The pinch settled; persist the scale the user stopped on. */
    fun commitGridScale(gridScale: TimelineGridScale) {
        viewModelScope.launch {
            gridScalePreferencesSource.commitGridScale(GridScaleViewer.MAP, gridScale)
        }
    }

    fun startSelection(mediaId: String) = selection.start(mediaId)

    fun extendSelectionTo(mediaId: String) = selection.extendTo(mediaId, uiState.value.layout)

    fun toggleSelection(mediaId: String) = selection.toggle(mediaId)

    fun selectAll() = selection.selectAll(uiState.value.layout)

    fun clearSelection() = selection.clear()

    fun selectionSummary(): SelectionSummary = selectionSummaryOf(
        layout = uiState.value.layout,
        selectedIds = selection.state.value.selectedIds,
    )

    fun selectedAnalyzedCloudIds(): List<String> = selectedAnalyzedCloudIdsOf(
        layout = uiState.value.layout,
        selectedIds = selection.state.value.selectedIds,
    )

    suspend fun shareSelection(): Intent? {
        val selectedIds = selection.state.value.selectedIds
        if (selectedIds.isEmpty()) return null
        val items = (projectionSource.state.value as? TimelineProjectionState.Loaded)?.items
            ?: emptyList()
        val selectedProjections = items.filter { it.id in selectedIds }
        return if (selectedProjections.isNotEmpty()) {
            selectionUseCase?.shareProjections(selectedProjections)
        } else {
            selectionUseCase?.share(selectedIds.toList())
        }
    }

    fun backUpSelection() {
        val ids = selection.state.value.selectedIds.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch { selectionUseCase?.backUp(ids) }
    }

    suspend fun deleteSelection(mode: DeleteMode): Result<DeleteMediaUseCase.Outcome>? {
        val ids = selection.state.value.selectedIds.toList()
        if (ids.isEmpty()) return null
        val result = selectionUseCase?.delete(ids, mode)
        selection.clear()
        return result
    }

    override fun onCleared() {
        pointsByCloudId = emptyMap()
        projectionSnapshotState.value = ProjectionSnapshot()
        lastHydratedPointIds = emptySet()
    }

    private suspend fun loadPoints(force: Boolean, userTriggered: Boolean) {
        if (loadInFlight) {
            if (force) pendingForceReload = true
            return
        }
        val cached = mapRepository.points.value
        if (!isOnlineFlow.value) {
            if (cached == null) {
                isLoadingState.value = false
                isOfflineNoCacheState.value = true
                blockingErrorState.value = null
            } else if (userTriggered) {
                _messages.tryEmit("You're offline. Showing cached map photos.")
            }
            return
        }

        if (cached == null) {
            isLoadingState.value = true
        } else {
            isRefreshingState.value = true
        }
        isOfflineNoCacheState.value = false
        blockingErrorState.value = null
        loadInFlight = true
        try {
            var currentForce = force
            do {
                pendingForceReload = false
                mapRepository.ensureLoaded(force = currentForce).fold(
                    onSuccess = { points ->
                        hasLoadedOnceState.value = true
                        isOfflineNoCacheState.value = false
                        blockingErrorState.value = null
                        if (initialCameraState.value == null && points.isNotEmpty()) {
                            initialCameraState.value = computeInitialMapCamera(
                                points = points,
                                focusLatitude = focusLat,
                                focusLongitude = focusLon,
                                focusBounds = focusBounds,
                            )
                        }
                        if (points.isEmpty()) {
                            projectionMapMutex.withLock {
                                lastHydratedPointIds = emptySet()
                                projectionSnapshotState.value = ProjectionSnapshot(
                                    version = projectionVersion.incrementAndGet(),
                                    byCloudId = emptyMap(),
                                )
                            }
                            projectionSource.setItems(persistentListOf())
                        } else if (needsProjectionHydrationState.value) {
                            hydrateProjectionMapIfNeeded(points, force = currentForce)
                        }
                    },
                    onFailure = { error ->
                        val message = if (error is IOException) {
                            "Couldn't reach server. Check your connection and try again."
                        } else {
                            "Couldn't load map photos."
                        }
                        if (mapRepository.points.value == null) {
                            blockingErrorState.value = message
                            projectionSource.setItems(persistentListOf())
                        } else if (userTriggered) {
                            _messages.tryEmit(message)
                        }
                    },
                )
                currentForce = pendingForceReload
            } while (pendingForceReload && isOnlineFlow.value)
        } catch (e: CancellationException) {
            throw e
        } finally {
            loadInFlight = false
            pendingForceReload = false
            isLoadingState.value = false
            isRefreshingState.value = false
        }
    }

    private suspend fun hydrateProjectionMapIfNeeded(
        points: List<MapPhotoPoint>,
        force: Boolean = false,
        attempt: Int = 0,
    ) {
        val nextIds = withContext(dispatchers.default) {
            points.mapTo(HashSet((points.size * 4) / 3 + 1)) { it.cloudId }
        }
        val startVersion = projectionVersion.get()
        val alreadyHydrated = !force && nextIds == lastHydratedPointIds &&
            (projectionSnapshotState.value.byCloudId.isNotEmpty() || points.isEmpty())
        if (alreadyHydrated) return

        val seeds = withContext(dispatchers.default) {
            points.map { it.toRemoteMediaSeed() }
        }
        val hydrated = remoteMediaHydrator.hydrateSeeds(
            items = seeds,
            groupingMode = TimelineGroupingMode.FLAT,
            linkLocalCopies = true,
        )
        val byCloudId = withContext(dispatchers.default) {
            buildMap(hydrated.size) {
                for (item in hydrated) {
                    val key = item.cloudId ?: continue
                    put(key, item)
                }
            }
        }
        val invalidatedWhileHydrating = projectionMapMutex.withLock {
            if (projectionVersion.get() != startVersion) {
                true
            } else {
                lastHydratedPointIds = nextIds
                projectionSnapshotState.value = ProjectionSnapshot(
                    version = projectionVersion.incrementAndGet(),
                    byCloudId = byCloudId,
                )
                false
            }
        }
        // Retry once if a concurrent delete/upsert/redirect mutated projectionSnapshotState while
        // hydrateSeeds ran outside the mutex, so stale rows never overwrite newer events.
        if (invalidatedWhileHydrating && attempt < MAX_HYDRATION_RETRIES) {
            val currentPoints = mapRepository.points.value ?: return
            hydrateProjectionMapIfNeeded(
                points = currentPoints,
                force = true,
                attempt = attempt + 1,
            )
        }
    }

    private suspend fun handleCloudItemsChange(change: CloudItemsChange) {
        if (change.isEmpty) return
        if (change.deleted.isNotEmpty()) {
            stackSheetIdsState.value?.let { stackIds ->
                val remaining = stackIds - change.deleted
                if (remaining.size != stackIds.size) {
                    stackSheetIdsState.value = remaining.takeIf { it.isNotEmpty() }?.toImmutableSet()
                }
            }
        }
        projectionMapMutex.withLock {
            val current = projectionSnapshotState.value.byCloudId
            if (current.isEmpty()) return
            var updated: MutableMap<String, TimelineMediaProjection>? = null

            if (change.deleted.isNotEmpty()) {
                for (cloudId in change.deleted) {
                    if (cloudId in current) {
                        val map = updated ?: current.toMutableMap().also { updated = it }
                        map.remove(cloudId)
                    }
                }
            }

            if (change.upserted.isNotEmpty()) {
                val targetCloudIds = expandWithRedirects(change.upserted)
                val baseMap = updated ?: current
                val refreshed = refreshCloudIdsFromRoom(baseMap, targetCloudIds)
                if (refreshed != null) {
                    updated = refreshed
                }
            }

            val finalUpdated = updated
            if (finalUpdated != null) {
                lastHydratedPointIds = finalUpdated.keys.toSet()
                projectionSnapshotState.value = ProjectionSnapshot(
                    version = projectionVersion.incrementAndGet(),
                    byCloudId = finalUpdated,
                )
            }
        }
    }

    private suspend fun handleLocalCopiesRemoved(cloudIds: Set<String>) {
        if (cloudIds.isEmpty()) return
        projectionMapMutex.withLock {
            val current = projectionSnapshotState.value.byCloudId
            if (current.isEmpty()) return
            val targetCloudIds = expandWithRedirects(cloudIds)
            val refreshed = refreshCloudIdsFromRoom(current, targetCloudIds) ?: return
            projectionSnapshotState.value = ProjectionSnapshot(
                version = projectionVersion.incrementAndGet(),
                byCloudId = refreshed,
            )
        }
    }

    private suspend fun handleRedirect(oldId: String, newId: String) {
        if (oldId == newId) return
        if (!oldId.startsWith(CLOUD_ID_PREFIX) && !newId.startsWith(CLOUD_ID_PREFIX)) return
        val oldCloudId = oldId.removePrefix(CLOUD_ID_PREFIX).takeIf { oldId.startsWith(CLOUD_ID_PREFIX) }
        val newCloudId = newId.removePrefix(CLOUD_ID_PREFIX).takeIf { newId.startsWith(CLOUD_ID_PREFIX) }

        if (oldCloudId != null && newCloudId != null && oldCloudId != newCloudId) {
            stackSheetIdsState.value?.let { stackIds ->
                if (oldCloudId in stackIds) {
                    stackSheetIdsState.value = (stackIds - oldCloudId + newCloudId).toImmutableSet()
                }
            }
        }

        projectionMapMutex.withLock {
            val current = projectionSnapshotState.value.byCloudId
            if (current.isEmpty()) return
            val existing = oldCloudId?.let(current::get)
                ?: current.values.firstOrNull { it.id == oldId || it.id == newId }
                ?: return

            val resolvedEntity = withContext(dispatchers.io) {
                val byCloud = if (newCloudId != null) {
                    mediaRepository.getAllByCloudIds(listOf(newCloudId))
                } else {
                    emptyList()
                }
                val byId = mediaRepository.getById(newId)
                val preferred = if (newCloudId != null) {
                    remoteMediaHydrator.indexPreferredByCloudId(byCloud)[newCloudId]
                } else {
                    null
                }
                preferred ?: byId
            }

            val replacement = resolvedEntity?.toTimelineProjection() ?: existing.copy(
                id = newId,
                cloudId = newCloudId ?: existing.cloudId,
                hasThumbnails = false,
            )

            val mutable = current.toMutableMap()
            if (oldCloudId != null && oldCloudId != newCloudId) {
                mutable.remove(oldCloudId)
            }
            val targetKey = replacement.cloudId ?: newCloudId ?: return
            mutable[targetKey] = replacement
            lastHydratedPointIds = mutable.keys.toSet()
            projectionSnapshotState.value = ProjectionSnapshot(
                version = projectionVersion.incrementAndGet(),
                byCloudId = mutable,
            )
        }
    }

    private fun expandWithRedirects(cloudIds: Set<String>): Set<String> = HashSet<String>(cloudIds.size * 2).apply {
        addAll(cloudIds)
        for (oldCloudId in cloudIds) {
            mediaRefreshCoordinator.resolveRedirect("$CLOUD_ID_PREFIX$oldCloudId")
                ?.removePrefix(CLOUD_ID_PREFIX)
                ?.takeIf { it.isNotEmpty() }
                ?.let(::add)
        }
    }

    private suspend fun refreshCloudIdsFromRoom(
        existingMap: Map<String, TimelineMediaProjection>,
        targetCloudIds: Set<String>,
    ): MutableMap<String, TimelineMediaProjection>? {
        val affected = targetCloudIds.mapNotNull { existingMap[it] }
        if (affected.isEmpty()) return null

        val cloudIdsToFetch = affected.mapNotNullTo(LinkedHashSet()) { it.cloudId }.toList()
        val rowsByCloud = if (cloudIdsToFetch.isNotEmpty()) {
            withContext(dispatchers.io) {
                mediaRepository.getAllByCloudIds(cloudIdsToFetch)
            }
        } else {
            emptyList()
        }
        val preferredByCloudId = remoteMediaHydrator.indexPreferredByCloudId(rowsByCloud)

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

        var updated: MutableMap<String, TimelineMediaProjection>? = null
        for (item in affected) {
            val oldKey = item.cloudId ?: continue
            val entity = preferredByCloudId[oldKey]
                ?: byIdMap[item.id]?.takeIf { it.cloudId != null }
            val replacement = entity?.toTimelineProjection()
            if (replacement != null && replacement != item) {
                val map = updated ?: existingMap.toMutableMap().also { updated = it }
                val newKey = replacement.cloudId ?: oldKey
                if (newKey != oldKey) {
                    map.remove(oldKey)
                }
                map[newKey] = replacement
            }
        }
        return updated
    }

    private fun buildSortedSlice(
        points: List<MapPhotoPoint>,
        projectionMap: Map<String, TimelineMediaProjection>,
    ): ImmutableList<TimelineMediaProjection> {
        if (points.isEmpty() || projectionMap.isEmpty()) return persistentListOf()
        val seen = HashSet<String>((points.size * 4) / 3 + 1)
        val slice = ArrayList<TimelineMediaProjection>(points.size)
        for (point in points) {
            val projection = projectionMap[point.cloudId] ?: continue
            val dedupeKey = projection.cloudId ?: projection.id
            if (seen.add(dedupeKey)) {
                slice.add(projection)
            }
        }
        slice.sortWith(BY_MONTH_COMPARATOR)
        return slice.toImmutableList()
    }

    private data class Viewport(val widthPx: Int = 0, val density: Float = 1f)

    private data class StackSheetInput(
        val stackIds: ImmutableSet<String>,
        val filtered: ImmutableList<MapPhotoPoint>,
        val snapshot: ProjectionSnapshot,
        val viewport: Viewport,
        val gridScale: TimelineGridScale,
    )

    private data class MonthStats(
        val totalCount: Int = 0,
        val availableMonths: ImmutableList<YearMonth> = persistentListOf(),
        val monthCounts: ImmutableMap<YearMonth, Int> = persistentMapOf(),
    )

    private data class LayoutResult(
        val isGridLoading: Boolean = true,
        val layout: TimelineLayoutIndex = TimelineLayoutIndex(),
    )

    private data class LoadStatus(
        val isLoading: Boolean = true,
        val isRefreshing: Boolean = false,
        val isOfflineNoCache: Boolean = false,
        val blockingErrorMessage: String? = null,
        val hasLoadedOnce: Boolean = false,
    )

    private data class ProjectionSnapshot(
        val version: Long = 0L,
        val byCloudId: Map<String, TimelineMediaProjection> = emptyMap(),
    )

    companion object {
        const val CAMERA_IDLE_DEBOUNCE_MS = 180L
        const val FOCUS_ZOOM = 16.0
        private const val MAX_HYDRATION_RETRIES = 1
        private const val CLOUD_ID_PREFIX = "cloud_"

        private val BY_MONTH_COMPARATOR: Comparator<TimelineMediaProjection> =
            compareByDescending<TimelineMediaProjection> { it.yearMonth }
                .thenByDescending { it.sortTimestamp }
                .thenByDescending { it.id }
    }
}

private fun MapPhotoPoint.toRemoteMediaSeed(): RemoteMediaSeed = RemoteMediaSeed(
    cloudId = cloudId,
    isVideo = isVideo,
    hasThumbnails = hasThumbnails,
    durationMs = durationMs,
    ratio = ratio,
    sortTimestamp = sortTimestamp,
    timezoneOffsetMinutes = timezoneOffsetMinutes,
)
