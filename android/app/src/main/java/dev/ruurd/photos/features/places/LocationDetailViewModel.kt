package dev.ruurd.photos.features.places

import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.MediaSelectionController
import dev.ruurd.photos.core.common.SelectionSummary
import dev.ruurd.photos.core.common.selectedAnalyzedCloudIdsOf
import dev.ruurd.photos.core.common.selectionSummaryOf
import dev.ruurd.photos.core.network.GridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryMapPreferencesSource
import dev.ruurd.photos.core.network.MapPreferencesSource
import dev.ruurd.photos.core.network.proto.LocationMediaItem
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.data.repository.RemoteTimelineProjectionSource
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.LocationContextLink
import dev.ruurd.photos.domain.model.LocationNotFoundException
import dev.ruurd.photos.domain.model.MapBounds
import dev.ruurd.photos.domain.model.MapInitialCamera
import dev.ruurd.photos.domain.model.MapStylePreset
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.domain.model.VisitedPlace
import dev.ruurd.photos.domain.model.isPlaceScope
import dev.ruurd.photos.domain.model.locationContextLinks
import dev.ruurd.photos.domain.model.toRemoteMediaSeed
import dev.ruurd.photos.domain.model.uploadTileStates
import dev.ruurd.photos.domain.repository.ExploreRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.MediaSelectionUseCase
import dev.ruurd.photos.domain.usecase.TimelineLayoutParams
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.io.IOException

@Immutable
data class LocationMapPoint(
    val cloudId: String,
    val locationId: Int,
    val latitude: Double,
    val longitude: Double,
)

@Immutable
data class LocationDetailUiState(
    val locationKey: String = "",
    val isPlace: Boolean = false,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val location: VisitedPlace? = null,
    val contextLinks: ImmutableList<LocationContextLink> = persistentListOf(),
    val itemCount: Int = 0,
    val mapPoints: ImmutableList<LocationMapPoint> = persistentListOf(),
    val layout: TimelineLayoutIndex = TimelineLayoutIndex(),
    val isOnline: Boolean = true,
    val serverUrl: String = "",
    val locationMissing: Boolean = false,
    val errorMessage: String? = null,
    val preferredStylePreset: MapStylePreset? = null,
)

fun extractLocationMapPoints(items: List<LocationMediaItem>): ImmutableList<LocationMapPoint> {
    if (items.isEmpty()) return persistentListOf()
    val points = ArrayList<LocationMapPoint>(items.size)
    for (item in items) {
        if (!item.hasLatitude() || !item.hasLongitude()) continue
        val lat = item.latitude
        val lon = item.longitude
        if (!lat.isFinite() || !lon.isFinite()) continue
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
        points += LocationMapPoint(
            cloudId = item.id,
            locationId = item.locationId,
            latitude = lat,
            longitude = lon,
        )
    }
    return if (points.isEmpty()) persistentListOf() else points.toImmutableList()
}

fun computeLocationMapCamera(
    points: List<LocationMapPoint>,
    paddingPx: Int = 96,
): MapInitialCamera? {
    if (points.isEmpty()) return null
    if (points.size == 1) {
        val point = points.first()
        return MapInitialCamera.Center(
            latitude = point.latitude,
            longitude = point.longitude,
            zoom = LOCATION_MAP_SINGLE_POINT_ZOOM,
        )
    }
    val bounds = computeLocationMapBounds(points) ?: return null
    return MapInitialCamera.FitBounds(
        bounds = bounds,
        paddingPx = paddingPx,
        maxZoom = LOCATION_MAP_MAX_ZOOM,
    )
}

fun computeLocationMapCamera(
    bounds: MapBounds?,
    singlePoint: LocationMapPoint?,
    paddingPx: Int = 96,
): MapInitialCamera? = when {
    singlePoint != null -> MapInitialCamera.Center(
        latitude = singlePoint.latitude,
        longitude = singlePoint.longitude,
        zoom = LOCATION_MAP_SINGLE_POINT_ZOOM,
    )

    bounds != null -> MapInitialCamera.FitBounds(
        bounds = bounds,
        paddingPx = paddingPx,
        maxZoom = LOCATION_MAP_MAX_ZOOM,
    )

    else -> null
}

