package dev.ruurd.photos.core.network

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.ruurd.photos.domain.model.MapLayerMode
import dev.ruurd.photos.domain.model.MapStylePreset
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

private val Context.mapDataStore: DataStore<Preferences> by preferencesDataStore(name = "map_prefs")

@Immutable
data class MapPreferences(
    val stylePreset: MapStylePreset? = null,
    val layerMode: MapLayerMode = MapLayerMode.MARKERS,
)

interface MapPreferencesSource {
    val preferences: StateFlow<MapPreferences>

    suspend fun setStylePreset(stylePreset: MapStylePreset?)
    suspend fun setLayerMode(layerMode: MapLayerMode)
    suspend fun clearAll()
}

class MapPreferencesStore(
    private val context: Context,
    scope: CoroutineScope,
) : MapPreferencesSource {

    private val _preferences = MutableStateFlow(MapPreferences())
    override val preferences: StateFlow<MapPreferences> = _preferences.asStateFlow()

    init {
        context.mapDataStore.data
            .catch { /* keep defaults on read failure */ }
            .onEach { prefs ->
                _preferences.value = MapPreferences(
                    stylePreset = MapStylePreset.fromStorageKey(prefs[KEY_STYLE_PRESET]),
                    layerMode = MapLayerMode.fromStorageKey(prefs[KEY_LAYER_MODE]),
                )
            }
            .launchIn(scope)
    }

    override suspend fun setStylePreset(stylePreset: MapStylePreset?) {
        _preferences.update { it.copy(stylePreset = stylePreset) }
        withContext(NonCancellable) {
            context.mapDataStore.edit { prefs ->
                if (stylePreset == null) {
                    prefs.remove(KEY_STYLE_PRESET)
                } else {
                    prefs[KEY_STYLE_PRESET] = stylePreset.storageKey
                }
            }
        }
    }

    override suspend fun setLayerMode(layerMode: MapLayerMode) {
        _preferences.update { it.copy(layerMode = layerMode) }
        withContext(NonCancellable) {
            context.mapDataStore.edit { prefs ->
                prefs[KEY_LAYER_MODE] = layerMode.storageKey
            }
        }
    }

    override suspend fun clearAll() {
        _preferences.value = MapPreferences()
        withContext(NonCancellable) {
            context.mapDataStore.edit { prefs ->
                prefs.remove(KEY_STYLE_PRESET)
                prefs.remove(KEY_LAYER_MODE)
            }
        }
    }

    private companion object {
        val KEY_STYLE_PRESET = stringPreferencesKey("map_style_preset")
        val KEY_LAYER_MODE = stringPreferencesKey("map_layer_mode")
    }
}

/** JVM-testable stand-in for [MapPreferencesStore]. */
class InMemoryMapPreferencesSource(
    initial: MapPreferences = MapPreferences(),
) : MapPreferencesSource {

    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<MapPreferences> = _preferences.asStateFlow()

    override suspend fun setStylePreset(stylePreset: MapStylePreset?) {
        _preferences.update { it.copy(stylePreset = stylePreset) }
    }

    override suspend fun setLayerMode(layerMode: MapLayerMode) {
        _preferences.update { it.copy(layerMode = layerMode) }
    }

    override suspend fun clearAll() {
        _preferences.value = MapPreferences()
    }
}
