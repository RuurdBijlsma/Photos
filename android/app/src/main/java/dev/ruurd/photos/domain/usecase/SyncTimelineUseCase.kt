package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadHistoryEntity
import dev.ruurd.photos.core.database.entity.UploadHistoryOutcome
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.network.SyncTimestampStore
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.CheckHashesRequestDto
import dev.ruurd.photos.core.network.proto.CompactTimelineItem
import dev.ruurd.photos.core.network.proto.TimelineSyncResponse
import dev.ruurd.photos.domain.model.PassOneDeduplication
import dev.ruurd.photos.domain.model.SyncState
import dev.ruurd.photos.domain.model.wallClockLocalDateTime
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.UploadHistoryStore
import dev.ruurd.photos.domain.repository.UploadQueueStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

class SyncTimelineUseCase(
    private val apiService: PhotosApiService,
    private val mediaRepository: MediaRepository,
    private val sessionManager: SyncTimestampStore,
    private val dispatchers: AppDispatchers,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val uploadQueueStore: UploadQueueStore,
    private val passTwoReconciler: PassTwoReconciler,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val uploadHistoryStore: UploadHistoryStore? = null,
    private val albumRepository: AlbumRepository? = null,
    private val pendingAlbumFlusher: PendingAlbumFlusher? = null,
) {
    private val syncMutex = Mutex()

    private val _syncState = MutableStateFlow(SyncState.IDLE)
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    suspend operator fun invoke(forceFullSnapshot: Boolean = false): Result<TimelineSyncResponse> = withContext(dispatchers.io) {
        syncMutex.withLock {
            _syncState.value = SyncState.SYNCING
            try {
                val latestSyncTimestamp = sessionManager.latestSyncTimestamp.value
                val since = if (forceFullSnapshot || latestSyncTimestamp <= 0L) {
                    null
                } else {
                    // 60s overlap prevents missing concurrent server ingests committed after sync starts
                    maxOf(0L, latestSyncTimestamp - 60_000L)
                }

                val response = apiService.getTimelineSync(since = since)
                if (!response.isSuccessful) {
                    _syncState.value = if (response.code() in 500..599) {
                        SyncState.SERVER_UNREACHABLE
                    } else {
                        SyncState.ERROR
                    }
                    return@withLock Result.failure(
                        Exception("Sync request failed: HTTP ${response.code()}"),
                    )
                }

                val syncResponse = response.body()
                if (syncResponse == null) {
                    _syncState.value = SyncState.SERVER_UNREACHABLE
                    return@withLock Result.failure(Exception("Sync response body is null"))
                }

                // Read pending rows after getTimelineSync so any upload that finished during the
                // delta round-trip is checked in this pass and observes `deleted = false`.
                val pendingSyncRows = uploadQueueStore.getByStatus(UploadStatus.UPLOADED_PENDING_SYNC)
                val hashMatches = if (pendingSyncRows.isEmpty()) null else checkHashes(pendingSyncRows)

                val hasDelta = syncResponse.isFullSnapshot ||
                    syncResponse.upsertedCount > 0 ||
                    syncResponse.deletedIdsCount > 0

                // Most cold-start deltas change nothing; skip opening a write transaction for them
                // unless an upload still has to be reconciled or aged.
                if (!hasDelta && pendingSyncRows.isEmpty()) {
                    sessionManager.setLatestSyncTimestamp(syncResponse.syncTimestamp)
                } else {
                    val reconciledMediaIds = HashSet<String>()
                    val redirects = mutableListOf<Pair<String, String>>()
                    val emittedRedirects = mutableListOf<Pair<String, String>>()
                    var deletedCloudIds: List<String> = emptyList()

                    try {
                        mediaRepository.withTransaction {
                            // 1. Process deletions (full snapshot diff or delta deleted_ids)
                            val cloudIdsToRemove = if (syncResponse.isFullSnapshot) {
                                val existingCloudIds = mediaRepository.getAllCloudIds().toHashSet()
                                val syncedCloudIds = HashSet<String>(syncResponse.upsertedCount).apply {
                                    for (item in syncResponse.upsertedList) {
                                        add(item.id)
                                    }
                                }
                                // An upload that `check-hashes` just matched exists server-side even if
                                // the snapshot was generated before its ingest committed.
                                val protectedCloudIds = hashMatches?.values?.flatten()?.toHashSet().orEmpty()
                                existingCloudIds.filter { it !in syncedCloudIds && it !in protectedCloudIds }
                            } else {
                                syncResponse.deletedIdsList
                            }
                            deletedCloudIds = cloudIdsToRemove

                            if (cloudIdsToRemove.isNotEmpty()) {
                                mediaRepository.deleteCloudOnlyByCloudIds(cloudIdsToRemove)
                                // Visibility of the surviving local row comes from its device folder.
                                mediaRepository.transitionToLocalOnlyByCloudIds(cloudIdsToRemove)
                                albumRepository?.onCloudMediaDeleted(cloudIdsToRemove)
                            }

                            // 2. Process upserts in chunked batches (updating canonical, linking
                            //    matching LOCAL_ONLY rows via Pass 1, and updating duplicate local
                            //    rows). Rows and deduplication candidates are fetched per chunk
                            //    instead of per item so the transaction does not run thousands of
                            //    queries.
                            val itemsToUpsert = ArrayList<MediaEntity>(syncResponse.upsertedCount)
                            val matchedLocalIds = HashSet<String>()

                            for (chunk in syncResponse.upsertedList.chunked(UPSERT_BATCH_SIZE)) {
                                val rowsByCloudId = mediaRepository
                                    .getAllByCloudIds(chunk.map { it.id })
                                    .groupBy { it.cloudId }
                                val localBySize = mediaRepository.findBySizesAndStatus(
                                    sizeBytes = chunk.mapTo(HashSet(), { it.sizeBytes }).toList(),
                                    syncStatus = SyncStatus.LOCAL_ONLY,
                                ).groupBy { it.sizeBytes }

                                for (item in chunk) {
                                    val existingRows = rowsByCloudId[item.id].orEmpty()
                                    if (existingRows.isNotEmpty()) {
                                        for (existing in existingRows) {
                                            itemsToUpsert.add(toMediaEntity(item, existing = existing))
                                        }
                                        continue
                                    }

                                    val localMatch = localBySize[item.sizeBytes]?.let { candidates ->
                                        PassOneDeduplication.findMatch(
                                            candidates = candidates,
                                            excludeIds = matchedLocalIds,
                                            ratio = item.ratio,
                                            sortTimestamp = item.sortTimestamp,
                                        )
                                    }

                                    if (localMatch != null) {
                                        matchedLocalIds.add(localMatch.id)
                                        itemsToUpsert.add(
                                            PassOneDeduplication.mergeSynced(
                                                local = localMatch,
                                                cloud = toMediaEntity(item, existing = null),
                                                id = localMatch.id,
                                            ),
                                        )
                                    } else {
                                        itemsToUpsert.add(toMediaEntity(item, existing = null))
                                    }
                                }
                            }

                            if (itemsToUpsert.isNotEmpty()) {
                                mediaRepository.upsertAll(itemsToUpsert)
                            }

                            // 3. Pass 2: link hashed local rows to the server items that already hold
                            //    the same bytes, reading the rows written by step 2.
                            if (hashMatches != null) {
                                reconcileHashMatches(
                                    rows = pendingSyncRows,
                                    hashMatches = hashMatches,
                                    reconciledMediaIds = reconciledMediaIds,
                                    redirects = redirects,
                                )
                            }

                            // Record upload history for uploads reconciled by either Pass 1 (step 2)
                            // or Pass 2 (step 3) before pruneOrphaned() drops their queue rows.
                            recordCompletedUploadHistory(
                                pendingSyncRows = pendingSyncRows,
                                reconciledMediaIds = reconciledMediaIds,
                                redirects = redirects,
                            )

                            // 4. Drop reconciled and orphaned queue rows, and age the rest.
                            if (reconciledMediaIds.isNotEmpty()) {
                                uploadQueueStore.deleteByMediaIds(reconciledMediaIds)
                            }
                            uploadQueueStore.pruneOrphaned()
                            if (hashMatches != null) {
                                agePendingRows(pendingSyncRows, reconciledMediaIds)
                            }

                            // 5. Persist server sync timestamp
                            sessionManager.setLatestSyncTimestamp(syncResponse.syncTimestamp)

                            // Emit redirects only after every step in the outer transaction succeeds
                            // so a failure cannot strand an unmerged id in MediaRefreshCoordinator.
                            for (redirect in redirects) {
                                emittedRedirects += redirect
                                mediaRefreshCoordinator.onItemIdRedirected(redirect.first, redirect.second)
                            }
                        }
                    } catch (e: CancellationException) {
                        for ((oldId, newId) in emittedRedirects) {
                            mediaRefreshCoordinator.unredirect(oldId, newId)
                        }
                        throw e
                    } catch (e: Exception) {
                        for ((oldId, newId) in emittedRedirects) {
                            mediaRefreshCoordinator.unredirect(oldId, newId)
                        }
                        throw e
                    }

                    mediaRefreshCoordinator.onCloudItemsChanged(
                        upserted = syncResponse.upsertedList.map { it.id },
                        deleted = deletedCloudIds,
                    )
                }

                pendingAlbumFlusher?.triggerFlush()
                _syncState.value = SyncState.IDLE
                Result.success(syncResponse)
            } catch (e: CancellationException) {
                if (_syncState.value == SyncState.SYNCING) {
                    _syncState.value = SyncState.IDLE
                }
                throw e
            } catch (e: IOException) {
                _syncState.value = SyncState.SERVER_UNREACHABLE
                Result.failure(e)
            } catch (e: Exception) {
                _syncState.value = SyncState.ERROR
                Result.failure(e)
            }
        }
    }

    private suspend fun recordCompletedUploadHistory(
        pendingSyncRows: List<UploadQueueEntity>,
        reconciledMediaIds: Set<String>,
        redirects: List<Pair<String, String>>,
    ) {
        val historyStore = uploadHistoryStore ?: return
        if (pendingSyncRows.isEmpty()) return

        val redirectMap = redirects.toMap()
        val completedAt = nowMs()
        val entries = mutableListOf<UploadHistoryEntity>()

        for (pending in pendingSyncRows) {
            val targetId = redirectMap[pending.mediaId] ?: pending.mediaId
            val syncedRow = mediaRepository.getById(targetId)
            val isReconciled = pending.mediaId in reconciledMediaIds ||
                (syncedRow != null && syncedRow.syncStatus == SyncStatus.SYNCED)
            if (isReconciled) {
                entries += UploadHistoryEntity(
                    mediaId = syncedRow?.id ?: targetId,
                    cloudId = syncedRow?.cloudId,
                    localContentUri = syncedRow?.localContentUri ?: pending.localContentUri,
                    fileName = pending.fileName,
                    bucketName = syncedRow?.bucketName,
                    isVideo = syncedRow?.isVideo ?: false,
                    hasThumbnails = syncedRow?.hasThumbnails ?: false,
                    sizeBytes = pending.totalBytes.takeIf { it > 0L }
                        ?: syncedRow?.sizeBytes
                        ?: 0L,
                    isManual = pending.isManual,
                    outcome = UploadHistoryOutcome.UPLOADED,
                    completedAtMs = completedAt,
                )
            }
        }

        if (entries.isNotEmpty()) {
            historyStore.recordAll(entries)
        }
    }

    /**
     * Hash -> server ids for the pending uploads, chunked so a large backlog stays bounded.
     * Returns null when the check failed, so that pass neither matches nor ages anything.
     */
    private suspend fun checkHashes(rows: List<UploadQueueEntity>): Map<String, List<String>>? {
        val hashes = rows.mapNotNull { it.blake3Hash }.distinct()
        if (hashes.isEmpty()) return emptyMap()

        val matches = HashMap<String, List<String>>()
        try {
            for (chunk in hashes.chunked(HASH_BATCH_SIZE)) {
                val response = apiService.checkHashes(CheckHashesRequestDto(hashes = chunk))
                val body = response.body()
                if (!response.isSuccessful || body == null) return null
                matches.putAll(body.hashes)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A transient check-hashes failure must not roll back the delta or age the uploads.
            return null
        }
        return matches
    }

    private suspend fun reconcileHashMatches(
        rows: List<UploadQueueEntity>,
        hashMatches: Map<String, List<String>>,
        reconciledMediaIds: MutableSet<String>,
        redirects: MutableList<Pair<String, String>>,
    ) {
        for (row in rows) {
            val hash = row.blake3Hash ?: continue
            val cloudIds = hashMatches[hash] ?: continue
            val linkedCloudId = passTwoReconciler.reconcileInTransaction(
                mediaId = row.mediaId,
                cloudIds = cloudIds,
                hash = hash,
            ) { oldId, newId ->
                redirects += oldId to newId
            }
            if (linkedCloudId != null) reconciledMediaIds.add(row.mediaId)
        }
    }

    /**
     * A pending upload only fails once it is both old and has survived several checked passes, so
     * an offline or slow-ingest day never marks a healthy upload as broken.
     */
    private suspend fun agePendingRows(
        rows: List<UploadQueueEntity>,
        reconciledMediaIds: Set<String>,
    ) {
        val now = nowMs()
        for (row in rows) {
            if (row.mediaId in reconciledMediaIds) continue
            val passes = row.syncPassesSinceUpload + 1
            // The row was last written when its upload completed, which is what aging measures.
            val ageMs = now - row.updatedAtMs
            val failed = ageMs >= MAX_PENDING_AGE_MS ||
                (passes >= MIN_PENDING_PASSES && ageMs >= MIN_PENDING_AGE_MS)
            if (failed) {
                uploadQueueStore.updateStatus(
                    mediaId = row.mediaId,
                    status = UploadStatus.FAILED,
                    lastError = NEVER_APPEARED_ERROR,
                    updatedAtMs = now,
                )
            } else {
                uploadQueueStore.updateSyncPasses(row.mediaId, passes)
            }
        }
    }

    private fun toMediaEntity(item: CompactTimelineItem, existing: MediaEntity?): MediaEntity {
        val yearMonth = computeYearMonth(item.sortTimestamp, item.timezoneOffsetMinutes)
        val durationMs = if (item.hasDurationMs()) item.durationMs else null

        return existing?.copy(
            sortTimestamp = item.sortTimestamp,
            timezoneOffsetMinutes = item.timezoneOffsetMinutes,
            yearMonth = yearMonth,
            ratio = item.ratio,
            isVideo = item.isVideo,
            durationMs = durationMs,
            hasThumbnails = item.hasThumbnails,
            sizeBytes = item.sizeBytes,
            isMotionPhoto = item.isMotionPhoto,
            motionPhotoPresentationTimestampUs = item.takeIf { it.hasMotionPhotoPresentationTimestampUs() }
                ?.motionPhotoPresentationTimestampUs,
        ) ?: MediaEntity(
            id = "cloud_${item.id}",
            cloudId = item.id,
            localContentUri = null,
            bucketId = null,
            bucketName = null,
            relativePath = null,
            autoBackupSuppressed = false,
            sizeBytes = item.sizeBytes,
            ratio = item.ratio,
            sortTimestamp = item.sortTimestamp,
            timezoneOffsetMinutes = item.timezoneOffsetMinutes,
            yearMonth = yearMonth,
            isVideo = item.isVideo,
            durationMs = durationMs,
            hasThumbnails = item.hasThumbnails,
            syncStatus = SyncStatus.CLOUD_ONLY,
            isMotionPhoto = item.isMotionPhoto,
            motionPhotoPresentationTimestampUs = item.takeIf { it.hasMotionPhotoPresentationTimestampUs() }
                ?.motionPhotoPresentationTimestampUs,
        )
    }

    private fun computeYearMonth(sortTimestamp: Long, timezoneOffsetMinutes: Int): Int {
        val local = wallClockLocalDateTime(sortTimestamp, timezoneOffsetMinutes)
        return local.year * 100 + local.monthValue
    }

    private companion object {
        /** Keeps per-chunk query batches bounded while loading rows & dedup candidates. */
        const val UPSERT_BATCH_SIZE = 500

        /** Keeps `check-hashes` request bodies bounded for a large backlog. */
        const val HASH_BATCH_SIZE = 500

        const val MIN_PENDING_PASSES = 5
        const val MIN_PENDING_AGE_MS = 60L * 60_000L
        const val MAX_PENDING_AGE_MS = 24L * 60L * 60_000L
        const val NEVER_APPEARED_ERROR = "Uploaded file never appeared on the server"
    }
}
