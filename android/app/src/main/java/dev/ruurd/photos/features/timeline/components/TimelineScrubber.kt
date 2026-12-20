package dev.ruurd.photos.features.timeline.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.ui.theme.MontserratFontFamily
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Right-edge grid scrubber. Jumps synchronously with `requestScrollToItem` while dragging, tracks
 * the thumb by row offset instead of row index so unequal row heights do not make it jitter,
 * accounts for any leading header items above `layout.rows`, and keeps a <= 200dp system-gesture
 * exclusion window centered on the thumb.
 */
@Composable
fun TimelineScrubber(
    layout: TimelineLayoutIndex,
    listState: LazyListState,
    viewportHeightDp: Float,
    onScrubbingChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    bottomPaddingDp: Float = 0f,
    topPaddingDp: Float = 0f,
    leadingItemCount: Int = 0,
    leadingContentHeightDp: Float = 0f,
    /** Disabled (but still mounted) while a pinch owns the grid, so visibility state survives. */
    enabled: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val currentLayout by rememberUpdatedState(layout)
    val currentLeadingItemCount by rememberUpdatedState(leadingItemCount)
    val currentLeadingHeightDp by rememberUpdatedState(leadingContentHeightDp)
    val currentMaxScrollDp by rememberUpdatedState(
        maxScrollDp(
            layout = layout,
            leadingContentHeightDp = leadingContentHeightDp,
            viewportHeightDp = viewportHeightDp,
            topPaddingDp = topPaddingDp,
            bottomPaddingDp = bottomPaddingDp,
        ),
    )
    val currentOnScrubbingChanged by rememberUpdatedState(onScrubbingChanged)

    val thumbColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val thumbIconColor = MaterialTheme.colorScheme.onSurface
    val thumbBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
    val pillColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val pillTextColor = MaterialTheme.colorScheme.onSurface
    val activePillColor = MaterialTheme.colorScheme.primary
    val activePillTextColor = MaterialTheme.colorScheme.onPrimary
    val yearStyle = remember(pillTextColor) { yearLabelStyle(pillTextColor) }
    val activeYearStyle = remember(activePillTextColor) { yearLabelStyle(activePillTextColor) }
    val measuredYearMarks = remember(layout.yearFractions, yearStyle, activeYearStyle, textMeasurer) {
        layout.yearFractions.map { mark ->
            MeasuredYearMark(
                year = mark.year,
                fraction = mark.fraction,
                textLayout = textMeasurer.measure(AnnotatedString(mark.year.toString()), yearStyle),
                activeTextLayout = textMeasurer.measure(
                    AnnotatedString(mark.year.toString()),
                    activeYearStyle,
                ),
            )
        }
    }

    var isDragging by remember { mutableStateOf(false) }
    var isScrubberVisible by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var draggedLabel by remember { mutableStateOf<String?>(null) }
    var sizePx by remember { mutableStateOf(IntSize.Zero) }
    var pillHeightPx by remember { mutableIntStateOf(0) }
    val dragState = remember { ScrubberDragState() }

    LaunchedEffect(listState) {
        var lastIndex = listState.firstVisibleItemIndex
        var lastOffset = listState.firstVisibleItemScrollOffset
        var hideJob: Job? = null

        snapshotFlow {
            ScrollObservation(
                isDragging = isDragging,
                isScrolling = listState.isScrollInProgress,
                firstIndex = listState.firstVisibleItemIndex,
                firstOffset = listState.firstVisibleItemScrollOffset,
            )
        }.collect { obs ->
            val moved = obs.firstIndex != lastIndex || obs.firstOffset != lastOffset
            lastIndex = obs.firstIndex
            lastOffset = obs.firstOffset

            if (obs.isDragging || (obs.isScrolling && moved)) {
                hideJob?.cancel()
                hideJob = null
                isScrubberVisible = true
            } else if (!obs.isDragging && !obs.isScrolling && isScrubberVisible && hideJob?.isActive != true) {
                hideJob = launch {
                    delay(SCRUBBER_HIDE_DELAY_MS)
                    isScrubberVisible = false
                }
            }
        }
    }

    val scrollFraction = remember(
        layout,
        listState,
        viewportHeightDp,
        topPaddingDp,
        bottomPaddingDp,
        leadingItemCount,
        leadingContentHeightDp,
    ) {
        derivedStateOf {
            val maxScroll = maxScrollDp(
                layout = layout,
                leadingContentHeightDp = leadingContentHeightDp,
                viewportHeightDp = viewportHeightDp,
                topPaddingDp = topPaddingDp,
                bottomPaddingDp = bottomPaddingDp,
            )
            if (maxScroll <= 1f || layout.rows.isEmpty()) {
                0f
            } else {
                val firstIndex = listState.firstVisibleItemIndex
                val itemScrollDp = listState.firstVisibleItemScrollOffset / density.density
                val scrolledDp = if (firstIndex < leadingItemCount) {
                    itemScrollDp.coerceIn(0f, leadingContentHeightDp)
                } else {
                    val gridIndex = (firstIndex - leadingItemCount).coerceIn(0, layout.rows.lastIndex)
                    leadingContentHeightDp + layout.rows[gridIndex].estimatedOffsetTopDp + itemScrollDp
                }
                (scrolledDp / maxScroll).coerceIn(0f, 1f)
            }
        }
    }
    val showVisuals = isDragging || isScrubberVisible
    val revealProgress by animateFloatAsState(
        targetValue = if (showVisuals) 1f else 0f,
        animationSpec = if (showVisuals) {
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
        } else {
            tween(durationMillis = 240)
        },
        label = "scrubber_slide",
    )
    val slideOutPx = with(density) { (ThumbVisibleWidth + 12.dp).toPx() }

    fun seek(rawFraction: Float, triggerYearHaptic: Boolean) {
        val activeLayout = currentLayout
        if (activeLayout.isEmpty) return

        val target = rawFraction.coerceIn(0f, 1f)
        dragFraction = target

        val targetOffsetDp = target * currentMaxScrollDp
        val leadingCount = currentLeadingItemCount
        val leadingHeightDp = currentLeadingHeightDp

        if (leadingCount > 0 && targetOffsetDp < leadingHeightDp) {
            draggedLabel = null
            dragState.lastHapticYear = null
            val headerOffsetPx = (targetOffsetDp * density.density).roundToInt().coerceAtLeast(0)
            listState.requestScrollToItem(0, headerOffsetPx)
            return
        }

        val gridOffsetDp = (targetOffsetDp - leadingHeightDp).coerceAtLeast(0f)
        val rowIndex = activeLayout.findRowIndexAtOffsetDp(gridOffsetDp)
        draggedLabel = activeLayout.scrubberLabelAt(rowIndex)

        val year = activeLayout.yearAt(rowIndex)
        if (year != null && year != dragState.lastHapticYear) {
            if (triggerYearHaptic && dragState.lastHapticYear != null) {
                haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
            }
            dragState.lastHapticYear = year
        }

        val rowTopDp = activeLayout.rows.getOrNull(rowIndex)?.estimatedOffsetTopDp ?: 0f
        val withinRowOffsetPx =
            ((gridOffsetDp - rowTopDp).coerceAtLeast(0f) * density.density).roundToInt()

        listState.requestScrollToItem(rowIndex + leadingCount, withinRowOffsetPx)
    }

    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(ScrubberWidth + ScrubberOverhang)
            .offset(x = ScrubberOverhang)
            .onSizeChanged { sizePx = it }
            .pointerInput(listState, density, enabled) {
                if (!enabled) return@pointerInput
                try {
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            dragState.pauseJob?.cancel()
                            isDragging = true
                            dragState.lastHapticYear = null
                            currentOnScrubbingChanged(true)
                            haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                            seek(
                                rawFraction = offset.y / size.height.coerceAtLeast(1),
                                triggerYearHaptic = false,
                            )
                        },
                        onDragEnd = {
                            dragState.pauseJob?.cancel()
                            isDragging = false
                            draggedLabel = null
                            currentOnScrubbingChanged(false)
                        },
                        onDragCancel = {
                            dragState.pauseJob?.cancel()
                            isDragging = false
                            draggedLabel = null
                            currentOnScrubbingChanged(false)
                        },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            currentOnScrubbingChanged(true)
                            dragState.pauseJob?.cancel()
                            dragState.pauseJob = scope.launch {
                                delay(SCRUB_PAUSE_MS)
                                currentOnScrubbingChanged(false)
                            }
                            seek(
                                rawFraction = change.position.y / size.height.coerceAtLeast(1),
                                triggerYearHaptic = true,
                            )
                        },
                    )
                } finally {
                    dragState.pauseJob?.cancel()
                    isDragging = false
                    draggedLabel = null
                    currentOnScrubbingChanged(false)
                }
            },
    ) {
        val thumbSizePx = with(density) { ThumbDiameter.roundToPx() }
        val exclusionHeightPx = with(density) { ScrubberExclusionHeight.roundToPx() }

        // Keep the exclusion region under Android's 200dp per-edge cap and move it with the thumb
        // during placement so predictive back never intercepts drags on the scrubber handle.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ScrubberExclusionHeight)
                .offset {
                    val fraction = if (isDragging) dragFraction else scrollFraction.value
                    val thumbCenterPx =
                        (sizePx.height - thumbSizePx) * fraction + thumbSizePx / 2f
                    val topPx = (thumbCenterPx - exclusionHeightPx / 2f)
                        .roundToInt()
                        .coerceIn(0, (sizePx.height - exclusionHeightPx).coerceAtLeast(0))
                    IntOffset(0, topPx)
                }
                .systemGestureExclusion(),
        )

        val activeYear = if (isDragging && measuredYearMarks.isNotEmpty()) {
            val gridOffsetDp = dragFraction * currentMaxScrollDp - leadingContentHeightDp
            if (gridOffsetDp >= 0f) {
                layout.yearAt(layout.findRowIndexAtOffsetDp(gridOffsetDp))
            } else {
                null
            }
        } else {
            null
        }
        val totalWithLeadingDp = leadingContentHeightDp + layout.totalHeightDp
        val leadingFractionOffset = if (totalWithLeadingDp > 0f) {
            (leadingContentHeightDp / totalWithLeadingDp).coerceIn(0f, 1f)
        } else {
            0f
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            if (isDragging) {
                val screenRight = size.width - ScrubberOverhang.toPx()
                val pillRight = screenRight - ThumbVisibleWidth.toPx() - PillGap.toPx()
                drawYearPills(
                    marks = measuredYearMarks,
                    activeYear = activeYear,
                    rightEdge = pillRight,
                    pillColor = pillColor,
                    activePillColor = activePillColor,
                    paddingX = 6.dp.toPx(),
                    paddingY = 2.dp.toPx(),
                    gap = 4.dp.toPx(),
                    leadingFractionOffset = leadingFractionOffset,
                )
            }
        }

        val thumbLeftPx = sizePx.width -
            with(density) { ScrubberOverhang.roundToPx() + ThumbVisibleWidth.roundToPx() }
        Surface(
            shape = CircleShape,
            color = thumbColor,
            tonalElevation = 4.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(1.dp, thumbBorderColor),
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset {
                    val fraction = if (isDragging) dragFraction else scrollFraction.value
                    IntOffset(
                        x = thumbLeftPx,
                        y = ((sizePx.height - thumbSizePx) * fraction).roundToInt(),
                    )
                }
                .graphicsLayer {
                    val effectiveReveal = if (isDragging) 1f else revealProgress
                    translationX = (1f - effectiveReveal) * slideOutPx
                }
                .size(ThumbDiameter),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Filled.UnfoldMore,
                    contentDescription = null,
                    tint = thumbIconColor,
                    modifier = Modifier
                        .offset(x = -ThumbIconOpticalShift)
                        .size(ThumbIconSize),
                )
            }
        }

        if (isDragging) {
            draggedLabel?.let { label ->
                val fallbackHeightPx = with(density) { 32.dp.roundToPx() }
                val effectivePillHeightPx = if (pillHeightPx > 0) pillHeightPx else fallbackHeightPx
                val maxPillY = (sizePx.height - effectivePillHeightPx).coerceAtLeast(0)
                val pillYPx = (maxPillY * dragFraction).roundToInt()

                Text(
                    text = label,
                    maxLines = 1,
                    softWrap = false,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = MontserratFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .wrapContentWidth(unbounded = true, align = Alignment.End)
                        .onSizeChanged { pillHeightPx = it.height }
                        .offset {
                            IntOffset(
                                x = -with(density) {
                                    (ScrubberOverhang + ThumbVisibleWidth + PillGap).roundToPx()
                                },
                                y = pillYPx,
                            )
                        }
                        .background(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(
                                topStart = 16.dp,
                                bottomStart = 16.dp,
                                topEnd = 4.dp,
                                bottomEnd = 4.dp,
                            ),
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

private fun maxScrollDp(
    layout: TimelineLayoutIndex,
    leadingContentHeightDp: Float,
    viewportHeightDp: Float,
    topPaddingDp: Float,
    bottomPaddingDp: Float,
): Float = (
    leadingContentHeightDp +
        layout.totalHeightDp +
        topPaddingDp +
        bottomPaddingDp -
        viewportHeightDp
    ).coerceAtLeast(1f)

private class ScrubberDragState {
    var lastHapticYear: Int? = null
    var pauseJob: Job? = null
}

private data class ScrollObservation(
    val isDragging: Boolean,
    val isScrolling: Boolean,
    val firstIndex: Int,
    val firstOffset: Int,
)

private val ScrubberWidth = 36.dp
private val ScrubberOverhang = 20.dp
private val ScrubberExclusionHeight = 180.dp
private val ThumbDiameter = 52.dp
private val ThumbIconSize = 28.dp
private val ThumbVisibleWidth = ThumbDiameter * 0.67f
private val ThumbIconOpticalShift = 4.dp
private val PillGap = 6.dp
private const val SCRUB_PAUSE_MS = 80L
private const val SCRUBBER_HIDE_DELAY_MS = 1_500L
