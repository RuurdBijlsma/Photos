package dev.ruurd.photos.features.map.components

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.ruurd.photos.domain.model.MapBounds
import dev.ruurd.photos.domain.model.MapInitialCamera
import dev.ruurd.photos.domain.model.MapStylePreset
import dev.ruurd.photos.domain.model.SATELLITE_STYLE_JSON
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.constants.MapLibreConstants
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

@Composable
fun MapLibreView(
    stylePreset: MapStylePreset,
    modifier: Modifier = Modifier,
    initialCamera: MapInitialCamera? = null,
    fitBoundsTopPaddingPx: Int? = null,
    fitBoundsBottomPaddingPx: Int? = null,
    attributionBottomInset: Dp = 0.dp,
    onMapReady: (MapLibreMap) -> Unit = {},
    onStyleLoaded: (Style) -> Unit = {},
    onCameraIdle: (bounds: MapBounds, zoom: Double) -> Unit = { _, _ -> },
    onBearingChanged: (bearing: Double) -> Unit = {},
    onMapIdle: () -> Unit = {},
    onMapClick: (LatLng) -> Unit = {},
    onLowMemory: () -> Unit = {},
    onCanRemoveUnusedStyleImage: (String) -> Boolean = { true },
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val currentOnMapReady by rememberUpdatedState(onMapReady)
    val currentOnStyleLoaded by rememberUpdatedState(onStyleLoaded)
    val currentOnCameraIdle by rememberUpdatedState(onCameraIdle)
    val currentOnBearingChanged by rememberUpdatedState(onBearingChanged)
    val currentOnMapIdle by rememberUpdatedState(onMapIdle)
    val currentOnMapClick by rememberUpdatedState(onMapClick)
    val currentOnLowMemory by rememberUpdatedState(onLowMemory)
    val currentOnCanRemoveUnusedStyleImage by rememberUpdatedState(onCanRemoveUnusedStyleImage)
    val handle = remember { MapLibreViewHandle() }
    var mapView by remember { mutableStateOf<MapView?>(null) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    val currentMapView = mapView

    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            MapLibre.getInstance(viewContext.applicationContext)
            val view = MapView(
                viewContext,
                MapLibreMapOptions.createFromAttributes(viewContext)
                    .textureMode(true)
                    .attributionEnabled(true)
                    .logoEnabled(true),
            )
            view.onCreate(null)
            mapView = view
            view.getMapAsync { mapLibreMap ->
                if (handle.isActive) {
                    map = mapLibreMap
                    currentOnMapReady(mapLibreMap)
                }
            }
            view
        },
    )

    LaunchedEffect(map, stylePreset) {
        val currentMap = map ?: return@LaunchedEffect
        if (!handle.isActive) return@LaunchedEffect
        val builder = stylePreset.styleUrl
            ?.let { Style.Builder().fromUri(it) }
            ?: Style.Builder().fromJson(SATELLITE_STYLE_JSON)
        currentMap.setStyle(builder) { style ->
            if (handle.isActive) {
                currentOnStyleLoaded(style)
            }
        }
    }

    LaunchedEffect(map, initialCamera) {
        val currentMap = map ?: return@LaunchedEffect
        if (!handle.isActive || initialCamera == null) return@LaunchedEffect
        applyMapCamera(
            map = currentMap,
            camera = initialCamera,
            animate = false,
            topPaddingPx = fitBoundsTopPaddingPx,
            bottomPaddingPx = fitBoundsBottomPaddingPx,
        )
    }

    DisposableEffect(map) {
        val currentMap = map
        if (currentMap == null) {
            onDispose { }
        } else {
            val listener = MapLibreMap.OnCameraIdleListener {
                if (!handle.isActive) return@OnCameraIdleListener
                val visibleBounds = currentMap.projection.visibleRegion.latLngBounds
                currentOnCameraIdle(
                    MapBounds(
                        west = visibleBounds.longitudeWest,
                        south = visibleBounds.latitudeSouth,
                        east = visibleBounds.longitudeEast,
                        north = visibleBounds.latitudeNorth,
                    ),
                    currentMap.cameraPosition.zoom,
                )
                currentOnBearingChanged(currentMap.cameraPosition.bearing)
            }
            val moveListener = MapLibreMap.OnCameraMoveListener {
                if (!handle.isActive) return@OnCameraMoveListener
                currentOnBearingChanged(currentMap.cameraPosition.bearing)
            }
            currentMap.addOnCameraIdleListener(listener)
            currentMap.addOnCameraMoveListener(moveListener)
            val clickListener = MapLibreMap.OnMapClickListener { point ->
                if (handle.isActive) {
                    currentOnMapClick(point)
                }
                true
            }
            currentMap.addOnMapClickListener(clickListener)
            onDispose {
                currentMap.removeOnCameraIdleListener(listener)
                currentMap.removeOnCameraMoveListener(moveListener)
                currentMap.removeOnMapClickListener(clickListener)
            }
        }
    }

    DisposableEffect(currentMapView) {
        val view = currentMapView
        if (view == null) {
            onDispose { }
        } else {
            val listener = MapView.OnDidBecomeIdleListener {
                if (handle.isActive) currentOnMapIdle()
            }
            val unusedImageListener = MapView.OnCanRemoveUnusedStyleImageListener { id ->
                currentOnCanRemoveUnusedStyleImage(id)
            }
            view.addOnDidBecomeIdleListener(listener)
            view.addOnCanRemoveUnusedStyleImageListener(unusedImageListener)
            onDispose {
                view.removeOnDidBecomeIdleListener(listener)
                view.removeOnCanRemoveUnusedStyleImageListener(unusedImageListener)
            }
        }
    }

    val bottomInsetPx = with(density) { attributionBottomInset.roundToPx() }
    LaunchedEffect(map, bottomInsetPx) {
        val currentMap = map ?: return@LaunchedEffect
        if (!handle.isActive) return@LaunchedEffect
        val ui = currentMap.uiSettings
        ui.isCompassEnabled = false
        ui.isAttributionEnabled = true
        ui.isLogoEnabled = true
        ui.setAttributionMargins(
            ui.attributionMarginLeft,
            ui.attributionMarginTop,
            ui.attributionMarginRight,
            bottomInsetPx,
        )
        ui.setLogoMargins(
            ui.logoMarginLeft,
            ui.logoMarginTop,
            ui.logoMarginRight,
            bottomInsetPx,
        )
    }

    DisposableEffect(lifecycleOwner, currentMapView) {
        val view = currentMapView
        if (view == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (!handle.isActive) return@LifecycleEventObserver
                when (event) {
                    Lifecycle.Event.ON_START -> view.onStart()
                    Lifecycle.Event.ON_RESUME -> view.onResume()
                    Lifecycle.Event.ON_PAUSE -> view.onPause()
                    Lifecycle.Event.ON_STOP -> view.onStop()
                    Lifecycle.Event.ON_DESTROY -> handle.destroyOnce(view)
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }
    }

    DisposableEffect(context, currentMapView) {
        val view = currentMapView
        if (view == null) {
            onDispose { }
        } else {
            val appContext = context.applicationContext
            val callbacks = object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
                    if (handle.isActive) {
                        view.onLowMemory()
                        currentOnLowMemory()
                    }
                }

                @Suppress("OVERRIDE_DEPRECATION")
                override fun onLowMemory() {
                    if (handle.isActive) {
                        view.onLowMemory()
                        currentOnLowMemory()
                    }
                }

                override fun onConfigurationChanged(newConfig: Configuration) = Unit
            }
            appContext.registerComponentCallbacks(callbacks)
            onDispose {
                appContext.unregisterComponentCallbacks(callbacks)
                handle.dispose()
                handle.destroyOnce(view)
            }
        }
    }
}

