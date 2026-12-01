package dev.ruurd.photos.features.timeline

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.MonthHeaderUiItem
import dev.ruurd.photos.domain.model.TimelineRowUiItem
import dev.ruurd.photos.features.main.components.PullToRefreshState
import dev.ruurd.photos.features.main.components.pullToRefresh
import dev.ruurd.photos.features.timeline.components.EmptyTimeline
import dev.ruurd.photos.features.timeline.components.FloatingDatePillOverlay
import dev.ruurd.photos.features.timeline.components.MonthHeader
import dev.ruurd.photos.features.timeline.components.TimelineRow
import dev.ruurd.photos.features.timeline.components.TimelineScrubber
import dev.ruurd.photos.features.timeline.components.TimelineTopPinEffect

/**
 * Read-only justified timeline: a `LazyColumn` of typed month headers and precomputed photo rows,
 * plus the right-edge scrubber and floating scroll date pill.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TimelineScreen(
    viewModel: TimelineViewModel,
    baseUrl: String,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    topBarHeight: Dp = 0.dp,
    topBarVisible: Boolean = true,
    isSyncing: Boolean = false,
    pullToRefreshState: PullToRefreshState? = null,
    hiddenMediaId: String? = null,
    onMediaClick: (
        mediaId: String,
        sourceRect: Rect?,
        sourceCorners: TileCornerRadii,
    ) -> Unit = { _, _, _ -> },
) {
    val uiState by viewModel.uiState.collectAsState()
    val imageRevisions by viewModel.imageRevisions.collectAsState()
    val uploadStates by viewModel.uploadStates.collectAsState()
    val layout = uiState.layout
    val density = LocalDensity.current

    var isScrubbing by remember { mutableStateOf(false) }
    var viewportHeightDp by remember { mutableFloatStateOf(0f) }

    DisposableEffect(pullToRefreshState) {
        onDispose { pullToRefreshState?.reset() }
    }

    TimelineTopPinEffect(
        listState = listState,
        layout = layout,
    )

    val isEmptyState = !uiState.isLoading && layout.isEmpty && !isSyncing

    val activity = LocalActivity.current
    val hasContent = !uiState.isLoading && layout.rows.isNotEmpty()
    LaunchedEffect(hasContent) {
        if (hasContent) {
            withFrameNanos { }
            activity?.reportFullyDrawn()
        }
    }

    val topPaddingDp = contentPadding.calculateTopPadding().value
    val bottomPaddingDp = contentPadding.calculateBottomPadding().value + EXTRA_BOTTOM_PADDING_DP

    Box(
        modifier = modifier
            .fillMaxSize()
            .pullToRefresh(
                state = pullToRefreshState,
                listState = listState,
                isEmpty = isEmptyState,
                isScrubbing = isScrubbing,
            )
            .semantics { testTagsAsResourceId = true }
            .onSizeChanged {
                viewModel.onViewportChanged(it.width, density.density)
                viewportHeightDp = with(density) { it.height.toDp().value }
            },
    ) {
        when {
            uiState.isLoading || (layout.isEmpty && isSyncing) -> {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }

            layout.isEmpty -> {
                EmptyTimeline(
                    contentPadding = contentPadding,
                    pullToRefreshState = pullToRefreshState,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val offset = pullToRefreshState?.contentOffsetPx ?: 0f
                            if (offset != 0f) {
                                translationY = offset
                            }
                        }
                        .testTag("timeline_list"),
                    contentPadding = PaddingValues(
                        top = topPaddingDp.dp,
                        bottom = bottomPaddingDp.dp,
                    ),
                ) {
                    itemsIndexed(
                        items = layout.rows,
                        key = { _, item -> item.id },
                        contentType = { _, item ->
                            if (item is MonthHeaderUiItem) "header" else "row"
                        },
                    ) { index, item ->
                        val cascadeModifier =
                            if (pullToRefreshState != null && index < CASCADE_ROW_LIMIT) {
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

                FloatingDatePillOverlay(
                    layout = layout,
                    listState = listState,
                    topPadding = contentPadding.calculateTopPadding(),
                    topBarHeight = topBarHeight,
                    topBarVisible = topBarVisible,
                    modifier = Modifier.align(Alignment.TopCenter),
                )

                if (layout.totalHeightDp + topPaddingDp + bottomPaddingDp > viewportHeightDp) {
                    TimelineScrubber(
                        layout = layout,
                        listState = listState,
                        viewportHeightDp = viewportHeightDp,
                        topPaddingDp = topPaddingDp,
                        bottomPaddingDp = bottomPaddingDp,
                        onScrubbingChanged = { isScrubbing = it },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(top = topPaddingDp.dp, bottom = bottomPaddingDp.dp)
                            .testTag("timeline_scrubber"),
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
