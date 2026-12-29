package dev.ruurd.photos.features.map.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.util.LruCache
import androidx.core.graphics.createBitmap
import org.maplibre.android.maps.Style
import java.util.Locale

enum class MapMarkerShape(val key: String) {
    CLUSTER_CIRCLE("c"),
    PHOTO_ROUNDED("p"),
    VIDEO_ROUNDED("v"),
}

fun resolveMarkerShape(
    isCluster: Boolean,
    isVideo: Boolean,
): MapMarkerShape = when {
    isCluster -> MapMarkerShape.CLUSTER_CIRCLE
    isVideo -> MapMarkerShape.VIDEO_ROUNDED
    else -> MapMarkerShape.PHOTO_ROUNDED
}

fun markerImageId(
    shape: MapMarkerShape,
    cloudId: String,
): String = "${shape.key}_$cloudId"

fun formatClusterCount(count: Int): String = when {
    count >= 10_000 -> String.format(Locale.US, "%dk", count / 1000)
    count >= 1_000 -> String.format(Locale.US, "%.1fk", count / 1000f)
    else -> count.toString()
}

/**
 * Bounded LRU cache of pre-masked `ARGB_8888` marker bitmaps, decoupled from MapLibre's [Style]
 * image registration so style switches re-upload cached textures without re-decoding AVIFs.
 *
 * Evicted entries call `style.removeImage(id)` immediately unless still referenced by the active
 * display GeoJSON source, in which case GPU removal is deferred until the next display sync.
 *
 * All public methods must be called on the main thread.
 */
class MapMarkerBitmapCache(
    maxMemoryBytes: Int = DEFAULT_MAX_MEMORY_BYTES,
) {
    private val registeredIds = HashSet<String>()
    private var activeDisplayIds: Set<String> = emptySet()
    private val pendingGpuEvictions = HashSet<String>()
    private var activeStyle: Style? = null

    private val lru = object : LruCache<String, Bitmap>(maxMemoryBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)

        override fun entryRemoved(
            evicted: Boolean,
            key: String,
            oldValue: Bitmap,
            newValue: Bitmap?,
        ) {
            if (!evicted || newValue != null) return
            if (key in registeredIds) {
                if (key in activeDisplayIds) {
                    pendingGpuEvictions.add(key)
                } else {
                    removeFromActiveStyle(key)
                }
            }
        }
    }

    fun get(id: String): Bitmap? = lru.get(id)

    fun put(id: String, bitmap: Bitmap) {
        lru.put(id, bitmap)
        pendingGpuEvictions.remove(id)
    }

    fun bindStyle(style: Style?) {
        if (activeStyle === style) return
        activeStyle = style
        registeredIds.clear()
        pendingGpuEvictions.clear()
    }

    fun ensureUploaded(style: Style, id: String, bitmap: Bitmap) {
        if (activeStyle !== style) return
        if (id in registeredIds && style.getImage(id) != null) return
        style.addImage(id, bitmap)
        registeredIds.add(id)
        pendingGpuEvictions.remove(id)
    }

    fun syncActiveDisplayIds(style: Style, displayIds: Set<String>) {
        activeDisplayIds = displayIds
        if (activeStyle !== style) return

        // Flush any previously evicted IDs that are no longer referenced on screen.
        if (pendingGpuEvictions.isNotEmpty()) {
            val iterator = pendingGpuEvictions.iterator()
            while (iterator.hasNext()) {
                val id = iterator.next()
                if (id !in activeDisplayIds) {
                    removeFromActiveStyle(id)
                    iterator.remove()
                }
            }
        }

        // Re-upload any visible bitmap that is already decoded in the LRU (e.g. after style switch).
        for (id in displayIds) {
            if (id in registeredIds && style.getImage(id) != null) continue
            val cached = lru.get(id) ?: continue
            style.addImage(id, cached)
            registeredIds.add(id)
        }
    }

    /**
     * Removes uploaded marker textures from [style] while preserving the decoded bitmap LRU so
     * switching back to `MARKERS` mode avoids re-decoding AVIFs.
     */
    fun clearRegisteredImages(style: Style) {
        if (activeStyle === style) {
            for (id in registeredIds) {
                runCatching { style.removeImage(id) }
            }
        }
        registeredIds.clear()
        pendingGpuEvictions.clear()
        activeDisplayIds = emptySet()
    }

    fun clear() {
        val style = activeStyle
        if (style != null) {
            for (id in registeredIds) {
                runCatching { style.removeImage(id) }
            }
        }
        registeredIds.clear()
        pendingGpuEvictions.clear()
        activeDisplayIds = emptySet()
        lru.evictAll()
    }

    private fun removeFromActiveStyle(id: String) {
        val style = activeStyle ?: return
        runCatching { style.removeImage(id) }
        registeredIds.remove(id)
    }

    companion object {
        // ~12 MB budget (~150–180 ARGB_8888 marker bitmaps at 112–128px).
        const val DEFAULT_MAX_MEMORY_BYTES = 12 * 1024 * 1024
    }
}

