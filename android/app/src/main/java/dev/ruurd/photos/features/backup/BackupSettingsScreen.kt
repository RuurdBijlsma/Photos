package dev.ruurd.photos.features.backup

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.domain.model.BackupSummary
import dev.ruurd.photos.ui.theme.PhotosRadii

/** Upload queue status, global constraints and the per-folder backup checklist. */
@Composable
fun BackupSettingsScreen(
    viewModel: BackupSettingsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsState()
    val preferences = uiState.preferences

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()),
    ) {
        Row(
            modifier = Modifier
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
                text = "Backup settings",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        LazyColumn(
            contentPadding = PaddingValues(
                start = 24.dp,
                end = 24.dp,
                bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { UploadStatusCard(summary = uiState.summary) }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = viewModel::backUpNow,
                        shape = RoundedCornerShape(PhotosRadii.NestedCard),
                        modifier = Modifier.weight(1f),
                    ) { Text("Back up now") }
                    OutlinedButton(
                        onClick = viewModel::retryFailed,
                        enabled = uiState.summary.failedCount > 0,
                        shape = RoundedCornerShape(PhotosRadii.NestedCard),
                        modifier = Modifier.weight(1f),
                    ) { Text("Retry failed") }
                }
            }

            item {
                SettingsGroup {
                    SettingsSwitch(
                        label = "Auto backup",
                        checked = preferences.isAutoBackupEnabled,
                        onCheckedChange = viewModel::setAutoBackupEnabled,
                    )
                    SettingsSwitch(
                        label = "Wi-Fi only",
                        checked = preferences.wifiOnly,
                        onCheckedChange = viewModel::setWifiOnly,
                    )
                    SettingsSwitch(
                        label = "While charging",
                        checked = preferences.whileChargingOnly,
                        onCheckedChange = viewModel::setWhileChargingOnly,
                    )
                    SettingsSwitch(
                        label = "Allow roaming",
                        checked = preferences.allowRoaming,
                        onCheckedChange = viewModel::setAllowRoaming,
                    )
                }
            }

            item {
                Text(
                    text = "Folders",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            if (uiState.folders.isEmpty() && !uiState.isLoading) {
                item {
                    Text(
                        text = "No device folders found yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            items(uiState.folders, key = { it.bucketId }) { folder ->
                FolderBackupRow(
                    folder = folder,
                    onCheckedChange = {
                        viewModel.setFolderBackupEnabled(folder.bucketId, it)
                    },
                )
            }
        }
    }
}

@Composable
private fun UploadStatusCard(
    summary: BackupSummary,
    modifier: Modifier = Modifier,
) {
    Card(
        shape = RoundedCornerShape(PhotosRadii.Card),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = when {
                    summary.activeCount > 0 -> "Backing up…"
                    summary.hasWork -> "Waiting to back up"
                    else -> "Up to date"
                },
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = buildString {
                    append("${summary.activeCount} uploading · ${summary.queuedCount} queued")
                    if (summary.failedCount > 0) append(" · ${summary.failedCount} failed")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val activeProgress = summary.activeProgress
            if (activeProgress != null) {
                LinearProgressIndicator(
                    progress = { activeProgress },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (summary.activeCount > 0) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun SettingsGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(PhotosRadii.Card),
            )
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        content()
    }
}

@Composable
private fun SettingsSwitch(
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
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun FolderBackupRow(
    folder: DeviceFolderSummary,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = folder.displayName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${folder.backedUpCount} of ${folder.itemCount} backed up",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = folder.backupEnabled, onCheckedChange = onCheckedChange)
    }
}
