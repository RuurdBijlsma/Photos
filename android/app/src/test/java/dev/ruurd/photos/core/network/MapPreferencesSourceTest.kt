package dev.ruurd.photos.core.network

import dev.ruurd.photos.domain.model.MapLayerMode
import dev.ruurd.photos.domain.model.MapStylePreset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapPreferencesSourceTest {

    @Test
    fun `defaults follow theme and use markers layer`() {
        val source = InMemoryMapPreferencesSource()
        assertNull(source.preferences.value.stylePreset)
        assertEquals(MapLayerMode.MARKERS, source.preferences.value.layerMode)
    }

    @Test
    fun `style and layer mode update independently`() = runTest {
        val source = InMemoryMapPreferencesSource()

        source.setStylePreset(MapStylePreset.SATELLITE)
        assertEquals(MapStylePreset.SATELLITE, source.preferences.value.stylePreset)
        assertEquals(MapLayerMode.MARKERS, source.preferences.value.layerMode)

        source.setLayerMode(MapLayerMode.HEATMAP)
        assertEquals(MapStylePreset.SATELLITE, source.preferences.value.stylePreset)
        assertEquals(MapLayerMode.HEATMAP, source.preferences.value.layerMode)
    }

    @Test
    fun `clearing explicit style returns to theme following and preserves layer mode`() = runTest {
        val source = InMemoryMapPreferencesSource()
        source.setStylePreset(MapStylePreset.SATELLITE)
        source.setLayerMode(MapLayerMode.HEATMAP)

        source.setStylePreset(null)
        assertNull(source.preferences.value.stylePreset)
        assertEquals(MapLayerMode.HEATMAP, source.preferences.value.layerMode)
    }

    @Test
    fun `clear all restores both defaults`() = runTest {
        val source = InMemoryMapPreferencesSource()
        source.setStylePreset(MapStylePreset.DARK_COLORFUL)
        source.setLayerMode(MapLayerMode.DOTS)

        source.clearAll()
        assertNull(source.preferences.value.stylePreset)
        assertEquals(MapLayerMode.MARKERS, source.preferences.value.layerMode)
    }

    @Test
    fun `storage key parsing handles valid and invalid values`() {
        assertEquals(MapLayerMode.MARKERS, MapLayerMode.fromStorageKey("markers"))
        assertEquals(MapLayerMode.DOTS, MapLayerMode.fromStorageKey("dots"))
        assertEquals(MapLayerMode.HEATMAP, MapLayerMode.fromStorageKey("heatmap"))
        assertEquals(MapLayerMode.MARKERS, MapLayerMode.fromStorageKey("unknown"))
        assertEquals(MapLayerMode.MARKERS, MapLayerMode.fromStorageKey(null))

        assertEquals(MapStylePreset.LIBERTY, MapStylePreset.fromStorageKey("liberty"))
        assertEquals(MapStylePreset.DARK_COLORFUL, MapStylePreset.fromStorageKey("dark_colorful"))
        assertEquals(MapStylePreset.SATELLITE, MapStylePreset.fromStorageKey("satellite"))
        assertNull(MapStylePreset.fromStorageKey("terrain"))
        assertNull(MapStylePreset.fromStorageKey(null))
    }
}
