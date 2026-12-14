package dev.ruurd.photos.core.image

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot

@Immutable
data class TileCornerRadii(
    val topStartDp: Float = 0f,
    val topEndDp: Float = 0f,
    val bottomEndDp: Float = 0f,
    val bottomStartDp: Float = 0f,
) {
    val isZero: Boolean
        get() = topStartDp <= 0f && topEndDp <= 0f && bottomEndDp <= 0f && bottomStartDp <= 0f

    companion object {
        val Zero = TileCornerRadii()
    }
}

fun lerp(
    start: TileCornerRadii,
    stop: TileCornerRadii,
    fraction: Float,
): TileCornerRadii = TileCornerRadii(
    topStartDp = (start.topStartDp + (stop.topStartDp - start.topStartDp) * fraction).coerceAtLeast(0f),
    topEndDp = (start.topEndDp + (stop.topEndDp - start.topEndDp) * fraction).coerceAtLeast(0f),
    bottomEndDp = (start.bottomEndDp + (stop.bottomEndDp - start.bottomEndDp) * fraction).coerceAtLeast(0f),
    bottomStartDp = (start.bottomStartDp + (stop.bottomStartDp - start.bottomStartDp) * fraction).coerceAtLeast(0f),
)

/**
 * Lightweight non-observable registry of currently placed timeline tile [LayoutCoordinates] and
 * their outer month-block corner radii. Stores only coordinate references during scroll (zero
 * Rect/matrix allocations) and resolves [boundsInRoot] on demand when opening or dismissing the
 * media viewer.
 *
 * Each viewer-capable `NavBackStackEntry` owns its own registry instance, so each tile id maps
 * directly to a single [Entry] without per-tile list allocations.
 */
class TimelineTileBoundsRegistry {
    private class Entry(val coords: LayoutCoordinates, val corners: TileCornerRadii)

    private val entries = HashMap<String, Entry>()

    fun register(
        id: String,
        layoutCoordinates: LayoutCoordinates,
        cornerRadii: TileCornerRadii = TileCornerRadii.Zero,
    ) {
        val existing = entries[id]
        if (existing != null && existing.coords === layoutCoordinates && existing.corners == cornerRadii) {
            return
        }
        entries[id] = Entry(layoutCoordinates, cornerRadii)
    }

    fun unregister(id: String, layoutCoordinates: LayoutCoordinates? = null) {
        if (layoutCoordinates == null || entries[id]?.coords === layoutCoordinates) {
            entries.remove(id)
        }
    }

    fun boundsInRoot(id: String): Rect? {
        val coords = entries[id]?.coords ?: return null
        if (!coords.isAttached) {
            entries.remove(id)
            return null
        }
        return coords.boundsInRoot()
    }

    fun cornerRadii(id: String): TileCornerRadii {
        val entry = entries[id] ?: return TileCornerRadii.Zero
        if (!entry.coords.isAttached) {
            entries.remove(id)
            return TileCornerRadii.Zero
        }
        return entry.corners
    }

    /**
     * Id of the placed tile containing [pointInRoot], for drag-to-select hit-testing. Only composed
     * (visible + cached) tiles are registered, so this never walks the whole layout.
     */
    fun mediaIdAt(pointInRoot: Offset): String? {
        for ((id, entry) in entries) {
            val coords = entry.coords
            if (coords.isAttached && coords.boundsInRoot().contains(pointInRoot)) return id
        }
        return null
    }
}

/** Provided once by the app root; the viewer reads the tile bounds the timeline registered. */
val LocalTimelineTileBoundsRegistry = staticCompositionLocalOf<TimelineTileBoundsRegistry> {
    error("No TimelineTileBoundsRegistry provided")
}
