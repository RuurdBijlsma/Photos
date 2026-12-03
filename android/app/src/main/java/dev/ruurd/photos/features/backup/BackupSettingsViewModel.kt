package dev.ruurd.photos.features.backup

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.database.dao.FolderCoverItem
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.domain.model.AuthState
import dev.ruurd.photos.domain.model.BackupSummary
import dev.ruurd.photos.domain.model.DeviceFolderRules
import dev.ruurd.photos.domain.model.User
import dev.ruurd.photos.domain.model.backupSummaryOf
import dev.ruurd.photos.domain.repository.AuthRepository
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import dev.ruurd.photos.domain.repository.UploadHistoryStore
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class MobileDataMode(
    val title: String,
    val summary: String,
) {
    WIFI_ONLY(
        title = "Wi-Fi only",
        summary = "Never back up using mobile data",
    ),
    MOBILE_DATA_NO_ROAMING(
        title = "Wi-Fi & mobile data",
        summary = "Use mobile data when Wi-Fi isn't available",
    ),
    MOBILE_DATA_WITH_ROAMING(
        title = "Include roaming",
        summary = "Use mobile data, including while roaming",
    ),
    ;

    companion object {
        fun fromPreferences(prefs: BackupPreferences): MobileDataMode = when {
            prefs.wifiOnly -> WIFI_ONLY
            !prefs.allowRoaming -> MOBILE_DATA_NO_ROAMING
            else -> MOBILE_DATA_WITH_ROAMING
        }
    }
}

@Immutable
data class BackupSettingsUiState(
    val isLoading: Boolean = true,
    val currentUser: User? = null,
    val serverUrl: String = "",
    val summary: BackupSummary = BackupSummary(),
    val historyCount: Int = 0,
    val preferences: BackupPreferences = BackupPreferences(),
    val folders: ImmutableList<DeviceFolderSummary> = persistentListOf(),
) {
    val mobileDataMode: MobileDataMode
        get() = MobileDataMode.fromPreferences(preferences)

    val hasCameraFolders: Boolean
        get() = folders.any { DeviceFolderRules.isCameraFolder(it.relativePath) }

    val isDefaultBackupEnabled: Boolean
        get() {
            val cameraFolders = folders.filter { DeviceFolderRules.isCameraFolder(it.relativePath) }
            return cameraFolders.isEmpty() || cameraFolders.any { it.backupEnabled }
        }

    val selectedOtherFoldersCount: Int
        get() = folders.count {
            !DeviceFolderRules.isCameraFolder(it.relativePath) && it.backupEnabled
        }

    val totalOtherFoldersCount: Int
        get() = folders.count { !DeviceFolderRules.isCameraFolder(it.relativePath) }

    val visibleTimelineFoldersCount: Int
        get() = folders.count { it.showInTimeline }

    val totalDeviceItemsCount: Int
        get() = folders.sumOf { it.itemCount }

    val totalBackedUpItemsCount: Int
        get() = folders.sumOf { it.backedUpCount }
}

