package dev.ruurd.photos.core.network

import dev.ruurd.photos.features.viewer.InMemoryMotionPhotoPreferencesSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPhotoPreferencesStoreTest {

    @Test
    fun `autoplay defaults to enabled`() = runTest {
        val source = InMemoryMotionPhotoPreferencesSource()
        assertTrue(source.preferences.value.autoplayEnabled)
    }

    @Test
    fun `setAutoplayEnabled updates the preferences flow`() = runTest {
        val source = InMemoryMotionPhotoPreferencesSource(MotionPhotoPreferences(autoplayEnabled = false))
        source.setAutoplayEnabled(false)
        assertFalse(source.preferences.value.autoplayEnabled)
        source.setAutoplayEnabled(true)
        assertTrue(source.preferences.value.autoplayEnabled)
    }
}
