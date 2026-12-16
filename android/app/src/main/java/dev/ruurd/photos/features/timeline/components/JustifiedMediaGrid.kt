package dev.ruurd.photos.features.timeline.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.ruurd.photos.core.common.MediaSelectionState
import dev.ruurd.photos.core.image.LocalTimelineTileBoundsRegistry
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.MonthHeaderUiItem
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.TimelineRowUiItem
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.features.main.components.PullToRefreshState
import dev.ruurd.photos.features.main.components.pullToRefresh
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberTimelineLazyListState(): LazyListState = rememberLazyListState(
    cacheWindow = remember {
        LazyLayoutCacheWindow(aheadFraction = 0.75f, behindFraction = 0.4f)
    },
)

/**
 * Scrolls [this] so [mediaId]'s row sits inside the clear viewport (accounting for any leading
 * header items above [layout]'s rows). Returns `true` when [mediaId] exists in [layout].
 */
suspend fun LazyListState.scrollToMediaIfNeeded(
    mediaId: String,
    layout: TimelineLayoutIndex,
    leadingItemCount: Int = 0,
): Boolean {
    val rowIndex = layout.findRowIndexForMedia(mediaId) ?: return false
    val listIndex = rowIndex + leadingItemCount
    val currentLayoutInfo = layoutInfo
    val clearTop = currentLayoutInfo.viewportStartOffset + currentLayoutInfo.beforeContentPadding
    val clearBottom = currentLayoutInfo.viewportEndOffset - currentLayoutInfo.afterContentPadding
    val itemInfo = currentLayoutInfo.visibleItemsInfo.firstOrNull { it.index == listIndex }
    val isFullyInClearViewport = itemInfo != null &&
        itemInfo.offset >= clearTop &&
        itemInfo.offset + itemInfo.size <= clearBottom
    if (!isFullyInClearViewport) {
        scrollToItem(listIndex)
    }
    return true
}

/**
 * Non-recomposition scroll-sync channel between a hosted viewer and its underlying detail grid,
 * avoiding root-level Compose state invalidations whenever a settled page changes.
 */
@Stable
class PendingScrollSignal {
    private val _requests = MutableSharedFlow<String>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val requests: SharedFlow<String> = _requests.asSharedFlow()

    fun request(mediaId: String) {
        _requests.tryEmit(mediaId)
    }

