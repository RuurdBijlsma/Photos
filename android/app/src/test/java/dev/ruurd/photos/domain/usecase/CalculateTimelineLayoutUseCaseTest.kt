package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.model.MonthHeaderUiItem
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.TimelineRowUiItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.roundToInt

class CalculateTimelineLayoutUseCaseTest {

    private val density = 3f
    private val containerWidthPx = 1080
    private val params = TimelineLayoutParams(containerWidthPx = containerWidthPx, density = density)
    private val useCase = CalculateTimelineLayoutUseCase(
        currentYearProvider = { 2026 },
        todayProvider = { LocalDate.of(2026, 11, 16) },
    )

    private fun media(
        id: String,
        yearMonth: Int,
        ratio: Float = 1f,
        sortTimestamp: Long = 0L,
        timezoneOffsetMinutes: Int = 0,
    ) = TimelineMediaProjection(
        id = id,
        cloudId = null,
        localContentUri = null,
        yearMonth = yearMonth,
        ratio = ratio,
        isVideo = false,
        durationMs = null,
        hasThumbnails = false,
        syncStatus = SyncStatus.LOCAL_ONLY,
        sortTimestamp = sortTimestamp,
        timezoneOffsetMinutes = timezoneOffsetMinutes,
    )

    /** Width/height ratio of square items, so a full row is exactly two tiles. */
    private fun square(id: String, yearMonth: Int) = media(id, yearMonth, 1f)

    @Test
    fun `month header precedes rows and offsets accumulate`() {
        val layout = useCase(listOf(square("a", 202610), square("b", 202610)), params)

        assertEquals(2, layout.rows.size)
        assertTrue(layout.rows[0] is MonthHeaderUiItem)
        assertTrue(layout.rows[1] is TimelineRowUiItem)
        assertEquals(0f, layout.rows[0].estimatedOffsetTopDp, 0.01f)
        assertEquals(layout.headerHeightDp, layout.rows[1].estimatedOffsetTopDp, 0.01f)

        val row = layout.rows[1] as TimelineRowUiItem
        assertEquals(
            row.estimatedOffsetTopDp + row.heightDp,
            layout.totalHeightDp,
            0.01f,
        )
    }

    @Test
    fun `full rows end flush against the container edge`() {
        val layout = useCase((1..10).map { square("square$it", 202610) }, params)
        val rows = layout.rows.filterIsInstance<TimelineRowUiItem>()

        assertEquals(5, rows.size)
        val gapPx = (CalculateTimelineLayoutUseCase.ITEM_GAP_DP * density).roundToInt()
        rows.forEach { row ->
            val tilesPx = row.items.sumOf { (it.widthDp * density).roundToInt() }
            assertEquals(containerWidthPx, tilesPx + (row.items.size - 1) * gapPx)
            assertTrue(row.isFirstOfSection == (row == rows.first()))
        }
        assertTrue(rows.last().isLastOfSection)
    }

    @Test
    fun `trailing row within stretch limit fits container width without gap overflow`() {
        // Two 3:4 portrait items (405 px each at 180.dp * 3 = 540 px) total 816 px with gap (< 1080),
        // so they land in the trailing finishRow call with rawMultiplier ~ 1.33 <= 1.5.
        val layout = useCase(
            listOf(media("p1", 202610, 0.75f), media("p2", 202610, 0.75f)),
            params,
        )
        val row = layout.rows.filterIsInstance<TimelineRowUiItem>().single()
        val gapPx = (CalculateTimelineLayoutUseCase.ITEM_GAP_DP * density).roundToInt()
        val tilesPx = row.items.sumOf { (it.widthDp * density).roundToInt() }

        assertEquals(containerWidthPx, tilesPx + gapPx)
    }

    @Test
    fun `incomplete month row does not stretch beyond the desired height`() {
        // Three squares: a full row of two, then a single tile that must stay at the desired height.
        val layout = useCase((1..3).map { square("square$it", 202610) }, params)
        val rows = layout.rows.filterIsInstance<TimelineRowUiItem>()

        assertEquals(2, rows.size)
        assertEquals(params.desiredRowHeightDp, rows.last().heightDp, 0.01f)
    }

    @Test
    fun `thumbnail ladder follows rendered pixels and honours the cap`() {
        val layout = useCase((1..2).map { square("square$it", 202610) }, params)
        val row = layout.rows.filterIsInstance<TimelineRowUiItem>().single()
        // A 180.dp row is ~537 px at 3x, which needs the 720 ladder step.
        assertEquals(720, row.thumbnailTargetHeightPx)

        val lowRam = CalculateTimelineLayoutUseCase(
            maxThumbnailHeightPx = 480,
            currentYearProvider = { 2026 },
        )
        val capped = lowRam((1..2).map { square("square$it", 202610) }, params)
        assertEquals(
            480,
            capped.rows.filterIsInstance<TimelineRowUiItem>().single().thumbnailTargetHeightPx,
        )
    }

