package dev.ruurd.photos.features.folders

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.features.albums.AlbumPickerActions
import dev.ruurd.photos.features.albums.AlbumPickerUiState
import dev.ruurd.photos.features.timeline.components.JustifiedMediaGrid
import dev.ruurd.photos.features.timeline.components.PendingScrollSignal
import dev.ruurd.photos.features.timeline.components.SelectionBottomSheetPeekHeight
import dev.ruurd.photos.features.timeline.components.SelectionChrome
import dev.ruurd.photos.features.timeline.components.rememberTimelineLazyListState
import dev.ruurd.photos.features.timeline.components.scrollToMediaIfNeeded
import dev.ruurd.photos.ui.components.COLLECTION_GRID_THUMB_HEIGHT_PX
import dev.ruurd.photos.ui.components.COLLECTION_LIST_THUMB_HEIGHT_PX
import dev.ruurd.photos.ui.components.CollectionCoverImage
import dev.ruurd.photos.ui.components.CollectionEmptyMessage
import dev.ruurd.photos.ui.components.CollectionGridCard
import dev.ruurd.photos.ui.components.CollectionGridHorizontalGap
import dev.ruurd.photos.ui.components.CollectionGridVerticalGap
import dev.ruurd.photos.ui.components.CollectionListRow
import dev.ruurd.photos.ui.components.CollectionListVerticalGap
import dev.ruurd.photos.ui.components.CollectionOverviewTopBar
import dev.ruurd.photos.ui.components.CollectionSearchTopBar
import dev.ruurd.photos.ui.components.CollectionSortAndLayoutRow
import dev.ruurd.photos.ui.components.formatCollectionItemCount
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.toPersistentList

