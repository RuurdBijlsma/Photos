package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.model.MonthHeaderUiItem
import dev.ruurd.photos.domain.model.TimelineGridItemUiModel
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.TimelineListItem
import dev.ruurd.photos.domain.model.TimelineRowUiItem
import dev.ruurd.photos.domain.model.TimelineYearMark
import dev.ruurd.photos.domain.model.VideoPlaybackPolicy
import dev.ruurd.photos.domain.model.wallClockEpochMillis
import dev.ruurd.photos.domain.model.wallClockLocalDateTime
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import java.time.LocalDate
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/** Everything that can change the justified row geometry, in raw pixels so snapping is exact. */
data class TimelineLayoutParams(
    val containerWidthPx: Int,
    val density: Float,
    val desiredRowHeightDp: Float = DEFAULT_ROW_HEIGHT_DP,
    val groupingMode: TimelineGroupingMode = TimelineGroupingMode.BY_MONTH,
    val gridScale: TimelineGridScale = TimelineGridScale.JUSTIFIED_SMALL,
) {
    companion object {
        const val DEFAULT_ROW_HEIGHT_DP = 180f
    }
}

/**
 * Partitions an ordered media list into justified horizontal rows (the same linear partition the
 * web timeline uses): accumulate items until a row would exceed the container width, then scale
 * that row down so it ends flush. Runs on `Dispatchers.Default`; the result is fully precomputed
 * for Compose.
 */
