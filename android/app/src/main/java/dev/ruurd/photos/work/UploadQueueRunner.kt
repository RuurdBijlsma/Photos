package dev.ruurd.photos.work

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.Blake3Hasher
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadHistoryEntity
import dev.ruurd.photos.core.database.entity.UploadHistoryOutcome
import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.CheckHashesRequestDto
import dev.ruurd.photos.core.network.tus.TusProgress
import dev.ruurd.photos.core.network.tus.TusUploadException
import dev.ruurd.photos.core.network.tus.TusUploadResult
import dev.ruurd.photos.core.network.tus.TusUploader
import dev.ruurd.photos.core.network.tus.UploadFile
import dev.ruurd.photos.data.datasource.local.UploadFileResolver
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.UploadHistoryStore
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.PassTwoReconciler
import dev.ruurd.photos.domain.usecase.PendingAlbumFlusher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException

enum class UploadBatchOutcome {
    SUCCESS,
    RETRY,
    CONSTRAINTS_UNMET,
    UNAUTHENTICATED,
}

/**
 * Drains `upload_queue` (`isManual` first, then oldest queued) with pre-upload BLAKE3 hash checks,
 * TUS chunked uploads, and mutation/constraint guards. Separated from `UploadWorker` so the state
 * machine runs in pure JVM unit tests.
 */
