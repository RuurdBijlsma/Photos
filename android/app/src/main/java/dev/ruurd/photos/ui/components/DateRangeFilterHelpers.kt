package dev.ruurd.photos.ui.components

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.domain.model.DateFilterGranularity
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@Immutable
data class DateRangeSelection(
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
    val startGranularity: DateFilterGranularity = DateFilterGranularity.MONTH,
    val endGranularity: DateFilterGranularity = DateFilterGranularity.MONTH,
) {
    val isEmpty: Boolean get() = startDate == null && endDate == null
}

@Immutable
data class MonthTimelineBucket(
    val month: YearMonth,
    val hasMedia: Boolean,
    val count: Int = if (hasMedia) 1 else 0,
)

object DateRangeFilterHelpers {
    // Built per call on purpose: caching a locale-derived formatter in a static field would freeze
    // the device locale (lint ConstantLocale). Callers memoize the formatted label with remember.
    private fun monthYearFormatter(): DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy", Locale.getDefault())

    private fun monthOnlyFormatter(): DateTimeFormatter = DateTimeFormatter.ofPattern("MMM", Locale.getDefault())

    private fun dayMonthFormatter(): DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())

    private fun dayMonthYearFormatter(): DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault())

    /**
     * Builds a contiguous list of months from the earliest to latest month in [availableMonths]
     * (falling back to non-zero entries in [monthCounts] when [availableMonths] is empty).
     *
     * When [monthCounts] contains positive values, each bucket carries its real photo count;
     * otherwise buckets fall back to presence (`count = 1`) vs gap (`count = 0`).
     */
    fun buildMonthTimeline(
        availableMonths: List<YearMonth>,
        monthCounts: Map<YearMonth, Int> = emptyMap(),
    ): List<MonthTimelineBucket> {
        val hasCounts = monthCounts.values.any { it > 0 }
        val distinct = availableMonths.toSet()
        val boundsSource = when {
            distinct.isNotEmpty() -> distinct
            hasCounts -> monthCounts.filterValues { it > 0 }.keys
            else -> return emptyList()
        }
        val minMonth = boundsSource.minOrNull() ?: return emptyList()
        val maxMonth = boundsSource.maxOrNull() ?: return emptyList()

        val result = ArrayList<MonthTimelineBucket>()
        var cursor = minMonth
        while (!cursor.isAfter(maxMonth)) {
            val count = if (hasCounts) {
                (monthCounts[cursor] ?: 0).coerceAtLeast(0)
            } else if (cursor in distinct) {
                1
            } else {
                0
            }
            val hasMedia = if (hasCounts) count > 0 else cursor in distinct
            result.add(MonthTimelineBucket(month = cursor, hasMedia = hasMedia, count = count))
            cursor = cursor.plusMonths(1)
        }
        return result
    }

    /** Formats a timeline boundary month like `"Dec 2000"`. */
    fun formatBoundMonthLabel(month: YearMonth): String = month.atDay(1).format(monthYearFormatter())

    /** Clamps and converts a month index into a [YearMonth], or `null` if [timeline] is empty. */
    fun indexToYearMonth(timeline: List<MonthTimelineBucket>, index: Int): YearMonth? {
        if (timeline.isEmpty()) return null
        return timeline[index.coerceIn(0, timeline.lastIndex)].month
    }

    /**
     * Returns the index of [month] in [timeline], clamped to `[0, lastIndex]` when [month] falls
     * outside or inside a gap. Returns `null` only when [timeline] is empty.
     */
    fun yearMonthToIndex(timeline: List<MonthTimelineBucket>, month: YearMonth): Int? {
        if (timeline.isEmpty()) return null
        val first = timeline.first().month
        val last = timeline.last().month
        if (!month.isAfter(first)) return 0
        if (!month.isBefore(last)) return timeline.lastIndex
        val monthsFromStart = (month.year - first.year) * 12 + (month.monthValue - first.monthValue)
        return monthsFromStart.coerceIn(0, timeline.lastIndex)
    }

    /** Formats a selected date range as a compact user-facing label, or `null` when empty. */
    fun formatDateRangeLabel(
        startDate: LocalDate?,
        endDate: LocalDate?,
        startGranularity: DateFilterGranularity = DateFilterGranularity.MONTH,
        endGranularity: DateFilterGranularity = DateFilterGranularity.MONTH,
    ): String? {
        if (startDate == null && endDate == null) return null
        if (startDate != null && endDate == null) {
            return "From ${formatSingleDate(startDate, startGranularity, includeYear = true)}"
        }
        if (startDate == null && endDate != null) {
            return "Until ${formatSingleDate(endDate, endGranularity, includeYear = true)}"
        }

        val start = startDate!!
        val end = endDate!!
        val bothMonth = startGranularity == DateFilterGranularity.MONTH &&
            endGranularity == DateFilterGranularity.MONTH
        val bothDay = startGranularity == DateFilterGranularity.DAY &&
            endGranularity == DateFilterGranularity.DAY

        if (bothMonth && YearMonth.from(start) == YearMonth.from(end)) {
            return start.format(monthYearFormatter())
        }
        if (bothDay && start == end) {
            return start.format(dayMonthYearFormatter())
        }

        val sameYear = start.year == end.year
        val startStr = formatSingleDate(start, startGranularity, includeYear = !sameYear)
        val endStr = formatSingleDate(end, endGranularity, includeYear = true)
        return "$startStr – $endStr"
    }

    fun epochMillisToUtcLocalDate(epochMillis: Long): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(ZoneOffset.UTC).toLocalDate()

    fun localDateToUtcEpochMillis(date: LocalDate): Long = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    private fun formatSingleDate(
        date: LocalDate,
        granularity: DateFilterGranularity,
        includeYear: Boolean,
    ): String = when (granularity) {
        DateFilterGranularity.MONTH -> {
            if (includeYear) date.format(monthYearFormatter()) else date.format(monthOnlyFormatter())
        }

        DateFilterGranularity.DAY -> {
            if (includeYear) date.format(dayMonthYearFormatter()) else date.format(dayMonthFormatter())
        }
    }
}
