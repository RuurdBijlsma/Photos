package dev.ruurd.photos.core.network

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.TimelineGridScale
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

private val Context.gridScaleDataStore: DataStore<Preferences> by preferencesDataStore(name = "timeline_prefs")

@Immutable
data class GridScalePreferences(
    private val scales: Map<GridScaleViewer, TimelineGridScale> = emptyMap(),
) {
    fun gridScale(viewer: GridScaleViewer): TimelineGridScale = scales[viewer] ?: viewer.defaultScale

    internal fun withGridScale(viewer: GridScaleViewer, gridScale: TimelineGridScale): GridScalePreferences = GridScalePreferences(scales + (viewer to gridScale))
}

interface GridScalePreferencesSource {
    val preferences: StateFlow<GridScalePreferences>

    /** Applies [gridScale] in memory only, so a pinch can step freely without touching disk. */
    fun previewGridScale(viewer: GridScaleViewer, gridScale: TimelineGridScale)

    /** Stores the settled [gridScale] and clears any [previewGridScale] override. */
    suspend fun commitGridScale(viewer: GridScaleViewer, gridScale: TimelineGridScale)
}

class GridScalePreferencesStore(
    private val context: Context,
    scope: CoroutineScope,
) : GridScalePreferencesSource {

    private val _preferences = MutableStateFlow(GridScalePreferences())
    override val preferences: StateFlow<GridScalePreferences> = _preferences.asStateFlow()

    /** Set between a pinch step and its commit; a slow first read or older commit must not clobber it. */
    private val previewLock = Any()
    private val previewed = mutableMapOf<GridScaleViewer, TimelineGridScale>()
    private val previewGeneration = mutableMapOf<GridScaleViewer, Long>()

    init {
        context.gridScaleDataStore.data
            .catch { /* keep defaults on read failure */ }
            .onEach { prefs ->
                val activePreviews = synchronized(previewLock) { previewed.toMap() }
                _preferences.value = GridScalePreferences(
                    scales = GridScaleViewer.entries.associateWith { viewer ->
                        activePreviews[viewer] ?: TimelineGridScale.fromStorageKey(
                            prefs[keys.getValue(viewer)],
                            viewer.defaultScale,
                        )
                    },
                )
            }
            .launchIn(scope)
    }

    override fun previewGridScale(viewer: GridScaleViewer, gridScale: TimelineGridScale) {
        synchronized(previewLock) {
            previewGeneration[viewer] = previewGeneration.getOrDefault(viewer, 0L) + 1
            previewed[viewer] = gridScale
        }
        _preferences.update { it.withGridScale(viewer, gridScale) }
    }

    override suspend fun commitGridScale(viewer: GridScaleViewer, gridScale: TimelineGridScale) {
        val commitGen = synchronized(previewLock) {
            previewed[viewer] = gridScale
            val generation = previewGeneration.getOrDefault(viewer, 0L) + 1
            previewGeneration[viewer] = generation
            generation
        }
        _preferences.update { it.withGridScale(viewer, gridScale) }
        withContext(NonCancellable) {
            context.gridScaleDataStore.edit { it[keys.getValue(viewer)] = gridScale.storageKey }
        }
        // Only now may the stored value win again, and only if no newer pinch superseded this commit.
        synchronized(previewLock) {
            if (previewGeneration[viewer] == commitGen) {
                previewed.remove(viewer)
            }
        }
    }

    private companion object {
        val keys: Map<GridScaleViewer, Preferences.Key<String>> = GridScaleViewer.entries.associateWith {
            stringPreferencesKey(it.preferenceKey)
        }
    }
}

/** JVM-testable stand-in for [GridScalePreferencesStore] (mirrors `InMemoryVideoPreferencesSource`). */
class InMemoryGridScalePreferencesSource(
    initial: GridScalePreferences = GridScalePreferences(),
) : GridScalePreferencesSource {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<GridScalePreferences> = _preferences.asStateFlow()

    override fun previewGridScale(viewer: GridScaleViewer, gridScale: TimelineGridScale) {
        _preferences.update { it.withGridScale(viewer, gridScale) }
    }

    override suspend fun commitGridScale(viewer: GridScaleViewer, gridScale: TimelineGridScale) {
        _preferences.update { it.withGridScale(viewer, gridScale) }
    }
}
