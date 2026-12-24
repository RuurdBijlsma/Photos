package dev.ruurd.photos.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.domain.model.DateFilterGranularity
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList
import java.time.YearMonth
import kotlin.math.roundToInt

/**
 * Reusable date-range picker bottom sheet supporting both month-level presence bars and
 * day-level Material 3 [DateRangePicker]. Shared by Search (Phase 9D) and Map (Phase 10).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateRangeFilterSheet(
    initialSelection: DateRangeSelection,
    availableMonths: ImmutableList<YearMonth>,
    onApply: (DateRangeSelection) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isRangesLoading: Boolean = false,
    onRetryLoadRanges: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeGranularity by remember {
        mutableStateOf(
            when {
                initialSelection.startGranularity == DateFilterGranularity.DAY ||
                    initialSelection.endGranularity == DateFilterGranularity.DAY -> DateFilterGranularity.DAY

                else -> DateFilterGranularity.MONTH
            },
        )
    }

    val monthTimeline = remember(availableMonths) {
        DateRangeFilterHelpers.buildMonthTimeline(availableMonths)
    }

    val initialMonthRange = remember(monthTimeline, initialSelection) {
        if (monthTimeline.isEmpty()) {
            0f..0f
        } else {
            val startIdx = initialSelection.startDate
                ?.let { DateRangeFilterHelpers.yearMonthToIndex(monthTimeline, YearMonth.from(it)) }
                ?: 0
            val endIdx = initialSelection.endDate
                ?.let { DateRangeFilterHelpers.yearMonthToIndex(monthTimeline, YearMonth.from(it)) }
                ?: monthTimeline.lastIndex
            val safeStart = startIdx.coerceIn(0, monthTimeline.lastIndex)
            val safeEnd = endIdx.coerceIn(safeStart, monthTimeline.lastIndex)
            safeStart.toFloat()..safeEnd.toFloat()
        }
    }
    var monthRange by remember(monthTimeline) { mutableStateOf(initialMonthRange) }

    val dayPickerState = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initialSelection.startDate
            ?.let(DateRangeFilterHelpers::localDateToUtcEpochMillis),
        initialSelectedEndDateMillis = initialSelection.endDate
            ?.let(DateRangeFilterHelpers::localDateToUtcEpochMillis),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = PhotosRadii.Sheet, topEnd = PhotosRadii.Sheet),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Date range",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = activeGranularity == DateFilterGranularity.MONTH,
                        onClick = { activeGranularity = DateFilterGranularity.MONTH },
                        label = { Text("Month") },
                    )
                    FilterChip(
                        selected = activeGranularity == DateFilterGranularity.DAY,
                        onClick = { activeGranularity = DateFilterGranularity.DAY },
                        label = { Text("Day") },
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            when (activeGranularity) {
                DateFilterGranularity.MONTH -> {
                    MonthRangeSelectorContent(
                        monthTimeline = monthTimeline,
                        sliderRange = monthRange,
                        onSliderRangeChange = { monthRange = it },
                        isRangesLoading = isRangesLoading,
                        onRetryLoadRanges = onRetryLoadRanges,
                        onSwitchToDayPicker = { activeGranularity = DateFilterGranularity.DAY },
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }

                DateFilterGranularity.DAY -> {
                    DateRangePicker(
                        state = dayPickerState,
                        showModeToggle = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(440.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        onApply(DateRangeSelection())
                    },
                ) {
                    Text("Clear")
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val result = when (activeGranularity) {
                                DateFilterGranularity.MONTH -> {
                                    if (monthTimeline.isEmpty()) {
                                        DateRangeSelection()
                                    } else {
                                        val startIdx = monthRange.start.roundToInt()
                                            .coerceIn(0, monthTimeline.lastIndex)
                                        val endIdx = monthRange.endInclusive.roundToInt()
                                            .coerceIn(startIdx, monthTimeline.lastIndex)
                                        val startMonth = monthTimeline[startIdx].month
                                        val endMonth = monthTimeline[endIdx].month
                                        DateRangeSelection(
                                            startDate = startMonth.atDay(1),
                                            endDate = endMonth.atEndOfMonth(),
                                            startGranularity = DateFilterGranularity.MONTH,
                                            endGranularity = DateFilterGranularity.MONTH,
                                        )
                                    }
                                }

                                DateFilterGranularity.DAY -> {
                                    val start = dayPickerState.selectedStartDateMillis
                                        ?.let(DateRangeFilterHelpers::epochMillisToUtcLocalDate)
                                    val end = dayPickerState.selectedEndDateMillis
                                        ?.let(DateRangeFilterHelpers::epochMillisToUtcLocalDate)
                                    DateRangeSelection(
                                        startDate = start,
                                        endDate = end,
                                        startGranularity = DateFilterGranularity.DAY,
                                        endGranularity = DateFilterGranularity.DAY,
                                    )
                                }
                            }
                            onApply(result)
                        },
                    ) {
                        Text("Apply")
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthRangeSelectorContent(
    monthTimeline: List<MonthTimelineBucket>,
    sliderRange: ClosedFloatingPointRange<Float>,
    onSliderRangeChange: (ClosedFloatingPointRange<Float>) -> Unit,
    isRangesLoading: Boolean,
    onRetryLoadRanges: (() -> Unit)?,
    onSwitchToDayPicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (monthTimeline.isEmpty()) {
            Text(
                text = if (isRangesLoading) {
                    "Loading available months…"
                } else {
                    "Available month ranges aren't loaded yet. You can retry or pick exact dates in Day mode."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onRetryLoadRanges != null && !isRangesLoading) {
                    TextButton(onClick = onRetryLoadRanges) {
                        Text("Retry")
                    }
                }
                TextButton(onClick = onSwitchToDayPicker) {
                    Text("Pick exact days")
                }
            }
            return
        }

        val startIdx = sliderRange.start.roundToInt().coerceIn(0, monthTimeline.lastIndex)
        val endIdx = sliderRange.endInclusive.roundToInt().coerceIn(startIdx, monthTimeline.lastIndex)
        val selectedLabel = remember(monthTimeline, startIdx, endIdx) {
            DateRangeFilterHelpers.formatDateRangeLabel(
                startDate = monthTimeline[startIdx].month.atDay(1),
                endDate = monthTimeline[endIdx].month.atEndOfMonth(),
                startGranularity = DateFilterGranularity.MONTH,
                endGranularity = DateFilterGranularity.MONTH,
            ).orEmpty()
        }

        Text(
            text = selectedLabel,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Bars indicate months with photos in your library.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(16.dp))

        val activeBarColor = MaterialTheme.colorScheme.primary
        val inactiveBarColor = MaterialTheme.colorScheme.surfaceContainerHighest
        val gapBarColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp),
        ) {
            val count = monthTimeline.size
            val slotWidth = size.width / count.toFloat()
            val gap = (slotWidth * 0.2f).coerceAtMost(2.dp.toPx())
            val barWidth = (slotWidth - gap).coerceAtLeast(1f)
            val corner = CornerRadius(2.dp.toPx(), 2.dp.toPx())

            for (i in 0 until count) {
                val bucket = monthTimeline[i]
                val inRange = i in startIdx..endIdx
                val barHeight = if (bucket.hasMedia) size.height else size.height * 0.2f
                val color = when {
                    bucket.hasMedia && inRange -> activeBarColor
                    bucket.hasMedia -> inactiveBarColor
                    else -> gapBarColor
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x = i * slotWidth, y = size.height - barHeight),
                    size = Size(width = barWidth, height = barHeight),
                    cornerRadius = corner,
                )
            }
        }

        if (monthTimeline.size > 1) {
            RangeSlider(
                value = sliderRange,
                onValueChange = onSliderRangeChange,
                valueRange = 0f..monthTimeline.lastIndex.toFloat(),
                steps = (monthTimeline.size - 2).coerceAtLeast(0),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Spacer(modifier = Modifier.height(8.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = monthTimeline.first().month.year.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = monthTimeline.last().month.year.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
