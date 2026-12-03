package dev.ruurd.photos.features.backup

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.database.entity.UploadHistoryOutcome
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.domain.model.UploadActivityFormatting
import dev.ruurd.photos.ui.theme.PhotosRadii

@Immutable
private sealed interface InspectedUploadItem {
    data class Active(val item: ActiveUploadItemUiModel) : InspectedUploadItem
    data class Failed(val item: FailedUploadItemUiModel) : InspectedUploadItem
    data class History(val item: HistoryUploadItemUiModel) : InspectedUploadItem
}

/**
 * Material 3 Expressive upload dashboard: hero summary card, pill filters, active transfer
 * progress, actionable failure cards, and recent upload history.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UploadActivityScreen(
    viewModel: UploadActivityViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    var inspectedKey by remember { mutableStateOf<InspectedKey?>(null) }
    var showClearHistoryConfirm by rememberSaveable { mutableStateOf(false) }

    // Resolve the live item from uiState so inspecting an active upload tracks live progress.
    val inspectedItem = remember(inspectedKey, uiState) {
        when (val key = inspectedKey) {
            is InspectedKey.Queue -> {
                uiState.activeItems.firstOrNull { it.mediaId == key.mediaId }
                    ?.let(InspectedUploadItem::Active)
                    ?: uiState.failedItems.firstOrNull { it.mediaId == key.mediaId }
                        ?.let(InspectedUploadItem::Failed)
            }

            is InspectedKey.History -> {
                uiState.historyItems.firstOrNull { it.historyId == key.historyId }
                    ?.let(InspectedUploadItem::History)
            }

            null -> null
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            UploadActivityTopBar(
                hasHistory = uiState.historyItems.isNotEmpty(),
                scrollBehavior = scrollBehavior,
                onBack = onBack,
                onClearHistoryClick = { showClearHistoryConfirm = true },
            )
        },
    ) { innerPadding ->
        if (uiState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding()),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        } else {
            val showFailures = uiState.selectedFilter == UploadActivityFilter.ALL ||
                uiState.selectedFilter == UploadActivityFilter.FAILED
            val showActive = uiState.selectedFilter == UploadActivityFilter.ALL ||
                uiState.selectedFilter == UploadActivityFilter.ACTIVE
            val showHistory = uiState.selectedFilter == UploadActivityFilter.ALL ||
                uiState.selectedFilter == UploadActivityFilter.HISTORY

            val hasVisibleContent = (showFailures && uiState.failedItems.isNotEmpty()) ||
                (showActive && uiState.activeItems.isNotEmpty()) ||
                (showHistory && uiState.historyItems.isNotEmpty())

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = innerPadding.calculateTopPadding() + 8.dp,
                    bottom = navBarBottom + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item(key = "hero_summary", contentType = "hero") {
                    UploadActivityHeroCard(
                        uiState = uiState,
                        onBackUpNow = viewModel::backUpNow,
                        onRetryAll = viewModel::retryAllFailed,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }

                item(key = "filter_row", contentType = "filters") {
                    UploadActivityFilterRow(
                        selectedFilter = uiState.selectedFilter,
                        activeCount = uiState.activeItems.size,
                        failedCount = uiState.failedItems.size,
                        historyCount = uiState.historyItems.size,
                        onSelectFilter = viewModel::selectFilter,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                }

                if (!hasVisibleContent) {
                    item(key = "empty_state", contentType = "empty") {
                        UploadActivityEmptyState(
                            filter = uiState.selectedFilter,
                            modifier = Modifier.padding(top = 24.dp),
                        )
                    }
                }

                if (showFailures && uiState.failedItems.isNotEmpty()) {
                    item(key = "failed_header", contentType = "section_header") {
                        SectionActionHeader(
                            title = "Needs attention",
                            count = uiState.failedItems.size,
                            actionLabel = "Retry all",
                            onActionClick = viewModel::retryAllFailed,
                        )
                    }

                    itemsIndexed(
                        items = uiState.failedItems,
                        key = { _, item -> "failed_${item.mediaId}" },
                        contentType = { _, _ -> "failed_item" },
                    ) { index, item ->
                        FailedUploadCard(
                            item = item,
                            baseUrl = uiState.serverUrl,
                            shape = groupedBackupCardShape(index, uiState.failedItems.size),
                            onClick = { inspectedKey = InspectedKey.Queue(item.mediaId) },
                            onRetry = { viewModel.retryItem(item.mediaId) },
                            onDismiss = { viewModel.dismissQueueItem(item.mediaId) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }

                if (showActive && uiState.activeItems.isNotEmpty()) {
                    item(key = "active_header", contentType = "section_header") {
                        SectionActionHeader(
                            title = "Active & queued",
                            count = uiState.activeItems.size,
                            actionLabel = if (uiState.queuedCount > 0 && uiState.activeInFlightCount == 0) {
                                "Upload now"
                            } else {
                                null
                            },
                            onActionClick = viewModel::backUpNow,
                            modifier = Modifier.padding(
                                top = if (showFailures && uiState.failedItems.isNotEmpty()) 14.dp else 0.dp,
                            ),
                        )
                    }

                    itemsIndexed(
                        items = uiState.activeItems,
                        key = { _, item -> "active_${item.mediaId}" },
                        contentType = { _, _ -> "active_item" },
                    ) { index, item ->
                        ActiveUploadCard(
                            item = item,
                            baseUrl = uiState.serverUrl,
                            shape = groupedBackupCardShape(index, uiState.activeItems.size),
                            onClick = { inspectedKey = InspectedKey.Queue(item.mediaId) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }

                if (showHistory && uiState.historyItems.isNotEmpty()) {
                    val hasPrecedingSection = (showFailures && uiState.failedItems.isNotEmpty()) ||
                        (showActive && uiState.activeItems.isNotEmpty())
                    item(key = "history_header", contentType = "section_header") {
                        SectionActionHeader(
                            title = "Upload history",
                            count = uiState.historyItems.size,
                            actionLabel = "Clear",
                            onActionClick = { showClearHistoryConfirm = true },
                            modifier = Modifier.padding(top = if (hasPrecedingSection) 14.dp else 0.dp),
                        )
                    }

                    itemsIndexed(
                        items = uiState.historyItems,
                        key = { _, item -> "history_${item.historyId}" },
                        contentType = { _, _ -> "history_item" },
                    ) { index, item ->
                        HistoryUploadCard(
                            item = item,
                            baseUrl = uiState.serverUrl,
                            shape = groupedBackupCardShape(index, uiState.historyItems.size),
                            onClick = { inspectedKey = InspectedKey.History(item.historyId) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }
    }

    inspectedItem?.let { target ->
        UploadDetailBottomSheet(
            target = target,
            baseUrl = uiState.serverUrl,
            onDismissRequest = { inspectedKey = null },
            onRetryItem = { mediaId ->
                inspectedKey = null
                viewModel.retryItem(mediaId)
            },
            onDismissQueueItem = { mediaId ->
                inspectedKey = null
                viewModel.dismissQueueItem(mediaId)
            },
            onDeleteHistoryItem = { historyId ->
                inspectedKey = null
                viewModel.deleteHistoryItem(historyId)
            },
        )
    }

    if (showClearHistoryConfirm) {
        AlertDialog(
            onDismissRequest = { showClearHistoryConfirm = false },
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            title = { Text("Clear upload history?") },
            text = {
                Text("This only clears the activity log on this device. Backed-up photos and videos stay on your server.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearHistoryConfirm = false
                        viewModel.clearHistory()
                    },
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearHistoryConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UploadActivityTopBar(
    hasHistory: Boolean,
    scrollBehavior: TopAppBarScrollBehavior,
    onBack: () -> Unit,
    onClearHistoryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    MediumTopAppBar(
        title = {
            Text(
                text = "Upload activity",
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
            if (hasHistory) {
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "More options",
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Clear history") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onClearHistoryClick()
                            },
                        )
                    }
                }
            }
        },
        windowInsets = WindowInsets.statusBarsIgnoringVisibility,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.background,
            navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
            actionIconContentColor = MaterialTheme.colorScheme.onBackground,
        ),
        scrollBehavior = scrollBehavior,
        modifier = modifier,
    )
}

@Composable
private fun UploadActivityHeroCard(
    uiState: UploadActivityUiState,
    onBackUpNow: () -> Unit,
    onRetryAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isActivelyUploading = uiState.activeInFlightCount > 0
    val hasQueuedOnly = !isActivelyUploading && uiState.queuedCount > 0
    val hasFailures = uiState.failedItems.isNotEmpty()

    val containerColor = when {
        isActivelyUploading -> MaterialTheme.colorScheme.primaryContainer
        hasFailures -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val contentColor = when {
        isActivelyUploading -> MaterialTheme.colorScheme.onPrimaryContainer
        hasFailures -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val secondaryColor = when {
        isActivelyUploading -> MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
        hasFailures -> MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val badgeBgColor = when {
        isActivelyUploading -> MaterialTheme.colorScheme.primary
        hasFailures -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val badgeIconTint = when {
        isActivelyUploading -> MaterialTheme.colorScheme.onPrimary
        hasFailures -> MaterialTheme.colorScheme.onError
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    val icon = when {
        isActivelyUploading -> Icons.Outlined.CloudSync
        hasFailures -> Icons.Outlined.ErrorOutline
        hasQueuedOnly -> Icons.Outlined.Schedule
        else -> Icons.Outlined.CloudDone
    }
    val title = when {
        isActivelyUploading -> {
            val total = uiState.activeItems.size
            if (total == 1) "Backing up 1 item" else "Backing up $total items"
        }

        hasFailures -> {
            val count = uiState.failedItems.size
            if (count == 1) "1 upload failed" else "$count uploads failed"
        }

        hasQueuedOnly -> {
            val count = uiState.queuedCount
            if (count == 1) "1 item waiting to upload" else "$count items waiting to upload"
        }

        uiState.historyItems.isNotEmpty() -> "All caught up"

        else -> "No recent uploads"
    }
    val subtitle = when {
        isActivelyUploading -> {
            val uploaded = UploadActivityFormatting.formatBytes(uiState.activeUploadedBytes)
            val total = UploadActivityFormatting.formatBytes(uiState.activeTotalBytes)
            if (uiState.activeTotalBytes > 0L) "$uploaded of $total" else "Preparing upload…"
        }

        hasFailures -> "Tap a failed item for details or retry all"

        hasQueuedOnly -> "Waiting for backup conditions (Wi-Fi or charging)"

        uiState.historyItems.isNotEmpty() -> {
            val count = uiState.historyItems.size
            "$count recent ${if (count == 1) "upload" else "uploads"} completed"
        }

        else -> "Backed-up photos and videos will appear here"
    }

    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = containerColor,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(badgeBgColor),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = badgeIconTint,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = contentColor,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFeatureSettings = "tnum",
                        ),
                        color = secondaryColor,
                    )
                }
            }

            if (isActivelyUploading) {
                val fraction = uiState.activeProgressFraction
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(CircleShape),
                    )
                } else {
                    LinearProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(CircleShape),
                    )
                }
            }

            if (hasFailures || hasQueuedOnly) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (hasFailures) {
                        Button(
                            onClick = onRetryAll,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isActivelyUploading) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                                contentColor = if (isActivelyUploading) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onError
                                },
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Retry all (${uiState.failedItems.size})",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (hasQueuedOnly) {
                        FilledTonalButton(
                            onClick = onBackUpNow,
                            shape = CircleShape,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CloudUpload,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Upload now",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UploadActivityFilterRow(
    selectedFilter: UploadActivityFilter,
    activeCount: Int,
    failedCount: Int,
    historyCount: Int,
    onSelectFilter: (UploadActivityFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        UploadActivityFilter.entries.forEach { filter ->
            val count = when (filter) {
                UploadActivityFilter.ALL -> null
                UploadActivityFilter.ACTIVE -> activeCount
                UploadActivityFilter.FAILED -> failedCount
                UploadActivityFilter.HISTORY -> historyCount
            }
            val selected = filter == selectedFilter
            val isErrorFilter = filter == UploadActivityFilter.FAILED && failedCount > 0

            val containerColor = when {
                selected && isErrorFilter -> MaterialTheme.colorScheme.errorContainer
                selected -> MaterialTheme.colorScheme.secondaryContainer
                else -> MaterialTheme.colorScheme.surfaceContainer
            }
            val labelColor = when {
                selected && isErrorFilter -> MaterialTheme.colorScheme.onErrorContainer
                selected -> MaterialTheme.colorScheme.onSecondaryContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }

            Surface(
                shape = CircleShape,
                color = containerColor,
                border = if (!selected && isErrorFilter) {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f))
                } else {
                    null
                },
                modifier = Modifier
                    .height(36.dp)
                    .clip(CircleShape)
                    .clickable { onSelectFilter(filter) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = labelColor,
                    )
                    if (count != null && count > 0) {
                        Text(
                            text = count.toString(),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFeatureSettings = "tnum",
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = if (!selected && isErrorFilter) {
                                MaterialTheme.colorScheme.error
                            } else {
                                labelColor.copy(alpha = 0.85f)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionActionHeader(
    title: String,
    count: Int,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 2.dp, top = 4.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
        if (actionLabel != null && onActionClick != null) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onActionClick)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun ActiveUploadCard(
    item: ActiveUploadItemUiModel,
    baseUrl: String,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            UploadMediaThumbnail(
                localContentUri = item.localContentUri,
                cloudId = item.cloudId,
                isVideo = item.isVideo,
                hasThumbnails = item.hasThumbnails,
                baseUrl = baseUrl,
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!item.bucketName.isNullOrBlank()) {
                        UploadMicroTag(text = item.bucketName)
                    }
                }

                Text(
                    text = item.detailLabel,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = if (item.status.isActiveTransfer) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                when (item.status) {
                    UploadStatus.UPLOADING -> {
                        val fraction = item.progress ?: 0f
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(CircleShape),
                        )
                    }

                    UploadStatus.HASHING, UploadStatus.UPLOADED_PENDING_SYNC -> {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(CircleShape),
                        )
                    }

                    UploadStatus.QUEUED, UploadStatus.FAILED -> Unit
                }
            }
        }
    }
}

@Composable
private fun FailedUploadCard(
    item: FailedUploadItemUiModel,
    baseUrl: String,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                UploadMediaThumbnail(
                    localContentUri = item.localContentUri,
                    cloudId = item.cloudId,
                    isVideo = item.isVideo,
                    hasThumbnails = item.hasThumbnails,
                    baseUrl = baseUrl,
                    modifier = Modifier.border(
                        width = 1.5.dp,
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(12.dp),
                    ),
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = item.fileName,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = item.errorSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildString {
                    append(item.sizeLabel)
                    if (!item.bucketName.isNullOrBlank()) {
                        append(" · ")
                        append(item.bucketName)
                    }
                    if (item.attempts > 0) {
                        append(" · ")
                        append("${item.attempts} ")
                        append(if (item.attempts == 1) "attempt" else "attempts")
                    }
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            FilledTonalIconButton(
                onClick = onRetry,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Retry upload",
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss failed upload",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun HistoryUploadCard(
    item: HistoryUploadItemUiModel,
    baseUrl: String,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            UploadMediaThumbnail(
                localContentUri = item.localContentUri,
                cloudId = item.cloudId,
                isVideo = item.isVideo,
                hasThumbnails = item.hasThumbnails,
                baseUrl = baseUrl,
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = item.fileName,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildString {
                    append(item.outcomeLabel)
                    if (item.completedAtLabel.isNotEmpty()) {
                        append(" · ")
                        append(item.completedAtLabel)
                    }
                    append(" · ")
                    append(item.sizeLabel)
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            val isUploaded = item.outcome == UploadHistoryOutcome.UPLOADED
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(
                        if (isUploaded) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isUploaded) Icons.Default.Check else Icons.Outlined.DoneAll,
                    contentDescription = item.outcomeLabel,
                    tint = if (isUploaded) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun UploadMediaThumbnail(
    localContentUri: String?,
    cloudId: String?,
    isVideo: Boolean,
    hasThumbnails: Boolean,
    baseUrl: String,
    modifier: Modifier = Modifier,
) {
    val model = remember(localContentUri, cloudId, isVideo, hasThumbnails, baseUrl) {
        MediaImageRequests.previewModel(
            localContentUri = localContentUri,
            cloudId = cloudId,
            isVideo = isVideo,
            hasThumbnails = hasThumbnails,
            baseUrl = baseUrl,
            heightPx = THUMB_HEIGHT_PX,
            bypassPlatformThumbnail = false,
        )
    }

    Box(
        modifier = modifier
            .size(52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (model != null) {
            AsyncImage(
                model = model,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.CloudUpload,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        if (isVideo) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}

@Composable
private fun UploadMicroTag(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun UploadActivityEmptyState(
    filter: UploadActivityFilter,
    modifier: Modifier = Modifier,
) {
    val (icon, title, body) = when (filter) {
        UploadActivityFilter.ALL -> Triple(
            Icons.Outlined.CloudDone,
            "No upload activity yet",
            "Automatic and manual backups will show their live progress, any errors, and history here.",
        )

        UploadActivityFilter.ACTIVE -> Triple(
            Icons.Outlined.CloudDone,
            "No active uploads",
            "Everything queued for upload has finished.",
        )

        UploadActivityFilter.FAILED -> Triple(
            Icons.Outlined.CloudDone,
            "No upload failures",
            "All recent uploads completed without errors.",
        )

        UploadActivityFilter.HISTORY -> Triple(
            Icons.Outlined.History,
            "No upload history",
            "Completed uploads and server matches are logged here.",
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UploadDetailBottomSheet(
    target: InspectedUploadItem,
    baseUrl: String,
    onDismissRequest: () -> Unit,
    onRetryItem: (mediaId: String) -> Unit,
    onDismissQueueItem: (mediaId: String) -> Unit,
    onDeleteHistoryItem: (historyId: Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = PhotosRadii.Sheet, topEnd = PhotosRadii.Sheet),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (target) {
                is InspectedUploadItem.Failed -> {
                    val item = target.item
                    SheetHeaderRow(
                        localContentUri = item.localContentUri,
                        cloudId = item.cloudId,
                        isVideo = item.isVideo,
                        hasThumbnails = item.hasThumbnails,
                        baseUrl = baseUrl,
                        title = item.fileName,
                        subtitle = "${item.sizeLabel} · ${if (item.isManual) "Manual upload" else "Auto backup"}",
                    )

                    Surface(
                        shape = RoundedCornerShape(PhotosRadii.NestedCard),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = item.errorSummary,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            if (!item.rawError.isNullOrBlank() && item.rawError != item.errorSummary) {
                                Text(
                                    text = item.rawError,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.88f),
                                )
                            }
                        }
                    }

                    SheetMetaColumn(
                        folder = item.bucketName,
                        whenLabel = item.updatedAtLabel.takeIf { it.isNotEmpty() }?.let { "Last attempt · $it" },
                        extra = "${item.attempts} ${if (item.attempts == 1) "attempt" else "attempts"}",
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onDismissQueueItem(item.mediaId) },
                            shape = CircleShape,
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                        ) {
                            Text("Dismiss")
                        }
                        Button(
                            onClick = { onRetryItem(item.mediaId) },
                            shape = CircleShape,
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Retry")
                        }
                    }
                }

                is InspectedUploadItem.Active -> {
                    val item = target.item
                    SheetHeaderRow(
                        localContentUri = item.localContentUri,
                        cloudId = item.cloudId,
                        isVideo = item.isVideo,
                        hasThumbnails = item.hasThumbnails,
                        baseUrl = baseUrl,
                        title = item.fileName,
                        subtitle = "${item.statusLabel} · ${if (item.isManual) "Manual upload" else "Auto backup"}",
                    )

                    if (item.status == UploadStatus.UPLOADING ||
                        item.status == UploadStatus.HASHING ||
                        item.status == UploadStatus.UPLOADED_PENDING_SYNC
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = item.detailLabel,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            val fraction = item.progress
                            if (fraction != null) {
                                LinearProgressIndicator(
                                    progress = { fraction },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(CircleShape),
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(CircleShape),
                                )
                            }
                        }
                    }

                    SheetMetaColumn(
                        folder = item.bucketName,
                        whenLabel = item.updatedAtLabel.takeIf { it.isNotEmpty() }?.let { "Updated · $it" },
                        extra = UploadActivityFormatting.formatBytes(item.totalBytes)
                            .takeIf { item.totalBytes > 0L },
                    )

                    if (!item.status.isActiveTransfer) {
                        OutlinedButton(
                            onClick = { onDismissQueueItem(item.mediaId) },
                            shape = CircleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                        ) {
                            Text("Cancel upload")
                        }
                    }
                }

                is InspectedUploadItem.History -> {
                    val item = target.item
                    SheetHeaderRow(
                        localContentUri = item.localContentUri,
                        cloudId = item.cloudId,
                        isVideo = item.isVideo,
                        hasThumbnails = item.hasThumbnails,
                        baseUrl = baseUrl,
                        title = item.fileName,
                        subtitle = "${item.outcomeLabel} · ${item.sizeLabel}",
                    )

                    SheetMetaColumn(
                        folder = item.bucketName,
                        whenLabel = item.completedAtLabel.takeIf { it.isNotEmpty() }?.let { "Completed · $it" },
                        extra = if (item.isManual) "Manual upload" else "Auto backup",
                    )

                    OutlinedButton(
                        onClick = { onDeleteHistoryItem(item.historyId) },
                        shape = CircleShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                    ) {
                        Text("Remove from history")
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetHeaderRow(
    localContentUri: String?,
    cloudId: String?,
    isVideo: Boolean,
    hasThumbnails: Boolean,
    baseUrl: String,
    title: String,
    subtitle: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        UploadMediaThumbnail(
            localContentUri = localContentUri,
            cloudId = cloudId,
            isVideo = isVideo,
            hasThumbnails = hasThumbnails,
            baseUrl = baseUrl,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SheetMetaColumn(
    folder: String?,
    whenLabel: String?,
    extra: String?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!folder.isNullOrBlank()) {
            SheetMetaRow(icon = Icons.Outlined.Folder, text = folder)
        }
        if (!whenLabel.isNullOrBlank()) {
            SheetMetaRow(icon = Icons.Outlined.Schedule, text = whenLabel)
        }
        if (!extra.isNullOrBlank()) {
            SheetMetaRow(icon = Icons.Outlined.CloudUpload, text = extra)
        }
    }
}

@Composable
private fun SheetMetaRow(
    icon: ImageVector,
    text: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Immutable
private sealed interface InspectedKey {
    data class Queue(val mediaId: String) : InspectedKey
    data class History(val historyId: Long) : InspectedKey
}

private const val THUMB_HEIGHT_PX = 240
