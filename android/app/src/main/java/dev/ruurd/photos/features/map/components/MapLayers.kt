package dev.ruurd.photos.features.map.components

import android.graphics.Color
import dev.ruurd.photos.domain.model.MapHeatmapConfig
import dev.ruurd.photos.domain.model.MapLayerMode
import dev.ruurd.photos.domain.model.MapStylePreset
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.eq
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.has
import org.maplibre.android.style.expressions.Expression.heatmapDensity
import org.maplibre.android.style.expressions.Expression.interpolate
import org.maplibre.android.style.expressions.Expression.linear
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.not
import org.maplibre.android.style.expressions.Expression.rgba
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.expressions.Expression.switchCase
import org.maplibre.android.style.expressions.Expression.zoom
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.FeatureCollection

object MapLayerIds {
    const val PHOTOS_SOURCE = "photos-map-source"
    const val CLUSTERED_PHOTOS_SOURCE = "photos-map-clustered-source"
    const val MARKERS_DISPLAY_SOURCE = "photos-markers-display-source"
    const val MARKER_HIGHLIGHT_SOURCE = "photos-marker-highlight-source"

    const val DOTS_CIRCLE_LAYER = "photos-dots-circle"
    const val HEATMAP_LAYER = "photos-heat"
    const val HEATMAP_POINT_LAYER = "photos-heat-point"

    const val CLUSTER_HIT_LAYER = "photos-cluster-hit"
    const val UNCLUSTERED_HIT_LAYER = "photos-unclustered-hit"
    const val MARKERS_FALLBACK_LAYER = "photos-markers-fallback"
    const val MARKER_HIGHLIGHT_LAYER = "photos-marker-highlight"
    const val MARKER_THUMB_SYMBOL_LAYER = "photos-marker-thumbs"
    const val CLUSTER_BADGE_LAYER = "photos-cluster-badge"

    const val BADGE_PILL_IMAGE_ID = "photos-cluster-badge-pill"
}

/**
 * Registers the map GeoJSON source(s) and active native GL layer(s) on [style]. Safe to call on
 * every `onDidFinishLoadingStyle` and whenever the user switches layer modes or theme colors.
 */
fun registerMapPhotoLayers(
    style: Style,
    stylePreset: MapStylePreset,
    layerMode: MapLayerMode,
    primaryColorArgb: Int,
    secondaryColorArgb: Int,
    featureCollection: FeatureCollection?,
    density: Float = 1f,
) {
    removeMapPhotoLayers(style)

    val features = featureCollection ?: EMPTY_FEATURES
    val wantsClustered = layerMode == MapLayerMode.MARKERS

    // Separate source IDs keep cached clustered and unclustered tiles from bleeding into each
    // other when switching layer modes.
    val sourceId = if (wantsClustered) {
        MapLayerIds.CLUSTERED_PHOTOS_SOURCE
    } else {
        MapLayerIds.PHOTOS_SOURCE
    }
    val staleSourceId = if (wantsClustered) {
        MapLayerIds.PHOTOS_SOURCE
    } else {
        MapLayerIds.CLUSTERED_PHOTOS_SOURCE
    }
    removeSourceIfPresent(style, staleSourceId)
    val existingSource = style.getSourceAs<GeoJsonSource>(sourceId)
    if (existingSource == null) {
        val options = if (wantsClustered) {
            GeoJsonOptions()
                .withCluster(true)
                .withClusterMaxZoom(CLUSTER_MAX_ZOOM)
                .withClusterRadius(CLUSTER_RADIUS_PX)
        } else {
            GeoJsonOptions()
        }
        style.addSource(GeoJsonSource(sourceId, features, options))
    } else {
        existingSource.setGeoJson(features)
    }

    if (wantsClustered) {
        ensureSource(style, MapLayerIds.MARKERS_DISPLAY_SOURCE)
        ensureSource(style, MapLayerIds.MARKER_HIGHLIGHT_SOURCE)
        registerBadgePillImage(style, primaryColorArgb, density)

        style.addLayer(buildClusterHitLayer())
        style.addLayer(buildUnclusteredHitLayer())
        style.addLayer(buildMarkersFallbackLayer(primaryColorArgb))
        style.addLayer(buildMarkerHighlightLayer(secondaryColorArgb))
        style.addLayer(buildMarkerThumbSymbolLayer())
        style.addLayer(buildClusterBadgeLayer(stylePreset.glyphFont))
    } else {
        removeSourceIfPresent(style, MapLayerIds.MARKERS_DISPLAY_SOURCE)
        removeSourceIfPresent(style, MapLayerIds.MARKER_HIGHLIGHT_SOURCE)
        runCatching { style.removeImage(MapLayerIds.BADGE_PILL_IMAGE_ID) }

        when (layerMode) {
            MapLayerMode.DOTS -> style.addLayer(buildDotsLayer(primaryColorArgb))

            MapLayerMode.HEATMAP -> {
                style.addLayer(buildHeatmapLayer())
                style.addLayer(buildHeatmapPointLayer())
            }

            MapLayerMode.MARKERS -> Unit
        }
    }
}

