package dev.ruurd.photos.features.people

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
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
import kotlinx.coroutines.launch

@Composable
fun PersonDetailScreen(
    viewModel: PersonDetailViewModel,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    onBack: () -> Unit,
    onRedirectToPerson: (personId: String) -> Unit,
    onNavigateToPeople: () -> Unit,
    onMediaClick: (mediaId: String, sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    modifier: Modifier = Modifier,
    hiddenMediaId: String? = null,
    pendingScrollSignal: PendingScrollSignal? = null,
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit = {},
    onOpenAlbum: (albumId: String) -> Unit = {},
    onAlbumCreated: (albumId: String) -> Unit = {},
    onFindSimilar: ((cloudIds: List<String>) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsState()
    val imageRevisions by viewModel.imageRevisions.collectAsState()
    val uploadStates by viewModel.uploadStates.collectAsState()
    val editState by viewModel.editState.collectAsState()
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

    val editActions = remember {
        PeopleEditActions(
            onDraftChanged = viewModel::onEditDraftChanged,
            onConfirm = viewModel::onConfirmEdit,
            onDismiss = viewModel::onDismissEdit,
            onPickerSelected = viewModel::onPickerSelected,
            onRetryPeopleLoad = viewModel::onRetryEditPeopleLoad,
        )
    }

    val pullToRefreshState = rememberPullToRefreshState(
        isOnline = uiState.isOnline,
        isRefreshing = uiState.isRefreshing,
        onRefresh = viewModel::refresh,
        onOfflineRefresh = viewModel::refresh,
    )

    val currentOnRedirectToPerson by rememberUpdatedState(onRedirectToPerson)
    val currentOnNavigateToPeople by rememberUpdatedState(onNavigateToPeople)

    BackHandler(enabled = isSelectionMode) {
        viewModel.clearSelection()
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is PersonDetailEvent.ShowMessage -> {
                    coroutineScope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(event.message)
                    }
                }

                is PersonDetailEvent.RedirectToPerson -> {
                    currentOnRedirectToPerson(event.personId)
                }

                PersonDetailEvent.NavigateToPeople -> {
                    currentOnNavigateToPeople()
                }
            }
        }
    }

    if (pendingScrollSignal != null) {
        val latestLayout by rememberUpdatedState(layout)
        LaunchedEffect(pendingScrollSignal, uiState.isLoading) {
            if (uiState.isLoading) return@LaunchedEffect
            collectPersonPendingScroll(
                signal = pendingScrollSignal,
                currentLayout = { latestLayout },
                scrollToMedia = { mediaId, currentLayout, leadingItemCount ->
                    listState.scrollToMediaIfNeeded(mediaId, currentLayout, leadingItemCount)
                },
            )
        }
    }

    if (uiState.personMissing) {
        PersonMissingState(
            onBackToPeople = onNavigateToPeople,
            modifier = modifier,
        )
        return
    }

    if (uiState.person == null && !uiState.isLoading && uiState.errorMessage != null) {
        PersonInitialErrorState(
            message = uiState.errorMessage.orEmpty(),
            onRetry = viewModel::refresh,
            onBack = onBack,
            modifier = modifier,
        )
        return
    }

    val topBarTitle = uiState.person?.let { it.displayName ?: "Unnamed" } ?: "Person"
    val isInitialLoading = uiState.isLoading && uiState.person == null

    var headerBottomInWindowPx by remember { mutableStateOf(Int.MIN_VALUE) }
    val topBarBottomPx = with(LocalDensity.current) {
        (statusBarHeight + PERSON_DETAIL_TOP_BAR_HEIGHT).toPx().toInt()
    }
    // The name lives in the scrolling header; the top bar only repeats it once the
    // header has scrolled past the bar, so it never shows twice at once.
    val showTopBarTitle by remember(topBarBottomPx) {
        derivedStateOf {
            headerBottomInWindowPx != Int.MIN_VALUE && headerBottomInWindowPx <= topBarBottomPx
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
            isLoading = false,
            imageRevisions = imageRevisions,
            uploadStates = uploadStates,
            onViewportChanged = viewModel::onViewportChanged,
            onMediaClick = onMediaClick,
            gridScale = layout.gridScale,
            onGridScaleChange = viewModel::previewGridScale,
            onGridScaleCommit = viewModel::commitGridScale,
            contentPadding = PaddingValues(
                top = statusBarHeight + PERSON_DETAIL_TOP_BAR_HEIGHT + 4.dp,
                bottom = navBarBottom +
                    if (isSelectionMode) SelectionBottomSheetPeekHeight else 0.dp,
            ),
            topBarHeight = PERSON_DETAIL_TOP_BAR_HEIGHT,
            topBarVisible = !isSelectionMode,
            isSyncing = isInitialLoading || uiState.isRefreshing,
            isOnline = uiState.isOnline,
            pullToRefreshState = pullToRefreshState,
            hiddenMediaId = hiddenMediaId,
            leadingContent = {
                PersonHeader(
                    person = uiState.person,
                    baseUrl = uiState.serverUrl,
                    isOnline = uiState.isOnline,
                    isOfflineNotice = uiState.isOfflineNotice,
                    isUpdatingCover = uiState.isUpdatingCover,
                    isUnmerging = uiState.isUnmerging,
                    onEditName = viewModel::requestRename,
                    onSelectCover = viewModel::updateCover,
                    onUnmerge = viewModel::unmerge,
                    unmergeError = uiState.unmergeError,
                    onClearUnmergeError = viewModel::clearUnmergeError,
                    modifier = Modifier
                        .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                        .onGloballyPositioned {
                            headerBottomInWindowPx = it.boundsInWindow().bottom.toInt()
                        },
                )
            },
            emptyContent = {
                PersonEmptyContent()
            },
            selection = selectionState,
            isSelectionMode = isSelectionMode,
            onSelectionStart = viewModel::startSelection,
            onSelectionExtend = viewModel::extendSelectionTo,
            onToggleSelection = viewModel::toggleSelection,
            modifier = Modifier.fillMaxSize(),
        )

        PersonStatusBarScrim(
            statusBarHeight = statusBarHeight,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        AnimatedVisibility(
            visible = !isSelectionMode,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            PersonDetailTopBar(
                title = topBarTitle,
                showTitle = showTopBarTitle,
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
                onFindSimilar = onFindSimilar?.let { callback ->
                    {
                        val cloudIds = viewModel.selectedAnalyzedCloudIds()
                        if (cloudIds.isNotEmpty()) {
                            viewModel.clearSelection()
                            callback(cloudIds)
                        }
                    }
                },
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

    PeopleEditDialogHost(
        state = editState,
        actions = editActions,
        baseUrl = uiState.serverUrl,
        isOnline = uiState.isOnline,
    )
}

@Composable
private fun PersonEmptyContent(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.PhotoLibrary,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.size(56.dp),
        )
        Text(
            text = "No photos found",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun PersonMissingState(
    onBackToPeople: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        PersonDetailTopBar(
            title = "Person",
            showTitle = true,
            onBack = onBackToPeople,
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Person,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(56.dp),
                )
                Text(
                    text = "Person not found",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
                FilledTonalButton(onClick = onBackToPeople) {
                    Text("Back to People")
                }
            }
        }
    }
}

@Composable
private fun PersonInitialErrorState(
    message: String,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        PersonDetailTopBar(
            title = "Person",
            showTitle = true,
            onBack = onBack,
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CloudOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(52.dp),
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                FilledTonalButton(onClick = onRetry) {
                    Text("Try again")
                }
            }
        }
    }
}

