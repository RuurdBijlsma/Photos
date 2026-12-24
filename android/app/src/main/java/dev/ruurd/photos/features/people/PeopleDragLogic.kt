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
    if (!viewport.contains(pointerInRoot) || boundsById.isEmpty()) return null

    val nearestCenterSq = nearestCenterPx * nearestCenterPx
    val hysteresisExpand = hitExpandPx + hysteresisPx
    val hysteresisCenterSq = (nearestCenterPx + hysteresisPx) * (nearestCenterPx + hysteresisPx)

    if (previousTargetId != null && previousTargetId != draggedId) {
        val previousBounds = boundsById[previousTargetId]
        if (previousBounds != null && previousBounds.overlaps(viewport)) {
            val inside = containsExpanded(previousBounds, pointerInRoot, hysteresisExpand)
            val nearCenter = distanceSquaredToCenter(previousBounds, pointerInRoot) <= hysteresisCenterSq
            if (inside || nearCenter) return previousTargetId
        }
    }

    var bestHitId: String? = null
    var bestHitDistSq = Float.POSITIVE_INFINITY
    var bestNearId: String? = null
    var bestNearDistSq = Float.POSITIVE_INFINITY

    for ((id, bounds) in boundsById) {
        if (id == draggedId || !bounds.overlaps(viewport)) continue
        val distSq = distanceSquaredToCenter(bounds, pointerInRoot)
        if (containsExpanded(bounds, pointerInRoot, hitExpandPx)) {
            if (distSq < bestHitDistSq || (distSq == bestHitDistSq && (bestHitId == null || id < bestHitId))) {
                bestHitId = id
                bestHitDistSq = distSq
            }
        } else if (bestHitId == null && distSq <= nearestCenterSq) {
            if (distSq < bestNearDistSq || (distSq == bestNearDistSq && (bestNearId == null || id < bestNearId))) {
                bestNearId = id
                bestNearDistSq = distSq
            }
        }
    }

    return bestHitId ?: bestNearId
}

private fun containsExpanded(bounds: Rect, point: Offset, expand: Float): Boolean = point.x >= bounds.left - expand &&
    point.x < bounds.right + expand &&
    point.y >= bounds.top - expand &&
    point.y < bounds.bottom + expand

private fun distanceSquaredToCenter(bounds: Rect, point: Offset): Float {
    val dx = point.x - (bounds.left + bounds.right) * 0.5f
    val dy = point.y - (bounds.top + bounds.bottom) * 0.5f
    return dx * dx + dy * dy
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
