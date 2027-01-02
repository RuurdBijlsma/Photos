package dev.ruurd.photos.features.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** First-run backup choices; reads/writes the same preferences as Backup settings. */
class OnboardingViewModel(
    private val backupPreferencesSource: BackupPreferencesSource,
    private val enqueueBackupUseCase: EnqueueBackupUseCase,
) : ViewModel() {

    val preferences: StateFlow<BackupPreferences> = backupPreferencesSource.preferences

    fun setAutoBackupEnabled(enabled: Boolean) {
        viewModelScope.launch {
            backupPreferencesSource.setAutoBackupEnabled(enabled)
            if (enabled) {
                enqueueBackupUseCase.enqueueAutoBackup()
            }
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { backupPreferencesSource.setWifiOnly(enabled) }
    }

    fun setWhileChargingOnly(enabled: Boolean) {
        viewModelScope.launch { backupPreferencesSource.setWhileChargingOnly(enabled) }
    }
}
