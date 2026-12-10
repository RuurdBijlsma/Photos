package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * `ViewerSource.DeviceFolder` projection: the folder's rows (including duplicate local copies and
 * folders hidden from the main timeline). Subscription-scoped so closing the viewer stops the Room
 * query instead of leaving one collector per visited folder behind.
 */
class DeviceFolderProjectionSource(
    bucketId: String,
    mediaRepository: MediaRepository,
    scope: CoroutineScope,
    dispatchers: AppDispatchers,
) : TimelineProjectionSource {

    override val state: StateFlow<TimelineProjectionState> = mediaRepository.getTimelineByBucket(bucketId)
        .map<List<TimelineMediaProjection>, TimelineProjectionState> { items ->
            TimelineProjectionState.Loaded(items.toPersistentList())
        }
        .flowOn(dispatchers.io)
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MS),
            initialValue = TimelineProjectionState.Loading,
        )

    private companion object {
        const val SUBSCRIPTION_TIMEOUT_MS = 5_000L
    }
}
