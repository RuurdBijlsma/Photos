package dev.ruurd.photos.features.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.domain.usecase.FreeUpSpaceUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FreeUpSpaceUiState(
    val scan: FreeUpSpaceUseCase.Scan = FreeUpSpaceUseCase.Scan(emptyList()),
    val isScanning: Boolean = false,
    val isDeleting: Boolean = false,
    val completedItems: Int = 0,
    val totalItems: Int = 0,
    val freedBytes: Long = 0L,
    val hasCompleted: Boolean = false,
    val wasCancelled: Boolean = false,
    val errorMessage: String? = null,
)

class FreeUpSpaceViewModel(
    private val freeUpSpaceUseCase: FreeUpSpaceUseCase,
) : ViewModel() {

    private val _uiState = MutableStateFlow(FreeUpSpaceUiState())
    val uiState: StateFlow<FreeUpSpaceUiState> = _uiState.asStateFlow()

    init {
        scan()
    }

    fun scan() {
        if (_uiState.value.isScanning || _uiState.value.isDeleting) return
        _uiState.update { it.copy(isScanning = true, errorMessage = null, hasCompleted = false) }
        viewModelScope.launch {
            try {
                val result = freeUpSpaceUseCase.scan()
                _uiState.update { it.copy(scan = result, isScanning = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(isScanning = false, errorMessage = "Couldn't scan this device.")
                }
            }
        }
    }

    fun freeUpSpace() {
        val scan = _uiState.value.scan
        if (scan.items.isEmpty() || _uiState.value.isDeleting) return

        val candidatesById = scan.items.associateBy { it.mediaId }
        _uiState.update {
            it.copy(
                isDeleting = true,
                completedItems = 0,
                totalItems = scan.items.size,
                freedBytes = 0L,
                hasCompleted = false,
                wasCancelled = false,
                errorMessage = null,
            )
        }
        viewModelScope.launch {
            val result = freeUpSpaceUseCase.freeUpSpace(scan.items.map { it.mediaId }) { completed, total ->
                _uiState.update {
                    it.copy(completedItems = completed, totalItems = total)
                }
            }
            result.fold(
                onSuccess = { outcome ->
                    val deletedIds = outcome.deviceDeletedMediaIds.toSet()
                    val freedBytes = deletedIds.sumOf { candidatesById[it]?.sizeBytes ?: 0L }
                    _uiState.update {
                        it.copy(
                            isDeleting = false,
                            completedItems = deletedIds.size,
                            totalItems = scan.items.size,
                            freedBytes = freedBytes,
                            hasCompleted = true,
                            wasCancelled = outcome.cancelled,
                            isScanning = true,
                        )
                    }
                    // Refresh the scan so a follow-up action never includes an already removed URI.
                    try {
                        val refreshed = freeUpSpaceUseCase.scan()
                        _uiState.update { it.copy(scan = refreshed, isScanning = false) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Keep the completion summary visible; the user can scan again manually.
                        _uiState.update { it.copy(isScanning = false) }
                    }
                },
                onFailure = {
                    _uiState.update {
                        it.copy(isDeleting = false, errorMessage = "Couldn't free up space.")
                    }
                },
            )
        }
    }
}