class UploadQueueRunner(
    private val isAuthenticated: () -> Boolean,
    private val mediaRepository: MediaRepository,
    private val deviceFolderRepository: DeviceFolderRepository,
    private val uploadQueueStore: UploadQueueStore,
    private val backupPreferencesSource: BackupPreferencesSource,
    private val constraintChecker: BackupConstraintChecker,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val blake3Hasher: Blake3Hasher,
    private val apiService: PhotosApiService,
    private val passTwoReconciler: PassTwoReconciler,
    private val uploadFileResolver: UploadFileResolver,
    private val tusUploader: TusUploader,
    private val dispatchers: AppDispatchers,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val uploadHistoryStore: UploadHistoryStore? = null,
    private val pendingAlbumFlusher: PendingAlbumFlusher? = null,
) {
    private val batchMutex = Mutex()

    /** Suspends until any active or cancelling [runBatch] finishes its cleanup. */
    suspend fun awaitIdle() {
        batchMutex.withLock { }
    }

    suspend fun runBatch(
        overrideAutoConstraints: Boolean = false,
        onProgress: suspend (TusProgress) -> Unit = {},
    ): UploadBatchOutcome = withContext(dispatchers.io) {
        batchMutex.withLock {
            runBatchLocked(
                overrideAutoConstraints = overrideAutoConstraints,
                onProgress = onProgress,
            )
        }
    }

    private suspend fun runBatchLocked(
        overrideAutoConstraints: Boolean,
        onProgress: suspend (TusProgress) -> Unit,
    ): UploadBatchOutcome {
        if (!isAuthenticated()) return UploadBatchOutcome.UNAUTHENTICATED

        // A killed worker can strand rows in HASHING/UPLOADING; restore them so getNextQueued picks them up.
        recoverInterruptedTransfers()

        val skippedMediaIds = HashSet<String>()
        var shouldRetry = false
        var constraintsUnmet = false

        while (true) {
            var hasCompletedUploadsThisPass = false
            val completedMediaIds = HashSet<String>()

            while (true) {
                currentCoroutineContext().ensureActive()
                if (!isAuthenticated()) return UploadBatchOutcome.UNAUTHENTICATED

                val entry = nextQueuedExcluding(skippedMediaIds) ?: break
                val media = mediaRepository.getById(entry.mediaId)
                if (media == null || media.syncStatus != SyncStatus.LOCAL_ONLY || media.localContentUri == null) {
                    uploadQueueStore.deleteByMediaIds(listOf(entry.mediaId))
                    continue
                }

                if (!entry.isManual) {
                    val folder = media.bucketId?.let { deviceFolderRepository.getFolder(it) }
                    if (folder?.backupEnabled != true || media.autoBackupSuppressed) {
                        uploadQueueStore.deleteByMediaIds(listOf(entry.mediaId))
                        continue
                    }
                    if (!overrideAutoConstraints) {
                        val prefs = backupPreferencesSource.current()
                        if (!prefs.isAutoBackupEnabled) {
                            uploadQueueStore.deleteByMediaIds(listOf(entry.mediaId))
                            continue
                        }
                        if (!constraintChecker.matches(prefs)) {
                            constraintsUnmet = true
                            break
                        }
                    }
                }

                if (mediaRefreshCoordinator.hasPendingOrActiveMutation(entry.mediaId)) {
                    skippedMediaIds.add(entry.mediaId)
                    shouldRetry = true
                    continue
                }

                var activeEntry = entry
                try {
                    // LocalMediaReconciler and local EXIF edits clear media.blake3Hash on metadata/file
                    // changes; avoid comparing activeEntry.totalBytes to media.sizeBytes here so a
                    // MediaStore.SIZE != setRequireOriginal length discrepancy does not reset resume.
                    val canReuseExistingHash = media.blake3Hash != null &&
                        activeEntry.blake3Hash == media.blake3Hash
                    var resolvedUploadFile: UploadFile? = null
                    var needsRehash = !canReuseExistingHash
                    if (canReuseExistingHash) {
                        val candidateFile = uploadFileResolver.resolve(
                            mediaId = activeEntry.mediaId,
                            contentUri = media.localContentUri,
                            isVideo = media.isVideo,
                        )
                        val actualLength = candidateFile.source.lengthBytes
                        if (actualLength == 0L) {
                            uploadQueueStore.deleteByMediaIds(listOf(activeEntry.mediaId))
                            continue
                        }
                        if (actualLength > 0L &&
                            activeEntry.totalBytes > 0L &&
                            actualLength != activeEntry.totalBytes
                        ) {
                            needsRehash = true
                        } else {
                            resolvedUploadFile = candidateFile
                        }
                    }

                    if (needsRehash) {
                        activeEntry = activeEntry.copy(
                            blake3Hash = null,
                            tusUploadUrl = null,
                            bytesUploaded = 0L,
                            updatedAtMs = nowMs(),
                        )
                    }

                    // Step 1: HASHING
                    if (activeEntry.blake3Hash == null) {
                        activeEntry = activeEntry.copy(
                            status = UploadStatus.HASHING,
                            lastError = null,
                            updatedAtMs = nowMs(),
                        )
                        uploadQueueStore.upsert(activeEntry)

                        val digest = blake3Hasher.hash(media.localContentUri)
                        if (digest.sizeBytes <= 0L) {
                            uploadQueueStore.deleteByMediaIds(listOf(activeEntry.mediaId))
                            continue
                        }

                        // Check before persisting digest.hash so a concurrent file edit never stores
                        // a digest computed over in-progress EXIF writes.
                        if (mediaRefreshCoordinator.hasPendingOrActiveMutation(activeEntry.mediaId)) {
                            activeEntry = activeEntry.copy(
                                status = UploadStatus.QUEUED,
                                updatedAtMs = nowMs(),
                            )
                            uploadQueueStore.upsert(activeEntry)
                            skippedMediaIds.add(activeEntry.mediaId)
                            shouldRetry = true
                            continue
                        }

                        mediaRepository.updateBlake3Hash(activeEntry.mediaId, digest.hash)
                        activeEntry = activeEntry.copy(
                            blake3Hash = digest.hash,
                            totalBytes = digest.sizeBytes,
                            bytesUploaded = 0L,
                            tusUploadUrl = null,
                            updatedAtMs = nowMs(),
                        )
                        uploadQueueStore.upsert(activeEntry)
                    }

                    // Step 2: check-hashes
                    val hash = activeEntry.blake3Hash ?: continue
                    val cloudIds = checkHash(hash)
                    if (cloudIds.isNotEmpty()) {
                        if (mediaRefreshCoordinator.hasPendingOrActiveMutation(activeEntry.mediaId)) {
                            activeEntry = activeEntry.copy(
                                status = UploadStatus.QUEUED,
                                updatedAtMs = nowMs(),
                            )
                            uploadQueueStore.upsert(activeEntry)
                            skippedMediaIds.add(activeEntry.mediaId)
                            shouldRetry = true
                            continue
                        }
                        val linkedCloudId = passTwoReconciler.reconcile(
                            mediaId = activeEntry.mediaId,
                            cloudIds = cloudIds,
                            hash = hash,
                        )
                        if (linkedCloudId != null) {
                            pendingAlbumFlusher?.triggerFlush()
                        }
                        if (linkedCloudId != null && uploadHistoryStore != null) {
                            val fileName = activeEntry.fileName
                                ?: resolvedUploadFile?.filename
                                ?: runCatching {
                                    uploadFileResolver.resolve(
                                        mediaId = activeEntry.mediaId,
                                        contentUri = media.localContentUri,
                                        isVideo = media.isVideo,
                                    ).filename
                                }.getOrNull()
                            val finalRow = mediaRepository.getById(activeEntry.mediaId)
                                ?: mediaRepository.getById("cloud_$linkedCloudId")
                            uploadHistoryStore.record(
                                UploadHistoryEntity(
                                    mediaId = finalRow?.id ?: activeEntry.mediaId,
                                    cloudId = linkedCloudId,
                                    localContentUri = media.localContentUri,
                                    fileName = fileName,
                                    bucketName = media.bucketName,
                                    isVideo = media.isVideo,
                                    hasThumbnails = finalRow?.hasThumbnails ?: false,
                                    sizeBytes = activeEntry.totalBytes.takeIf { it > 0L }
                                        ?: media.sizeBytes,
                                    isManual = activeEntry.isManual,
                                    outcome = UploadHistoryOutcome.DEDUPLICATED,
                                    completedAtMs = nowMs(),
                                ),
                            )
                        }
                        uploadQueueStore.deleteByMediaIds(listOf(activeEntry.mediaId))
                        continue
                    }

                    // Re-check after checkHashes network I/O so an edit started during the call
                    // cannot race with Step 3's UPLOADING transition.
                    if (mediaRefreshCoordinator.hasPendingOrActiveMutation(activeEntry.mediaId)) {
                        activeEntry = activeEntry.copy(
                            status = UploadStatus.QUEUED,
                            updatedAtMs = nowMs(),
                        )
                        uploadQueueStore.upsert(activeEntry)
                        skippedMediaIds.add(activeEntry.mediaId)
                        shouldRetry = true
                        continue
                    }

                    // Step 3: UPLOADING
                    val uploadFile = resolvedUploadFile ?: uploadFileResolver.resolve(
                        mediaId = activeEntry.mediaId,
                        contentUri = media.localContentUri,
                        isVideo = media.isVideo,
                    )
                    if (uploadFile.source.lengthBytes == 0L) {
                        uploadQueueStore.deleteByMediaIds(listOf(activeEntry.mediaId))
                        continue
                    }

                    activeEntry = activeEntry.copy(
                        fileName = uploadFile.filename,
                        status = UploadStatus.UPLOADING,
                        lastError = null,
                        updatedAtMs = nowMs(),
                    )
                    uploadQueueStore.upsert(activeEntry)

                    val result = tusUploader.upload(entry = activeEntry, file = uploadFile) { progress ->
                        activeEntry = activeEntry.copy(
                            tusUploadUrl = progress.tusUploadUrl,
                            bytesUploaded = progress.bytesUploaded,
                            totalBytes = progress.totalBytes,
                            status = UploadStatus.UPLOADING,
                            lastError = null,
                            updatedAtMs = nowMs(),
                        )
                        uploadQueueStore.upsert(activeEntry)
                        onProgress(progress)
                    }

                    // Step 4: UPLOADED_PENDING_SYNC
                    when (result) {
                        TusUploadResult.Empty -> {
                            uploadQueueStore.deleteByMediaIds(listOf(activeEntry.mediaId))
                        }

                        is TusUploadResult.Completed -> {
                            uploadQueueStore.upsert(
                                activeEntry.copy(
                                    tusUploadUrl = result.tusUploadUrl,
                                    bytesUploaded = result.totalBytes,
                                    totalBytes = result.totalBytes,
                                    status = UploadStatus.UPLOADED_PENDING_SYNC,
                                    syncPassesSinceUpload = 0,
                                    lastError = null,
                                    updatedAtMs = nowMs(),
                                ),
                            )
                            hasCompletedUploadsThisPass = true
                            completedMediaIds += activeEntry.mediaId
                        }
                    }
                } catch (e: CancellationException) {
                    withContext(NonCancellable) {
                        if (isAuthenticated()) {
                            val latest = uploadQueueStore.getByMediaId(activeEntry.mediaId)
                            if (latest != null &&
                                (latest.status == UploadStatus.HASHING || latest.status == UploadStatus.UPLOADING)
                            ) {
                                uploadQueueStore.upsert(
                                    latest.copy(status = UploadStatus.QUEUED, updatedAtMs = nowMs()),
                                )
                            }
                        }
                    }
                    throw e
                } catch (_: FileNotFoundException) {
                    uploadQueueStore.deleteByMediaIds(listOf(activeEntry.mediaId))
                } catch (_: SecurityException) {
                    uploadQueueStore.deleteByMediaIds(listOf(activeEntry.mediaId))
                } catch (e: TusUploadException) {
                    if (!isAuthenticated()) return UploadBatchOutcome.UNAUTHENTICATED
                    val code = e.httpCode
                    if (code != null && code in 400..499 && code != 401 && code != 408 && code != 429) {
                        uploadQueueStore.upsert(
                            activeEntry.copy(
                                status = UploadStatus.FAILED,
                                lastError = e.message ?: "Upload failed (HTTP $code)",
                                updatedAtMs = nowMs(),
                            ),
                        )
                    } else {
                        recordTransientFailure(activeEntry, e)
                        shouldRetry = true
                        break
                    }
                } catch (e: IOException) {
                    if (!isAuthenticated()) return UploadBatchOutcome.UNAUTHENTICATED
                    recordTransientFailure(activeEntry, e)
                    shouldRetry = true
                    break
                } catch (e: Exception) {
                    uploadQueueStore.upsert(
                        activeEntry.copy(
                            status = UploadStatus.FAILED,
                            lastError = e.message ?: e.javaClass.simpleName,
                            updatedAtMs = nowMs(),
                        ),
                    )
                }
            }

            if (hasCompletedUploadsThisPass && isAuthenticated()) {
                try {
                    mediaRefreshCoordinator.syncNowAndAwait()
                    // check-hashes only returns the file once its server-side metadata ingest
                    // commits, seconds after the upload finished. Keep syncing until then so the
                    // row resolves instead of showing "Finishing on server" until a manual pull.
                    var waitMs = INITIAL_RECONCILE_DELAY_MS
                    while (isAuthenticated() &&
                        waitMs <= MAX_RECONCILE_WAIT_MS &&
                        hasPendingUpload(completedMediaIds)
                    ) {
                        delay(waitMs)
                        if (!isAuthenticated()) break
                        mediaRefreshCoordinator.syncNowAndAwait()
                        waitMs *= 2
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Sync failure does not undo UPLOADED_PENDING_SYNC; the next sync will reconcile it.
                }
            }

            // Re-check queue once after syncNowAndAwait() so newly scanned items do not wait for
            // another trigger when WorkManager would otherwise treat this worker as already running.
            val canDrainMore = !shouldRetry &&
                !constraintsUnmet &&
                isAuthenticated() &&
                hasCompletedUploadsThisPass &&
                nextQueuedExcluding(skippedMediaIds) != null
            if (!canDrainMore) break
        }

        return when {
            shouldRetry -> UploadBatchOutcome.RETRY
            constraintsUnmet -> UploadBatchOutcome.CONSTRAINTS_UNMET
            else -> UploadBatchOutcome.SUCCESS
        }
    }

    private suspend fun recoverInterruptedTransfers() {
        val stuck = uploadQueueStore.getByStatus(UploadStatus.HASHING) +
            uploadQueueStore.getByStatus(UploadStatus.UPLOADING)
        if (stuck.isEmpty()) return
        val now = nowMs()
        uploadQueueStore.upsertAll(
            stuck.map { it.copy(status = UploadStatus.QUEUED, updatedAtMs = now) },
        )
    }

    /** True while any of [mediaIds] is still waiting for the server to expose its uploaded file. */
    private suspend fun hasPendingUpload(mediaIds: Set<String>): Boolean = mediaIds.any { mediaId ->
        uploadQueueStore.getByMediaId(mediaId)?.status == UploadStatus.UPLOADED_PENDING_SYNC
    }

    private suspend fun nextQueuedExcluding(skippedMediaIds: Set<String>): UploadQueueEntity? {
        if (skippedMediaIds.isEmpty()) return uploadQueueStore.getNextQueued()
        return uploadQueueStore.getByStatus(UploadStatus.QUEUED)
            .sortedWith(
                compareByDescending<UploadQueueEntity> { it.isManual }
                    .thenBy { it.createdAtMs },
            )
            .firstOrNull { it.mediaId !in skippedMediaIds }
    }

    private suspend fun checkHash(hash: String): List<String> {
        val response = apiService.checkHashes(CheckHashesRequestDto(hashes = listOf(hash)))
        val body = response.body()
        if (!response.isSuccessful || body == null) {
            throw TusUploadException("Hash check failed: HTTP ${response.code()}", response.code())
        }
        return body.hashes[hash].orEmpty()
    }

    private suspend fun recordTransientFailure(entry: UploadQueueEntity, error: Throwable) {
        val nextAttempts = entry.attempts + 1
        val nextStatus = if (nextAttempts >= MAX_ATTEMPTS) UploadStatus.FAILED else UploadStatus.QUEUED
        uploadQueueStore.upsert(
            entry.copy(
                status = nextStatus,
                attempts = nextAttempts,
                lastError = error.message ?: error.javaClass.simpleName,
                updatedAtMs = nowMs(),
            ),
        )
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        private const val INITIAL_RECONCILE_DELAY_MS = 1_000L

        // About 30s of retries: enough for the upload job + metadata ingest (~5s on this setup).
        private const val MAX_RECONCILE_WAIT_MS = 30_000L
    }
}