@Composable
private fun PersonStatusBarScrim(
    statusBarHeight: Dp,
    modifier: Modifier = Modifier,
) {
    if (statusBarHeight <= 0.dp) return
    val scrimColor = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarHeight + PERSON_STATUS_BAR_SCRIM_TAIL)
            .background(
                Brush.verticalGradient(
                    0.0f to scrimColor.copy(alpha = 0.95f),
                    0.65f to scrimColor.copy(alpha = 0.55f),
                    1.0f to Color.Transparent,
                ),
            ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PersonDetailTopBar(
    title: String,
    showTitle: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TopAppBar(
        title = {
            AnimatedVisibility(
                visible = showTitle,
                enter = fadeIn(tween(200)) + slideInHorizontally(tween(200)) { -it / 6 },
                exit = fadeOut(tween(150)),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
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

internal suspend fun collectPersonPendingScroll(
    signal: PendingScrollSignal,
    currentLayout: () -> TimelineLayoutIndex,
    scrollToMedia: suspend (mediaId: String, layout: TimelineLayoutIndex, leadingItemCount: Int) -> Unit,
) {
    signal.requests.collect { mediaId ->
        scrollToMedia(mediaId, currentLayout(), PERSON_DETAIL_LEADING_ITEM_COUNT)
        signal.clear()
    }
}

private val PERSON_DETAIL_TOP_BAR_HEIGHT = 64.dp
private val PERSON_STATUS_BAR_SCRIM_TAIL = 24.dp
private const val PERSON_DETAIL_LEADING_ITEM_COUNT = 1
