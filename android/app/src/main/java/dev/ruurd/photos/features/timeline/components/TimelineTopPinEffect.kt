package dev.ruurd.photos.features.timeline.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import dev.ruurd.photos.domain.model.TimelineLayoutIndex

/**
 * Keeps the viewport pinned to index 0 when newer months are prepended or leading content
 * (daily cards carousel) appears while already at the top; otherwise `LazyColumn` key-anchoring
 * shifts the scroll position down to the previous top header.
 */
@Composable
internal fun TimelineTopPinEffect(
    listState: LazyListState,
    layout: TimelineLayoutIndex,
    hasLeadingContent: Boolean = false,
) {
    val currentLayout by rememberUpdatedState(layout)
    val currentHasLeadingContent by rememberUpdatedState(hasLeadingContent)
    LaunchedEffect(listState) {
        var lastTopRowId: String? = null
        var lastGridScale = layout.gridScale
        var lastHasLeadingContent = hasLeadingContent
        var atTopBeforeUpdate = true
        var pinnedTopRowId: String? = null
        var pinnedForLeading = false

        snapshotFlow {
            TopPinSnapshot(
                layout = currentLayout,
                hasLeadingContent = currentHasLeadingContent,
                firstIndex = listState.firstVisibleItemIndex,
                firstOffset = listState.firstVisibleItemScrollOffset,
            )
        }.collect { (activeLayout, leadingPresent, firstIndex, firstOffset) ->
            val topRowId = activeLayout.rows.firstOrNull()?.id
            // A pinch changes row heights without changing what is on top; never pin then.
            val scaleChanged = activeLayout.gridScale != lastGridScale
            lastGridScale = activeLayout.gridScale
            val topChanged = !scaleChanged && topRowId != null &&
                lastTopRowId != null && topRowId != lastTopRowId
            val leadingAppeared = leadingPresent && !lastHasLeadingContent
            lastHasLeadingContent = leadingPresent
            if (topChanged) {
                pinnedTopRowId = if (atTopBeforeUpdate) topRowId else null
            }
            if (leadingAppeared && atTopBeforeUpdate && !listState.isScrollInProgress) {
                pinnedForLeading = true
            }
            if (listState.isScrollInProgress) {
                pinnedTopRowId = null
                pinnedForLeading = false
            }
            val shouldPin = (pinnedForLeading || (pinnedTopRowId != null && pinnedTopRowId == topRowId)) &&
                !listState.isScrollInProgress &&
                (firstIndex != 0 || firstOffset != 0)
            if (shouldPin) {
                listState.scrollToItem(0)
                pinnedTopRowId = null
                pinnedForLeading = false
                atTopBeforeUpdate = true
            } else {
                atTopBeforeUpdate = firstIndex == 0 && firstOffset == 0
            }
            lastTopRowId = topRowId
        }
    }
}

private data class TopPinSnapshot(
    val layout: TimelineLayoutIndex,
    val hasLeadingContent: Boolean,
    val firstIndex: Int,
    val firstOffset: Int,
)
