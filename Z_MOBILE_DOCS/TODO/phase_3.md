✅✅✅ All done

## Phase 3A: Upload Queue Schema (`AppDatabase` v3), BLAKE3, Preferences & Mutation Guards

**Goal:** Build the persistence, hashing, folder-toggle, and safety-guard foundations with unit tests—no network or
`WorkManager` wiring yet.

* **Streaming BLAKE3 (`core/common/Blake3Hasher.kt`):**
    * Add `org.apache.commons:commons-codec` (`org.apache.commons.codec.digest.Blake3`) to `gradle/libs.versions.toml`
      and `app/build.gradle.kts` (verified against official BLAKE3 test vectors in `Blake3HasherTest`).
    * Open bytes via `ContentResolver` trying `MediaStore.setRequireOriginal(uri)` whenever
      `MediaPermissions.hasLocationAccess(context)` is true and falling back cleanly to the plain `uri` on
      `SecurityException` / `UnsupportedOperationException`, so Android FUSE never strips GPS EXIF or changes the digest
      relative to `media_item.hash` on the server.
    * Stream in fixed chunks, check `currentCoroutineContext().ensureActive()` between chunks, and return both the
      lowercase 64-char hex digest and the exact byte length read from the stream.
* **Upload Queue Room Table & `AppDatabase` v3 (`core/database/`):**
    * Add `UploadStatus` (`QUEUED`, `HASHING`, `UPLOADING`, `UPLOADED_PENDING_SYNC`, `FAILED`) and `UploadQueueEntity` (
      `upload_queue` table):
        * `mediaId` (`@PrimaryKey`, matching `MediaEntity.id`), `localContentUri`, `blake3Hash`, `totalBytes`,
          `bytesUploaded`, `status`, `tusUploadUrl`, `isManual`, `attempts`, `syncPassesSinceUpload`, `lastError`,
          `createdAtMs`, `updatedAtMs`.
        * Index on `(status, isManual, createdAtMs)`.
    * Keep `upload_queue` separate from `media_item` so per-chunk progress writes never trigger
      `ObserveTimelineUseCase` / `CalculateTimelineLayoutUseCase`.
    * Add `UploadQueueDao` (`observeAll()`, `observeActiveTransferMediaIds()`, `observeQueuedOrActiveMediaIds()`,
      `getNextQueued()`, `getByStatus(...)`, `upsert(...)`, `upsertAll(...)`, `updateProgress(...)`,
      `deleteByMediaIds(...)`, `deleteQueuedAutoByBucket(...)`, `pruneOrphaned(localOnlyStatus = SyncStatus.LOCAL_ONLY)`,
      `clearAll()`). `pruneOrphaned` deletes rows where
      `NOT EXISTS (SELECT 1 FROM media_item m WHERE m.id = upload_queue.media_id AND m.sync_status = :localOnlyStatus)`
      so missing, Pass-1-synced, and reverted `CLOUD_ONLY` items are all cleaned up.
    * Wrap `UploadQueueDao` behind a `domain/repository/UploadQueueStore` interface (alongside `BackupPreferencesSource`)
      so `SyncTimelineUseCaseTest`, `MediaViewerViewModelTest`, and new 3A–3C tests remain pure JVM tests with fakes.
    * Bump `AppDatabase.VERSION` to `3`, enable `exportSchema = true` (configuring KSP `room.schemaLocation`), and add an
      explicit `MIGRATION_2_3` (`CREATE TABLE IF NOT EXISTS upload_queue ...` + index) alongside
      `.addMigrations(MIGRATION_2_3)` rather than relying on `fallbackToDestructiveMigration(dropAllTables = true)`,
      which would wipe `media_item` and `device_folder` while `SessionManager.latestSyncTimestamp` stayed non-zero.
      Verify `MIGRATION_2_3` against the exported v3 schema / KSP-generated `AppDatabase_Impl` DDL (omitting `DEFAULT`
      clauses in SQL unless `@ColumnInfo(defaultValue = ...)` is set on the entity) so column types, nullability, and
      index names match Room's schema validator identically. (`ScanWatermark` already includes `AppDatabase.VERSION`, so
      upgrading triggers one clean local rescan.)
