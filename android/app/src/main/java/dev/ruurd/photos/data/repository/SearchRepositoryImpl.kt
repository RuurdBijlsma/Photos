package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.SingleFlightGroup
import dev.ruurd.photos.core.network.SearchPreferencesSource
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.domain.model.SearchException
import dev.ruurd.photos.domain.model.SearchFilterRanges
import dev.ruurd.photos.domain.model.SearchPage
import dev.ruurd.photos.domain.model.SearchQueryRequest
import dev.ruurd.photos.domain.model.SearchSuggestionItem
import dev.ruurd.photos.domain.model.SearchSuggestionKind
import dev.ruurd.photos.domain.model.toDomain
import dev.ruurd.photos.domain.repository.SearchRepository
import dev.ruurd.photos.domain.repository.SearchRepository.Companion.DEFAULT_SEARCH_LIMIT
import dev.ruurd.photos.domain.repository.SearchRepository.Companion.DEFAULT_SUGGESTIONS_LIMIT
import dev.ruurd.photos.domain.repository.SearchRepository.Companion.MAX_SIMILAR_SEED_IDS
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

class SearchRepositoryImpl(
    private val apiService: PhotosApiService,
    private val searchPreferencesSource: SearchPreferencesSource,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val isOnline: () -> Boolean,
    private val scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
) : SearchRepository {

    private val filterRangesFetches =
        SingleFlightGroup<Unit, Result<SearchFilterRanges>>(scope, dispatchers.io)

    private val _filterRanges = MutableStateFlow<SearchFilterRanges?>(null)
    override val filterRanges: StateFlow<SearchFilterRanges?> = _filterRanges.asStateFlow()

    private val cacheLock = Any()
    private val resultCache = LinkedHashMap<CacheKey, SearchPage>(MAX_CACHED_RESULTS, 0.75f, true)

    init {
        scope.launch(dispatchers.default) {
            mediaRefreshCoordinator.cloudItemsChanges.collect { change ->
                if (change.deleted.isNotEmpty()) {
                    pruneCachedCloudIds(change.deleted)
                }
            }
        }
        scope.launch(dispatchers.default) {
            mediaRefreshCoordinator.redirectedMediaIds.collect { (oldId, _) ->
                val cloudId = oldId.removePrefix(CLOUD_ID_PREFIX)
                if (cloudId.isNotEmpty()) {
                    pruneCachedCloudIds(setOf(cloudId))
                }
            }
        }
    }

    override suspend fun ensureFilterRangesLoaded(force: Boolean): Result<SearchFilterRanges> {
        val cached = _filterRanges.value
        if (!force && cached != null) {
            return Result.success(cached)
        }
        if (!isOnline()) {
            return cached?.let { Result.success(it) } ?: Result.failure(SearchException.Offline())
        }
        val result = filterRangesFetches.load(Unit) { _, isCurrent ->
            fetchFilterRanges(isCurrent)
        }
        return result ?: (
            _filterRanges.value?.let { Result.success(it) }
                ?: Result.failure(CancellationException("Filter ranges load cancelled"))
            )
    }

    override suspend fun search(
        request: SearchQueryRequest,
        limit: Int,
        offset: Int,
        useCache: Boolean,
    ): Result<SearchPage> = withContext(dispatchers.io) {
        if (request.isEmpty) {
            return@withContext Result.success(SearchPage(persistentListOf(), hasMore = false))
        }

        val normalizedSimilarIds = if (request.isSimilarMode) {
            request.similarIds
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_SIMILAR_SEED_IDS)
        } else {
            emptyList()
        }

        if (request.isSimilarMode && normalizedSimilarIds.isEmpty()) {
            return@withContext Result.success(SearchPage(persistentListOf(), hasMore = false))
        }

        val cacheKey = if (offset == 0) {
            CacheKey.from(request, normalizedSimilarIds, limit)
        } else {
            null
        }

        if (useCache && cacheKey != null) {
            synchronized(cacheLock) { resultCache[cacheKey] }?.let { cached ->
                return@withContext Result.success(cached)
            }
        }

        if (!isOnline()) {
            return@withContext Result.failure(SearchException.Offline())
        }

        val normalizedQuery = request.normalizedText()
        val filters = request.filters
        val normalizedNegativeQuery = filters.normalizedNegativeQuery()
        val startDate = filters.toStartIsoUtc()
        val endDate = filters.toEndIsoUtc()
        val mediaType = filters.mediaType.queryValue
        val sortBy = request.effectiveSortBy.queryValue
        val countryCodes = filters.normalizedCountryCodes()
        val personIds = filters.normalizedPersonIds()
        val allFacesRequired = if (filters.allFacesRequired && filters.personIds.size >= 2) {
            true
        } else {
            null
        }

        try {
            val response = if (request.isSimilarMode) {
                apiService.searchByMediaItems(
                    mediaItemIds = normalizedSimilarIds.joinToString(","),
                    query = normalizedQuery,
                    limit = limit,
                    offset = offset,
                    startDate = startDate,
                    endDate = endDate,
                    mediaType = mediaType,
                    sortBy = sortBy,
                    negativeQuery = normalizedNegativeQuery,
                    countryCodes = countryCodes,
                    personIds = personIds,
                    allFacesRequired = allFacesRequired,
                )
            } else {
                apiService.search(
                    query = normalizedQuery,
                    limit = limit,
                    offset = offset,
                    startDate = startDate,
                    endDate = endDate,
                    mediaType = mediaType,
                    sortBy = sortBy,
                    negativeQuery = normalizedNegativeQuery,
                    countryCodes = countryCodes,
                    personIds = personIds,
                    allFacesRequired = allFacesRequired,
                )
            }

            if (request.isSimilarMode && response.code() == 404) {
                return@withContext Result.failure(SearchException.AnalysisNotReady(404))
            }

            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(SearchException.Http(response.code()))
            }

            val items = body.itemsList.toImmutableList()
            val page = SearchPage(
                items = items,
                hasMore = items.size >= limit,
            )

            if (cacheKey != null) {
                putCachedPage(cacheKey, page)
            }

            Result.success(page)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val failure = if (!isOnline()) SearchException.Offline(e) else SearchException.Network(e)
            Result.failure(failure)
        } catch (e: Exception) {
            Result.failure(SearchException.Network(e))
        }
    }

    override suspend fun getSuggestions(
        query: String,
        limit: Int,
    ): Result<ImmutableList<SearchSuggestionItem>> = withContext(dispatchers.io) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return@withContext Result.success(persistentListOf())
        }

        val historyMatches = searchPreferencesSource.history.value
            .filter { it.contains(trimmed, ignoreCase = true) }
            .take(MAX_HISTORY_SUGGESTIONS)
            .map { SearchSuggestionItem(text = it, type = SearchSuggestionKind.HISTORY) }

        if (!isOnline()) {
            return@withContext if (historyMatches.isNotEmpty()) {
                Result.success(historyMatches.toImmutableList())
            } else {
                Result.failure(SearchException.Offline())
            }
        }

        try {
            val response = apiService.getSearchSuggestions(query = trimmed, limit = limit)
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext if (historyMatches.isNotEmpty()) {
                    Result.success(historyMatches.toImmutableList())
                } else {
                    Result.failure(SearchException.Http(response.code()))
                }
            }

            val historyKeys = historyMatches.map { it.text.lowercase() }.toSet()
            val apiSuggestions = body.suggestionsList.mapNotNull { proto ->
                val text = proto.text.trim()
                if (text.isEmpty()) return@mapNotNull null
                val kind = SearchSuggestionKind.fromProto(proto.suggestionType)
                if (kind == SearchSuggestionKind.SEARCH && text.lowercase() in historyKeys) {
                    return@mapNotNull null
                }
                val id = if (proto.hasId()) proto.id.trim().takeIf { it.isNotEmpty() } else null
                SearchSuggestionItem(text = text, type = kind, id = id)
            }

            Result.success((historyMatches + apiSuggestions).take(limit).toImmutableList())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (historyMatches.isNotEmpty()) {
                Result.success(historyMatches.toImmutableList())
            } else if (!isOnline()) {
                Result.failure(SearchException.Offline(e))
            } else {
                Result.failure(SearchException.Network(e))
            }
        }
    }

    override suspend fun refreshPlaceholderSuggestion() {
        withContext(dispatchers.io) {
            if (!isOnline()) return@withContext
            try {
                val response = apiService.getRandomSearchSuggestion()
                if (!response.isSuccessful) return@withContext
                val suggestion = response.body()?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext
                searchPreferencesSource.setPlaceholder(suggestion)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Transient placeholder failures are ignored silently.
            }
        }
    }

    override fun clearInMemoryState() {
        filterRangesFetches.clear()
        _filterRanges.value = null
        synchronized(cacheLock) {
            resultCache.clear()
        }
    }

    override suspend fun clearSessionState() {
        clearInMemoryState()
        searchPreferencesSource.clearAll()
    }

    private suspend fun fetchFilterRanges(isCurrent: () -> Boolean): Result<SearchFilterRanges> = try {
        val response = apiService.getSearchFilterRanges()
        val body = response.body()
        if (!response.isSuccessful || body == null) {
            Result.failure(SearchException.Http(response.code()))
        } else {
            val domain = body.toDomain()
            if (isCurrent()) {
                _filterRanges.value = domain
            }
            Result.success(domain)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        val failure = if (!isOnline()) SearchException.Offline(e) else SearchException.Network(e)
        Result.failure(failure)
    } catch (e: Exception) {
        Result.failure(SearchException.Network(e))
    }

    private fun putCachedPage(key: CacheKey, page: SearchPage) {
        synchronized(cacheLock) {
            resultCache[key] = page
            val iterator = resultCache.entries.iterator()
            while (resultCache.size > MAX_CACHED_RESULTS && iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
    }

    private fun pruneCachedCloudIds(cloudIds: Set<String>) {
        if (cloudIds.isEmpty()) return
        synchronized(cacheLock) {
            if (resultCache.isEmpty()) return
            val keys = resultCache.keys.toList()
            for (key in keys) {
                val page = resultCache[key] ?: continue
                val filtered = page.items.filterNot { it.id in cloudIds }
                if (filtered.size != page.items.size) {
                    resultCache[key] = page.copy(items = filtered.toImmutableList())
                }
            }
        }
    }

    private data class CacheKey(
        val query: String?,
        val startDate: String?,
        val endDate: String?,
        val mediaType: String,
        val sortBy: String,
        val negativeQuery: String?,
        val countryCodes: String?,
        val personIds: String?,
        val allFacesRequired: Boolean,
        val sortedSimilarIds: List<String>,
        val limit: Int,
    ) {
        companion object {
            fun from(
                request: SearchQueryRequest,
                normalizedSimilarIds: List<String>,
                limit: Int,
            ): CacheKey {
                val filters = request.filters
                return CacheKey(
                    query = request.normalizedText(),
                    startDate = filters.toStartIsoUtc(),
                    endDate = filters.toEndIsoUtc(),
                    mediaType = filters.mediaType.queryValue,
                    sortBy = request.effectiveSortBy.queryValue,
                    negativeQuery = filters.normalizedNegativeQuery(),
                    countryCodes = filters.normalizedCountryCodes(),
                    personIds = filters.normalizedPersonIds(),
                    allFacesRequired = filters.allFacesRequired && filters.personIds.size >= 2,
                    sortedSimilarIds = normalizedSimilarIds.sorted(),
                    limit = limit,
                )
            }
        }
    }

    private companion object {
        const val MAX_CACHED_RESULTS = 16
        const val MAX_HISTORY_SUGGESTIONS = 3
        const val CLOUD_ID_PREFIX = "cloud_"
    }
}
