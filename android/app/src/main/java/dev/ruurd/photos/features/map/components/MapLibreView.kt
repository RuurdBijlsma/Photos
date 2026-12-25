package dev.ruurd.photos.features.map.components

import android.content.ComponentCallbacks2
import android.content.Context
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
import dev.ruurd.photos.domain.model.MapInitialCamera
import dev.ruurd.photos.domain.model.MapStylePreset
import dev.ruurd.photos.domain.model.SATELLITE_STYLE_JSON
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

@Composable
fun MapLibreView(
    modifier: Modifier = Modifier,
    stylePreset: MapStylePreset,
    initialCamera: MapInitialCamera? = null,
    attributionBottomInset: Dp = 0.dp,
    onMapReady: (MapLibreMap) -> Unit = {},
    onStyleLoaded: (Style) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val currentOnMapReady by rememberUpdatedState(onMapReady)
    val currentOnStyleLoaded by rememberUpdatedState(onStyleLoaded)
    val handle = remember { MapLibreViewHandle() }
    var mapView by remember { mutableStateOf<MapView?>(null) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }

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
            if (handle.isActive) currentOnStyleLoaded(style)
        }
    }

    LaunchedEffect(map, initialCamera) {
        val currentMap = map ?: return@LaunchedEffect
        if (!handle.isActive) return@LaunchedEffect
        when (initialCamera) {
            null -> Unit

            is MapInitialCamera.Center -> currentMap.moveCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(LatLng(initialCamera.latitude, initialCamera.longitude))
                        .zoom(initialCamera.zoom)
                        .build(),
                ),
            )

            is MapInitialCamera.FitBounds -> {
                val bounds = LatLngBounds.Builder()
                    .include(LatLng(initialCamera.bounds.south, initialCamera.bounds.west))
                    .include(LatLng(initialCamera.bounds.north, initialCamera.bounds.east))
                    .build()
                currentMap.setMaxZoomPreference(initialCamera.maxZoom)
                currentMap.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, initialCamera.paddingPx))
            }
        }
    }

    val bottomInsetPx = with(density) { attributionBottomInset.roundToPx() }
    LaunchedEffect(map, bottomInsetPx) {
        val currentMap = map ?: return@LaunchedEffect
        if (!handle.isActive) return@LaunchedEffect
        val ui = currentMap.uiSettings
        ui.isAttributionEnabled = true
        ui.isLogoEnabled = true
        ui.setAttributionMargins(ui.attributionMarginLeft, ui.attributionMarginTop, ui.attributionMarginRight, bottomInsetPx)
        ui.setLogoMargins(ui.logoMarginLeft, ui.logoMarginTop, ui.logoMarginRight, bottomInsetPx)
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val view = mapView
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

    DisposableEffect(context, mapView) {
        val view = mapView
        if (view == null) {
            onDispose { }
        } else {
            val appContext = context.applicationContext
            val callbacks = object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    if (handle.isActive) view.onLowMemory()
                }

                @Suppress("OVERRIDE_DEPRECATION")
                override fun onLowMemory() {
                    if (handle.isActive) view.onLowMemory()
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