* **Backup Preferences (`core/network/BackupPreferencesStore.kt`):**
    * DataStore (`backup_prefs`) backing `BackupPreferencesSource`:
      `BackupPreferences(isAutoBackupEnabled = true, wifiOnly = true, whileChargingOnly = false, allowRoaming = false)`.
* **Repository & Reconciler Extensions:**
    * Extend `DeviceFolderRepository` / `DeviceFolderDao` to observe all discovered folders (`observeAllFolders()`),
      folder summaries (item count, backed-up count, latest cover URI/cloudId queried from `device_folder` joined with
      `media_item` where `bucket_id = device_folder.bucket_id`, never generating phantom folders from `CLOUD_ONLY` rows
      with `bucket_id IS NULL`), and atomic toggles inside `@Transaction`:
        * `setBackupEnabled(bucketId, enabled)`: when `enabled == true`, auto-enable `show_in_timeline = 1` and flip
          `media_item.is_visible_in_timeline = 1` **only** for `sync_status = 'LOCAL_ONLY'` items in that `bucket_id`.
          When `enabled == false`, delete non-manual `QUEUED` rows (`is_manual = 0 AND status = 'QUEUED'`) in
          `upload_queue` for that `bucket_id` so disabling backup on a folder stops already-queued auto uploads.
        * `setShowInTimeline(bucketId, show)`: atomically updates `device_folder.show_in_timeline` and
          `media_item.is_visible_in_timeline` **only** where `sync_status = 'LOCAL_ONLY'` in that `bucket_id` (leaving
          canonical `SYNCED` rows visible and secondary `SYNCED` duplicates hidden).
    * Extend `MediaDao` / `MediaRepository` with:
        * `getAutoBackupCandidates()` (`sync_status = 'LOCAL_ONLY' AND auto_backup_suppressed = 0` joined with
          `device_folder.backup_enabled = 1`).
        * Targeted column updates `updateBlake3Hash(id, hash)` and `clearAutoBackupSuppressed(ids)` so `UploadWorker`
          and `EnqueueBackupUseCase` never clobber concurrent `ScanLocalMediaUseCase` or `SyncTimelineUseCase` writes
          via full-row `upsert`.
        * `getTimelineByBucket(bucketId)` returning `Flow<List<TimelineMediaProjection>>` for `DeviceFoldersScreen` and
          `ViewerSource.DeviceFolder` (must **not** filter on `is_visible_in_timeline = 1`, since unbacked-up
          non-camera folders and duplicate local copies have `is_visible_in_timeline = 0`).
    * Update `LocalMediaReconciler`: when a rescanned `LOCAL_ONLY` row's `sizeBytes`, `sortTimestamp`, or `ratio`
      changed, reset `blake3Hash = null` so stale hashes aren't reused.
* **Bidirectional Upload & Edit Guards:**
    * Add `MediaRefreshCoordinator.onItemIdRedirected(oldMediaId, newMediaId)` (separate from mutation-locking
      `redirectMutation` so Pass 2 `LOCAL_ONLY` → `CLOUD_ONLY` merges keep an open viewer anchored without permanently
      locking `newMediaId` in `mutatingMediaIds`, plus an `unredirect` / rollback guard if a Room `@Transaction` fails).
    * Track viewer rotation debounce in `MediaRefreshCoordinator` (`setPendingRotation(mediaId, pending)`, cleared on
      commit/cancel/`clearSessionState`) and expose `hasPendingOrActiveMutation(mediaId)` (covering both
      `mutatingMediaIds` and pending rotation debounces) so `UploadWorker` skips items being edited in the viewer.
    * Block Rotate and Date/Time editing in `MediaMutationPolicy`, `MediaViewerViewModel` (`ViewerRotationCoordinator`,
      `ViewerDateTimeCoordinator`, including commit-time checks inside `saveEdit` and `rotateActiveItem` in case a
      queued item begins transferring while `DateTimeEditDialog` is open), and `MediaInfoPanel` while `item.id` is
      actively transferring or awaiting sync (`HASHING`, `UPLOADING`, `UPLOADED_PENDING_SYNC` — allowing edits while
      `QUEUED` offline/on cellular or `FAILED` since no bytes or TUS upload session have been created yet, and having
      `UploadWorker` revalidate `media.blake3Hash != null && entry.blake3Hash == media.blake3Hash &&
      entry.totalBytes == media.sizeBytes` before resuming).
