package dev.ruurd.photos.testing

import dev.ruurd.photos.core.database.entity.UploadHistoryEntity
import dev.ruurd.photos.domain.repository.UploadHistoryStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakeUploadHistoryStore : UploadHistoryStore {
    private var nextId = 1L
    val entries = mutableListOf<UploadHistoryEntity>()
    private val flow = MutableStateFlow<List<UploadHistoryEntity>>(emptyList())

    override fun observeRecent(limit: Int): Flow<List<UploadHistoryEntity>> = flow.map { list ->
        list.sortedWith(
            compareByDescending<UploadHistoryEntity> { it.completedAtMs }
                .thenByDescending { it.id },
        ).take(limit)
    }

    override fun observeCount(): Flow<Int> = flow.map { it.size }

    override suspend fun record(entry: UploadHistoryEntity) {
        val assigned = if (entry.id == 0L) entry.copy(id = nextId++) else entry
        entries.removeAll { it.id == assigned.id }
        entries += assigned
        emit()
    }

    override suspend fun recordAll(entries: List<UploadHistoryEntity>) {
        entries.forEach { entry ->
            val assigned = if (entry.id == 0L) entry.copy(id = nextId++) else entry
            this.entries.removeAll { it.id == assigned.id }
            this.entries += assigned
        }
        emit()
    }

    override suspend fun deleteById(id: Long) {
        entries.removeAll { it.id == id }
        emit()
    }

    override suspend fun clearAll() {
        entries.clear()
        emit()
    }

    private fun emit() {
        flow.value = entries.toList()
    }
}
