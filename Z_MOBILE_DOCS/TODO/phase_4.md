## Phase 4: Multi-Select, Unified Deletion & Free Up Space

✅✅✅ All done

### 4A: OS Delete Consent, Trash API & Deletion Engine

* **Batch `MediaStore.createDeleteRequest` consent (`core/permissions/MediaDeleteConsent.kt`):**
    * Add `MediaDeleteConsent` alongside `MediaWriteConsent` hosted in `AuthenticatedSession` above `NavHost` and
      `MediaViewerScreen` so activity results survive overlay/sheet dismissal (`minSdk = 35`, so
      `MediaStore.createDeleteRequest` is always available without pre-API 30 fallbacks). Serialize `request(uris)`
      calls with a `Mutex` so concurrent delete flows cannot cancel an active chunk, and call
      `mediaDeleteConsent.onResult(false)` inside `clearSessionData()` on sign-out.
    * Pre-check URI existence before calling `MediaStore.createDeleteRequest` so dead URIs don't fail the system prompt:
      distinguish `FileNotFoundException` (reconcile already-missing local rows directly) from `SecurityException`
      (partial access / revoked grant under `READ_MEDIA_VISUAL_USER_SELECTED` — never treat as deleted on disk).
    * Chunk large batches (e.g. ~300–400 URIs per `createDeleteRequest`) to avoid `TransactionTooLargeException` during
      large multi-selects or "Free up space".
