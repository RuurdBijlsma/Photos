package dev.ruurd.photos.core.common

import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Distinct upserted vs. deleted cloud IDs emitted by [MediaRefreshCoordinator.onCloudItemsChanged]. */
data class CloudItemsChange(
    val upserted: Set<String> = emptySet(),
    val deleted: Set<String> = emptySet(),
) {
    val all: Set<String> get() = upserted + deleted
    val isEmpty: Boolean get() = upserted.isEmpty() && deleted.isEmpty()
}

/**
 * Keeps the viewer's caches and mutation guards honest across syncs and viewer reopenings:
 * `/item` metadata edited on the web client is dropped so the Info sheet refetches, originals of
 * deleted items leave the disk cache, and in-flight mutations / failed local overwrites stay tracked
 * at application scope.
 */
interface MediaRefreshCoordinator {
    val cloudItemsChanges: Flow<CloudItemsChange>
        get() = emptyFlow()

    val changedCloudIds: Flow<Set<String>>
        get() = emptyFlow()

    val mutatingMediaIds: StateFlow<Set<String>>
        get() = MutableStateFlow(emptySet())

    val redirectedMediaIds: Flow<Pair<String, String>>
        get() = emptyFlow()

    /**
     * `cloudId`s whose local copy was removed via `DEVICE_ONLY` deletion (last copy transitioned to
     * `CLOUD_ONLY` or a duplicate local sibling was deleted). Observers re-hydrate from Room
     * without evicting `/item` details or `full_res_cache`.
     */
    val localCopiesRemoved: Flow<Set<String>>
        get() = emptyFlow()

    /** `SYNCED` rows whose server `PUT` succeeded while the phone's local overwrite failed. */
    val staleLocalOverwriteIds: StateFlow<Set<String>>
        get() = MutableStateFlow(emptySet())

    fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>)

    /** Drops cached `/item` metadata for [cloudIds] and lets open screens refetch those rows. */
    fun invalidateCloudItems(cloudIds: Collection<String>) {
        onCloudItemsChanged(upserted = cloudIds, deleted = emptyList())
    }

    /** Notifies remote collection projections to re-hydrate [cloudIds] after local-copy removal. */
    fun onLocalCopiesRemoved(cloudIds: Collection<String>) {}

    fun startMutation(mediaId: String) {}

    fun redirectMutation(oldMediaId: String, newMediaId: String) {}

    /**
     * Anchors an open viewer across a Pass 2 `LOCAL_ONLY` → `CLOUD_ONLY` merge without locking the
     * new id in `mutatingMediaIds` (unlike [redirectMutation]).
     */
    fun onItemIdRedirected(oldMediaId: String, newMediaId: String) {}

    /** Rolls back [onItemIdRedirected] when the Room transaction it guarded failed. */
    fun unredirect(oldMediaId: String, newMediaId: String) {}

    /** Tracks a viewer rotation that is still debouncing so uploads cannot start mid-edit. */
    fun setPendingRotation(mediaId: String, pending: Boolean) {}

    fun hasPendingOrActiveMutation(mediaId: String): Boolean = false

    fun finishMutation(vararg mediaIds: String?) {}

    fun resolveRedirect(mediaId: String): String? = null

    fun markLocalOverwriteStale(mediaId: String) {}

    fun clearLocalOverwriteStale(mediaId: String) {}

    fun clearSessionState() {}

    /** Runs a timeline delta sync now, e.g. after a reprocess started server-side work. */
    fun syncNow() {}

    /** Runs a timeline delta sync and suspends until Room reflects the updated snapshot. */
    suspend fun syncNowAndAwait() {
        syncNow()
    }
}