    fun replacePending(oldId: String, newId: String) {
        if (_requests.replayCache.firstOrNull() == oldId) {
            _requests.tryEmit(newId)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun clear() {
        _requests.resetReplayCache()
    }
}

/**
 * Reusable justified horizontal row grid with an optional leading header slot, right-edge
 * [TimelineScrubber] (with `isScrubbing` image-request gating), optional [FloatingDatePillOverlay],
 * and optional pull-to-refresh. Shared by the main timeline, device folder details, and future
 * album/search/location grids.
 */
@Composable
fun JustifiedMediaGrid(
    layout: TimelineLayoutIndex,
    listState: LazyListState,
    baseUrl: String,
    isLoading: Boolean,
    imageRevisions: ImmutableMap<String, Int>,
    uploadStates: ImmutableMap<String, UploadTileState>,
    onViewportChanged: (widthPx: Int, density: Float) -> Unit,
    onMediaClick: (
        mediaId: String,
        sourceRect: Rect?,
        sourceCorners: TileCornerRadii,
    ) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    topBarHeight: Dp = 0.dp,
    topBarVisible: Boolean = true,
    datePillTopPadding: Dp = contentPadding.calculateTopPadding(),
    isSyncing: Boolean = false,
    showScrubber: Boolean = true,
    showDatePill: Boolean = true,
    hiddenMediaId: String? = null,
    pullToRefreshState: PullToRefreshState? = null,
    enablePullCascade: Boolean = false,
    listTestTag: String? = null,
    scrubberTestTag: String? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    emptyContent: @Composable () -> Unit = {},
    selection: State<MediaSelectionState>? = null,
    isSelectionMode: Boolean = false,
    onSelectionStart: (mediaId: String) -> Unit = {},
    onSelectionExtend: (mediaId: String) -> Unit = {},
    onToggleSelection: (mediaId: String) -> Unit = {},
    gridScale: TimelineGridScale = TimelineGridScale.Default,
    /** Non-null enables pinch-to-zoom; each step previews a new density immediately. */
    onGridScaleChange: ((TimelineGridScale) -> Unit)? = null,
    /** Called once the pinch ends, for the durable write of the stepped scale. */
    onGridScaleCommit: ((TimelineGridScale) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val boundsRegistry = LocalTimelineTileBoundsRegistry.current
    val haptic = LocalHapticFeedback.current

    var isScrubbing by remember { mutableStateOf(false) }
    var isDragSelecting by remember { mutableStateOf(false) }
    var containerWidthPx by remember { mutableIntStateOf(0) }
    var viewportHeightDp by remember { mutableFloatStateOf(0f) }
    var leadingContentHeightPx by remember { mutableIntStateOf(0) }

    val leadingItemCount = if (leadingContent != null) 1 else 0
    val leadingContentHeightDp = if (leadingItemCount > 0) {
        leadingContentHeightPx / density.density
    } else {
        0f
    }

    DisposableEffect(pullToRefreshState) {
        onDispose { pullToRefreshState?.reset() }
    }

    val isEmptyState = !isLoading && layout.isEmpty && !isSyncing
    val startPaddingDp = contentPadding.calculateStartPadding(layoutDirection)
    val endPaddingDp = contentPadding.calculateEndPadding(layoutDirection)
    val horizontalPaddingPx = with(density) { (startPaddingDp + endPaddingDp).roundToPx() }
    val currentHorizontalPaddingPx by rememberUpdatedState(horizontalPaddingPx)
    val currentOnViewportChanged by rememberUpdatedState(onViewportChanged)
    val currentIsScrubbing by rememberUpdatedState(isScrubbing)
    val currentOnSelectionStart by rememberUpdatedState(onSelectionStart)
    val currentOnSelectionExtend by rememberUpdatedState(onSelectionExtend)
    val topPaddingDp = contentPadding.calculateTopPadding().value
    val bottomPaddingDp = contentPadding.calculateBottomPadding().value + EXTRA_BOTTOM_PADDING_DP
    val currentTopInsetPx by rememberUpdatedState(with(density) { topPaddingDp.dp.toPx() })
    val currentBottomInsetPx by rememberUpdatedState(
        with(density) { contentPadding.calculateBottomPadding().toPx() },
    )

    // Root position of the LazyColumn, so the drag gesture maps pointer positions onto the tile
    // bounds the timeline registered. A plain holder: it is read from the gesture, never composed.
    val gridOrigin = remember { arrayOfNulls<Offset>(1) }

    LaunchedEffect(containerWidthPx, horizontalPaddingPx, density.density) {
        if (containerWidthPx > 0) {
            currentOnViewportChanged(
                (containerWidthPx - horizontalPaddingPx).coerceAtLeast(0),
                density.density,
            )
        }
    }

    val dragSelectModifier = if (selection != null) {
        Modifier.pointerInput(listState, boundsRegistry) {
            val minEdgePx = AUTO_SCROLL_EDGE_DP.dp.toPx()
            val insetMarginPx = AUTO_SCROLL_INSET_MARGIN_DP.dp.toPx()
            val stepPx = AUTO_SCROLL_STEP_DP.dp.toPx()
            coroutineScope {
                val gestureScope = this
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial,
                    )
                    if (currentIsScrubbing) return@awaitEachGesture
                    val origin = gridOrigin[0] ?: return@awaitEachGesture
                    val startId = boundsRegistry.mediaIdAt(down.position + origin)
                        ?: return@awaitEachGesture

                    // Let taps, scrolls, and multi-touch through: only a still single
                    // finger past longPressTimeoutMillis enters drag-to-select.
                    val cancelledEarly = withTimeoutOrNull(
                        viewConfiguration.longPressTimeoutMillis,
                    ) {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } > 1) {
                                return@withTimeoutOrNull Unit
                            }
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: return@withTimeoutOrNull Unit
                            if (!change.pressed) return@withTimeoutOrNull Unit
                            if (currentIsScrubbing) return@withTimeoutOrNull Unit
                            if ((change.position - down.position).getDistance() >
                                viewConfiguration.touchSlop
                            ) {
                                return@withTimeoutOrNull Unit
                            }
                        }
                    }
                    if (cancelledEarly != null) return@awaitEachGesture

                    isDragSelecting = true
                    try {
                        down.consume()
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        currentOnSelectionStart(startId)

                        var activeId = startId
                        var pointer = down.position
                        var autoScrollPx = 0f
                        // The restricted pointer scope cannot call scrollBy/withFrameNanos,
                        // so the edge auto-scroll runs beside it.
                        val scroller = gestureScope.launch {
                            while (isActive) {
                                withFrameNanos { }
                                if (autoScrollPx == 0f) continue
                                listState.scrollBy(autoScrollPx)
                                val currentOrigin = gridOrigin[0] ?: continue
                                val id = boundsRegistry.mediaIdAt(pointer + currentOrigin)
                                if (id != null && id != activeId) {
                                    activeId = id
                                    currentOnSelectionExtend(id)
                                }
                            }
                        }
                        try {
                            while (true) {
                                val change = awaitPointerEvent(PointerEventPass.Initial)
                                    .changes
                                    .firstOrNull { it.id == down.id }
                                    ?: break
                                change.consume()
                                if (!change.pressed) break
                                pointer = change.position
                                val height = size.height.toFloat()
                                val topTriggerY = (currentTopInsetPx + insetMarginPx)
                                    .coerceAtLeast(minEdgePx)
                                    .coerceAtMost(height * 0.28f)
                                val bottomTriggerY = (height - currentBottomInsetPx - insetMarginPx)
                                    .coerceAtMost(height - minEdgePx)
                                    .coerceAtLeast(height * 0.65f)
                                autoScrollPx = when {
                                    pointer.y < topTriggerY -> -stepPx
                                    pointer.y > bottomTriggerY -> stepPx
                                    else -> 0f
                                }
                                val currentOrigin = gridOrigin[0] ?: break
                                val id = boundsRegistry.mediaIdAt(pointer + currentOrigin)
                                if (id != null && id != activeId) {
                                    activeId = id
                                    currentOnSelectionExtend(id)
                                }
                            }
                        } finally {
                            scroller.cancel()
                        }
                    } finally {
                        isDragSelecting = false
                    }
                }
            }
        }
    } else {
        Modifier
    }

    var isPinching by remember { mutableStateOf(false) }
    var isPinchGating by remember { mutableStateOf(false) }
    var pinchPreviewScale by remember { mutableFloatStateOf(1f) }
    var pinchCentroidFraction by remember { mutableFloatStateOf(0.5f) }
    var pinchAnchor by remember { mutableStateOf<PinchAnchor?>(null) }
    var pinchStartScale by remember { mutableStateOf(gridScale) }
    var pendingTransition by remember { mutableStateOf<PendingGridTransition?>(null) }
    val snapshotLayer = rememberGraphicsLayer()
    val snapshotRecorded = remember { booleanArrayOf(false) }

    val currentPendingTransition = pendingTransition
    val activeTransition = currentPendingTransition?.takeIf {
        layout.gridScale == it.targetGridScale && snapshotRecorded[0]
    }
    val shouldRecordSnapshot = onGridScaleChange != null &&
        isPinching &&
        activeTransition == null &&
        layout.gridScale == pinchStartScale

    LaunchedEffect(activeTransition) {
        val transition = activeTransition ?: return@LaunchedEffect
        try {
            transition.progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = PINCH_TRANSITION_DURATION_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
        } finally {
            if (pendingTransition === transition) {
                pendingTransition = null
                snapshotRecorded[0] = false
            }
        }
    }

    val targetPreviewScale = when {
        currentPendingTransition != null -> currentPendingTransition.startOldScale
        isPinching -> pinchPreviewScale
        else -> 1f
    }
    val animatedPinchScale by animateFloatAsState(
        targetValue = targetPreviewScale,
        // Raw while the fingers move or waiting on the next layout; spring back on cancelled pinch.
        animationSpec = if (isPinching || currentPendingTransition != null) {
            snap()
        } else {
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
        },
        label = "pinch_preview_scale",
    )

    val currentLayout by rememberUpdatedState(layout)
    val currentGridScale by rememberUpdatedState(gridScale)
    val currentIsSelectionMode by rememberUpdatedState(isSelectionMode)
    val currentIsDragSelecting by rememberUpdatedState(isDragSelecting)
    val currentOnGridScaleChange by rememberUpdatedState(onGridScaleChange)
    val currentOnGridScaleCommit by rememberUpdatedState(onGridScaleCommit)
    val currentLeadingContentHeightDp by rememberUpdatedState(leadingContentHeightDp)

    fun firstVisibleMediaId(): String? {
        val activeLayout = currentLayout
        var index = (listState.firstVisibleItemIndex - leadingItemCount).coerceAtLeast(0)
        while (index <= activeLayout.rows.lastIndex) {
            val row = activeLayout.rows[index] as? TimelineRowUiItem
            if (row != null) return row.items.firstOrNull()?.id
            index++
        }
        return null
    }

    /**
     * Remembers where [mediaId]'s row sits in the viewport before stepping to [target], so the
     * matching layout can put that row back in the same place.
     */
    fun capturePinchAnchor(target: TimelineGridScale, mediaId: String?, centroid: Offset) {
        val activeLayout = currentLayout
        if (activeLayout.rows.isEmpty()) return
        val hitTest = gridOrigin[0]?.let { boundsRegistry.mediaIdAt(centroid + it) }
        val anchorId = hitTest ?: mediaId ?: return
        val rowIndex = activeLayout.findRowIndexForMedia(anchorId) ?: return
        val firstIndex = listState.firstVisibleItemIndex
        val firstOffsetPx = listState.firstVisibleItemScrollOffset
        val viewportTopDp = if (firstIndex < leadingItemCount) {
            firstOffsetPx / density.density - currentLeadingContentHeightDp
        } else {
            val gridIndex = (firstIndex - leadingItemCount).coerceIn(0, activeLayout.rows.lastIndex)
            activeLayout.rows[gridIndex].estimatedOffsetTopDp + firstOffsetPx / density.density
        }
        val rowTopInViewportPx = (
            (activeLayout.rows[rowIndex].estimatedOffsetTopDp - viewportTopDp) * density.density
            ).roundToInt()
        pinchAnchor = PinchAnchor(anchorId, rowTopInViewportPx, target)
        currentOnGridScaleChange?.invoke(target)
    }

    val pinchModifier = if (onGridScaleChange != null) {
        Modifier.pointerInput(listState, boundsRegistry) {
            coroutineScope {
                val gestureScope = this
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (currentIsSelectionMode || currentIsDragSelecting || currentIsScrubbing) {
                        return@awaitEachGesture
                    }

                    var started = false
                    var stepped = false
                    var anchorSpan = 0f
                    var scale = currentGridScale
                    var focalId: String? = null
                    var gateJob: Job? = null

                    fun step(target: TimelineGridScale, zoomIn: Boolean, centroid: Offset) {
                        scale = target
                        stepped = true
                        val centroidFraction = (centroid.y / size.height.toFloat()).coerceIn(0f, 1f)
                        pendingTransition = PendingGridTransition(
                            targetGridScale = target,
                            zoomIn = zoomIn,
                            startOldScale = pinchPreviewScale,
                            centroidFraction = centroidFraction,
                        )
                        haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                        capturePinchAnchor(target, focalId, centroid)
                        isPinchGating = true
                        gateJob?.cancel()
                        gateJob = gestureScope.launch {
                            delay(PINCH_GATE_MS)
                            isPinchGating = false
                        }
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val pressed = event.changes.filter { it.pressed }
                            // Own the gesture until every finger is up, so a staggered lift cannot
                            // fall through to a scroll or a tile tap.
                            if (pressed.isEmpty()) {
                                if (started) event.changes.forEach { it.consume() }
                                break
                            }
                            if (!started) {
                                if (currentIsSelectionMode || currentIsDragSelecting || currentIsScrubbing) {
                                    return@awaitEachGesture
                                }
                                if (pressed.size < 2) continue
                                started = true
                                scale = currentGridScale
                                pinchStartScale = scale
                                anchorSpan = spanOf(pressed)
                                focalId = firstVisibleMediaId()
                                pendingTransition = null
                                snapshotRecorded[0] = false
                                isPinching = true
                                pinchPreviewScale = 1f
                                pinchCentroidFraction =
                                    centroidFractionOf(pressed, size.height.toFloat())
                            }
                            event.changes.forEach { it.consume() }
                            if (pressed.size < 2 || anchorSpan <= 0f || stepped) continue
                            val centroid = centroidOf(pressed)
                            val span = spanOf(pressed)
                            val rawRatio = span / anchorSpan
                            val canZoomIn = scale.stepped(zoomIn = true) != scale
                            val canZoomOut = scale.stepped(zoomIn = false) != scale
                            pinchCentroidFraction =
                                (centroid.y / size.height.toFloat()).coerceIn(0f, 1f)
                            pinchPreviewScale = when {
                                rawRatio >= 1f -> {
                                    val maxScale = if (canZoomIn) {
                                        PINCH_ZOOM_IN_RATIO
                                    } else {
                                        MAX_EDGE_RUBBER_SCALE
                                    }
                                    rawRatio.coerceIn(1f, maxScale)
                                }

                                else -> {
                                    val minScale = if (canZoomOut) {
                                        MIN_PINCH_PREVIEW_SCALE
                                    } else {
                                        MIN_EDGE_RUBBER_SCALE
                                    }
                                    val t = ((1f - rawRatio) / (1f - PINCH_ZOOM_OUT_RATIO))
                                        .coerceIn(0f, 1f)
                                    lerp(1f, minScale, t)
                                }
                            }

                            // One pinch gesture traverses at most one breakpoint up or down.
                            val nextZoomIn = when {
                                rawRatio >= PINCH_ZOOM_IN_RATIO -> true
                                rawRatio <= PINCH_ZOOM_OUT_RATIO -> false
                                else -> null
                            }
                            if (nextZoomIn != null) {
                                val next = scale.stepped(zoomIn = nextZoomIn)
                                if (next != scale) {
                                    step(next, nextZoomIn, centroid)
                                }
                            }
                        }
                    } finally {
                        gateJob?.cancel()
                        isPinching = false
                        isPinchGating = false
                        pinchPreviewScale = 1f
                        if (!stepped) {
                            snapshotRecorded[0] = false
                        }
                        // A two-finger tap never changed anything, so it skips the disk write.
                        if (stepped) currentOnGridScaleCommit?.invoke(scale)
                    }
                }
            }
        }
    } else {
        Modifier
    }

    // Composition-read on purpose: the SideEffect below must run in the same frame the matching
    // layout lands, not a frame later like a suspending scrollToItem would.
    val anchorToRestore = pinchAnchor
    if (anchorToRestore != null && layout.gridScale == anchorToRestore.targetGridScale) {
        SideEffect {
            pinchAnchor = null
            if (!snapshotRecorded[0]) {
                pendingTransition = null
            }
            val rowIndex = layout.findRowIndexForMedia(anchorToRestore.mediaId) ?: return@SideEffect
            val viewportTopDp = layout.rows[rowIndex].estimatedOffsetTopDp -
                anchorToRestore.rowTopInViewportPx / density.density
            if (leadingItemCount > 0 && viewportTopDp < 0f) {
                val leadingOffsetPx = (
                    (leadingContentHeightDp + viewportTopDp) * density.density
                    ).roundToInt().coerceAtLeast(0)
                listState.requestScrollToItem(0, leadingOffsetPx)
            } else {
                // Walks backwards until the offset is non-negative instead of passing a negative one.
                val targetIndex = layout.findRowIndexAtOffsetDp(viewportTopDp)
                val offsetPx = (
                    (viewportTopDp - layout.rows[targetIndex].estimatedOffsetTopDp) * density.density
                    ).roundToInt().coerceAtLeast(0)
                listState.requestScrollToItem(targetIndex + leadingItemCount, offsetPx)
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (pullToRefreshState != null) {
                    Modifier.pullToRefresh(
                        state = pullToRefreshState,
                        listState = listState,
                        isEmpty = isEmptyState,
                        // Suppress pull-to-refresh while scrubbing, selecting, drag-selecting, or pinching.
                        isScrubbing = isScrubbing || isSelectionMode || isDragSelecting || isPinching,
                    )
                } else {
                    Modifier
                },
            )
            .then(
                if (listTestTag != null || scrubberTestTag != null) {
                    Modifier.semantics { testTagsAsResourceId = true }
                } else {
                    Modifier
                },
            )
            .onSizeChanged {
                containerWidthPx = it.width
                onViewportChanged(
                    (it.width - currentHorizontalPaddingPx).coerceAtLeast(0),
                    density.density,
                )
                viewportHeightDp = with(density) { it.height.toDp().value }
            },
    ) {
        val showStandaloneLoader =
            isLoading || (layout.isEmpty && isSyncing && leadingContent == null)
        if (showStandaloneLoader) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (isPinching || activeTransition != null) {
                            Modifier.clipToBounds()
                        } else {
                            Modifier
                        },
                    ),
            ) {
                if (activeTransition != null) {
                    // Draw the outgoing scale snapshot above on zoom-in and below on zoom-out so the
                    // full-bleed layer (>= 1f) is always on top, preventing hard box edges.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(if (activeTransition.zoomIn) 0.5f else -0.5f)
                            .graphicsLayer {
                                val p = activeTransition.progress.value
                                transformOrigin =
                                    TransformOrigin(0.5f, activeTransition.centroidFraction)
                                if (activeTransition.zoomIn) {
                                    val scale = lerp(
                                        activeTransition.startOldScale,
                                        ZOOM_IN_OLD_END_SCALE,
                                        p,
                                    )
                                    scaleX = scale
                                    scaleY = scale
                                    alpha = 1f - p
                                } else {
                                    val scale = lerp(
                                        activeTransition.startOldScale,
                                        ZOOM_OUT_OLD_END_SCALE,
                                        p,
                                    )
                                    scaleX = scale
                                    scaleY = scale
                                    alpha = 1f - p * 0.5f
                                }
                            }
                            .drawWithContent {
                                drawLayer(snapshotLayer)
                            },
                    )
                }

                LazyColumn(
                    state = listState,
                    userScrollEnabled = !isDragSelecting && !isPinching,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (pullToRefreshState != null) {
                                Modifier.graphicsLayer {
                                    val offset = pullToRefreshState.contentOffsetPx
                                    if (offset != 0f) {
                                        translationY = offset
                                    }
                                }
                            } else {
                                Modifier
                            },
                        )
                        // Placed on LazyColumn (sibling to TimelineScrubber) so holding the scrubber
                        // thumb cannot enter drag-to-select on tiles beneath the scrubber.
                        .onGloballyPositioned { gridOrigin[0] = it.positionInRoot() }
                        .then(dragSelectModifier)
                        .then(pinchModifier)
                        .graphicsLayer {
                            when {
                                activeTransition != null -> {
                                    val p = activeTransition.progress.value
                                    transformOrigin =
                                        TransformOrigin(0.5f, activeTransition.centroidFraction)
                                    if (activeTransition.zoomIn) {
                                        val scale = lerp(ZOOM_IN_NEW_START_SCALE, 1f, p)
                                        scaleX = scale
                                        scaleY = scale
                                        alpha = 1f
                                    } else {
                                        val scale = lerp(ZOOM_OUT_NEW_START_SCALE, 1f, p)
                                        scaleX = scale
                                        scaleY = scale
                                        alpha = p
                                    }
                                }

                                isPinching || animatedPinchScale != 1f -> {
                                    val scale = animatedPinchScale
                                    scaleX = scale
                                    scaleY = scale
                                    transformOrigin = TransformOrigin(0.5f, pinchCentroidFraction)
                                }
                            }
                        }
                        .then(
                            if (onGridScaleChange != null) {
                                Modifier.drawWithContent {
                                    if (shouldRecordSnapshot) {
                                        snapshotLayer.record {
                                            this@drawWithContent.drawContent()
                                        }
                                        snapshotRecorded[0] = true
                                        drawLayer(snapshotLayer)
                                    } else {
                                        drawContent()
                                    }
                                }
                            } else {
                                Modifier
                            },
                        )
                        .then(
                            if (listTestTag != null) Modifier.testTag(listTestTag) else Modifier,
                        ),
                    contentPadding = PaddingValues(
                        start = startPaddingDp,
                        top = topPaddingDp.dp,
                        end = endPaddingDp,
                        bottom = bottomPaddingDp.dp,
                    ),
                ) {
                    if (leadingContent != null) {
                        item(key = "leading_content", contentType = "leading_content") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onSizeChanged { leadingContentHeightPx = it.height },
                            ) {
                                leadingContent()
                            }
                        }
                    }

                    if (layout.isEmpty) {
                        item(
                            key = if (isSyncing) "syncing_grid" else "empty_grid",
                            contentType = if (isSyncing) "syncing" else "empty",
                        ) {
                            Box(
                                modifier = (
                                    if (leadingContent == null) {
                                        Modifier.fillParentMaxSize()
                                    } else {
                                        Modifier
                                            .fillParentMaxHeight(0.6f)
                                            .fillMaxWidth()
                                    }
                                    ).padding(32.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isSyncing) {
                                    CircularProgressIndicator()
                                } else {
                                    emptyContent()
                                }
                            }
                        }
                    } else {
                        itemsIndexed(
                            items = layout.rows,
                            key = { _, item -> item.id },
                            contentType = { _, item ->
                                if (item is MonthHeaderUiItem) "header" else "row"
                            },
                        ) { index, item ->
                            val cascadeModifier =
                                if (enablePullCascade &&
                                    pullToRefreshState != null &&
                                    index < CASCADE_ROW_LIMIT
                                ) {
                                    Modifier.pullCascadeGraphicsLayer(
                                        index = index,
                                        pullState = pullToRefreshState,
                                        scaleRows = item is TimelineRowUiItem,
                                    )
                                } else {
                                    Modifier
                                }
                            when (item) {
                                is MonthHeaderUiItem -> MonthHeader(
                                    item = item,
                                    heightDp = layout.headerHeightDp,
                                    modifier = cascadeModifier,
                                )

                                is TimelineRowUiItem -> TimelineRow(
                                    item = item,
                                    baseUrl = baseUrl,
                                    isScrubbing = isScrubbing,
                                    isPinchGating = isPinchGating,
                                    hiddenMediaId = hiddenMediaId,
                                    imageRevisions = imageRevisions,
                                    onMediaClick = onMediaClick,
                                    modifier = cascadeModifier,
                                    uploadStates = uploadStates,
                                    selection = selection,
                                    isSelectionMode = isSelectionMode,
                                    onToggleSelection = onToggleSelection,
                                )
                            }
                        }
                    }
                }
            }

            if (!layout.isEmpty) {
                if (showDatePill && layout.supportsDateLabels) {
                    FloatingDatePillOverlay(
                        layout = layout,
                        listState = listState,
                        topPadding = datePillTopPadding,
                        topBarHeight = topBarHeight,
                        topBarVisible = topBarVisible,
                        leadingItemCount = leadingItemCount,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }

                val hasOverflow =
                    leadingContentHeightDp + layout.totalHeightDp + topPaddingDp + bottomPaddingDp >
                        viewportHeightDp
                if (showScrubber && hasOverflow && !isDragSelecting) {
                    TimelineScrubber(
                        layout = layout,
                        listState = listState,
                        viewportHeightDp = viewportHeightDp,
                        topPaddingDp = topPaddingDp,
                        bottomPaddingDp = bottomPaddingDp,
                        leadingItemCount = leadingItemCount,
                        leadingContentHeightDp = leadingContentHeightDp,
                        enabled = !isPinching,
                        onScrubbingChanged = { isScrubbing = it },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(
                                top = topPaddingDp.dp,
                                end = endPaddingDp,
                                bottom = bottomPaddingDp.dp,
                            )
                            .then(
                                if (scrubberTestTag != null) {
                                    Modifier.testTag(scrubberTestTag)
                                } else {
                                    Modifier
                                },
                            ),
                    )
                }
            }
        }
    }
}