/** Backup status, account overview, constraints and timeline visibility, live off Room/DataStore. */
class BackupSettingsViewModel(
    authRepository: AuthRepository,
    private val backupPreferencesSource: BackupPreferencesSource,
    private val deviceFolderRepository: DeviceFolderRepository,
    uploadQueueStore: UploadQueueStore,
    private val enqueueBackupUseCase: EnqueueBackupUseCase,
    uploadHistoryStore: UploadHistoryStore? = null,
) : ViewModel() {

    private val activityCountsFlow = combine(
        uploadQueueStore.observeAll().map(::backupSummaryOf).distinctUntilChanged(),
        (uploadHistoryStore?.observeCount() ?: flowOf(0)).distinctUntilChanged(),
    ) { summary, historyCount ->
        summary to historyCount
    }

    val uiState: StateFlow<BackupSettingsUiState> = combine(
        authRepository.authState,
        authRepository.serverUrl,
        backupPreferencesSource.preferences,
        activityCountsFlow,
        deviceFolderRepository.observeFolderSummaries(),
    ) { authState, serverUrl, preferences, (summary, historyCount), folders ->
        BackupSettingsUiState(
            isLoading = false,
            currentUser = (authState as? AuthState.Authenticated)?.user,
            serverUrl = serverUrl,
            summary = summary,
            historyCount = historyCount,
            preferences = preferences,
            folders = folders.toPersistentList(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackupSettingsUiState())

    fun setAutoBackupEnabled(enabled: Boolean) {
        viewModelScope.launch {
            backupPreferencesSource.setAutoBackupEnabled(enabled)
            if (enabled) {
                enqueueBackupUseCase.enqueueAutoBackup()
            }
        }
    }

    fun setMobileDataMode(mode: MobileDataMode) {
        viewModelScope.launch {
            when (mode) {
                MobileDataMode.WIFI_ONLY -> {
                    backupPreferencesSource.setWifiOnly(true)
                    backupPreferencesSource.setAllowRoaming(false)
                }

                MobileDataMode.MOBILE_DATA_NO_ROAMING -> {
                    backupPreferencesSource.setWifiOnly(false)
                    backupPreferencesSource.setAllowRoaming(false)
                }

                MobileDataMode.MOBILE_DATA_WITH_ROAMING -> {
                    backupPreferencesSource.setWifiOnly(false)
                    backupPreferencesSource.setAllowRoaming(true)
                }
            }
        }
    }

    fun setWhileChargingOnly(enabled: Boolean) {
        viewModelScope.launch { backupPreferencesSource.setWhileChargingOnly(enabled) }
    }

    fun setDefaultBackupEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val updates = uiState.value.folders
                .filter { DeviceFolderRules.isCameraFolder(it.relativePath) }
                .associate { it.bucketId to enabled }
            if (updates.isNotEmpty()) {
                deviceFolderRepository.updateFolderBackups(updates)
                if (enabled) {
                    enqueueBackupUseCase.enqueueAutoBackup()
                }
            }
        }
    }

    fun setFolderShowInTimeline(bucketId: String, show: Boolean) {
        viewModelScope.launch { deviceFolderRepository.setShowInTimeline(bucketId, show) }
    }

    fun backUpNow() {
        viewModelScope.launch { enqueueBackupUseCase.backUpNow() }
    }

    fun retryFailed() {
        viewModelScope.launch { enqueueBackupUseCase.retryFailed() }
    }
}

@Immutable
data class FolderBackupCardUiModel(
    val bucketId: String,
    val displayName: String,
    val itemCount: Int,
    val backedUpCount: Int,
    val isSelected: Boolean,
    val covers: ImmutableList<FolderCoverItem>,
)

@Immutable
data class BackupDeviceFoldersUiState(
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val backUpAllFolders: Boolean = false,
    val folders: ImmutableList<FolderBackupCardUiModel> = persistentListOf(),
    val allFolders: ImmutableList<DeviceFolderSummary> = persistentListOf(),
    val hasPendingChanges: Boolean = false,
    val serverUrl: String = "",
)

/**
 * Draft-backed selection state for the 2×2 device folders grid so toggling cards previews changes
 * immediately and only persists + queues uploads when "Save and back up" is confirmed.
 */