/**
 * Center-crops and masks [source] into a fresh `ARGB_8888` bitmap matching [shape], drawing the
 * white photo/cluster border or amber video border once at cache-insert time.
 */
fun createMaskedMarkerBitmap(
    source: Bitmap,
    shape: MapMarkerShape,
    targetSizePx: Int,
    borderWidthPx: Float,
    cornerRadiusPx: Float,
    videoBorderColor: Int = VIDEO_MARKER_BORDER_COLOR,
): Bitmap {
    val size = targetSizePx.coerceAtLeast(16)
    val output = createBitmap(size, size)
    val canvas = Canvas(output)
    val halfStroke = borderWidthPx / 2f
    val drawRect = RectF(halfStroke, halfStroke, size - halfStroke, size - halfStroke)

    val argbSource = if (source.config == Bitmap.Config.ARGB_8888) {
        source
    } else {
        source.copy(Bitmap.Config.ARGB_8888, false) ?: source
    }

    try {
        val srcWidth = argbSource.width
        val srcHeight = argbSource.height
        val cropSide = minOf(srcWidth, srcHeight).coerceAtLeast(1)
        val srcLeft = (srcWidth - cropSide) / 2
        val srcTop = (srcHeight - cropSide) / 2
        val srcRect = Rect(srcLeft, srcTop, srcLeft + cropSide, srcTop + cropSide)

        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }

        val saveCount = canvas.saveLayer(0f, 0f, size.toFloat(), size.toFloat(), null)
        when (shape) {
            MapMarkerShape.CLUSTER_CIRCLE -> {
                val radius = (size - borderWidthPx) / 2f
                canvas.drawCircle(size / 2f, size / 2f, radius, maskPaint)
            }

            MapMarkerShape.PHOTO_ROUNDED,
            MapMarkerShape.VIDEO_ROUNDED,
            -> {
                canvas.drawRoundRect(drawRect, cornerRadiusPx, cornerRadiusPx, maskPaint)
            }
        }
        canvas.drawBitmap(argbSource, srcRect, drawRect, imagePaint)
        canvas.restoreToCount(saveCount)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = borderWidthPx
            color = if (shape == MapMarkerShape.VIDEO_ROUNDED) videoBorderColor else Color.WHITE
        }
        when (shape) {
            MapMarkerShape.CLUSTER_CIRCLE -> {
                val radius = (size - borderWidthPx) / 2f
                canvas.drawCircle(size / 2f, size / 2f, radius, borderPaint)
            }

            MapMarkerShape.PHOTO_ROUNDED,
            MapMarkerShape.VIDEO_ROUNDED,
            -> {
                canvas.drawRoundRect(drawRect, cornerRadiusPx, cornerRadiusPx, borderPaint)
            }
        }
    } finally {
        if (argbSource !== source) {
            argbSource.recycle()
        }
    }

    return output
}

/**
 * Generates a small stretchable pill bitmap used as the background for native GL cluster count
 * badges so count changes (`12 -> 13`) never redraw thumbnail bitmaps.
 */
fun createClusterBadgePillBitmap(
    primaryColorArgb: Int,
    widthPx: Int,
    heightPx: Int,
    borderWidthPx: Float,
): Bitmap {
    val w = widthPx.coerceAtLeast(16)
    val h = heightPx.coerceAtLeast(16)
    val output = createBitmap(w, h)
    val canvas = Canvas(output)
    val halfStroke = borderWidthPx / 2f
    val rect = RectF(halfStroke, halfStroke, w - halfStroke, h - halfStroke)
    val radius = (h - borderWidthPx) / 2f

    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primaryColorArgb
        style = Paint.Style.FILL
    }
    canvas.drawRoundRect(rect, radius, radius, fillPaint)

    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = borderWidthPx
    }
    canvas.drawRoundRect(rect, radius, radius, strokePaint)

    return output
}

const val VIDEO_MARKER_BORDER_COLOR = 0xFFFF9800.toInt()
