package dev.ruurd.photos.features.map

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberStandardBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.SingletonImageLoader
import dev.ruurd.photos.core.common.MediaSelectionState
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.MapLayerMode
import dev.ruurd.photos.domain.model.MapStylePreset
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.domain.model.resolveMapStylePreset
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.features.albums.AlbumPickerActions
import dev.ruurd.photos.features.albums.AlbumPickerUiState
import dev.ruurd.photos.features.map.components.MapLibreView
import dev.ruurd.photos.features.map.components.MapMarkerController
import dev.ruurd.photos.features.map.components.applyMapCamera
import dev.ruurd.photos.features.map.components.registerMapPhotoLayers
import dev.ruurd.photos.features.map.components.updateMapPhotoSource
import dev.ruurd.photos.features.timeline.components.JustifiedMediaGrid
import dev.ruurd.photos.features.timeline.components.PendingScrollSignal
import dev.ruurd.photos.features.timeline.components.SelectionBottomSheetPeekHeight
import dev.ruurd.photos.features.timeline.components.SelectionChrome
import dev.ruurd.photos.features.timeline.components.rememberTimelineLazyListState
import dev.ruurd.photos.features.timeline.components.scrollToMediaIfNeeded
import dev.ruurd.photos.ui.components.DateRangeFilterHelpers
import dev.ruurd.photos.ui.components.DateRangeFilterSheet
import dev.ruurd.photos.ui.theme.PhotosRadii
import dev.ruurd.photos.ui.theme.photosColorScheme
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import java.text.NumberFormat
import kotlin.math.abs

@Stable
class PendingMapFocusSignal {
    private val _requests = MutableSharedFlow<Pair<Double, Double>>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val requests: SharedFlow<Pair<Double, Double>> = _requests.asSharedFlow()