    @Test
    fun `layout index resolves media, offsets, and year marks`() {
        val layout = useCase(
            listOf(square("new1", 202610), square("new2", 202610), square("old1", 202506)),
            params,
        )

        val rowForNew2 = layout.findRowIndexForMedia("new2")
        assertNotNull(rowForNew2)
        assertTrue(layout.rows[rowForNew2!!] is TimelineRowUiItem)

        val oldMonthIndex = layout.monthOffsets[202506]
        assertNotNull(oldMonthIndex)
        assertTrue(layout.rows[oldMonthIndex!!] is MonthHeaderUiItem)

        assertEquals(0, layout.findRowIndexAtOffsetDp(0f))
        assertEquals(layout.rows.lastIndex, layout.findRowIndexAtOffsetDp(layout.totalHeightDp))
        assertTrue(layout.findRowIndexAtOffsetDp(layout.totalHeightDp * 0.5f) in 0..layout.rows.lastIndex)
        assertTrue(layout.yearFractions.isNotEmpty())
        assertEquals(2026, layout.yearAt(0))
        assertNotNull(layout.monthLabelAt(0))
    }

    @Test
    fun `formats row date labels for today, yesterday, current year, and past years`() {
        fun millis(date: LocalDate) = date.atTime(14, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

        val items = listOf(
            media("today", 202611, sortTimestamp = millis(LocalDate.of(2026, 11, 16))),
            media("yesterday", 202611, sortTimestamp = millis(LocalDate.of(2026, 11, 15))),
            media("oct", 202610, sortTimestamp = millis(LocalDate.of(2026, 10, 24))),
            media("old", 201608, sortTimestamp = millis(LocalDate.of(2016, 8, 9))),
        )

        val layout = useCase(items, params)
        val rows = layout.rows.filterIsInstance<TimelineRowUiItem>()

        assertEquals("Today", rows[0].dateLabel)
        // "today" and "yesterday" share the 202611 row when width fits 2 items; check isolated months too
        val singleRowLayout = useCase(
            listOf(
                media("today", 202611, ratio = 3f, sortTimestamp = millis(LocalDate.of(2026, 11, 16))),
                media("yesterday", 202611, ratio = 3f, sortTimestamp = millis(LocalDate.of(2026, 11, 15))),
                media("oct", 202610, ratio = 3f, sortTimestamp = millis(LocalDate.of(2026, 10, 24))),
                media("old", 201608, ratio = 3f, sortTimestamp = millis(LocalDate.of(2016, 8, 9))),
            ),
            params,
        )
        val singleRows = singleRowLayout.rows.filterIsInstance<TimelineRowUiItem>()
        assertEquals("Today", singleRows[0].dateLabel)
        assertEquals("Yesterday", singleRows[1].dateLabel)
        assertEquals("Sat, 24 Oct", singleRows[2].dateLabel)
        assertEquals("Tue, 9 Aug 2016", singleRows[3].dateLabel)
        // Month header resolves the date label of its first row
        assertEquals("Today", singleRowLayout.dateLabelAt(0))
    }

    @Test
    fun `flat mode emits no month headers, preserves order, and marks outer section bounds`() {
        val flatParams = params.copy(groupingMode = TimelineGroupingMode.FLAT)
        val items = listOf(
            square("rel1", 202401),
            square("rel2", 202611),
            square("rel3", 202005),
            square("rel4", 202610),
        )

        val layout = useCase(items, flatParams)
        val rows = layout.rows.filterIsInstance<TimelineRowUiItem>()

        assertEquals(2, layout.rows.size)
        assertEquals(2, rows.size)
        assertEquals(listOf("rel1", "rel2"), rows[0].items.map { it.id })
        assertEquals(listOf("rel3", "rel4"), rows[1].items.map { it.id })
        assertTrue(rows[0].isFirstOfSection)
        assertFalse(rows[0].isLastOfSection)
        assertFalse(rows[1].isFirstOfSection)
        assertTrue(rows[1].isLastOfSection)
        assertEquals(0f, layout.headerHeightDp, 0.01f)
        assertEquals(0, layout.findRowIndexForMedia("rel1"))
        assertEquals(1, layout.findRowIndexForMedia("rel4"))
        assertFalse(layout.supportsDateLabels)
        assertTrue(layout.yearFractions.isEmpty())
        assertTrue(layout.monthOffsets.isEmpty())
        assertNull(layout.yearAt(0))
        assertNull(layout.scrubberLabelAt(0))
        assertNull(layout.dateLabelAt(0))
    }

    @Test
    fun `non-contiguous month runs in BY_MONTH mode keep header ids unique`() {
        val layout = useCase(
            listOf(
                square("a", 200012),
                square("b", 202505),
                square("c", 200012),
            ),
            params,
        )

        val headers = layout.rows.filterIsInstance<MonthHeaderUiItem>()
        assertEquals(3, headers.size)
        assertEquals(headers.size, headers.map { it.id }.distinct().size)
        assertEquals("header_200012", headers[0].id)
        assertEquals(0, layout.monthOffsets[200012])
    }

    @Test
    fun `empty input and zero width produce an empty layout`() {
        assertTrue(useCase(emptyList(), params).isEmpty)
        assertTrue(useCase(listOf(square("a", 202610)), params.copy(containerWidthPx = 0)).isEmpty)
    }
}
