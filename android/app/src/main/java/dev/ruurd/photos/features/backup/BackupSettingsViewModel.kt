package dev.ruurd.photos.features.backup

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.domain.model.BackupSummary
import dev.ruurd.photos.domain.model.backupSummaryOf
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@Immutable
data class BackupSettingsUiState(
    val isLoading: Boolean = true,
    val summary: BackupSummary = BackupSummary(),
    val preferences: BackupPreferences = BackupPreferences(),
    val folders: ImmutableList<DeviceFolderSummary> = persistentListOf(),
)

/** Backup status, global constraints and the per-folder checklist, all live off Room/DataStore. */
class BackupSettingsViewModel(
    private val backupPreferencesSource: BackupPreferencesSource,
    private val deviceFolderRepository: DeviceFolderRepository,
    uploadQueueStore: UploadQueueStore,
    private val enqueueBackupUseCase: EnqueueBackupUseCase,
) : ViewModel() {

    val uiState: StateFlow<BackupSettingsUiState> = combine(
        backupPreferencesSource.preferences,
        uploadQueueStore.observeAll().map(::backupSummaryOf),
        deviceFolderRepository.observeFolderSummaries(),
    ) { preferences, summary, folders ->
        BackupSettingsUiState(
            isLoading = false,
            summary = summary,
            preferences = preferences,
            folders = folders.toPersistentList(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackupSettingsUiState())

    fun setAutoBackupEnabled(enabled: Boolean) {
        viewModelScope.launch { backupPreferencesSource.setAutoBackupEnabled(enabled) }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { backupPreferencesSource.setWifiOnly(enabled) }
    }

    fun setWhileChargingOnly(enabled: Boolean) {
        viewModelScope.launch { backupPreferencesSource.setWhileChargingOnly(enabled) }
    }

    fun setAllowRoaming(enabled: Boolean) {
        viewModelScope.launch { backupPreferencesSource.setAllowRoaming(enabled) }
    }

    fun setFolderBackupEnabled(bucketId: String, enabled: Boolean) {
        viewModelScope.launch { deviceFolderRepository.setBackupEnabled(bucketId, enabled) }
    }

    fun backUpNow() {
        viewModelScope.launch { enqueueBackupUseCase.backUpNow() }
    }

    fun retryFailed() {
        viewModelScope.launch { enqueueBackupUseCase.retryFailed() }
    }
}
