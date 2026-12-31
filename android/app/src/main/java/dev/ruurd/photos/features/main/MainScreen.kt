package dev.ruurd.photos.features.main

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.core.permissions.MediaPermissions
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.CreateAlbumOutcome
import dev.ruurd.photos.domain.model.MediaAccessState
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.SyncState
import dev.ruurd.photos.domain.model.VisitedPlace
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.features.albums.AlbumPickerActions
import dev.ruurd.photos.features.albums.AlbumPickerUiState
import dev.ruurd.photos.features.folders.CollectionsTabContent
import dev.ruurd.photos.features.main.components.AvatarMenuSheet
import dev.ruurd.photos.features.main.components.FloatingBottomNav
import dev.ruurd.photos.features.main.components.FloatingBottomNavHeight
import dev.ruurd.photos.features.main.components.MainNavTab
import dev.ruurd.photos.features.main.components.PhotosTopBar
import dev.ruurd.photos.features.main.components.PhotosTopBarHeight
import dev.ruurd.photos.features.main.components.TopBarVisibilityState
import dev.ruurd.photos.features.main.components.rememberPullToRefreshState
import dev.ruurd.photos.features.main.components.rememberTopBarVisibilityState
import dev.ruurd.photos.features.search.SearchScreen
import dev.ruurd.photos.features.search.SearchViewModel
import dev.ruurd.photos.features.timeline.TimelineScreen
import dev.ruurd.photos.features.timeline.TimelineViewModel
import dev.ruurd.photos.features.timeline.components.PendingScrollSignal
import dev.ruurd.photos.features.timeline.components.SelectionBottomSheetPeekHeight
import dev.ruurd.photos.features.timeline.components.SelectionChrome
import dev.ruurd.photos.features.timeline.components.scrollToMediaIfNeeded
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    timelineViewModel: TimelineViewModel,
    timelineListState: LazyListState,
    searchViewModel: SearchViewModel,
    searchListState: LazyListState,
    deviceFolders: ImmutableList<DeviceFolderSummary>,
    albums: ImmutableList<AlbumSummary>,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    modifier: Modifier = Modifier,
    isAutoBackupEnabled: Boolean = true,
    hiddenTimelineMediaId: String? = null,
    hiddenSearchMediaId: String? = null,
    pendingScrollSignal: PendingScrollSignal? = null,
    searchPendingScrollSignal: PendingScrollSignal? = null,
    pendingTimelineScrollMediaId: String? = null,
    mainProjectionStateFlow: StateFlow<TimelineProjectionState>? = null,
    onPendingTimelineScrollHandled: () -> Unit = {},
    onMediaClick: (
        mediaId: String,
        sourceRect: Rect?,
        sourceCorners: TileCornerRadii,
    ) -> Unit = { _, _, _ -> },
    onSearchMediaClick: (
        mediaId: String,
        sourceRect: Rect?,
        sourceCorners: TileCornerRadii,
    ) -> Unit = { _, _, _ -> },
    onOpenFolder: (bucketId: String) -> Unit = {},
    onViewAllFoldersClick: () -> Unit = {},
    onAlbumClick: (albumId: String) -> Unit = {},
    onAlbumCreated: (albumId: String) -> Unit = onAlbumClick,
    onViewAllAlbumsClick: () -> Unit = {},
    onCreateAlbum: suspend (name: String, description: String?, isPublic: Boolean) -> Result<CreateAlbumOutcome> =
        { _, _, _ -> Result.failure(IllegalStateException("Album creation is unavailable.")) },
    onOpenBackupSettings: () -> Unit = {},
    onOpenFreeUpSpace: () -> Unit = {},
    onOpenMap: () -> Unit = {},
    onOpenCameras: () -> Unit = {},
    onOpenBin: () -> Unit = {},
    onFindSimilar: ((cloudIds: List<String>) -> Unit)? = null,
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit = {},
    people: ImmutableList<Person> = persistentListOf(),
    peopleLoading: Boolean = false,
    peopleError: Boolean = false,
    onPersonClick: (personId: String) -> Unit = {},
    onViewAllPeopleClick: () -> Unit = {},
    onRefreshPeople: () -> Unit = {},
    onEnsurePeopleLoaded: () -> Unit = onRefreshPeople,
    visitedPlaces: ImmutableList<VisitedPlace>? = null,
    visitedPlacesLoading: Boolean = false,
    visitedPlacesError: Boolean = false,
    onOpenLocation: (locationKey: String) -> Unit = {},
    onRefreshVisitedPlaces: () -> Unit = {},
    onEnsureVisitedPlacesLoaded: () -> Unit = onRefreshVisitedPlaces,
) {
    val uiState by viewModel.uiState.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Only the boolean is observed here, so a selection toggle recomposes the chrome, not the grid.
    val selectionState = timelineViewModel.selection.state.collectAsState()
    val isSelectionMode by remember(selectionState) {
        derivedStateOf { selectionState.value.isSelectionMode }
    }
    val isPhotosSelectionMode = uiState.destination == MainDestination.PHOTOS && isSelectionMode

    val searchSelectionState = searchViewModel.selection.state.collectAsState()
    val isSearchSelection by remember(searchSelectionState) {
        derivedStateOf { searchSelectionState.value.isSelectionMode }
    }
    val isSearchSelectionMode = uiState.destination == MainDestination.SEARCH && isSearchSelection
    val isAnySelectionMode = isPhotosSelectionMode || isSearchSelectionMode
    val isImeVisible = WindowInsets.isImeVisible

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var mediaAccess: MediaAccessState by remember { mutableStateOf(MediaPermissions.read(context)) }
    var hasRequestedPermissions by rememberSaveable { mutableStateOf(false) }
    var isPermissionDialogPending by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        isPermissionDialogPending = false
        MediaPermissions.markLocationAccessPrompted(context)
        val currentAccess = MediaPermissions.read(context)
        mediaAccess = currentAccess
        if (currentAccess.hasAnyAccess) {
            viewModel.scanLocalMedia(currentAccess)
        } else {
            viewModel.onMediaAccessDenied()
        }
    }

    val pullToRefreshState = rememberPullToRefreshState(
        isOnline = uiState.isOnline,
        isRefreshing = uiState.syncState == SyncState.SYNCING,
        onRefresh = { viewModel.refreshTimeline(MediaPermissions.read(context)) },
        onOfflineRefresh = { viewModel.refreshTimeline(MediaPermissions.read(context)) },
    )

    BackHandler(enabled = uiState.destination == MainDestination.SEARCH) {
        viewModel.onBackFromSearch()
    }

    BackHandler(enabled = isPhotosSelectionMode) {
        timelineViewModel.clearSelection()
    }

    if (pendingScrollSignal != null) {
        TimelinePendingScrollEffect(
            timelineViewModel = timelineViewModel,
            timelineListState = timelineListState,
            isPhotosDestination = uiState.destination == MainDestination.PHOTOS,
            pendingScrollSignal = pendingScrollSignal,
        )
    }

    if (searchPendingScrollSignal != null) {
        SearchPendingScrollEffect(
            searchViewModel = searchViewModel,
            searchListState = searchListState,
            isSearchDestination = uiState.destination == MainDestination.SEARCH,
            pendingScrollSignal = searchPendingScrollSignal,
        )
    }

    LaunchedEffect(uiState.destination) {
        // Clear pending scroll signals on tab switch so a replayed request never fires on the new tab.
        pendingScrollSignal?.clear()
        searchPendingScrollSignal?.clear()
        if (uiState.destination == MainDestination.COLLECTIONS) {
            onEnsurePeopleLoaded()
            onEnsureVisitedPlacesLoaded()
        }
    }

    LaunchedEffect(Unit) {
        if (!mediaAccess.hasAnyAccess && !hasRequestedPermissions) {
            hasRequestedPermissions = true
            isPermissionDialogPending = true
            permissionLauncher.launch(MediaPermissions.requestedPermissions)
        } else if (mediaAccess.hasAnyAccess &&
            !MediaPermissions.hasLocationAccess(context) &&
            !MediaPermissions.hasPromptedLocationAccess(context) &&
            !hasRequestedPermissions
        ) {
            hasRequestedPermissions = true
            isPermissionDialogPending = true
            permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_MEDIA_LOCATION))
        }
    }

    // Observe MediaStore changes while foregrounded (STARTED -> STOPPED) so late IS_PENDING = 0
    // reveals after returning from the camera appear automatically.
    LaunchedEffect(lifecycleOwner, mediaAccess.hasAnyAccess) {
        if (!mediaAccess.hasAnyAccess) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.observeLocalMediaChanges { MediaPermissions.read(context) }
        }
    }

    LaunchedEffect(uiState.syncErrorMessage) {
        val message = uiState.syncErrorMessage ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = "Retry",
            withDismissAction = true,
            duration = SnackbarDuration.Long,
        )
        when (result) {
            SnackbarResult.ActionPerformed -> viewModel.syncNow()
            SnackbarResult.Dismissed -> viewModel.clearSyncError()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val currentAccess = MediaPermissions.read(context)
                mediaAccess = currentAccess
                if (currentAccess.hasAnyAccess) {
                    viewModel.scanLocalMedia(currentAccess)
                } else if (hasRequestedPermissions && !isPermissionDialogPending) {
                    viewModel.onMediaAccessDenied()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // The grid runs edge to edge behind both floating bars, so the insets are content padding only.
    // Ignoring status bar visibility keeps the timeline and top bar anchored when the viewer hides
    // the status bar, so closing transitions target the exact tile position.
    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()
    val topInset = statusBarHeight + PhotosTopBarHeight
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomInset = navBarBottom +
        if (isAnySelectionMode) SelectionBottomSheetPeekHeight else FloatingBottomNavHeight

    // Hide on scroll-down, reveal on scroll-up or near the top; ignore non-scroll layout shifts.
    val topBarVisibility = rememberTopBarVisibilityState(timelineListState)
    val hideTopBar = uiState.destination == MainDestination.PHOTOS && topBarVisibility.hidden

    if (pendingTimelineScrollMediaId != null) {
        TimelineJumpScrollEffect(
            timelineViewModel = timelineViewModel,
            timelineListState = timelineListState,
            topBarVisibility = topBarVisibility,
            destination = uiState.destination,
            mainProjectionStateFlow = mainProjectionStateFlow,
            pendingMediaId = pendingTimelineScrollMediaId,
            onHandled = onPendingTimelineScrollHandled,
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        when (uiState.destination) {
            MainDestination.PHOTOS -> {
                TimelineScreen(
                    viewModel = timelineViewModel,
                    baseUrl = uiState.serverUrl,
                    listState = timelineListState,
                    contentPadding = PaddingValues(top = topInset, bottom = bottomInset),
                    topBarHeight = PhotosTopBarHeight,
                    topBarVisible = !hideTopBar && !isPhotosSelectionMode,
                    isSyncing = uiState.syncState == SyncState.SYNCING,
                    isOnline = uiState.isOnline,
                    pullToRefreshState = pullToRefreshState,
                    hiddenMediaId = hiddenTimelineMediaId,
                    onMediaClick = onMediaClick,
                    selection = selectionState,
                    isSelectionMode = isPhotosSelectionMode,
                    onSelectionStart = timelineViewModel::startSelection,
                    onSelectionExtend = timelineViewModel::extendSelectionTo,
                    onToggleSelection = timelineViewModel::toggleSelection,
                )
            }

            MainDestination.COLLECTIONS -> {
                CollectionsTabContent(
                    folders = deviceFolders,
                    albums = albums,
                    isAutoBackupEnabled = isAutoBackupEnabled,
                    baseUrl = uiState.serverUrl,
                    isOnline = uiState.isOnline,
                    onFolderClick = onOpenFolder,
                    onViewAllFoldersClick = onViewAllFoldersClick,
                    onAlbumClick = onAlbumClick,
                    onViewAllAlbumsClick = onViewAllAlbumsClick,
                    onCreateAlbum = onCreateAlbum,
                    contentPadding = PaddingValues(top = topInset, bottom = bottomInset),
                    onAlbumCreated = onAlbumCreated,
                    onCreateAlbumError = { msg ->
                        coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                    },
                    onMapClick = onOpenMap,
                    onCamerasClick = onOpenCameras,
                    onBinClick = onOpenBin,
                    people = people,
                    peopleLoading = peopleLoading,
                    peopleError = peopleError,
                    onPersonClick = onPersonClick,
                    onViewAllPeopleClick = onViewAllPeopleClick,
                    onRefreshPeople = onRefreshPeople,
                    visitedPlaces = visitedPlaces,
                    visitedPlacesLoading = visitedPlacesLoading,
                    visitedPlacesError = visitedPlacesError,
                    onPlaceClick = onOpenLocation,
                    onRefreshVisitedPlaces = onRefreshVisitedPlaces,
                )
            }

            MainDestination.EXPLORE -> {
                ExploreTabContent(
                    onOpenMap = onOpenMap,
                    modifier = Modifier.padding(top = topInset, bottom = bottomInset),
                )
            }

            MainDestination.SEARCH -> {
                SearchScreen(
                    viewModel = searchViewModel,
                    listState = searchListState,
                    statusBarHeight = statusBarHeight,
                    bottomInset = bottomInset,
                    selectionState = searchSelectionState,
                    isSelectionMode = isSearchSelectionMode,
                    albumPickerState = albumPickerState,
                    albumPickerActions = albumPickerActions,
                    snackbarHostState = snackbarHostState,
                    hiddenMediaId = hiddenSearchMediaId,
                    onBack = viewModel::onBackFromSearch,
                    onMediaClick = onSearchMediaClick,
                    onOpenAlbum = onAlbumClick,
                    onOpenPerson = onPersonClick,
                    onOpenLocation = onOpenLocation,
                    onAlbumCreated = onAlbumCreated,
                    onUndoAvailable = onUndoAvailable,
                    onFindSimilar = onFindSimilar,
                )
            }
        }

        // Declared after SearchScreen so clearing Search selection wins over dismissing suggestion focus.
        BackHandler(enabled = isSearchSelectionMode) {
            searchViewModel.clearSelection()
        }

        // Kept behind PhotosTopBar (and shorter than it) so it stays hidden while the bar is
        // visible and seamlessly keeps status bar icons legible when the bar scrolls away.
        if (uiState.destination == MainDestination.PHOTOS) {
            StatusBarScrim(
                statusBarHeight = statusBarHeight,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }

        AnimatedVisibility(
            visible = uiState.destination != MainDestination.SEARCH && !hideTopBar && !isPhotosSelectionMode,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            PhotosTopBar(
                currentUser = uiState.currentUser,
                isOnline = uiState.isOnline,
                syncState = uiState.syncState,
                hasSyncError = uiState.syncErrorMessage != null,
                pullToRefreshState = pullToRefreshState,
                onStatusPillClick = {
                    if (uiState.isOnline && uiState.syncState != SyncState.SYNCING) {
                        viewModel.syncNow()
                    }
                },
                onAvatarClick = { viewModel.setAvatarMenuOpen(true) },
                modifier = Modifier.background(MaterialTheme.colorScheme.background),
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(
                    bottom = if (isAnySelectionMode) {
                        SelectionBottomSheetPeekHeight + 4.dp
                    } else if (isImeVisible) {
                        8.dp
                    } else {
                        FloatingBottomNavHeight + 4.dp
                    },
                    start = 16.dp,
                    end = 16.dp,
                ),
        )

        if (!isAnySelectionMode && !isImeVisible) {
            FloatingBottomNav(
                selectedTab = uiState.destination.asNavTabOrNull(),
                showSearchButton = uiState.destination != MainDestination.SEARCH,
                onTabSelected = { tab ->
                    if (tab == MainNavTab.PHOTOS && uiState.destination == MainDestination.PHOTOS) {
                        topBarVisibility.reveal()
                        coroutineScope.launch {
                            timelineListState.animateScrollToItem(0)
                        }
                    } else {
                        viewModel.onTabSelected(tab)
                    }
                },
                onSearchClick = viewModel::onSearchSelected,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        if (isPhotosSelectionMode) {
            SelectionChrome(
                selection = selectionState,
                summary = timelineViewModel::selectionSummary,
                snackbarHostState = snackbarHostState,
                snackbarScope = coroutineScope,
                albumPickerState = albumPickerState,
                albumPickerActions = albumPickerActions,
                onShare = timelineViewModel::shareSelection,
                onBackUp = timelineViewModel::backUpSelection,
                onDelete = timelineViewModel::deleteSelection,
                isOnline = uiState.isOnline,
                onUndoAvailable = onUndoAvailable,
                onSelectAll = timelineViewModel::selectAll,
                onClear = timelineViewModel::clearSelection,
                onFindSimilar = onFindSimilar?.let { callback ->
                    {
                        val cloudIds = timelineViewModel.selectedAnalyzedCloudIds()
                        if (cloudIds.isNotEmpty()) {
                            timelineViewModel.clearSelection()
                            callback(cloudIds)
                        }
                    }
                },
                onOpenAlbum = onAlbumClick,
                onAlbumCreated = onAlbumCreated,
            )
        }

        // Avatar Menu Bottom Sheet
        if (uiState.isAvatarMenuOpen) {
            AvatarMenuSheet(
                currentUser = uiState.currentUser,
                serverUrl = uiState.serverUrl,
                isOnline = uiState.isOnline,
                syncState = uiState.syncState,
                syncErrorMessage = uiState.syncErrorMessage,
                backupSummary = uiState.backupSummary,
                onSyncClick = { viewModel.syncNow(forceFullSnapshot = true) },
                onLogoutClick = viewModel::logout,
                onDismissRequest = { viewModel.setAvatarMenuOpen(false) },
                onBackupSettingsClick = onOpenBackupSettings,
                onFreeUpSpaceClick = onOpenFreeUpSpace,
            )
        }
    }
}

@Composable
private fun TimelinePendingScrollEffect(
    timelineViewModel: TimelineViewModel,
    timelineListState: LazyListState,
    isPhotosDestination: Boolean,
    pendingScrollSignal: PendingScrollSignal,
) {
    val timelineUiState by timelineViewModel.uiState.collectAsState()
    val latestLayout by rememberUpdatedState(timelineUiState.layout)
    LaunchedEffect(pendingScrollSignal, isPhotosDestination, timelineUiState.isLoading) {
        if (!isPhotosDestination || timelineUiState.isLoading) return@LaunchedEffect
        pendingScrollSignal.requests.collect { mediaId ->
            timelineListState.scrollToMediaIfNeeded(
                mediaId = mediaId,
                layout = latestLayout,
            )
            pendingScrollSignal.clear()
        }
    }
}

@Composable
private fun SearchPendingScrollEffect(
    searchViewModel: SearchViewModel,
    searchListState: LazyListState,
    isSearchDestination: Boolean,
    pendingScrollSignal: PendingScrollSignal,
) {
    val searchUiState by searchViewModel.uiState.collectAsState()
    val latestLayout by rememberUpdatedState(searchUiState.layout)
    LaunchedEffect(pendingScrollSignal, isSearchDestination, searchUiState.isLoading) {
        if (!isSearchDestination || searchUiState.isLoading) return@LaunchedEffect
        pendingScrollSignal.requests.collect { mediaId ->
            searchListState.scrollToMediaIfNeeded(
                mediaId = mediaId,
                layout = latestLayout,
            )
            pendingScrollSignal.clear()
        }
    }
}

@Composable
private fun TimelineJumpScrollEffect(
    timelineViewModel: TimelineViewModel,
    timelineListState: LazyListState,
    topBarVisibility: TopBarVisibilityState,
    destination: MainDestination,
    mainProjectionStateFlow: StateFlow<TimelineProjectionState>?,
    pendingMediaId: String,
    onHandled: () -> Unit,
) {
    val timelineUiState by timelineViewModel.uiState.collectAsState()
    val fallbackLoadingFlow = remember { MutableStateFlow(TimelineProjectionState.Loading) }
    val mainProjectionState by (mainProjectionStateFlow ?: fallbackLoadingFlow).collectAsState()
    LaunchedEffect(
        pendingMediaId,
        destination,
        timelineUiState.layout,
        timelineUiState.isLoading,
        mainProjectionState,
    ) {
        if (destination != MainDestination.PHOTOS || timelineUiState.isLoading) return@LaunchedEffect
        topBarVisibility.reveal()
        val scrolled = timelineListState.scrollToMediaIfNeeded(
            mediaId = pendingMediaId,
            layout = timelineUiState.layout,
        )
        if (scrolled || isPendingTimelineScrollMissing(pendingMediaId, mainProjectionState)) {
            onHandled()
        }
    }
}

@Composable
private fun StatusBarScrim(
    statusBarHeight: Dp,
    modifier: Modifier = Modifier,
) {
    if (statusBarHeight <= 0.dp) return
    val scrimColor = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarHeight + STATUS_BAR_SCRIM_TAIL)
            .background(
                Brush.verticalGradient(
                    0.0f to scrimColor.copy(alpha = 0.95f),
                    0.65f to scrimColor.copy(alpha = 0.55f),
                    1.0f to Color.Transparent,
                ),
            ),
    )
}

@Composable
private fun ExploreTabContent(
    onOpenMap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(PhotosRadii.Card),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(PhotosRadii.Card))
                .clickable(onClick = onOpenMap),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Map,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Map",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Browse geotagged photos on a map",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Default.Explore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                    modifier = Modifier.size(48.dp),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "More Explore views coming soon",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Stats, visited places, and memories will appear here.",
                    style = MaterialTheme.typography.bodySmall.copy(textAlign = TextAlign.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private val STATUS_BAR_SCRIM_TAIL = 24.dp
