package dev.ruurd.photos.features.explore

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.domain.model.ExploreHistograms
import dev.ruurd.photos.domain.model.HistogramBar
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import java.text.NumberFormat
import java.util.Locale

private val DAY_LABELS_SHORT = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
private val HOUR_AXIS_LABELS = persistentListOf(
    AxisLabel(index = 0, text = "0h"),
    AxisLabel(index = 6, text = "6h"),
    AxisLabel(index = 12, text = "12h"),
    AxisLabel(index = 18, text = "18h"),
)
private val SEASONAL_MONTH_LABELS = persistentListOf(
    AxisLabel(index = 0, text = "Jan"),
    AxisLabel(index = 8, text = "Mar"),
    AxisLabel(index = 17, text = "May"),
    AxisLabel(index = 26, text = "Jul"),
    AxisLabel(index = 35, text = "Sep"),
    AxisLabel(index = 43, text = "Nov"),
)

private val DAY_CHART_HEIGHT = 140.dp
private val HOUR_CHART_HEIGHT = 140.dp
private val WEEK_CHART_HEIGHT = 130.dp
private val BAR_ANIMATION_MS = 450

private data class AxisLabel(
    val index: Int,
    val text: String,
)

@Composable
fun ExploreHistogramsSection(
    histograms: ExploreHistograms?,
    isLoading: Boolean,
    isOnline: Boolean,
    errorMessage: String?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when {
            histograms != null -> {
                ExploreHistogramsCards(histograms = histograms)
            }

            isLoading -> {
                HistogramSkeletonCard(barCount = 7, barSpacing = 6.dp, chartHeight = DAY_CHART_HEIGHT)
                HistogramSkeletonCard(barCount = 24, barSpacing = 2.dp, chartHeight = HOUR_CHART_HEIGHT)
                HistogramSkeletonCard(barCount = 52, barSpacing = 1.dp, chartHeight = WEEK_CHART_HEIGHT)
            }

            !isOnline -> {
                HistogramStatusCard(
                    icon = Icons.Outlined.CloudOff,
                    message = ExploreViewModel.OFFLINE_LOAD_MESSAGE,
                )
            }

            errorMessage != null -> {
                HistogramStatusCard(
                    icon = Icons.Outlined.ErrorOutline,
                    message = errorMessage,
                    actionLabel = "Retry",
                    onAction = onRetry,
                )
            }
        }
    }
}