* **Verification (3A):**
    * JVM unit tests: `Blake3HasherTest` (official test vectors: empty, short, multi-chunk), `MediaMutationPolicyTest` (
      blocked during `HASHING`/`UPLOADING`/`UPLOADED_PENDING_SYNC`, allowed when `QUEUED`/`FAILED`),
      `LocalMediaReconcilerTest` (hash cleared on modified size/timestamp/ratio), `MediaRefreshCoordinatorTest` (
      `onItemIdRedirected` does not leak `mutatingMediaIds`, `hasPendingOrActiveMutation` reflects pending rotation
      debounce).

---

## Phase 3B: TUS 1.0.0 Client, Pass 2 Hash Check & Sync Reconciliation

**Goal:** Implement the network upload protocol, pre-upload hash deduplication, and `UPLOADED_PENDING_SYNC`
reconciliation in `SyncTimelineUseCase`—all testable with `OkHttpClient` interceptors / fakes without needing UI or
`WorkManager`.

* **API DTOs & Endpoints (`core/network/api/PhotosApiService.kt`, `dto/UploadDtos.kt`):**
    * `POST /api/upload/check-hashes`: `CheckHashesRequestDto(hashes: List<String>)` and
      `CheckHashesResponseDto(hashes: Map<String, List<String>>)` (`camelCase`, matching
      `server/crates/libs/common_services/src/api/upload/interfaces.rs`). Chunk requests in batches (e.g., 500 hashes
      per call) so large backlogs stay bounded.
    * `GET /api/upload/jwt`: declare as `Response<ResponseBody>` and decode via
      `Json.decodeFromString<String>(body.string())` (just like `AuthRepositoryImpl.fetchCurrentUser`)—do **not** use
      `Response<String>`, because `ScalarsConverterFactory` is registered before `kotlinx.serialization` and would leave
      literal JSON quotes around the token.
