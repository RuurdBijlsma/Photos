package dev.ruurd.photos.features.people

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.ruurd.photos.domain.model.Person

const val PEOPLE_DRAG_HIT_EXPAND_PX = 8f
const val PEOPLE_DRAG_HYSTERESIS_PX = 6f
const val PEOPLE_DRAG_NEAREST_CENTER_PX = 24f
const val PEOPLE_DRAG_EDGE_SCROLL_PX = 72f
const val PEOPLE_DRAG_MAX_SCROLL_STEP_PX = 16f

data class MergeDrop(
    val sourceId: String,
    val targetId: String,
)

fun resolveHoveredTarget(
    pointerInRoot: Offset,
    boundsById: Map<String, Rect>,
    draggedId: String,
    previousTargetId: String?,
    viewport: Rect,
    hitExpandPx: Float = PEOPLE_DRAG_HIT_EXPAND_PX,
    hysteresisPx: Float = PEOPLE_DRAG_HYSTERESIS_PX,
    nearestCenterPx: Float = PEOPLE_DRAG_NEAREST_CENTER_PX,
): String? {
    if (!viewport.contains(pointerInRoot)) return null

    val visible = boundsById.filter { (id, bounds) ->
        id != draggedId && bounds.overlaps(viewport)
    }
    if (visible.isEmpty()) return null

    val nearestCenterSq = nearestCenterPx * nearestCenterPx
    val hysteresisCenterSq = (nearestCenterPx + hysteresisPx) * (nearestCenterPx + hysteresisPx)

    previousTargetId?.let { previousId ->
        val bounds = visible[previousId] ?: return@let
        val inside = bounds.inflate(hitExpandPx + hysteresisPx).contains(pointerInRoot)
        val nearCenter = (pointerInRoot - bounds.center).getDistanceSquared() <= hysteresisCenterSq
        if (inside || nearCenter) return previousId
    }

    val hits = visible.filterValues { bounds ->
        bounds.inflate(hitExpandPx).contains(pointerInRoot)
    }
    val candidates = if (hits.isNotEmpty()) {
        hits
    } else {
        visible.filterValues { bounds ->
            (pointerInRoot - bounds.center).getDistanceSquared() <= nearestCenterSq
        }
    }
    return candidates.minWithOrNull(
        compareBy<Map.Entry<String, Rect>> {
            (pointerInRoot - it.value.center).getDistanceSquared()
        }.thenBy { it.key },
    )?.key
}

fun edgeAutoScrollDelta(
    pointerY: Float,
    viewportTop: Float,
    viewportBottom: Float,
    edgePx: Float = PEOPLE_DRAG_EDGE_SCROLL_PX,
    maxStepPx: Float = PEOPLE_DRAG_MAX_SCROLL_STEP_PX,
): Float {
    if (edgePx <= 0f) return 0f
    val topEdgeEnd = viewportTop + edgePx
    if (pointerY <= topEdgeEnd) {
        val proximity = ((topEdgeEnd - pointerY) / edgePx).coerceIn(0f, 1f)
        return -maxStepPx * proximity
    }
    val bottomEdgeStart = viewportBottom - edgePx
    if (pointerY >= bottomEdgeStart) {
        val proximity = ((pointerY - bottomEdgeStart) / edgePx).coerceIn(0f, 1f)
        return maxStepPx * proximity
    }
    return 0f
}

fun mergeDropDirection(dragged: Person, droppedOn: Person): MergeDrop = MergeDrop(
    sourceId = droppedOn.id,
    targetId = dragged.id,
)
