package dev.ruurd.photos.features.main

import dev.ruurd.photos.domain.repository.TimelineProjectionState

/**
 * Stage 1 emits the top two months and Stage 2 the full layout ~150ms later, so a layout miss
 * only means the item is gone once the main projection itself no longer contains it.
 */
internal fun isPendingTimelineScrollMissing(
    mediaId: String,
    mainProjectionState: TimelineProjectionState,
): Boolean = mainProjectionState is TimelineProjectionState.Loaded &&
    mainProjectionState.items.none { it.id == mediaId }
