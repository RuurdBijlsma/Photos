package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.domain.model.SearchFilterRanges
import dev.ruurd.photos.domain.model.SearchPage
import dev.ruurd.photos.domain.model.SearchQueryRequest
import dev.ruurd.photos.domain.model.SearchSuggestionItem
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.StateFlow

interface SearchRepository {
    val filterRanges: StateFlow<SearchFilterRanges?>

    suspend fun ensureFilterRangesLoaded(force: Boolean = false): Result<SearchFilterRanges>

    suspend fun search(
        request: SearchQueryRequest,
        limit: Int = DEFAULT_SEARCH_LIMIT,
        offset: Int = 0,
        useCache: Boolean = true,
    ): Result<SearchPage>

    suspend fun getSuggestions(
        query: String,
        limit: Int = DEFAULT_SUGGESTIONS_LIMIT,
    ): Result<ImmutableList<SearchSuggestionItem>>

    suspend fun refreshPlaceholderSuggestion()

    /** Cancels in-flight requests, clears caches and `filterRanges`, and wipes persisted history. */
    suspend fun clearSessionState()

    /** Cancels in-flight requests and clears in-memory caches without touching DataStore. */
    fun clearInMemoryState() {}

    companion object {
        const val DEFAULT_SEARCH_LIMIT = 500
        const val DEFAULT_SUGGESTIONS_LIMIT = 10
        const val MAX_SIMILAR_SEED_IDS = 50
    }
}
