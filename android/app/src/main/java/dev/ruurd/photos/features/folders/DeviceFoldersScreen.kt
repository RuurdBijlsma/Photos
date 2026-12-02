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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.core.permissions.MediaPermissions
import dev.ruurd.photos.domain.model.MonthHeaderUiItem
import dev.ruurd.photos.domain.model.TimelineRowUiItem
import dev.ruurd.photos.features.timeline.components.MonthHeader
import dev.ruurd.photos.features.timeline.components.TimelineRow
import dev.ruurd.photos.ui.theme.PhotosRadii

/**
 * "On this device" overview: one row per discovered folder with its cover, backed-up count and the
 * two independent toggles. Deliberately a list rather than a grid so both switches stay reachable.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceFoldersScreen(
    viewModel: DeviceFoldersViewModel,
    baseUrl: String,
    onBack: () -> Unit,
    onFolderClick: (bucketId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var mediaAccess by remember(context) { mutableStateOf(MediaPermissions.read(context)) }
    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                mediaAccess = MediaPermissions.read(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = statusBarHeight),
    ) {
        FoldersTopBar(title = "On this device", onBack = onBack)

        if (!mediaAccess.hasAnyAccess || mediaAccess.hasPartialAccess) {
            Text(
                text = if (mediaAccess.hasAnyAccess) {
                    "Only the selected photos are visible. Grant full access to see every folder."
                } else {
                    "Allow photo access to discover folders on this device."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }

        when {
            uiState.isLoading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }

            uiState.folders.isEmpty() -> EmptyFoldersMessage()

            else -> LazyColumn(
                contentPadding = PaddingValues(
                    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp,
                ),
            ) {
                items(uiState.folders, key = { it.bucketId }) { folder ->
                    DeviceFolderRow(
                        folder = folder,
                        baseUrl = baseUrl,
                        onClick = { onFolderClick(folder.bucketId) },
                        onBackupChanged = { viewModel.setBackupEnabled(folder.bucketId, it) },
                        onShowInTimelineChanged = { viewModel.setShowInTimeline(folder.bucketId, it) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceFolderRow(
    folder: DeviceFolderSummary,
    baseUrl: String,
    onClick: () -> Unit,
    onBackupChanged: (Boolean) -> Unit,
    onShowInTimelineChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FolderCover(folder = folder, baseUrl = baseUrl)
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = folder.displayName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = folder.relativePath,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "${folder.backedUpCount} of ${folder.itemCount} backed up",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        ToggleLine(label = "Back up", checked = folder.backupEnabled, onCheckedChange = onBackupChanged)
        ToggleLine(
            label = "Show in timeline",
            checked = folder.showInTimeline,
            onCheckedChange = onShowInTimelineChanged,
        )
    }
}

@Composable
private fun FolderCover(
    folder: DeviceFolderSummary,
    baseUrl: String,
    modifier: Modifier = Modifier,
) {
    val model = remember(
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
            heightPx = COVER_HEIGHT_PX,
            bypassPlatformThumbnail = false,
        )
    }
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(56.dp)
            .clip(RoundedCornerShape(PhotosRadii.NestedCard))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

@Composable
private fun ToggleLine(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * One folder's contents as the same justified grid the timeline uses, so the tile bounds registry,
 * hero transition and hidden-tile behaviour work unchanged.
 */
@OptIn(ExperimentalLayoutApi::class)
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
    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()

    LaunchedEffect(pendingScrollMediaId, layout) {
        val mediaId = pendingScrollMediaId ?: return@LaunchedEffect
        val rowIndex = layout.findRowIndexForMedia(mediaId) ?: return@LaunchedEffect
        val layoutInfo = listState.layoutInfo
        val clearTop = layoutInfo.viewportStartOffset + layoutInfo.beforeContentPadding
        val clearBottom = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
        val itemInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.index == rowIndex }
        val isFullyInClearViewport = itemInfo != null &&
            itemInfo.offset >= clearTop &&
            itemInfo.offset + itemInfo.size <= clearBottom
        if (!isFullyInClearViewport) {
            listState.scrollToItem(rowIndex)
        }
        onPendingScrollHandled()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = statusBarHeight)
            .onSizeChanged { viewModel.onViewportChanged(it.width, density.density) },
    ) {
        FoldersTopBar(title = uiState.displayName ?: "Folder", onBack = onBack)

        ToggleLine(
            label = "Back up",
            checked = uiState.backupEnabled,
            onCheckedChange = viewModel::setBackupEnabled,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        ToggleLine(
            label = "Show in timeline",
            checked = uiState.showInTimeline,
            onCheckedChange = viewModel::setShowInTimeline,
            modifier = Modifier.padding(horizontal = 24.dp),
        )

        when {
            uiState.isLoading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }

            layout.isEmpty -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "This folder has no items.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = 8.dp,
                    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp,
                ),
            ) {
                items(
                    items = layout.rows,
                    key = { it.id },
                    contentType = { if (it is MonthHeaderUiItem) "header" else "row" },
                ) { item ->
                    when (item) {
                        is MonthHeaderUiItem -> MonthHeader(item = item, heightDp = layout.headerHeightDp)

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

@Composable
private fun EmptyFoldersMessage(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "No device folders found yet. They appear after the next media scan.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private const val COVER_HEIGHT_PX = 288
