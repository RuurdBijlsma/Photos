package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.SingleFlightGroup
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.ExploreHistograms
import dev.ruurd.photos.domain.model.ExploreSortField
import dev.ruurd.photos.domain.model.ExploreTablePage
import dev.ruurd.photos.domain.model.LocationDetails
import dev.ruurd.photos.domain.model.LocationNotFoundException
import dev.ruurd.photos.domain.model.VisitedPlace
import dev.ruurd.photos.domain.model.normalizeHistograms
import dev.ruurd.photos.domain.model.toDomain
import dev.ruurd.photos.domain.repository.ExploreRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ExploreRepositoryImpl(
    private val apiService: PhotosApiService,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
) : ExploreRepository {

    private val visitedPlacesFetches =
        SingleFlightGroup<Unit, Result<ImmutableList<VisitedPlace>>>(scope, dispatchers.io)
    private val histogramFetches =
        SingleFlightGroup<Unit, Result<ExploreHistograms>>(scope, dispatchers.io)
    private val locationFetches =
        SingleFlightGroup<String, Result<LocationDetails>>(scope, dispatchers.io)

    private val _visitedPlaces = MutableStateFlow<ImmutableList<VisitedPlace>?>(null)
    override val visitedPlaces: StateFlow<ImmutableList<VisitedPlace>?> = _visitedPlaces.asStateFlow()

    private val _histograms = MutableStateFlow<ExploreHistograms?>(null)
    override val histograms: StateFlow<ExploreHistograms?> = _histograms.asStateFlow()

    private val cacheLock = Any()
    private var visitedPlacesDirty = false
    private var histogramsDirty = false
    private var visitedPlacesVersion = 0L
    private var histogramsVersion = 0L
    private var detailsChangeVersion = 0L
    private val detailsCache = LinkedHashMap<String, LocationDetails>(16, 0.75f, true)
    private val dirtyLocationKeys = mutableSetOf<String>()

    init {
        scope.launch(dispatchers.default) {
            mediaRefreshCoordinator.cloudItemsChanges.collect { change ->
                if (change.isEmpty) return@collect
                val deleted = change.deleted
                synchronized(cacheLock) {
                    visitedPlacesDirty = true
                    histogramsDirty = true
                    visitedPlacesVersion++
                    histogramsVersion++
                    detailsChangeVersion++
                    if (deleted.isNotEmpty()) {
                        val updates = mutableListOf<Pair<String, LocationDetails>>()
                        for ((key, details) in detailsCache) {
                            val hasDeletedThumbnail = details.location.thumbnailId in deleted
                            val items = details.items
                            var filteredItems: ArrayList<dev.ruurd.photos.core.network.proto.LocationMediaItem>? = null
                            for (i in items.indices) {
                                val item = items[i]
                                if (item.id in deleted) {
                                    if (filteredItems == null) {
                                        filteredItems = ArrayList(items.size - 1)
                                        for (j in 0 until i) filteredItems.add(items[j])
                                    }
                                } else {
                                    filteredItems?.add(item)
                                }
                            }
                            if (!hasDeletedThumbnail && filteredItems == null) continue
                            val updatedItems = filteredItems?.toImmutableList() ?: items
                            val updatedLocation = details.location.copy(
                                photoCount = if (filteredItems != null) {
                                    updatedItems.size.toLong()
                                } else {
                                    details.location.photoCount
                                },
                                thumbnailId = if (hasDeletedThumbnail) null else details.location.thumbnailId,
                            )
                            updates += key to details.copy(
                                location = updatedLocation,
                                items = updatedItems,
                            )
                        }
                        updates.forEach { (key, details) -> detailsCache[key] = details }
                    }
                    dirtyLocationKeys += detailsCache.keys
                }
            }
        }
        scope.launch(dispatchers.default) {
            mediaRefreshCoordinator.redirectedMediaIds.collect { (oldMediaId, newMediaId) ->
                if (!oldMediaId.startsWith(CLOUD_ID_PREFIX) ||
                    !newMediaId.startsWith(CLOUD_ID_PREFIX)
                ) {
                    return@collect
                }
                val oldId = oldMediaId.removePrefix(CLOUD_ID_PREFIX)
                val newId = newMediaId.removePrefix(CLOUD_ID_PREFIX)
                if (oldId.isEmpty() || newId.isEmpty() || oldId == newId) {
                    return@collect
                }
                synchronized(cacheLock) {
                    val updates = mutableListOf<Pair<String, LocationDetails>>()
                    for ((key, details) in detailsCache) {
                        val hasThumbnailMatch = details.location.thumbnailId == oldId
                        val items = details.items
                        var rewrittenItems: ArrayList<dev.ruurd.photos.core.network.proto.LocationMediaItem>? = null
                        for (i in items.indices) {
                            val item = items[i]
                            if (item.id == oldId) {
                                if (rewrittenItems == null) {
                                    rewrittenItems = ArrayList(items.size)
                                    for (j in 0 until i) rewrittenItems.add(items[j])
                                }
                                rewrittenItems.add(
                                    item.toBuilder()
                                        .setId(newId)
                                        .setHasThumbnails(false)
                                        .build(),
                                )
                            } else {
                                rewrittenItems?.add(item)
                            }
                        }
                        if (!hasThumbnailMatch && rewrittenItems == null) continue
                        val updatedItems = rewrittenItems?.toImmutableList() ?: items
                        val updatedLocation = if (hasThumbnailMatch) {
                            details.location.copy(thumbnailId = newId)
                        } else {
                            details.location
                        }
                        updates += key to details.copy(
                            location = updatedLocation,
                            items = updatedItems,
                        )
                    }
                    updates.forEach { (key, details) -> detailsCache[key] = details }
                }
            }
        }
    }

    override suspend fun ensureVisitedPlacesLoaded(force: Boolean): Result<ImmutableList<VisitedPlace>> {
        if (!force) {
            synchronized(cacheLock) {
                val cached = _visitedPlaces.value
                if (!visitedPlacesDirty && cached != null) {
                    return Result.success(cached)
                }
            }
        }
        val result = visitedPlacesFetches.load(Unit) { _, isCurrent ->
            fetchVisitedPlaces(isCurrent)
        }
        if (result != null) {
            return result
        }
        return _visitedPlaces.value?.let { Result.success(it) }
            ?: Result.failure(CancellationException("Visited places load cancelled"))
    }

    override suspend fun ensureHistogramsLoaded(force: Boolean): Result<ExploreHistograms> {
        if (!force) {
            synchronized(cacheLock) {
                val cached = _histograms.value
                if (!histogramsDirty && cached != null) {
                    return Result.success(cached)
                }
            }
        }
        val result = histogramFetches.load(Unit) { _, isCurrent ->
            fetchHistograms(isCurrent)
        }
        if (result != null) {
            return result
        }
        return _histograms.value?.let { Result.success(it) }
            ?: Result.failure(CancellationException("Explore histograms load cancelled"))
    }

    override suspend fun getLocationDetails(locationKey: String, force: Boolean): Result<LocationDetails> {
        if (!force) {
            synchronized(cacheLock) {
                if (locationKey !in dirtyLocationKeys) {
                    detailsCache[locationKey]?.let { return Result.success(it) }
                }
            }
        }
        val result = locationFetches.load(locationKey) { key, isCurrent ->
            fetchLocationDetails(key, isCurrent)
        }
        if (result != null) {
            return result
        }
        val cached = synchronized(cacheLock) { detailsCache[locationKey] }
        return cached?.let { Result.success(it) }
            ?: Result.failure(CancellationException("Location details load cancelled"))
    }

    override suspend fun getExploreTable(
        sortField: ExploreSortField,
        direction: SortDirection,
        limit: Int,
        offset: Int,
        includeTotal: Boolean,
    ): Result<ExploreTablePage> = try {
        val response = withContext(dispatchers.io) {
            apiService.getExploreTable(
                limit = limit,
                offset = offset,
                sort = listOf(sortField.wireSort(direction)),
                includeTotal = if (includeTotal) null else false,
            )
        }
        val body = response.body()
        if (!response.isSuccessful || body == null) {
            Result.failure(
                IllegalStateException("Failed to load explore table (HTTP ${response.code()})"),
            )
        } else {
            val page = withContext(dispatchers.default) {
                ExploreTablePage(
                    items = body.data.map { it.toDomain() }.toImmutableList(),
                    total = body.total,
                    limit = body.limit.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                    offset = body.offset.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                )
            }
            Result.success(page)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    override fun clearInMemoryState() {
        synchronized(cacheLock) {
            _visitedPlaces.value = null
            _histograms.value = null
            visitedPlacesDirty = false
            histogramsDirty = false
            visitedPlacesVersion++
            histogramsVersion++
            detailsChangeVersion++
            detailsCache.clear()
            dirtyLocationKeys.clear()
        }
        // Cancel in-flight loads outside cacheLock so completion callbacks never run under the lock.
        visitedPlacesFetches.clear()
        histogramFetches.clear()
        locationFetches.clear()
    }

    private suspend fun fetchVisitedPlaces(
        isCurrent: () -> Boolean,
    ): Result<ImmutableList<VisitedPlace>> = try {
        val expectedVersion = synchronized(cacheLock) { visitedPlacesVersion }
        val response = apiService.getVisitedPlaces()
        val body = response.body()
        if (!response.isSuccessful || body == null) {
            Result.failure(
                IllegalStateException("Failed to load visited places (HTTP ${response.code()})"),
            )
        } else {
            val places = withContext(dispatchers.default) {
                body.map { it.toDomain() }.toImmutableList()
            }
            synchronized(cacheLock) {
                if (isCurrent() && visitedPlacesVersion == expectedVersion) {
                    _visitedPlaces.value = places
                    visitedPlacesDirty = false
                }
            }
            Result.success(places)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun fetchHistograms(
        isCurrent: () -> Boolean,
    ): Result<ExploreHistograms> = try {
        val expectedVersion = synchronized(cacheLock) { histogramsVersion }
        val response = apiService.getExploreHistograms()
        val body = response.body()
        if (!response.isSuccessful || body == null) {
            Result.failure(
                IllegalStateException("Failed to load explore histograms (HTTP ${response.code()})"),
            )
        } else {
            val histograms = withContext(dispatchers.default) {
                normalizeHistograms(body)
            }
            synchronized(cacheLock) {
                if (isCurrent() && histogramsVersion == expectedVersion) {
                    _histograms.value = histograms
                    histogramsDirty = false
                }
            }
            Result.success(histograms)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun fetchLocationDetails(
        locationKey: String,
        isCurrent: () -> Boolean,
    ): Result<LocationDetails> = try {
        val expectedVersion = synchronized(cacheLock) { detailsChangeVersion }
        val response = apiService.getLocationDetails(locationKey)
        if (response.code() == 404) {
            synchronized(cacheLock) {
                if (isCurrent()) {
                    detailsCache.remove(locationKey)
                    if (detailsChangeVersion == expectedVersion) {
                        dirtyLocationKeys.remove(locationKey)
                    }
                }
            }
            Result.failure(LocationNotFoundException(locationKey))
        } else {
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                Result.failure(
                    IllegalStateException(
                        "Failed to load location $locationKey (HTTP ${response.code()})",
                    ),
                )
            } else if (!body.hasLocation()) {
                Result.failure(IllegalStateException("Location details response missing location"))
            } else {
                val details = withContext(dispatchers.default) {
                    LocationDetails(
                        location = body.location.toDomain(),
                        items = body.itemsList.toImmutableList(),
                    )
                }
                synchronized(cacheLock) {
                    if (isCurrent() && detailsChangeVersion == expectedVersion) {
                        detailsCache[locationKey] = details
                        while (detailsCache.size > ExploreRepository.MAX_CACHED_LOCATIONS &&
                            detailsCache.isNotEmpty()
                        ) {
                            val evictedKey = detailsCache.keys.first()
                            detailsCache.remove(evictedKey)
                            dirtyLocationKeys.remove(evictedKey)
                        }
                        dirtyLocationKeys.remove(locationKey)
                    }
                }
                Result.success(details)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private companion object {
        const val CLOUD_ID_PREFIX = "cloud_"
    }
}
