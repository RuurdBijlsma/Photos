package dev.ruurd.photos.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineGridScaleTest {

    @Test
    fun `stepping walks the four scales and clamps at both ends`() {
        assertEquals(TimelineGridScale.NORMAL_SQUARES, TimelineGridScale.SMALL_SQUARES.stepped(zoomIn = true))
        assertEquals(TimelineGridScale.JUSTIFIED_SMALL, TimelineGridScale.NORMAL_SQUARES.stepped(zoomIn = true))
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, TimelineGridScale.JUSTIFIED_SMALL.stepped(zoomIn = true))
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, TimelineGridScale.JUSTIFIED_BIG.stepped(zoomIn = true))

        assertEquals(TimelineGridScale.JUSTIFIED_SMALL, TimelineGridScale.JUSTIFIED_BIG.stepped(zoomIn = false))
        assertEquals(TimelineGridScale.SMALL_SQUARES, TimelineGridScale.NORMAL_SQUARES.stepped(zoomIn = false))
        assertEquals(TimelineGridScale.SMALL_SQUARES, TimelineGridScale.SMALL_SQUARES.stepped(zoomIn = false))
    }

    @Test
    fun `storage key round-trips and unknown keys fall back to the default`() {
        TimelineGridScale.entries.forEach { scale ->
            assertEquals(scale, TimelineGridScale.fromStorageKey(scale.storageKey))
        }
        assertEquals(TimelineGridScale.Default, TimelineGridScale.fromStorageKey(null))
        assertEquals(TimelineGridScale.Default, TimelineGridScale.fromStorageKey("nope"))
        assertEquals(TimelineGridScale.JUSTIFIED_SMALL, TimelineGridScale.Default)
    }

    @Test
    fun `only the two square scales use the 1-1 grid`() {
        assertTrue(TimelineGridScale.SMALL_SQUARES.isSquares)
        assertTrue(TimelineGridScale.NORMAL_SQUARES.isSquares)
        assertFalse(TimelineGridScale.JUSTIFIED_SMALL.isSquares)
        assertFalse(TimelineGridScale.JUSTIFIED_BIG.isSquares)
    }
}
