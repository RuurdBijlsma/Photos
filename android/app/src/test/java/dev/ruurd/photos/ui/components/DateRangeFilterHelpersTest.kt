package dev.ruurd.photos.ui.components

import dev.ruurd.photos.domain.model.DateFilterGranularity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

class DateRangeFilterHelpersTest {

    private lateinit var previousLocale: Locale

    @Before
    fun setUp() {
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDown() {
        Locale.setDefault(previousLocale)
    }

    @Test
    fun `buildMonthTimeline returns empty list when input is empty`() {
        assertTrue(DateRangeFilterHelpers.buildMonthTimeline(emptyList()).isEmpty())
    }

    @Test
    fun `buildMonthTimeline fills contiguous gap months between min and max`() {
        val timeline = DateRangeFilterHelpers.buildMonthTimeline(
            listOf(YearMonth.of(2024, 3), YearMonth.of(2024, 1)),
        )
        assertEquals(3, timeline.size)
        assertEquals(MonthTimelineBucket(YearMonth.of(2024, 1), hasMedia = true), timeline[0])
        assertEquals(MonthTimelineBucket(YearMonth.of(2024, 2), hasMedia = false), timeline[1])
        assertEquals(MonthTimelineBucket(YearMonth.of(2024, 3), hasMedia = true), timeline[2])
    }

    @Test
    fun `buildMonthTimeline populates per-month counts and falls back to count keys`() {
        val timeline = DateRangeFilterHelpers.buildMonthTimeline(
            availableMonths = listOf(YearMonth.of(2024, 1), YearMonth.of(2024, 3)),
            monthCounts = mapOf(
                YearMonth.of(2024, 1) to 5,
                YearMonth.of(2024, 3) to 20,
            ),
        )
        assertEquals(
            listOf(
                MonthTimelineBucket(YearMonth.of(2024, 1), hasMedia = true, count = 5),
                MonthTimelineBucket(YearMonth.of(2024, 2), hasMedia = false, count = 0),
                MonthTimelineBucket(YearMonth.of(2024, 3), hasMedia = true, count = 20),
            ),
            timeline,
        )

        val fallback = DateRangeFilterHelpers.buildMonthTimeline(
            availableMonths = emptyList(),
            monthCounts = mapOf(
                YearMonth.of(2024, 1) to 3,
                YearMonth.of(2024, 2) to 0,
                YearMonth.of(2024, 4) to 7,
            ),
        )
        assertEquals(4, fallback.size)
        assertEquals(3, fallback[0].count)
        assertEquals(0, fallback[1].count)
        assertEquals(0, fallback[2].count)
        assertEquals(7, fallback[3].count)
    }

    @Test
    fun `formatBoundMonthLabel formats month and year`() {
        assertEquals("Dec 2000", DateRangeFilterHelpers.formatBoundMonthLabel(YearMonth.of(2000, 12)))
    }

    @Test
    fun `index and yearMonth conversions clamp out of bounds values`() {
        val timeline = DateRangeFilterHelpers.buildMonthTimeline(
            listOf(YearMonth.of(2024, 1), YearMonth.of(2024, 5)),
        )
        assertEquals(0, DateRangeFilterHelpers.yearMonthToIndex(timeline, YearMonth.of(2020, 1)))
        assertEquals(2, DateRangeFilterHelpers.yearMonthToIndex(timeline, YearMonth.of(2024, 3)))
        assertEquals(4, DateRangeFilterHelpers.yearMonthToIndex(timeline, YearMonth.of(2025, 1)))
        assertEquals(YearMonth.of(2024, 1), DateRangeFilterHelpers.indexToYearMonth(timeline, -3))
        assertEquals(YearMonth.of(2024, 5), DateRangeFilterHelpers.indexToYearMonth(timeline, 99))
    }

    @Test
    fun `formatDateRangeLabel handles month, day, open bounds, and same range`() {
        assertNull(DateRangeFilterHelpers.formatDateRangeLabel(null, null))

        assertEquals(
            "May 2024",
            DateRangeFilterHelpers.formatDateRangeLabel(
                startDate = LocalDate.of(2024, 5, 1),
                endDate = LocalDate.of(2024, 5, 31),
                startGranularity = DateFilterGranularity.MONTH,
                endGranularity = DateFilterGranularity.MONTH,
            ),
        )
        assertEquals(
            "May – Aug 2024",
            DateRangeFilterHelpers.formatDateRangeLabel(
                startDate = LocalDate.of(2024, 5, 1),
                endDate = LocalDate.of(2024, 8, 31),
                startGranularity = DateFilterGranularity.MONTH,
                endGranularity = DateFilterGranularity.MONTH,
            ),
        )
        assertEquals(
            "Nov 2023 – Feb 2024",
            DateRangeFilterHelpers.formatDateRangeLabel(
                startDate = LocalDate.of(2023, 11, 1),
                endDate = LocalDate.of(2024, 2, 29),
                startGranularity = DateFilterGranularity.MONTH,
                endGranularity = DateFilterGranularity.MONTH,
            ),
        )
        assertEquals(
            "May 15, 2024",
            DateRangeFilterHelpers.formatDateRangeLabel(
                startDate = LocalDate.of(2024, 5, 15),
                endDate = LocalDate.of(2024, 5, 15),
                startGranularity = DateFilterGranularity.DAY,
                endGranularity = DateFilterGranularity.DAY,
            ),
        )
        assertEquals(
            "From May 15, 2024",
            DateRangeFilterHelpers.formatDateRangeLabel(
                startDate = LocalDate.of(2024, 5, 15),
                endDate = null,
                startGranularity = DateFilterGranularity.DAY,
                endGranularity = DateFilterGranularity.DAY,
            ),
        )
        assertEquals(
            "Until Jun 2024",
            DateRangeFilterHelpers.formatDateRangeLabel(
                startDate = null,
                endDate = LocalDate.of(2024, 6, 30),
                startGranularity = DateFilterGranularity.MONTH,
                endGranularity = DateFilterGranularity.MONTH,
            ),
        )
    }

    @Test
    fun `UTC epoch millis round trip preserves LocalDate`() {
        val date = LocalDate.of(2024, 12, 31)
        val millis = DateRangeFilterHelpers.localDateToUtcEpochMillis(date)
        assertEquals(date, DateRangeFilterHelpers.epochMillisToUtcLocalDate(millis))
    }
}
