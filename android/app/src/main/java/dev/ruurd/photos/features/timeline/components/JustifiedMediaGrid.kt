package dev.ruurd.photos.features.timeline.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
sta import androidx.compose.foundation.layout.calculateEndPadding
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.MonthHeaderUiItem
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.TimelineRowUiItem
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.features.main.components.PullToRefreshState
import dev.ruurd.photos.features.main.components.pullToRefresh
import kotlinx.collections.immutable.ImmutableMap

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
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current

    var isScrubbing by remember { mutableStateOf(false) }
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
    val topPaddingDp = contentPadding.calculateTopPadding().value
    val bottomPaddingDp = contentPadding.calculateBottomPadding().value + EXTRA_BOTTOM_PADDING_DP

    LaunchedEffect(containerWidthPx, horizontalPaddingPx, density.density) {
        if (containerWidthPx > 0) {
            currentOnViewportChanged(
                (containerWidthPx - horizontalPaddingPx).coerceAtLeast(0),
                density.density,
            )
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
                        isScrubbing = isScrubbing,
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
            LazyColumn(
                state = listState,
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
                                hiddenMediaId = hiddenMediaId,
                                imageRevisions = imageRevisions,
                                onMediaClick = onMediaClick,
                                modifier = cascadeModifier,
                                uploadStates = uploadStates,
                            )
                        }
                    }
                }
            }

            if (!layout.isEmpty) {
                if (showDatePill && layout.supportsDateLabels) {
                    FloatingDatePillOverlay(
                        layout = layout,
                        listState = listState,
                        topPadding = contentPadding.calculateTopPadding(),
                        topBarHeight = topBarHeight,
                        topBarVisible = topBarVisible,
                        leadingItemCount = leadingItemCount,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }

                val hasOverflow =
                    leadingContentHeightDp + layout.totalHeightDp + topPaddingDp + bottomPaddingDp >
                        viewportHeightDp
                if (showScrubber && hasOverflow) {
                    TimelineScrubber(
                        layout = layout,
                        listState = listState,
                        viewportHeightDp = viewportHeightDp,
                        topPaddingDp = topPaddingDp,
                        bottomPaddingDp = bottomPaddingDp,
                        leadingItemCount = leadingItemCount,
                        leadingContentHeightDp = leadingContentHeightDp,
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
