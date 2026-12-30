package dev.ruurd.photos.core.network

import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.TimelineGridScale
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class GridScalePreferencesTest {

    @Test
    fun `viewers default to their starting scale`() {
        val prefs = GridScalePreferences()
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, prefs.gridScale(GridScaleViewer.ALBUM))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, prefs.gridScale(GridScaleViewer.TIMELINE))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, prefs.gridScale(GridScaleViewer.DEVICE_FOLDER))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, prefs.gridScale(GridScaleViewer.BIN))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, prefs.gridScale(GridScaleViewer.CAMERA))
        assertEquals(TimelineGridScale.JUSTIFIED_SMALL, prefs.gridScale(GridScaleViewer.PERSON))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, prefs.gridScale(GridScaleViewer.SEARCH))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, prefs.gridScale(GridScaleViewer.MAP))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, prefs.gridScale(GridScaleViewer.LOCATION))
    }

    @Test
    fun `preview and commit keep viewer scales independent`() = runTest {
        val source = InMemoryGridScalePreferencesSource()
        source.previewGridScale(GridScaleViewer.ALBUM, TimelineGridScale.JUSTIFIED_SMALL)
        assertEquals(TimelineGridScale.JUSTIFIED_SMALL, source.preferences.value.gridScale(GridScaleViewer.ALBUM))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.TIMELINE))

        source.commitGridScale(GridScaleViewer.TIMELINE, TimelineGridScale.SMALL_SQUARES)
        assertEquals(TimelineGridScale.SMALL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.TIMELINE))
        assertEquals(TimelineGridScale.JUSTIFIED_SMALL, source.preferences.value.gridScale(GridScaleViewer.ALBUM))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.DEVICE_FOLDER))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.BIN))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.CAMERA))
        assertEquals(TimelineGridScale.JUSTIFIED_SMALL, source.preferences.value.gridScale(GridScaleViewer.PERSON))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.SEARCH))

        source.previewGridScale(GridScaleViewer.SEARCH, TimelineGridScale.JUSTIFIED_BIG)
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, source.preferences.value.gridScale(GridScaleViewer.SEARCH))
        assertEquals(TimelineGridScale.SMALL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.TIMELINE))

        source.previewGridScale(GridScaleViewer.PERSON, TimelineGridScale.JUSTIFIED_BIG)
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, source.preferences.value.gridScale(GridScaleViewer.PERSON))
        assertEquals(TimelineGridScale.SMALL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.TIMELINE))
        assertEquals(TimelineGridScale.JUSTIFIED_SMALL, source.preferences.value.gridScale(GridScaleViewer.ALBUM))

        source.previewGridScale(GridScaleViewer.LOCATION, TimelineGridScale.JUSTIFIED_BIG)
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, source.preferences.value.gridScale(GridScaleViewer.LOCATION))
        assertEquals(TimelineGridScale.NORMAL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.MAP))
        source.commitGridScale(GridScaleViewer.LOCATION, TimelineGridScale.SMALL_SQUARES)
        assertEquals(TimelineGridScale.SMALL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.LOCATION))
        assertEquals(TimelineGridScale.SMALL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.TIMELINE))

        source.previewGridScale(GridScaleViewer.MAP, TimelineGridScale.JUSTIFIED_BIG)
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, source.preferences.value.gridScale(GridScaleViewer.MAP))
        assertEquals(TimelineGridScale.SMALL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.TIMELINE))
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, source.preferences.value.gridScale(GridScaleViewer.SEARCH))

        source.commitGridScale(GridScaleViewer.MAP, TimelineGridScale.SMALL_SQUARES)
        assertEquals(TimelineGridScale.SMALL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.MAP))
        assertEquals(TimelineGridScale.SMALL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.TIMELINE))
        assertEquals(TimelineGridScale.JUSTIFIED_BIG, source.preferences.value.gridScale(GridScaleViewer.SEARCH))
    }
}
