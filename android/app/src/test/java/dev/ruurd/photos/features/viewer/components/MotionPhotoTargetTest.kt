package dev.ruurd.photos.features.viewer.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionPhotoTargetTest {

    @Test
    fun `prefers explicit target`() {
        assertEquals(1_200L, MotionPhotoTarget.resolveTargetMs(1_200L, 5_000L))
    }

    @Test
    fun `falls back to half duration for null target`() {
        assertEquals(2_500L, MotionPhotoTarget.resolveTargetMs(null, 5_000L))
    }

    @Test
    fun `falls back to half duration for non-positive target`() {
        assertEquals(2_500L, MotionPhotoTarget.resolveTargetMs(0L, 5_000L))
        assertEquals(2_500L, MotionPhotoTarget.resolveTargetMs(-5L, 5_000L))
    }

    @Test
    fun `clamps target beyond duration`() {
        assertEquals(5_000L, MotionPhotoTarget.resolveTargetMs(9_000L, 5_000L))
    }

    @Test
    fun `returns null when no target and no duration`() {
        assertNull(MotionPhotoTarget.resolveTargetMs(null, 0L))
        assertNull(MotionPhotoTarget.resolveTargetMs(null, -1L))
    }
}
