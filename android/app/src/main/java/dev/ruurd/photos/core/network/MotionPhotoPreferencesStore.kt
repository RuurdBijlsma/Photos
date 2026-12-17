package dev.ruurd.photos.core.network

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

private val Context.motionPhotoDataStore: DataStore<Preferences> by preferencesDataStore(name = "motion_photo_prefs")

@Immutable
data class MotionPhotoPreferences(
    val autoplayEnabled: Boolean = true,
)

interface MotionPhotoPreferencesSource {
    val preferences: StateFlow<MotionPhotoPreferences>

    suspend fun setAutoplayEnabled(enabled: Boolean)
}

class MotionPhotoPreferencesStore(
    private val context: Context,
    scope: CoroutineScope,
) : MotionPhotoPreferencesSource {

    private val _preferences = MutableStateFlow(MotionPhotoPreferences())
    override val preferences: StateFlow<MotionPhotoPreferences> = _preferences.asStateFlow()

    init {
        context.motionPhotoDataStore.data
            .catch { /* keep defaults on read failure */ }
            .onEach { prefs ->
                _preferences.value = MotionPhotoPreferences(
                    autoplayEnabled = prefs[KEY_AUTOPLAY] ?: true,
                )
            }
            .launchIn(scope)
    }

    override suspend fun setAutoplayEnabled(enabled: Boolean) {
        _preferences.update { it.copy(autoplayEnabled = enabled) }
        withContext(NonCancellable) {
            context.motionPhotoDataStore.edit { it[KEY_AUTOPLAY] = enabled }
        }
    }

    private companion object {
        val KEY_AUTOPLAY = booleanPreferencesKey("motion_photo_autoplay")
    }
}