private fun Modifier.pullCascadeGraphicsLayer(
    index: Int,
    pullState: PullToRefreshState,
    scaleRows: Boolean,
): Modifier = graphicsLayer {
    val progress = pullState.pullProgress
    if (progress > 0f) {
        val clamped = progress.coerceAtMost(1.35f)
        translationY = index * CASCADE_STEP_DP.dp.toPx() * clamped
        if (scaleRows) {
            val scale = 1f - 0.015f * clamped.coerceAtMost(1.1f)
            scaleX = scale
            scaleY = scale
        }
    }
}

private const val EXTRA_BOTTOM_PADDING_DP = 24f
private const val CASCADE_ROW_LIMIT = 8
private const val CASCADE_STEP_DP = 3f

/** Focal row captured before a pinch step, re-applied once the matching layout lands. */
private data class PinchAnchor(
    val mediaId: String,
    val rowTopInViewportPx: Int,
    val targetGridScale: TimelineGridScale,
)

private class PendingGridTransition(
    val targetGridScale: TimelineGridScale,
    val zoomIn: Boolean,
    val startOldScale: Float,
    val centroidFraction: Float,
) {
    val progress = Animatable(0f)
}

private fun lerp(start: Float, stop: Float, fraction: Float): Float = start + (stop - start) * fraction

