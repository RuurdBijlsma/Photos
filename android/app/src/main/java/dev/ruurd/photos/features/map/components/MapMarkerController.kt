package dev.ruurd.photos.features.map.components

import android.content.Context
import android.graphics.RectF
import androidx.compose.runtime.Immutable
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Dimension
import coil3.size.Size
import coil3.toBitmap
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.core.image.MediaStoreThumbnail
import dev.ruurd.photos.domain.model.MapInitialCamera
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import timber.log.Timber

@Immutable
data class MapMarkerThumbnailInfo(
    val cloudId: String,
    val localContentUri: String?,
    val isVideo: Boolean,
    val hasThumbnails: Boolean,
)

/**
 * Coordinates the native GL clustered thumbnail `Markers` layer:
 * - Resolves visible clusters and unclustered points strictly on `onCameraIdle` (or style/data reload).
 * - Maintains a per-GeoJSON-generation `clusterId -> previewCloudId` cache using `getClusterLeaves(cluster, 1, 0)`.
 * - Populates a small viewport-only display [GeoJsonSource] so `SymbolLayer` can reference `thumbId`.
 * - Fetches thumbnails through Coil (`heightPx = 144`, `bypassPlatformThumbnail = false`,
 *   `allowHardware(false)`, `memoryCachePolicy(CachePolicy.DISABLED)`) bounded by [Semaphore].
 * - Keeps selected marker/cluster ring in a separate 1-feature highlight source.
 */