class CalculateTimelineLayoutUseCase(
    private val maxThumbnailHeightPx: Int = DEFAULT_MAX_THUMBNAIL_PX,
    private val currentYearProvider: () -> Int = { LocalDate.now().year },
    private val todayProvider: () -> LocalDate = { LocalDate.now() },
) {

    operator fun invoke(
        media: List<TimelineMediaProjection>,
        params: TimelineLayoutParams,
    ): TimelineLayoutIndex {
        if (media.isEmpty() || params.containerWidthPx <= 0) {
            return TimelineLayoutIndex(
                groupingMode = params.groupingMode,
                gridScale = params.gridScale,
            )
        }

        val density = params.density.takeIf { it > 0f } ?: 1f
        val containerWidthPx = params.containerWidthPx
        val gapPx = (ITEM_GAP_DP * density).roundToInt()
        val headerHeightPx = (HEADER_HEIGHT_DP * density).roundToInt()
        val desiredHeightPx = (params.desiredRowHeightDp * density).roundToInt().coerceAtLeast(1)
        val currentYear = currentYearProvider()
        val today = todayProvider()
        val isByMonth = params.groupingMode == TimelineGroupingMode.BY_MONTH
        val gridScale = params.gridScale
        val squareColumns = if (gridScale.isSquares) {
            squareColumnCount(containerWidthPx / density, gridScale)
        } else {
            0
        }
        val squareTilePx = if (squareColumns > 0) {
            ((containerWidthPx - (squareColumns - 1) * gapPx) / squareColumns).coerceAtLeast(1)
        } else {
            0
        }
        val cornerRadiusPx = (SECTION_CORNER_RADIUS_DP * density).roundToInt()

        val items = ArrayList<TimelineListItem>(media.size + 16)
        val monthOffsets = HashMap<Int, Int>()
        val monthLabels = HashMap<Int, String>()
        val itemOffsets = HashMap<String, Int>(media.size)
        val yearStarts = LinkedHashMap<Int, Int>()
        var offsetPx = 0

        val rowMedia = ArrayList<TimelineMediaProjection>()
        var rowWidthPx = 0f

        // Last row of the section being partitioned, so a stepped month end can notch its corner.
        var sectionLastRowIndex = -1
        var sectionLastRowWidthPx = 0
        var sectionLastRowIsFull = false

        // Consecutive rows are almost always on the same day, so both the label and the date are
        // computed once per day instead of once per row.
        var lastDateKey = Long.MIN_VALUE
        var lastDateLabel = ""

        fun dateLabelOf(item: TimelineMediaProjection): String {
            if (!isByMonth || item.sortTimestamp <= 0L) return ""
            val key = wallClockEpochMillis(item.sortTimestamp, item.timezoneOffsetMinutes)
                .floorDiv(DAY_MS)
            if (key != lastDateKey) {
                lastDateKey = key
                lastDateLabel = formatDateLabel(item, today, currentYear)
            }
            return lastDateLabel
        }

        fun finishRow(firstOfSection: Boolean, lastOfSection: Boolean, flushToWidth: Boolean) {
            if (rowMedia.isEmpty()) return
            val gapsPx = (rowMedia.size - 1) * gapPx
            val heightPx: Int
            val widths: IntArray
            val isFlush: Boolean
            if (squareColumns > 0) {
                isFlush = rowMedia.size == squareColumns
                heightPx = squareTilePx
                widths = IntArray(rowMedia.size) { squareTilePx }
                if (isFlush) {
                    // Rounding leaves 0..columns-1 px; spread them as +1 px over the last tiles so
                    // no single tile gets visibly stretched.
                    val leftover = containerWidthPx - squareTilePx * squareColumns - gapsPx
                    for (index in squareColumns - leftover..widths.lastIndex) widths[index] += 1
                }
            } else {
                val availableWidth = (containerWidthPx - gapsPx).coerceAtLeast(1).toFloat()
                val rawMultiplier = availableWidth / rowWidthPx
                isFlush = flushToWidth || rawMultiplier <= MAX_SIZE_MULTIPLIER
                val multiplier = when {
                    flushToWidth -> min(rawMultiplier, MAX_SIZE_MULTIPLIER)

                    rawMultiplier <= MAX_SIZE_MULTIPLIER -> rawMultiplier

                    // A section that ends on an incomplete row must not stretch into giant blocks.
                    else -> 1f
                }
                heightPx = (desiredHeightPx * multiplier).roundToInt().coerceAtLeast(1)
                widths = IntArray(rowMedia.size) { index ->
                    (effectiveRatioOf(rowMedia[index], gridScale) * heightPx)
                        .roundToInt()
                        .coerceAtLeast(1)
                }
                if (isFlush) {
                    // Rounding leaves a few px; hand them to the last tile so the row ends flush.
                    val leftover = containerWidthPx - widths.sum() - gapsPx
                    val last = widths.lastIndex
                    if (leftover != 0 && widths[last] + leftover > 0) widths[last] += leftover
                }
            }

            val renderedWidthPx = widths.sum() + gapsPx
            if (lastOfSection &&
                sectionLastRowIsFull &&
                renderedWidthPx <= sectionLastRowWidthPx - cornerRadiusPx
            ) {
                // The month ends on a narrower row, so the row above it sticks out to the right.
                val previous = items[sectionLastRowIndex] as? TimelineRowUiItem
                if (previous != null) {
                    items[sectionLastRowIndex] = previous.copy(hasSteppedBottomEnd = true)
                }
            }

            val firstItem = rowMedia.first()
            val uiItems = rowMedia.mapIndexed { index, item ->
                item.toGridItem(widthDp = widths[index] / density)
            }.toPersistentList()

            rowMedia.forEach { item -> itemOffsets[item.id] = items.size }
            sectionLastRowIndex = items.size
            sectionLastRowWidthPx = renderedWidthPx
            sectionLastRowIsFull = isFlush
            items.add(
                TimelineRowUiItem(
                    id = "row_${firstItem.id}",
                    yearMonth = firstItem.yearMonth,
                    heightDp = heightPx / density,
                    items = uiItems,
                    isFirstOfSection = firstOfSection,
                    isLastOfSection = lastOfSection,
                    thumbnailTargetHeightPx = thumbnailHeightFor(heightPx),
                    dateLabel = dateLabelOf(firstItem),
                    estimatedOffsetTopDp = offsetPx / density,
                ),
            )

            offsetPx += heightPx
            if (!lastOfSection) offsetPx += gapPx
            rowMedia.clear()
            rowWidthPx = 0f
        }

        fun partitionRun(startIndex: Int, endIndex: Int) {
            sectionLastRowIndex = -1
            sectionLastRowWidthPx = 0
            sectionLastRowIsFull = false
            if (squareColumns > 0) {
                var rowStart = startIndex
                var firstOfSection = true
                while (rowStart < endIndex) {
                    val rowEnd = min(rowStart + squareColumns, endIndex)
                    for (index in rowStart until rowEnd) rowMedia.add(media[index])
                    finishRow(
                        firstOfSection = firstOfSection,
                        lastOfSection = rowEnd == endIndex,
                        flushToWidth = rowEnd - rowStart == squareColumns,
                    )
                    firstOfSection = false
                    rowStart = rowEnd
                }
                return
            }
            var firstOfSection = true
            for (index in startIndex until endIndex) {
                val item = media[index]
                val itemWidthPx = effectiveRatioOf(item, gridScale) * desiredHeightPx
                if (gridScale == TimelineGridScale.JUSTIFIED_BIG && rowMedia.isNotEmpty()) {
                    val prevGapsPx = (rowMedia.size - 1) * gapPx
                    val newWidthPx = rowWidthPx + itemWidthPx
                    val newGapsPx = rowMedia.size * gapPx
                    if (newWidthPx + newGapsPx > containerWidthPx) {
                        val availableBefore = (containerWidthPx - prevGapsPx).coerceAtLeast(1).toFloat()
                        val scaleBefore = availableBefore / rowWidthPx
                        val availableAfter = (containerWidthPx - newGapsPx).coerceAtLeast(1).toFloat()
                        val scaleAfter = availableAfter / newWidthPx
                        // In big mode, keep portrait pairs from collapsing into 3-4 skinny tiles when
                        // closing the row before `item` stays closer to the desired height.
                        if (scaleBefore <= MAX_SIZE_MULTIPLIER && scaleBefore < 1f / scaleAfter) {
                            finishRow(
                                firstOfSection = firstOfSection,
                                lastOfSection = false,
                                flushToWidth = true,
                            )
                            firstOfSection = false
                        }
                    }
                }
                rowMedia.add(item)
                rowWidthPx += itemWidthPx
                val gapsPx = (rowMedia.size - 1) * gapPx
                if (rowWidthPx + gapsPx > containerWidthPx) {
                    finishRow(
                        firstOfSection = firstOfSection,
                        lastOfSection = index == endIndex - 1,
                        flushToWidth = true,
                    )
                    firstOfSection = false
                }
            }
            finishRow(firstOfSection = firstOfSection, lastOfSection = true, flushToWidth = false)
        }

        if (isByMonth) {
            // The query is ordered by year_month DESC, so months are consecutive runs; grouping
            // with `groupBy` would allocate a map plus a list per month for the whole library.
            var monthStart = 0
            while (monthStart < media.size) {
                val yearMonth = media[monthStart].yearMonth
                var monthEnd = monthStart + 1
                while (monthEnd < media.size && media[monthEnd].yearMonth == yearMonth) monthEnd++

                val headerId = if (yearMonth in monthOffsets) {
                    "header_${yearMonth}_$monthStart"
                } else {
                    "header_$yearMonth"
                }
                yearStarts.putIfAbsent(yearMonth / 100, offsetPx)
                monthOffsets.putIfAbsent(yearMonth, items.size)
                monthLabels.putIfAbsent(yearMonth, shortMonthLabel(yearMonth))
                items.add(
                    MonthHeaderUiItem(
                        id = headerId,
                        yearMonth = yearMonth,
                        title = monthTitle(yearMonth),
                        yearLabel = (yearMonth / 100).takeIf { it != currentYear }?.toString(),
                        estimatedOffsetTopDp = offsetPx / density,
                    ),
                )
                offsetPx += headerHeightPx
                partitionRun(monthStart, monthEnd)
                monthStart = monthEnd
            }
        } else {
            partitionRun(0, media.size)
        }

        val totalHeightPx = offsetPx
        val yearFractions = if (isByMonth) {
            yearStarts.map { (year, startPx) ->
                TimelineYearMark(
                    year = year,
                    fraction = if (totalHeightPx > 0) startPx.toFloat() / totalHeightPx else 0f,
                )
            }.toPersistentList()
        } else {
            persistentListOf()
        }

        return TimelineLayoutIndex(
            rows = items.toPersistentList(),
            totalHeightDp = totalHeightPx / density,
            headerHeightDp = if (isByMonth) HEADER_HEIGHT_DP else 0f,
            monthOffsets = monthOffsets,
            monthLabels = monthLabels,
            itemOffsets = itemOffsets,
            yearFractions = yearFractions,
            groupingMode = params.groupingMode,
            gridScale = gridScale,
        )
    }

    /** Smallest ladder step that is still larger than the rendered row height, capped for decode cost. */
    private fun thumbnailHeightFor(rowHeightPx: Int): Int {
        val target = min(rowHeightPx, maxThumbnailHeightPx)
        return THUMBNAIL_LADDER_PX.firstOrNull { it > target }?.coerceAtMost(maxThumbnailHeightPx)
            ?: maxThumbnailHeightPx
    }

    private fun TimelineMediaProjection.toGridItem(widthDp: Float) = TimelineGridItemUiModel(
        id = id,
        localContentUri = localContentUri,
        cloudId = cloudId,
        isVideo = isVideo,
        durationLabel = if (isVideo) {
            durationMs?.let { VideoPlaybackPolicy.formatVideoTime(it.toLong()) }
        } else {
            null
        },
        hasThumbnails = hasThumbnails,
        widthDp = widthDp,
        syncStatus = syncStatus,
    )

    private fun formatDateLabel(
        item: TimelineMediaProjection,
        today: LocalDate,
        currentYear: Int,
    ): String {
        if (item.sortTimestamp <= 0L) return ""
        val localDate = wallClockLocalDateTime(item.sortTimestamp, item.timezoneOffsetMinutes).toLocalDate()

        return when {
            localDate == today -> "Today"
            localDate == today.minusDays(1) -> "Yesterday"
            localDate.year == currentYear -> localDate.format(CURRENT_YEAR_DATE_FORMATTER)
            else -> localDate.format(OTHER_YEAR_DATE_FORMATTER)
        }
    }

    private fun monthTitle(yearMonth: Int): String = monthOf(yearMonth)?.getDisplayName(TextStyle.FULL, Locale.getDefault()).orEmpty()

    private fun shortMonthLabel(yearMonth: Int): String {
        val month = monthOf(yearMonth) ?: return ""
        return "${month.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${yearMonth / 100}"
    }

    private fun monthOf(yearMonth: Int): Month? {
        val month = yearMonth % 100
        return if (yearMonth / 100 > 0 && month in 1..12) Month.of(month) else null
    }

    companion object {
        const val ITEM_GAP_DP = 2f
        const val HEADER_HEIGHT_DP = 64f
        const val MAX_SIZE_MULTIPLIER = 1.5f
        const val DEFAULT_MAX_THUMBNAIL_PX = 720
        val THUMBNAIL_LADDER_PX = intArrayOf(144, 240, 360, 480, 720, 1080, 1440)

        private val CURRENT_YEAR_DATE_FORMATTER =
            DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)
        private val OTHER_YEAR_DATE_FORMATTER =
            DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.ENGLISH)

        private const val DAY_MS = 86_400_000L

        private const val ROW_HEIGHT_PHONE_DP = 180f
        private const val ROW_HEIGHT_WIDE_DP = 240f
        private const val ROW_HEIGHT_BIG_PHONE_DP = 260f
        private const val ROW_HEIGHT_BIG_WIDE_DP = 340f
        private const val WIDE_WIDTH_DP = 600f

        /** Matches `PhotosRadii.Card`; also the minimum step that justifies notching a corner. */
        const val SECTION_CORNER_RADIUS_DP = 24f

        /** Portrait ratio floor in big justified mode so 9:16 items pair 2-across like Google Photos. */
        private const val BIG_MIN_RATIO = 0.75f

        private const val SMALL_SQUARE_TARGET_DP = 76f
        private const val NORMAL_SQUARE_TARGET_DP = 118f
        private const val SMALL_SQUARE_MIN_COLUMNS = 5
        private const val NORMAL_SQUARE_MIN_COLUMNS = 3

        /**
         * Taller rows once the window is tablet/landscape wide, mirroring the web timeline. Square
         * modes derive their tile size from [squareColumnCount] instead.
         */
        fun desiredRowHeightDp(
            widthDp: Float,
            gridScale: TimelineGridScale = TimelineGridScale.JUSTIFIED_SMALL,
        ): Float = when (gridScale) {
            TimelineGridScale.JUSTIFIED_SMALL -> if (widthDp >= WIDE_WIDTH_DP) ROW_HEIGHT_WIDE_DP else ROW_HEIGHT_PHONE_DP

            TimelineGridScale.JUSTIFIED_BIG -> if (widthDp >= WIDE_WIDTH_DP) ROW_HEIGHT_BIG_WIDE_DP else ROW_HEIGHT_BIG_PHONE_DP

            TimelineGridScale.SMALL_SQUARES, TimelineGridScale.NORMAL_SQUARES -> {
                val columns = squareColumnCount(widthDp, gridScale)
                ((widthDp - (columns - 1) * ITEM_GAP_DP) / columns).coerceAtLeast(1f)
            }
        }

        /** Columns for a 1:1 grid: as many as the target tile width allows, with a phone minimum. */
        fun squareColumnCount(widthDp: Float, gridScale: TimelineGridScale): Int = when (gridScale) {
            TimelineGridScale.SMALL_SQUARES -> maxOf((widthDp / SMALL_SQUARE_TARGET_DP).toInt(), SMALL_SQUARE_MIN_COLUMNS)
            TimelineGridScale.NORMAL_SQUARES -> maxOf((widthDp / NORMAL_SQUARE_TARGET_DP).toInt(), NORMAL_SQUARE_MIN_COLUMNS)
            else -> 0
        }

        fun ratioOf(item: TimelineMediaProjection): Float = if (item.ratio.isFinite() && item.ratio > 0f) item.ratio else 1f

        fun effectiveRatioOf(
            item: TimelineMediaProjection,
            gridScale: TimelineGridScale,
        ): Float {
            val raw = ratioOf(item)
            return if (gridScale == TimelineGridScale.JUSTIFIED_BIG) {
                raw.coerceAtLeast(BIG_MIN_RATIO)
            } else {
                raw
            }
        }
    }
}
