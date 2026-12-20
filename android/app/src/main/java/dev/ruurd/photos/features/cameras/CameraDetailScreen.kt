package dev.ruurd.photos.features.cameras

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.features.albums.AlbumPickerActions
import dev.ruurd.photos.features.albums.AlbumPickerUiState
import dev.ruurd.photos.features.main.components.rememberPullToRefreshState
import dev.ruurd.photos.features.timeline.components.JustifiedMediaGrid
import dev.ruurd.photos.features.timeline.components.PendingScrollSignal
import dev.ruurd.photos.features.timeline.components.SelectionBottomSheetPeekHeight
import dev.ruurd.photos.features.timeline.components.SelectionChrome
import dev.ruurd.photos.features.timeline.components.rememberTimelineLazyListState
import dev.ruurd.photos.features.timeline.components.scrollToMediaIfNeeded
import dev.ruurd.photos.ui.theme.PhotosRadii
import java.text.NumberFormat

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CameraDetailScreen(
    viewModel: CameraDetailViewModel,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    onBack: () -> Unit,
    onMediaClick: (mediaId: String, sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    modifier: Modifier = Modifier,
    hiddenMediaId: String? = null,
    pendingScrollSignal: PendingScrollSignal? = null,
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit = {},
    onOpenAlbum: (albumId: String) -> Unit = {},
    onAlbumCreated: (albumId: String) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val imageRevisions by viewModel.imageRevisions.collectAsState()
    val uploadStates by viewModel.uploadStates.collectAsState()
    val layout = uiState.layout
    val listState = rememberTimelineLazyListState()
    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val selectionState = viewModel.selection.state.collectAsState()
    val isSelectionMode by remember(selectionState) {
        derivedStateOf { selectionState.value.isSelectionMode }
    }

    val pullToRefreshState = rememberPullToRefreshState(
        isOnline = uiState.isOnline,
        isRefreshing = uiState.isRefreshing,
        onRefresh = viewModel::refresh,
        onOfflineRefresh = viewModel::refresh,
    )

    BackHandler(enabled = isSelectionMode) {
        viewModel.clearSelection()
    }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    if (pendingScrollSignal != null) {
        val latestLayout by rememberUpdatedState(layout)
        LaunchedEffect(pendingScrollSignal, uiState.isLoading) {
            if (uiState.isLoading) return@LaunchedEffect
            pendingScrollSignal.requests.collect { mediaId ->
                listState.scrollToMediaIfNeeded(
                    mediaId = mediaId,
                    layout = latestLayout,
                    leadingItemCount = CAMERA_DETAIL_HEADER_ITEM_COUNT,
                )
                pendingScrollSignal.clear()
            }
        }
    }

    val displayModel = uiState.model.trim().ifEmpty { "Unknown Model" }
    val displayMake = uiState.make.trim().ifEmpty { "Unknown Brand" }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        JustifiedMediaGrid(
            layout = layout,
            listState = listState,
            baseUrl = uiState.serverUrl,
            isLoading = uiState.isLoading,
            imageRevisions = imageRevisions,
            uploadStates = uploadStates,
            onViewportChanged = viewModel::onViewportChanged,
            onMediaClick = onMediaClick,
            gridScale = TimelineGridScale.JUSTIFIED_SMALL,
            onGridScaleChange = null,
            contentPadding = PaddingValues(
                top = statusBarHeight + CameraDetailTopBarHeight + 4.dp,
                bottom = navBarBottom +
                    if (isSelectionMode) SelectionBottomSheetPeekHeight else 0.dp,
            ),
            topBarHeight = CameraDetailTopBarHeight,
            topBarVisible = !isSelectionMode,
            isSyncing = uiState.isRefreshing,
            isOnline = uiState.isOnline,
            pullToRefreshState = pullToRefreshState,
            hiddenMediaId = hiddenMediaId,
            leadingContent = {
                CameraHeaderCard(
                    make = displayMake,
                    model = displayModel,
                    itemCount = uiState.itemCount,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                )
            },
            emptyContent = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CameraAlt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.size(56.dp),
                    )
                    Text(
                        text = uiState.errorMessage ?: "No media found for this camera",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (uiState.errorMessage != null) {
                        OutlinedButton(onClick = viewModel::refresh) {
                            Text("Retry")
                        }
                    }
                }
            },
            selection = selectionState,
            isSelectionMode = isSelectionMode,
            onSelectionStart = viewModel::startSelection,
            onSelectionExtend = viewModel::extendSelectionTo,
            onToggleSelection = viewModel::toggleSelection,
            modifier = Modifier.fillMaxSize(),
        )

        CameraStatusBarScrim(
            statusBarHeight = statusBarHeight,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        AnimatedVisibility(
            visible = !isSelectionMode,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            CameraDetailTopBar(
                title = displayModel,
                isRefreshing = uiState.isRefreshing,
                onBack = onBack,
            )
        }

        if (isSelectionMode) {
            SelectionChrome(
                selection = selectionState,
                summary = viewModel::selectionSummary,
                snackbarHostState = snackbarHostState,
                snackbarScope = coroutineScope,
                albumPickerState = albumPickerState,
                albumPickerActions = albumPickerActions,
                onShare = viewModel::shareSelection,
                onBackUp = viewModel::backUpSelection,
                onDelete = viewModel::deleteSelection,
                isOnline = uiState.isOnline,
                onUndoAvailable = onUndoAvailable,
                onSelectAll = viewModel::selectAll,
                onClear = viewModel::clearSelection,
                onOpenAlbum = onOpenAlbum,
                onAlbumCreated = onAlbumCreated,
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    bottom = if (isSelectionMode) SelectionBottomSheetPeekHeight + 4.dp else 4.dp,
                    start = 16.dp,
                    end = 16.dp,
                ),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun CameraDetailTopBar(
    title: String,
    isRefreshing: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TopAppBar(
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                )
            }
        },
        actions = {
            if (isRefreshing) {
                Box(
                    modifier = Modifier.padding(end = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        },
        windowInsets = WindowInsets.statusBarsIgnoringVisibility,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
            actionIconContentColor = MaterialTheme.colorScheme.onBackground,
        ),
        modifier = modifier,
    )
}

@Composable
private fun CameraHeaderCard(
    make: String,
    model: String,
    itemCount: Int,
    modifier: Modifier = Modifier,
) {
    val countLabel = remember(itemCount) {
        val formatted = NumberFormat.getIntegerInstance().format(itemCount)
        if (itemCount == 1) "$formatted item" else "$formatted items"
    }

    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(PhotosRadii.NestedCard))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.CameraAlt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(30.dp),
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = model,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$make • $countLabel",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CameraStatusBarScrim(
    statusBarHeight: Dp,
    modifier: Modifier = Modifier,
) {
    if (statusBarHeight <= 0.dp) return
    val scrimColor = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarHeight + CAMERA_STATUS_BAR_SCRIM_TAIL)
            .background(
                Brush.verticalGradient(
                    0.0f to scrimColor.copy(alpha = 0.95f),
                    0.65f to scrimColor.copy(alpha = 0.55f),
                    1.0f to Color.Transparent,
                ),
            ),
    )
}

private val CameraDetailTopBarHeight = 64.dp
private val CAMERA_STATUS_BAR_SCRIM_TAIL = 24.dp
private const val CAMERA_DETAIL_HEADER_ITEM_COUNT = 1
