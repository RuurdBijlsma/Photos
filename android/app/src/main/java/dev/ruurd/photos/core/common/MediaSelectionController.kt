package dev.ruurd.photos.core.common

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.TimelineRowUiItem
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Immutable
data class MediaSelectionState(
    val selectedIds: ImmutableSet<String> = persistentSetOf(),
) {
    /** Selection mode is exactly "something is selected"; clearing the last item exits it. */
    val isSelectionMode: Boolean get() = selectedIds.isNotEmpty()
}

/** Which selection-sheet actions apply to the selected tiles. */
@Immutable
data class SelectionSummary(
    val hasLocal: Boolean = false,
    val hasLocalOnly: Boolean = false,
    val hasCloud: Boolean = false,
    val hasOwnedCloud: Boolean = hasCloud,
    val hasUnownedCloud: Boolean = false,
)

fun selectionSummaryOf(
    layout: TimelineLayoutIndex,
    selectedIds: Set<String>,
    unownedIds: Set<String> = emptySet(),
): SelectionSummary {
    if (selectedIds.isEmpty()) return SelectionSummary()
    var hasLocal = false
    var hasLocalOnly = false
    var hasCloud = false
    var hasOwnedCloud = false
    var hasUnownedCloud = false
    for (row in layout.rows) {
        if (row !is TimelineRowUiItem) continue
        for (tile in row.items) {
            if (tile.id !in selectedIds) continue
            if (tile.localContentUri != null) hasLocal = true
            if (tile.syncStatus == SyncStatus.LOCAL_ONLY) hasLocalOnly = true
            if (tile.cloudId != null) {
                hasCloud = true
                if (tile.id in unownedIds) {
                    hasUnownedCloud = true
                } else {
                    hasOwnedCloud = true
                }
            }
            if (hasLocal && hasLocalOnly && hasOwnedCloud && (unownedIds.isEmpty() || hasUnownedCloud)) {
                return SelectionSummary(
                    hasLocal = true,
                    hasLocalOnly = true,
                    hasCloud = true,
                    hasOwnedCloud = true,
                    hasUnownedCloud = hasUnownedCloud,
                )
            }
        }
    }
    return SelectionSummary(
        hasLocal = hasLocal,
        hasLocalOnly = hasLocalOnly,
        hasCloud = hasCloud,
        hasOwnedCloud = hasOwnedCloud,
        hasUnownedCloud = hasUnownedCloud,
    )
}

/**
 * The contiguous media range between two items in visual order. Month headers have no ids, so the
 * range never includes them and never depends on raw `LazyList` indices.
 */
fun selectionRange(
    layout: TimelineLayoutIndex,
    anchorId: String,
    targetId: String,
): Set<String> {
    val ids = layout.orderedMediaIds
    val from = ids.indexOf(anchorId)
    val to = ids.indexOf(targetId)
    if (from < 0 || to < 0) return emptySet()
    return ids.subList(minOf(from, to), maxOf(from, to) + 1).toSet()
}

/**
 * Multi-selection state shared by the timeline and device folder grids. Toggling an id never
 * touches the grid layout, so it cannot re-run `CalculateTimelineLayoutUseCase`.
 */
class MediaSelectionController {

    private val _state = MutableStateFlow(MediaSelectionState())
    val state: StateFlow<MediaSelectionState> = _state.asStateFlow()

    private var selected: PersistentSet<String> = persistentSetOf()
    private var anchorId: String? = null
    private var dragBase: PersistentSet<String> = persistentSetOf()

    fun toggle(mediaId: String) {
        val next = if (mediaId in selected) selected.remove(mediaId) else selected.add(mediaId)
        selected = next
        anchorId = if (next.isEmpty()) null else mediaId
        dragBase = next
        _state.value = MediaSelectionState(next)
    }

    /**
     * Long press: anchors a drag at [mediaId], keeping any previous selection as the base so the
     * range can be re-drawn (extended and shrunk) without accumulating old drag positions.
     */
    fun start(mediaId: String) {
        anchorId = mediaId
        dragBase = selected
        val next = dragBase.add(mediaId)
        selected = next
        _state.value = MediaSelectionState(next)
    }

    /** Drag continuation: exactly the anchor..[mediaId] range on top of the pre-drag selection. */
    fun extendTo(mediaId: String, layout: TimelineLayoutIndex) {
        val anchor = anchorId ?: return
        val range = selectionRange(layout, anchor, mediaId)
        if (range.isEmpty()) return
        val next = dragBase.addAll(range)
        selected = next
        _state.value = MediaSelectionState(next)
    }

    fun selectAll(layout: TimelineLayoutIndex) {
        val ids = layout.orderedMediaIds
        if (ids.isEmpty()) return
        anchorId = ids.first()
        val next = ids.toPersistentSet()
        dragBase = next
        selected = next
        _state.value = MediaSelectionState(next)
    }

    fun clear() {
        anchorId = null
        dragBase = persistentSetOf()
        selected = persistentSetOf()
        _state.value = MediaSelectionState()
    }

    /** Drops ids that left the grid (deleted, filtered, or synced away). */
    fun pruneTo(validIds: Collection<String>) {
        if (selected.isEmpty()) return
        val validSet = validIds as? Set<String> ?: validIds.toHashSet()
        val kept = selected.filter { it in validSet }.toPersistentSet()
        if (kept.size == selected.size) return
        selected = kept
        dragBase = dragBase.filter { it in kept }.toPersistentSet()
        if (anchorId !in kept) anchorId = null
        _state.value = MediaSelectionState(kept)
    }
}
