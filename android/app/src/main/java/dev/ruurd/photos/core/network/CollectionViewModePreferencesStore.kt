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

/** Overview screens with a list/card toggle; each screen keeps its own view mode. */
enum class CollectionViewScreen(val preferenceKey: String) {
    ALBUMS("collection_view_list_albums"),
    DEVICE_FOLDERS("collection_view_list_device_folders"),
    CAMERAS("collection_view_list_cameras"),
}

@Immutable
data class CollectionViewModePreferences(
    private val listViews: Map<CollectionViewScreen, Boolean> = emptyMap(),
) {
    fun isListView(screen: CollectionViewScreen): Boolean = listViews[screen] ?: false

    internal fun withListView(screen: CollectionViewScreen, isListView: Boolean): CollectionViewModePreferences = CollectionViewModePreferences(listViews + (screen to isListView))
}

interface CollectionViewModePreferencesSource {
    val preferences: StateFlow<CollectionViewModePreferences>

    /** Persists the screen's list/card mode so it survives restarts and screen re-creation. */
    suspend fun setListView(screen: CollectionViewScreen, isListView: Boolean)
}

private val Context.collectionModeDataStore: DataStore<Preferences> by preferencesDataStore(name = "collection_prefs")

class CollectionViewModePreferencesStore(
    private val context: Context,
    scope: CoroutineScope,
) : CollectionViewModePreferencesSource {

    private val _preferences = MutableStateFlow(CollectionViewModePreferences())
    override val preferences: StateFlow<CollectionViewModePreferences> = _preferences.asStateFlow()

    init {
        context.collectionModeDataStore.data
            .catch { /* keep defaults on read failure */ }
            .onEach { prefs ->
                _preferences.value = CollectionViewModePreferences(
                    listViews = CollectionViewScreen.entries.associateWith { screen ->
                        prefs[booleanPreferencesKey(screen.preferenceKey)] ?: false
                    },
                )
            }
            .launchIn(scope)
    }

    override suspend fun setListView(screen: CollectionViewScreen, isListView: Boolean) {
        _preferences.update { it.withListView(screen, isListView) }
        withContext(NonCancellable) {
            context.collectionModeDataStore.edit { it[booleanPreferencesKey(screen.preferenceKey)] = isListView }
        }
    }
}

/** JVM-testable stand-in for [CollectionViewModePreferencesStore] (mirrors `InMemoryGridScalePreferencesSource`). */
class InMemoryCollectionViewModePreferencesSource(
    initial: CollectionViewModePreferences = CollectionViewModePreferences(),
) : CollectionViewModePreferencesSource {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<CollectionViewModePreferences> = _preferences.asStateFlow()

    override suspend fun setListView(screen: CollectionViewScreen, isListView: Boolean) {
        _preferences.update { it.withListView(screen, isListView) }
    }
}
