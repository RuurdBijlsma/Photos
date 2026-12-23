package dev.ruurd.photos.core.common

import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.domain.usecase.TimelineLayoutParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSelectionControllerTest {

    private val layoutUseCase = CalculateTimelineLayoutUseCase(currentYearProvider = { 2026 })

    private fun projection(
        id: String,
        yearMonth: Int,
        syncStatus: SyncStatus,
        cloudId: String? = if (syncStatus == SyncStatus.LOCAL_ONLY) null else "c_$id",
        localUri: String? = if (syncStatus == SyncStatus.CLOUD_ONLY) null else "content://media/$id",
    ) = TimelineMediaProjection(
        id = id,
        cloudId = cloudId,
        localContentUri = localUri,
        yearMonth = yearMonth,
        ratio = 1f,
        isVideo = false,
        durationMs = null,
        hasThumbnails = syncStatus != SyncStatus.LOCAL_ONLY,
        syncStatus = syncStatus,
    )

    private fun buildLayout(): TimelineLayoutIndex {
        val items = listOf(
            projection("m1", 202611, SyncStatus.LOCAL_ONLY),
            projection("m2", 202611, SyncStatus.SYNCED),
            projection("m3", 202610, SyncStatus.CLOUD_ONLY),
            projection("m4", 202610, SyncStatus.LOCAL_ONLY),
        )
        return layoutUseCase(
            media = items,
            params = TimelineLayoutParams(containerWidthPx = 1080, density = 3f),
        )
    }

    @Test
    fun `toggle enters and exits selection mode`() {
        val controller = MediaSelectionController()
        assertFalse(controller.state.value.isSelectionMode)

        controller.toggle("m1")
        assertTrue(controller.state.value.isSelectionMode)
        assertEquals(setOf("m1"), controller.state.value.selectedIds)

        controller.toggle("m2")
        assertEquals(setOf("m1", "m2"), controller.state.value.selectedIds)

        controller.toggle("m1")
        controller.toggle("m2")
        assertFalse(controller.state.value.isSelectionMode)
        assertTrue(controller.state.value.selectedIds.isEmpty())
    }

    @Test
    fun `drag range crosses month headers and shrinks cleanly without losing base selection`() {
        val layout = buildLayout()
        val controller = MediaSelectionController()

        controller.toggle("m1")
        controller.start("m2")
        controller.extendTo("m4", layout)
        assertEquals(setOf("m1", "m2", "m3", "m4"), controller.state.value.selectedIds)

        // Dragging back up shrinks the active range back to m2..m3 while keeping pre-drag m1.
        controller.extendTo("m3", layout)
        assertEquals(setOf("m1", "m2", "m3"), controller.state.value.selectedIds)

        // Same-row and reverse-direction ranges stay symmetric across month boundaries.
        assertEquals(setOf("m2", "m3", "m4"), selectionRange(layout, anchorId = "m4", targetId = "m2"))
        assertEquals(setOf("m1", "m2"), selectionRange(layout, anchorId = "m2", targetId = "m1"))
        assertEquals(setOf("m3"), selectionRange(layout, anchorId = "m3", targetId = "m3"))
    }

    @Test
    fun `selectAll, pruneTo, and clear update selection state`() {
        val layout = buildLayout()
        val controller = MediaSelectionController()

        controller.selectAll(layout)
        assertEquals(setOf("m1", "m2", "m3", "m4"), controller.state.value.selectedIds)

        controller.pruneTo(listOf("m2", "m4"))
        assertEquals(setOf("m2", "m4"), controller.state.value.selectedIds)

        controller.pruneTo(emptyList())
        assertFalse(controller.state.value.isSelectionMode)

        controller.selectAll(layout)
        controller.clear()
        assertFalse(controller.state.value.isSelectionMode)
    }

    @Test
    fun `selectionSummaryOf reflects mixed sync statuses and unowned shared album items`() {
        val layout = buildLayout()

        assertEquals(
            SelectionSummary(hasLocal = true, hasLocalOnly = true, hasCloud = false),
            selectionSummaryOf(layout, setOf("m1")),
        )
        assertEquals(
            SelectionSummary(hasLocal = false, hasLocalOnly = false, hasCloud = true, hasAnalyzedCloud = true),
            selectionSummaryOf(layout, setOf("m3")),
        )
        assertEquals(
            SelectionSummary(
                hasLocal = false,
                hasLocalOnly = false,
                hasCloud = true,
                hasOwnedCloud = false,
                hasUnownedCloud = true,
            ),
            selectionSummaryOf(layout, setOf("m3"), unownedIds = setOf("m3")),
        )
        assertEquals(
            SelectionSummary(hasLocal = true, hasLocalOnly = false, hasCloud = true, hasAnalyzedCloud = true),
            selectionSummaryOf(layout, setOf("m2")),
        )
        assertEquals(
            SelectionSummary(
                hasLocal = true,
                hasLocalOnly = true,
                hasCloud = true,
                hasOwnedCloud = true,
                hasUnownedCloud = true,
                hasAnalyzedCloud = true,
            ),
            selectionSummaryOf(layout, setOf("m1", "m2", "m3"), unownedIds = setOf("m3")),
        )
    }
}
