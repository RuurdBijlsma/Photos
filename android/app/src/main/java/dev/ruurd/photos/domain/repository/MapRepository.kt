package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.domain.model.MapPhotoPoint
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.StateFlow

interface MapRepository {
    val points: StateFlow<ImmutableList<MapPhotoPoint>?>
    val isDirty: StateFlow<Boolean>
    suspend fun ensureLoaded(force: Boolean = false): Result<ImmutableList<MapPhotoPoint>>
    fun clearInMemoryState()
}
