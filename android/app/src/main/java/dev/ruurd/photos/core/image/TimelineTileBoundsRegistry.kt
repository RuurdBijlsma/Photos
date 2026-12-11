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
 * The same media id can be placed by two grids at once (predictive back composes the album or
 * folder grid and the timeline together), so every id keeps a stack of registrations. Unregistering
 * the top one falls back to the tile still composed underneath instead of dropping the id.
 */
class TimelineTileBoundsRegistry {
    private class Entry(val coords: LayoutCoordinates, val corners: TileCornerRadii)

    private val entries = HashMap<String, MutableList<Entry>>()

    fun register(
        id: String,
        layoutCoordinates: LayoutCoordinates,
        cornerRadii: TileCornerRadii = TileCornerRadii.Zero,
    ) {
        val stack = entries.getOrPut(id) { ArrayList(1) }
        val existing = stack.indexOfFirst { it.coords === layoutCoordinates }
        if (existing >= 0) {
            stack[existing] = Entry(layoutCoordinates, cornerRadii)
        } else {
            stack.add(Entry(layoutCoordinates, cornerRadii))
        }
    }

    fun unregister(id: String, layoutCoordinates: LayoutCoordinates? = null) {
        if (layoutCoordinates == null) {
            entries.remove(id)
            return
        }
        val stack = entries[id] ?: return
        stack.removeAll { it.coords === layoutCoordinates }
        if (stack.isEmpty()) entries.remove(id)
    }

    fun boundsInRoot(id: String): Rect? {
        val coords = entries[id]?.lastAttached()?.coords
        if (coords == null) {
            entries.remove(id)
            return null
        }
        if (!coords.isAttached) {
            entries.remove(id)
            return null
        }
        return coords.boundsInRoot()
    }

    fun cornerRadii(id: String): TileCornerRadii = entries[id]?.lastAttached()?.corners ?: TileCornerRadii.Zero

    /**
     * Id of the placed tile containing [pointInRoot], for drag-to-select hit-testing. Only composed
     * (visible + cached) tiles are registered, so this never walks the whole layout.
     */
    fun mediaIdAt(pointInRoot: Offset): String? {
        for ((id, stack) in entries) {
            val coords = stack.lastAttached()?.coords ?: continue
            if (coords.boundsInRoot().contains(pointInRoot)) return id
        }
        return null
    }

    private fun MutableList<Entry>.lastAttached(): Entry? {
        for (index in indices.reversed()) {
            if (this[index].coords.isAttached) return this[index]
        }
        return null
    }
}

/** Provided once by the app root; the viewer reads the tile bounds the timeline registered. */
val LocalTimelineTileBoundsRegistry = staticCompositionLocalOf<TimelineTileBoundsRegistry> {
    error("No TimelineTileBoundsRegistry provided")
}