fun updateMapPhotoSource(
    style: Style,
    featureCollection: FeatureCollection?,
) {
    val source = style.getSourceAs<GeoJsonSource>(MapLayerIds.CLUSTERED_PHOTOS_SOURCE)
        ?: style.getSourceAs<GeoJsonSource>(MapLayerIds.PHOTOS_SOURCE)
        ?: return
    source.setGeoJson(featureCollection ?: EMPTY_FEATURES)
}

fun removeMapPhotoLayers(style: Style) {
    for (layerId in MANAGED_LAYER_IDS) {
        if (style.getLayer(layerId) != null) {
            style.removeLayer(layerId)
        }
    }
}

private fun ensureSource(style: Style, sourceId: String) {
    if (style.getSource(sourceId) == null) {
        style.addSource(GeoJsonSource(sourceId, EMPTY_FEATURES))
    }
}

private fun removeSourceIfPresent(style: Style, sourceId: String) {
    if (style.getSource(sourceId) != null) {
        style.removeSource(sourceId)
    }
}

private fun registerBadgePillImage(
    style: Style,
    primaryColorArgb: Int,
    density: Float,
) {
    val pill = createClusterBadgePillBitmap(
        primaryColorArgb = primaryColorArgb,
        widthPx = (BADGE_PILL_WIDTH_DP * density).toInt(),
        heightPx = (BADGE_PILL_HEIGHT_DP * density).toInt(),
        borderWidthPx = (BADGE_PILL_BORDER_DP * density).coerceAtLeast(1.5f),
    )
    runCatching { style.removeImage(MapLayerIds.BADGE_PILL_IMAGE_ID) }
    style.addImage(MapLayerIds.BADGE_PILL_IMAGE_ID, pill)
}

private fun buildClusterHitLayer(): CircleLayer = CircleLayer(
    MapLayerIds.CLUSTER_HIT_LAYER,
    MapLayerIds.CLUSTERED_PHOTOS_SOURCE,
).apply {
    setFilter(has(MapMarkerController.PROP_POINT_COUNT))
    setProperties(
        PropertyFactory.circleRadius(CLUSTER_HIT_RADIUS_DP),
        PropertyFactory.circleOpacity(HIT_LAYER_OPACITY),
        PropertyFactory.circleStrokeOpacity(HIT_LAYER_OPACITY),
    )
}

private fun buildUnclusteredHitLayer(): CircleLayer = CircleLayer(
    MapLayerIds.UNCLUSTERED_HIT_LAYER,
    MapLayerIds.CLUSTERED_PHOTOS_SOURCE,
).apply {
    setFilter(not(has(MapMarkerController.PROP_POINT_COUNT)))
    setProperties(
        PropertyFactory.circleRadius(UNCLUSTERED_HIT_RADIUS_DP),
        PropertyFactory.circleOpacity(HIT_LAYER_OPACITY),
        PropertyFactory.circleStrokeOpacity(HIT_LAYER_OPACITY),
    )
}

/**
 * Draws lightweight circles immediately behind thumbnails so points are always visible while
 * Coil decodes thumbnails or when offline.
 */
private fun buildMarkersFallbackLayer(primaryColorArgb: Int): CircleLayer = CircleLayer(
    MapLayerIds.MARKERS_FALLBACK_LAYER,
    MapLayerIds.MARKERS_DISPLAY_SOURCE,
).withProperties(
    PropertyFactory.circleRadius(
        switchCase(
            eq(get(MapMarkerController.PROP_IS_CLUSTER), literal(true)),
            literal(CLUSTER_FALLBACK_RADIUS_DP),
            literal(PHOTO_FALLBACK_RADIUS_DP),
        ),
    ),
    PropertyFactory.circleColor(
        switchCase(
            eq(get(MapMarkerController.PROP_IS_CLUSTER), literal(true)),
            Expression.color(primaryColorArgb),
            Expression.color(FALLBACK_PHOTO_FILL_COLOR),
        ),
    ),
    PropertyFactory.circleStrokeColor(
        switchCase(
            eq(get(MapMarkerController.PROP_IS_VIDEO), literal(true)),
            Expression.color(VIDEO_MARKER_BORDER_COLOR),
            Expression.color(Color.WHITE),
        ),
    ),
    PropertyFactory.circleStrokeWidth(2f),
    PropertyFactory.circleOpacity(0.92f),
)

