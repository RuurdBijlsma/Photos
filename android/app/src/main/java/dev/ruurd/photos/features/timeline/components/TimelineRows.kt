package dev.ruurd.photos.features.timeline.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.MonthHeaderUiItem
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.TimelineRowUiItem
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.features.main.components.PullToRefreshState
import dev.ruurd.photos.ui.theme.MontserratFontFamily
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf

@Composable
internal fun FloatingDatePillOverlay(
    layout: TimelineLayoutIndex,
    listState: LazyListState,
    topPadding: Dp,
    topBarHeight: Dp,
    topBarVisible: Boolean,
    modifier: Modifier = Modifier,
) {
    val topBufferPx = with(LocalDensity.current) { DATE_PILL_TOP_BUFFER_DP.dp.roundToPx() }

    val datePillLabel by remember(layout, listState, topBufferPx) {
        derivedStateOf {
            val isScrolledPastTop = listState.firstVisibleItemIndex > 0 ||
                listState.firstVisibleItemScrollOffset > topBufferPx
            if (!isScrolledPastTop || layout.isEmpty) {
                null
            } else {
                layout.dateLabelAt(listState.firstVisibleItemIndex)
            }
        }
    }

    val statusBarOnlyTopDp = (topPadding - topBarHeight).coerceAtLeast(0.dp)
    val datePillTopOffset = animateDpAsState(
        targetValue = if (topBarVisible) topPadding + 8.dp else statusBarOnlyTopDp + 8.dp,
        label = "date_pill_top_offset",
    )

    AnimatedVisibility(
        visible = datePillLabel != null,
        enter = fadeIn() + slideInVertically { -it / 2 },
        exit = fadeOut() + slideOutVertically { -it / 2 },
        modifier = modifier.offset { IntOffset(0, datePillTopOffset.value.roundToPx()) },
    ) {
        var lastLabel by remember { mutableStateOf("") }
        datePillLabel?.let { lastLabel = it }
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
        ) {
            Text(
                text = lastLabel,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontFamily = MontserratFontFamily,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
internal fun MonthHeader(
    item: MonthHeaderUiItem,
    heightDp: Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 10.dp),
        contentAlignment = Alignment.BottomStart,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.alignByBaseline(),
            )
            item.yearLabel?.let { year ->
                Text(
                    text = year,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
    }
}

@Composable
internal fun TimelineRow(
    item: TimelineRowUiItem,
    baseUrl: String,
    isScrubbing: Boolean,
    hiddenMediaId: String?,
    imageRevisions: ImmutableMap<String, Int>,
    onMediaClick: (mediaId: String, sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    modifier: Modifier = Modifier,
    uploadStates: ImmutableMap<String, UploadTileState> = persistentMapOf(),
) {
    val shape = RoundedCornerShape(
        topStart = if (item.isFirstOfMonth) PhotosRadii.Card else 0.dp,
        topEnd = if (item.isFirstOfMonth) PhotosRadii.Card else 0.dp,
        bottomStart = if (item.isLastOfMonth) PhotosRadii.Card else 0.dp,
        bottomEnd = if (item.isLastOfMonth) PhotosRadii.Card else 0.dp,
    )
    val cornerRadiusDp = PhotosRadii.Card.value

    Box(
        modifier = modifier.padding(
            bottom = if (item.isLastOfMonth) 0.dp else ITEM_GAP_DP.dp,
        ),
    ) {
        Row(
            modifier = Modifier
                .height(item.heightDp.dp)
                .clip(shape),
            horizontalArrangement = Arrangement.spacedBy(ITEM_GAP_DP.dp),
        ) {
            item.items.forEachIndexed { index, gridItem ->
                val isFirstInRow = index == 0
                val isLastInRow = index == item.items.lastIndex
                val cornerRadii = remember(
                    item.isFirstOfMonth,
                    item.isLastOfMonth,
                    isFirstInRow,
                    isLastInRow,
                    cornerRadiusDp,
                ) {
                    TileCornerRadii(
                        topStartDp = if (item.isFirstOfMonth && isFirstInRow) cornerRadiusDp else 0f,
                        topEndDp = if (item.isFirstOfMonth && isLastInRow) cornerRadiusDp else 0f,
                        bottomEndDp = if (item.isLastOfMonth && isLastInRow) cornerRadiusDp else 0f,
                        bottomStartDp = if (item.isLastOfMonth && isFirstInRow) cornerRadiusDp else 0f,
                    )
                }
                TimelineTile(
                    item = gridItem,
                    heightDp = item.heightDp,
                    thumbnailTargetHeightPx = item.thumbnailTargetHeightPx,
                    baseUrl = baseUrl,
                    isScrubbing = isScrubbing,
                    isHidden = hiddenMediaId == gridItem.id,
                    cornerRadii = cornerRadii,
                    imageRevision = imageRevisions[gridItem.id] ?: 0,
                    uploadState = uploadStates[gridItem.id],
                    onClick = { rect -> onMediaClick(gridItem.id, rect, cornerRadii) },
                )
            }
        }
    }
}

@Composable
internal fun EmptyTimeline(
    contentPadding: PaddingValues,
    pullToRefreshState: PullToRefreshState?,
    modifier: Modifier = Modifier,
) {
    val emptyListState = rememberLazyListState()
    LazyColumn(
        state = emptyListState,
        contentPadding = contentPadding,
        modifier = modifier.graphicsLayer {
            val offset = pullToRefreshState?.contentOffsetPx ?: 0f
            if (offset != 0f) {
                translationY = offset
            }
        },
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillParentMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "No photos yet.\nBacked-up photos and camera folders will appear here.",
                    style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private val ITEM_GAP_DP = CalculateTimelineLayoutUseCase.ITEM_GAP_DP
private const val DATE_PILL_TOP_BUFFER_DP = 180f
