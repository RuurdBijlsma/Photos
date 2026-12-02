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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