* **Custom OkHttp TUS 1.0.0 Client (`core/network/tus/TusUploadClient.kt`):**
    * Derive a dedicated `uploadOkHttpClient = okHttpClient.newBuilder()` (sharing `CookieJar`, `AuthAuthenticator`, and
      `DynamicBaseUrlInterceptor`) with `readTimeout = 600s` and `writeTimeout = 120s` (leaving `callTimeout` unset/`0`)
      so `fileloft`'s final-chunk `_part_*` assembly doesn't time out (matching `web/nginx.conf`'s `600s` proxy
      timeout).
    * Resolve `filename` from `DISPLAY_NAME` (falling back to `MediaFileNames.fallbackName(mediaId, isVideo, mimeType)`
      if missing, and appending `MediaFileNames.extensionFor(mimeType) ?: if (isVideo) "mp4" else "jpg"` if
      `DISPLAY_NAME` has no extension—never `.bin`) and `filetype` from `ContentResolver` (`MIME_TYPE`). Open bytes
      trying `MediaStore.setRequireOriginal(uri)` when `ACCESS_MEDIA_LOCATION` is granted with plain URI fallback.
    * Guard `totalBytes <= 0L` before `POST` (deleting/failing 0-byte files cleanly, matching server
      `ingest_metadata.rs`). Use the opened stream's exact byte length (`ParcelFileDescriptor.statSize` or hashed byte
      count) for `Upload-Length`, updating `upload_queue.totalBytes` if it differs from `MediaStore.SIZE`. Format
      `Upload-Metadata` with `Base64.NO_WRAP`, omit `filetype` when null/blank, and **never** set `isTakeout`.
    * Protocol flow:
        1. If `tusUploadUrl != null`, send `HEAD <tusUploadUrl>` (`Tus-Resumable: 1.0.0`) to read `Upload-Offset`. If
           `offset == totalBytes`, treat the upload as **already complete** (handling cases where `fileloft` finished or
           marked `.info` complete while a client `PATCH` timed out); if `offset > totalBytes` or `404`/`410` (expired
           after server's 72h TTL), clear `tusUploadUrl`, reset `bytesUploaded = 0`, and fall through to `POST`.
        2. If `tusUploadUrl == null`, fetch a fresh upload ticket via `GET /api/upload/jwt` (or cache ≤ 150s against the
           server's 5-min expiry) and send `POST /api/files` with `Tus-Resumable: 1.0.0`, `Upload-Length`, and
           `Upload-Metadata` (`filename`, optional `filetype`, `jwt`). Because `pre_create_handler` returns
           `TusError::InvalidMetadata` (`400`/`422`, not `401`/`403`) when the upload JWT expires, invalidate the cached
           ticket and retry `POST` once on `400`, `401`, `403`, or `422`. Resolve `Location` preserving any
           reverse-proxy base path on `sessionManager.getServerUrl()` (handle full `http(s)://...` URLs, leading-`/`
           paths prefixed with `serverUrl.trimEnd('/')`, and bare relative segments appended to the create URL) and
           persist `tusUploadUrl` immediately via callback.
        3. Stream **5 MB** (`5 * 1024 * 1024` bytes) `PATCH <tusUploadUrl>` chunks (
           `Content-Type: application/offset+octet-stream`, `Upload-Offset`, `Tus-Resumable: 1.0.0`). Open the
           `ParcelFileDescriptor` (`"r"`) and seek via `FileChannel.position(offset)` **inside `RequestBody.writeTo(sink)`**
           with a small copy buffer (e.g. 64 KB) rather than capturing an already-opened `InputStream` or allocating 5 MB
           arrays—so any OkHttp socket retry or `AuthAuthenticator` 401 retry can replay the chunk cleanly (and set
           `isOneShot() = true` only when using an unseekable `InputStream` skip-loop fallback). Check
           `currentCoroutineContext().ensureActive()` between chunks, persist `bytesUploaded` after each acknowledged
           chunk, re-sync offset via `HEAD` on `409 Conflict` / `412`, and handle `404`/`410` on `PATCH` (upload
           expired mid-transfer) by clearing `tusUploadUrl`, resetting `bytesUploaded = 0`, and recreating via `POST`.
* **Pass 2 Deduplication & Sync Reconciliation (`domain/usecase/PassTwoReconciler.kt` & `SyncTimelineUseCase.kt`):**
    * Implement `PassTwoReconciler`: given `(localRow, cloudIds: List<String>, hash: String)` inside a single Room
      `@Transaction`:
        1. Re-read `localRow` inside the transaction (post-Pass-1) and skip if `syncStatus != SyncStatus.LOCAL_ONLY`.
        2. Query `media_item` for an unlinked `CLOUD_ONLY` row matching `cloudIds`; if found, merge `localRow` into it (
           `syncStatus = SYNCED`, `isVisibleInTimeline = 1`, `autoBackupSuppressed = false`, `blake3Hash = hash`),
           delete the old `LOCAL_ONLY` row, and call
           `mediaRefreshCoordinator.onItemIdRedirected(localRow.id, mergedRow.id)` right before transaction commit (with
           rollback cleanup if `withTransaction` throws) so an open `MediaViewerScreen` follows the merge without
           locking `mutatingMediaIds` or racing `observeProjectionUpdates()`.
        3. Otherwise pick `cloudId = cloudIds.first()`, check whether a visible row for `cloudId` already exists (
           `is_visible_in_timeline = 1`), and update `localRow` (`cloudId`, `syncStatus = SYNCED`,
           `isVisibleInTimeline = !hasVisible`, `autoBackupSuppressed = false`, `blake3Hash = hash`).
    * Update `SyncTimelineUseCase`:
        * Fetch `GET /api/timeline/sync?since=...` first, and if any `UPLOADED_PENDING_SYNC` rows exist in
          `upload_queue`, query `POST /api/upload/check-hashes` (chunked, outside the Room transaction) **after**
          `getTimelineSync`—even if `TimelineSyncResponse` returned `upsertedCount == 0 && deletedIdsCount == 0` (do not
          take the empty-delta fast no-op path when `pendingSyncRows` is non-empty). Calling `check-hashes` after
          `getTimelineSync` guarantees it sees `deleted = false` post-delta and gives a just-finished `IngestMetadata`
          job the best chance to match immediately. If `check-hashes` itself fails with a non-cancellation error, log and
          still commit `syncResponse` without incrementing `syncPassesSinceUpload` for that pass.
        * Inside the Room `@Transaction`, apply in order:
          (1) deletions (`deleted_ids`, or `staleCloudIds` excluding `reconciledCloudIds` on `is_full_snapshot == true`
          so newly ingested uploads are never treated as server deletions),
          (2) `syncResponse.upsertedList` (Pass 1 + upsert `CLOUD_ONLY`/`SYNCED`),
          (3) `PassTwoReconciler` for matched hashes (reading current post-step-2 rows so any `CLOUD_ONLY` row created
          in step 2 is found and rows already linked by Pass 1 are skipped), and
          (4) `upload_queue` cleanup & aging: delete `reconciledMediaIds`, prune queue rows whose `media_item` is now
          non-`LOCAL_ONLY` or missing via `pruneOrphaned()`, and for remaining unmatched `UPLOADED_PENDING_SYNC` rows
          (only when `check-hashes` succeeded) increment `syncPassesSinceUpload` (transitioning to `FAILED` only once
          **both** a minimum age of `>= 60 min` / `24h` max age **and** `>= 5` successful sync passes have elapsed, never
          counting failed/offline syncs or failed `check-hashes` calls).
* **Verification (3B):**
    * JVM unit tests (using `OkHttpClient` interceptors like `FullResFileCacheTest` / `PhotosApiConvertersTest`):
      `TusUploadClientTest` (JWT quote stripping, `POST` + base-path-safe `Location` persistence across absolute / `/`-
      prefixed / relative locations, `HEAD` resume, `HEAD` `offset == totalBytes` completion & `offset > totalBytes`
      reset, `404`/`410` recreate on `HEAD` & `PATCH`, `400`/`401`/`422` ticket refresh, `409`/`412` offset resync,
      multi-chunk 5 MB `PATCH` with `RequestBody` retry safety, 0-byte guard, filename extension resolution),
      `PassTwoReconcilerTest` (merge into `CLOUD_ONLY` + `onItemIdRedirected` vs. secondary duplicate
      `is_visible_in_timeline = 0`, skipping Pass-1-synced rows), and `SyncTimelineUseCaseTest` (`UPLOADED_PENDING_SYNC`
      check-hashes after empty deltas, `check-hashes` transient error isolation, full-snapshot exclusion of newly
      reconciled `cloudId`s, orphan/Pass-1 cleanup, and age+pass `FAILED` transition).

---

## Phase 3C: WorkManager Engine (`UploadWorker`, `LocalScanWorker`) & `EnqueueBackupUseCase`

**Goal:** Wire background execution, constraints, foreground manual uploads, reactive `MediaStore` triggers, and
sign-out cleanup.

* **WorkManager Setup & Manifest (`PhotosApplication.kt`, `AndroidManifest.xml`, `di/AppContainer.kt`):**
    * Add `androidx.work:work-runtime-ktx` to `gradle/libs.versions.toml` and `app/build.gradle.kts`.
    * Remove `androidx.work.WorkManagerInitializer` from `InitializationProvider` in `AndroidManifest.xml` (
      `tools:node="remove"`), and implement `Configuration.Provider` as a lazy getter on `PhotosApplication` with a
      custom `WorkerFactory` (ensuring `DefaultAppContainer.warmUp()` never touches `WorkManager`) so cold-start
      `bindApplication` remains unaffected. Verify the merged `benchmark` manifest keeps `WorkManagerInitializer` out.
    * Declare `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, and `POST_NOTIFICATIONS` permissions plus
      `androidx.work.impl.foreground.SystemForegroundService` (`android:foregroundServiceType="dataSync"`,
      `tools:node="merge"`) in `AndroidManifest.xml`, and create the upload notification channel before calling
      `setForeground(ForegroundInfo(..., ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))`.
* **`EnqueueBackupUseCase` (`domain/usecase/EnqueueBackupUseCase.kt`):**
    * `enqueueAutoBackup()`: reads `BackupPreferencesStore`; if `!isAutoBackupEnabled`, returns. Queries
      `getAutoBackupCandidates()`, inserts missing `QUEUED` rows (`isManual = false`) into `upload_queue`, and enqueues
      unique `UploadWorker` work (`ExistingWorkPolicy.KEEP`) constrained by `wifiOnly` (`UNMETERED` vs `CONNECTED`),
      `whileChargingOnly`, and `allowRoaming` (`NOT_ROAMING` when disabled and not already `UNMETERED`).
    * `enqueueManual(mediaIds)`: clears `autoBackupSuppressed = false` via `MediaDao.clearAutoBackupSuppressed(mediaIds)`,
      upserts `QUEUED` rows (`isManual = true`), and checks `workManager.getWorkInfosForUniqueWork(UPLOAD_WORK_NAME)`:
      if already `RUNNING`, leave it running (`ExistingWorkPolicy.KEEP` so an active chunk isn't aborted—the loop picks
      up `isManual DESC` rows on its next iteration, or `APPEND_OR_REPLACE` if near completion); otherwise (e.g.
      `ENQUEUED` waiting on Wi-Fi/charging) use `ExistingWorkPolicy.REPLACE` with `NetworkType.CONNECTED` so manual
      backups start immediately.
    * `retryFailed()`: resets `FAILED` rows to `QUEUED` and enqueues `UploadWorker` using the same `RUNNING`-safe policy.
* **`UploadWorker` (`work/UploadWorker.kt`):**
    * Loop draining `upload_queue` (`isManual = true` first, then auto items):
        * Abort cleanly if unauthenticated (`sessionManager.authState.value !is AuthState.Authenticated`).
        * Only call `setForeground(createForegroundInfo(...))` when invoked for a foreground manual backup (guarded with
          `try { ... } catch (_: ForegroundServiceStartNotAllowedException)` and verified on `targetSdk = 37`); routine
          auto-backups run as regular constrained `WorkManager` jobs so Android 15–17's 6h/24h `dataSync` FGS budget
          isn't consumed.
        * For `!entry.isManual` items, skip (and delete the queued auto row) if `BackupPreferencesStore` auto-backup is
          disabled, constraints no longer match (break and let WorkManager reschedule rather than deleting),
          `deviceFolderDao.getFolder(media.bucketId)?.backupEnabled != true`, or `media.autoBackupSuppressed`.
        * **Reverse edit & stale-hash guard:** Skip (and remember to return `Result.retry()`) any item where
          `mediaRefreshCoordinator.hasPendingOrActiveMutation(mediaId)` is true so `UploadWorker` never hashes/uploads
          bytes while `LocalFileOverwriteHelper` or `ExifInterface` is rewriting the file or debouncing rotation. Before
          resuming an existing `blake3Hash` / `tusUploadUrl`, verify
          `media.blake3Hash != null && entry.blake3Hash == media.blake3Hash && entry.totalBytes == media.sizeBytes`; if
          stale (e.g. modified offline while `QUEUED`), reset `tusUploadUrl = null`, `bytesUploaded = 0`, and re-hash.
        * Step 1 (`HASHING`): compute `blake3Hash` + exact `streamLength` via `Blake3Hasher`, persist via targeted
          `mediaDao.updateBlake3Hash(mediaId, hash)` (never full-row `upsert`) and on `upload_queue`.
        * Step 2 (`check-hashes`): call `POST /api/upload/check-hashes`; if non-empty, run `PassTwoReconciler` and
          delete the `upload_queue` row.
        * Step 3 (`UPLOADING`): upload via `TusUploadClient` (persisting `tusUploadUrl` and per-chunk `bytesUploaded`).
        * Step 4: on completion, set `status = UPLOADED_PENDING_SYNC`.
        * **Error classification:**
            * `FileNotFoundException`, `SecurityException`, or 0-byte file: delete the stale queue entry and **continue**
              draining the queue.
            * Non-retryable `4xx` (`413`, `415`, invalid metadata): mark that entry `FAILED` with `lastError` and
              **continue** draining.
            * Transient network / timeout / `5xx` (`IOException`, HTTP `5xx`): increment `attempts` (marking `FAILED`
              only if `attempts >= MAX_ATTEMPTS`), **break** out of the batch loop, and return `Result.retry()` so
              WorkManager backs off instead of burning attempts across all queued items while offline.
    * Once the batch finishes with any `UPLOADED_PENDING_SYNC` items, trigger
      `mediaRefreshCoordinator.syncNowAndAwait()` (and optionally schedule one short delayed follow-up sync while
      foregrounded if `UPLOADED_PENDING_SYNC` items remain, so items flip to `SYNCED` promptly without prematurely
      tripping the 60-minute + 5-pass failure threshold).
* **`LocalScanWorker` & Session Lifecycle:**
    * Implement `LocalScanWorker` scheduled via `TriggerContentUri` (`MediaStore.Images.Media.EXTERNAL_CONTENT_URI` and
      `MediaStore.Video.Media.EXTERNAL_CONTENT_URI` with `setTriggerContentUpdateDelay(3, SECONDS)` and
      `setTriggerContentMaxDelay(10, SECONDS)` to coalesce burst `IS_PENDING = 1 -> 0` writes) plus a periodic fallback
      worker: checks auth and `MediaPermissions.read(context)`, runs `ScanLocalMediaUseCase`, then calls
      `EnqueueBackupUseCase.enqueueAutoBackup()`, and reschedules the next one-shot `TriggerContentUri` request at the
      end of `doWork()` using `ExistingWorkPolicy.REPLACE` (because the current worker is still `RUNNING`, `KEEP` would
      drop the trigger) if still authenticated with permissions.
    * Schedule `LocalScanWorker` (`ExistingWorkPolicy.KEEP` for `TriggerContentUri` and `ExistingPeriodicWorkPolicy.KEEP`
      for periodic fallback) from `LibrarySyncCoordinator` after foreground scans/auth (never in `onCreate()`), and call
      `EnqueueBackupUseCase.enqueueAutoBackup()` after foreground scans.
    * Update `DefaultAppContainer.clearSessionData()` (invoked by `SessionManager.setUnauthenticated()`) to cancel all
      `WorkManager` jobs (awaiting `cancelAllWork().result` via a lightweight `suspendCancellableCoroutine`
      `ListenableFuture.await()` helper + `pruneWork()`) and clear `upload_queue` alongside `media_item`.
* **Verification (3C):**
    * Unit tests: `EnqueueBackupUseCaseTest` (constraint mapping, `autoBackupSuppressed` respected vs. cleared on
      manual, `FAILED` not auto-requeued, `RUNNING` vs `ENQUEUED` `enqueueManual` policy), upload-runner state machine
      tests (hashing → check-hashes skip vs. TUS upload → `UPLOADED_PENDING_SYNC` → `hasPendingOrActiveMutation` skip →
      stale-hash reset → folder `backupEnabled = false` skip → transient `IOException` batch break + retry vs. permanent
      per-item error continuation).

---

## Phase 3D: Device Folders UI, `BackupSettingsScreen`, `ViewerSource` & Timeline Badges

**Goal:** Connect all user-facing screens, navigation routes, folder toggles, manual backup actions, and live tile
badges.

* **Device Folders & Collections Tab (`features/albums/` or `features/folders/`):**
    * Populate the `Collections` tab in `MainScreen` with the **"On this device"** horizontal/card section (plus
      `"See all"` navigating to `DeviceFoldersRoute()`) alongside placeholders for Albums/People.
    * Build `DeviceFoldersScreen` + `DeviceFoldersViewModel`:
        * Overview (`bucketId == null`): list/grid of discovered `DeviceFolderEntity` items with cover thumbnail, item
          count, backed-up status, and **Back up** / **Show in timeline** toggles (showing a gentle prompt/notice when
          media permissions are `PARTIAL` or `NONE`).
        * Folder detail (`bucketId != null`): justified horizontal row grid (`CalculateTimelineLayoutUseCase` over
          `getTimelineByBucket(bucketId)`, reusing `TimelineRow` & `TimelineTile`), top-bar **Back up** & **Show in
          timeline** switches, using `WindowInsets.statusBarsIgnoringVisibility` for top bar padding (matching
          `MainScreen.kt` so hero dismiss lands on the exact tile Y coordinate when system bars are hidden), accepting
          `hiddenMediaId`, and reporting a `LazyListState` scroll-sync callback so tapping a tile opens
          `MediaViewerScreen` with `ViewerSource.DeviceFolder(bucketId)` and hero/dismiss transitions work just like
          the main timeline.
* **Backup Settings & Avatar Menu (`features/backup/`, `features/main/components/AvatarMenuSheet.kt`):**
    * Switch `AvatarMenuSheet` to `rememberModalBottomSheetState(skipPartiallyExpanded = true)` and add **Device
      folders** (`DeviceFoldersRoute()`) and **Backup settings** (`BackupSettingsRoute`) entries (plus a compact backup
      status summary), wired through `NavController` in `AuthenticatedSession`.
    * Build `BackupSettingsScreen` + `BackupSettingsViewModel`:
        * Live upload status card (queued/active/failed counts, active file progress bar, `"Back up now"` and
          `"Retry failed"` actions).
        * Global auto-backup switch, constraint toggles (**Wi-Fi only**, **While charging**, **Pause while roaming**),
          and the discovered device folder checklist with **Back up** toggles.
* **`ViewerSource` & Manual "Back up" Action (`AuthenticatedSession.kt`, `MediaViewerViewModel.kt`, `ViewerTopBar.kt`):
  **
    * Extend `ViewerLaunchRequest` + `ViewerLaunchRequestSaver` in `AuthenticatedSession` to persist and restore both
      `mediaId` and `ViewerSource` (`Timeline` vs `DeviceFolder(bucketId)`) across process death, pass `ViewerSource`
      into `mediaViewerViewModelFactory(initialMediaId, source)`, and route `hiddenMediaId` / `onPreSyncScroll` only to
      the matching `MainRoute` (`ViewerSource.Timeline`) or `DeviceFoldersRoute(bucketId)`
      (`ViewerSource.DeviceFolder(bucketId)`) `LazyListState`.
    * Wrap `mediaRepository.getTimelineByBucket(bucketId)` in a `DeviceFolderProjectionSource` implementing
      `TimelineProjectionSource` scoped to the viewer's `viewModelScope` (or `SharingStarted.WhileSubscribed(5_000)`) so
      viewing multiple folders never leaks Room `Flow` collectors and `MediaViewerViewModel` handles
      `ViewerSource.Timeline` and `ViewerSource.DeviceFolder(bucketId)` identically through `seedInitialProjection` and
      `observeProjectionUpdates` (also reloading `/item` details whenever an `onItemIdRedirected` merge updates an open
      item).
    * Expose a **"Back up"** action in `MediaViewerScreen` (overflow menu or pill badge when
      `item.syncStatus == SyncStatus.LOCAL_ONLY` and not actively transferring in `upload_queue`) calling
      `EnqueueBackupUseCase.enqueueManual(listOf(item.id))`, and pass `activeUploadIds` into `MediaViewerUiState` to
      disable Rotate / Date-Time editing while `HASHING` / `UPLOADING` / `UPLOADED_PENDING_SYNC`.
* **Live Upload Badges on `TimelineTile` (`TimelineViewModel.kt`, `TimelineTile.kt`):**
    * Observe `UploadQueueDao.observeAll()` as a separate `StateFlow<ImmutableMap<String, UploadTileState>>` in
      `TimelineViewModel` (isolated from `TimelineLayoutIndex` so upload progress never triggers a layout pass, passing
      per-item `UploadTileState?` cleanly into `TimelineTile`).
    * Render `TimelineTile` bottom-right status indicators when `item.syncStatus == SyncStatus.LOCAL_ONLY`:
        * `QUEUED` / `HASHING`: subtle indeterminate progress ring.
        * `UPLOADING`: determinate circular progress ring (`bytesUploaded / totalBytes`).
        * `UPLOADED_PENDING_SYNC`: subtle cloud-sync-pending indicator.
        * `FAILED`: compact warning badge tinted with `LocalSemanticColors.current.error`.
        * Not in `upload_queue`: existing `CloudOff` icon.
* **Verification (3D):**
    * Run `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests,
      debug/release/benchmark builds), and verify `WorkManagerInitializer` is absent from the merged `benchmark`
      manifest.
    * Manual device verification: verify `targetSdk = 37` `setForeground(..., FOREGROUND_SERVICE_DATA_SYNC)` on manual
      backup, background constrained `WorkManager` upload + resume across airplane mode toggle, Pass 2 `check-hashes`
      dedup on a previously uploaded screenshot, and non-timeline folder viewing (`Screenshots`) via
      `ViewerSource.DeviceFolder`.