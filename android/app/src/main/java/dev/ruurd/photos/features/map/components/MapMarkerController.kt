package dev.ruurd.photos.features.map.components

import android.content.Context
import android.graphics.PointF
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
import dev.ruurd.photos.domain.model.MapBounds
import dev.ruurd.photos.domain.model.MapInitialCamera
import dev.ruurd.photos.domain.model.areMapCoordinatesCoLocated
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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

internal data class MarkerSyncKey(
    val styleToken: Any?,
    val generation: Long,
    val latitude: Double,
    val longitude: Double,
    val zoom: Double,
    val bearing: Double,
    val tilt: Double,
)

internal class MarkerSyncGate {
    private var lastKey: MarkerSyncKey? = null

    fun allow(key: MarkerSyncKey): Boolean {
        if (key == lastKey) return false
        lastKey = key
        return true
    }

    fun reset() {
        lastKey = null
    }
}

/**
 * Coordinates the native GL clustered thumbnail `Markers` layer:
 * - Resolves visible clusters and unclustered points strictly on map idle (or style/data reload).
 * - Maintains a per-GeoJSON-generation `clusterId -> previewCloudId` cache using `getClusterLeaves(cluster, 1, 0)`.
 * - Populates a small viewport-only display [GeoJsonSource] so `SymbolLayer` can reference `thumbId`.
 * - Fetches thumbnails through Coil (`heightPx = 144`, `bypassPlatformThumbnail = false`,
 *   `allowHardware(false)`, `memoryCachePolicy(CachePolicy.DISABLED)`) bounded by [Semaphore].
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
    private val idleSyncGate = MarkerSyncGate()
    private val thumbnailJobs = HashMap<String, Job>()

    private val markerTargetSizePx: Int = (MARKER_DISPLAY_DP * density).toInt().coerceAtLeast(48)
    private val markerBorderWidthPx: Float = (MARKER_BORDER_DP * density).coerceAtLeast(2f)
    private val markerCornerRadiusPx: Float = (MARKER_CORNER_DP * density).coerceAtLeast(6f)

    fun onStyleLoaded(style: Style, generation: Long) {
        if (disposed || !style.isFullyLoaded) return
        cancelThumbnailFetches()
        idleSyncGate.reset()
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
        cancelThumbnailFetches()
        currentGeneration = generation
        clusterPreviewCache.clear()
    }

    fun syncVisibleMarkers(
        map: MapLibreMap,
        style: Style,
        generation: Long,
        awaitTiles: Boolean = false,
    ) {
        if (disposed || currentStyle !== style || !style.isFullyLoaded) return
        onGenerationChanged(generation)
        val source = style.getSourceAs<GeoJsonSource>(MapLayerIds.CLUSTERED_PHOTOS_SOURCE) ?: return
        if (!awaitTiles && !idleSyncGate.allow(syncKey(map, style, generation))) return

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
                if (!isStyleUsable(style, generation)) {
                    return@launch
                }
                val queried = queryVisibleFeatures(map)
                allClusterFeatures = queried.first
                allPointFeatures = queried.second
                retryCount++
            }

            if (!isStyleUsable(style, generation)) return@launch

            val seenKeys = HashSet<String>((allClusterFeatures.size + allPointFeatures.size) * 2)
            val displayFeatures = ArrayList<Feature>(allClusterFeatures.size + allPointFeatures.size)
            val displaySignature = ArrayList<DisplayFeatureSignature>(allClusterFeatures.size + allPointFeatures.size)
            val displayThumbIds = HashSet<String>()
            val pendingFetches = LinkedHashMap<String, Pair<MapMarkerShape, MapMarkerThumbnailInfo>>()

            // 1. Resolve clusters (1 leaf per cluster, cached per GeoJSON generation).
            for (feature in allClusterFeatures) {
                if (!isStyleUsable(style, generation)) return@launch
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

            // 2. Resolve unclustered points with screen-space collapsing and a display cap so
            // densely packed spots never flood MARKERS_DISPLAY_SOURCE or thrash the bitmap LRU.
            val cellSizePx = (COLLAPSE_CELL_DP * density).coerceAtLeast(16f)
            val occupiedCells = HashMap<Long, Int>()
            var emittedCount = displayFeatures.size
            for (feature in displayFeatures) {
                val pt = feature.geometry() as? Point ?: continue
                val screen = map.projection.toScreenLocation(LatLng(pt.latitude(), pt.longitude()))
                val cellKey = screenCellKey(screen.x, screen.y, cellSizePx)
                occupiedCells[cellKey] = -1 // Already occupied by a cluster.
            }

            val unclusteredGroups = ArrayList<UnclusteredDisplayGroup>()
            val unclusteredGroupByCell = HashMap<Long, Int>()
            for (feature in allPointFeatures) {
                val cloudId = feature.getStringProperty(PROP_ID) ?: continue
                val isVideo = feature.getBooleanProperty(PROP_IS_VIDEO) ?: false
                val hasThumbnails = feature.getBooleanProperty(PROP_HAS_THUMBNAILS) ?: false
                val point = feature.geometry() as? Point ?: continue
                val key = "photo_$cloudId"
                if (!seenKeys.add(key)) continue

                val screen = map.projection.toScreenLocation(LatLng(point.latitude(), point.longitude()))
                val cellKey = screenCellKey(screen.x, screen.y, cellSizePx)
                if (occupiedCells[cellKey] == -1) {
                    // Already visually covered by a cluster badge at the same screen cell.
                    continue
                }
                val existingGroupIdx = unclusteredGroupByCell[cellKey]
                if (existingGroupIdx != null) {
                    unclusteredGroups[existingGroupIdx].count++
                    continue
                }
                if (emittedCount >= MAX_DISPLAY_MARKERS) {
                    break
                }

                unclusteredGroupByCell[cellKey] = unclusteredGroups.size
                unclusteredGroups.add(
                    UnclusteredDisplayGroup(
                        cloudId = cloudId,
                        isVideo = isVideo,
                        hasThumbnails = hasThumbnails,
                        point = point,
                        key = key,
                        count = 1,
                    ),
                )
                emittedCount++
            }

            for (group in unclusteredGroups) {
                val isStack = group.count > 1
                val shape = resolveMarkerShape(isCluster = isStack, isVideo = group.isVideo)
                val thumbId = markerImageId(shape, group.cloudId)
                displayThumbIds.add(thumbId)
                if (bitmapCache.get(thumbId) == null && thumbId !in pendingFetches) {
                    val info = lookupThumbnail(group.cloudId) ?: MapMarkerThumbnailInfo(
                        cloudId = group.cloudId,
                        localContentUri = null,
                        isVideo = group.isVideo,
                        hasThumbnails = group.hasThumbnails,
                    )
                    pendingFetches[thumbId] = shape to info
                }

                displayFeatures.add(
                    Feature.fromGeometry(group.point).apply {
                        addStringProperty(PROP_KEY, group.key)
                        addStringProperty(PROP_THUMB_ID, thumbId)
                        addStringProperty(PROP_CLOUD_ID, group.cloudId)
                        addBooleanProperty(PROP_IS_CLUSTER, isStack)
                        addBooleanProperty(PROP_IS_VIDEO, !isStack && group.isVideo)
                        addNumberProperty(PROP_POINT_COUNT, group.count)
                        if (isStack) {
                            addStringProperty(PROP_COUNT_LABEL, formatClusterCount(group.count))
                        }
                    },
                )
                displaySignature.add(
                    DisplayFeatureSignature(key = group.key, pointCount = group.count, thumbId = thumbId),
                )
            }

            if (!isStyleUsable(style, generation)) return@launch

            // Cancel thumbnail fetches for markers that are no longer on screen so panning or
            // zooming stops wasting decode permits on stale thumbnails.
            val staleJobIds = thumbnailJobs.keys.filter { it !in displayThumbIds }
            for (staleId in staleJobIds) {
                thumbnailJobs.remove(staleId)?.cancel()
            }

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

            // Fetch missing thumbnails concurrently with a tight semaphore bound. Launched on
            // the controller scope so a later sync cancelling syncJob does not abort them.
            val baseUrl = getBaseUrl()
            for ((thumbId, shapeAndInfo) in pendingFetches) {
                if (thumbnailJobs[thumbId]?.isActive == true) continue
                val (shape, info) = shapeAndInfo
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        fetchAndUploadThumbnail(
                            style = style,
                            generation = generation,
                            thumbId = thumbId,
                            shape = shape,
                            info = info,
                            baseUrl = baseUrl,
                        )
                    } finally {
                        if (thumbnailJobs[thumbId] === coroutineContext[Job]) {
                            thumbnailJobs.remove(thumbId)
                        }
                    }
                }
                thumbnailJobs[thumbId] = job
                job.start()
            }
        }
    }

    fun handleMapClick(
        map: MapLibreMap,
        style: Style,
        point: LatLng,
        onExpandCluster: (camera: MapInitialCamera) -> Unit,
        onOpenStack: (cloudIds: Set<String>) -> Unit,
        onOpenItem: (cloudId: String) -> Unit,
    ) {
        if (disposed || currentStyle !== style || !style.isFullyLoaded) return
        val source = style.getSourceAs<GeoJsonSource>(MapLayerIds.CLUSTERED_PHOTOS_SOURCE) ?: return
        val screenPoint = map.projection.toScreenLocation(point)
        val tapPadPx = TAP_TARGET_PADDING_DP * density
        val tapRect = RectF(
            screenPoint.x - tapPadPx,
            screenPoint.y - tapPadPx,
            screenPoint.x + tapPadPx,
            screenPoint.y + tapPadPx,
        )

        val clusterHits = map.queryRenderedFeatures(tapRect, MapLayerIds.CLUSTER_HIT_LAYER)
        if (clusterHits.isNotEmpty()) {
            val clusterHit = closestFeatureTo(map, screenPoint, clusterHits) ?: return
            handleClusterClick(
                map = map,
                source = source,
                clusterHit = clusterHit,
                onExpandCluster = onExpandCluster,
                onOpenStack = onOpenStack,
            )
            return
        }

        val pointHits = map.queryRenderedFeatures(tapRect, MapLayerIds.UNCLUSTERED_HIT_LAYER)
        if (pointHits.isNotEmpty()) {
            handleUnclusteredClick(
                map = map,
                screenPoint = screenPoint,
                pointHits = pointHits,
                onOpenStack = onOpenStack,
                onOpenItem = onOpenItem,
            )
        }
    }

    private fun handleClusterClick(
        map: MapLibreMap,
        source: GeoJsonSource,
        clusterHit: Feature,
        onExpandCluster: (camera: MapInitialCamera) -> Unit,
        onOpenStack: (cloudIds: Set<String>) -> Unit,
    ) {
        val pointCount = clusterHit.numberProperty(PROP_POINT_COUNT)?.toInt() ?: 0
        val clusterPoint = clusterHit.geometry() as? Point ?: return
        val currentZoom = map.cameraPosition.zoom
        val maxExpandZoom = minOf(map.maxZoomLevel, CLUSTER_MAX_EXPAND_ZOOM)
        val hasFullLeaves = pointCount <= MAX_CLUSTER_LEAVES_FOR_BOUNDS
        val fetchLimit = pointCount.coerceIn(1, MAX_CLUSTER_LEAVES_FOR_BOUNDS)

        val leaves = runCatching {
            source.getClusterLeaves(clusterHit, fetchLimit.toLong(), 0L).features()
        }.getOrNull().orEmpty()
        val coords = leaves.mapNotNull { leaf ->
            (leaf.geometry() as? Point)?.let { it.latitude() to it.longitude() }
        }
        val sampledCoLocated = coords.isNotEmpty() && areMapCoordinatesCoLocated(coords)

        if (hasFullLeaves && (sampledCoLocated || currentZoom >= maxExpandZoom - 0.1)) {
            val leafIds = leaves.mapNotNullTo(LinkedHashSet()) { it.getStringProperty(PROP_ID) }
            if (leafIds.isNotEmpty()) {
                onOpenStack(leafIds)
                return
            }
        }

        if (!hasFullLeaves && (sampledCoLocated || currentZoom >= maxExpandZoom - 0.1)) {
            val allLeaves = runCatching {
                source.getClusterLeaves(clusterHit, pointCount.toLong(), 0L).features()
            }.getOrNull().orEmpty()
            val allCoords = allLeaves.mapNotNull { leaf ->
                (leaf.geometry() as? Point)?.let { it.latitude() to it.longitude() }
            }
            if ((allCoords.isNotEmpty() && areMapCoordinatesCoLocated(allCoords)) ||
                currentZoom >= maxExpandZoom - 0.1
            ) {
                val leafIds = allLeaves.mapNotNullTo(LinkedHashSet()) { it.getStringProperty(PROP_ID) }
                if (leafIds.isNotEmpty()) {
                    onOpenStack(leafIds)
                    return
                }
            }
        }

        val expansionZoom = runCatching {
            source.getClusterExpansionZoom(clusterHit).toDouble()
        }.getOrElse { (currentZoom + 2.0).coerceAtMost(maxExpandZoom) }
            .coerceAtMost(maxExpandZoom)

        if (hasFullLeaves && coords.size >= 2) {
            val minLat = coords.minOf { it.first }
            val maxLat = coords.maxOf { it.first }
            val minLon = coords.minOf { it.second }
            val maxLon = coords.maxOf { it.second }
            if (maxLon - minLon <= 180.0) {
                if (currentZoom + 0.1 >= expansionZoom && expansionZoom >= maxExpandZoom) {
                    val leafIds = leaves.mapNotNullTo(LinkedHashSet()) { it.getStringProperty(PROP_ID) }
                    if (leafIds.isNotEmpty()) {
                        onOpenStack(leafIds)
                        return
                    }
                }
                onExpandCluster(
                    MapInitialCamera.FitBounds(
                        bounds = MapBounds(west = minLon, south = minLat, east = maxLon, north = maxLat),
                        paddingPx = CLUSTER_FIT_PADDING_PX,
                        maxZoom = maxExpandZoom,
                    ),
                )
                return
            }
        }

        onExpandCluster(
            MapInitialCamera.Center(
                latitude = clusterPoint.latitude(),
                longitude = clusterPoint.longitude(),
                zoom = maxOf(expansionZoom, (currentZoom + 1.0).coerceAtMost(maxExpandZoom)),
            ),
        )
    }

    private fun handleUnclusteredClick(
        map: MapLibreMap,
        screenPoint: PointF,
        pointHits: List<Feature>,
        onOpenStack: (cloudIds: Set<String>) -> Unit,
        onOpenItem: (cloudId: String) -> Unit,
    ) {
        val closest = closestFeatureTo(map, screenPoint, pointHits) ?: return
        val closestId = closest.getStringProperty(PROP_ID) ?: return
        val closestGeo = closest.geometry() as? Point
        if (closestGeo == null) {
            onOpenItem(closestId)
            return
        }

        val closestScreen = map.projection.toScreenLocation(
            LatLng(closestGeo.latitude(), closestGeo.longitude()),
        )
        val stackRadiusPx = STACK_OVERLAP_DISTANCE_DP * density
        val stackRadiusSq = stackRadiusPx * stackRadiusPx

        val stackedIds = LinkedHashSet<String>()
        stackedIds.add(closestId)
        for (candidate in pointHits) {
            val id = candidate.getStringProperty(PROP_ID) ?: continue
            if (id == closestId) continue
            val geo = candidate.geometry() as? Point ?: continue
            val candidateScreen = map.projection.toScreenLocation(LatLng(geo.latitude(), geo.longitude()))
            val dx = candidateScreen.x - closestScreen.x
            val dy = candidateScreen.y - closestScreen.y
            val isCloseOnScreen = (dx * dx + dy * dy) <= stackRadiusSq
            val isCoLocated = areMapCoordinatesCoLocated(
                listOf(
                    closestGeo.latitude() to closestGeo.longitude(),
                    geo.latitude() to geo.longitude(),
                ),
            )
            if (isCloseOnScreen || isCoLocated) {
                stackedIds.add(id)
            }
        }

        if (stackedIds.size > 1) {
            onOpenStack(stackedIds)
        } else {
            onOpenItem(closestId)
        }
    }

    private fun closestFeatureTo(
        map: MapLibreMap,
        target: PointF,
        features: List<Feature>,
    ): Feature? {
        var best: Feature? = null
        var bestDistSq = Float.MAX_VALUE
        for (feature in features) {
            val geo = feature.geometry() as? Point ?: continue
            val screen = map.projection.toScreenLocation(LatLng(geo.latitude(), geo.longitude()))
            val dx = screen.x - target.x
            val dy = screen.y - target.y
            val distSq = dx * dx + dy * dy
            if (distSq < bestDistSq) {
                bestDistSq = distSq
                best = feature
            }
        }
        return best ?: features.firstOrNull()
    }

    fun canRemoveUnusedStyleImage(id: String): Boolean = bitmapCache.canRemoveUnusedStyleImage(id)

    /**
     * Releases GPU marker textures registered on [style] when leaving `MARKERS` mode while
     * keeping decoded bitmaps in the LRU for instant re-entry.
     */
    fun detachFromStyle(style: Style) {
        syncJob?.cancel()
        syncJob = null
        cancelThumbnailFetches()
        idleSyncGate.reset()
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
        cancelThumbnailFetches()
        idleSyncGate.reset()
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
        cancelThumbnailFetches()
        idleSyncGate.reset()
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
                if (!isStyleUsable(style, generation)) return@withPermit null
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

            if (!isStyleUsable(style, generation)) {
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
            if (!isStyleUsable(style, generation) || !displayRefreshDirty) {
                return@launch
            }
            displayRefreshDirty = false
            if (lastDisplayFeatures.isNotEmpty()) {
                style.getSourceAs<GeoJsonSource>(MapLayerIds.MARKERS_DISPLAY_SOURCE)
                    ?.setGeoJson(FeatureCollection.fromFeatures(lastDisplayFeatures))
            }
        }
    }

    private fun isStyleUsable(style: Style, generation: Long): Boolean = !disposed && currentStyle === style && style.isFullyLoaded && generation == currentGeneration

    private fun syncKey(map: MapLibreMap, style: Style, generation: Long): MarkerSyncKey {
        val camera = map.cameraPosition
        val target = camera.target
        return MarkerSyncKey(
            styleToken = style,
            generation = generation,
            latitude = target?.latitude ?: 0.0,
            longitude = target?.longitude ?: 0.0,
            zoom = camera.zoom,
            bearing = camera.bearing,
            tilt = camera.tilt,
        )
    }

    private fun cancelThumbnailFetches() {
        thumbnailJobs.values.forEach { it.cancel() }
        thumbnailJobs.clear()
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

    private class UnclusteredDisplayGroup(
        val cloudId: String,
        val isVideo: Boolean,
        val hasThumbnails: Boolean,
        val point: Point,
        val key: String,
        var count: Int,
    )

    private fun screenCellKey(x: Float, y: Float, cellSizePx: Float): Long {
        val cx = (x / cellSizePx).toInt()
        val cy = (y / cellSizePx).toInt()
        return (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)
    }

    companion object {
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
        private const val STACK_OVERLAP_DISTANCE_DP = 16f
        private const val COLLAPSE_CELL_DP = 24f

        // Keep visible display markers safely below the bitmap LRU capacity (~150-180 bitmaps).
        private const val MAX_DISPLAY_MARKERS = 150
        private const val CLUSTER_FIT_PADDING_PX = 80
        internal const val MAX_CLUSTER_LEAVES_FOR_BOUNDS = 500
        private const val CLUSTER_MAX_EXPAND_ZOOM = CLUSTER_MAX_ZOOM + 1.0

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
    }
}
