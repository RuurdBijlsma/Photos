package dev.ruurd.photos.core.network

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.searchDataStore: DataStore<Preferences> by preferencesDataStore(name = "search_prefs")

interface SearchPreferencesSource {
    val history: StateFlow<ImmutableList<String>>
    val placeholderSuggestion: StateFlow<String?>

    suspend fun recordHistory(query: String)
    suspend fun removeHistoryItem(query: String)
    suspend fun clearHistory()
    suspend fun setPlaceholder(text: String?)
    suspend fun clearAll()
}

internal fun addSearchHistoryEntry(
    current: ImmutableList<String>,
    query: String,
    maxEntries: Int = MAX_SEARCH_HISTORY_ENTRIES,
): ImmutableList<String> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return current
    val deduplicated = buildList(minOf(current.size + 1, maxEntries)) {
        add(trimmed)
        for (entry in current) {
            if (size >= maxEntries) break
            if (!entry.equals(trimmed, ignoreCase = true)) {
                add(entry)
            }
        }
    }
    return deduplicated.toImmutableList()
}

internal fun removeSearchHistoryEntry(
    current: ImmutableList<String>,
    query: String,
): ImmutableList<String> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return current
    return current.filterNot { it.equals(trimmed, ignoreCase = true) }.toImmutableList()
}

internal const val MAX_SEARCH_HISTORY_ENTRIES = 200

class SearchPreferencesStore(
    private val context: Context,
    scope: CoroutineScope,
) : SearchPreferencesSource {

    private val json = Json { ignoreUnknownKeys = true }

    private val _history = MutableStateFlow<ImmutableList<String>>(persistentListOf())
    override val history: StateFlow<ImmutableList<String>> = _history.asStateFlow()

    private val _placeholderSuggestion = MutableStateFlow<String?>(null)
    override val placeholderSuggestion: StateFlow<String?> = _placeholderSuggestion.asStateFlow()

    init {
        context.searchDataStore.data
            .catch { /* keep defaults on read failure */ }
            .onEach { prefs ->
                _history.value = decodeHistory(prefs[KEY_HISTORY])
                _placeholderSuggestion.value = prefs[KEY_PLACEHOLDER]?.trim()?.takeIf { it.isNotEmpty() }
            }
            .launchIn(scope)
    }

    override suspend fun recordHistory(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        var updated: ImmutableList<String> = persistentListOf()
        _history.update { current ->
            addSearchHistoryEntry(current, trimmed).also { updated = it }
        }
        withContext(NonCancellable) {
            context.searchDataStore.edit { prefs ->
                prefs[KEY_HISTORY] = json.encodeToString<List<String>>(updated)
            }
        }
    }

    override suspend fun removeHistoryItem(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        var updated: ImmutableList<String> = persistentListOf()
        _history.update { current ->
            removeSearchHistoryEntry(current, trimmed).also { updated = it }
        }
        withContext(NonCancellable) {
            context.searchDataStore.edit { prefs ->
                prefs[KEY_HISTORY] = json.encodeToString<List<String>>(updated)
            }
        }
    }

    override suspend fun clearHistory() {
        _history.value = persistentListOf()
        withContext(NonCancellable) {
            context.searchDataStore.edit { prefs ->
                prefs.remove(KEY_HISTORY)
            }
        }
    }

    override suspend fun setPlaceholder(text: String?) {
        val normalized = text?.trim()?.takeIf { it.isNotEmpty() }
        _placeholderSuggestion.value = normalized
        withContext(NonCancellable) {
            context.searchDataStore.edit { prefs ->
                if (normalized == null) {
                    prefs.remove(KEY_PLACEHOLDER)
                } else {
                    prefs[KEY_PLACEHOLDER] = normalized
                }
            }
        }
    }

    override suspend fun clearAll() {
        _history.value = persistentListOf()
        _placeholderSuggestion.value = null
        withContext(NonCancellable) {
            context.searchDataStore.edit { prefs ->
                prefs.remove(KEY_HISTORY)
                prefs.remove(KEY_PLACEHOLDER)
            }
        }
    }

    private fun decodeHistory(raw: String?): ImmutableList<String> {
        if (raw.isNullOrBlank()) return persistentListOf()
        return runCatching {
            json.decodeFromString<List<String>>(raw)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(MAX_SEARCH_HISTORY_ENTRIES)
                .toImmutableList()
        }.getOrDefault(persistentListOf())
    }

    private companion object {
        val KEY_HISTORY = stringPreferencesKey("search_history")
        val KEY_PLACEHOLDER = stringPreferencesKey("search_placeholder")
    }
}

/** JVM-testable stand-in for [SearchPreferencesStore]. */
class InMemorySearchPreferencesSource(
    initialHistory: ImmutableList<String> = persistentListOf(),
    initialPlaceholder: String? = null,
) : SearchPreferencesSource {

    private val _history = MutableStateFlow(initialHistory)
    override val history: StateFlow<ImmutableList<String>> = _history.asStateFlow()

    private val _placeholderSuggestion = MutableStateFlow(initialPlaceholder)
    override val placeholderSuggestion: StateFlow<String?> = _placeholderSuggestion.asStateFlow()

    override suspend fun recordHistory(query: String) {
        _history.update { addSearchHistoryEntry(it, query) }
    }

    override suspend fun removeHistoryItem(query: String) {
        _history.update { removeSearchHistoryEntry(it, query) }
    }

    override suspend fun clearHistory() {
        _history.value = persistentListOf()
    }

    override suspend fun setPlaceholder(text: String?) {
        _placeholderSuggestion.value = text?.trim()?.takeIf { it.isNotEmpty() }
    }

    override suspend fun clearAll() {
        _history.value = persistentListOf()
        _placeholderSuggestion.value = null
    }
}
