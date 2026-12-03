package dev.ruurd.photos.features.backup

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.domain.model.BackupSummary
import dev.ruurd.photos.domain.model.User
import dev.ruurd.photos.ui.theme.PhotosRadii

/**
 * Backup settings hub: master toggle, account + device backup status card, Upload activity entry,
 * Backup options entry, and segmented Preferences cards.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSettingsScreen(
    viewModel: BackupSettingsViewModel,
    onBack: () -> Unit,
    onOpenBackupOptions: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenUploadActivity: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val preferences = uiState.preferences
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var showMobileDataDialog by rememberSaveable { mutableStateOf(false) }
    var showVisibilitySheet by rememberSaveable { mutableStateOf(false) }

    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            BackupMediumTopBar(
                title = "Backup settings",
                scrollBehavior = scrollBehavior,
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = navBarBottom + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "master_toggle") {
                MasterBackupCard(
                    enabled = preferences.isAutoBackupEnabled,
                    onCheckedChange = viewModel::setAutoBackupEnabled,
                )
            }

            item(key = "account_and_status") {
                AccountBackupCard(
                    user = uiState.currentUser,
                    summary = uiState.summary,
                    historyCount = uiState.historyCount,
                    backedUpItems = uiState.totalBackedUpItemsCount,
                    totalDeviceItems = uiState.totalDeviceItemsCount,
                    onBackUpNow = viewModel::backUpNow,
                    onRetryFailed = viewModel::retryFailed,
                    onOpenUploadActivity = onOpenUploadActivity,
                )
            }

            item(key = "backup_options") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BackupSectionHeader(title = "Backup options")
                    DefaultBackupSummaryCard(
                        isDefaultBackupEnabled = uiState.isDefaultBackupEnabled,
                        selectedOtherCount = uiState.selectedOtherFoldersCount,
                        onClick = onOpenBackupOptions,
                    )
                }
            }

            item(key = "preferences") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BackupSectionHeader(title = "Preferences")
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BackupPreferenceCard(
                            shape = groupedBackupCardShape(index = 0, count = 3),
                            icon = Icons.Outlined.SignalCellularAlt,
                            title = "Mobile data usage",
                            subtitle = uiState.mobileDataMode.summary,
                            onClick = { showMobileDataDialog = true },
                        )
                        BackupPreferenceCard(
                            shape = groupedBackupCardShape(index = 1, count = 3),
                            icon = Icons.Outlined.BatteryChargingFull,
                            title = "While charging",
                            subtitle = if (preferences.whileChargingOnly) {
                                "Only back up while device is plugged in"
                            } else {
                                "Back up on battery or while charging"
                            },
                            onClick = {
                                viewModel.setWhileChargingOnly(!preferences.whileChargingOnly)
                            },
                            trailing = {
                                Switch(
                                    checked = preferences.whileChargingOnly,
                                    onCheckedChange = viewModel::setWhileChargingOnly,
                                )
                            },
                        )
                        BackupPreferenceCard(
                            shape = groupedBackupCardShape(index = 2, count = 3),
                            icon = Icons.Outlined.Visibility,
                            title = "Timeline visibility",
                            subtitle = if (uiState.folders.isEmpty()) {
                                "Show or hide device folders in your timeline"
                            } else {
                                "${uiState.visibleTimelineFoldersCount} of ${uiState.folders.size} folders shown in timeline"
                            },
                            onClick = { showVisibilitySheet = true },
                        )
                    }
                }
            }

            item(key = "privacy_note") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.VerifiedUser,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Text(
                        text = "The photos and videos that you back up are stored privately on your Ruurd Photos server.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (showMobileDataDialog) {
        AlertDialog(
            onDismissRequest = { showMobileDataDialog = false },
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            title = { Text("Mobile data usage") },
            text = {
                Column {
                    MobileDataMode.entries.forEach { mode ->
                        MobileDataUsageChoiceRow(
                            mode = mode,
                            selected = mode == uiState.mobileDataMode,
                            onClick = {
                                viewModel.setMobileDataMode(mode)
                                showMobileDataDialog = false
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showMobileDataDialog = false }) {
                    Text("Close")
                }
            },
        )
    }

    if (showVisibilitySheet) {
        TimelineVisibilitySheet(
            folders = uiState.folders,
            baseUrl = uiState.serverUrl,
            onToggleFolder = viewModel::setFolderShowInTimeline,
            onDismissRequest = { showVisibilitySheet = false },
        )
    }
}

@Composable
private fun MasterBackupCard(
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(PhotosRadii.Card))
            .clickable { onCheckedChange(!enabled) },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = if (enabled) "Backup is on" else "Backup is off",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Back up photos and videos from this device automatically",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Switch(
                checked = enabled,
                onCheckedChange = onCheckedChange,
            )
        }
    }
}

@Composable
private fun AccountBackupCard(
    user: User?,
    summary: BackupSummary,
    historyCount: Int,
    backedUpItems: Int,
    totalDeviceItems: Int,
    onBackUpNow: () -> Unit,
    onRetryFailed: () -> Unit,
    onOpenUploadActivity: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val initial = user?.name?.take(1)?.uppercase()
        ?: user?.email?.take(1)?.uppercase()
        ?: "U"

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Surface(
            shape = groupedBackupCardShape(index = 0, count = 3),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = initial,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = user?.name ?: "Photos User",
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!user?.email.isNullOrBlank()) {
                        Text(
                            text = user.email,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Surface(
            shape = groupedBackupCardShape(index = 1, count = 3),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val primaryLabel = when {
                    summary.activeCount > 0 -> "Backing up…"
                    summary.hasWork -> "Waiting to back up"
                    totalDeviceItems == 0 -> "Up to date"
                    else -> "$backedUpItems backed up"
                }
                val secondaryLabel = when {
                    summary.hasWork -> buildString {
                        append("${summary.activeCount} active · ${summary.queuedCount} queued")
                        if (summary.failedCount > 0) append(" · ${summary.failedCount} failed")
                    }

                    summary.failedCount > 0 -> "${summary.failedCount} failed"

                    totalDeviceItems > 0 -> "$totalDeviceItems on device"

                    else -> "No local items"
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        text = primaryLabel,
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = secondaryLabel,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                val activeProgress = summary.activeProgress
                when {
                    activeProgress != null -> LinearProgressIndicator(
                        progress = { activeProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(CircleShape),
                    )

                    summary.activeCount > 0 -> LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(CircleShape),
                    )

                    else -> {
                        val coverage = if (totalDeviceItems > 0) {
                            (backedUpItems.toFloat() / totalDeviceItems.toFloat()).coerceIn(0f, 1f)
                        } else {
                            1f
                        }
                        LinearProgressIndicator(
                            progress = { coverage },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(CircleShape),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = onBackUpNow,
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp),
                    ) {
                        Text(
                            text = "Back up now",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (summary.failedCount > 0) {
                        FilledTonalButton(
                            onClick = onRetryFailed,
                            shape = CircleShape,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                        ) {
                            Text(
                                text = "Retry (${summary.failedCount})",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        UploadActivityEntryCard(
            shape = groupedBackupCardShape(index = 2, count = 3),
            summary = summary,
            historyCount = historyCount,
            onClick = onOpenUploadActivity,
        )
    }
}

@Composable
private fun UploadActivityEntryCard(
    shape: RoundedCornerShape,
    summary: BackupSummary,
    historyCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val icon = when {
        summary.activeCount > 0 -> Icons.Outlined.CloudSync
        summary.failedCount > 0 -> Icons.Outlined.ErrorOutline
        else -> Icons.Outlined.History
    }
    val iconTint = when {
        summary.activeCount > 0 -> MaterialTheme.colorScheme.primary
        summary.failedCount > 0 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val subtitle = when {
        summary.hasWork -> buildString {
            if (summary.activeCount > 0) append("${summary.activeCount} active")
            if (summary.queuedCount > 0) {
                if (isNotEmpty()) append(" · ")
                append("${summary.queuedCount} queued")
            }
            if (summary.failedCount > 0) append(" · ${summary.failedCount} failed")
        }

        summary.failedCount > 0 -> {
            val plural = if (summary.failedCount == 1) "upload" else "uploads"
            "${summary.failedCount} $plural failed · Tap to review"
        }

        historyCount > 0 -> {
            val plural = if (historyCount == 1) "upload" else "uploads"
            "$historyCount recent $plural"
        }

        else -> "Active uploads, failures & history"
    }

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Upload activity",
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (summary.failedCount > 0 && !summary.hasWork) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            if (summary.failedCount > 0) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Text(
                        text = summary.failedCount.toString(),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
            } else if (summary.hasWork) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = (summary.activeCount + summary.queuedCount).toString(),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DefaultBackupSummaryCard(
    isDefaultBackupEnabled: Boolean,
    selectedOtherCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val subtitle = buildString {
        append(
            if (isDefaultBackupEnabled) {
                "All photos and videos in camera roll"
            } else {
                "Camera roll backup is off"
            },
        )
        if (selectedOtherCount > 0) {
            append(" · $selectedOtherCount ")
            append(if (selectedOtherCount == 1) "other folder" else "other folders")
        }
    }

    BackupPreferenceCard(
        shape = RoundedCornerShape(PhotosRadii.Card),
        icon = Icons.Outlined.CloudUpload,
        title = "Default backup",
        subtitle = subtitle,
        onClick = onClick,
        trailing = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        modifier = modifier,
    )
}
