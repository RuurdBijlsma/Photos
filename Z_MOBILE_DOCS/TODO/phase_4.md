## Phase 4: Multi-Select, Unified Deletion & Free Up Space

### 4A: OS Delete Consent, Trash API & Deletion Engine

* **Batch `MediaStore.createDeleteRequest` consent (`core/permissions/MediaDeleteConsent.kt`):**
    * Add `MediaDeleteConsent` alongside `MediaWriteConsent` hosted in `AuthenticatedSession` above `NavHost` and
      `MediaViewerScreen` so activity results survive overlay/sheet dismissal (`minSdk = 35`, so
      `MediaStore.createDeleteRequest` is always available without pre-API 30 fallbacks).
    * Pre-check URI existence in `ContentResolver` (reconciling already-missing local rows directly so dead URIs don't fail
      the system prompt) and chunk large batches (e.g. ~300–400 URIs per `createDeleteRequest`) to avoid
      `TransactionTooLargeException` during large multi-selects or "Free up space".
* **Server Trash API (`core/network/api/PhotosApiService.kt`, `MediaMutationRepository`):**
    * Add `DELETE /api/trash/soft-delete` (and `POST /api/trash/restore` for optional Undo) taking
      `TrashBatchRequestDto(ids: List<String>)` keyed by `cloudId` (matching
      `server/crates/apps/api/src/routes/trash/router.rs`).
* **Unified `DeleteMediaUseCase`:**
    * Support `DeleteMode` (`DEVICE_ONLY`, `SERVER_ONLY`, `EVERYWHERE`) across single items and mixed-status batches.
    * Guard against `mutatingMediaIds` / `activeTransferIds` (skipping or blocking items actively `HASHING` or
      `UPLOADING`), delete affected `QUEUED`/`FAILED` rows in `upload_queue` (`deleteByMediaIds` + `pruneOrphaned`), and
      clear `staleLocalOverwriteIds`.
    * **Device deletion (`DEVICE_ONLY` / `EVERYWHERE`):** Run chunked `MediaDeleteConsent` first (aborting cleanly on
      denial before touching the server). Inside one Room `@Transaction`, for each confirmed deleted local row:
      `LOCAL_ONLY` → delete row; `SYNCED` with another surviving sibling local row sharing the same `cloudId` → delete
      only this row (remaining `SYNCED` siblings stay visible in the timeline automatically under `AppDatabase` v5);
      `SYNCED` with no surviving local sibling (including when all siblings in a batch are deleted together) → transition
      the final row to `CLOUD_ONLY` (`localContentUri = null`, `bucketId = null`, `bucketName = null`,
      `relativePath = null`).
    * **Server deletion (`SERVER_ONLY` / `EVERYWHERE`):** Require online connectivity; call `DELETE /api/trash/soft-delete`
      with distinct `cloudId`s, then in one Room `@Transaction` delete `CLOUD_ONLY` rows and revert any surviving local
      rows (`SYNCED`, including unselected duplicate local siblings) to `LOCAL_ONLY` with `autoBackupSuppressed = true`
      (their timeline visibility automatically follows `device_folder.backup_enabled`).
    * Evict deleted `cloudId`s from `MediaDetailsRepository`, `FullResFileStore`, `ShareCache`, and Coil caches.
* **`FreeUpSpaceUseCase`:**
    * Query all `SYNCED` rows with `localContentUri != null` (across both canonical and duplicate local copies, excluding
      items in `mutatingMediaIds` / `pendingRotationIds`), resolve readable/existing `MediaStore` URIs + total reclaimable
      bytes, run chunked `MediaDeleteConsent`, clear `staleLocalOverwriteIds`, and apply the device-deletion Room
      transition per succeeded chunk.
* **Verification (4A):**
    * JVM unit tests for `DeleteMediaUseCase` and `FreeUpSpaceUseCase` covering all 3 `SyncStatus`es, duplicate local
      siblings (single-copy vs. all-siblings batch delete), `autoBackupSuppressed = true` on server delete,
      `upload_queue` / `staleLocalOverwriteIds` cleanup, consent denial / partial chunk cancellation, and offline guards.

