package dev.ruurd.photos.core.network

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.ruurd.photos.core.database.AppDatabase
import dev.ruurd.photos.core.network.cookie.PersistentCookieJar
import dev.ruurd.photos.domain.model.AuthState
import dev.ruurd.photos.domain.model.User
import dev.ruurd.photos.domain.repository.ScanStateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Context.sessionDataStore: DataStore<Preferences> by preferencesDataStore(name = "session_prefs")

class SessionManager(
    private val context: Context,
    private val cookieJar: PersistentCookieJar,
    scope: CoroutineScope,
    private val onClearSessionData: suspend () -> Unit = {},
) : SyncTimestampStore,
    ScanStateStore {
    companion object {
        const val DEFAULT_SERVER_URL = "https://photos.ruurd.dev"

        private val KEY_SERVER_URL = stringPreferencesKey("server_url")
        private val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        private val KEY_USER_ID = intPreferencesKey("user_id")
        private val KEY_USER_EMAIL = stringPreferencesKey("user_email")
        private val KEY_USER_NAME = stringPreferencesKey("user_name")
        private val KEY_USER_ROLE = stringPreferencesKey("user_role")
        private val KEY_USER_MEDIA_FOLDER = stringPreferencesKey("user_media_folder")
        private val KEY_USER_AVATAR_ID = stringPreferencesKey("user_avatar_id")
        private val KEY_LATEST_SYNC_TIMESTAMP = longPreferencesKey("latest_sync_timestamp")
        private val KEY_SYNCED_SCHEMA_VERSION = intPreferencesKey("synced_schema_version")
        private val KEY_SCAN_SIGNATURE = stringPreferencesKey("scan_signature")
    }

    private val sessionMutex = Mutex()

    @Volatile
    private var signingOut = false

    private val _serverUrl = MutableStateFlow(DEFAULT_SERVER_URL)
    val serverUrl: StateFlow<String> = _serverUrl.asStateFlow()

    private val _authState = MutableStateFlow<AuthState>(AuthState.Loading)
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val _isSessionActive = MutableStateFlow(false)
    val isSessionActiveFlow: StateFlow<Boolean> = _isSessionActive.asStateFlow()

    private val _onboardingCompleted = MutableStateFlow(false)
    val onboardingCompleted: StateFlow<Boolean> = _onboardingCompleted.asStateFlow()

    private val _latestSyncTimestamp = MutableStateFlow(0L)
    override val latestSyncTimestamp: StateFlow<Long> = _latestSyncTimestamp.asStateFlow()

    private val _hasScanSignature = MutableStateFlow(false)
    override val hasScanSignature: StateFlow<Boolean> = _hasScanSignature.asStateFlow()

    /**
     * False both when unauthenticated and while [setUnauthenticated] is tearing down session data,
     * so background workers stop touching or scheduling work before `authState` transitions to
     * [AuthState.Unauthenticated].
     */
    val isSessionActive: Boolean
        get() = !signingOut && _authState.value is AuthState.Authenticated

    private val initJob: Job = scope.launch {
        try {
            val prefs = context.sessionDataStore.data.first()
            val url = prefs[KEY_SERVER_URL] ?: DEFAULT_SERVER_URL
            _serverUrl.value = normalizeServerUrl(url).ifEmpty { DEFAULT_SERVER_URL }
            val existingInstall = prefs[KEY_SERVER_URL] != null || prefs[KEY_USER_ID] != null
            val onboardingCompleted = prefs[KEY_ONBOARDING_COMPLETED] ?: existingInstall
            _onboardingCompleted.value = onboardingCompleted
            if (prefs[KEY_ONBOARDING_COMPLETED] == null) {
                // Persist the fresh-install decision now so signing in before finishing the wizard
                // cannot later look like an upgrade from an older install.
                context.sessionDataStore.edit { edited -> edited[KEY_ONBOARDING_COMPLETED] = onboardingCompleted }
            }
            // A Room schema upgrade adds fields that delta sync only sends for items changed since
            // its cursor, so drop the cursor once to force a full snapshot that backfills them.
            if (prefs[KEY_SYNCED_SCHEMA_VERSION] != AppDatabase.VERSION) {
                _latestSyncTimestamp.value = 0L
                context.sessionDataStore.edit { edited ->
                    edited.remove(KEY_LATEST_SYNC_TIMESTAMP)
                    edited[KEY_SYNCED_SCHEMA_VERSION] = AppDatabase.VERSION
                }
            } else {
                _latestSyncTimestamp.value = prefs[KEY_LATEST_SYNC_TIMESTAMP] ?: 0L
            }
            _hasScanSignature.value = prefs[KEY_SCAN_SIGNATURE] != null

            val userId = prefs[KEY_USER_ID]
            val email = prefs[KEY_USER_EMAIL]
            val name = prefs[KEY_USER_NAME]
            val role = prefs[KEY_USER_ROLE]

            val loadedState = if (userId != null && email != null && name != null && role != null) {
                AuthState.Authenticated(
                    User(
                        id = userId,
                        email = email,
                        name = name,
                        role = role,
                        mediaFolder = prefs[KEY_USER_MEDIA_FOLDER],
                        avatarId = prefs[KEY_USER_AVATAR_ID],
                    ),
                )
            } else {
                AuthState.Unauthenticated
            }
            _authState.value = loadedState
            _isSessionActive.value = !signingOut && loadedState is AuthState.Authenticated
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _authState.value = AuthState.Unauthenticated
            _isSessionActive.value = false
        }
    }

    /**
     * Waits for the initial DataStore load so background workers on a cold start do not mistake
     * [AuthState.Loading] for signed out or read the fallback server URL.
     */
    suspend fun awaitAuthState(): AuthState {
        initJob.join()
        return _authState.value
    }

    suspend fun completeOnboarding() {
        initJob.join()
        context.sessionDataStore.edit { prefs -> prefs[KEY_ONBOARDING_COMPLETED] = true }
        _onboardingCompleted.value = true
    }

    suspend fun setServerUrl(url: String) {
        initJob.join()
        val cleanUrl = normalizeServerUrl(url)
        _serverUrl.value = cleanUrl
        context.sessionDataStore.edit { prefs ->
            prefs[KEY_SERVER_URL] = cleanUrl
        }
    }

    suspend fun setAuthenticated(user: User) {
        initJob.join()
        sessionMutex.withLock {
            _authState.value = AuthState.Authenticated(user)
            _isSessionActive.value = !signingOut
            context.sessionDataStore.edit { prefs ->
                prefs[KEY_USER_ID] = user.id
                prefs[KEY_USER_EMAIL] = user.email
                prefs[KEY_USER_NAME] = user.name
                prefs[KEY_USER_ROLE] = user.role
                if (user.mediaFolder != null) {
                    prefs[KEY_USER_MEDIA_FOLDER] = user.mediaFolder
                } else {
                    prefs.remove(KEY_USER_MEDIA_FOLDER)
                }
                if (user.avatarId != null) {
                    prefs[KEY_USER_AVATAR_ID] = user.avatarId
                } else {
                    prefs.remove(KEY_USER_AVATAR_ID)
                }
            }
        }
    }

    /**
     * The single sign-out path: callers decide *when* to sign out, and this drops everything that
     * makes the session work. Clearing the cookies here keeps a caller from leaving the app signed
     * in server-side while the UI shows the login screen.
     */
    suspend fun setUnauthenticated() {
        initJob.join()
        sessionMutex.withLock {
            if (_authState.value is AuthState.Unauthenticated) return@withLock
            signingOut = true
            _isSessionActive.value = false
            try {
                cookieJar.clear()
                try {
                    onClearSessionData()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort local cleanup; never block signing out.
                }
                _latestSyncTimestamp.value = 0L
                _hasScanSignature.value = false
                _authState.value = AuthState.Unauthenticated
                context.sessionDataStore.edit { prefs ->
                    prefs.remove(KEY_USER_ID)
                    prefs.remove(KEY_USER_EMAIL)
                    prefs.remove(KEY_USER_NAME)
                    prefs.remove(KEY_USER_ROLE)
                    prefs.remove(KEY_USER_MEDIA_FOLDER)
                    prefs.remove(KEY_USER_AVATAR_ID)
                    prefs.remove(KEY_LATEST_SYNC_TIMESTAMP)
                    prefs.remove(KEY_SYNCED_SCHEMA_VERSION)
                    // The local rows are gone, so the next scan must not be skipped as unchanged.
                    prefs.remove(KEY_SCAN_SIGNATURE)
                }
            } finally {
                signingOut = false
                _isSessionActive.value = _authState.value is AuthState.Authenticated
            }
        }
    }

    override suspend fun setLatestSyncTimestamp(timestamp: Long) {
        initJob.join()
        _latestSyncTimestamp.value = timestamp
        context.sessionDataStore.edit { prefs ->
            prefs[KEY_LATEST_SYNC_TIMESTAMP] = timestamp
        }
    }

    override suspend fun lastScanSignature(): String? {
        initJob.join()
        return sessionMutex.withLock {
            context.sessionDataStore.data.first()[KEY_SCAN_SIGNATURE]
        }
    }

    override suspend fun setLastScanSignature(signature: String) {
        initJob.join()
        sessionMutex.withLock {
            // A scan finishing during sign-out must not restore the signature it just cleared.
            if (!isSessionActive) return@withLock
            _hasScanSignature.value = true
            context.sessionDataStore.edit { prefs ->
                prefs[KEY_SCAN_SIGNATURE] = signature
            }
        }
    }

    fun getServerUrl(): String = _serverUrl.value
}
