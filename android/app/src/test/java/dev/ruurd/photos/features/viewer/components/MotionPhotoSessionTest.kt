package dev.ruurd.photos.features.viewer.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPhotoSessionTest {

    @Test
    fun `markFailed makes the item failed`() {
        val session = MotionPhotoSession()
        assertFalse(session.isFailed("m1"))
        session.markFailed("m1")
        assertTrue(session.isFailed("m1"))
    }

    @Test
    fun `markFailed is idempotent and keeps other ids`() {
        val session = MotionPhotoSession()
        session.markFailed("m1")
        session.markFailed("m1")
        session.markFailed("m2")
        assertEquals(setOf("m1", "m2"), session.failedIds)
    }

    @Test
    fun `autoplayed ids are marked once and never removed`() {
        val session = MotionPhotoSession()
        assertFalse(session.hasAutoplayed("m1"))
        session.markAutoplayed("m1")
        session.markAutoplayed("m1")
        assertTrue(session.hasAutoplayed("m1"))
        assertFalse(session.hasAutoplayed("m2"))
    }

    @Test
    fun `local motion info caches null results to prevent re-probing`() {
        val session = MotionPhotoSession()
        assertNull(session.localMotionInfoFor("uri1"))
        session.setLocalMotionInfo("uri1", null)
        assertNull(session.localMotionInfoFor("uri1"))
        val info = LocalMotionInfo(xmp = "<x/>", fileSize = 10)
        session.setLocalMotionInfo("uri2", info)
        assertEquals(info, session.localMotionInfoFor("uri2"))
    }

    @Test
    fun `hasProbed is false before and true after setLocalMotionInfo even with null info`() {
        val session = MotionPhotoSession()
        assertFalse(session.hasProbed("uri1"))
        session.setLocalMotionInfo("uri1", null)
        assertTrue(session.hasProbed("uri1"))
        assertFalse(session.hasProbed("uri2"))
    }
}
