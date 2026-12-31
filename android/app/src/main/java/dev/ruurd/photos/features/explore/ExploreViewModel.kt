package dev.ruurd.photos.features.explore

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.domain.model.ExploreHistograms
import dev.ruurd.photos.domain.repository.ExploreRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException

@Immutable
data class ExploreUiState(
    val histograms: ExploreHistograms? = null,
    val isHistogramsLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val histogramsErrorMessage: String? = null,
    val isOnline: Boolean = true,
)

/**
 * Session-scoped Explore state shared across tab switches and cleared on sign-out.
 * Intentionally performs no network calls in [init] so cold start is unaffected.
 */
class ExploreViewModel(
    private val exploreRepository: ExploreRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
) : ViewModel() {

    private val isHistogramsLoadingState = MutableStateFlow(false)
    private val isRefreshingState = MutableStateFlow(false)
    private val histogramsErrorState = MutableStateFlow<String?>(null)
    private val isUiActive = MutableStateFlow(false)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var hasOpened = false
    private var hasLoadedHistogramsOnce = false
    private var histogramsDirty = false
    private var refreshPending = false
    private var pendingForce = false
    private var pendingUserTriggered = false

    private val uiSharingStarted = SharingStarted { subscriptionCount ->
        channelFlow {
            launch {
                subscriptionCount.collect { count -> isUiActive.value = count > 0 }
            }
            SharingStarted.WhileSubscribed(5_000)
                .command(subscriptionCount)
                .collect(::send)
        }
    }

    val uiState: StateFlow<ExploreUiState> = combine(
        exploreRepository.histograms,
        isHistogramsLoadingState,
        isRefreshingState,
        histogramsErrorState,
        isOnlineFlow,
    ) { histograms, isLoading, isRefreshing, errorMessage, isOnline ->
        ExploreUiState(
            histograms = histograms,
            isHistogramsLoading = isLoading,
            isRefreshing = isRefreshing,
            histogramsErrorMessage = errorMessage,
            isOnline = isOnline,
        )
    }.stateIn(
        scope = viewModelScope,
        started = uiSharingStarted,
        initialValue = ExploreUiState(
            histograms = exploreRepository.histograms.value,
            isOnline = isOnlineFlow.value,
        ),
    )

    init {
        viewModelScope.launch {
            mediaRefreshCoordinator.cloudItemsChanges.collect { change ->
                if (!change.isEmpty) {
                    histogramsDirty = true
                }
            }
        }

        viewModelScope.launch {
            isOnlineFlow.collect { online ->
                if (!hasOpened) return@collect
                if (online) {
                    if (isUiActive.value && needsHistogramLoad()) {
                        launchHistogramLoad(force = histogramsDirty, userTriggered = false)
                    }
                } else if (exploreRepository.histograms.value == null) {
                    histogramsErrorState.value = OFFLINE_LOAD_MESSAGE
                }
            }
        }
    }

    fun ensureLoaded() {
        hasOpened = true
        if (!isOnlineFlow.value) {
            if (exploreRepository.histograms.value == null) {
                histogramsErrorState.value = OFFLINE_LOAD_MESSAGE
            }
            return
        }
        if (isHistogramsLoadingState.value) return
        if (needsHistogramLoad()) {
            launchHistogramLoad(force = histogramsDirty, userTriggered = false)
        }
    }

    fun onResume() {
        if (!hasOpened || !isOnlineFlow.value || isHistogramsLoadingState.value) return
        if (needsHistogramLoad()) {
            launchHistogramLoad(force = histogramsDirty, userTriggered = false)
        }
    }

    fun refresh() {
        hasOpened = true
        if (!isOnlineFlow.value) {
            if (exploreRepository.histograms.value == null) {
                histogramsErrorState.value = OFFLINE_LOAD_MESSAGE
            } else {
                _messages.tryEmit(OFFLINE_REFRESH_MESSAGE)
            }
            return
        }
        launchHistogramLoad(force = true, userTriggered = true)
    }

    fun retryHistograms() {
        hasOpened = true
        if (!isOnlineFlow.value) {
            if (exploreRepository.histograms.value == null) {
                histogramsErrorState.value = OFFLINE_LOAD_MESSAGE
            } else {
                _messages.tryEmit(OFFLINE_REFRESH_MESSAGE)
            }
            return
        }
        launchHistogramLoad(force = histogramsDirty, userTriggered = true)
    }

    private fun needsHistogramLoad(): Boolean = !hasLoadedHistogramsOnce ||
        histogramsDirty ||
        histogramsErrorState.value != null ||
        exploreRepository.histograms.value == null

    private fun launchHistogramLoad(
        force: Boolean,
        userTriggered: Boolean,
    ) {
        if (isHistogramsLoadingState.value) {
            refreshPending = true
            if (force) pendingForce = true
            if (userTriggered) {
                pendingUserTriggered = true
                isRefreshingState.value = true
            }
            return
        }
        viewModelScope.launch {
            loadHistogramsInternal(force = force, userTriggered = userTriggered)
        }
    }

    private suspend fun loadHistogramsInternal(
        force: Boolean,
        userTriggered: Boolean,
    ) {
        var currentForce = force
        var currentUserTriggered = userTriggered
        isHistogramsLoadingState.value = true
        if (currentUserTriggered) {
            isRefreshingState.value = true
        }
        try {
            do {
                refreshPending = false
                pendingForce = false
                pendingUserTriggered = false
                exploreRepository.ensureHistogramsLoaded(force = currentForce).fold(
                    onSuccess = {
                        hasLoadedHistogramsOnce = true
                        histogramsDirty = false
                        histogramsErrorState.value = null
                    },
                    onFailure = { error ->
                        if (error is CancellationException) throw error
                        val message = if (error is IOException) {
                            SERVER_UNREACHABLE_MESSAGE
                        } else {
                            LOAD_ERROR_MESSAGE
                        }
                        if (exploreRepository.histograms.value == null) {
                            histogramsErrorState.value = message
                        } else if (currentUserTriggered) {
                            _messages.tryEmit(message)
                        }
                    },
                )
                currentForce = pendingForce
                currentUserTriggered = pendingUserTriggered
            } while (refreshPending && isOnlineFlow.value)
        } finally {
            refreshPending = false
            pendingForce = false
            pendingUserTriggered = false
            isHistogramsLoadingState.value = false
            isRefreshingState.value = false
        }
    }

    companion object {
        const val OFFLINE_LOAD_MESSAGE = "You're offline. Connect to load activity histograms."
        const val OFFLINE_REFRESH_MESSAGE = "You're offline. Connect to refresh activity histograms."
        const val SERVER_UNREACHABLE_MESSAGE = "Couldn't reach server. Check your connection and try again."
        const val LOAD_ERROR_MESSAGE = "Couldn't load activity histograms."
    }
}