fun computeLocationMapBounds(points: List<LocationMapPoint>): MapBounds? {
    if (points.isEmpty()) return null
    var minLat = Double.POSITIVE_INFINITY
    var maxLat = Double.NEGATIVE_INFINITY
    var minLon = Double.POSITIVE_INFINITY
    var maxLon = Double.NEGATIVE_INFINITY
    for (point in points) {
        if (point.latitude < minLat) minLat = point.latitude
        if (point.latitude > maxLat) maxLat = point.latitude
        if (point.longitude < minLon) minLon = point.longitude
        if (point.longitude > maxLon) maxLon = point.longitude
    }
    return MapBounds(
        west = minLon,
        south = minLat,
        east = maxLon,
        north = maxLat,
    )
}

/** Losslessly collapses exact duplicate `(locationId, latitude, longitude)` dots for non-place headers. */
internal fun dedupeExactLocationMapPoints(points: List<LocationMapPoint>): List<LocationMapPoint> {
    if (points.size <= 1) return points
    val seen = HashSet<Triple<Int, Double, Double>>((points.size * 4) / 3 + 1)
    val result = ArrayList<LocationMapPoint>(points.size)
    for (point in points) {
        if (seen.add(Triple(point.locationId, point.latitude, point.longitude))) {
            result += point
        }
    }
    return result
}

fun computeLocationMapFocusPoint(points: List<LocationMapPoint>): Pair<Double, Double>? {
    if (points.isEmpty()) return null
    val minLat = points.minOf { it.latitude }
    val maxLat = points.maxOf { it.latitude }
    val minLon = points.minOf { it.longitude }
    val maxLon = points.maxOf { it.longitude }
    return ((minLat + maxLat) / 2.0) to ((minLon + maxLon) / 2.0)
}

fun buildLocationMapFeatureCollection(points: List<LocationMapPoint>): FeatureCollection = FeatureCollection.fromFeatures(
    points.map { point ->
        Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude)).apply {
            addStringProperty(LOCATION_MAP_PROP_ID, point.cloudId)
            addNumberProperty(LOCATION_MAP_PROP_LOCATION_ID, point.locationId)
        }
    },
)