@Composable
private fun ExploreHistogramsCards(
    histograms: ExploreHistograms,
    modifier: Modifier = Modifier,
) {
    var selectedDayIndex by remember(histograms) { mutableStateOf<Int?>(null) }
    var selectedHourIndex by remember(histograms) { mutableStateOf<Int?>(null) }
    var selectedWeekIndex by remember(histograms) { mutableStateOf<Int?>(null) }
    val numberFormat = remember { NumberFormat.getIntegerInstance() }

    val selectedDayReadout = selectedDayIndex?.let { index ->
        histograms.dayOfWeek.getOrNull(index)?.let { bar ->
            formatReadout(bar.label, bar.count, numberFormat)
        }
    }
    val selectedHourReadout = selectedHourIndex?.let { index ->
        histograms.hourOfDay.getOrNull(index)?.let { bar ->
            val hourLabel = String.format(
                Locale.US,
                "%02d:00 – %02d:00",
                bar.key,
                (bar.key + 1) % 24,
            )
            formatReadout(hourLabel, bar.count, numberFormat)
        }
    }
    val selectedWeekReadout = selectedWeekIndex?.let { index ->
        histograms.weekOfYear.getOrNull(index)?.let { bar ->
            formatReadout(bar.label, bar.count, numberFormat)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        HistogramCard(
            icon = Icons.Outlined.DateRange,
            title = "Weekly Habits",
            subtitle = "Media volume captured across days of the week",
            readout = selectedDayReadout,
        ) {
            InteractiveBarChart(
                bars = histograms.dayOfWeek,
                maxCount = histograms.maxDayCount,
                selectedIndex = selectedDayIndex,
                barSpacing = 6.dp,
                barCornerRadius = 8.dp,
                chartHeight = DAY_CHART_HEIGHT,
                onBarTap = { index ->
                    selectedDayIndex = if (selectedDayIndex == index) null else index
                },
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DAY_LABELS_SHORT.forEach { label ->
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        HistogramCard(
            icon = Icons.Outlined.Schedule,
            title = "Daily Rhythm",
            subtitle = "Activity trends mapped by hour of the day",
            readout = selectedHourReadout,
        ) {
            InteractiveBarChart(
                bars = histograms.hourOfDay,
                maxCount = histograms.maxHourCount,
                selectedIndex = selectedHourIndex,
                barSpacing = 2.dp,
                barCornerRadius = 3.dp,
                chartHeight = HOUR_CHART_HEIGHT,
                onBarTap = { index ->
                    selectedHourIndex = if (selectedHourIndex == index) null else index
                },
            )
            Spacer(modifier = Modifier.height(6.dp))
            AxisLabelsRow(
                totalSlots = histograms.hourOfDay.size,
                labels = HOUR_AXIS_LABELS,
            )
        }

        HistogramCard(
            icon = Icons.Outlined.CalendarMonth,
            title = "Seasonal Trends",
            subtitle = "Distribution of photos and videos over 52 weeks of the year",
            readout = selectedWeekReadout,
        ) {
            InteractiveBarChart(
                bars = histograms.weekOfYear,
                maxCount = histograms.maxWeekCount,
                selectedIndex = selectedWeekIndex,
                barSpacing = 1.dp,
                barCornerRadius = 2.dp,
                chartHeight = WEEK_CHART_HEIGHT,
                onBarTap = { index ->
                    selectedWeekIndex = if (selectedWeekIndex == index) null else index
                },
            )
            Spacer(modifier = Modifier.height(6.dp))
            AxisLabelsRow(
                totalSlots = histograms.weekOfYear.size,
                labels = SEASONAL_MONTH_LABELS,
            )
        }
    }
}

@Composable
private fun HistogramCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    readout: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(22.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 20.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (readout != null) {
                    Text(
                        text = readout,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        text = "Tap a bar to inspect",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        maxLines = 1,
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun InteractiveBarChart(
    bars: ImmutableList<HistogramBar>,
    maxCount: Long,
    selectedIndex: Int?,
    barSpacing: Dp,
    barCornerRadius: Dp,
    chartHeight: Dp,
    onBarTap: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (bars.isEmpty()) return
    val currentOnBarTap by rememberUpdatedState(onBarTap)
    var animatedIn by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        animatedIn = true
    }

    val progress by animateFloatAsState(
        targetValue = if (animatedIn) 1f else 0f,
        animationSpec = tween(
            durationMillis = BAR_ANIMATION_MS,
            easing = FastOutSlowInEasing,
        ),
        label = "histogram_progress",
    )

    val safeMax = maxCount.coerceAtLeast(1L).toFloat()
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
    val barColor = MaterialTheme.colorScheme.primary
    val hasSelection = selectedIndex != null

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(chartHeight)
            .semantics {
                contentDescription = "Bar chart with ${bars.size} intervals"
            }
            .pointerInput(bars.size) {
                detectTapGestures { offset ->
                    if (size.width <= 0) return@detectTapGestures
                    val tappedIndex = ((offset.x / size.width.toFloat()) * bars.size)
                        .toInt()
                        .coerceIn(0, bars.lastIndex)
                    currentOnBarTap(tappedIndex)
                }
            },
    ) {
        val barCount = bars.size
        val spacingPx = barSpacing.toPx()
        val totalSpacing = spacingPx * (barCount - 1)
        val barWidth = ((size.width - totalSpacing) / barCount).coerceAtLeast(1f)
        val radius = minOf(barCornerRadius.toPx(), barWidth / 2f)
        val trackCorner = CornerRadius(radius, radius)
        val trackSize = Size(barWidth, size.height)

        for (index in 0 until barCount) {
            val x = index * (barWidth + spacingPx)
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(x, 0f),
                size = trackSize,
                cornerRadius = trackCorner,
            )

            val count = bars[index].count
            if (count <= 0L || progress <= 0f) continue
            val fraction = ((count.toFloat() / safeMax) * progress).coerceIn(0f, 1f)
            val barHeight = size.height * fraction
            if (barHeight <= 0f) continue
            val fillAlpha = when {
                selectedIndex == index -> 1f
                hasSelection -> 0.35f
                else -> 0.78f
            }
            val barRadius = minOf(radius, barHeight / 2f)
            drawRoundRect(
                color = barColor.copy(alpha = fillAlpha),
                topLeft = Offset(x, size.height - barHeight),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barRadius, barRadius),
            )
        }
    }
}

@Composable
private fun AxisLabelsRow(
    totalSlots: Int,
    labels: ImmutableList<AxisLabel>,
    modifier: Modifier = Modifier,
) {
    if (totalSlots <= 0 || labels.isEmpty()) return
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            labels.forEach { label ->
                Text(
                    text = label.text,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        },
    ) { measurables, constraints ->
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(childConstraints) }
        val maxHeight = placeables.maxOfOrNull { it.height } ?: 0
        val width = constraints.maxWidth
        layout(width, maxHeight) {
            placeables.forEachIndexed { i, placeable ->
                val slotCenter = ((labels[i].index + 0.5f) / totalSlots.toFloat()) * width
                val maxX = (width - placeable.width).coerceAtLeast(0)
                val x = (slotCenter - placeable.width / 2f).toInt().coerceIn(0, maxX)
                placeable.placeRelative(x = x, y = 0)
            }
        }
    }
}

@Composable
private fun HistogramSkeletonCard(
    barCount: Int,
    barSpacing: Dp,
    chartHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val placeholder = MaterialTheme.colorScheme.surfaceContainerHighest
    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(128.dp)
                    .height(18.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(placeholder),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .width(210.dp)
                    .height(12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(placeholder.copy(alpha = 0.7f)),
            )
            Spacer(modifier = Modifier.height(34.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(chartHeight),
                horizontalArrangement = Arrangement.spacedBy(barSpacing),
                verticalAlignment = Alignment.Bottom,
            ) {
                repeat(barCount) { index ->
                    val heightFraction = 0.25f + ((index * 37) % 65) / 100f
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(heightFraction)
                            .clip(RoundedCornerShape(4.dp))
                            .background(placeholder.copy(alpha = 0.65f)),
                    )
                }
            }
            Spacer(modifier = Modifier.height(22.dp))
        }
    }
}

@Composable
private fun HistogramStatusCard(
    icon: ImageVector,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                OutlinedButton(onClick = onAction) {
                    Text(text = actionLabel)
                }
            }
        }
    }
}

private fun formatReadout(
    label: String,
    count: Long,
    numberFormat: NumberFormat,
): String {
    val unit = if (count == 1L) "item" else "items"
    return "$label: ${numberFormat.format(count)} $unit"
}
