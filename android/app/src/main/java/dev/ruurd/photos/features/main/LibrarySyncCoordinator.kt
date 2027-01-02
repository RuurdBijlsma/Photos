package dev.ruurd.photos.features.main

import dev.ruurd.photos.core.network.NetworkMonitor
import dev.ruurd.photos.core.state.BootstrapState
import dev.ruurd.photos.domain.model.MediaAccessState
import dev.ruurd.photos.domain.model.SyncState
import dev.ruurd.photos.domain.repository.AuthRepository
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.LocalMediaStore
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import dev.ruurd.photos.domain.usecase.PendingAlbumFlusher
import dev.ruurd.photos.domain.usecase.ScanLocalMediaUseCase
import dev.ruurd.photos.domain.usecase.SyncTimelineUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.IOException

/**
 * Runs the library's two background pipelines for the signed-in session: the server delta sync and
 * the local MediaStore scan, including the bootstrap milestones they report.
 *
 * Separate from [MainViewModel] so the screen's state stays navigation and chrome while the sync
 * lifecycle (profile refresh, first-launch delay, queued follow-up scans, per-session reset) has one
 * owner. Call [start] once with a scope tied to the signed-in session.
 */
class LibrarySyncCoordinator(
    private val scope: CoroutineScope,
    private val authRepository: AuthRepository,
    private val syncTimelineUseCase: SyncTimelineUseCase,
    private val scanLocalMediaUseCase: ScanLocalMediaUseCase,
    private val localMediaStore: LocalMediaStore,
    private val enqueueBackupUseCase: EnqueueBackupUseCase,
    private val backupWorkScheduler: BackupWorkScheduler,
    private val bootstrapState: BootstrapState,
    private val networkMonitor: NetworkMonitor,
    private val onSignedOut: () -> Unit,
    private val pendingAlbumFlusher: PendingAlbumFlusher? = null,
) {
    private val _syncErrorMessage = MutableStateFlow<String?>(null)
    val syncErrorMessage: StateFlow<String?> = _syncErrorMessage.asStateFlow()

    private var hasRefreshedProfile = false
    private var isFirstLaunchScan = true
    private var isFirstLaunchSync = true
    private var profileRefreshJob: Job? = null
    private var syncJob: Job? = null
    private var scanJob: Job? = null
    private var pendingScanAccess: MediaAccessState? = null

    /** Delta-syncs on launch and whenever connectivity returns. */
    fun start() {
        scope.launch {
            combine(authRepository.isSessionActive, networkMonitor.isOnline) { isSessionActive, online ->
                isSessionActive to online
            }
                .distinctUntilChanged()
                .collectLatest { (isSessionActive, isOnline) ->
                    if (!isSessionActive) {
                        resetForSignOut()
                        onSignedOut()
                        return@collectLatest
                    }

                    if (isOnline) {
                        val shouldDelayStartupSync = isFirstLaunchSync && bootstrapState.isSyncSettled
                        isFirstLaunchSync = false
                        if (shouldDelayStartupSync) {
                            // Let the first timeline frame and visible thumbnails land before
                            // competing for SQLite writes, OkHttp threads, and main-thread layouts.
                            delay(STARTUP_SYNC_DELAY_MS)
                        }
                        refreshProfileIfNeeded()
                        syncNow(forceFullSnapshot = false)
                        pendingAlbumFlusher?.triggerFlush()
                    } else {
                        isFirstLaunchSync = false
                        bootstrapState.onSyncSettled()
                    }
                }
        }
    }

    private fun refreshProfileIfNeeded() {
        if (hasRefreshedProfile || profileRefreshJob?.isActive == true) return
        lateinit var launchedJob: Job
        launchedJob = scope.launch {
            try {
                if (authRepository.fetchCurrentUser().isSuccess) {
                    hasRefreshedProfile = true
                }
            } finally {
                if (profileRefreshJob === launchedJob) {
                    profileRefreshJob = null
                }
            }
        }
        profileRefreshJob = launchedJob
    }

    private fun resetForSignOut() {
        // Reset per-session state so a later login does not inherit it.
        hasRefreshedProfile = false
        isFirstLaunchScan = true
        isFirstLaunchSync = true
        pendingScanAccess = null
        profileRefreshJob?.cancel()
        profileRefreshJob = null
        syncJob?.cancel()
        syncJob = null
        scanJob?.cancel()
        scanJob = null
        _syncErrorMessage.value = null
    }

    fun clearSyncError() {
        _syncErrorMessage.value = null
    }

    fun refreshTimeline(access: MediaAccessState) {
        if (access.hasAnyAccess) {
            scanLocalMedia(access, immediate = true)
        }
        if (networkMonitor.isOnline.value) {
            // Manual refresh is a delta sync; full snapshots are reserved for explicit recovery.
            syncNow()
        }
    }

    fun syncNow(forceFullSnapshot: Boolean = false) {
        if (!authRepository.isSessionActive.value) return
        if (syncJob?.isActive == true || syncTimelineUseCase.syncState.value == SyncState.SYNCING) {
            if (!bootstrapState.isSyncSettled && syncJob?.isActive != true) {
                scope.launch {
                    syncTimelineUseCase.syncState.first { it != SyncState.SYNCING }
                    bootstrapState.onSyncSettled()
                }
            }
            return
        }

        syncJob = scope.launch {
            _syncErrorMessage.value = null
            val result = syncTimelineUseCase(forceFullSnapshot = forceFullSnapshot)
            result.onFailure { error ->
                _syncErrorMessage.value = formatSyncError(error)
            }
            bootstrapState.onSyncSettled()
        }
    }

    private fun formatSyncError(error: Throwable): String {
        val detail = error.localizedMessage?.takeIf { it.isNotBlank() }
        return when (error) {
            is IOException -> "Couldn't reach server to sync cloud library"
            else -> if (detail != null) "Cloud sync failed: $detail" else "Cloud sync failed"
        }
    }

    fun onMediaAccessDenied() {
        bootstrapState.onScanSettled()
    }

    suspend fun observeLocalMediaChanges(accessProvider: () -> MediaAccessState) {
        localMediaStore.observeChanges().collect {
            val currentAccess = accessProvider()
            if (currentAccess.hasAnyAccess && authRepository.isSessionActive.value) {
                scanLocalMedia(currentAccess)
            }
        }
    }

    fun scanLocalMedia(access: MediaAccessState, immediate: Boolean = false) {
        if (!authRepository.isSessionActive.value) return
        if (!access.hasAnyAccess) {
            bootstrapState.onScanSettled()
            return
        }
        if (scanJob?.isActive == true) {
            // Always queue a follow-up scan if a change/resume arrived mid-scan, even with the
            // same access state (e.g., IS_PENDING = 0 published while the current scan is running).
            pendingScanAccess = access
            return
        }

        val shouldDelayStartupScan =
            !immediate && isFirstLaunchScan && bootstrapState.isScanSettled
        isFirstLaunchScan = false

        lateinit var launchedJob: Job
        launchedJob = scope.launch {
            try {
                if (shouldDelayStartupScan) {
                    // Let the first timeline frame and its visible thumbnails land before competing for
                    // SQLite and MediaStore; the scan result only affects later frames.
                    delay(STARTUP_SCAN_DELAY_MS)
                }
                if (!authRepository.isSessionActive.value) return@launch
                scanLocalMediaUseCase(access)
                    .onSuccess {
                        if (isActive && authRepository.isSessionActive.value) {
                            try {
                                enqueueBackupUseCase.enqueueAutoBackup()
                                backupWorkScheduler.ensureLocalScanScheduled()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (error: Exception) {
                                Timber.w(error, "Failed to schedule background backup/scan")
                            }
                        }
                    }
                    .onFailure { error ->
                        Timber.w(error, "Local media scan failed")
                    }
                bootstrapState.onScanSettled()
            } finally {
                val nextAccess = pendingScanAccess
                pendingScanAccess = null
                if (scanJob === launchedJob) {
                    scanJob = null
                }
                if (isActive &&
                    authRepository.isSessionActive.value &&
                    nextAccess != null &&
                    nextAccess.hasAnyAccess
                ) {
                    scanLocalMedia(nextAccess, immediate = immediate)
                }
            }
        }
        scanJob = launchedJob
    }

    private companion object {
        const val STARTUP_SYNC_DELAY_MS = 150L
        const val STARTUP_SCAN_DELAY_MS = 500L
    }
}
