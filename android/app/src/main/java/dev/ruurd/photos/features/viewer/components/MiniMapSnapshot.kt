package dev.ruurd.photos.features.viewer.components

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import dev.ruurd.photos.domain.model.MapStylePreset
import dev.ruurd.photos.domain.model.SATELLITE_STYLE_JSON
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter
import timber.log.Timber
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Cache key for static mini-map preview snapshots. Coordinates are rounded to 3 decimal places
 * (~100 m, matching zoom 11.5 where 1 px covers ~30–75 m) so burst and trip photos reuse snapshots.
 */
internal data class MiniMapSnapshotKey(
    val latE3: Int,
    val lonE3: Int,
    val isDark: Boolean,
    val widthPx: Int,
    val heightPx: Int,
)

internal fun miniMapSnapshotKey(
    latitude: Double,
    longitude: Double,
    isDark: Boolean,
    widthPx: Int,
    heightPx: Int,
): MiniMapSnapshotKey = MiniMapSnapshotKey(
    latE3 = (latitude * 1000.0).roundToInt(),
    lonE3 = (longitude * 1000.0).roundToInt(),
    isDark = isDark,
    widthPx = bucketSizePx(widthPx),
    heightPx = bucketSizePx(heightPx),
)

private fun bucketSizePx(sizePx: Int): Int {
    val clamped = sizePx.coerceAtLeast(MIN_SNAPSHOT_PX)
    return ((clamped + SIZE_BUCKET_STEP_PX / 2) / SIZE_BUCKET_STEP_PX) * SIZE_BUCKET_STEP_PX
}

/**
 * Small bounded LRU cache for mini-map snapshot bitmaps (at most [maxEntries] items and
 * [maxBytes] bytes). Keeps RAM usage low across swipes and instant on revisit.
 */
internal class MiniMapSnapshotCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
) {
    private val entries = LinkedHashMap<MiniMapSnapshotKey, Entry>(maxEntries, 0.75f, true)
    private var totalBytes: Int = 0

    @Synchronized
    fun get(key: MiniMapSnapshotKey): Bitmap? = entries[key]?.bitmap

    @Synchronized
    fun put(key: MiniMapSnapshotKey, bitmap: Bitmap, byteCount: Int = bitmap.allocationByteCount) {
        if (byteCount > maxBytes) return
        val previous = entries.put(key, Entry(bitmap, byteCount))
        if (previous != null) {
            totalBytes -= previous.byteCount
        }
        totalBytes += byteCount
        trim()
    }

    @Synchronized
    fun clear() {
        entries.clear()
        totalBytes = 0
    }

    @Synchronized
    fun size(): Int = entries.size

    private fun trim() {
        val iterator = entries.entries.iterator()
        while ((entries.size > maxEntries || totalBytes > maxBytes) && iterator.hasNext()) {
            val evicted = iterator.next()
            totalBytes -= evicted.value.byteCount
            iterator.remove()
        }
    }

    private data class Entry(
        val bitmap: Bitmap,
        val byteCount: Int,
    )

    companion object {
        const val DEFAULT_MAX_ENTRIES = 6
        const val DEFAULT_MAX_BYTES = 8 * 1024 * 1024
    }
}

/**
 * Serialized offscreen MapLibre [MapSnapshotter] renderer with a small in-memory LRU cache.
 * At most one snapshot renders at a time so rapid pager swipes never stack EGL contexts.
 */
internal object MiniMapSnapshotRenderer {
    private val cache = MiniMapSnapshotCache()
    private val renderMutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun getCached(key: MiniMapSnapshotKey): Bitmap? = cache.get(key)

    fun clear() {
        cache.clear()
    }

    suspend fun render(
        context: Context,
        key: MiniMapSnapshotKey,
        latitude: Double,
        longitude: Double,
        isDark: Boolean,
        density: Float,
    ): Bitmap? {
        cache.get(key)?.let { return it }

        val appContext = context.applicationContext
        val stylePreset = MapStylePreset.defaultForDarkTheme(isDark)
        val pixelRatio = density.coerceIn(1f, MAX_SNAPSHOT_PIXEL_RATIO)
        val logicalWidth = (key.widthPx / pixelRatio).roundToInt().coerceAtLeast(1)
        val logicalHeight = (key.heightPx / pixelRatio).roundToInt().coerceAtLeast(1)

        return renderMutex.withLock {
            cache.get(key)?.let { return@withLock it }

            val rawBitmap = try {
                withContext(Dispatchers.Main.immediate) {
                    MapLibre.getInstance(appContext)
                    takeSnapshot(
                        context = appContext,
                        stylePreset = stylePreset,
                        latitude = latitude,
                        longitude = longitude,
                        logicalWidth = logicalWidth,
                        logicalHeight = logicalHeight,
                        pixelRatio = pixelRatio,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.tag(LOG_TAG).w(e, "Failed to render mini-map snapshot")
                null
            } ?: return@withLock null

            // Convert to RGB_565 to halve RAM compared to ARGB_8888; the mini-map is opaque.
            val storedBitmap = withContext(Dispatchers.Default) {
                rawBitmap.copy(Bitmap.Config.RGB_565, false) ?: rawBitmap
            }
            if (storedBitmap !== rawBitmap) {
                rawBitmap.recycle()
            }
            cache.put(key, storedBitmap)
            storedBitmap
        }
    }

    private suspend fun takeSnapshot(
        context: Context,
        stylePreset: MapStylePreset,
        latitude: Double,
        longitude: Double,
        logicalWidth: Int,
        logicalHeight: Int,
        pixelRatio: Float,
    ): Bitmap? = suspendCancellableCoroutine { continuation ->
        val styleBuilder = stylePreset.styleUrl
            ?.let { Style.Builder().fromUri(it) }
            ?: Style.Builder().fromJson(SATELLITE_STYLE_JSON)
        val options = MapSnapshotter.Options(logicalWidth, logicalHeight)
            .withPixelRatio(pixelRatio)
            .withLogo(false)
            .withStyleBuilder(styleBuilder)
            .withCameraPosition(
                CameraPosition.Builder()
                    .target(LatLng(latitude, longitude))
                    .zoom(MINI_MAP_ZOOM)
                    .build(),
            )
        val snapshotter = MapSnapshotter(context, options)
        continuation.invokeOnCancellation {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                snapshotter.cancel()
            } else {
                mainHandler.post { snapshotter.cancel() }
            }
        }
        snapshotter.start(
            { snapshot ->
                if (continuation.isActive) {
                    continuation.resume(snapshot.bitmap)
                }
            },
            { _ ->
                if (continuation.isActive) {
                    continuation.resume(null)
                }
            },
        )
    }
}

private const val LOG_TAG = "MiniMapSnapshot"
private const val MINI_MAP_ZOOM = 11.5
private const val MAX_SNAPSHOT_PIXEL_RATIO = 1.5f
private const val MIN_SNAPSHOT_PX = 64
private const val SIZE_BUCKET_STEP_PX = 64