### 4B: Multi-Select Grid (`JustifiedMediaGrid`), Drag-to-Select & Selection Bottom Sheet

* **Selection State & Drag-to-Select (`JustifiedMediaGrid`, `TimelineTile`):**
    * Add reusable multi-selection state (`isSelectionMode`, `selectedIds`) shared by `TimelineViewModel` and
      `DeviceFolderDetailViewModel`.
    * Long-press (`HapticFeedbackType.LongPress`) enters selection mode; continuous drag-to-select calculates the
      contiguous range from the anchor item across `LazyColumn` rows + auto-scrolls near viewport top/bottom edges while
      disabling `PullToRefresh` and `TimelineScrubber`. Tapping a tile in selection mode toggles its selection; clearing
      the last selected item or pressing `BackHandler(enabled = isSelectionMode)` exits selection mode.
    * Render tile selection visuals per `Style_and_Layout.md` §6.4 & §6.6 (empty circular outline at top-left on
      unselected tiles; filled circular checkmark badge at top-left, `~0.92f` inward scale, and `16.dp`–`20.dp` rounded
      corners inside a tonal cell frame on selected tiles) with zero composition overhead during normal browsing.
* **Selection Top Chrome:**
    * Hide `PhotosTopBar` (on `MainScreen`) / `FolderDetailTopBar` (on `DeviceFolderDetailScreen`) while selection mode is
      active.
    * Show a floating top-left `CircleShape` pill with an `×` clear button and the selected count (in Montserrat), keep
      the center floating date pill (`Today`, etc., when `supportsDateLabels`), and show a top-right `CircleShape` `⋮`
      menu button (e.g., `Select all`, `Clear selection`). Do **not** include a bottom-right zoom/magnifying-glass FAB.
* **Peekable Selection Bottom Sheet (replaces `FloatingBottomNav` while selecting):**
    * Show a peekable/expandable bottom sheet (`30.dp` top corners, `surfaceContainerHigh`, drag handle pill) docked at
      the bottom (no direct "Share to" app row and no "Location" map section):
    * **Top horizontally scrollable action row:**
        * **Share:** Active; shares 1 item via `Intent.ACTION_SEND` or multiple items via `Intent.ACTION_SEND_MULTIPLE` using
          `MediaFileSharer` / `ShareCache`.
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

* **Unified Deletion Sheet / Dialog:**
    * Contextually display **Delete from Device**, **Delete from Server**, and **Delete Everywhere** based on the selected
      items' `SyncStatus`es (`LOCAL_ONLY`, `SYNCED`, `CLOUD_ONLY`, or mixed) with item counts, an explicit permanent-loss
      warning for `LOCAL_ONLY` items, and offline disabling/messaging for server actions.
    * Show optional **"Undo"** snackbar after `SERVER_ONLY` soft-delete wired to `POST /api/trash/restore` + delta sync.
* **Media Viewer `Bin` Action (`MediaViewerScreen`, `ViewerBottomBar`):**
    * Enable the **Bin** button in `ViewerBottomBar` (disabled during active transfers/mutations; flushes/cancels pending
      rotation cleanly).
    * Verify pager anchoring via `observeProjectionUpdates()`: `SYNCED` → `CLOUD_ONLY` stays on the current page, while
      removed items advance smoothly to the neighbor or close the viewer when empty.
* **Free Up Space UI (`AvatarMenuSheet`, `BackupSettingsScreen`):**
    * Wire **"Free up space"** in `AvatarMenuSheet` (and `BackupSettingsScreen`) to a bottom sheet / screen displaying
      scanned reclaimable space (`GB`/`MB`) and item count, cloud-safety reassurance, empty state, OS delete progress, and
      completion summary.
* **Verification (4C):**
    * `./gradlew qualityCheck` (Spotless, Lint + `compose-lint-checks`, JVM unit tests, debug/release/benchmark builds).
    * On-device check: long-press + drag-select + edge auto-scroll, selection bottom sheet peek/expand + actions,
      `MediaStore.createDeleteRequest` allow/deny/multi-chunk for Free Up Space, all 3 delete modes from viewer and
      multi-select, and offline "Delete from Device".