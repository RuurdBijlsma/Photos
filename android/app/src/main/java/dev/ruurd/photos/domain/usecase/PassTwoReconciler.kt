package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.domain.model.PassOneDeduplication
import dev.ruurd.photos.domain.repository.MediaRepository
import kotlinx.coroutines.CancellationException

/**
 * Pass 2: links a hashed `LOCAL_ONLY` row to the server items that
 * `POST /api/upload/check-hashes` reported for the same BLAKE3 digest, so identical bytes are never
 * uploaded twice.
 */
class PassTwoReconciler(
    private val mediaRepository: MediaRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
) {

    /**
     * Links [mediaId] to one of [cloudIds]. Returns the linked server id, or null when the row can
     * no longer be reconciled (already synced, deleted, or no usable candidate).
     */
    suspend fun reconcile(mediaId: String, cloudIds: List<String>, hash: String): String? {
        if (cloudIds.isEmpty()) return null

        var redirect: Pair<String, String>? = null
        var linkedCloudId: String? = null

        try {
            mediaRepository.withTransaction {
                // Pass 1 may have linked the row while the hash was in flight.
                val local = mediaRepository.getById(mediaId) ?: return@withTransaction
                if (local.syncStatus != SyncStatus.LOCAL_ONLY) return@withTransaction

                val cloudOnly = mediaRepository.getAllByCloudIds(cloudIds)
                    .firstOrNull { it.localContentUri == null && it.syncStatus == SyncStatus.CLOUD_ONLY }

                if (cloudOnly != null) {
                    val merged = PassOneDeduplication.mergeSynced(
                        local = local,
                        cloud = cloudOnly,
                        id = cloudOnly.id,
                    ).copy(blake3Hash = hash)

                    mediaRepository.upsert(merged)
                    mediaRepository.deleteById(local.id)
                    // Registered just before commit so an open viewer follows the merge.
                    mediaRefreshCoordinator.onItemIdRedirected(local.id, merged.id)
                    redirect = local.id to merged.id
                    linkedCloudId = cloudOnly.cloudId ?: cloudIds.first()
                } else {
                    val cloudId = cloudIds.first()
                    linkedCloudId = cloudId
                    mediaRepository.upsert(
                        local.copy(
                            cloudId = cloudId,
                            syncStatus = SyncStatus.SYNCED,
                            // A second local copy of an already visible item stays hidden.
                            isVisibleInTimeline = mediaRepository.getAllByCloudId(cloudId)
                                .none { it.isVisibleInTimeline },
                            autoBackupSuppressed = false,
                            blake3Hash = hash,
                        ),
                    )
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

    private fun rollback(redirect: Pair<String, String>?) {
        redirect?.let { (oldMediaId, newMediaId) ->
            mediaRefreshCoordinator.unredirect(oldMediaId, newMediaId)
        }
    }
}