* **Server Trash API (`core/network/api/PhotosApiService.kt`, `core/network/dto/TrashDtos.kt`, `MediaMutationRepository`):**
    * Add `TrashBatchRequestDto(ids: List<String>)` (`camelCase`, matching
      `server/crates/apps/api/src/routes/trash/router.rs`).
    * Declare `@HTTP(method = "DELETE", path = "api/trash/soft-delete", hasBody = true)` returning `Response<Unit>`
      (Retrofit's `@DELETE` forbids `@Body`) and `@POST("api/trash/restore")` returning `Response<Unit>`, both keyed
      by `cloudId`.
* **Repository Support (`MediaDao`, `MediaRepository`):**
    * Add `getSyncedWithLocalUri()` (`WHERE sync_status = 'SYNCED' AND local_content_uri IS NOT NULL`) for
      `FreeUpSpaceUseCase`.
* **Unified `DeleteMediaUseCase`:**
    * Support `DeleteMode` (`DEVICE_ONLY`, `SERVER_ONLY`, `EVERYWHERE`) across single items and mixed-status batches.
    * Guard against `mediaRefreshCoordinator.hasPendingOrActiveMutation(id)` and `UploadStatus.isActiveTransfer`
      (`HASHING`, `UPLOADING`, `UPLOADED_PENDING_SYNC` — skipping or blocking items mid-transfer or awaiting
      `IngestMetadata` / Pass 2 reconciliation), and wrap deletion in `startMutation` / `finishMutation` on `appScope`
      so `UploadWorker` never starts hashing/uploading an item while consent or server deletion is in flight.
    * Delete affected `QUEUED`/`FAILED` rows in `upload_queue` (`deleteByMediaIds` + `pruneOrphaned`), and explicitly
      clear `staleLocalOverwriteIds` by Room `mediaId` (note `DefaultMediaRefreshCoordinator.onCloudItemsChanged` only
      strips `"cloud_$it"`).
    * **Online pre-check & per-chunk commit (`DEVICE_ONLY` / `EVERYWHERE`):**
        * For `EVERYWHERE`, verify `isOnline()` *before* launching `MediaDeleteConsent` so offline state never deletes
          local copies before failing the server call.
        * Skip `CLOUD_ONLY` items (`localContentUri == null`) during device deletion. Run chunked `MediaDeleteConsent`
          first; if chunk 1 succeeds and chunk 2 is cancelled/denied (or the network drops between `MediaDeleteConsent`
          and `DELETE /api/trash/soft-delete`), **still commit Room's device-deletion transitions for every succeeded
          chunk** before surfacing the cancellation or network error so Room never keeps dead `content://` URIs.
        * Inside one Room `@Transaction` per committed chunk, compute surviving siblings across the full batch:
          `LOCAL_ONLY` → delete row; `SYNCED` with an unselected surviving sibling local row sharing the same `cloudId`
          → delete only this row (remaining `SYNCED` siblings stay visible in the timeline automatically under
          `AppDatabase` v5); `SYNCED` with no surviving local sibling (including when all siblings in a batch are
          deleted together) → transition the final row (preferring any `"cloud_$cloudId"` row if present) to
          `CLOUD_ONLY` (`localContentUri = null`, `bucketId = null`, `bucketName = null`, `relativePath = null`).
    * **Server deletion (`SERVER_ONLY` / `EVERYWHERE`):**
        * Require online connectivity; call `DELETE /api/trash/soft-delete` with distinct non-null `cloudId`s (leaving
          `LOCAL_ONLY` items untouched in `SERVER_ONLY`), then in one Room `@Transaction` delete `CLOUD_ONLY` rows and
          revert any surviving local rows (`SYNCED`, including unselected duplicate local siblings) to `LOCAL_ONLY` with
          `autoBackupSuppressed = true` (their timeline visibility automatically follows
          `device_folder.backup_enabled`).
    * **Cache eviction by mode:**
        * On `SERVER_ONLY` and `EVERYWHERE`, evict deleted `cloudId`s from `MediaDetailsRepository`, `FullResFileStore`,
          and `ShareCache`, emit `mediaRefreshCoordinator.onCloudItemsChanged(emptyList(), deletedCloudIds)`, and clear
          `MemoryCacheKeyRegistry` for removed `mediaId`s.
        * On `DEVICE_ONLY`, keep `MediaDetailsRepository` and `FullResFileStore` intact (`SYNCED` → `CLOUD_ONLY` items
          still need them), and only clean `MemoryCacheKeyRegistry` / `ShareCache` for removed `LOCAL_ONLY` or deleted
          sibling rows.
* **`FreeUpSpaceUseCase`:**
    * Query `getSyncedWithLocalUri()` (`SYNCED` rows with `localContentUri != null`, across canonical and duplicate
      local copies, including items in `staleLocalOverwriteIds` whose local copy is stale), excluding items matching
      `hasPendingOrActiveMutation(id)` or `isActiveTransfer`.
    * When `MediaPermissions.read(context)` holds full access for a media type, validate URI existence in bulk via
      `localMediaStore.queryImageUris()` / `queryVideoUris()` (2 bulk queries in memory instead of N sequential
      `ContentResolver.query` Binder IPCs) and sum `sizeBytes`; fall back to per-URI existence checks
      (`FileNotFoundException` vs `SecurityException`) only under partial access.
    * Run chunked `MediaDeleteConsent`, clear `staleLocalOverwriteIds` by `mediaId`, and apply the device-deletion Room
      transition per succeeded chunk.
* **Verification (4A):**
    * JVM unit tests for `DeleteMediaUseCase` and `FreeUpSpaceUseCase` covering all 3 `SyncStatus`es, duplicate local
      siblings (single-copy vs. all-siblings batch delete vs. `EVERYWHERE` with unselected sibling),
      `autoBackupSuppressed = true` on server delete, `upload_queue` / `staleLocalOverwriteIds` cleanup,
      `UPLOADED_PENDING_SYNC` transfer blocking, `EVERYWHERE` offline pre-check & post-consent network drop, partial
      chunk cancellation, mode-specific cache eviction, and bulk URI existence filtering.

### 4B: Multi-Select Grid (`JustifiedMediaGrid`), Drag-to-Select & Selection Bottom Sheet

* **Selection State & Drag-to-Select (`JustifiedMediaGrid`, `TimelineTile`):**
    * Add reusable multi-selection state (`isSelectionMode`, `selectedIds`) shared by `TimelineViewModel` and
      `DeviceFolderDetailViewModel` in a dedicated `StateFlow` separate from `TimelineUiState.layout` /
      `DeviceFolderDetailUiState.layout` (just like `uploadStates`) so toggling selection never re-runs
      `CalculateTimelineLayoutUseCase`, and resolve `isSelected: Boolean` per tile so unselected visible tiles skip
      recomposition.
    * Long-press (`HapticFeedbackType.LongPress`) enters selection mode; use a grid-level gesture handler
      (`detectDragGesturesAfterLongPress` / unified `pointerInput` hit-testing `TimelineTileBoundsRegistry`, rather than
      `Modifier.combinedClickable` on individual tiles which swallows drag continuation) so continuous drag-to-select
      calculates the contiguous range from the anchor media item across `layout.rows` (ignoring `MonthHeaderUiItem` and
      `leadingContent`, never raw `LazyList` indices) + auto-scrolls near viewport top/bottom edges while disabling
      `PullToRefresh`, `TimelineScrubber`, and `LazyColumn` `userScrollEnabled`. Tapping a tile in selection mode
      toggles its selection; clearing the last selected item or pressing `BackHandler(enabled = isSelectionMode)` exits
      selection mode.
    * Render tile selection visuals per `Style_and_Layout.md` §6.4 & §6.6 (empty circular outline at top-left on
      unselected tiles; filled circular checkmark badge at top-left, `~0.92f` inward scale, and `16.dp`–`20.dp` rounded
      corners inside a tonal cell frame on selected tiles) with zero composition overhead during normal browsing.
* **Selection Top Chrome (`SelectionTopOverlay`):**
    * Hide `PhotosTopBar` (on `MainScreen`, scoped to `MainDestination.PHOTOS`) and `FolderDetailTopBar` (on
      `DeviceFolderDetailScreen`) while selection mode is active. Convert `DeviceFolderDetailScreen`'s top bar from
      `Scaffold(topBar = ...)` to a `Box` overlay with constant top `contentPadding` (matching `MainScreen`) so hiding
      `FolderDetailTopBar` never shifts the grid under the user's finger on long-press.
    * Show a floating top-left `CircleShape` pill with an `×` clear button and the selected count (in Montserrat), keep
      the center floating date pill (`Today`, etc., when `supportsDateLabels`), and show a top-right `CircleShape` `⋮`
      menu button (`Select all`, `Clear selection`). Do **not** include a bottom-right zoom/magnifying-glass FAB.
* **Peekable Selection Bottom Sheet (`SelectionBottomSheet`, replaces `FloatingBottomNav` while selecting):**
    * Extend `MediaFileSharer` with batch sharing (`shareMultipleIntent(items)`) returning `Intent.ACTION_SEND` for 1
      item and `Intent.ACTION_SEND_MULTIPLE` with `ClipData` containing all URIs for 2+ items (so
      `FLAG_GRANT_READ_URI_PERMISSION` covers every URI in the batch, resolving missing `MediaDetails` and staging
      `CLOUD_ONLY` items asynchronously with a preparing indicator).
    * Show a peekable/expandable bottom sheet (`30.dp` top corners, `surfaceContainerHigh`, drag handle pill) docked at
      the bottom (no direct "Share to" app row and no "Location" map section):
    * **Top horizontally scrollable action row:**
        * **Share:** Active; calls single or batch `MediaFileSharer` intent.
        * **Add to album:** **Placeholder button in Phase 4** (wired to the generic album selector bottom sheet in Phase 5).
        * **Bin:** Active; opens 4C's unified deletion sheet/dialog.
        * **Back up:** Conditionally shown when the selection includes at least one `LOCAL_ONLY` (not backed up) item;
          triggers `EnqueueBackupUseCase.enqueueManual` for those items.
        * **Delete from device:** Active when the selection includes at least one local item (`localContentUri != null`);
          runs `DeleteMode.DEVICE_ONLY` (confirming when `LOCAL_ONLY` items are included).
        * **Reprocess:** **Placeholder button in Phase 4** (for future batch reprocess).
    * **Below actions — "Add to album" section (Placeholder in Phase 4):**
        * Render the **"Add to album"** header + **"View all"** action and horizontally scrollable album strip slot below the
          action row as a **placeholder in Phase 4** (`View all` is a no-op until Phase 5 wires real albums and the shared
          generic `AlbumPickerBottomSheet`).

### 4C: Unified Deletion UI, Viewer Bin & Free Up Space UI

* **Unified Deletion Sheet / Dialog (`DeleteMediaSheet`):**
    * Contextually display options based on the selected items' `SyncStatus`es and connectivity:
        * `CLOUD_ONLY`-only: `Delete from device` is hidden in the selection sheet; `Bin` offers only **Delete from
          Server** (disabled/explained when offline).
        * `LOCAL_ONLY`-only: `Bin` and `Delete from device` both confirm permanent deletion from this device with an
          explicit permanent-loss warning (no server options).
        * `SYNCED` or mixed: offer **Delete from Device** (with permanent-loss warning if any `LOCAL_ONLY` item is
          included), **Delete from Server** (noting `LOCAL_ONLY` items remain on the phone; disabled/explained when
          offline), and **Delete Everywhere** (available when both `cloudId != null` and `localContentUri != null` exist;
          disabled/explained when offline).
    * Show **"Undo"** snackbar after `SERVER_ONLY` soft-delete wired to `POST /api/trash/restore` + delta sync, hosted
      in `MainScreen` / `DeviceFolderDetailScreen` (or `AuthenticatedSession`) so closing `MediaViewerScreen` after
      deleting the last item doesn't cancel the snackbar. Keep a lightweight in-memory pre-delete snapshot of reverted
      `SYNCED` `(mediaId, cloudId)` links so Undo re-links items with `> 24h` timestamp drift (e.g., screenshots without
      EXIF) back to `SYNCED` instead of spawning duplicate `CLOUD_ONLY` rows.
* **Media Viewer `Bin` Action (`MediaViewerScreen`, `ViewerBottomBar`):**
    * Enable the **Bin** button in `ViewerBottomBar` (disabled when `activeItem` is null or in `mutatingIds` /
      `activeTransferIds`). When tapped while a rotation debounce is active (`pendingRotationById[id] != 0`), **cancel**
      (discard) the pending rotation and release `setPendingRotation(id, false)` cleanly rather than flushing a `PUT`
      right before deletion.
    * Verify pager anchoring via `observeProjectionUpdates()`: `SYNCED` → `CLOUD_ONLY` stays on the current page, while
      removed items advance smoothly to the neighbor or close the viewer when empty.
* **Free Up Space UI (`FreeUpSpaceRoute`, `FreeUpSpaceScreen`, `FreeUpSpaceViewModel`, `AvatarMenuSheet`, `BackupSettingsScreen`):**
    * Wire **"Free up space"** in `AvatarMenuSheet` and `BackupSettingsScreen` to push `FreeUpSpaceRoute` in `NavHost`
      (mirroring `UploadActivityRoute` and `BackupOptionsRoute`), displaying scanned reclaimable space (`GB`/`MB`) and
      item count, cloud-safety reassurance, empty state, chunked OS delete progress, and completion summary.
* **Verification (4C):**
    * `./gradlew qualityCheck` (Spotless, Lint + `compose-lint-checks`, JVM unit tests, debug/release/benchmark builds).
    * On-device check: long-press + drag-select + edge auto-scroll, selection bottom sheet peek/expand + batch Share,
      `MediaStore.createDeleteRequest` allow/deny/multi-chunk for Free Up Space, all 3 delete modes from viewer and
      multi-select, `SERVER_ONLY` Undo, and offline "Delete from Device".