/**
 * Full grid/list of all discovered device folders ("On this device" -> "View all"), styled to
 * match [dev.ruurd.photos.features.albums.AlbumsOverviewScreen].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceFoldersOverviewScreen(
    uiState: DeviceFoldersUiState,
    baseUrl: String,
    onBack: () -> Unit,
    onFolderClick: (bucketId: String) -> Unit,
    onSortSelected: (DeviceFolderSortField, SortDirection) -> Unit,
    onToggleViewMode: () -> Unit,
    onOpenSearch: () -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onCloseSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var searchAutoFocusPending by rememberSaveable { mutableStateOf(false) }
    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    BackHandler(enabled = uiState.isSearchActive) {
        searchAutoFocusPending = false
        onCloseSearch()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = statusBarHeight),
    ) {
        if (uiState.isSearchActive) {
            CollectionSearchTopBar(
                query = uiState.searchQuery,
                placeholder = "Search folders",
                autoFocusPending = searchAutoFocusPending,
                onAutoFocusConsumed = { searchAutoFocusPending = false },
                onQueryChange = onSearchQueryChanged,
                onClose = {
                    searchAutoFocusPending = false
                    onCloseSearch()
                },
            )
        } else {
            CollectionOverviewTopBar(
                title = "On this device",
                onBack = {
                    searchAutoFocusPending = false
                    onCloseSearch()
                    onBack()
                },
                onSearchClick = {
                    searchAutoFocusPending = true
                    onOpenSearch()
                },
                searchContentDescription = "Search folders",
            )
        }

        CollectionSortAndLayoutRow(
            options = FOLDER_SORT_OPTIONS,
            selectedOption = uiState.sortField,
            sortDirection = uiState.sortDirection,
            optionLabel = DeviceFolderSortField::label,
            defaultDirectionFor = DeviceFolderSortField::defaultDirection,
            isListView = uiState.isListView,
            onSortSelected = onSortSelected,
            onToggleViewMode = onToggleViewMode,
        )

        when {
            uiState.isLoading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }

            else -> {
                val columns = if (uiState.isListView) 1 else 2
                val verticalGap = if (uiState.isListView) {
                    CollectionListVerticalGap
                } else {
                    CollectionGridVerticalGap
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 6.dp,
                        bottom = navBarBottom + 24.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(CollectionGridHorizontalGap),
                    verticalArrangement = Arrangement.spacedBy(verticalGap),
                ) {
                    items(uiState.filteredFolders, key = { it.bucketId }) { folder ->
                        val isBackupEnabled = uiState.isAutoBackupEnabled && folder.backupEnabled
                        if (uiState.isListView) {
                            DeviceFolderListRow(
                                folder = folder,
                                isBackupEnabled = isBackupEnabled,
                                baseUrl = baseUrl,
                                onClick = { onFolderClick(folder.bucketId) },
                            )
                        } else {
                            DeviceFolderGridCard(
                                folder = folder,
                                isBackupEnabled = isBackupEnabled,
                                baseUrl = baseUrl,
                                onClick = { onFolderClick(folder.bucketId) },
                            )
                        }
                    }

                    if (uiState.filteredFolders.isEmpty()) {
                        item(key = "empty_notice", span = { GridItemSpan(maxLineSpan) }) {
                            val trimmedQuery = uiState.searchQuery.trim()
                            val message = if (trimmedQuery.isNotEmpty()) {
                                "No folders match \"$trimmedQuery\"."
                            } else {
                                "No device folders found yet."
                            }
                            CollectionEmptyMessage(
                                icon = Icons.Outlined.Folder,
                                message = message,
                                actionLabel = if (trimmedQuery.isNotEmpty()) "Clear search" else null,
                                onAction = if (trimmedQuery.isNotEmpty()) {
                                    { onSearchQueryChanged("") }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberFolderCoverModel(
    folder: DeviceFolderSummary,
    baseUrl: String,
    heightPx: Int,
): Any? = remember(
    folder.coverLocalContentUri,
    folder.coverCloudId,
    folder.coverIsVideo,
    folder.coverHasThumbnails,
    baseUrl,
    heightPx,
) {
    MediaImageRequests.previewModel(
        localContentUri = folder.coverLocalContentUri,
        cloudId = folder.coverCloudId,
        isVideo = folder.coverIsVideo == true,
        hasThumbnails = folder.coverHasThumbnails == true,
        baseUrl = baseUrl,
        heightPx = heightPx,
        bypassPlatformThumbnail = false,
    )
}

@Composable
private fun DeviceFolderGridCard(
    folder: DeviceFolderSummary,
    isBackupEnabled: Boolean,
    baseUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverModel = rememberFolderCoverModel(folder, baseUrl, COLLECTION_GRID_THUMB_HEIGHT_PX)
    val subtitle = remember(folder.itemCount) { formatCollectionItemCount(folder.itemCount) }

    CollectionGridCard(
        title = folder.displayName,
        subtitle = subtitle,
        onClick = onClick,
        coverOverlayIcon = if (!isBackupEnabled) Icons.Outlined.CloudOff else null,
        coverOverlayContentDescription = if (!isBackupEnabled) "Backup is off" else null,
        modifier = modifier,
    ) {
        CollectionCoverImage(
            model = coverModel,
            contentDescription = folder.displayName,
            placeholderIcon = Icons.Outlined.Folder,
            heightPx = COLLECTION_GRID_THUMB_HEIGHT_PX,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun DeviceFolderListRow(
    folder: DeviceFolderSummary,
    isBackupEnabled: Boolean,
    baseUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverModel = rememberFolderCoverModel(folder, baseUrl, COLLECTION_LIST_THUMB_HEIGHT_PX)
    val subtitle = remember(folder.itemCount) { formatCollectionItemCount(folder.itemCount) }

    CollectionListRow(
        title = folder.displayName,
        subtitle = subtitle,
        onClick = onClick,
        trailingIcon = if (!isBackupEnabled) Icons.Outlined.CloudOff else null,
        trailingIconContentDescription = if (!isBackupEnabled) "Backup is off" else null,
        modifier = modifier,
    ) {
        CollectionCoverImage(
            model = coverModel,
            contentDescription = folder.displayName,
            placeholderIcon = Icons.Outlined.Folder,
            placeholderIconSize = 24.dp,
            heightPx = COLLECTION_LIST_THUMB_HEIGHT_PX,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * One folder's justified grid. Unlike the main timeline this includes rows hidden from it (duplicate
 * local copies and unbacked-up folders), so the folder always shows its contents.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceFolderDetailScreen(
    viewModel: DeviceFolderDetailViewModel,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    baseUrl: String,
    onBack: () -> Unit,
    onMediaClick: (mediaId: String, sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    modifier: Modifier = Modifier,
    hiddenMediaId: String? = null,
    pendingScrollSignal: PendingScrollSignal? = null,
    isOnline: Boolean = true,
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit = {},
    onOpenAlbum: (albumId: String) -> Unit = {},
    onAlbumCreated: (albumId: String) -> Unit = {},
    onFindSimilar: ((cloudIds: List<String>) -> Unit)? = null,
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

    // Only the boolean is observed here, so a toggle recomposes the chrome, not the grid.
    val selectionState = viewModel.selection.state.collectAsState()
    val isSelectionMode by remember(selectionState) {
        derivedStateOf { selectionState.value.isSelectionMode }
    }

    BackHandler(enabled = isSelectionMode) {
        viewModel.clearSelection()
    }

    if (pendingScrollSignal != null) {
        val latestLayout by rememberUpdatedState(layout)
        LaunchedEffect(pendingScrollSignal, uiState.isLoading) {
            if (uiState.isLoading) return@LaunchedEffect
            pendingScrollSignal.requests.collect { mediaId ->
                listState.scrollToMediaIfNeeded(
                    mediaId = mediaId,
                    layout = latestLayout,
                    leadingItemCount = DETAIL_HEADER_ITEM_COUNT,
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
            baseUrl = baseUrl,
            isLoading = uiState.isLoading,
            imageRevisions = imageRevisions,
            uploadStates = uploadStates,
            onViewportChanged = viewModel::onViewportChanged,
            onMediaClick = onMediaClick,
            gridScale = layout.gridScale,
            onGridScaleChange = viewModel::previewGridScale,
            onGridScaleCommit = viewModel::commitGridScale,
            contentPadding = PaddingValues(
                top = statusBarHeight + FolderDetailTopBarHeight + 4.dp,
                bottom = navBarBottom +
                    if (isSelectionMode) SelectionBottomSheetPeekHeight else 0.dp,
            ),
            topBarHeight = FolderDetailTopBarHeight,
            topBarVisible = !isSelectionMode,
            isOnline = isOnline,
            hiddenMediaId = hiddenMediaId,
            leadingContent = {
                FolderControlsCard(
                    uiState = uiState,
                    onToggleBackup = viewModel::setBackupEnabled,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
            },
            emptyContent = {
                Text(
                    text = "This folder has no items.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            selection = selectionState,
            isSelectionMode = isSelectionMode,
            onSelectionStart = viewModel::startSelection,
            onSelectionExtend = viewModel::extendSelectionTo,
            onToggleSelection = viewModel::toggleSelection,
            modifier = Modifier.fillMaxSize(),
        )

        FolderStatusBarScrim(
            statusBarHeight = statusBarHeight,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        AnimatedVisibility(
            visible = !isSelectionMode,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            FolderDetailTopBar(
                title = uiState.displayName ?: "Folder",
                backupEnabled = uiState.backupEnabled,
                onBack = onBack,
                onToggleBackup = { viewModel.setBackupEnabled(!uiState.backupEnabled) },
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
                isOnline = isOnline,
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
}

@Composable
private fun FolderStatusBarScrim(
    statusBarHeight: Dp,
    modifier: Modifier = Modifier,
) {
    if (statusBarHeight <= 0.dp) return
    val scrimColor = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarHeight + FOLDER_STATUS_BAR_SCRIM_TAIL)
            .background(
                Brush.verticalGradient(
                    0.0f to scrimColor.copy(alpha = 0.95f),
                    0.65f to scrimColor.copy(alpha = 0.55f),
                    1.0f to Color.Transparent,
                ),
            ),
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FolderDetailTopBar(
    title: String,
    backupEnabled: Boolean,
    onBack: () -> Unit,
    onToggleBackup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }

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
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Folder options",
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Back up") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (backupEnabled) {
                                    Icons.Outlined.CloudUpload
                                } else {
                                    Icons.Outlined.CloudOff
                                },
                                contentDescription = null,
                            )
                        },
                        trailingIcon = if (backupEnabled) {
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Enabled",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            menuExpanded = false
                            onToggleBackup()
                        },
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
private fun FolderControlsCard(
    uiState: DeviceFolderDetailUiState,
    onToggleBackup: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val allBackedUp = uiState.itemCount > 0 && uiState.backedUpCount >= uiState.itemCount
    val backupIcon = when {
        !uiState.backupEnabled || !uiState.isGlobalAutoBackupEnabled -> Icons.Outlined.CloudOff
        allBackedUp -> Icons.Outlined.CloudDone
        else -> Icons.Outlined.CloudUpload
    }
    val backupIconContainer = when {
        uiState.backupEnabled && uiState.isGlobalAutoBackupEnabled ->
            MaterialTheme.colorScheme.primaryContainer

        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val backupIconTint = when {
        uiState.backupEnabled && uiState.isGlobalAutoBackupEnabled ->
            MaterialTheme.colorScheme.onPrimaryContainer

        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val backupSubtitle = remember(
        uiState.backupEnabled,
        uiState.isGlobalAutoBackupEnabled,
        uiState.backedUpCount,
        uiState.itemCount,
    ) {
        buildBackupSubtitle(
            backupEnabled = uiState.backupEnabled,
            isGlobalAutoBackupEnabled = uiState.isGlobalAutoBackupEnabled,
            backedUpCount = uiState.backedUpCount,
            itemCount = uiState.itemCount,
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        FolderControlRow(
            shape = RoundedCornerShape(PhotosRadii.Card),
            icon = backupIcon,
            iconContainerColor = backupIconContainer,
            iconContentColor = backupIconTint,
            title = "Back up",
            subtitle = backupSubtitle,
            checked = uiState.backupEnabled,
            onCheckedChange = onToggleBackup,
        )
    }
}

@Composable
private fun FolderControlRow(
    shape: RoundedCornerShape,
    icon: ImageVector,
    iconContainerColor: Color,
    iconContentColor: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable { onCheckedChange(!checked) },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(iconContainerColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconContentColor,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                thumbContent = if (checked) {
                    {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.size(SwitchDefaults.IconSize),
                        )
                    }
                } else {
                    null
                },
            )
        }
    }
}

private fun buildBackupSubtitle(
    backupEnabled: Boolean,
    isGlobalAutoBackupEnabled: Boolean,
    backedUpCount: Int,
    itemCount: Int,
): String = when {
    backupEnabled && !isGlobalAutoBackupEnabled -> {
        if (itemCount > 0) {
            "Paused · Auto backup is off ($backedUpCount of $itemCount)"
        } else {
            "Paused · Auto backup is off in settings"
        }
    }

    backupEnabled -> when {
        itemCount == 0 -> "New items will back up automatically"

        backedUpCount >= itemCount -> {
            if (itemCount == 1) "1 item backed up" else "All $itemCount items backed up"
        }

        else -> "$backedUpCount of $itemCount backed up"
    }

    else -> when {
        backedUpCount > 0 -> "$backedUpCount of $itemCount backed up · Auto backup off"
        itemCount == 1 -> "1 item on device only"
        itemCount > 1 -> "$itemCount items on device only"
        else -> "Items stay on this device"
    }
}

private val FOLDER_SORT_OPTIONS = DeviceFolderSortField.entries.toPersistentList()
private val FolderDetailTopBarHeight = 64.dp
private val FOLDER_STATUS_BAR_SCRIM_TAIL = 24.dp
private const val DETAIL_HEADER_ITEM_COUNT = 1