class DefaultMediaRefreshCoordinator(
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val fullResFileCache: FullResFileStore,
    private val scope: CoroutineScope,
    private val syncRunner: suspend () -> Unit = {},
) : MediaRefreshCoordinator {

    private val _cloudItemsChanges = MutableSharedFlow<CloudItemsChange>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val cloudItemsChanges: Flow<CloudItemsChange> = _cloudItemsChanges.asSharedFlow()

    private val _changedCloudIds = MutableSharedFlow<Set<String>>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val changedCloudIds: Flow<Set<String>> = _changedCloudIds.asSharedFlow()

    private val _mutatingMediaIds = MutableStateFlow<Set<String>>(emptySet())
    override val mutatingMediaIds: StateFlow<Set<String>> = _mutatingMediaIds.asStateFlow()

    private val _redirectedMediaIds = MutableSharedFlow<Pair<String, String>>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val redirectedMediaIds: Flow<Pair<String, String>> = _redirectedMediaIds.asSharedFlow()

    private val _localCopiesRemoved = MutableSharedFlow<Set<String>>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val localCopiesRemoved: Flow<Set<String>> = _localCopiesRemoved.asSharedFlow()

    private val _staleLocalOverwriteIds = MutableStateFlow<Set<String>>(emptySet())
    override val staleLocalOverwriteIds: StateFlow<Set<String>> =
        _staleLocalOverwriteIds.asStateFlow()

    private val redirects = ConcurrentHashMap<String, String>()

    private val pendingRotationIds = MutableStateFlow<Set<String>>(emptySet())

    override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
        val upsertedSet = upserted.toSet()
        val deletedSet = deleted.toSet()
        val change = CloudItemsChange(upserted = upsertedSet, deleted = deletedSet)
        if (change.isEmpty) return
        val changed = change.all
        mediaDetailsRepository.evict(changed)
        deletedSet.forEach { cloudId ->
            scope.launch { fullResFileCache.evict(cloudId) }
        }
        if (deletedSet.isNotEmpty()) {
            val deletedMediaIds = deletedSet.mapTo(HashSet(deletedSet.size)) { "cloud_$it" }
            _staleLocalOverwriteIds.update { it - deletedMediaIds }
        }
        _cloudItemsChanges.tryEmit(change)
        _changedCloudIds.tryEmit(changed)
    }

    override fun onLocalCopiesRemoved(cloudIds: Collection<String>) {
        val set = cloudIds.toSet()
        if (set.isEmpty()) return
        _localCopiesRemoved.tryEmit(set)
    }

    override fun startMutation(mediaId: String) {
        _mutatingMediaIds.update { it + mediaId }
    }

    override fun redirectMutation(oldMediaId: String, newMediaId: String) {
        if (oldMediaId == newMediaId) return
        redirects[oldMediaId] = newMediaId
        _mutatingMediaIds.update { it + newMediaId }
        _redirectedMediaIds.tryEmit(oldMediaId to newMediaId)
    }

    override fun finishMutation(vararg mediaIds: String?) {
        val toRemove = mediaIds.filterNotNull().filter { it.isNotBlank() }.toSet()
        if (toRemove.isEmpty()) return
        _mutatingMediaIds.update { it - toRemove }
    }

    override fun onItemIdRedirected(oldMediaId: String, newMediaId: String) {
        if (oldMediaId == newMediaId) return
        redirects[oldMediaId] = newMediaId
        _redirectedMediaIds.tryEmit(oldMediaId to newMediaId)
    }

    override fun unredirect(oldMediaId: String, newMediaId: String) {
        redirects.remove(oldMediaId, newMediaId)
    }

    override fun setPendingRotation(mediaId: String, pending: Boolean) {
        pendingRotationIds.update { if (pending) it + mediaId else it - mediaId }
    }

    override fun hasPendingOrActiveMutation(mediaId: String): Boolean = mediaId in _mutatingMediaIds.value || mediaId in pendingRotationIds.value

    override fun resolveRedirect(mediaId: String): String? {
        var current = redirects[mediaId] ?: return null
        repeat(MAX_REDIRECT_HOPS) {
            current = redirects[current] ?: return current
        }
        return current
    }

    override fun markLocalOverwriteStale(mediaId: String) {
        _staleLocalOverwriteIds.update { it + mediaId }
    }

    override fun clearLocalOverwriteStale(mediaId: String) {
        _staleLocalOverwriteIds.update { it - mediaId }
    }

    override fun clearSessionState() {
        redirects.clear()
        _mutatingMediaIds.value = emptySet()
        pendingRotationIds.value = emptySet()
        _staleLocalOverwriteIds.value = emptySet()
    }

    override fun syncNow() {
        scope.launch { syncRunner() }
    }

    override suspend fun syncNowAndAwait() {
        syncRunner()
    }

    private companion object {
        const val MAX_REDIRECT_HOPS = 16
    }
}