class MapMarkerController(
    private val context: Context,
    private val imageLoader: ImageLoader,
    private val scope: CoroutineScope,
    private val lookupThumbnail: (cloudId: String) -> MapMarkerThumbnailInfo?,
    private val getBaseUrl: () -> String,
    private val density: Float,
) {
    val bitmapCache = MapMarkerBitmapCache()

    private val fetchSemaphore = Semaphore(MAX_CONCURRENT_THUMBNAIL_FETCHES)
    private val clusterPreviewCache = HashMap<Long, String>()

    private var currentStyle: Style? = null
    private var currentGeneration: Long = -1L
    private var lastDisplayFeatures: List<Feature> = emptyList()
    private var lastDisplayIds: Set<String> = emptySet()
    private var lastDisplaySignature: List<DisplayFeatureSignature> = emptyList()
    private var syncJob: Job? = null
    private var displayRefreshJob: Job? = null
    private var displayRefreshDirty = false
    private var disposed = false

    private val markerTargetSizePx: Int = (MARKER_DISPLAY_DP * density).toInt().coerceAtLeast(48)
    private val markerBorderWidthPx: Float = (MARKER_BORDER_DP * density).coerceAtLeast(2f)
    private val markerCornerRadiusPx: Float = (MARKER_CORNER_DP * density).coerceAtLeast(6f)

    fun onStyleLoaded(style: Style, generation: Long) {
        if (disposed) return
        currentStyle = style
        bitmapCache.bindStyle(style)
        if (generation != currentGeneration) {
            currentGeneration = generation
            clusterPreviewCache.clear()
        }
        lastDisplaySignature = emptyList()
        // Re-upload cached textures immediately without re-decoding AVIFs.
        if (lastDisplayFeatures.isNotEmpty()) {
            bitmapCache.syncActiveDisplayIds(style, lastDisplayIds)
            style.getSourceAs<GeoJsonSource>(MapLayerIds.MARKERS_DISPLAY_SOURCE)
                ?.setGeoJson(FeatureCollection.fromFeatures(lastDisplayFeatures))
        }
    }

    fun onGenerationChanged(generation: Long) {
        if (generation == currentGeneration) return
        currentGeneration = generation
        clusterPreviewCache.clear()
    }

    fun syncVisibleMarkers(
        map: MapLibreMap,
        style: Style,
        generation: Long,
        awaitTiles: Boolean = false,
    ) {
        if (disposed || currentStyle !== style) return
        onGenerationChanged(generation)
        val source = style.getSourceAs<GeoJsonSource>(MapLayerIds.CLUSTERED_PHOTOS_SOURCE) ?: return

        syncJob?.cancel()
        syncJob = scope.launch {
            var (allClusterFeatures, allPointFeatures) = queryVisibleFeatures(map)
            // Only poll for initial GeoJSON tiles right after setGeoJson/style load, never when
            // panning across genuinely empty ocean/desert viewports.
            var retryCount = 0
            while (awaitTiles &&
                allClusterFeatures.isEmpty() &&
                allPointFeatures.isEmpty() &&
                retryCount < VISIBLE_FEATURE_RETRY_COUNT
            ) {
                delay(VISIBLE_FEATURE_RETRY_DELAY_MS)
                if (disposed || currentStyle !== style || generation != currentGeneration) {
                    return@launch
                }
                val queried = queryVisibleFeatures(map)
                allClusterFeatures = queried.first
                allPointFeatures = queried.second
                retryCount++
            }

            if (disposed || currentStyle !== style || generation != currentGeneration) return@launch

            val seenKeys = HashSet<String>((allClusterFeatures.size + allPointFeatures.size) * 2)
            val displayFeatures = ArrayList<Feature>(allClusterFeatures.size + allPointFeatures.size)
            val displaySignature = ArrayList<DisplayFeatureSignature>(allClusterFeatures.size + allPointFeatures.size)
            val displayThumbIds = HashSet<String>()
            val pendingFetches = LinkedHashMap<String, Pair<MapMarkerShape, MapMarkerThumbnailInfo>>()

            // 1. Resolve clusters (1 leaf per cluster, cached per GeoJSON generation).
            for (feature in allClusterFeatures) {
                if (disposed || currentStyle !== style || generation != currentGeneration) return@launch
                val clusterId = feature.numberProperty(PROP_CLUSTER_ID) ?: continue
                val pointCount = feature.numberProperty(PROP_POINT_COUNT)?.toInt() ?: continue
                val point = feature.geometry() as? Point ?: continue
                val key = "cluster_$clusterId"
                if (!seenKeys.add(key)) continue

                val previewCloudId = clusterPreviewCache[clusterId]
                    ?: runCatching {
                        source.getClusterLeaves(feature, 1L, 0L)
                            .features()
                            ?.firstOrNull()
                            ?.getStringProperty(PROP_ID)
                    }.getOrNull()
                        ?.also { resolved -> clusterPreviewCache[clusterId] = resolved }

                val shape = MapMarkerShape.CLUSTER_CIRCLE
                val thumbId = previewCloudId?.let { markerImageId(shape, it) }
                if (thumbId != null) {
                    displayThumbIds.add(thumbId)
                    if (bitmapCache.get(thumbId) == null && thumbId !in pendingFetches) {
                        val info = lookupThumbnail(previewCloudId)
                        if (info != null) {
                            pendingFetches[thumbId] = shape to info
                        }
                    }
                }

                displayFeatures.add(
                    Feature.fromGeometry(point).apply {
                        addStringProperty(PROP_KEY, key)
                        if (thumbId != null) addStringProperty(PROP_THUMB_ID, thumbId)
                        if (previewCloudId != null) addStringProperty(PROP_CLOUD_ID, previewCloudId)
                        addBooleanProperty(PROP_IS_CLUSTER, true)
                        addBooleanProperty(PROP_IS_VIDEO, false)
                        addNumberProperty(PROP_POINT_COUNT, pointCount)
                        addStringProperty(PROP_COUNT_LABEL, formatClusterCount(pointCount))
                    },
                )
                displaySignature.add(DisplayFeatureSignature(key = key, pointCount = pointCount, thumbId = thumbId))
            }

            // 2. Resolve unclustered points.
            for (feature in allPointFeatures) {
                val cloudId = feature.getStringProperty(PROP_ID) ?: continue
                val isVideo = feature.getBooleanProperty(PROP_IS_VIDEO) ?: false
                val hasThumbnails = feature.getBooleanProperty(PROP_HAS_THUMBNAILS) ?: false
                val point = feature.geometry() as? Point ?: continue
                val key = "photo_$cloudId"
                if (!seenKeys.add(key)) continue

                val shape = resolveMarkerShape(isCluster = false, isVideo = isVideo)
                val thumbId = markerImageId(shape, cloudId)
                displayThumbIds.add(thumbId)
                if (bitmapCache.get(thumbId) == null && thumbId !in pendingFetches) {
                    val info = lookupThumbnail(cloudId) ?: MapMarkerThumbnailInfo(
                        cloudId = cloudId,
                        localContentUri = null,
                        isVideo = isVideo,
                        hasThumbnails = hasThumbnails,
                    )
                    pendingFetches[thumbId] = shape to info
                }

                displayFeatures.add(
                    Feature.fromGeometry(point).apply {
                        addStringProperty(PROP_KEY, key)
                        addStringProperty(PROP_THUMB_ID, thumbId)
                        addStringProperty(PROP_CLOUD_ID, cloudId)
                        addBooleanProperty(PROP_IS_CLUSTER, false)
                        addBooleanProperty(PROP_IS_VIDEO, isVideo)
                        addNumberProperty(PROP_POINT_COUNT, 1)
                    },
                )
                displaySignature.add(DisplayFeatureSignature(key = key, pointCount = 1, thumbId = thumbId))
            }

            if (disposed || currentStyle !== style || generation != currentGeneration) return@launch

            if (displaySignature != lastDisplaySignature) {
                lastDisplayFeatures = displayFeatures
                lastDisplayIds = displayThumbIds
                lastDisplaySignature = displaySignature
                displayRefreshDirty = false
                displayRefreshJob?.cancel()
                displayRefreshJob = null

                style.getSourceAs<GeoJsonSource>(MapLayerIds.MARKERS_DISPLAY_SOURCE)
                    ?.setGeoJson(FeatureCollection.fromFeatures(displayFeatures))
                bitmapCache.syncActiveDisplayIds(style, displayThumbIds)
            }

            // Fetch missing thumbnails concurrently with a tight semaphore bound.
            val baseUrl = getBaseUrl()
            for ((thumbId, shapeAndInfo) in pendingFetches) {
                val (shape, info) = shapeAndInfo
                launch {
                    fetchAndUploadThumbnail(
                        style = style,
                        generation = generation,
                        thumbId = thumbId,
                        shape = shape,
                        info = info,
                        baseUrl = baseUrl,
                    )
                }
            }
        }
    }

    fun handleMapClick(
        map: MapLibreMap,
        style: Style,
        point: LatLng,
        onSelectCluster: (cloudIds: Set<String>) -> Unit,
        onSelectItem: (cloudId: String) -> Unit,
        onClearSelection: () -> Unit,
        onExpandCluster: (camera: MapInitialCamera) -> Unit,
    ) {
        if (disposed || currentStyle !== style) return
        val source = style.getSourceAs<GeoJsonSource>(MapLayerIds.CLUSTERED_PHOTOS_SOURCE) ?: return
        val screenPoint = map.projection.toScreenLocation(point)
        val tapPadPx = TAP_TARGET_PADDING_DP * density
        val tapRect = RectF(
            screenPoint.x - tapPadPx,
            screenPoint.y - tapPadPx,
            screenPoint.x + tapPadPx,
            screenPoint.y + tapPadPx,
        )

        val clusterHit = map.queryRenderedFeatures(tapRect, MapLayerIds.CLUSTER_HIT_LAYER)
            .firstOrNull()
        if (clusterHit != null) {
            val pointCount = clusterHit.numberProperty(PROP_POINT_COUNT)?.toInt() ?: 0
            val geometry = clusterHit.geometry() as? Point
            if (pointCount > CLUSTER_EXPAND_THRESHOLD && geometry != null) {
                val expansionZoom = runCatching {
                    source.getClusterExpansionZoom(clusterHit).toDouble()
                }.getOrElse { (map.cameraPosition.zoom + 2.0).coerceAtMost(18.0) }
                onExpandCluster(
                    MapInitialCamera.Center(
                        latitude = geometry.latitude(),
                        longitude = geometry.longitude(),
                        zoom = expansionZoom,
                    ),
                )
                return
            }

            if (geometry != null) {
                setHighlight(style, geometry, isCluster = true)
            }
            val leaves = runCatching {
                source.getClusterLeaves(clusterHit, pointCount.coerceAtLeast(1).toLong(), 0L).features()
            }.getOrNull().orEmpty()
            val leafIds = leaves.mapNotNullTo(LinkedHashSet()) { it.getStringProperty(PROP_ID) }
            if (leafIds.isNotEmpty()) {
                onSelectCluster(leafIds)
            }
            return
        }

        val pointHit = map.queryRenderedFeatures(tapRect, MapLayerIds.UNCLUSTERED_HIT_LAYER)
            .firstOrNull()
        if (pointHit != null) {
            val cloudId = pointHit.getStringProperty(PROP_ID)
            val geometry = pointHit.geometry() as? Point
            if (cloudId != null) {
                if (geometry != null) {
                    setHighlight(style, geometry, isCluster = false)
                }
                onSelectItem(cloudId)
                return
            }
        }

        clearHighlight(style)
        onClearSelection()
    }

    fun clearHighlight(style: Style?) {
        if (style == null || currentStyle !== style) return
        style.getSourceAs<GeoJsonSource>(MapLayerIds.MARKER_HIGHLIGHT_SOURCE)
            ?.setGeoJson(EMPTY_HIGHLIGHT_FEATURES)
    }

    /**
     * Releases GPU marker textures registered on [style] when leaving `MARKERS` mode while
     * keeping decoded bitmaps in the LRU for instant re-entry.
     */
    fun detachFromStyle(style: Style) {
        syncJob?.cancel()
        syncJob = null
        displayRefreshJob?.cancel()
        displayRefreshJob = null
        displayRefreshDirty = false
        bitmapCache.clearRegisteredImages(style)
        lastDisplayFeatures = emptyList()
        lastDisplayIds = emptySet()
        lastDisplaySignature = emptyList()
        if (currentStyle === style) {
            currentStyle = null
        }
    }

    fun clearCache() {
        syncJob?.cancel()
        syncJob = null
        displayRefreshJob?.cancel()
        displayRefreshJob = null
        displayRefreshDirty = false
        lastDisplayFeatures = emptyList()
        lastDisplayIds = emptySet()
        lastDisplaySignature = emptyList()
        bitmapCache.clear()
        clusterPreviewCache.clear()
    }

    fun dispose() {
        disposed = true
        syncJob?.cancel()
        syncJob = null
        displayRefreshJob?.cancel()
        displayRefreshJob = null
        displayRefreshDirty = false
        lastDisplayFeatures = emptyList()
        lastDisplayIds = emptySet()
        lastDisplaySignature = emptyList()
        bitmapCache.clear()
        clusterPreviewCache.clear()
        currentStyle = null
    }

    private fun setHighlight(style: Style, point: Point, isCluster: Boolean) {
        if (currentStyle !== style) return
        val feature = Feature.fromGeometry(point).apply {
            addBooleanProperty(PROP_IS_CLUSTER, isCluster)
        }
        style.getSourceAs<GeoJsonSource>(MapLayerIds.MARKER_HIGHLIGHT_SOURCE)
            ?.setGeoJson(FeatureCollection.fromFeature(feature))
    }

    private fun queryVisibleFeatures(map: MapLibreMap): Pair<List<Feature>, List<Feature>> {
        val visibleRegion = map.projection.visibleRegion
        val farLeft = visibleRegion.farLeft ?: return emptyList<Feature>() to emptyList()
        val nearRight = visibleRegion.nearRight ?: return emptyList<Feature>() to emptyList()
        val topLeft = map.projection.toScreenLocation(farLeft)
        val bottomRight = map.projection.toScreenLocation(nearRight)
        val rect = RectF(
            minOf(topLeft.x, bottomRight.x),
            minOf(topLeft.y, bottomRight.y),
            maxOf(topLeft.x, bottomRight.x),
            maxOf(topLeft.y, bottomRight.y),
        )
        val rendered = map.queryRenderedFeatures(
            rect,
            MapLayerIds.CLUSTER_HIT_LAYER,
            MapLayerIds.UNCLUSTERED_HIT_LAYER,
        )
        if (rendered.isEmpty()) return emptyList<Feature>() to emptyList()
        val clusters = ArrayList<Feature>()
        val points = ArrayList<Feature>()
        for (feature in rendered) {
            if (feature.hasProperty(PROP_POINT_COUNT)) {
                clusters.add(feature)
            } else {
                points.add(feature)
            }
        }
        return clusters to points
    }

    private suspend fun fetchAndUploadThumbnail(
        style: Style,
        generation: Long,
        thumbId: String,
        shape: MapMarkerShape,
        info: MapMarkerThumbnailInfo,
        baseUrl: String,
    ) {
        try {
            val model = MediaImageRequests.previewModel(
                localContentUri = info.localContentUri,
                cloudId = info.cloudId,
                isVideo = info.isVideo,
                hasThumbnails = info.hasThumbnails,
                baseUrl = baseUrl,
                heightPx = MARKER_FETCH_HEIGHT_PX,
                bypassPlatformThumbnail = false,
            ) ?: return

            val masked = fetchSemaphore.withPermit {
                if (disposed || currentStyle !== style || generation != currentGeneration) return@withPermit null
                val request = ImageRequest.Builder(context)
                    .data(model)
                    .apply {
                        if (model is MediaStoreThumbnail) {
                            size(MARKER_FETCH_HEIGHT_PX, MARKER_FETCH_HEIGHT_PX)
                        } else {
                            size(Size(Dimension.Undefined, Dimension.Pixels(MARKER_FETCH_HEIGHT_PX)))
                        }
                    }
                    .allowHardware(false)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build()

                val result = imageLoader.execute(request) as? SuccessResult ?: return@withPermit null
                val decoded = result.image.toBitmap()
                withContext(Dispatchers.Default) {
                    createMaskedMarkerBitmap(
                        source = decoded,
                        shape = shape,
                        targetSizePx = markerTargetSizePx,
                        borderWidthPx = markerBorderWidthPx,
                        cornerRadiusPx = markerCornerRadiusPx,
                    )
                }
            } ?: return

            if (disposed || currentStyle !== style || generation != currentGeneration) {
                masked.recycle()
                return
            }

            bitmapCache.put(thumbId, masked)
            bitmapCache.ensureUploaded(style, thumbId, masked)
            // MapLibre keeps unresolved iconImage references until the display source re-lays out;
            // coalesce bursts of completing thumbnails into one refresh.
            scheduleDisplaySourceRefresh(style, generation)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Timber.tag(LOG_TAG).w(e, "Failed to decode map marker thumbnail %s", info.cloudId)
        }
    }

    private fun scheduleDisplaySourceRefresh(style: Style, generation: Long) {
        displayRefreshDirty = true
        if (displayRefreshJob?.isActive == true) return
        displayRefreshJob = scope.launch {
            delay(DISPLAY_REFRESH_COALESCE_MS)
            if (disposed || currentStyle !== style || generation != currentGeneration || !displayRefreshDirty) {
                return@launch
            }
            displayRefreshDirty = false
            if (lastDisplayFeatures.isNotEmpty()) {
                style.getSourceAs<GeoJsonSource>(MapLayerIds.MARKERS_DISPLAY_SOURCE)
                    ?.setGeoJson(FeatureCollection.fromFeatures(lastDisplayFeatures))
            }
        }
    }

    private fun Feature.numberProperty(name: String): Long? = if (hasProperty(name)) {
        runCatching { getNumberProperty(name)?.toLong() }.getOrNull()
    } else {
        null
    }

    private data class DisplayFeatureSignature(
        val key: String,
        val pointCount: Int,
        val thumbId: String?,
    )

    companion object {
        const val CLUSTER_EXPAND_THRESHOLD = 500
        const val MARKER_FETCH_HEIGHT_PX = 144
        private const val LOG_TAG = "MapMarkerController"
        // LibavifDecoder uses 2 threads per decode, so 3 permits caps peak decode threads at 6.
        private const val MAX_CONCURRENT_THUMBNAIL_FETCHES = 3
        private const val DISPLAY_REFRESH_COALESCE_MS = 64L

        // Markers sync can run before the clustered GeoJSON tiles finish building, so keep
        // retrying briefly until the hit layers report rendered features.
        private const val VISIBLE_FEATURE_RETRY_COUNT = 40
        private const val VISIBLE_FEATURE_RETRY_DELAY_MS = 150L
        private const val MARKER_DISPLAY_DP = 46f
        private const val MARKER_BORDER_DP = 2f
        private const val MARKER_CORNER_DP = 8f
        private const val TAP_TARGET_PADDING_DP = 26f

        const val PROP_ID = "id"
        const val PROP_KEY = "key"
        const val PROP_THUMB_ID = "thumbId"
        const val PROP_CLOUD_ID = "cloudId"
        const val PROP_IS_CLUSTER = "isCluster"
        const val PROP_IS_VIDEO = "isVideo"
        const val PROP_HAS_THUMBNAILS = "hasThumbnails"
        const val PROP_POINT_COUNT = "point_count"
        const val PROP_CLUSTER_ID = "cluster_id"
        const val PROP_COUNT_LABEL = "countLabel"

        private val EMPTY_HIGHLIGHT_FEATURES: FeatureCollection = FeatureCollection.fromFeatures(emptyList())
    }
}
