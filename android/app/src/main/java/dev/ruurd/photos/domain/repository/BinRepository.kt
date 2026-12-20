package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.core.network.dto.SystemStatsDto
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

interface BinRepository {
    /** `allow_file_deletion` from `GET /api/system/stats`; conservative `false` until confirmed. */
    val allowFileDeletion: StateFlow<Boolean>

    /** Cloud ids removed from Bin by a confirmed restore or permanent-delete chunk. */
    val removedBinCloudIds: SharedFlow<Set<String>>

    /** `GET /api/trash`, newest first. */
    suspend fun getTrashItems(): Result<List<SimpleTimelineItem>>

    /** `GET /api/system/stats`, updating [allowFileDeletion]. */
    suspend fun refreshSystemStats(): Result<SystemStatsDto>

    /** `POST /api/trash/restore`, chunked, with hash re-linking before the timeline sync. */
    suspend fun restore(cloudIds: List<String>): Result<Unit>

    /** `DELETE /api/trash/hard-delete`, evicting caches per confirmed chunk. */
    suspend fun hardDelete(cloudIds: List<String>): Result<Unit>

    fun clearSessionState()
}
