package dev.ruurd.photos.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.domain.model.DateFilterGranularity
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reusable date-range picker bottom sheet supporting both month-level histogram range selection
 * and day-level Material 3 [DateRangePicker]. Shared by Search and Map.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateRangeFilterSheet(
    initialSelection: DateRangeSelection,
    availableMonths: ImmutableList<YearMonth>,
    onApply: (DateRangeSelection) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    monthCounts: ImmutableMap<YearMonth, Int> = persistentMapOf(),
    isRangesLoading: Boolean = false,
    onRetryLoadRanges: (() -> Unit)? = null,
    onPreview: ((DateRangeSelection) -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()
    val originalSelection = remember { initialSelection }
    val latestOnPreview by rememberUpdatedState(onPreview)
    var lastPreviewTimeMs by remember { mutableLongStateOf(0L) }
    var trailingPreviewJob by remember { mutableStateOf<Job?>(null) }
    var activeGranularity by remember {
        mutableStateOf(
            when {
                initialSelection.startGranularity == DateFilterGranularity.DAY ||
                    initialSelection.endGranularity == DateFilterGranularity.DAY -> DateFilterGranularity.DAY

                else -> DateFilterGranularity.MONTH
            },
        )
    }

    val monthTimeline = remember(availableMonths, monthCounts) {
        DateRangeFilterHelpers.buildMonthTimeline(availableMonths, monthCounts)
    }
    val hasCountData = remember(monthCounts) { monthCounts.values.any { it > 0 } }
    val timelineBoundsKey = remember(monthTimeline) {
        if (monthTimeline.isEmpty()) {
            null
        } else {
            monthTimeline.first().month to monthTimeline.last().month
        }
    }

    val initialMonthRange = remember(timelineBoundsKey, initialSelection) {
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
    var monthRange by remember(timelineBoundsKey) { mutableStateOf(initialMonthRange) }

    fun monthRangeToSelection(range: ClosedFloatingPointRange<Float>): DateRangeSelection {
        if (monthTimeline.isEmpty()) return DateRangeSelection()
        val startIdx = range.start.roundToInt().coerceIn(0, monthTimeline.lastIndex)
        val endIdx = range.endInclusive.roundToInt().coerceIn(startIdx, monthTimeline.lastIndex)
        val startMonth = monthTimeline[startIdx].month
        val endMonth = monthTimeline[endIdx].month
        return DateRangeSelection(
            startDate = startMonth.atDay(1),
            endDate = endMonth.atEndOfMonth(),
            startGranularity = DateFilterGranularity.MONTH,
            endGranularity = DateFilterGranularity.MONTH,
        )
    }

    fun emitThrottledPreview(range: ClosedFloatingPointRange<Float>, immediate: Boolean = false) {
        val callback = latestOnPreview ?: return
        val selection = monthRangeToSelection(range)
        val now = System.currentTimeMillis()
        if (immediate || now - lastPreviewTimeMs >= PREVIEW_THROTTLE_MS) {
            trailingPreviewJob?.cancel()
            trailingPreviewJob = null
            lastPreviewTimeMs = now
            callback(selection)
        } else {
            trailingPreviewJob?.cancel()
            trailingPreviewJob = coroutineScope.launch {
                delay(PREVIEW_THROTTLE_MS - (now - lastPreviewTimeMs))
                lastPreviewTimeMs = System.currentTimeMillis()
                latestOnPreview?.invoke(selection)
            }
        }
    }

    val dayPickerState = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initialSelection.startDate
            ?.let(DateRangeFilterHelpers::localDateToUtcEpochMillis),
        initialSelectedEndDateMillis = initialSelection.endDate
            ?.let(DateRangeFilterHelpers::localDateToUtcEpochMillis),
    )

    val cancelAndRestore = {
        trailingPreviewJob?.cancel()
        latestOnPreview?.invoke(originalSelection)
        onDismiss()
    }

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
                        hasCountData = hasCountData,
                        sliderRange = monthRange,
                        onSliderRangeChange = { newRange ->
                            monthRange = newRange
                            emitThrottledPreview(newRange, immediate = false)
                        },
                        onSliderRangeCommit = { finalRange ->
                            emitThrottledPreview(finalRange, immediate = true)
                        },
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
                    TextButton(onClick = cancelAndRestore) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            trailingPreviewJob?.cancel()
                            val result = when (activeGranularity) {
                                DateFilterGranularity.MONTH -> monthRangeToSelection(monthRange)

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

private enum class HistogramDragTarget {
    START,
    END,
    RANGE,
    OVERLAPPED,
}

@Composable
private fun MonthRangeSelectorContent(
    monthTimeline: List<MonthTimelineBucket>,
    hasCountData: Boolean,
    sliderRange: ClosedFloatingPointRange<Float>,
    onSliderRangeChange: (ClosedFloatingPointRange<Float>) -> Unit,
    isRangesLoading: Boolean,
    onRetryLoadRanges: (() -> Unit)?,
    onSwitchToDayPicker: () -> Unit,
    modifier: Modifier = Modifier,
    onSliderRangeCommit: (ClosedFloatingPointRange<Float>) -> Unit = {},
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

        val lastIndex = monthTimeline.lastIndex
        val startIdx = sliderRange.start.roundToInt().coerceIn(0, lastIndex)
        val endIdx = sliderRange.endInclusive.roundToInt().coerceIn(startIdx, lastIndex)
        val selectedLabel = remember(monthTimeline, startIdx, endIdx) {
            DateRangeFilterHelpers.formatDateRangeLabel(
                startDate = monthTimeline[startIdx].month.atDay(1),
                endDate = monthTimeline[endIdx].month.atEndOfMonth(),
                startGranularity = DateFilterGranularity.MONTH,
                endGranularity = DateFilterGranularity.MONTH,
            ).orEmpty()
        }
        val earliestLabel = remember(monthTimeline) {
            DateRangeFilterHelpers.formatBoundMonthLabel(monthTimeline.first().month)
        }
        val latestLabel = remember(monthTimeline) {
            DateRangeFilterHelpers.formatBoundMonthLabel(monthTimeline.last().month)
        }

        Text(
            text = selectedLabel,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (hasCountData) {
                "Bars show photo count per month."
            } else {
                "Bars indicate months with photos in your library."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(16.dp))

        HistogramRangeSlider(
            monthTimeline = monthTimeline,
            startIdx = startIdx,
            endIdx = endIdx,
            onRangeChange = { newStart, newEnd ->
                onSliderRangeChange(newStart.toFloat()..newEnd.toFloat())
            },
            onRangeCommit = { finalStart, finalEnd ->
                onSliderRangeCommit(finalStart.toFloat()..finalEnd.toFloat())
            },
        )

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = HANDLE_INSET_DP),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = earliestLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = latestLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HistogramRangeSlider(
    monthTimeline: List<MonthTimelineBucket>,
    startIdx: Int,
    endIdx: Int,
    onRangeChange: (startIdx: Int, endIdx: Int) -> Unit,
    modifier: Modifier = Modifier,
    onRangeCommit: (startIdx: Int, endIdx: Int) -> Unit = { _, _ -> },
) {
    val activeBarColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
    val inactiveBarColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    val selectionBandColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
    val baselineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val handleColor = MaterialTheme.colorScheme.primary
    val handleBorderColor = MaterialTheme.colorScheme.surfaceContainerLow
    val handleHaloColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)

    val maxCount = remember(monthTimeline) {
        monthTimeline.maxOfOrNull { it.count }?.coerceAtLeast(1) ?: 1
    }
    val lastIndex = monthTimeline.lastIndex
    val interactive = monthTimeline.size > 1

    val latestStartIdx by rememberUpdatedState(startIdx)
    val latestEndIdx by rememberUpdatedState(endIdx)
    val latestOnRangeChange by rememberUpdatedState(onRangeChange)
    val latestOnRangeCommit by rememberUpdatedState(onRangeCommit)
    var activeTarget by remember { mutableStateOf<HistogramDragTarget?>(null) }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(CHART_HEIGHT_DP + HANDLE_AREA_HEIGHT_DP)
            .then(
                if (!interactive) {
                    Modifier
                } else {
                    Modifier
                        .pointerInput(lastIndex) {
                            val insetPx = HANDLE_INSET_DP.toPx()
                            val grabRadiusPx = HANDLE_GRAB_RADIUS_DP.toPx()

                            detectTapGestures { offset ->
                                val widthPx = size.width.toFloat()
                                val currentStart = latestStartIdx
                                val currentEnd = latestEndIdx
                                val startX = indexToCanvasX(currentStart, widthPx, insetPx, lastIndex)
                                val endX = indexToCanvasX(currentEnd, widthPx, insetPx, lastIndex)
                                val targetIndex = canvasXToIndex(offset.x, widthPx, insetPx, lastIndex)

                                val dStart = abs(offset.x - startX)
                                val dEnd = abs(offset.x - endX)
                                when {
                                    currentStart == currentEnd -> {
                                        if (targetIndex < currentStart) {
                                            latestOnRangeChange(targetIndex, currentEnd)
                                        } else if (targetIndex > currentEnd) {
                                            latestOnRangeChange(currentStart, targetIndex)
                                        }
                                    }

                                    dStart <= dEnd -> {
                                        latestOnRangeChange(
                                            targetIndex.coerceIn(0, currentEnd),
                                            currentEnd,
                                        )
                                    }

                                    else -> {
                                        latestOnRangeChange(
                                            currentStart,
                                            targetIndex.coerceIn(currentStart, lastIndex),
                                        )
                                    }
                                }
                            }
                        }
                        .pointerInput(lastIndex) {
                            val insetPx = HANDLE_INSET_DP.toPx()
                            val grabRadiusPx = HANDLE_GRAB_RADIUS_DP.toPx()
                            var dragTarget: HistogramDragTarget? = null
                            var dragStartLeft = 0
                            var dragStartRight = 0
                            var dragPointerX = 0f
                            var accumulatedDragPx = 0f

                            detectHorizontalDragGestures(
                                onDragStart = { offset ->
                                    val widthPx = size.width.toFloat()
                                    dragStartLeft = latestStartIdx
                                    dragStartRight = latestEndIdx
                                    dragPointerX = offset.x
                                    accumulatedDragPx = 0f

                                    val startX = indexToCanvasX(dragStartLeft, widthPx, insetPx, lastIndex)
                                    val endX = indexToCanvasX(dragStartRight, widthPx, insetPx, lastIndex)
                                    val dStart = abs(offset.x - startX)
                                    val dEnd = abs(offset.x - endX)

                                    dragTarget = when {
                                        dragStartLeft == dragStartRight -> {
                                            when {
                                                dragStartLeft == 0 -> HistogramDragTarget.END
                                                dragStartLeft == lastIndex -> HistogramDragTarget.START
                                                else -> HistogramDragTarget.OVERLAPPED
                                            }
                                        }

                                        min(dStart, dEnd) <= grabRadiusPx -> {
                                            if (dStart <= dEnd) {
                                                HistogramDragTarget.START
                                            } else {
                                                HistogramDragTarget.END
                                            }
                                        }

                                        offset.x in startX..endX &&
                                            !(dragStartLeft == 0 && dragStartRight == lastIndex) -> {
                                            HistogramDragTarget.RANGE
                                        }

                                        dStart < dEnd -> HistogramDragTarget.START

                                        else -> HistogramDragTarget.END
                                    }
                                    activeTarget = dragTarget
                                },
                                onDragCancel = {
                                    dragTarget = null
                                    activeTarget = null
                                },
                                onDragEnd = {
                                    dragTarget = null
                                    activeTarget = null
                                    latestOnRangeCommit(latestStartIdx, latestEndIdx)
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    val currentTarget = dragTarget ?: return@detectHorizontalDragGestures
                                    change.consume()
                                    val widthPx = size.width.toFloat()
                                    val chartWidth = (widthPx - 2f * insetPx).coerceAtLeast(1f)
                                    dragPointerX += dragAmount
                                    accumulatedDragPx += dragAmount

                                    val resolvedTarget = if (currentTarget == HistogramDragTarget.OVERLAPPED) {
                                        if (accumulatedDragPx == 0f) {
                                            return@detectHorizontalDragGestures
                                        }
                                        val picked = if (accumulatedDragPx < 0f) {
                                            HistogramDragTarget.START
                                        } else {
                                            HistogramDragTarget.END
                                        }
                                        dragTarget = picked
                                        activeTarget = picked
                                        picked
                                    } else {
                                        currentTarget
                                    }

                                    when (resolvedTarget) {
                                        HistogramDragTarget.START -> {
                                            val newStart = canvasXToIndex(
                                                dragPointerX,
                                                widthPx,
                                                insetPx,
                                                lastIndex,
                                            ).coerceIn(0, latestEndIdx)
                                            if (newStart != latestStartIdx) {
                                                latestOnRangeChange(newStart, latestEndIdx)
                                            }
                                        }

                                        HistogramDragTarget.END -> {
                                            val newEnd = canvasXToIndex(
                                                dragPointerX,
                                                widthPx,
                                                insetPx,
                                                lastIndex,
                                            ).coerceIn(latestStartIdx, lastIndex)
                                            if (newEnd != latestEndIdx) {
                                                latestOnRangeChange(latestStartIdx, newEnd)
                                            }
                                        }

                                        HistogramDragTarget.RANGE -> {
                                            val span = dragStartRight - dragStartLeft
                                            val deltaIdx = ((accumulatedDragPx / chartWidth) * lastIndex).roundToInt()
                                            val maxLeft = (lastIndex - span).coerceAtLeast(0)
                                            val newLeft = (dragStartLeft + deltaIdx).coerceIn(0, maxLeft)
                                            val newRight = newLeft + span
                                            if (newLeft != latestStartIdx || newRight != latestEndIdx) {
                                                latestOnRangeChange(newLeft, newRight)
                                            }
                                        }

                                        HistogramDragTarget.OVERLAPPED -> Unit
                                    }
                                },
                            )
                        }
                },
            ),
    ) {
        val insetPx = HANDLE_INSET_DP.toPx()
        val chartHeight = CHART_HEIGHT_DP.toPx()
        val chartWidth = (size.width - 2f * insetPx).coerceAtLeast(1f)
        val stickWidth = HANDLE_STICK_WIDTH_DP.toPx()
        val handleRadius = HANDLE_RADIUS_DP.toPx()
        val handleBorderWidth = 2.dp.toPx()
        val handleCenterY = chartHeight + HANDLE_AREA_HEIGHT_DP.toPx() / 2f
        val barCorner = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx())
        val minBarHeight = 1.5.dp.toPx()

        val startX = indexToCanvasX(startIdx, size.width, insetPx, lastIndex)
        val endX = indexToCanvasX(endIdx, size.width, insetPx, lastIndex)

        // Subtle selection band across the histogram height.
        if (interactive && endX > startX) {
            drawRect(
                color = selectionBandColor,
                topLeft = Offset(x = startX, y = 0f),
                size = Size(width = endX - startX, height = chartHeight),
            )
        }

        // Baseline grounding the full timeline span across empty gap months.
        drawLine(
            color = baselineColor,
            start = Offset(x = insetPx, y = chartHeight),
            end = Offset(x = insetPx + chartWidth, y = chartHeight),
            strokeWidth = 1.dp.toPx(),
        )

        // Proportional histogram bars (empty months stay blank).
        val count = monthTimeline.size
        val slotWidth = chartWidth / count.toFloat()
        val gap = (slotWidth * 0.22f).coerceAtMost(2.dp.toPx())
        val barWidth = (slotWidth - gap).coerceAtLeast(1f)

        for (i in 0 until count) {
            val bucket = monthTimeline[i]
            if (bucket.count <= 0) continue

            val rawHeight = (bucket.count.toFloat() / maxCount.toFloat()) * chartHeight
            val barHeight = rawHeight.coerceIn(minBarHeight, chartHeight)
            val barX = insetPx + i * slotWidth + gap / 2f
            val inRange = i in startIdx..endIdx

            drawRoundRect(
                color = if (inRange) activeBarColor else inactiveBarColor,
                topLeft = Offset(x = barX, y = chartHeight - barHeight),
                size = Size(width = barWidth, height = barHeight),
                cornerRadius = barCorner,
            )
        }

        if (interactive) {
            // Vertical guide sticks from top of histogram down to each handle dot.
            drawLine(
                color = activeBarColor,
                start = Offset(x = startX, y = 0f),
                end = Offset(x = startX, y = handleCenterY),
                strokeWidth = stickWidth,
            )
            drawLine(
                color = activeBarColor,
                start = Offset(x = endX, y = 0f),
                end = Offset(x = endX, y = handleCenterY),
                strokeWidth = stickWidth,
            )

            // Active drag halos.
            if (activeTarget == HistogramDragTarget.START || activeTarget == HistogramDragTarget.RANGE) {
                drawCircle(
                    color = handleHaloColor,
                    radius = handleRadius * 1.9f,
                    center = Offset(x = startX, y = handleCenterY),
                )
            }
            if (activeTarget == HistogramDragTarget.END || activeTarget == HistogramDragTarget.RANGE) {
                drawCircle(
                    color = handleHaloColor,
                    radius = handleRadius * 1.9f,
                    center = Offset(x = endX, y = handleCenterY),
                )
            }

            // Circular anchor handles with crisp ring matching sheet surface.
            drawCircle(
                color = handleColor,
                radius = handleRadius,
                center = Offset(x = startX, y = handleCenterY),
            )
            drawCircle(
                color = handleBorderColor,
                radius = handleRadius,
                center = Offset(x = startX, y = handleCenterY),
                style = Stroke(width = handleBorderWidth),
            )

            drawCircle(
                color = handleColor,
                radius = handleRadius,
                center = Offset(x = endX, y = handleCenterY),
            )
            drawCircle(
                color = handleBorderColor,
                radius = handleRadius,
                center = Offset(x = endX, y = handleCenterY),
                style = Stroke(width = handleBorderWidth),
            )
        }
    }
}

private fun indexToCanvasX(
    index: Int,
    widthPx: Float,
    insetPx: Float,
    lastIndex: Int,
): Float {
    val chartWidth = (widthPx - 2f * insetPx).coerceAtLeast(1f)
    if (lastIndex <= 0) return insetPx + chartWidth / 2f
    val fraction = (index.toFloat() / lastIndex.toFloat()).coerceIn(0f, 1f)
    return insetPx + fraction * chartWidth
}

private fun canvasXToIndex(
    x: Float,
    widthPx: Float,
    insetPx: Float,
    lastIndex: Int,
): Int {
    if (lastIndex <= 0) return 0
    val chartWidth = (widthPx - 2f * insetPx).coerceAtLeast(1f)
    val fraction = ((x - insetPx) / chartWidth).coerceIn(0f, 1f)
    return (fraction * lastIndex).roundToInt().coerceIn(0, lastIndex)
}

private val CHART_HEIGHT_DP = 72.dp
private val HANDLE_AREA_HEIGHT_DP = 20.dp
private val HANDLE_INSET_DP = 10.dp
private val HANDLE_RADIUS_DP = 7.dp
private val HANDLE_STICK_WIDTH_DP = 2.dp
private val HANDLE_GRAB_RADIUS_DP = 28.dp
private const val PREVIEW_THROTTLE_MS = 100L