private fun buildMarkerHighlightLayer(secondaryColorArgb: Int): CircleLayer = CircleLayer(
    MapLayerIds.MARKER_HIGHLIGHT_LAYER,
    MapLayerIds.MARKER_HIGHLIGHT_SOURCE,
).withProperties(
    PropertyFactory.circleRadius(
        switchCase(
            eq(get(MapMarkerController.PROP_IS_CLUSTER), literal(true)),
            literal(CLUSTER_HIGHLIGHT_RADIUS_DP),
            literal(PHOTO_HIGHLIGHT_RADIUS_DP),
        ),
    ),
    PropertyFactory.circleColor(secondaryColorArgb),
    PropertyFactory.circleOpacity(0.32f),
    PropertyFactory.circleStrokeColor(secondaryColorArgb),
    PropertyFactory.circleStrokeWidth(3f),
)

private fun buildMarkerThumbSymbolLayer(): SymbolLayer = SymbolLayer(
    MapLayerIds.MARKER_THUMB_SYMBOL_LAYER,
    MapLayerIds.MARKERS_DISPLAY_SOURCE,
).withProperties(
    PropertyFactory.iconImage(get(MapMarkerController.PROP_THUMB_ID)),
    PropertyFactory.iconAllowOverlap(true),
    PropertyFactory.iconIgnorePlacement(true),
    PropertyFactory.iconSize(1f),
    PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
)

private fun buildClusterBadgeLayer(glyphFont: String): SymbolLayer = SymbolLayer(
    MapLayerIds.CLUSTER_BADGE_LAYER,
    MapLayerIds.MARKERS_DISPLAY_SOURCE,
).apply {
    setFilter(eq(get(MapMarkerController.PROP_IS_CLUSTER), literal(true)))
    setProperties(
        PropertyFactory.iconImage(MapLayerIds.BADGE_PILL_IMAGE_ID),
        PropertyFactory.iconTextFit(Property.ICON_TEXT_FIT_BOTH),
        PropertyFactory.iconTextFitPadding(arrayOf(2f, 6f, 2f, 6f)),
        PropertyFactory.iconAllowOverlap(true),
        PropertyFactory.iconIgnorePlacement(true),
        PropertyFactory.textField(get(MapMarkerController.PROP_COUNT_LABEL)),
        PropertyFactory.textFont(arrayOf(glyphFont)),
        PropertyFactory.textSize(11.5f),
        PropertyFactory.textColor(Color.WHITE),
        PropertyFactory.textAllowOverlap(true),
        PropertyFactory.textIgnorePlacement(true),
        PropertyFactory.textOffset(arrayOf(1.35f, -1.35f)),
        PropertyFactory.iconOffset(arrayOf(0f, 0f)),
    )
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
    MapLayerIds.CLUSTER_BADGE_LAYER,
    MapLayerIds.MARKER_THUMB_SYMBOL_LAYER,
    MapLayerIds.MARKER_HIGHLIGHT_LAYER,
    MapLayerIds.MARKERS_FALLBACK_LAYER,
    MapLayerIds.UNCLUSTERED_HIT_LAYER,
    MapLayerIds.CLUSTER_HIT_LAYER,
    MapLayerIds.DOTS_CIRCLE_LAYER,
    MapLayerIds.HEATMAP_LAYER,
    MapLayerIds.HEATMAP_POINT_LAYER,
)

private val EMPTY_FEATURES: FeatureCollection = FeatureCollection.fromFeatures(emptyList())
private val HEATMAP_POINT_COLOR = Color.rgb(80, 30, 120)
private val FALLBACK_PHOTO_FILL_COLOR = Color.argb(180, 36, 36, 42)
private const val CLUSTER_MAX_ZOOM = 17
private const val CLUSTER_RADIUS_PX = 48
private const val CLUSTER_HIT_RADIUS_DP = 28f
private const val UNCLUSTERED_HIT_RADIUS_DP = 22f

// MapLibre excludes fully transparent layers from queryRenderedFeatures.
private const val HIT_LAYER_OPACITY = 0.01f
private const val CLUSTER_FALLBACK_RADIUS_DP = 20f
private const val PHOTO_FALLBACK_RADIUS_DP = 14f
private const val CLUSTER_HIGHLIGHT_RADIUS_DP = 29f
private const val PHOTO_HIGHLIGHT_RADIUS_DP = 27f
private const val BADGE_PILL_WIDTH_DP = 26f
private const val BADGE_PILL_HEIGHT_DP = 20f
private const val BADGE_PILL_BORDER_DP = 1.5f
private val CSS_RGBA_REGEX = Regex(
    """rgba?\(\s*(\d+)\s*[,\s]\s*(\d+)\s*[,\s]\s*(\d+)\s*(?:,|/)\s*([0-9]*\.?[0-9]+)\s*\)""",
)
