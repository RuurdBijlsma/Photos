package dev.ruurd.photos.testing

import dev.ruurd.photos.core.common.CloudItemsChange
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.ShareFileStore
import dev.ruurd.photos.domain.model.LocalMediaFile
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.repository.DeviceMediaDeleter
import dev.ruurd.photos.domain.repository.LocalMediaStore
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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
    private val _cloudItemsChanges = MutableSharedFlow<CloudItemsChange>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val _changedCloudIds = MutableSharedFlow<Set<String>>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val _redirectedMediaIds = MutableSharedFlow<Pair<String, String>>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val _localCopiesRemoved = MutableSharedFlow<Set<String>>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val redirects = ConcurrentHashMap<String, String>()
    val cloudChanges = mutableListOf<Pair<Collection<String>, Collection<String>>>()
    val localCopiesRemovedBatches = mutableListOf<Set<String>>()
    var syncNowCalls = 0
        private set
    var syncNowAndAwaitCalls = 0
        private set

    override val cloudItemsChanges: Flow<CloudItemsChange> = _cloudItemsChanges.asSharedFlow()
    override val changedCloudIds: Flow<Set<String>> = _changedCloudIds.asSharedFlow()
    override val redirectedMediaIds: Flow<Pair<String, String>> = _redirectedMediaIds.asSharedFlow()
    override val localCopiesRemoved: Flow<Set<String>> = _localCopiesRemoved.asSharedFlow()
    override val mutatingMediaIds = mutating
    override val staleLocalOverwriteIds = stale

    override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
        cloudChanges += upserted to deleted
        val change = CloudItemsChange(upserted = upserted.toSet(), deleted = deleted.toSet())
        if (!change.isEmpty) {
            _cloudItemsChanges.tryEmit(change)
            _changedCloudIds.tryEmit(change.all)
        }
    }

    override fun onLocalCopiesRemoved(cloudIds: Collection<String>) {
        val set = cloudIds.toSet()
        if (set.isEmpty()) return
        localCopiesRemovedBatches += set
        _localCopiesRemoved.tryEmit(set)
    }

    override fun redirectMutation(oldMediaId: String, newMediaId: String) {
        if (oldMediaId == newMediaId) return
        redirects[oldMediaId] = newMediaId
        mutating.value = mutating.value + newMediaId
        _redirectedMediaIds.tryEmit(oldMediaId to newMediaId)
    }

    override fun onItemIdRedirected(oldMediaId: String, newMediaId: String) {
        if (oldMediaId == newMediaId) return
        redirects[oldMediaId] = newMediaId
        _redirectedMediaIds.tryEmit(oldMediaId to newMediaId)
    }

    override fun unredirect(oldMediaId: String, newMediaId: String) {
        redirects.remove(oldMediaId, newMediaId)
    }

    override fun resolveRedirect(mediaId: String): String? {
        var current = redirects[mediaId] ?: return null
        repeat(16) {
            current = redirects[current] ?: return current
        }
        return current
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
