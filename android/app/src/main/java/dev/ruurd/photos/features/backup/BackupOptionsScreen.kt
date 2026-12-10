package dev.ruurd.photos.features.backup

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.ui.theme.PhotosRadii

/**
 * Backup options sub-screen: Default camera roll backup toggle and Device folders summary row.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupOptionsScreen(
    viewModel: BackupSettingsViewModel,
    onBack: () -> Unit,
    onOpenDeviceFolders: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsState()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            BackupInlineTopBar(
                title = "Backup options",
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
            item(key = "default_backup") {
                DefaultBackupToggleCard(
                    hasCameraFolders = uiState.hasCameraFolders,
                    enabled = uiState.isDefaultBackupEnabled,
                    onCheckedChange = viewModel::setDefaultBackupEnabled,
                )
            }

            item(key = "other_options") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BackupSectionHeader(title = "Other options")
                    val folderSubtitle = when {
                        uiState.selectedOtherFoldersCount == 0 -> "Select"
                        else -> "${uiState.selectedOtherFoldersCount} of ${uiState.totalOtherFoldersCount} selected"
                    }
                    BackupPreferenceCard(
                        shape = RoundedCornerShape(PhotosRadii.Card),
                        icon = Icons.Outlined.Folder,
                        title = "Device folders",
                        subtitle = folderSubtitle,
                        onClick = onOpenDeviceFolders,
                    )
                }
            }

            item(key = "backup_note") {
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
}

@Composable
private fun DefaultBackupToggleCard(
    hasCameraFolders: Boolean,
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
            .then(
                if (hasCameraFolders) {
                    Modifier.clickable { onCheckedChange(!enabled) }
                } else {
                    Modifier
                },
            ),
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
                    text = "Default backup",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "All photos and videos from your camera roll on this device will be backed up automatically",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            if (hasCameraFolders) {
                Switch(
                    checked = enabled,
                    onCheckedChange = onCheckedChange,
                )
            } else {
                Text(
                    text = "On",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
