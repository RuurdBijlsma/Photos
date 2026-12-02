package dev.ruurd.photos.features.folders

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.MonthHeaderUiItem
import dev.ruurd.photos.domain.model.TimelineRowUiItem
import dev.ruurd.photos.features.timeline.components.MonthHeader
import dev.ruurd.photos.features.timeline.components.TimelineRow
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
 * One folder's contents as the same justified grid the timeline uses, so the tile bounds registry,
 * hero transition and hidden-tile behaviour work unchanged. Controls scroll away with the grid
 * while remaining reachable from the top bar overflow menu.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceFolderDetailScreen(
    viewModel: DeviceFolderDetailViewModel,
    baseUrl: String,
    onBack: () -> Unit,
    onMediaClick: (mediaId: String, sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    modifier: Modifier = Modifier,
    hiddenMediaId: String? = null,
    pendingScrollMediaId: String? = null,
    onPendingScrollHandled: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val imageRevisions by viewModel.imageRevisions.collectAsState()
    val uploadStates by viewModel.uploadStates.collectAsState()
    val layout = uiState.layout
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val currentOnPendingScrollHandled by rememberUpdatedState(onPendingScrollHandled)

    LaunchedEffect(pendingScrollMediaId, layout) {
        val mediaId = pendingScrollMediaId ?: return@LaunchedEffect
        val rowIndex = layout.findRowIndexForMedia(mediaId) ?: return@LaunchedEffect
        val listIndex = rowIndex + DETAIL_HEADER_ITEM_COUNT
        val layoutInfo = listState.layoutInfo
        val clearTop = layoutInfo.viewportStartOffset + layoutInfo.beforeContentPadding
        val clearBottom = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
        val itemInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.index == listIndex }
        val isFullyInClearViewport = itemInfo != null &&
            itemInfo.offset >= clearTop &&
            itemInfo.offset + itemInfo.size <= clearBottom
        if (!isFullyInClearViewport) {
            listState.scrollToItem(listIndex)
        }
        currentOnPendingScrollHandled()
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection)
            .onSizeChanged { viewModel.onViewportChanged(it.width, density.density) },
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            FolderDetailTopBar(
                title = uiState.displayName ?: "Folder",
                backupEnabled = uiState.backupEnabled,
                showInTimeline = uiState.showInTimeline,
                scrollBehavior = scrollBehavior,
                onBack = onBack,
                onToggleBackup = { viewModel.setBackupEnabled(!uiState.backupEnabled) },
                onToggleShowInTimeline = { viewModel.setShowInTimeline(!uiState.showInTimeline) },
            )
        },
    ) { innerPadding ->
        if (uiState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = innerPadding.calculateTopPadding() + 4.dp,
                    bottom = navBarBottom + 24.dp,
                ),
            ) {
                item(key = "folder_controls", contentType = "controls") {
                    FolderControlsCard(
                        uiState = uiState,
                        onToggleBackup = viewModel::setBackupEnabled,
                        onToggleShowInTimeline = viewModel::setShowInTimeline,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    )
                }

                if (layout.isEmpty) {
                    item(key = "empty_folder", contentType = "empty") {
                        Box(
                            modifier = Modifier
                                .fillParentMaxHeight(0.6f)
                                .fillMaxWidth()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "This folder has no items.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    items(
                        items = layout.rows,
                        key = { it.id },
                        contentType = { if (it is MonthHeaderUiItem) "header" else "row" },
                    ) { item ->
                        when (item) {
                            is MonthHeaderUiItem -> MonthHeader(
                                item = item,
                                heightDp = layout.headerHeightDp,
                            )

                            is TimelineRowUiItem -> TimelineRow(
                                item = item,
                                baseUrl = baseUrl,
                                isScrubbing = false,
                                hiddenMediaId = hiddenMediaId,
                                imageRevisions = imageRevisions,
                                onMediaClick = onMediaClick,
                                uploadStates = uploadStates,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FolderDetailTopBar(
    title: String,
    backupEnabled: Boolean,
    showInTimeline: Boolean,
    scrollBehavior: TopAppBarScrollBehavior,
    onBack: () -> Unit,
    onToggleBackup: () -> Unit,
    onToggleShowInTimeline: () -> Unit,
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
                    DropdownMenuItem(
                        text = { Text("Show in timeline") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (showInTimeline) {
                                    Icons.Outlined.Visibility
                                } else {
                                    Icons.Outlined.VisibilityOff
                                },
                                contentDescription = null,
                            )
                        },
                        trailingIcon = if (showInTimeline) {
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
                            onToggleShowInTimeline()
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
        scrollBehavior = scrollBehavior,
        modifier = modifier,
    )
}

@Composable
private fun FolderControlsCard(
    uiState: DeviceFolderDetailUiState,
    onToggleBackup: (Boolean) -> Unit,
    onToggleShowInTimeline: (Boolean) -> Unit,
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

    val timelineIcon = if (uiState.showInTimeline) {
        Icons.Outlined.Visibility
    } else {
        Icons.Outlined.VisibilityOff
    }
    val timelineIconContainer = if (uiState.showInTimeline) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val timelineIconTint = if (uiState.showInTimeline) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val timelineSubtitle = when {
        uiState.showInTimeline -> "Items in this folder appear in Photos"
        uiState.backedUpCount > 0 -> "Only backed-up items appear in Photos"
        else -> "Hidden from Photos · Browse here only"
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        FolderControlRow(
            shape = groupedControlShape(isFirst = true),
            icon = backupIcon,
            iconContainerColor = backupIconContainer,
            iconContentColor = backupIconTint,
            title = "Back up",
            subtitle = backupSubtitle,
            checked = uiState.backupEnabled,
            onCheckedChange = onToggleBackup,
        )
        FolderControlRow(
            shape = groupedControlShape(isFirst = false),
            icon = timelineIcon,
            iconContainerColor = timelineIconContainer,
            iconContentColor = timelineIconTint,
            title = "Show in timeline",
            subtitle = timelineSubtitle,
            checked = uiState.showInTimeline,
            onCheckedChange = onToggleShowInTimeline,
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

private fun groupedControlShape(isFirst: Boolean): RoundedCornerShape {
    val outer = PhotosRadii.Card
    val inner = 6.dp
    return RoundedCornerShape(
        topStart = if (isFirst) outer else inner,
        topEnd = if (isFirst) outer else inner,
        bottomStart = if (isFirst) inner else outer,
        bottomEnd = if (isFirst) inner else outer,
    )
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

private const val DETAIL_HEADER_ITEM_COUNT = 1