    fun request(latitude: Double, longitude: Double) {
        _requests.tryEmit(latitude to longitude)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun clear() {
        _requests.resetReplayCache()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MapScreen(
    viewModel: MapViewModel,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    onBack: () -> Unit,
    onMediaClick: (mediaId: String, sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    modifier: Modifier = Modifier,
    hiddenMediaId: String? = null,
    pendingScrollSignal: PendingScrollSignal? = null,
    pendingFocusSignal: PendingMapFocusSignal? = null,
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit = {},
    onOpenAlbum: (albumId: String) -> Unit = {},
    onAlbumCreated: (albumId: String) -> Unit = {},
    onFindSimilar: ((cloudIds: List<String>) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsState()
    val featureData by viewModel.featureData.collectAsState()
    val cameraCommand by viewModel.cameraCommand.collectAsState()
    val imageRevisions by viewModel.imageRevisions.collectAsState()
    val uploadStates by viewModel.uploadStates.collectAsState()

    val isDarkTheme = isSystemInDarkTheme()
    val resolvedStylePreset = resolveMapStylePreset(uiState.preferredStylePreset, isDarkTheme)
    val mapColorScheme = photosColorScheme(darkTheme = resolvedStylePreset.isDark)
    val mapLightColorScheme = photosColorScheme(darkTheme = false)
    val dotsPrimaryColorArgb = mapColorScheme.primary.toArgb()
    val badgePrimaryColorArgb = mapLightColorScheme.primary.toArgb()
    val context = LocalContext.current
    val density = LocalDensity.current.density

    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val sheetPeekHeight = MAP_SHEET_PEEK_HEIGHT + navBarBottom
    val mapFitTopPaddingPx = with(LocalDensity.current) { (statusBarHeight + 68.dp).roundToPx() }
    val mapFitBottomPaddingPx = with(LocalDensity.current) { (sheetPeekHeight + 24.dp).roundToPx() }

    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val listState = rememberTimelineLazyListState()

    val selectionState = viewModel.selection.state.collectAsState()
    val isSelectionMode by remember(selectionState) {
        derivedStateOf { selectionState.value.isSelectionMode }
    }

    var showDateFilterSheet by remember { mutableStateOf(false) }
    var showLayersSheet by remember { mutableStateOf(false) }
    var mapInstance by remember { mutableStateOf<MapLibreMap?>(null) }
    var activeStyle by remember { mutableStateOf<Style?>(null) }
    var lastPushedFeatureGen by remember { mutableLongStateOf(-1L) }
    var lastRegisteredLayerMode by remember { mutableStateOf<MapLayerMode?>(null) }
    var pendingViewerLaunchJob by remember { mutableStateOf<Job?>(null) }
    var cameraBearing by remember { mutableDoubleStateOf(0.0) }
    var hasLocationPermission by remember { mutableStateOf(hasMapLocationPermission(context)) }
    var pendingZoomToLocation by remember { mutableStateOf(false) }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            hasMapLocationPermission(context)
        hasLocationPermission = granted
        if (granted) {
            val map = mapInstance
            val style = activeStyle
            if (map != null && style != null && style.isFullyLoaded) {
                enableUserLocationDot(context, map, style)
                if (pendingZoomToLocation) {
                    pendingZoomToLocation = false
                    zoomToUserLocation(
                        context = context,
                        map = map,
                        onUnavailable = {
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar("Current location unavailable")
                            }
                        },
                    )
                }
            }
        } else {
            pendingZoomToLocation = false
        }
    }

    val latestServerUrl by rememberUpdatedState(uiState.serverUrl)
    val markerController = remember(context, viewModel, density) {
        MapMarkerController(
            context = context.applicationContext,
            imageLoader = SingletonImageLoader.get(context.applicationContext),
            scope = coroutineScope,
            lookupThumbnail = viewModel::markerLookupFor,
            getBaseUrl = { latestServerUrl },
            density = density,
        )
    }

    DisposableEffect(markerController) {
        onDispose {
            markerController.dispose()
        }
    }

    val bottomSheetState = rememberStandardBottomSheetState(
        initialValue = SheetValue.PartiallyExpanded,
        skipHiddenState = true,
    )
    val scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = bottomSheetState)

    val isSheetExpanded by remember {
        derivedStateOf {
            bottomSheetState.currentValue == SheetValue.Expanded ||
                bottomSheetState.targetValue == SheetValue.Expanded
        }
    }
    val settledSheetBottomInset by remember(sheetPeekHeight) {
        derivedStateOf {
            if (bottomSheetState.currentValue == SheetValue.PartiallyExpanded) {
                sheetPeekHeight + 8.dp
            } else {
                0.dp
            }
        }
    }

    // Defer projectionSource.setItems() and layout calculation until the sheet leaves peek.
    LaunchedEffect(isSheetExpanded) {
        viewModel.setSheetShowingGrid(isSheetExpanded)
    }

    // Re-check repository dirty flag on resume (e.g., returning from viewer after a GPS edit).
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    // Re-register GL source and layers when active style, layer mode, or map-style colors change.
    LaunchedEffect(activeStyle, uiState.layerMode, dotsPrimaryColorArgb, badgePrimaryColorArgb) {
        val style = activeStyle ?: return@LaunchedEffect
        if (!style.isFullyLoaded) return@LaunchedEffect
        val previousMode = lastRegisteredLayerMode
        registerMapPhotoLayers(
            style = style,
            stylePreset = resolvedStylePreset,
            layerMode = uiState.layerMode,
            primaryColorArgb = dotsPrimaryColorArgb,
            featureCollection = featureData.featureCollection,
            density = density,
            badgePrimaryColorArgb = badgePrimaryColorArgb,
        )
        lastPushedFeatureGen = featureData.generation
        lastRegisteredLayerMode = uiState.layerMode
        if (uiState.layerMode == MapLayerMode.MARKERS) {
            markerController.onStyleLoaded(style, featureData.generation)
            mapInstance?.let { map ->
                markerController.syncVisibleMarkers(
                    map = map,
                    style = style,
                    generation = featureData.generation,
                    awaitTiles = true,
                )
            }
        } else if (previousMode == MapLayerMode.MARKERS) {
            markerController.detachFromStyle(style)
        }
    }

    // Activate Google-Maps-style blue dot whenever style is ready and location permission is granted.
    LaunchedEffect(mapInstance, activeStyle, hasLocationPermission) {
        val map = mapInstance ?: return@LaunchedEffect
        val style = activeStyle ?: return@LaunchedEffect
        if (!style.isFullyLoaded || !hasLocationPermission) return@LaunchedEffect
        enableUserLocationDot(context, map, style)
    }

    // Update GeoJSON source only when the filtered dataset changes (never on pan/zoom).
    LaunchedEffect(activeStyle, featureData) {
        val style = activeStyle ?: return@LaunchedEffect
        if (!style.isFullyLoaded) return@LaunchedEffect
        if (featureData.generation == lastPushedFeatureGen) return@LaunchedEffect
        updateMapPhotoSource(style, featureData.featureCollection)
        lastPushedFeatureGen = featureData.generation
        if (uiState.layerMode == MapLayerMode.MARKERS) {
            markerController.onGenerationChanged(featureData.generation)
            mapInstance?.let { map ->
                markerController.syncVisibleMarkers(
                    map = map,
                    style = style,
                    generation = featureData.generation,
                    awaitTiles = true,
                )
            }
        }
    }

    // Apply explicit camera commands (Fit all, View all, flyTo).
    LaunchedEffect(mapInstance, cameraCommand) {
        val map = mapInstance ?: return@LaunchedEffect
        val command = cameraCommand ?: return@LaunchedEffect
        applyMapCamera(
            map = map,
            camera = command.camera,
            animate = command.animate,
            topPaddingPx = mapFitTopPaddingPx,
            bottomPaddingPx = mapFitBottomPaddingPx,
        )
        viewModel.consumeCameraCommand(command.id)
    }

    // Receive fly-to requests from an already-open MapRoute viewer.
    if (pendingFocusSignal != null) {
        LaunchedEffect(pendingFocusSignal) {
            pendingFocusSignal.requests.collect { (lat, lon) ->
                viewModel.flyTo(lat, lon)
                pendingFocusSignal.clear()
                if (bottomSheetState.currentValue == SheetValue.Expanded) {
                    bottomSheetState.partialExpand()
                }
            }
        }
    }

    if (pendingScrollSignal != null) {
        val latestLayout by rememberUpdatedState(uiState.layout)
        LaunchedEffect(pendingScrollSignal, uiState.isGridLoading) {
            if (uiState.isGridLoading) return@LaunchedEffect
            pendingScrollSignal.requests.collect { mediaId ->
                listState.scrollToMediaIfNeeded(
                    mediaId = mediaId,
                    layout = latestLayout,
                )
                pendingScrollSignal.clear()
            }
        }
    }

    // BackHandler precedence (lowest -> highest): collapse sheet -> clear selection.
    BackHandler(enabled = isSheetExpanded && !isSelectionMode) {
        coroutineScope.launch { bottomSheetState.partialExpand() }
    }
    BackHandler(enabled = isSelectionMode) {
        viewModel.clearSelection()
    }

    val showFullScreenStatus = uiState.isOfflineNoCache ||
        uiState.isEmptyLibrary ||
        uiState.blockingErrorMessage != null

    val dateRangeLabel = remember(uiState.dateRange) {
        DateRangeFilterHelpers.formatDateRangeLabel(
            startDate = uiState.dateRange.startDate,
            endDate = uiState.dateRange.endDate,
            startGranularity = uiState.dateRange.startGranularity,
            endGranularity = uiState.dateRange.endGranularity,
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        if (showFullScreenStatus) {
            MapFullScreenStatus(
                uiState = uiState,
                statusBarHeight = statusBarHeight,
                onBack = onBack,
                onRetry = viewModel::refresh,
            )
        } else {
            BottomSheetScaffold(
                scaffoldState = scaffoldState,
                sheetPeekHeight = sheetPeekHeight,
                sheetSwipeEnabled = !isSelectionMode,
                sheetShape = RoundedCornerShape(
                    topStart = PhotosRadii.Sheet,
                    topEnd = PhotosRadii.Sheet,
                ),
                sheetContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                sheetContentColor = MaterialTheme.colorScheme.onSurface,
                sheetTonalElevation = 0.dp,
                sheetDragHandle = null,
                sheetContent = {
                    MapSheetContent(
                        uiState = uiState,
                        dateRangeLabel = dateRangeLabel,
                        isExpanded = isSheetExpanded,
                        isSelectionMode = isSelectionMode,
                        selectionState = selectionState,
                        imageRevisions = imageRevisions,
                        uploadStates = uploadStates,
                        listState = listState,
                        hiddenMediaId = hiddenMediaId,
                        navBarBottom = navBarBottom,
                        onToggleExpand = {
                            coroutineScope.launch {
                                if (isSheetExpanded) {
                                    bottomSheetState.partialExpand()
                                } else {
                                    bottomSheetState.expand()
                                }
                            }
                        },
                        onClearDateRange = viewModel::clearDateRange,
                        onOpenDateRange = { showDateFilterSheet = true },
                        onViewAllPhotos = {
                            viewModel.fitAll()
                            coroutineScope.launch { bottomSheetState.partialExpand() }
                        },
                        onViewportChanged = viewModel::onViewportChanged,
                        onMediaClick = onMediaClick,
                        onGridScaleChange = viewModel::previewGridScale,
                        onGridScaleCommit = viewModel::commitGridScale,
                        onSelectionStart = viewModel::startSelection,
                        onSelectionExtend = viewModel::extendSelectionTo,
                        onToggleSelection = viewModel::toggleSelection,
                    )
                },
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    MapLibreView(
                        stylePreset = resolvedStylePreset,
                        initialCamera = uiState.initialCamera,
                        fitBoundsTopPaddingPx = mapFitTopPaddingPx,
                        fitBoundsBottomPaddingPx = mapFitBottomPaddingPx,
                        attributionBottomInset = settledSheetBottomInset,
                        onMapReady = { map -> mapInstance = map },
                        onStyleLoaded = { style ->
                            activeStyle = style
                        },
                        onCameraIdle = { bounds, _ ->
                            viewModel.onCameraIdle(bounds)
                        },
                        onBearingChanged = { bearing ->
                            cameraBearing = bearing
                        },
                        onMapIdle = {
                            val map = mapInstance
                            val style = activeStyle
                            if (map != null && style != null && style.isFullyLoaded &&
                                uiState.layerMode == MapLayerMode.MARKERS
                            ) {
                                markerController.syncVisibleMarkers(map, style, featureData.generation)
                            }
                        },
                        onMapClick = { latLng ->
                            val map = mapInstance
                            val style = activeStyle
                            if (map != null && style != null && style.isFullyLoaded &&
                                uiState.layerMode == MapLayerMode.MARKERS
                            ) {
                                markerController.handleMapClick(
                                    map = map,
                                    style = style,
                                    point = latLng,
                                    onExpandCluster = { camera ->
                                        applyMapCamera(
                                            map = map,
                                            camera = camera,
                                            animate = true,
                                            topPaddingPx = mapFitTopPaddingPx,
                                            bottomPaddingPx = mapFitBottomPaddingPx,
                                        )
                                    },
                                    onOpenStack = { cloudIds ->
                                        viewModel.openStackSheet(cloudIds)
                                    },
                                    onOpenItem = { cloudId ->
                                        pendingViewerLaunchJob?.cancel()
                                        pendingViewerLaunchJob = coroutineScope.launch {
                                            val mediaId = viewModel.prepareItemForViewer(cloudId)
                                            onMediaClick(mediaId, null, TileCornerRadii.Zero)
                                        }
                                    },
                                )
                            }
                        },
                        onLowMemory = markerController::clearCache,
                        onCanRemoveUnusedStyleImage = markerController::canRemoveUnusedStyleImage,
                        modifier = Modifier.fillMaxSize(),
                    )

                    // Overlay controls follow the map style's lightness (light vs dark),
                    // independent of the app's system theme.
                    MaterialTheme(colorScheme = mapColorScheme) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            MapFloatingTopBar(
                                hasDateFilter = !uiState.dateRange.isEmpty,
                                onBack = onBack,
                                onOpenDateFilter = { showDateFilterSheet = true },
                                onOpenLayers = { showLayersSheet = true },
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .fillMaxWidth()
                                    .padding(
                                        top = statusBarHeight + 12.dp,
                                        start = 16.dp,
                                        end = 16.dp,
                                    ),
                            )

                            AnimatedVisibility(
                                visible = !isSheetExpanded,
                                enter = fadeIn(),
                                exit = fadeOut(),
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 16.dp, bottom = sheetPeekHeight + 16.dp),
                            ) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    AnimatedVisibility(
                                        visible = abs(cameraBearing) > 0.5 && abs(cameraBearing - 360.0) > 0.5,
                                        enter = fadeIn() + scaleIn(),
                                        exit = fadeOut() + scaleOut(),
                                    ) {
                                        MapCompassButton(
                                            bearingDegrees = cameraBearing,
                                            onClick = {
                                                val map = mapInstance ?: return@MapCompassButton
                                                val reset = CameraPosition.Builder(map.cameraPosition)
                                                    .bearing(0.0)
                                                    .tilt(0.0)
                                                    .build()
                                                map.animateCamera(CameraUpdateFactory.newCameraPosition(reset))
                                            },
                                        )
                                    }

                                    MapControlCircleButton(
                                        onClick = {
                                            val map = mapInstance ?: return@MapControlCircleButton
                                            val style = activeStyle
                                            if (hasMapLocationPermission(context)) {
                                                hasLocationPermission = true
                                                if (style != null && style.isFullyLoaded) {
                                                    enableUserLocationDot(context, map, style)
                                                }
                                                zoomToUserLocation(
                                                    context = context,
                                                    map = map,
                                                    onUnavailable = {
                                                        coroutineScope.launch {
                                                            snackbarHostState.showSnackbar(
                                                                "Current location unavailable",
                                                            )
                                                        }
                                                    },
                                                )
                                            } else {
                                                pendingZoomToLocation = true
                                                locationPermissionLauncher.launch(
                                                    arrayOf(
                                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                                        Manifest.permission.ACCESS_COARSE_LOCATION,
                                                    ),
                                                )
                                            }
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.MyLocation,
                                            contentDescription = "My location",
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                            }

                            AnimatedVisibility(
                                visible = uiState.isLoading && uiState.totalCount == 0,
                                enter = fadeIn(),
                                exit = fadeOut(),
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(bottom = sheetPeekHeight / 2),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(PhotosRadii.Card),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shadowElevation = 4.dp,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            strokeWidth = 2.5.dp,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Text(
                                            text = "Loading map…",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (isSelectionMode) {
            SelectionChrome(
                selection = selectionState,
                summary = viewModel::selectionSummary,
                snackbarHostState = snackbarHostState,
                snackbarScope = coroutineScope,
                albumPickerState = albumPickerState,
                albumPickerActions = albumPickerActions,
                onShare = viewModel::shareSelection,
                onBackUp = viewModel::backUpSelection,
                onDelete = viewModel::deleteSelection,
                isOnline = uiState.isOnline,
                onUndoAvailable = onUndoAvailable,
                onSelectAll = viewModel::selectAll,
                onClear = viewModel::clearSelection,
                onFindSimilar = onFindSimilar?.let { callback ->
                    {
                        val cloudIds = viewModel.selectedAnalyzedCloudIds()
                        if (cloudIds.isNotEmpty()) {
                            viewModel.clearSelection()
                            callback(cloudIds)
                        }
                    }
                },
                onOpenAlbum = onOpenAlbum,
                onAlbumCreated = onAlbumCreated,
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    bottom = if (isSelectionMode) {
                        SelectionBottomSheetPeekHeight + 8.dp
                    } else {
                        sheetPeekHeight + 8.dp
                    },
                    start = 16.dp,
                    end = 16.dp,
                ),
        )
    }

    if (showDateFilterSheet) {
        DateRangeFilterSheet(
            initialSelection = uiState.dateRange,
            availableMonths = uiState.availableMonths,
            monthCounts = uiState.monthCounts,
            onPreview = viewModel::applyDateRange,
            onApply = { selection ->
                viewModel.applyDateRange(selection)
                showDateFilterSheet = false
            },
            onDismiss = { showDateFilterSheet = false },
            isRangesLoading = uiState.isLoading,
            onRetryLoadRanges = viewModel::refresh,
        )
    }

    if (showLayersSheet) {
        MapLayersSheet(
            layerMode = uiState.layerMode,
            preferredStylePreset = uiState.preferredStylePreset,
            onLayerModeSelected = viewModel::setLayerMode,
            onStylePresetSelected = viewModel::setStylePreset,
            onDismiss = { showLayersSheet = false },
        )
    }

    val stackSheet = uiState.stackSheet
    if (stackSheet != null) {
        MapStackBottomSheet(
            stackSheet = stackSheet,
            serverUrl = uiState.serverUrl,
            imageRevisions = imageRevisions,
            uploadStates = uploadStates,
            navBarBottom = navBarBottom,
            onViewportChanged = viewModel::onViewportChanged,
            onMediaClick = { mediaId ->
                val stackCloudIds = stackSheet.cloudIds
                viewModel.openStackItemInViewer(stackCloudIds)
                onMediaClick(mediaId, null, TileCornerRadii.Zero)
            },
            onGridScaleChange = viewModel::previewGridScale,
            onGridScaleCommit = viewModel::commitGridScale,
            onDismiss = viewModel::dismissStackSheet,
        )
    }
}

@Composable
private fun MapFloatingTopBar(
    hasDateFilter: Boolean,
    onBack: () -> Unit,
    onOpenDateFilter: () -> Unit,
    onOpenLayers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        MapControlCircleButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                modifier = Modifier.size(22.dp),
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                MapControlCircleButton(
                    onClick = onOpenDateFilter,
                    containerColor = if (hasDateFilter) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (hasDateFilter) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DateRange,
                        contentDescription = "Date range filter",
                        modifier = Modifier.size(22.dp),
                    )
                }
                if (hasDateFilter) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 6.dp, end = 6.dp)
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }

            MapControlCircleButton(onClick = onOpenLayers) {
                Icon(
                    imageVector = Icons.Outlined.Layers,
                    contentDescription = "Map layers and style",
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun MapControlCircleButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = containerColor.copy(alpha = 0.94f),
        contentColor = contentColor,
        shadowElevation = 4.dp,
        modifier = modifier.size(48.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
private fun MapCompassButton(
    bearingDegrees: Double,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MapControlCircleButton(
        onClick = onClick,
        modifier = modifier,
    ) {
        Canvas(
            modifier = Modifier
                .size(24.dp)
                .graphicsLayer { rotationZ = -bearingDegrees.toFloat() },
        ) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val halfWidth = size.width * 0.16f
            val tipMargin = size.height * 0.08f
            val northPath = Path().apply {
                moveTo(cx, tipMargin)
                lineTo(cx + halfWidth, cy)
                lineTo(cx - halfWidth, cy)
                close()
            }
            val southPath = Path().apply {
                moveTo(cx, size.height - tipMargin)
                lineTo(cx + halfWidth, cy)
                lineTo(cx - halfWidth, cy)
                close()
            }
            drawPath(path = northPath, color = COMPASS_NORTH_COLOR)
            drawPath(path = southPath, color = COMPASS_SOUTH_COLOR)
        }
    }
}

private fun hasMapLocationPermission(context: Context): Boolean {
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
    val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
    return fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED
}

@SuppressLint("MissingPermission")
private fun enableUserLocationDot(
    context: Context,
    map: MapLibreMap,
    style: Style,
) {
    if (!hasMapLocationPermission(context) || !style.isFullyLoaded) return
    val locationComponent = map.locationComponent
    if (!locationComponent.isLocationComponentActivated) {
        val options = LocationComponentOptions.builder(context)
            .foregroundTintColor(USER_LOCATION_DOT_COLOR)
            .backgroundTintColor(android.graphics.Color.WHITE)
            .accuracyColor(USER_LOCATION_ACCURACY_COLOR)
            .accuracyAlpha(0.2f)
            .elevation(4f)
            .pulseEnabled(false)
            .build()
        val activationOptions = LocationComponentActivationOptions.builder(context, style)
            .locationComponentOptions(options)
            .useDefaultLocationEngine(true)
            .build()
        runCatching {
            locationComponent.activateLocationComponent(activationOptions)
        }
    }
    if (locationComponent.isLocationComponentActivated) {
        locationComponent.isLocationComponentEnabled = true
        locationComponent.cameraMode = CameraMode.NONE
        locationComponent.renderMode = RenderMode.NORMAL
    }
}

@SuppressLint("MissingPermission")
private fun zoomToUserLocation(
    context: Context,
    map: MapLibreMap,
    onUnavailable: () -> Unit,
) {
    if (!hasMapLocationPermission(context)) return
    val componentLocation = runCatching {
        if (map.locationComponent.isLocationComponentActivated) {
            map.locationComponent.lastKnownLocation
        } else {
            null
        }
    }.getOrNull()

    val location: Location? = componentLocation ?: runCatching {
        val lm = context.getSystemService(LocationManager::class.java) ?: return@runCatching null
        listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        ).mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.time }
    }.getOrNull()

    if (location == null) {
        onUnavailable()
        return
    }
    val update = CameraUpdateFactory.newCameraPosition(
        CameraPosition.Builder()
            .target(LatLng(location.latitude, location.longitude))
            .zoom(USER_LOCATION_ZOOM)
            .build(),
    )
    map.animateCamera(update)
}

private val COMPASS_NORTH_COLOR = Color(0xFFEF4444)
private val COMPASS_SOUTH_COLOR = Color(0xFF94A3B8)
private const val USER_LOCATION_DOT_COLOR = 0xFF1A73E8.toInt()
private const val USER_LOCATION_ACCURACY_COLOR = 0xFF1A73E8.toInt()
private const val USER_LOCATION_ZOOM = 14.0

@Composable
private fun MapSheetContent(
    uiState: MapUiState,
    dateRangeLabel: String?,
    isExpanded: Boolean,
    isSelectionMode: Boolean,
    selectionState: State<MediaSelectionState>,
    imageRevisions: ImmutableMap<String, Int>,
    uploadStates: ImmutableMap<String, UploadTileState>,
    listState: LazyListState,
    hiddenMediaId: String?,
    navBarBottom: Dp,
    onToggleExpand: () -> Unit,
    onClearDateRange: () -> Unit,
    onOpenDateRange: () -> Unit,
    onViewAllPhotos: () -> Unit,
    onViewportChanged: (widthPx: Int, density: Float) -> Unit,
    onMediaClick: (mediaId: String, sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    onGridScaleChange: (TimelineGridScale) -> Unit,
    onGridScaleCommit: (TimelineGridScale) -> Unit,
    onSelectionStart: (String) -> Unit,
    onSelectionExtend: (String) -> Unit,
    onToggleSelection: (String) -> Unit,
) {
    val headerLabel = remember(uiState.inViewCount) {
        val formatted = NumberFormat.getIntegerInstance().format(uiState.inViewCount)
        "In View · $formatted"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(MAP_SHEET_MAX_HEIGHT_FRACTION),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
                .padding(top = 10.dp, bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)),
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = headerLabel,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (isExpanded) {
                        Icons.Default.KeyboardArrowDown
                    } else {
                        Icons.Default.KeyboardArrowUp
                    },
                    contentDescription = if (isExpanded) "Collapse sheet" else "Expand sheet",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (dateRangeLabel != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = true,
                    onClick = onOpenDateRange,
                    label = {
                        Text(
                            text = dateRangeLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Clear date filter",
                            modifier = Modifier
                                .size(16.dp)
                                .clickable(onClick = onClearDateRange),
                        )
                    },
                )
            }
        }

        if (!isExpanded) {
            Spacer(modifier = Modifier.height(navBarBottom + 12.dp))
        } else if (uiState.inViewCount == 0 && !uiState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.LocationOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.size(48.dp),
                    )
                    Text(
                        text = "No items in this area",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    if (uiState.filteredCount > 0) {
                        OutlinedButton(onClick = onViewAllPhotos) {
                            Text("View all photos")
                        }
                    }
                }
            }
        } else {
            JustifiedMediaGrid(
                layout = uiState.layout,
                listState = listState,
                baseUrl = uiState.serverUrl,
                isLoading = uiState.isGridLoading,
                imageRevisions = imageRevisions,
                uploadStates = uploadStates,
                onViewportChanged = onViewportChanged,
                onMediaClick = onMediaClick,
                gridScale = uiState.layout.gridScale,
                onGridScaleChange = onGridScaleChange,
                onGridScaleCommit = onGridScaleCommit,
                contentPadding = PaddingValues(
                    top = 4.dp,
                    bottom = navBarBottom + if (isSelectionMode) {
                        SelectionBottomSheetPeekHeight + 8.dp
                    } else {
                        16.dp
                    },
                ),
                hiddenMediaId = hiddenMediaId,
                selection = selectionState,
                isSelectionMode = isSelectionMode,
                onSelectionStart = onSelectionStart,
                onSelectionExtend = onSelectionExtend,
                onToggleSelection = onToggleSelection,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        }
    }
}

@Composable
private fun MapFullScreenStatus(
    uiState: MapUiState,
    statusBarHeight: Dp,
    onBack: () -> Unit,
    onRetry: () -> Unit,
) {
    val icon = when {
        uiState.isOfflineNoCache -> Icons.Outlined.CloudOff
        uiState.isEmptyLibrary -> Icons.Outlined.Map
        else -> Icons.Outlined.CloudOff
    }
    val title = when {
        uiState.isOfflineNoCache -> "Connect to load your map."
        uiState.isEmptyLibrary -> "No geotagged photos yet."
        else -> uiState.blockingErrorMessage ?: "Couldn't load map."
    }
    val subtitle = when {
        uiState.isOfflineNoCache -> "Geotagged photos load once you're back online."
        uiState.isEmptyLibrary -> "Uploaded photos and videos with GPS coordinates will appear here."
        else -> "Check your connection and try again."
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = statusBarHeight + 8.dp, start = 12.dp),
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(56.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (!uiState.isEmptyLibrary) {
                Spacer(modifier = Modifier.height(4.dp))
                Button(onClick = onRetry) {
                    Text("Retry")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapLayersSheet(
    layerMode: MapLayerMode,
    preferredStylePreset: MapStylePreset?,
    onLayerModeSelected: (MapLayerMode) -> Unit,
    onStylePresetSelected: (MapStylePreset?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = PhotosRadii.Sheet, topEnd = PhotosRadii.Sheet),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Map layers & style",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Layer",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = layerMode == MapLayerMode.MARKERS,
                        onClick = { onLayerModeSelected(MapLayerMode.MARKERS) },
                        label = { Text("Markers") },
                    )
                    FilterChip(
                        selected = layerMode == MapLayerMode.DOTS,
                        onClick = { onLayerModeSelected(MapLayerMode.DOTS) },
                        label = { Text("Dots") },
                    )
                    FilterChip(
                        selected = layerMode == MapLayerMode.HEATMAP,
                        onClick = { onLayerModeSelected(MapLayerMode.HEATMAP) },
                        label = { Text("Heatmap") },
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Style",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = preferredStylePreset == null,
                        onClick = { onStylePresetSelected(null) },
                        label = { Text("Auto") },
                    )
                    FilterChip(
                        selected = preferredStylePreset == MapStylePreset.LIBERTY,
                        onClick = { onStylePresetSelected(MapStylePreset.LIBERTY) },
                        label = { Text("Light") },
                    )
                    FilterChip(
                        selected = preferredStylePreset == MapStylePreset.DARK_COLORFUL,
                        onClick = { onStylePresetSelected(MapStylePreset.DARK_COLORFUL) },
                        label = { Text("Dark") },
                    )
                    FilterChip(
                        selected = preferredStylePreset == MapStylePreset.SATELLITE,
                        onClick = { onStylePresetSelected(MapStylePreset.SATELLITE) },
                        label = { Text("Satellite") },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapStackBottomSheet(
    stackSheet: MapStackSheetState,
    serverUrl: String,
    imageRevisions: ImmutableMap<String, Int>,
    uploadStates: ImmutableMap<String, UploadTileState>,
    navBarBottom: Dp,
    onViewportChanged: (widthPx: Int, density: Float) -> Unit,
    onMediaClick: (mediaId: String) -> Unit,
    onGridScaleChange: (TimelineGridScale) -> Unit,
    onGridScaleCommit: (TimelineGridScale) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val listState = rememberTimelineLazyListState()
    val headerTitle = remember(stackSheet.itemCount) {
        val formatted = NumberFormat.getIntegerInstance().format(stackSheet.itemCount)
        if (stackSheet.itemCount == 1) "1 item at this spot" else "$formatted items at this spot"
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = PhotosRadii.Sheet, topEnd = PhotosRadii.Sheet),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(MAP_STACK_SHEET_MAX_HEIGHT_FRACTION),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Close",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            JustifiedMediaGrid(
                layout = stackSheet.layout,
                listState = listState,
                baseUrl = serverUrl,
                isLoading = stackSheet.isLoading,
                imageRevisions = imageRevisions,
                uploadStates = uploadStates,
                onViewportChanged = onViewportChanged,
                onMediaClick = { mediaId, _, _ -> onMediaClick(mediaId) },
                showScrubber = false,
                showDatePill = false,
                gridScale = stackSheet.layout.gridScale,
                onGridScaleChange = onGridScaleChange,
                onGridScaleCommit = onGridScaleCommit,
                contentPadding = PaddingValues(top = 4.dp, bottom = navBarBottom + 16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        }
    }
}

private val MAP_SHEET_PEEK_HEIGHT = 86.dp
private const val MAP_SHEET_MAX_HEIGHT_FRACTION = 0.88f
private const val MAP_STACK_SHEET_MAX_HEIGHT_FRACTION = 0.78f
