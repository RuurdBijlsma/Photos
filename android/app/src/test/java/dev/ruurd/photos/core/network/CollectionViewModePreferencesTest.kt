package dev.ruurd.photos.core.network

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionViewModePreferencesTest {

    @Test
    fun `screens default to grid view`() {
        val prefs = CollectionViewModePreferences()
        assertFalse(prefs.isListView(CollectionViewScreen.ALBUMS))
        assertFalse(prefs.isListView(CollectionViewScreen.DEVICE_FOLDERS))
        assertFalse(prefs.isListView(CollectionViewScreen.CAMERAS))
    }

    @Test
    fun `setting one screen's view mode keeps the others independent`() = runTest {
        val source = InMemoryCollectionViewModePreferencesSource()
        source.setListView(CollectionViewScreen.ALBUMS, true)
        assertTrue(source.preferences.value.isListView(CollectionViewScreen.ALBUMS))
        assertFalse(source.preferences.value.isListView(CollectionViewScreen.DEVICE_FOLDERS))
        assertFalse(source.preferences.value.isListView(CollectionViewScreen.CAMERAS))

        source.setListView(CollectionViewScreen.CAMERAS, true)
        assertTrue(source.preferences.value.isListView(CollectionViewScreen.CAMERAS))
        assertTrue(source.preferences.value.isListView(CollectionViewScreen.ALBUMS))
    }
}
