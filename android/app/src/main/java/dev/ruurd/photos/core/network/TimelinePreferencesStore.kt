package dev.ruurd.photos.core.network

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.ruurd.photos.domain.model.TimelineGridScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext

private val Context.timelineDataStore: DataStore<Preferences> by preferencesDataStore(name = "timeline_prefs")

@Immutable
data class TimelinePreferences(
    val gridScale: TimelineGridScale = TimelineGridScale.Default,
)

interface TimelinePreferencesSource {
    val preferences: StateFlow<TimelinePreferences>

    /** Applies [gridScale] in memory only, so a pinch can step freely without touching disk. */
    fun previewGridScale(gridScale: TimelineGridScale)

    /** Stores the settled [gridScale] and clears any [previewGridScale] override. */
    suspend fun commitGridScale(gridScale: TimelineGridScale)
}

class TimelinePreferencesStore(
    private val context: Context,
    scope: CoroutineScope,
) : TimelinePreferencesSource {

    private val _preferences = MutableStateFlow(TimelinePreferences())
    override val preferences: StateFlow<TimelinePreferences> = _preferences.asStateFlow()

    /** Set between a pinch step and its commit; a slow first read or older commit must not clobber it. */
    private val previewLock = Any()
    private var previewed: TimelineGridScale? = null
    private var previewGeneration = 0L

    init {
        context.timelineDataStore.data
            .catch { /* keep defaults on read failure */ }
            .onEach { prefs ->
                val activePreview = synchronized(previewLock) { previewed }
                _preferences.value = TimelinePreferences(
                    gridScale = activePreview ?: TimelineGridScale.fromStorageKey(prefs[KEY_GRID_SCALE]),
                )
            }
            .launchIn(scope)
    }

    override fun previewGridScale(gridScale: TimelineGridScale) {
        synchronized(previewLock) {
            previewGeneration++
            previewed = gridScale
        }
        _preferences.value = TimelinePreferences(gridScale)
    }

    override suspend fun commitGridScale(gridScale: TimelineGridScale) {
        val commitGen = synchronized(previewLock) {
            previewed = gridScale
            ++previewGeneration
        }
        _preferences.value = TimelinePreferences(gridScale)
        withContext(NonCancellable) {
            context.timelineDataStore.edit { it[KEY_GRID_SCALE] = gridScale.storageKey }
        }
        // Only now may the stored value win again, and only if no newer pinch superseded this commit.
        synchronized(previewLock) {
            if (previewGeneration == commitGen) {
                previewed = null
            }
        }
    }

    private companion object {
        val KEY_GRID_SCALE = stringPreferencesKey("grid_scale")
    }
}

/** JVM-testable stand-in for [TimelinePreferencesStore] (mirrors `InMemoryVideoPreferencesSource`). */
class InMemoryTimelinePreferencesSource(
    initial: TimelinePreferences = TimelinePreferences(),
) : TimelinePreferencesSource {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<TimelinePreferences> = _preferences.asStateFlow()

    override fun previewGridScale(gridScale: TimelineGridScale) {
        _preferences.value = TimelinePreferences(gridScale)
    }

    override suspend fun commitGridScale(gridScale: TimelineGridScale) {
        _preferences.value = TimelinePreferences(gridScale)
    }
}
