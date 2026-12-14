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
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.features.albums.AlbumPickerActions
import dev.ruurd.photos.features.albums.AlbumPickerUiState
import dev.ruurd.photos.features.timeline.components.JustifiedMediaGrid
import dev.ruurd.photos.features.timeline.components.PendingScrollSignal
import dev.ruurd.photos.features.timeline.components.SelectionBottomSheetPeekHeight
import dev.ruurd.photos.features.timeline.components.SelectionChrome
import dev.ruurd.photos.features.timeline.components.rememberTimelineLazyListState
import dev.ruurd.photos.features.timeline.components.scrollToMediaIfNeeded
import dev.ruurd.photos.ui.theme.PhotosRadii

/**
 * Full grid of all discovered device folders ("On this device" -> "View all"), sorted by item
 * count descending.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceFoldersOverviewScreen(
    uiState: DeviceFoldersUiState,
    baseUrl: String,
    onBack: () -> Unit,
    onFolderClick: (bucketId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = statusBarHeight),
    ) {
        FoldersTopBar(title = "On this device", onBack = onBack)

        when {
            uiState.isLoading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }

            uiState.folders.isEmpty() -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "No device folders found yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = navBarBottom + 24.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(uiState.folders, key = { it.bucketId }) { folder ->
                    DeviceFolderOverviewCard(
                        folder = folder,
                        isBackupEnabled = uiState.isAutoBackupEnabled && folder.backupEnabled,
                        baseUrl = baseUrl,
                        onClick = { onFolderClick(folder.bucketId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceFolderOverviewCard(
    folder: DeviceFolderSummary,
    isBackupEnabled: Boolean,
    baseUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverModel = remember(
        folder.coverLocalContentUri,
        folder.coverCloudId,
        folder.coverIsVideo,
        folder.coverHasThumbnails,
        baseUrl,
    ) {
        MediaImageRequests.previewModel(
            localContentUri = folder.coverLocalContentUri,
            cloudId = folder.coverCloudId,
            isVideo = folder.coverIsVideo == true,
            hasThumbnails = folder.coverHasThumbnails == true,
            baseUrl = baseUrl,
            heightPx = 420,
            bypassPlatformThumbnail = false,
        )
    }

    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(PhotosRadii.Card))
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(PhotosRadii.NestedCard))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                if (coverModel != null) {
                    AsyncImage(
                        model = coverModel,
                        contentDescription = folder.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = folder.displayName,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(32.dp),
                    )
                }

                if (!isBackupEnabled) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(42.dp)
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color.Black.copy(alpha = 0.36f),
                                    1.0f to Color.Transparent,
                                ),
                            ),
                    )
                    Icon(
                        imageVector = Icons.Outlined.CloudOff,
                        contentDescription = "Backup is off",
                        tint = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(18.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = folder.displayName,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Text(
                text = if (folder.itemCount == 1) "1 item" else "${folder.itemCount} items",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 2.dp),
            )
        }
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
    pendingScrollMediaId: String? = null,
    onPendingScrollHandled: () -> Unit = {},
    pendingScrollSignal: PendingScrollSignal? = null,
    isOnline: Boolean = true,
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
    val currentOnPendingScrollHandled by rememberUpdatedState(onPendingScrollHandled)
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

    LaunchedEffect(pendingScrollMediaId, layout, uiState.isLoading) {
        val mediaId = pendingScrollMediaId ?: return@LaunchedEffect
        if (uiState.isLoading) return@LaunchedEffect
        listState.scrollToMediaIfNeeded(
            mediaId = mediaId,
            layout = layout,
            leadingItemCount = DETAIL_HEADER_ITEM_COUNT,
        )
        currentOnPendingScrollHandled()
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
            contentPadding = PaddingValues(
                top = statusBarHeight + FolderDetailTopBarHeight + 4.dp,
                bottom = navBarBottom +
                    if (isSelectionMode) SelectionBottomSheetPeekHeight else 0.dp,
            ),
            topBarHeight = FolderDetailTopBarHeight,
            topBarVisible = !isSelectionMode,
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

@Composable
private fun FoldersTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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

private val FolderDetailTopBarHeight = 64.dp
private val FOLDER_STATUS_BAR_SCRIM_TAIL = 24.dp
private const val DETAIL_HEADER_ITEM_COUNT = 1
