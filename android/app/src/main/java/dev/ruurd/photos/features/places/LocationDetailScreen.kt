package dev.ruurd.photos.features.places

import android.graphics.PointF
import android.graphics.RectF
import android.view.Gravity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.LocationContextLink
import dev.ruurd.photos.domain.model.MapBounds
import dev.ruurd.photos.domain.model.MapStylePreset
import dev.ruurd.photos.domain.model.VisitedPlace
import dev.ruurd.photos.domain.model.placeKeyFromLocationId
import dev.ruurd.photos.domain.model.resolveMapStylePreset
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.features.albums.AlbumPickerActions
import dev.ruurd.photos.features.albums.AlbumPickerUiState
import dev.ruurd.photos.features.main.components.rememberPullToRefreshState
import dev.ruurd.photos.features.map.components.MapLibreView
import dev.ruurd.photos.features.timeline.components.JustifiedMediaGrid
import dev.ruurd.photos.features.timeline.components.PendingScrollSignal
import dev.ruurd.photos.features.timeline.components.SelectionBottomSheetPeekHeight
import dev.ruurd.photos.features.timeline.components.SelectionChrome
import dev.ruurd.photos.features.timeline.components.rememberTimelineLazyListState
import dev.ruurd.photos.features.timeline.components.scrollToMediaIfNeeded
import dev.ruurd.photos.ui.theme.PhotosRadii
import dev.ruurd.photos.ui.theme.photosColorScheme
import kotlinx.collections.immutable.ImmutableList
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.interpolate
import org.maplibre.android.style.expressions.Expression.linear
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.expressions.Expression.zoom
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.text.NumberFormat
import kotlin.math.hypot
import android.graphics.Color as AndroidColor

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocationDetailScreen(
    viewModel: LocationDetailViewModel,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    onBack: () -> Unit,
    onOpenLocation: (locationKey: String) -> Unit,
    onMediaClick: (mediaId: String, sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    modifier: Modifier = Modifier,
    hiddenMediaId: String? = null,
    pendingScrollSignal: PendingScrollSignal? = null,
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit = {},
    onOpenAlbum: (albumId: String) -> Unit = {},
    onAlbumCreated: (albumId: String) -> Unit = {},
    onOpenMap: ((bounds: MapBounds) -> Unit)? = null,
    onFindSimilar: ((cloudIds: List<String>) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsState()
    val imageRevisions by viewModel.imageRevisions.collectAsState()
    val uploadStates by viewModel.uploadStates.collectAsState()
    val layout = uiState.layout
    val listState = rememberTimelineLazyListState()
    val lifecycleOwner = LocalLifecycleOwner.current
    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val selectionState = viewModel.selection.state.collectAsState()
    val isSelectionMode by remember(selectionState) {
        derivedStateOf { selectionState.value.isSelectionMode }
    }

    val pullToRefreshState = rememberPullToRefreshState(
        isOnline = uiState.isOnline,
        isRefreshing = uiState.isRefreshing,
        onRefresh = viewModel::refresh,
        onOfflineRefresh = viewModel::refresh,
    )

    BackHandler(enabled = isSelectionMode) {
        viewModel.clearSelection()
    }

    DisposableEffect(lifecycleOwner, viewModel) {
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

    if (pendingScrollSignal != null) {
        val latestLayout by rememberUpdatedState(layout)
        LaunchedEffect(pendingScrollSignal, uiState.isLoading) {
            if (uiState.isLoading) return@LaunchedEffect
            pendingScrollSignal.requests.collect { mediaId ->
                listState.scrollToMediaIfNeeded(
                    mediaId = mediaId,
                    layout = latestLayout,
                    leadingItemCount = LOCATION_DETAIL_HEADER_ITEM_COUNT,
                )
                pendingScrollSignal.clear()
            }
        }
    }

    val displayTitle = uiState.location?.name?.takeIf { it.isNotBlank() } ?: "Location"
    val focusBounds = remember(uiState.mapPoints) { computeLocationMapBounds(uiState.mapPoints) }
    val resolvedStylePreset = resolveMapStylePreset(
        preferred = uiState.preferredStylePreset,
        isDark = isSystemInDarkTheme(),
    )

    if (uiState.locationMissing) {
        LocationMissingState(
            onBack = onBack,
            modifier = modifier,
        )
        return
    }

    if (uiState.location == null && !uiState.isLoading && uiState.errorMessage != null) {
        LocationInitialErrorState(
            message = uiState.errorMessage.orEmpty(),
            isOnline = uiState.isOnline,
            onRetry = viewModel::refresh,
            onBack = onBack,
            modifier = modifier,
        )
        return
    }

    var headerBottomInWindowPx by remember { mutableIntStateOf(Int.MIN_VALUE) }
    val topBarBottomPx = with(LocalDensity.current) {
        (statusBarHeight + LocationDetailTopBarHeight).toPx().toInt()
    }
    val showTopBarTitle by remember(topBarBottomPx) {
        derivedStateOf {
            headerBottomInWindowPx != Int.MIN_VALUE && headerBottomInWindowPx <= topBarBottomPx
        }
    }

    val handleOpenLocation: (String) -> Unit = { targetKey ->
        if (targetKey.isNotBlank() && targetKey != uiState.locationKey) {
            onOpenLocation(targetKey)
        }
    }
    val handleOpenMap: (() -> Unit)? = if (focusBounds != null && onOpenMap != null) {
        { onOpenMap(focusBounds) }
    } else {
        null
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        JustifiedMediaGrid(
            layout = layout,
            listState = listState,
            baseUrl = uiState.serverUrl,
            isLoading = uiState.isLoading,
            imageRevisions = imageRevisions,
            uploadStates = uploadStates,
            onViewportChanged = viewModel::onViewportChanged,
            onMediaClick = onMediaClick,
            gridScale = layout.gridScale,
            onGridScaleChange = viewModel::previewGridScale,
            onGridScaleCommit = viewModel::commitGridScale,
            contentPadding = PaddingValues(
                top = statusBarHeight + LocationDetailTopBarHeight + 4.dp,
                bottom = navBarBottom +
                    if (isSelectionMode) SelectionBottomSheetPeekHeight else 0.dp,
            ),
            topBarHeight = LocationDetailTopBarHeight,
            topBarVisible = !isSelectionMode,
            isSyncing = uiState.isRefreshing,
            isOnline = uiState.isOnline,
            pullToRefreshState = pullToRefreshState,
            hiddenMediaId = hiddenMediaId,
            leadingContent = {
                val location = uiState.location
                if (location != null) {
                    LocationHeaderCard(
                        location = location,
                        contextLinks = uiState.contextLinks,
                        itemCount = uiState.itemCount,
                        mapPoints = uiState.mapPoints,
                        focusBounds = focusBounds,
                        isPlace = uiState.isPlace,
                        stylePreset = resolvedStylePreset,
                        serverUrl = uiState.serverUrl,
                        onOpenLocation = handleOpenLocation,
                        onOpenMap = handleOpenMap,
                        modifier = Modifier
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                            .onGloballyPositioned {
                                headerBottomInWindowPx = it.boundsInWindow().bottom.toInt()
                            },
                    )
                } else {
                    LocationHeaderPlaceholder(
                        modifier = Modifier
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                            .onGloballyPositioned {
                                headerBottomInWindowPx = it.boundsInWindow().bottom.toInt()
                            },
                    )
                }
            },
            emptyContent = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 24.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.LocationOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.size(56.dp),
                    )
                    Text(
                        text = uiState.errorMessage ?: "No photos found for this location",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (uiState.errorMessage != null) {
                        OutlinedButton(onClick = viewModel::refresh) {
                            Text("Retry")
                        }
                    }
                }
            },
            selection = selectionState,
            isSelectionMode = isSelectionMode,
            onSelectionStart = viewModel::startSelection,
            onSelectionExtend = viewModel::extendSelectionTo,
            onToggleSelection = viewModel::toggleSelection,
            modifier = Modifier.fillMaxSize(),
        )

        LocationStatusBarScrim(
            statusBarHeight = statusBarHeight,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        AnimatedVisibility(
            visible = !isSelectionMode,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            LocationDetailTopBar(
                title = displayTitle,
                showTitle = showTopBarTitle,
                onBack = onBack,
            )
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
                    bottom = if (isSelectionMode) SelectionBottomSheetPeekHeight + 4.dp else 4.dp,
                    start = 16.dp,
                    end = 16.dp,
                ),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun LocationDetailTopBar(
    title: String,
    showTitle: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TopAppBar(
        title = {
            AnimatedVisibility(
                visible = showTitle,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                )
            }
        },
        windowInsets = WindowInsets.statusBarsIgnoringVisibility,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
            actionIconContentColor = MaterialTheme.colorScheme.onBackground,
        ),
        modifier = modifier,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocationHeaderCard(
    location: VisitedPlace,
    contextLinks: ImmutableList<LocationContextLink>,
    itemCount: Int,
    mapPoints: ImmutableList<LocationMapPoint>,
    focusBounds: MapBounds?,
    isPlace: Boolean,
    stylePreset: MapStylePreset,
    serverUrl: String,
    onOpenLocation: (locationKey: String) -> Unit,
    onOpenMap: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val countLabel = remember(itemCount) {
        val formatted = NumberFormat.getIntegerInstance().format(itemCount)
        if (itemCount == 1) "$formatted item" else "$formatted items"
    }
    val overlayColors = photosColorScheme(darkTheme = true)

    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .height(LOCATION_HEADER_HEIGHT),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (mapPoints.isNotEmpty()) {
                LocationDotsMap(
                    mapPoints = mapPoints,
                    focusBounds = focusBounds,
                    isPlace = isPlace,
                    stylePreset = stylePreset,
                    onSelectLocation = onOpenLocation,
                    onOpenMap = onOpenMap,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                val thumbnailId = location.thumbnailId
                val model = remember(thumbnailId, serverUrl) {
                    if (thumbnailId.isNullOrBlank() || serverUrl.isBlank()) {
                        null
                    } else {
                        MediaImageRequests.previewModel(
                            localContentUri = null,
                            cloudId = thumbnailId,
                            isVideo = false,
                            hasThumbnails = false,
                            baseUrl = serverUrl,
                            heightPx = LOCATION_HEADER_THUMB_HEIGHT_PX,
                            bypassPlatformThumbnail = false,
                        )
                    }
                }
                var hasThumbError by remember(model) { mutableStateOf(false) }
                if (model != null && !hasThumbError) {
                    AsyncImage(
                        model = model,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        onError = { hasThumbError = true },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Place,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.size(56.dp),
                        )
                    }
                }
            }

            // Always use a dark scrim + dark-theme typography at the bottom so text stays legible
            // over both light maps and bright cover thumbnails.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.35f to Color.Transparent,
                            0.65f to overlayColors.background.copy(alpha = 0.55f),
                            1.0f to overlayColors.background.copy(alpha = 0.88f),
                        ),
                    ),
            )

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = location.name,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = overlayColors.onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (contextLinks.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(0.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        contextLinks.forEachIndexed { index, link ->
                            Text(
                                text = link.label,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = overlayColors.primary,
                                modifier = Modifier
                                    .clickable {
                                        onOpenLocation(link.locationKey)
                                    }
                                    .padding(vertical = 4.dp),
                            )
                            if (index < contextLinks.lastIndex) {
                                Text(
                                    text = ", ",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = overlayColors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = countLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = overlayColors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun LocationHeaderPlaceholder(
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .height(LOCATION_HEADER_HEIGHT),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Place,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.size(48.dp),
            )
        }
    }
}

@Composable
private fun LocationDotsMap(
    mapPoints: ImmutableList<LocationMapPoint>,
    focusBounds: MapBounds?,
    isPlace: Boolean,
    stylePreset: MapStylePreset,
    onSelectLocation: (locationKey: String) -> Unit,
    onOpenMap: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val mapPaddingPx = with(density) { LOCATION_MAP_FIT_PADDING.roundToPx() }
    val mapTopPaddingPx = with(density) { LOCATION_MAP_FIT_TOP_PADDING.roundToPx() }
    val mapBottomPaddingPx = with(density) { LOCATION_MAP_FIT_BOTTOM_PADDING.roundToPx() }
    val tapTargetRadiusPx = with(density) { LOCATION_MAP_TAP_RADIUS.toPx() }
    val dotColorArgb = photosColorScheme(darkTheme = stylePreset.isDark).primary.toArgb()
    val currentDotColorArgb by rememberUpdatedState(dotColorArgb)
    val singlePoint = if (mapPoints.size == 1) mapPoints.first() else null
    val initialCamera = remember(focusBounds, singlePoint, mapPaddingPx) {
        computeLocationMapCamera(
            bounds = focusBounds,
            singlePoint = singlePoint,
            paddingPx = mapPaddingPx,
        )
    }

    // Build GeoJSON off the main thread once per point list change (deduping exact duplicate dots
    // for broad scopes) so large country/region headers never stutter on open.
    val featureCollection by produceState<FeatureCollection?>(
        initialValue = null,
        key1 = mapPoints,
        key2 = isPlace,
    ) {
        value = if (mapPoints.isEmpty()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                val pointsForMap = if (isPlace) {
                    mapPoints
                } else {
                    dedupeExactLocationMapPoints(mapPoints)
                }
                buildLocationMapFeatureCollection(pointsForMap)
            }
        }
    }

    var mapInstance by remember { mutableStateOf<MapLibreMap?>(null) }
    var activeStyle by remember { mutableStateOf<Style?>(null) }

    LaunchedEffect(activeStyle, featureCollection) {
        val style = activeStyle ?: return@LaunchedEffect
        val collection = featureCollection ?: return@LaunchedEffect
        if (!style.isFullyLoaded) return@LaunchedEffect
        registerLocationDotsLayer(
            style = style,
            featureCollection = collection,
            primaryColorArgb = currentDotColorArgb,
        )
    }

    // Update dot color independently so light/dark theme switches never rebuild GeoJsonSource.
    LaunchedEffect(activeStyle, dotColorArgb) {
        val style = activeStyle ?: return@LaunchedEffect
        if (!style.isFullyLoaded) return@LaunchedEffect
        style.getLayerAs<CircleLayer>(LOCATION_DOTS_LAYER_ID)
            ?.setProperties(PropertyFactory.circleColor(dotColorArgb))
    }

    MapLibreView(
        stylePreset = stylePreset,
        initialCamera = initialCamera,
        fitBoundsTopPaddingPx = mapTopPaddingPx,
        fitBoundsBottomPaddingPx = mapBottomPaddingPx,
        onMapReady = { map ->
            map.uiSettings.apply {
                setAllGesturesEnabled(false)
                isCompassEnabled = false
                isAttributionEnabled = true
                isLogoEnabled = true
                attributionGravity = Gravity.TOP or Gravity.END
                logoGravity = Gravity.TOP or Gravity.START
            }
            mapInstance = map
        },
        onStyleLoaded = { style ->
            activeStyle = style
        },
        onMapClick = { latLng ->
            if (isPlace) {
                onOpenMap?.invoke()
            } else {
                val map = mapInstance ?: return@MapLibreView
                val style = activeStyle ?: return@MapLibreView
                if (!style.isFullyLoaded) return@MapLibreView
                val targetLocationId = queryNearestLocationId(
                    map = map,
                    point = latLng,
                    tapRadiusPx = tapTargetRadiusPx,
                )
                if (targetLocationId != null) {
                    onSelectLocation(placeKeyFromLocationId(targetLocationId))
                } else {
                    onOpenMap?.invoke()
                }
            }
        },
        modifier = modifier,
    )
}

private fun registerLocationDotsLayer(
    style: Style,
    featureCollection: FeatureCollection,
    primaryColorArgb: Int,
) {
    val existingSource = style.getSourceAs<GeoJsonSource>(LOCATION_DOTS_SOURCE_ID)
    if (existingSource == null) {
        style.addSource(GeoJsonSource(LOCATION_DOTS_SOURCE_ID, featureCollection))
    } else {
        existingSource.setGeoJson(featureCollection)
    }

    val existingLayer = style.getLayerAs<CircleLayer>(LOCATION_DOTS_LAYER_ID)
    if (existingLayer != null) {
        existingLayer.setProperties(PropertyFactory.circleColor(primaryColorArgb))
        return
    }

    val dotsLayer = CircleLayer(LOCATION_DOTS_LAYER_ID, LOCATION_DOTS_SOURCE_ID).withProperties(
        PropertyFactory.circleRadius(
            interpolate(
                linear(),
                zoom(),
                stop(1, 4f),
                stop(10, 6f),
                stop(15, 9f),
            ),
        ),
        PropertyFactory.circleColor(primaryColorArgb),
        PropertyFactory.circleStrokeColor(AndroidColor.WHITE),
        PropertyFactory.circleStrokeWidth(1.5f),
        PropertyFactory.circleOpacity(0.85f),
        PropertyFactory.circleStrokeOpacity(0.9f),
    )
    style.addLayer(dotsLayer)
}

private fun queryNearestLocationId(
    map: MapLibreMap,
    point: LatLng,
    tapRadiusPx: Float,
): Int? {
    val screenPoint = map.projection.toScreenLocation(point)
    val tapRect = RectF(
        screenPoint.x - tapRadiusPx,
        screenPoint.y - tapRadiusPx,
        screenPoint.x + tapRadiusPx,
        screenPoint.y + tapRadiusPx,
    )
    val hits = map.queryRenderedFeatures(tapRect, LOCATION_DOTS_LAYER_ID)
    if (hits.isEmpty()) return null
    val nearest = closestFeatureTo(map, screenPoint, hits) ?: return null
    return nearest.locationIdOrNull()
}

private fun closestFeatureTo(
    map: MapLibreMap,
    screenPoint: PointF,
    features: List<Feature>,
): Feature? = features.minByOrNull { feature ->
    val geom = feature.geometry() as? Point ?: return@minByOrNull Float.MAX_VALUE
    val featureScreen = map.projection.toScreenLocation(LatLng(geom.latitude(), geom.longitude()))
    hypot(featureScreen.x - screenPoint.x, featureScreen.y - screenPoint.y)
}

private fun Feature.locationIdOrNull(): Int? {
    if (!hasNonNullValueForProperty(LOCATION_MAP_PROP_LOCATION_ID)) return null
    return runCatching { getNumberProperty(LOCATION_MAP_PROP_LOCATION_ID)?.toInt() }.getOrNull()
        ?: runCatching { getStringProperty(LOCATION_MAP_PROP_LOCATION_ID)?.toIntOrNull() }.getOrNull()
}

@Composable
private fun LocationMissingState(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        LocationDetailTopBar(
            title = "Location",
            showTitle = true,
            onBack = onBack,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.LocationOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(64.dp),
            )
            Text(
                text = "No photos found for this location",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Items at this location may have been moved or binned.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            OutlinedButton(onClick = onBack) {
                Text("Go back")
            }
        }
    }
}

@Composable
private fun LocationInitialErrorState(
    message: String,
    isOnline: Boolean,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        LocationDetailTopBar(
            title = "Location",
            showTitle = true,
            onBack = onBack,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = if (isOnline) Icons.Outlined.LocationOff else Icons.Outlined.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(64.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            OutlinedButton(onClick = onRetry) {
                Text("Retry")
            }
        }
    }
}

@Composable
private fun LocationStatusBarScrim(
    statusBarHeight: Dp,
    modifier: Modifier = Modifier,
) {
    if (statusBarHeight <= 0.dp) return
    val scrimColor = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarHeight + LOCATION_STATUS_BAR_SCRIM_TAIL)
            .background(
                Brush.verticalGradient(
                    0.0f to scrimColor.copy(alpha = 0.95f),
                    0.65f to scrimColor.copy(alpha = 0.55f),
                    1.0f to Color.Transparent,
                ),
            ),
    )
}

private val LocationDetailTopBarHeight = 64.dp
private val LOCATION_HEADER_HEIGHT = 280.dp
private val LOCATION_STATUS_BAR_SCRIM_TAIL = 24.dp
private val LOCATION_MAP_FIT_PADDING = 36.dp
private val LOCATION_MAP_FIT_TOP_PADDING = 24.dp
private val LOCATION_MAP_FIT_BOTTOM_PADDING = 96.dp
private val LOCATION_MAP_TAP_RADIUS = 24.dp
private const val LOCATION_HEADER_THUMB_HEIGHT_PX = 720
private const val LOCATION_DETAIL_HEADER_ITEM_COUNT = 1
private const val LOCATION_DOTS_SOURCE_ID = "location-detail-dots-source"
private const val LOCATION_DOTS_LAYER_ID = "location-detail-dots-layer"