private fun spanOf(pressed: List<PointerInputChange>): Float = if (pressed.size < 2) 0f else (pressed[0].position - pressed[1].position).getDistance()

private fun centroidOf(pressed: List<PointerInputChange>): Offset {
    var x = 0f
    var y = 0f
    pressed.forEach {
        x += it.position.x
        y += it.position.y
    }
    return Offset(x / pressed.size, y / pressed.size)
}

private fun centroidFractionOf(
    pressed: List<PointerInputChange>,
    heightPx: Float,
): Float = if (heightPx <= 0f) 0.5f else (centroidOf(pressed).y / heightPx).coerceIn(0f, 1f)

/** Span change that steps one grid scale up or down. */
private const val PINCH_ZOOM_IN_RATIO = 1.18f
private const val PINCH_ZOOM_OUT_RATIO = 0.84f

/** Preview scale limits before the breakpoint commits (subtle rubber-band at min/max scales). */
private const val MIN_PINCH_PREVIEW_SCALE = 0.94f
private const val MIN_EDGE_RUBBER_SCALE = 0.97f
private const val MAX_EDGE_RUBBER_SCALE = 1.04f

/** Crossfade + scale parameters once a zoom breakpoint lands. */
private const val PINCH_TRANSITION_DURATION_MS = 240
private const val ZOOM_IN_OLD_END_SCALE = 1.38f
private const val ZOOM_IN_NEW_START_SCALE = 0.90f
private const val ZOOM_OUT_OLD_END_SCALE = 0.84f
private const val ZOOM_OUT_NEW_START_SCALE = 1.16f

/** Loads resume this long after the last scale step, while the fingers still rest on screen. */
private const val PINCH_GATE_MS = 120L

/** Drag-to-select: start auto-scrolling when the finger approaches the visible viewport edge. */
private const val AUTO_SCROLL_EDGE_DP = 64f
private const val AUTO_SCROLL_INSET_MARGIN_DP = 24f
private const val AUTO_SCROLL_STEP_DP = 10f
