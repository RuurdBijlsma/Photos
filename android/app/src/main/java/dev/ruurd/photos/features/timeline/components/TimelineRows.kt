package dev.ruurd.photos.features.timeline.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.common.MediaSelectionState
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.MonthHeaderUiItem
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.TimelineRowUiItem
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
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
    leadingItemCount: Int = 0,
) {
    val topBufferPx = with(LocalDensity.current) { DATE_PILL_TOP_BUFFER_DP.dp.roundToPx() }

    val datePillLabel by remember(layout, listState, topBufferPx, leadingItemCount) {
        derivedStateOf {
            if (!layout.supportsDateLabels || layout.isEmpty) {
                null
            } else {
                val firstIndex = listState.firstVisibleItemIndex
                if (firstIndex < leadingItemCount) {
                    null
                } else {
                    val gridRowIndex = firstIndex - leadingItemCount
                    val isScrolledPastTop = gridRowIndex > 0 ||
                        listState.firstVisibleItemScrollOffset > topBufferPx
                    if (!isScrolledPastTop) null else layout.dateLabelAt(gridRowIndex)
                }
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
    isPinchGating: Boolean = false,
    uploadStates: ImmutableMap<String, UploadTileState> = persistentMapOf(),
    isOnline: Boolean = true,
    selection: State<MediaSelectionState>? = null,
    isSelectionMode: Boolean = false,
    onToggleSelection: (String) -> Unit = {},
) {
    val cornerRadiusDp = PhotosRadii.Card.value
    val hasBottomCorners = item.isLastOfSection || item.hasSteppedBottomEnd

    Box(
        modifier = modifier.padding(
            bottom = if (item.isLastOfSection) 0.dp else ITEM_GAP_DP.dp,
        ),
    ) {
        Row(
            modifier = Modifier.height(item.heightDp.dp),
            horizontalArrangement = Arrangement.spacedBy(ITEM_GAP_DP.dp),
        ) {
            item.items.forEachIndexed { index, gridItem ->
                val isFirstInRow = index == 0
                val isLastInRow = index == item.items.lastIndex
                val hasAnyCorner = (item.isFirstOfSection && (isFirstInRow || isLastInRow)) ||
                    (hasBottomCorners && isLastInRow) ||
                    (item.isLastOfSection && isFirstInRow)
                val cornerRadii = if (!hasAnyCorner) {
                    TileCornerRadii.Zero
                } else {
                    remember(
                        item.isFirstOfSection,
                        item.isLastOfSection,
                        hasBottomCorners,
                        isFirstInRow,
                        isLastInRow,
                        cornerRadiusDp,
                    ) {
                        TileCornerRadii(
                            topStartDp = if (item.isFirstOfSection && isFirstInRow) cornerRadiusDp else 0f,
                            topEndDp = if (item.isFirstOfSection && isLastInRow) cornerRadiusDp else 0f,
                            bottomEndDp = if (hasBottomCorners && isLastInRow) cornerRadiusDp else 0f,
                            bottomStartDp = if (item.isLastOfSection && isFirstInRow) cornerRadiusDp else 0f,
                        )
                    }
                }
                // Per-id derived state: a toggle only recomposes the tile whose flag changed.
                val isSelected = remember(selection, gridItem.id) {
                    derivedStateOf {
                        selection?.value?.selectedIds?.contains(gridItem.id) == true
                    }
                }
                val onTileClick = remember(
                    gridItem.id,
                    isSelectionMode,
                    cornerRadii,
                    onToggleSelection,
                    onMediaClick,
                ) {
                    { rect: Rect? ->
                        if (isSelectionMode) {
                            onToggleSelection(gridItem.id)
                        } else {
                            onMediaClick(gridItem.id, rect, cornerRadii)
                        }
                    }
                }
                TimelineTile(
                    item = gridItem,
                    heightDp = item.heightDp,
                    thumbnailTargetHeightPx = item.thumbnailTargetHeightPx,
                    baseUrl = baseUrl,
                    isGatingLoads = isScrubbing || isPinchGating,
                    isHidden = hiddenMediaId == gridItem.id,
                    cornerRadii = cornerRadii,
                    imageRevision = imageRevisions[gridItem.id] ?: 0,
                    uploadState = uploadStates[gridItem.id],
                    isOnline = isOnline,
                    isSelected = isSelected,
                    isSelectionMode = isSelectionMode,
                    onClick = onTileClick,
                )
            }
        }
    }
}

private val ITEM_GAP_DP = CalculateTimelineLayoutUseCase.ITEM_GAP_DP
private const val DATE_PILL_TOP_BUFFER_DP = 180f