class BackupDeviceFoldersViewModel(
    authRepository: AuthRepository,
    private val backupPreferencesSource: BackupPreferencesSource,
    private val deviceFolderRepository: DeviceFolderRepository,
    private val enqueueBackupUseCase: EnqueueBackupUseCase,
) : ViewModel() {

    private val draftBackUpAll = MutableStateFlow<Boolean?>(null)
    private val draftSelections = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    private val isSaving = MutableStateFlow(false)

    private val persistedFlow = combine(
        authRepository.serverUrl,
        backupPreferencesSource.preferences,
        deviceFolderRepository.observeFolderSummaries(),
        deviceFolderRepository.observeFolderCoverItems(),
    ) { serverUrl, preferences, folders, covers ->
        PersistedSnapshot(
            serverUrl = serverUrl,
            preferences = preferences,
            folders = folders,
            coversByBucket = covers,
        )
    }

    private val draftFlow = combine(
        draftBackUpAll,
        draftSelections,
        isSaving,
    ) { backUpAll, selections, saving ->
        DraftSnapshot(backUpAll = backUpAll, selections = selections, isSaving = saving)
    }

    val uiState: StateFlow<BackupDeviceFoldersUiState> = combine(
        persistedFlow,
        draftFlow,
    ) { persisted, draft ->
        val nonCamera = persisted.folders.filter { !DeviceFolderRules.isCameraFolder(it.relativePath) }
        val effectiveBackUpAll = draft.backUpAll ?: persisted.preferences.backUpAllFolders
        val cards = nonCamera.map { folder ->
            val effectiveSelected = draft.selections[folder.bucketId] ?: folder.backupEnabled
            val covers = persisted.coversByBucket[folder.bucketId].orEmpty().toImmutableList()
            FolderBackupCardUiModel(
                bucketId = folder.bucketId,
                displayName = folder.displayName,
                itemCount = folder.itemCount,
                backedUpCount = folder.backedUpCount,
                isSelected = effectiveSelected,
                covers = covers,
            )
        }.toPersistentList()

        val hasFolderChanges = nonCamera.any { folder ->
            val effectiveSelected = draft.selections[folder.bucketId] ?: folder.backupEnabled
            effectiveSelected != folder.backupEnabled
        }
        val hasChanges = effectiveBackUpAll != persisted.preferences.backUpAllFolders || hasFolderChanges

        BackupDeviceFoldersUiState(
            isLoading = false,
            isSaving = draft.isSaving,
            backUpAllFolders = effectiveBackUpAll,
            folders = cards,
            allFolders = persisted.folders.toPersistentList(),
            hasPendingChanges = hasChanges,
            serverUrl = persisted.serverUrl,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackupDeviceFoldersUiState())

    fun toggleFolder(bucketId: String) {
        if (isSaving.value) return
        val current = uiState.value
        val card = current.folders.firstOrNull { it.bucketId == bucketId } ?: return
        val nextSelected = !card.isSelected
        draftSelections.value = draftSelections.value + (bucketId to nextSelected)
        if (!nextSelected && current.backUpAllFolders) {
            draftBackUpAll.value = false
        }
    }

    fun setBackUpAll(enabled: Boolean) {
        if (isSaving.value) return
        draftBackUpAll.value = enabled
        draftSelections.value = uiState.value.folders.associate { it.bucketId to enabled }
    }

    fun setFolderShowInTimeline(bucketId: String, show: Boolean) {
        viewModelScope.launch { deviceFolderRepository.setShowInTimeline(bucketId, show) }
    }

    fun saveAndBackUp(onSaved: () -> Unit) {
        if (isSaving.value) return
        viewModelScope.launch {
            isSaving.value = true
            try {
                val persistedPrefs = backupPreferencesSource.current()
                val persistedFolders = deviceFolderRepository.observeFolderSummaries().first()
                val nonCamera = persistedFolders.filter { !DeviceFolderRules.isCameraFolder(it.relativePath) }
                val effectiveBackUpAll = draftBackUpAll.value ?: persistedPrefs.backUpAllFolders
                val draftMap = draftSelections.value

                val updates = buildMap {
                    for (folder in nonCamera) {
                        val nextSelected = draftMap[folder.bucketId] ?: folder.backupEnabled
                        if (nextSelected != folder.backupEnabled) {
                            put(folder.bucketId, nextSelected)
                        }
                    }
                }

                if (effectiveBackUpAll != persistedPrefs.backUpAllFolders) {
                    backupPreferencesSource.setBackUpAllFolders(effectiveBackUpAll)
                }
                if (updates.isNotEmpty()) {
                    deviceFolderRepository.updateFolderBackups(updates)
                }

                val hasEnabledAny = effectiveBackUpAll || updates.values.any { it }
                if (hasEnabledAny) {
                    if (!persistedPrefs.isAutoBackupEnabled) {
                        backupPreferencesSource.setAutoBackupEnabled(true)
                    }
                    enqueueBackupUseCase.enqueueAutoBackup()
                }
                onSaved()
            } finally {
                isSaving.value = false
            }
        }
    }

    private data class PersistedSnapshot(
        val serverUrl: String,
        val preferences: BackupPreferences,
        val folders: List<DeviceFolderSummary>,
        val coversByBucket: Map<String, List<FolderCoverItem>>,
    )

    private data class DraftSnapshot(
        val backUpAll: Boolean?,
        val selections: Map<String, Boolean>,
        val isSaving: Boolean,
    )
}
