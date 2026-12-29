package dev.ruurd.photos.features.map.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapMarkerSyncGateTest {

    private val base = MarkerSyncKey(
        styleToken = "style-a",
        generation = 1L,
        latitude = 37.98,
        longitude = 23.72,
        zoom = 10.0,
        bearing = 0.0,
        tilt = 0.0,
    )

    @Test
    fun `repeated idle sync with identical style generation and camera is skipped`() {
        val gate = MarkerSyncGate()

        assertTrue(gate.allow(base))
        assertFalse(gate.allow(base.copy()))
    }

    @Test
    fun `sync is allowed when camera or generation or style changes`() {
        val gate = MarkerSyncGate()
        assertTrue(gate.allow(base))

        assertTrue(gate.allow(base.copy(zoom = 11.0)))
        assertTrue(gate.allow(base.copy(zoom = 11.0, generation = 2L)))
        assertTrue(gate.allow(base.copy(zoom = 11.0, generation = 2L, styleToken = "style-b")))
        assertTrue(gate.allow(base.copy(zoom = 11.0, generation = 2L, styleToken = "style-b", bearing = 10.0)))
        assertTrue(gate.allow(base.copy(zoom = 11.0, generation = 2L, styleToken = "style-b", bearing = 10.0, tilt = 10.0)))
    }

    @Test
    fun `reset clears the remembered key`() {
        val gate = MarkerSyncGate()
        assertTrue(gate.allow(base))

        gate.reset()

        assertTrue(gate.allow(base))
    }
}