fun applyMapCamera(
    map: MapLibreMap,
    camera: MapInitialCamera,
    animate: Boolean,
    topPaddingPx: Int? = null,
    bottomPaddingPx: Int? = null,
) {
    val maxAllowedZoom = MapLibreConstants.MAXIMUM_ZOOM.toDouble()
    when (camera) {
        is MapInitialCamera.Center -> {
            val update = CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(LatLng(camera.latitude, camera.longitude))
                    .zoom(camera.zoom)
                    .build(),
            )
            if (animate) map.animateCamera(update) else map.moveCamera(update)
        }

        is MapInitialCamera.FitBounds -> {
            val bounds = LatLngBounds.Builder()
                .include(LatLng(camera.bounds.south, camera.bounds.west))
                .include(LatLng(camera.bounds.north, camera.bounds.east))
                .build()
            if (bounds.latitudeSpan < DEGENERATE_BOUNDS_EPS &&
                bounds.longitudeSpan < DEGENERATE_BOUNDS_EPS
            ) {
                val update = CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(bounds.center)
                        .zoom(camera.maxZoom)
                        .build(),
                )
                if (animate) map.animateCamera(update) else map.moveCamera(update)
            } else {
                val update = if (topPaddingPx != null || bottomPaddingPx != null) {
                    CameraUpdateFactory.newLatLngBounds(
                        bounds,
                        camera.paddingPx,
                        topPaddingPx ?: camera.paddingPx,
                        camera.paddingPx,
                        bottomPaddingPx ?: camera.paddingPx,
                    )
                } else {
                    CameraUpdateFactory.newLatLngBounds(bounds, camera.paddingPx)
                }
                map.setMaxZoomPreference(camera.maxZoom)
                if (animate) {
                    map.animateCamera(
                        update,
                        object : MapLibreMap.CancelableCallback {
                            override fun onCancel() {
                                map.setMaxZoomPreference(maxAllowedZoom)
                            }

                            override fun onFinish() {
                                map.setMaxZoomPreference(maxAllowedZoom)
                            }
                        },
                    )
                } else {
                    map.moveCamera(update)
                    map.setMaxZoomPreference(maxAllowedZoom)
                }
            }
        }
    }
}

private class MapLibreViewHandle {
    private var disposed = false
    private var destroyed = false

    val isActive: Boolean get() = !disposed && !destroyed

    fun dispose() {
        disposed = true
    }

    fun destroyOnce(view: MapView) {
        if (destroyed) return
        destroyed = true
        view.onDestroy()
    }
}

private const val DEGENERATE_BOUNDS_EPS = 1e-6
