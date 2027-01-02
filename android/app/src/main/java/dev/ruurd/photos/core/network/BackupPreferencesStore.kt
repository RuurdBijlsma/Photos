package dev.ruurd.photos.core.network

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

private val Context.backupDataStore: DataStore<Preferences> by preferencesDataStore(name = "backup_prefs")

/** Defaults match a phone on Wi-Fi: auto backup off until opted in, cellular and roaming left alone. */
@Immutable
data class BackupPreferences(
    val isAutoBackupEnabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val whileChargingOnly: Boolean = false,
    val allowRoaming: Boolean = false,
    val backUpAllFolders: Boolean = false,
)

interface BackupPreferencesSource {
    val preferences: StateFlow<BackupPreferences>

    /** Awaits the initial DataStore load so background workers never read cold-start defaults. */
    suspend fun current(): BackupPreferences = preferences.value

    suspend fun setAutoBackupEnabled(enabled: Boolean)
    suspend fun setWifiOnly(enabled: Boolean)
    suspend fun setWhileChargingOnly(enabled: Boolean)
    suspend fun setAllowRoaming(enabled: Boolean)
    suspend fun setBackUpAllFolders(enabled: Boolean) = Unit
}

class BackupPreferencesStore(
    private val context: Context,
    scope: CoroutineScope,
) : BackupPreferencesSource {

    private val initialLoad = CompletableDeferred<Unit>()
    private val _preferences = MutableStateFlow(BackupPreferences())
    override val preferences: StateFlow<BackupPreferences> = _preferences.asStateFlow()

    init {
        context.backupDataStore.data
            .catch {
                // Keep defaults on read failure and unblock callers waiting on initialLoad.
                initialLoad.complete(Unit)
            }
            .onEach { prefs ->
                _preferences.value = BackupPreferences(
                    isAutoBackupEnabled = prefs[KEY_AUTO_BACKUP] ?: false,
                    wifiOnly = prefs[KEY_WIFI_ONLY] ?: true,
                    whileChargingOnly = prefs[KEY_CHARGING_ONLY] ?: false,
                    allowRoaming = prefs[KEY_ALLOW_ROAMING] ?: false,
                    backUpAllFolders = prefs[KEY_BACKUP_ALL_FOLDERS] ?: false,
                )
                initialLoad.complete(Unit)
            }
            .onCompletion {
                initialLoad.complete(Unit)
            }
            .launchIn(scope)
    }

    override suspend fun current(): BackupPreferences {
        initialLoad.await()
        return _preferences.value
    }

    override suspend fun setAutoBackupEnabled(enabled: Boolean) = write(KEY_AUTO_BACKUP, enabled) {
        it.copy(isAutoBackupEnabled = enabled)
    }

    override suspend fun setWifiOnly(enabled: Boolean) = write(KEY_WIFI_ONLY, enabled) {
        it.copy(wifiOnly = enabled)
    }

    override suspend fun setWhileChargingOnly(enabled: Boolean) = write(KEY_CHARGING_ONLY, enabled) {
        it.copy(whileChargingOnly = enabled)
    }

    override suspend fun setAllowRoaming(enabled: Boolean) = write(KEY_ALLOW_ROAMING, enabled) {
        it.copy(allowRoaming = enabled)
    }

    override suspend fun setBackUpAllFolders(enabled: Boolean) = write(KEY_BACKUP_ALL_FOLDERS, enabled) {
        it.copy(backUpAllFolders = enabled)
    }

    private suspend fun write(
        key: Preferences.Key<Boolean>,
        value: Boolean,
        update: (BackupPreferences) -> BackupPreferences,
    ) {
        initialLoad.await()
        _preferences.update(update)
        withContext(NonCancellable) {
            context.backupDataStore.edit { it[key] = value }
        }
    }

    private companion object {
        val KEY_AUTO_BACKUP = booleanPreferencesKey("auto_backup_enabled")
        val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val KEY_CHARGING_ONLY = booleanPreferencesKey("while_charging_only")
        val KEY_ALLOW_ROAMING = booleanPreferencesKey("allow_roaming")
        val KEY_BACKUP_ALL_FOLDERS = booleanPreferencesKey("backup_all_folders")
    }
}
