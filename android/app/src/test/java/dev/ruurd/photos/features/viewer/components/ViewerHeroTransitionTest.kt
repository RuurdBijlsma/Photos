package dev.ruurd.photos.features.viewer.components

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerHeroTransitionTest {

    @Test
    fun `animateOnAppear false initializes finished state and keeps playOpening a no-op`() = runTest {
        val withoutSource = ViewerHeroTransition(
            initiallyHasOpenSource = false,
            animateOnAppear = false,
        )
        assertTrue(withoutSource.hasFinishedOpening)
        assertEquals(1f, withoutSource.openFraction, 0f)
        assertEquals(1f, withoutSource.fallbackFadeInFraction, 0f)

        var opened = false
        withoutSource.playOpening(
            hasValidOpenSource = false,
            isClosing = { false },
            onOpened = { opened = true },
        )
        assertTrue(withoutSource.hasFinishedOpening)
        assertEquals(1f, withoutSource.openFraction, 0f)
        assertEquals(1f, withoutSource.fallbackFadeInFraction, 0f)
        assertFalse(opened)

        val withSource = ViewerHeroTransition(
            initiallyHasOpenSource = true,
            animateOnAppear = false,
        )
        assertTrue(withSource.hasFinishedOpening)
        assertEquals(1f, withSource.openFraction, 0f)
        assertEquals(1f, withSource.fallbackFadeInFraction, 0f)

        withSource.playOpening(
            hasValidOpenSource = true,
            isClosing = { false },
            onOpened = { opened = true },
        )
        assertTrue(withSource.hasFinishedOpening)
        assertEquals(1f, withSource.openFraction, 0f)
        assertEquals(1f, withSource.fallbackFadeInFraction, 0f)
        assertFalse(opened)
    }

    @Test
    fun `animateOnAppear true starts hero at 0 when source exists and fallback at 0 otherwise`() {
        val withSource = ViewerHeroTransition(
            initiallyHasOpenSource = true,
            animateOnAppear = true,
        )
        assertFalse(withSource.hasFinishedOpening)
        assertEquals(0f, withSource.openFraction, 0f)
        assertEquals(1f, withSource.fallbackFadeInFraction, 0f)

        val withoutSource = ViewerHeroTransition(
            initiallyHasOpenSource = false,
            animateOnAppear = true,
        )
        assertTrue(withoutSource.hasFinishedOpening)
        assertEquals(1f, withoutSource.openFraction, 0f)
        assertEquals(0f, withoutSource.fallbackFadeInFraction, 0f)
    }
}
