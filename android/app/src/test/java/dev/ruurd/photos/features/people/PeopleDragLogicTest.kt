package dev.ruurd.photos.features.people

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.ruurd.photos.domain.model.Person
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PeopleDragLogicTest {

    private val viewport = Rect(0f, 0f, 1000f, 1000f)

    @Test
    fun `resolveHoveredTarget accepts a pointer in bounds expanded by 8px`() {
        val bounds = mapOf("a" to Rect(100f, 100f, 200f, 200f))

        assertEquals(
            "a",
            resolveHoveredTarget(
                pointerInRoot = Offset(94f, 150f),
                boundsById = bounds,
                draggedId = "dragged",
                previousTargetId = null,
                viewport = viewport,
            ),
        )
        assertNull(
            resolveHoveredTarget(
                pointerInRoot = Offset(91f, 150f),
                boundsById = bounds,
                draggedId = "dragged",
                previousTargetId = null,
                viewport = viewport,
            ),
        )
    }

    @Test
    fun `resolveHoveredTarget falls back to a card center within 24px`() {
        val bounds = mapOf("a" to Rect(0f, 0f, 20f, 20f))

        assertEquals(
            "a",
            resolveHoveredTarget(
                pointerInRoot = Offset(33f, 10f),
                boundsById = bounds,
                draggedId = "dragged",
                previousTargetId = null,
                viewport = viewport,
            ),
        )
        assertNull(
            resolveHoveredTarget(
                pointerInRoot = Offset(35f, 10f),
                boundsById = bounds,
                draggedId = "dragged",
                previousTargetId = null,
                viewport = viewport,
            ),
        )
    }

    @Test
    fun `resolveHoveredTarget keeps the previous target inside its hysteresis margin`() {
        val bounds = mapOf(
            "previous" to Rect(0f, 0f, 100f, 100f),
            "next" to Rect(120f, 0f, 220f, 100f),
        )

        assertEquals(
            "previous",
            resolveHoveredTarget(
                pointerInRoot = Offset(112f, 50f),
                boundsById = bounds,
                draggedId = "dragged",
                previousTargetId = "previous",
                viewport = viewport,
            ),
        )
        assertEquals(
            "next",
            resolveHoveredTarget(
                pointerInRoot = Offset(112f, 50f),
                boundsById = bounds,
                draggedId = "dragged",
                previousTargetId = null,
                viewport = viewport,
            ),
        )
    }

    @Test
    fun `resolveHoveredTarget ignores the dragged card, offscreen cards, and pointers outside the viewport`() {
        val bounds = mapOf(
            "dragged" to Rect(100f, 100f, 200f, 200f),
            "offscreen" to Rect(1200f, 100f, 1300f, 200f),
        )

        assertNull(
            resolveHoveredTarget(
                pointerInRoot = Offset(150f, 150f),
                boundsById = bounds,
                draggedId = "dragged",
                previousTargetId = null,
                viewport = viewport,
            ),
        )
        assertNull(
            resolveHoveredTarget(
                pointerInRoot = Offset(1250f, 150f),
                boundsById = bounds,
                draggedId = "dragged",
                previousTargetId = null,
                viewport = viewport,
            ),
        )
        assertNull(
            resolveHoveredTarget(
                pointerInRoot = Offset(100f, -10f),
                boundsById = mapOf("edge" to Rect(0f, 0f, 200f, 200f)),
                draggedId = "dragged",
                previousTargetId = "edge",
                viewport = viewport,
            ),
        )
    }

    @Test
    fun `edgeAutoScrollDelta is proportional and clamped near the edges`() {
        assertEquals(0f, edgeAutoScrollDelta(500f, 0f, 1000f), 0.001f)
        assertEquals(-16f, edgeAutoScrollDelta(-20f, 0f, 1000f), 0.001f)
        assertEquals(-8f, edgeAutoScrollDelta(36f, 0f, 1000f), 0.001f)
        assertEquals(8f, edgeAutoScrollDelta(964f, 0f, 1000f), 0.001f)
        assertEquals(16f, edgeAutoScrollDelta(1200f, 0f, 1000f), 0.001f)
    }

    @Test
    fun `mergeDropDirection keeps the dropped-on person and deletes the dragged one`() {
        val dragged = person("dragged")
        val droppedOn = person("dropped-on")

        val direction = mergeDropDirection(dragged, droppedOn)

        assertEquals("dropped-on", direction.sourceId)
        assertEquals("dragged", direction.targetId)
    }

    private fun person(id: String): Person = Person(
        id = id,
        name = null,
        photoCount = 1,
        faceThumbId = null,
        faceClusterIds = persistentListOf(),
    )
}
