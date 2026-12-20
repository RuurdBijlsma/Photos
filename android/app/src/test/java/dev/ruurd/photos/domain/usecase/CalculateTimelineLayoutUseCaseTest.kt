package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.model.MonthHeaderUiItem
import dev.ruurd.photos.domain.model.TimelineGridScale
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
        isMotionPhoto: Boolean = false,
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
        isMotionPhoto = isMotionPhoto,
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
    fun `motion photo flag reaches the grid item`() {
        val layout = useCase(
            listOf(
                media("motion", 202610, isMotionPhoto = true),
                media("static", 202610, isMotionPhoto = false),
            ),
            params,
        )
        val items = layout.rows.filterIsInstance<TimelineRowUiItem>().single().items

        assertTrue(items.first { it.id == "motion" }.isMotionPhoto)
        assertFalse(items.first { it.id == "static" }.isMotionPhoto)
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

    @Test
    fun `square scales pick column counts for phone and tablet widths`() {
        // 360.dp phone: 5 small columns, 3 normal columns.
        assertEquals(5, CalculateTimelineLayoutUseCase.squareColumnCount(360f, TimelineGridScale.SMALL_SQUARES))
        assertEquals(3, CalculateTimelineLayoutUseCase.squareColumnCount(360f, TimelineGridScale.NORMAL_SQUARES))
        // A 1200.dp window scales up instead of staying at the phone minimum.
        assertEquals(15, CalculateTimelineLayoutUseCase.squareColumnCount(1200f, TimelineGridScale.SMALL_SQUARES))
        assertEquals(10, CalculateTimelineLayoutUseCase.squareColumnCount(1200f, TimelineGridScale.NORMAL_SQUARES))
    }

    @Test
    fun `small squares chunk rows into flush columns with leftover pixels on the last tiles`() {
        val squareParams = params.copy(gridScale = TimelineGridScale.SMALL_SQUARES)
        // Ratios are ignored: square tiles never justify.
        val layout = useCase((1..5).map { media("s$it", 202610, ratio = 3f) }, squareParams)
        val row = layout.rows.filterIsInstance<TimelineRowUiItem>().single()

        assertEquals(TimelineGridScale.SMALL_SQUARES, layout.gridScale)
        assertEquals(5, row.items.size)
        val widths = row.items.map { (it.widthDp * density).roundToInt() }
        // 1080 = 5 * 211 + 4 * 6 px gap leaves 1 px, handed to the last tile.
        assertEquals(listOf(211, 211, 211, 211, 212), widths)
        assertEquals(containerWidthPx, widths.sum() + 4 * (CalculateTimelineLayoutUseCase.ITEM_GAP_DP * density).roundToInt())
        // Row height equals the tile width, so the tiles stay square.
        assertEquals(widths.first() / density.toFloat(), row.heightDp, 0.01f)
    }

    @Test
    fun `tablet square rows spread the leftover pixels over the last tiles`() {
        val tabletDensity = 2f
        val tabletWidthPx = 2400
        val tabletParams = TimelineLayoutParams(
            containerWidthPx = tabletWidthPx,
            density = tabletDensity,
            gridScale = TimelineGridScale.SMALL_SQUARES,
        )
        val layout = useCase((1..15).map { media("s$it", 202610) }, tabletParams)
        val row = layout.rows.filterIsInstance<TimelineRowUiItem>().single()
        val widths = row.items.map { (it.widthDp * tabletDensity).roundToInt() }

        assertEquals(15, widths.size)
        // 2400 - 15 * 156 - 14 * 4 px gap = 4 leftover pixels.
        assertEquals(List(11) { 156 } + List(4) { 157 }, widths)
    }

    @Test
    fun `incomplete final square row stays square and does not stretch`() {
        val squareParams = params.copy(gridScale = TimelineGridScale.SMALL_SQUARES)
        val layout = useCase((1..7).map { media("s$it", 202610) }, squareParams)
        val rows = layout.rows.filterIsInstance<TimelineRowUiItem>()

        assertEquals(2, rows.size)
        assertEquals(5, rows[0].items.size)
        assertEquals(2, rows[1].items.size)
        assertTrue(rows[1].isLastOfSection)
        assertEquals(rows[0].heightDp, rows[1].heightDp, 0.01f)
        assertEquals(
            listOf(211, 211),
            rows[1].items.map { (it.widthDp * density).roundToInt() },
        )
    }

    @Test
    fun `square rows step the thumbnail ladder down to 240 and 360 px`() {
        val small = useCase(
            (1..5).map { media("s$it", 202610) },
            params.copy(gridScale = TimelineGridScale.SMALL_SQUARES),
        )
        assertEquals(240, small.rows.filterIsInstance<TimelineRowUiItem>().single().thumbnailTargetHeightPx)

        val normal = useCase(
            (1..3).map { media("n$it", 202610) },
            params.copy(gridScale = TimelineGridScale.NORMAL_SQUARES),
        )
        assertEquals(360, normal.rows.filterIsInstance<TimelineRowUiItem>().single().thumbnailTargetHeightPx)
    }

    @Test
    fun `stepped month end notches the penultimate row`() {
        // Two flush rows of two squares, then a narrower final row.
        val squareMode = useCase(
            (1..7).map { media("s$it", 202610) },
            params.copy(gridScale = TimelineGridScale.SMALL_SQUARES),
        )
        val squareRows = squareMode.rows.filterIsInstance<TimelineRowUiItem>()
        assertTrue(squareRows[0].hasSteppedBottomEnd)
        assertFalse(squareRows[1].hasSteppedBottomEnd)

        // Justified: two squares fill the row, one left over ends 540 px short.
        val justified = useCase((1..3).map { square("j$it", 202610) }, params)
        val justifiedRows = justified.rows.filterIsInstance<TimelineRowUiItem>()
        assertTrue(justifiedRows[0].hasSteppedBottomEnd)
        assertFalse(justifiedRows[1].hasSteppedBottomEnd)

        // No step when the last row is flush, so nothing is notched.
        val flush = useCase((1..4).map { square("f$it", 202610) }, params)
        assertFalse(flush.rows.filterIsInstance<TimelineRowUiItem>().any { it.hasSteppedBottomEnd })
    }

    @Test
    fun `justified big rows use the taller desired height`() {
        assertEquals(180f, CalculateTimelineLayoutUseCase.desiredRowHeightDp(360f, TimelineGridScale.JUSTIFIED_SMALL))
        assertEquals(240f, CalculateTimelineLayoutUseCase.desiredRowHeightDp(800f, TimelineGridScale.JUSTIFIED_SMALL))
        assertEquals(260f, CalculateTimelineLayoutUseCase.desiredRowHeightDp(360f, TimelineGridScale.JUSTIFIED_BIG))
        assertEquals(340f, CalculateTimelineLayoutUseCase.desiredRowHeightDp(800f, TimelineGridScale.JUSTIFIED_BIG))

        // A single portrait tile is capped at the desired height, so the step is visible directly.
        val bigParams = params.copy(
            gridScale = TimelineGridScale.JUSTIFIED_BIG,
            desiredRowHeightDp = CalculateTimelineLayoutUseCase.desiredRowHeightDp(360f, TimelineGridScale.JUSTIFIED_BIG),
        )
        val single = media("only", 202610, ratio = 0.75f)
        assertEquals(
            260f,
            useCase(listOf(single), bigParams).rows.filterIsInstance<TimelineRowUiItem>().single().heightDp,
            0.01f,
        )
        assertEquals(
            180f,
            useCase(listOf(single), params).rows.filterIsInstance<TimelineRowUiItem>().single().heightDp,
            0.01f,
        )
    }

    @Test
    fun `justified big keeps 9 by 16 portraits at their real aspect ratio`() {
        val portraitRatio = 9f / 16f
        val photos = listOf(
            media("cube", 202612, ratio = 16f / 9f),
            media("fries", 202612, ratio = 16f / 9f),
            media("door", 202612, ratio = portraitRatio),
            media("tree", 202612, ratio = portraitRatio),
            media("birch", 202612, ratio = portraitRatio),
            media("bush", 202612, ratio = portraitRatio),
            media("grass", 202612, ratio = 16f / 9f),
        )
        listOf(412f, 448f).forEach { widthDp ->
            val phoneParams = TimelineLayoutParams(
                containerWidthPx = (widthDp * density).roundToInt(),
                density = density,
                desiredRowHeightDp = CalculateTimelineLayoutUseCase.desiredRowHeightDp(
                    widthDp,
                    TimelineGridScale.JUSTIFIED_BIG,
                ),
                gridScale = TimelineGridScale.JUSTIFIED_BIG,
            )
            val rows = useCase(photos, phoneParams).rows.filterIsInstance<TimelineRowUiItem>()
            assertEquals(listOf("cube"), rows[0].items.map { it.id })
            assertEquals(listOf("fries"), rows[1].items.map { it.id })
            assertEquals(listOf("door", "tree", "birch"), rows[2].items.map { it.id })
            assertEquals(listOf("bush", "grass"), rows[3].items.map { it.id })

            // Tiles are never cropped, so each tile's box aspect matches its media ratio.
            rows.forEach { row ->
                row.items.forEach { tile ->
                    val item = photos.first { it.id == tile.id }
                    val tileHeightPx = row.heightDp * density
                    assertEquals(item.ratio, tile.widthDp * density / tileHeightPx, 0.01f)
                }
            }
        }
    }

    @Test
    fun `justified big keeps consecutive 4 by 3 landscapes on separate rows`() {
        val widthDp = 412f
        val phoneParams = TimelineLayoutParams(
            containerWidthPx = (widthDp * density).roundToInt(),
            density = density,
            desiredRowHeightDp = CalculateTimelineLayoutUseCase.desiredRowHeightDp(
                widthDp,
                TimelineGridScale.JUSTIFIED_BIG,
            ),
            gridScale = TimelineGridScale.JUSTIFIED_BIG,
        )
        val rows = useCase(
            listOf(
                media("a", 202612, ratio = 4f / 3f),
                media("b", 202612, ratio = 4f / 3f),
            ),
            phoneParams,
        ).rows.filterIsInstance<TimelineRowUiItem>()

        assertEquals(2, rows.size)
        assertEquals(listOf("a"), rows[0].items.map { it.id })
        assertEquals(listOf("b"), rows[1].items.map { it.id })
    }
}
