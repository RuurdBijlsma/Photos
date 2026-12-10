package dev.ruurd.photos.testing

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.ShareFileStore
import dev.ruurd.photos.domain.model.LocalMediaFile
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.repository.DeviceMediaDeleter
import dev.ruurd.photos.domain.repository.LocalMediaStore
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File

/**
 * Approves the first [approvedChunks] chunks and stops there, like a user denying the system prompt
 * half-way through a large batch. URIs not in [existing] are treated as already missing on disk.
 */
class FakeDeviceMediaDeleter(
    val existing: MutableSet<String> = mutableSetOf(),
    var approvedChunks: Int = Int.MAX_VALUE,
    var chunkSize: Int = 350,
    var failure: Exception? = null,
) : DeviceMediaDeleter {
    val requests = mutableListOf<List<String>>()
    var confirmCallbacks = 0
        private set

    override suspend fun requestDelete(
        contentUris: List<String>,
        onChunkConfirmed: suspend (List<String>) -> Unit,
    ): List<String> {
        failure?.let { throw it }
        requests += contentUris
        val confirmed = mutableListOf<String>()
        for ((index, chunk) in contentUris.distinct().chunked(chunkSize).withIndex()) {
            if (index >= approvedChunks) break
            val (missing, present) = chunk.partition { it !in existing }
            existing.removeAll(present.toSet())
            val chunkConfirmed = missing + present
            confirmed += chunkConfirmed
            confirmCallbacks++
            onChunkConfirmed(chunkConfirmed)
        }
        return confirmed
    }
}

class FakeMediaDetailsRepository : MediaDetailsRepository {
    val evictedCloudIds = mutableListOf<String>()
    var cleared = false
        private set

    override fun peek(cloudId: String): MediaDetails? = null

    override suspend fun get(cloudId: String): MediaDetails? = null

    override fun evict(cloudIds: Collection<String>) {
        evictedCloudIds += cloudIds
    }

    override fun clear() {
        cleared = true
    }
}

class FakeFullResFileStore : FullResFileStore {
    val evictedCloudIds = mutableListOf<String>()

    override fun peek(cloudId: String): File? = null

    override suspend fun get(cloudId: String, fileName: String?): File? = null

    override suspend fun evict(cloudId: String) {
        evictedCloudIds += cloudId
    }

    override suspend fun clear() = Unit
}

class FakeShareFileStore : ShareFileStore {
    val evictedIds = mutableListOf<String>()

    override suspend fun evict(id: String) {
        evictedIds += id
    }
}

/** Only the mutation guard, sync triggers, and stale-overwrite tracking used by deletion flows. */
class FakeMediaRefreshCoordinator : MediaRefreshCoordinator {
    private val mutating = MutableStateFlow<Set<String>>(emptySet())
    private val stale = MutableStateFlow<Set<String>>(emptySet())
    val cloudChanges = mutableListOf<Pair<Collection<String>, Collection<String>>>()
    var syncNowCalls = 0
        private set
    var syncNowAndAwaitCalls = 0
        private set

    override val mutatingMediaIds = mutating
    override val staleLocalOverwriteIds = stale

    override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
        cloudChanges += upserted to deleted
    }

    override fun startMutation(mediaId: String) {
        mutating.value = mutating.value + mediaId
    }

    override fun finishMutation(vararg mediaIds: String?) {
        mutating.value = mutating.value - mediaIds.filterNotNull().toSet()
    }

    override fun hasPendingOrActiveMutation(mediaId: String): Boolean = mediaId in mutating.value

    override fun markLocalOverwriteStale(mediaId: String) {
        stale.value = stale.value + mediaId
    }

    override fun clearLocalOverwriteStale(mediaId: String) {
        stale.value = stale.value - mediaId
    }

    override fun syncNow() {
        syncNowCalls++
    }

    override suspend fun syncNowAndAwait() {
        syncNowAndAwaitCalls++
    }
}

/**
 * [existing] drives the bulk `queryImageUris` / `queryVideoUris` sets; [perUriExisting] the partial
 * access `existingUris` path. [bulkQueries] counts how often the bulk path was taken.
 */
class FakeLocalMediaStore(
    var existing: Set<String> = emptySet(),
    var perUriExisting: Set<String>? = null,
) : LocalMediaStore {
    var bulkQueries = 0
        private set
    var perUriQueries = 0
        private set

    override suspend fun queryImages(modifiedAfterGeneration: Long?): List<LocalMediaFile> = emptyList()

    override suspend fun queryVideos(modifiedAfterGeneration: Long?): List<LocalMediaFile> = emptyList()

    override suspend fun queryImageUris(): Set<String> {
        bulkQueries++
        return existing
    }

    override suspend fun queryVideoUris(): Set<String> {
        bulkQueries++
        return existing
    }

    override suspend fun existingUris(contentUris: List<String>): Set<String> {
        perUriQueries++
        return perUriExisting?.let { contentUris.filterTo(HashSet()) { uri -> uri in it } } ?: existing
    }

    override suspend fun generation(): Long = 1L

    override suspend fun version(): String = "v1"

    override fun observeChanges(): Flow<Unit> = emptyFlow()
}
