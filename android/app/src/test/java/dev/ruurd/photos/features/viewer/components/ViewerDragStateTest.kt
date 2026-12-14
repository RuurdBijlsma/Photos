package dev.ruurd.photos.features.viewer.components

import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerDragStateTest {

    private fun dragState() = ViewerDragState(CoroutineScope(Dispatchers.Unconfined))

    @Test
    fun `predictive back progress drives scale backdrop and chrome from rest`() {
        val drag = dragState()
        assertFalse(drag.isPredictiveBacking)
        assertEquals(1f, drag.scale, 0f)

        drag.beginPredictiveBack(shiftSign = 1f)
        assertTrue(drag.isPredictiveBacking)
        assertEquals(1f, drag.scale, 0f)
        assertEquals(1f, drag.backdropAlpha, 0f)
        assertEquals(1f, drag.chromeAlpha, 0f)

        drag.updatePredictiveBack(1f)
        assertEquals(0.55f, drag.predictiveScale, 0f)
        assertEquals(0.55f, drag.scale, 0f)
        assertEquals(0f, drag.predictiveBackdropAlpha, 0f)
        assertEquals(0f, drag.backdropAlpha, 0f)
        assertEquals(0f, drag.chromeAlpha, 0f)
        // The horizontal shift itself lives in the transition state, which knows the viewer size.
        assertEquals(Offset.Zero, drag.offset)
    }

    @Test
    fun `ending predictive back returns everything to rest`() {
        val drag = dragState()
        drag.beginPredictiveBack(shiftSign = -1f)
        drag.updatePredictiveBack(0.4f)
        drag.endPredictiveBack()

        assertFalse(drag.isPredictiveBacking)
        assertEquals(1f, drag.scale, 0f)
        assertEquals(1f, drag.backdropAlpha, 0f)
        assertEquals(1f, drag.chromeAlpha, 0f)
    }

    @Test
    fun `progress is clamped to 0 out of 1`() {
        val drag = dragState()
        drag.beginPredictiveBack(shiftSign = 1f)
        drag.updatePredictiveBack(1.4f)
        assertEquals(1f, drag.predictiveProgress, 0f)
        drag.updatePredictiveBack(-0.2f)
        assertEquals(0f, drag.predictiveProgress, 0f)
    }
}
