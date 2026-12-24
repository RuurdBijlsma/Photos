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
    val hasAnalyzedCloud: Boolean = false,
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
    var hasAnalyzedCloud = false

    fun recordTile(
        id: String,
        localContentUri: String?,
        syncStatus: SyncStatus,
        cloudId: String?,
        hasThumbnails: Boolean,
    ): Boolean {
        if (localContentUri != null) hasLocal = true
        if (syncStatus == SyncStatus.LOCAL_ONLY) hasLocalOnly = true
        if (cloudId != null) {
            hasCloud = true
            if (id in unownedIds) {
                hasUnownedCloud = true
            } else {
                hasOwnedCloud = true
                if (hasThumbnails) {
                    hasAnalyzedCloud = true
                }
            }
        }
        return hasLocal &&
            hasLocalOnly &&
            hasOwnedCloud &&
            hasAnalyzedCloud &&
            (unownedIds.isEmpty() || hasUnownedCloud)
    }

    if (selectedIds.size <= SUMMARY_LOOKUP_THRESHOLD && layout.itemOffsets.isNotEmpty()) {
        for (id in selectedIds) {
            val rowIndex = layout.itemOffsets[id] ?: continue
            val row = layout.rows.getOrNull(rowIndex) as? TimelineRowUiItem ?: continue
            val tile = row.items.firstOrNull { it.id == id } ?: continue
            if (recordTile(tile.id, tile.localContentUri, tile.syncStatus, tile.cloudId, tile.hasThumbnails)) {
                break
            }
        }
    } else {
        outer@ for (row in layout.rows) {
            if (row !is TimelineRowUiItem) continue
            for (tile in row.items) {
                if (tile.id !in selectedIds) continue
                if (recordTile(tile.id, tile.localContentUri, tile.syncStatus, tile.cloudId, tile.hasThumbnails)) {
                    break@outer
                }
            }
        }
    }
    return SelectionSummary(
        hasLocal = hasLocal,
        hasLocalOnly = hasLocalOnly,
        hasCloud = hasCloud,
        hasOwnedCloud = hasOwnedCloud,
        hasUnownedCloud = hasUnownedCloud,
        hasAnalyzedCloud = hasAnalyzedCloud,
    )
}

/**
 * Extracts eligible owned, analyzed cloud IDs from the current selection in visual order.
 * Call only on user action (e.g. tapping "Find similar") so selection toggles never allocate.
 */
fun selectedAnalyzedCloudIdsOf(
    layout: TimelineLayoutIndex,
    selectedIds: Set<String>,
    unownedIds: Set<String> = emptySet(),
    limit: Int = Int.MAX_VALUE,
): List<String> {
    if (selectedIds.isEmpty() || limit <= 0) return emptyList()
    val result = ArrayList<String>(minOf(selectedIds.size, limit))
    val seen = HashSet<String>(minOf(selectedIds.size, limit))
    outer@ for (row in layout.rows) {
        if (row !is TimelineRowUiItem) continue
        for (tile in row.items) {
            if (tile.id !in selectedIds) continue
            if (tile.id in unownedIds) continue
            if (!tile.hasThumbnails) continue
            val cloudId = tile.cloudId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (seen.add(cloudId)) {
                result.add(cloudId)
                if (result.size >= limit) break@outer
            }
        }
    }
    return result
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
    val anchorRow = layout.itemOffsets[anchorId] ?: return emptySet()
    val targetRow = layout.itemOffsets[targetId] ?: return emptySet()
    val startRow = minOf(anchorRow, targetRow)
    val endRow = maxOf(anchorRow, targetRow)

    if (startRow == endRow) {
        val row = layout.rows.getOrNull(startRow) as? TimelineRowUiItem ?: return emptySet()
        val a = row.items.indexOfFirst { it.id == anchorId }
        val b = row.items.indexOfFirst { it.id == targetId }
        if (a < 0 || b < 0) return emptySet()
        val from = minOf(a, b)
        val to = maxOf(a, b)
        return buildSet(to - from + 1) {
            for (i in from..to) add(row.items[i].id)
        }
    }

    val startId = if (anchorRow < targetRow) anchorId else targetId
    val endId = if (anchorRow < targetRow) targetId else anchorId
    val firstRow = layout.rows.getOrNull(startRow) as? TimelineRowUiItem ?: return emptySet()
    val lastRow = layout.rows.getOrNull(endRow) as? TimelineRowUiItem ?: return emptySet()
    val firstIndex = firstRow.items.indexOfFirst { it.id == startId }
    val lastIndex = lastRow.items.indexOfFirst { it.id == endId }
    if (firstIndex < 0 || lastIndex < 0) return emptySet()

    return buildSet {
        for (i in firstIndex..firstRow.items.lastIndex) add(firstRow.items[i].id)
        for (rowIdx in (startRow + 1) until endRow) {
            val row = layout.rows.getOrNull(rowIdx) as? TimelineRowUiItem ?: continue
            for (tile in row.items) add(tile.id)
        }
        for (i in 0..lastIndex) add(lastRow.items[i].id)
    }
}

private const val SUMMARY_LOOKUP_THRESHOLD = 256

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
