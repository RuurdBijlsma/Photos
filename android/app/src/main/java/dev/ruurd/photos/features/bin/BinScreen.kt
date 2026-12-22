package dev.ruurd.photos.features.bin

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
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import dev.ruurd.photos.features.deletion.PermanentDeleteConfirmDialog
import dev.ruurd.photos.features.deletion.permanentDeleteMessage
import dev.ruurd.photos.features.deletion.permanentDeleteTitle
import dev.ruurd.photos.features.main.components.rememberPullToRefreshState
import dev.ruurd.photos.features.timeline.components.BinSelectionChrome
import dev.ruurd.photos.features.timeline.components.JustifiedMediaGrid
import dev.ruurd.photos.features.timeline.components.PendingScrollSignal
import dev.ruurd.photos.features.timeline.components.SelectionBottomSheetPeekHeight
import dev.ruurd.photos.features.timeline.components.rememberTimelineLazyListState
import dev.ruurd.photos.features.timeline.components.scrollToMediaIfNeeded
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.launch
import java.text.NumberFormat

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BinScreen(
    viewModel: BinViewModel,
    onBack: () -> Unit,
    onMediaClick: (mediaId: String, sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    modifier: Modifier = Modifier,
    hiddenMediaId: String? = null,
    pendingScrollSignal: PendingScrollSignal? = null,
) {
    val uiState by viewModel.uiState.collectAsState()
    val imageRevisions by viewModel.imageRevisions.collectAsState()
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

    var showDeleteSelectionConfirm by remember { mutableStateOf(false) }
    var pendingDeleteCount by remember { mutableIntStateOf(0) }
    var showEmptyBinConfirm by remember { mutableStateOf(false) }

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
                    leadingItemCount = BIN_HEADER_ITEM_COUNT,
                )
                pendingScrollSignal.clear()
            }
        }
    }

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
            uploadStates = persistentMapOf(),
            onViewportChanged = viewModel::onViewportChanged,
            onMediaClick = onMediaClick,
            gridScale = layout.gridScale,
            onGridScaleChange = viewModel::previewGridScale,
            onGridScaleCommit = viewModel::commitGridScale,
            contentPadding = PaddingValues(
                top = statusBarHeight + BinTopBarHeight + 4.dp,
                bottom = navBarBottom +
                    if (isSelectionMode) SelectionBottomSheetPeekHeight else 0.dp,
            ),
            topBarHeight = BinTopBarHeight,
            topBarVisible = !isSelectionMode,
            isSyncing = uiState.isRefreshing,
            isOnline = uiState.isOnline,
            showDatePill = false,
            pullToRefreshState = pullToRefreshState,
            hiddenMediaId = hiddenMediaId,
            leadingContent = {
                BinHeaderCard(
                    itemCount = uiState.itemCount,
                    showEmptyBin = uiState.itemCount > 0 &&
                        uiState.allowFileDeletion &&
                        uiState.isOnline,
                    isEmptyBinEnabled = !uiState.isMutating,
                    onEmptyBin = { showEmptyBinConfirm = true },
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                )
            },
            emptyContent = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.size(56.dp),
                    )
                    Text(
                        text = uiState.errorMessage ?: "Bin is empty",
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

        BinStatusBarScrim(
            statusBarHeight = statusBarHeight,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        AnimatedVisibility(
            visible = !isSelectionMode,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            BinTopBar(onBack = onBack)
        }

        if (isSelectionMode) {
            BinSelectionChrome(
                selection = selectionState,
                isOnline = uiState.isOnline,
                isBusy = uiState.isMutating,
                allowFileDeletion = uiState.allowFileDeletion,
                onRestore = {
                    coroutineScope.launch { viewModel.restoreSelection() }
                },
                onDeletePermanently = {
                    pendingDeleteCount = selectionState.value.selectedIds.size
                    showDeleteSelectionConfirm = true
                },
                onSelectAll = viewModel::selectAll,
                onClear = viewModel::clearSelection,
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

    if (showEmptyBinConfirm) {
        PermanentDeleteConfirmDialog(
            title = "Empty Bin?",
            message = permanentDeleteMessage(uiState.itemCount),
            confirmLabel = "Empty Bin",
            isBusy = uiState.isMutating,
            onDismiss = { if (!uiState.isMutating) showEmptyBinConfirm = false },
            onConfirm = {
                if (!uiState.isMutating) {
                    coroutineScope.launch {
                        viewModel.emptyBin()
                        showEmptyBinConfirm = false
                    }
                }
            },
        )
    }

    if (showDeleteSelectionConfirm) {
        PermanentDeleteConfirmDialog(
            title = permanentDeleteTitle(pendingDeleteCount),
            message = permanentDeleteMessage(pendingDeleteCount),
            confirmLabel = "Delete permanently",
            isBusy = uiState.isMutating,
            onDismiss = { if (!uiState.isMutating) showDeleteSelectionConfirm = false },
            onConfirm = {
                if (!uiState.isMutating) {
                    coroutineScope.launch {
                        viewModel.hardDeleteSelection()
                        showDeleteSelectionConfirm = false
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BinTopBar(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TopAppBar(
        title = {
            Text(
                text = "Bin",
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
private fun BinHeaderCard(
    itemCount: Int,
    showEmptyBin: Boolean,
    isEmptyBinEnabled: Boolean,
    onEmptyBin: () -> Unit,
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
                    imageVector = Icons.Outlined.Delete,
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
                    text = "Bin",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = countLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showEmptyBin) {
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(
                    onClick = onEmptyBin,
                    enabled = isEmptyBinEnabled,
                    contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                ) {
                    Text("Empty Bin")
                }
            }
        }
    }
}

@Composable
private fun BinStatusBarScrim(
    statusBarHeight: Dp,
    modifier: Modifier = Modifier,
) {
    if (statusBarHeight <= 0.dp) return
    val scrimColor = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarHeight + BIN_STATUS_BAR_SCRIM_TAIL)
            .background(
                Brush.verticalGradient(
                    0.0f to scrimColor.copy(alpha = 0.95f),
                    0.65f to scrimColor.copy(alpha = 0.55f),
                    1.0f to Color.Transparent,
                ),
            ),
    )
}

private val BinTopBarHeight = 64.dp
private val BIN_STATUS_BAR_SCRIM_TAIL = 24.dp
private const val BIN_HEADER_ITEM_COUNT = 1
