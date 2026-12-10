package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.domain.model.PassOneDeduplication
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.PendingAlbumStore
import kotlinx.coroutines.CancellationException

/**
 * Pass 2: links a hashed `LOCAL_ONLY` row to the server items that
 * `POST /api/upload/check-hashes` reported for the same BLAKE3 digest, so identical bytes are never
 * uploaded twice.
 */
class PassTwoReconciler(
    private val mediaRepository: MediaRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val pendingAlbumStore: PendingAlbumStore? = null,
) {

    /**
     * Links [mediaId] to one of [cloudIds] inside its own Room transaction. Returns the linked
     * server id, or null when the row can no longer be reconciled (already synced, deleted, or no
     * usable candidate).
     */
    suspend fun reconcile(mediaId: String, cloudIds: List<String>, hash: String): String? {
        if (cloudIds.isEmpty()) return null

        var redirect: Pair<String, String>? = null
        var linkedCloudId: String? = null

        try {
            mediaRepository.withTransaction {
                linkedCloudId = reconcileInTransaction(
                    mediaId = mediaId,
                    cloudIds = cloudIds,
                    hash = hash,
                ) { oldId, newId ->
                    // Registered just before commit so an open viewer follows the merge.
                    mediaRefreshCoordinator.onItemIdRedirected(oldId, newId)
                    redirect = oldId to newId
                }
            }
        } catch (e: CancellationException) {
            rollback(redirect)
            throw e
        } catch (e: Exception) {
            rollback(redirect)
            throw e
        }

        return linkedCloudId
    }

    /**
     * Transaction-scoped variant used by [SyncTimelineUseCase] so the caller holds the outer
     * transaction and rolls back every redirect if any step before commit fails.
     */
    internal suspend fun reconcileInTransaction(
        mediaId: String,
        cloudIds: List<String>,
        hash: String,
        onRedirect: (oldMediaId: String, newMediaId: String) -> Unit,
    ): String? {
        if (cloudIds.isEmpty()) return null

        // Pass 1 may have linked the row while the hash was in flight.
        val local = mediaRepository.getById(mediaId) ?: return null
        if (local.syncStatus != SyncStatus.LOCAL_ONLY) return null

        val cloudOnly = mediaRepository.getAllByCloudIds(cloudIds)
            .firstOrNull { it.localContentUri == null && it.syncStatus == SyncStatus.CLOUD_ONLY }

        return if (cloudOnly != null) {
            val merged = PassOneDeduplication.mergeSynced(
                local = local,
                cloud = cloudOnly,
                id = cloudOnly.id,
            ).copy(blake3Hash = hash)

            // Reassign pending album additions before deleting local.id, then free the UNIQUE
            // local_content_uri index entry before updating the cloud row in place.
            pendingAlbumStore?.reassignMediaId(oldMediaId = local.id, newMediaId = merged.id)
            mediaRepository.deleteById(local.id)
            mediaRepository.upsert(merged)
            onRedirect(local.id, merged.id)
            cloudOnly.cloudId ?: cloudIds.first()
        } else {
            val cloudId = cloudIds.first()
            mediaRepository.upsert(
                local.copy(
                    cloudId = cloudId,
                    syncStatus = SyncStatus.SYNCED,
                    autoBackupSuppressed = false,
                    blake3Hash = hash,
                ),
            )
            cloudId
        }
    }

    private fun rollback(redirect: Pair<String, String>?) {
        redirect?.let { (oldMediaId, newMediaId) ->
            mediaRefreshCoordinator.unredirect(oldMediaId, newMediaId)
        }
    }
}
