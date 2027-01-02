package dev.ruurd.photos.features.timeline

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.common.MediaSelectionState
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.features.main.components.PullToRefreshState
import dev.ruurd.photos.features.timeline.components.DailyCardsCarousel
import dev.ruurd.photos.features.timeline.components.JustifiedMediaGrid
import dev.ruurd.photos.features.timeline.components.TimelineTopPinEffect

/**
 * Read-only justified timeline: delegates grid layout, fast scrubber, and floating date pill to
 * [JustifiedMediaGrid] while retaining cold-start TTFD reporting and top-month pinning.
 */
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
    isOnline: Boolean = true,
    pullToRefreshState: PullToRefreshState? = null,
    hiddenMediaId: String? = null,
    onMediaClick: (
        mediaId: String,
        sourceRect: Rect?,
        sourceCorners: TileCornerRadii,
    ) -> Unit = { _, _, _ -> },
    onDailyCardClick: (cardId: Int) -> Unit = {},
    selection: State<MediaSelectionState>? = null,
    isSelectionMode: Boolean = false,
    onSelectionStart: (mediaId: String) -> Unit = {},
    onSelectionExtend: (mediaId: String) -> Unit = {},
    onToggleSelection: (mediaId: String) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val imageRevisions by viewModel.imageRevisions.collectAsState()
    val uploadStates by viewModel.uploadStates.collectAsState()
    val dailyCardsFlow = viewModel.dailyCards
    val dailyCards by dailyCardsFlow.collectAsState()
    val hasDailyCards = dailyCards.isNotEmpty()
    val layout = uiState.layout

    TimelineTopPinEffect(
        listState = listState,
        layout = layout,
        hasLeadingContent = hasDailyCards,
    )

    // Load daily cards strictly after Frame 1 so cold-start TTID is unaffected.
    LaunchedEffect(viewModel) {
        withFrameNanos { }
        viewModel.ensureDailyCardsLoaded()
    }

    val activity = LocalActivity.current
    val hasContent = !uiState.isLoading && layout.rows.isNotEmpty()
    LaunchedEffect(hasContent) {
        if (hasContent) {
            withFrameNanos { }
            activity?.reportFullyDrawn()
        }
    }

    val currentBaseUrl by rememberUpdatedState(baseUrl)
    val currentIsSelectionMode by rememberUpdatedState(isSelectionMode)
    val currentOnDailyCardClick by rememberUpdatedState(onDailyCardClick)
    val leadingContent: (@Composable () -> Unit)? = remember(hasDailyCards) {
        if (!hasDailyCards) {
            null
        } else {
            {
                val latestCards by dailyCardsFlow.collectAsState()
                DailyCardsCarousel(
                    cards = latestCards,
                    baseUrl = currentBaseUrl,
                    isSelectionMode = currentIsSelectionMode,
                    onCardClick = currentOnDailyCardClick,
                )
            }
        }
    }

    JustifiedMediaGrid(
        layout = layout,
        listState = listState,
        baseUrl = baseUrl,
        isLoading = uiState.isLoading,
        imageRevisions = imageRevisions,
        uploadStates = uploadStates,
        onViewportChanged = viewModel::onViewportChanged,
        onMediaClick = onMediaClick,
        gridScale = layout.gridScale,
        onGridScaleChange = viewModel::previewGridScale,
        onGridScaleCommit = viewModel::commitGridScale,
        contentPadding = contentPadding,
        topBarHeight = topBarHeight,
        topBarVisible = topBarVisible,
        isSyncing = isSyncing,
        isOnline = isOnline,
        hiddenMediaId = hiddenMediaId,
        pullToRefreshState = pullToRefreshState,
        enablePullCascade = true,
        listTestTag = "timeline_list",
        scrubberTestTag = "timeline_scrubber",
        leadingContent = leadingContent,
        selection = selection,
        isSelectionMode = isSelectionMode,
        onSelectionStart = onSelectionStart,
        onSelectionExtend = onSelectionExtend,
        onToggleSelection = onToggleSelection,
        emptyContent = {
            Text(
                text = "No photos yet.\nBacked-up photos and camera folders will appear here.",
                style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        modifier = modifier,
    )
}