const val LOCATION_MAP_PROP_ID = "id"
const val LOCATION_MAP_PROP_LOCATION_ID = "locationId"
private const val LOCATION_MAP_SINGLE_POINT_ZOOM = 14.0
private const val LOCATION_MAP_MAX_ZOOM = 15.0

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class LocationDetailViewModel(
    private val locationKey: String,
    private val exploreRepository: ExploreRepository,
    mediaRepository: MediaRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    remoteMediaHydrator: RemoteMediaHydrator,
    private val calculateTimelineLayoutUseCase: CalculateTimelineLayoutUseCase,
    uploadQueueStore: UploadQueueStore,
    private val dispatchers: AppDispatchers,
    private val selectionUseCase: MediaSelectionUseCase? = null,
    val imageRevisions: StateFlow<ImmutableMap<String, Int>> = MutableStateFlow(persistentMapOf()),
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    serverUrlFlow: StateFlow<String> = MutableStateFlow(""),
    initialWidthPx: Int = 0,
    initialDensity: Float = 1f,
    private val upsertRefreshDebounceMs: Long = UPSERT_REFRESH_DEBOUNCE_MS,
    private val gridScalePreferencesSource: GridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
    mapPreferencesSource: MapPreferencesSource = InMemoryMapPreferencesSource(),
) : ViewModel() {

    val isPlace: Boolean = isPlaceScope(locationKey)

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

    private val viewportWithGridScale = combine(
        viewport,
        gridScalePreferencesSource.preferences
            .map { it.gridScale(GridScaleViewer.LOCATION) }
            .distinctUntilChanged(),
    ) { currentViewport, gridScale ->
        currentViewport to gridScale
    }

    private val locationState = MutableStateFlow<VisitedPlace?>(null)
    private val contextLinksState = MutableStateFlow<ImmutableList<LocationContextLink>>(persistentListOf())
    private val mapPointsState = MutableStateFlow<ImmutableList<LocationMapPoint>>(persistentListOf())
    private val isRefreshingState = MutableStateFlow(false)
    private val locationMissingState = MutableStateFlow(false)
    private val errorMessageState = MutableStateFlow<String?>(null)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var hasLoadedOnce = false
    private var refreshPending = false
    private var pendingForce = false
    private var pendingUserTriggered = false
    private var refreshDirty = false
    private var fingerprintEpoch = 0L
    private var lastRemoteItems: List<LocationMediaItem>? = null
    private val isUiActive = MutableStateFlow(false)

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

    private val layoutState: Flow<LayoutResult> = combine(
        projectionSource.state,
        viewportWithGridScale,
    ) { projectionState, viewportWithScale -> projectionState to viewportWithScale }
        .mapLatest { (projectionState, viewportWithScale) ->
            val (currentViewport, gridScale) = viewportWithScale
            currentCoroutineContext().ensureActive()
            val loaded = projectionState as? TimelineProjectionState.Loaded
            val items = loaded?.items ?: persistentListOf()
            if (loaded == null || currentViewport.widthPx <= 0) {
                LayoutResult(
                    isLoading = loaded == null,
                    hasLoaded = loaded != null,
                    itemCount = items.size,
                    layout = TimelineLayoutIndex(gridScale = gridScale),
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
                    isLoading = false,
                    hasLoaded = true,
                    itemCount = items.size,
                    layout = layout,
                )
            }
        }
        .flowOn(dispatchers.default)

    private val headerState = combine(
        locationState,
        contextLinksState,
        mapPointsState,
    ) { location, contextLinks, mapPoints ->
        HeaderSlice(
            location = location,
            contextLinks = contextLinks,
            mapPoints = mapPoints,
        )
    }

    private val statusState = combine(
        isRefreshingState,
        locationMissingState,
        errorMessageState,
    ) { refreshing, missing, error ->
        StatusSlice(
            isRefreshing = refreshing,
            locationMissing = missing,
            errorMessage = error,
        )
    }

    private val environmentState = combine(
        isOnlineFlow,
        serverUrlFlow,
        mapPreferencesSource.preferences
            .map { it.stylePreset }
            .distinctUntilChanged(),
    ) { online, serverUrl, stylePreset ->
        EnvironmentSlice(
            isOnline = online,
            serverUrl = serverUrl,
            preferredStylePreset = stylePreset,
        )
    }

    val uiState: StateFlow<LocationDetailUiState> = combine(
        layoutState,
        headerState,
        statusState,
        environmentState,
    ) { layoutResult, header, status, env ->
        LocationDetailUiState(
            locationKey = locationKey,
            isPlace = isPlace,
            isLoading = !status.locationMissing && layoutResult.isLoading,
            isRefreshing = status.isRefreshing,
            location = header.location,
            contextLinks = header.contextLinks,
            itemCount = if (layoutResult.hasLoaded) {
                layoutResult.itemCount
            } else {
                header.location?.photoCount?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0
            },
            mapPoints = header.mapPoints,
            layout = layoutResult.layout,
            isOnline = env.isOnline,
            serverUrl = env.serverUrl,
            locationMissing = status.locationMissing,
            errorMessage = status.errorMessage,
            preferredStylePreset = env.preferredStylePreset,
        )
    }
        .onEach { state ->
            if (!state.isLoading && selection.state.value.isSelectionMode) {
                selection.pruneTo(state.layout.itemOffsets.keys)
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = uiSharingStarted,
            initialValue = LocationDetailUiState(
                locationKey = locationKey,
                isPlace = isPlace,
            ),
        )

    val uploadStates: StateFlow<ImmutableMap<String, UploadTileState>> = uploadQueueStore.observeAll()
        .map(::uploadTileStates)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentMapOf())

    init {
        viewModelScope.launch {
            isOnlineFlow.collect { online ->
                if (online &&
                    (
                        !hasLoadedOnce ||
                            errorMessageState.value != null ||
                            (refreshDirty && isUiActive.value)
                        )
                ) {
                    refreshInternal(force = refreshDirty, userTriggered = false)
                } else if (!online && !hasLoadedOnce) {
                    errorMessageState.value = "You're offline. Connect to load this location."
                    if (projectionSource.state.value !is TimelineProjectionState.Loaded) {
                        clearRemoteFingerprint()
                        projectionSource.setItems(persistentListOf())
                    }
                }
            }
        }

        viewModelScope.launch {
            mediaRefreshCoordinator.cloudItemsChanges
                .filter { it.deleted.isNotEmpty() }
                .collect { change ->
                    clearRemoteFingerprint()
                    refreshDirty = true
                    val deleted = change.deleted
                    val currentPoints = mapPointsState.value
                    if (currentPoints.any { it.cloudId in deleted }) {
                        mapPointsState.value = currentPoints
                            .filterNot { it.cloudId in deleted }
                            .toImmutableList()
                    }
                }
        }

        viewModelScope.launch {
            mediaRefreshCoordinator.localCopiesRemoved
                .filter { it.isNotEmpty() }
                .collect { clearRemoteFingerprint() }
        }

        viewModelScope.launch {
            mediaRefreshCoordinator.redirectedMediaIds.collect { (oldMediaId, newMediaId) ->
                if (!oldMediaId.startsWith(CLOUD_ID_PREFIX) ||
                    !newMediaId.startsWith(CLOUD_ID_PREFIX)
                ) {
                    return@collect
                }
                val oldCloudId = oldMediaId.removePrefix(CLOUD_ID_PREFIX)
                val newCloudId = newMediaId.removePrefix(CLOUD_ID_PREFIX)
                if (oldCloudId.isEmpty() || newCloudId.isEmpty() || oldCloudId == newCloudId) {
                    return@collect
                }
                val currentPoints = mapPointsState.value
                if (currentPoints.any { it.cloudId == oldCloudId }) {
                    mapPointsState.value = currentPoints.map { point ->
                        if (point.cloudId == oldCloudId) point.copy(cloudId = newCloudId) else point
                    }.toImmutableList()
                }
                val currentLocation = locationState.value
                if (currentLocation?.thumbnailId == oldCloudId) {
                    locationState.value = currentLocation.copy(thumbnailId = newCloudId)
                }
            }
        }

        viewModelScope.launch {
            var wasActive = false
            isUiActive.collect { isActive ->
                if (isActive && !wasActive && refreshDirty && isOnlineFlow.value) {
                    refreshInternal(force = true, userTriggered = false)
                }
                wasActive = isActive
            }
        }

        // Coalesce back-to-back upserts (e.g. GPS edit or undo) into a single refresh while
        // keeping existing items visible; defer while off-screen.
        viewModelScope.launch {
            mediaRefreshCoordinator.cloudItemsChanges
                .filter { it.upserted.isNotEmpty() }
                .debounce(upsertRefreshDebounceMs)
                .collect {
                    if (isUiActive.value && isOnlineFlow.value) {
                        refreshInternal(force = true, userTriggered = false)
                    } else {
                        refreshDirty = true
                    }
                }
        }
    }

    fun onResume() {
        if (!isOnlineFlow.value || isRefreshingState.value) return
        if (refreshDirty) {
            viewModelScope.launch { refreshInternal(force = true, userTriggered = false) }
        } else if (!hasLoadedOnce) {
            viewModelScope.launch { refreshInternal(force = false, userTriggered = false) }
        }
    }

    fun refresh() {
        viewModelScope.launch { refreshInternal(force = true, userTriggered = true) }
    }

    fun onViewportChanged(widthPx: Int, density: Float) {
        if (widthPx <= 0 || density <= 0f) return
        val current = viewport.value
        if (current.widthPx != widthPx || current.density != density) {
            viewport.value = Viewport(widthPx, density)
        }
    }

    fun previewGridScale(gridScale: TimelineGridScale) {
        if (gridScalePreferencesSource.preferences.value.gridScale(GridScaleViewer.LOCATION) != gridScale) {
            gridScalePreferencesSource.previewGridScale(GridScaleViewer.LOCATION, gridScale)
        }
    }

    fun commitGridScale(gridScale: TimelineGridScale) {
        viewModelScope.launch {
            gridScalePreferencesSource.commitGridScale(GridScaleViewer.LOCATION, gridScale)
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

    private suspend fun refreshInternal(
        force: Boolean,
        userTriggered: Boolean,
    ) {
        if (isRefreshingState.value) {
            refreshPending = true
            if (force) pendingForce = true
            if (userTriggered) pendingUserTriggered = true
            return
        }
        if (!isOnlineFlow.value) {
            val message = "You're offline. Connect to refresh this location."
            if (projectionSource.state.value !is TimelineProjectionState.Loaded) {
                errorMessageState.value = message
                clearRemoteFingerprint()
                projectionSource.setItems(persistentListOf())
            } else if (userTriggered) {
                _messages.tryEmit(message)
            }
            return
        }

        var currentForce = force
        var currentUserTriggered = userTriggered
        isRefreshingState.value = true
        try {
            do {
                refreshPending = false
                pendingForce = false
                pendingUserTriggered = false
                exploreRepository.getLocationDetails(locationKey, force = currentForce).fold(
                    onSuccess = { details ->
                        hasLoadedOnce = true
                        refreshDirty = false
                        locationMissingState.value = false
                        errorMessageState.value = null
                        locationState.value = details.location
                        contextLinksState.value = locationContextLinks(details.location)
                        val nextItems = details.items
                        val previousRemoteItems = lastRemoteItems
                        val compareEpoch = fingerprintEpoch
                        val isLoaded = projectionSource.state.value is TimelineProjectionState.Loaded
                        val shouldUpdate = withContext(dispatchers.default) {
                            !isLoaded || previousRemoteItems != nextItems
                        }
                        val invalidatedDuringCompare = fingerprintEpoch != compareEpoch
                        if (shouldUpdate || invalidatedDuringCompare) {
                            val (nextPoints, seeds) = withContext(dispatchers.default) {
                                extractLocationMapPoints(nextItems) to
                                    nextItems.map(LocationMediaItem::toRemoteMediaSeed)
                            }
                            mapPointsState.value = nextPoints
                            if (fingerprintEpoch == compareEpoch) {
                                lastRemoteItems = nextItems.toList()
                            }
                            projectionSource.hydrateAndSetSeeds(seeds)
                        }
                    },
                    onFailure = { error ->
                        if (error is LocationNotFoundException) {
                            hasLoadedOnce = true
                            refreshDirty = false
                            clearRemoteFingerprint()
                            locationMissingState.value = true
                            locationState.value = null
                            contextLinksState.value = persistentListOf()
                            mapPointsState.value = persistentListOf()
                            errorMessageState.value = null
                            projectionSource.setItems(persistentListOf())
                        } else {
                            val message = if (error is IOException) {
                                "Couldn't reach server. Check your connection and try again."
                            } else {
                                "Couldn't load location."
                            }
                            if (projectionSource.state.value !is TimelineProjectionState.Loaded) {
                                errorMessageState.value = message
                                clearRemoteFingerprint()
                                projectionSource.setItems(persistentListOf())
                            } else if (currentUserTriggered) {
                                _messages.tryEmit(message)
                            }
                        }
                    },
                )
                currentForce = pendingForce
                currentUserTriggered = pendingUserTriggered
            } while (refreshPending && isOnlineFlow.value)
        } catch (e: CancellationException) {
            throw e
        } finally {
            refreshPending = false
            pendingForce = false
            pendingUserTriggered = false
            isRefreshingState.value = false
        }
    }

    private fun clearRemoteFingerprint() {
        lastRemoteItems = null
        fingerprintEpoch++
    }

    private data class Viewport(val widthPx: Int = 0, val density: Float = 1f)

    private data class LayoutResult(
        val isLoading: Boolean,
        val hasLoaded: Boolean,
        val itemCount: Int,
        val layout: TimelineLayoutIndex,
    )

    private data class HeaderSlice(
        val location: VisitedPlace?,
        val contextLinks: ImmutableList<LocationContextLink>,
        val mapPoints: ImmutableList<LocationMapPoint>,
    )

    private data class StatusSlice(
        val isRefreshing: Boolean,
        val locationMissing: Boolean,
        val errorMessage: String?,
    )

    private data class EnvironmentSlice(
        val isOnline: Boolean,
        val serverUrl: String,
        val preferredStylePreset: MapStylePreset?,
    )

    companion object {
        const val UPSERT_REFRESH_DEBOUNCE_MS = 250L
        private const val CLOUD_ID_PREFIX = "cloud_"
    }
}
