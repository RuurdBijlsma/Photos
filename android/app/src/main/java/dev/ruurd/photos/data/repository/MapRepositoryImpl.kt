package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.SingleFlightGroup
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.domain.model.MapPhotoPoint
import dev.ruurd.photos.domain.model.computeYearMonth
import dev.ruurd.photos.domain.repository.MapRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MapRepositoryImpl(
    private val apiService: PhotosApiService,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
) : MapRepository {

    private val fetches =
        SingleFlightGroup<Unit, Result<ImmutableList<MapPhotoPoint>>>(scope, dispatchers.io)

    private val _points = MutableStateFlow<ImmutableList<MapPhotoPoint>?>(null)
    override val points: StateFlow<ImmutableList<MapPhotoPoint>?> = _points.asStateFlow()

    private val _isDirty = MutableStateFlow(false)
    override val isDirty: StateFlow<Boolean> = _isDirty.asStateFlow()

    init {
        scope.launch(dispatchers.default) {
            mediaRefreshCoordinator.cloudItemsChanges.collect { change ->
                if (change.deleted.isNotEmpty()) {
                    _points.update { current ->
                        if (current == null) {
                            null
                        } else {
                            val filtered = current.filterNot { it.cloudId in change.deleted }
                            if (filtered.size == current.size) {
                                current
                            } else {
                                filtered.toImmutableList()
                            }
                        }
                    }
                }
                if (change.upserted.isNotEmpty() && _points.value != null) {
                    _isDirty.value = true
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
                val oldCloudId = oldMediaId.removePrefix(CLOUD_ID_PREFIX)
                val newCloudId = newMediaId.removePrefix(CLOUD_ID_PREFIX)
                if (oldCloudId.isEmpty() || newCloudId.isEmpty() || oldCloudId == newCloudId) {
                    return@collect
                }
                _points.update { current ->
                    if (current == null) {
                        null
                    } else {
                        var changed = false
                        val updated = current.map { point ->
                            if (point.cloudId == oldCloudId) {
                                changed = true
                                point.copy(cloudId = newCloudId)
                            } else {
                                point
                            }
                        }
                        if (changed) updated.toImmutableList() else current
                    }
                }
            }
        }
    }

    override suspend fun ensureLoaded(force: Boolean): Result<ImmutableList<MapPhotoPoint>> {
        val cached = _points.value
        if (!force && !_isDirty.value && cached != null) {
            return Result.success(cached)
        }
        val result = fetches.load(Unit) { _, isCurrent ->
            fetch(isCurrent)
        }
        if (result != null) {
            return if (result.isSuccess) {
                result
            } else {
                _points.value?.let { Result.success(it) } ?: result
            }
        }
        return _points.value?.let { Result.success(it) }
            ?: Result.failure(CancellationException("Map photos load cancelled"))
    }

    override fun clearInMemoryState() {
        fetches.clear()
        _points.value = null
        _isDirty.value = false
    }

    private suspend fun fetch(isCurrent: () -> Boolean): Result<ImmutableList<MapPhotoPoint>> = try {
        val response = apiService.getGeoPhotos(includeTimestamps = true)
        val body = response.body()
        if (!response.isSuccessful || body == null) {
            Result.failure(
                IllegalStateException("Failed to load map photos (HTTP ${response.code()})"),
            )
        } else {
            val mapped = withContext(dispatchers.default) {
                body.itemsList.mapNotNull { mapPhotoItem ->
                    if (!mapPhotoItem.hasItem()) return@mapNotNull null
                    val seed = mapPhotoItem.item.toRemoteMediaSeed()
                    if (seed.cloudId.isBlank()) return@mapNotNull null
                    MapPhotoPoint(
                        cloudId = seed.cloudId,
                        latitude = mapPhotoItem.latitude,
                        longitude = mapPhotoItem.longitude,
                        isVideo = seed.isVideo,
                        hasThumbnails = seed.hasThumbnails,
                        durationMs = seed.durationMs,
                        ratio = seed.ratio.takeIf { it.isFinite() && it > 0f } ?: 1f,
                        sortTimestamp = seed.sortTimestamp,
                        timezoneOffsetMinutes = seed.timezoneOffsetMinutes,
                        yearMonth = computeYearMonth(
                            sortTimestamp = seed.sortTimestamp,
                            timezoneOffsetMinutes = seed.timezoneOffsetMinutes,
                        ),
                    )
                }.toImmutableList()
            }
            if (isCurrent()) {
                _points.value = mapped
                _isDirty.value = false
            }
            Result.success(mapped)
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
