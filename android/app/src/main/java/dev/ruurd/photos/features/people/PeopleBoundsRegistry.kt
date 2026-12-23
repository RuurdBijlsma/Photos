package dev.ruurd.photos.features.people

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot

/**
 * Non-observable registry mapping currently composed person card ids to their [LayoutCoordinates]
 * for long-press drag-to-merge hit-testing without triggering recompositions on scroll or move.
 */
class PeopleBoundsRegistry {
    private val coordinatesById = HashMap<String, LayoutCoordinates>()

    fun register(personId: String, coordinates: LayoutCoordinates) {
        coordinatesById[personId] = coordinates
    }

    fun unregister(personId: String, coordinates: LayoutCoordinates? = null) {
        if (coordinates == null || coordinatesById[personId] === coordinates) {
            coordinatesById.remove(personId)
        }
    }

    fun boundsInRoot(personId: String): Rect? {
        val coordinates = coordinatesById[personId] ?: return null
        if (!coordinates.isAttached) {
            coordinatesById.remove(personId)
            return null
        }
        return coordinates.boundsInRoot()
    }

    fun fillBoundsInRoot(target: MutableMap<String, Rect>) {
        target.clear()
        val iterator = coordinatesById.entries.iterator()
        while (iterator.hasNext()) {
            val (id, coordinates) = iterator.next()
            if (coordinates.isAttached) {
                target[id] = coordinates.boundsInRoot()
            } else {
                iterator.remove()
            }
        }
    }

    fun snapshotBoundsInRoot(): Map<String, Rect> {
        val snapshot = HashMap<String, Rect>(coordinatesById.size)
        fillBoundsInRoot(snapshot)
        return snapshot
    }
}
