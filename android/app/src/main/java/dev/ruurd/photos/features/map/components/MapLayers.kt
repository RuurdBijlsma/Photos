package dev.ruurd.photos.features.map.components

import android.graphics.Color
import dev.ruurd.photos.domain.model.MapHeatmapConfig
import dev.ruurd.photos.domain.model.MapLayerMode
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.heatmapDensity
import org.maplibre.android.style.expressions.Expression.interpolate
import org.maplibre.android.style.expressions.Expression.linear
import org.maplibre.android.style.expressions.Expression.rgba
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.expressions.Expression.zoom
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.FeatureCollection

object MapLayerIds {
    const val PHOTOS_SOURCE = "photos-map-source"
    const val DOTS_CIRCLE_LAYER = "photos-dots-circle"
    const val HEATMAP_LAYER = "photos-heat"
    const val HEATMAP_POINT_LAYER = "photos-heat-point"
}

/**
 * Registers the map GeoJSON source and active pure-GL layer(s) on [style]. Safe to call on every
 * `onDidFinishLoadingStyle` and whenever the user switches layer modes.
 *
 * Until Phase 10D adds the clustered thumbnail `Markers` layer, [MapLayerMode.MARKERS] renders
 * using the `Dots` layer as a temporary fallback so the stored default remains `MARKERS`.
 */
fun registerMapPhotoLayers(
    style: Style,
    layerMode: MapLayerMode,
    primaryColorArgb: Int,
    featureCollection: FeatureCollection?,
) {
    removeMapPhotoLayers(style)

    val source = style.getSourceAs<GeoJsonSource>(MapLayerIds.PHOTOS_SOURCE)
    val features = featureCollection ?: EMPTY_FEATURES
    if (source != null) {
        source.setGeoJson(features)
    } else {
        style.addSource(GeoJsonSource(MapLayerIds.PHOTOS_SOURCE, features))
    }

    when (layerMode) {
        MapLayerMode.DOTS,
        MapLayerMode.MARKERS,
        -> style.addLayer(buildDotsLayer(primaryColorArgb))

        MapLayerMode.HEATMAP -> {
            style.addLayer(buildHeatmapLayer())
            style.addLayer(buildHeatmapPointLayer())
        }
    }
}

fun updateMapPhotoSource(
    style: Style,
    featureCollection: FeatureCollection?,
) {
    val source = style.getSourceAs<GeoJsonSource>(MapLayerIds.PHOTOS_SOURCE) ?: return
    source.setGeoJson(featureCollection ?: EMPTY_FEATURES)
}

fun removeMapPhotoLayers(style: Style) {
    for (layerId in MANAGED_LAYER_IDS) {
        if (style.getLayer(layerId) != null) {
            style.removeLayer(layerId)
        }
    }
}

private fun buildDotsLayer(primaryColorArgb: Int): CircleLayer = CircleLayer(
    MapLayerIds.DOTS_CIRCLE_LAYER,
    MapLayerIds.PHOTOS_SOURCE,
).withProperties(
    PropertyFactory.circleRadius(
        interpolate(
            linear(),
            zoom(),
            stop(1, 4f),
            stop(8, 5f),
            stop(13, 7f),
            stop(16, 9f),
        ),
    ),
    PropertyFactory.circleColor(primaryColorArgb),
    PropertyFactory.circleStrokeColor(Color.WHITE),
    PropertyFactory.circleStrokeWidth(1.5f),
    PropertyFactory.circleOpacity(0.85f),
    PropertyFactory.circleStrokeOpacity(0.9f),
)

private fun buildHeatmapLayer(): HeatmapLayer = HeatmapLayer(
    MapLayerIds.HEATMAP_LAYER,
    MapLayerIds.PHOTOS_SOURCE,
).apply {
    maxZoom = MapHeatmapConfig.heatmapMaxZoom.toFloat()
    setProperties(
        PropertyFactory.heatmapIntensity(
            interpolate(
                linear(),
                zoom(),
                *MapHeatmapConfig.intensity.map { (z, value) -> stop(z, value.toFloat()) }.toTypedArray(),
            ),
        ),
        PropertyFactory.heatmapColor(
            interpolate(
                linear(),
                heatmapDensity(),
                *MapHeatmapConfig.colorStops.map { (density, css) ->
                    stop(density, parseCssColorExpression(css))
                }.toTypedArray(),
            ),
        ),
        PropertyFactory.heatmapRadius(
            interpolate(
                linear(),
                zoom(),
                *MapHeatmapConfig.radius.map { (z, radius) -> stop(z, radius.toFloat()) }.toTypedArray(),
            ),
        ),
        PropertyFactory.heatmapOpacity(
            interpolate(
                linear(),
                zoom(),
                *MapHeatmapConfig.opacity.map { (z, opacity) -> stop(z, opacity.toFloat()) }.toTypedArray(),
            ),
        ),
    )
}

private fun buildHeatmapPointLayer(): CircleLayer = CircleLayer(
    MapLayerIds.HEATMAP_POINT_LAYER,
    MapLayerIds.PHOTOS_SOURCE,
).apply {
    minZoom = MapHeatmapConfig.pointMinZoom.toFloat()
    setProperties(
        PropertyFactory.circleRadius(
            interpolate(
                linear(),
                zoom(),
                stop(13, 4f),
                stop(17, 11f),
            ),
        ),
        PropertyFactory.circleColor(HEATMAP_POINT_COLOR),
        PropertyFactory.circleStrokeColor(Color.WHITE),
        PropertyFactory.circleStrokeWidth(1.8f),
        PropertyFactory.circleOpacity(
            interpolate(
                linear(),
                zoom(),
                stop(13, 0f),
                stop(15.5, 0.8f),
                stop(16, 1f),
            ),
        ),
    )
}

/**
 * Parses `rgba(r, g, b, a)` and CSS Color 4 `rgb(r g b / a)` strings into native MapLibre
 * [Expression.rgba] nodes so color stops work identically across MapLibre Native builds.
 */
internal fun parseCssColorExpression(css: String): Expression {
    val match = CSS_RGBA_REGEX.matchEntire(css.trim())
        ?: return rgba(0, 0, 0, 0)
    val r = match.groupValues[1].toIntOrNull()?.coerceIn(0, 255) ?: 0
    val g = match.groupValues[2].toIntOrNull()?.coerceIn(0, 255) ?: 0
    val b = match.groupValues[3].toIntOrNull()?.coerceIn(0, 255) ?: 0
    val a = match.groupValues[4].toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: 1.0
    return rgba(r, g, b, a)
}

private val MANAGED_LAYER_IDS = listOf(
    MapLayerIds.DOTS_CIRCLE_LAYER,
    MapLayerIds.HEATMAP_LAYER,
    MapLayerIds.HEATMAP_POINT_LAYER,
)

private val EMPTY_FEATURES: FeatureCollection = FeatureCollection.fromFeatures(emptyList())
private val HEATMAP_POINT_COLOR = Color.rgb(80, 30, 120)
private val CSS_RGBA_REGEX = Regex(
    """rgba?\(\s*(\d+)\s*[,\s]\s*(\d+)\s*[,\s]\s*(\d+)\s*(?:,|/)\s*([0-9]*\.?[0-9]+)\s*\)""",
)
