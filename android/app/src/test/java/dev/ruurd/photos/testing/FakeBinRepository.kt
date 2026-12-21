package dev.ruurd.photos.testing

import dev.ruurd.photos.core.network.dto.SystemStatsDto
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.repository.BinRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

class FakeBinRepository(
    initialAllowFileDeletion: Boolean = false,
) : BinRepository {
    private val allowFlow = MutableStateFlow(initialAllowFileDeletion)
    private val removedFlow = MutableSharedFlow<Set<String>>(extraBufferCapacity = 16)

    override val allowFileDeletion: StateFlow<Boolean> = allowFlow.asStateFlow()
    override val removedBinCloudIds: SharedFlow<Set<String>> = removedFlow.asSharedFlow()

    val trashResults = ArrayDeque<Result<List<SimpleTimelineItem>>>()
    val restoreCalls = mutableListOf<List<String>>()
    val hardDeleteCalls = mutableListOf<List<String>>()
    var refreshSystemStatsCalls = 0
        private set
    var restoreResult: Result<Unit> = Result.success(Unit)
    var hardDeleteResult: Result<Unit> = Result.success(Unit)
    var restoreGate: CompletableDeferred<Unit>? = null
    var hardDeleteGate: CompletableDeferred<Unit>? = null
    var autoEmitRemovedOnSuccess = true

    fun setAllowFileDeletion(allowed: Boolean) {
        allowFlow.value = allowed
    }

    fun emitRemoved(cloudIds: Set<String>) {
        removedFlow.tryEmit(cloudIds)
    }

    override suspend fun getTrashItems(): Result<List<SimpleTimelineItem>> = trashResults.removeFirstOrNull() ?: Result.success(emptyList())

    override suspend fun refreshSystemStats(): Result<SystemStatsDto> {
        refreshSystemStatsCalls++
        return Result.success(SystemStatsDto(allowFileDeletion = allowFlow.value))
    }

    override suspend fun restore(cloudIds: List<String>): Result<Unit> {
        restoreCalls += cloudIds
        restoreGate?.await()
        val result = restoreResult
        if (result.isSuccess && autoEmitRemovedOnSuccess) {
            removedFlow.tryEmit(cloudIds.toSet())
        }
        return result
    }

    override suspend fun hardDelete(cloudIds: List<String>): Result<Unit> {
        hardDeleteCalls += cloudIds
        hardDeleteGate?.await()
        val result = hardDeleteResult
        if (result.isSuccess && autoEmitRemovedOnSuccess) {
            removedFlow.tryEmit(cloudIds.toSet())
        }
        return result
    }

    override fun clearSessionState() = Unit
}
