## Phase 4: Multi-Select, Unified Deletion & Free Up Space

### 4A: OS Delete Consent, Trash API & Deletion Engine

* **Batch `MediaStore.createDeleteRequest` consent (`core/permissions/MediaDeleteConsent.kt`):**
    * Add `MediaDeleteConsent` alongside `MediaWriteConsent` hosted in `AuthenticatedSession` above `NavHost` and
      `MediaViewerScreen` so activity results survive viewer/sheet dismissal.
    * Pre-check URI existence in `ContentResolver` (reconciling already-missing local rows directly so dead URIs don't fail
      the system prompt) and chunk large batches (e.g. ~300–400 URIs per `createDeleteRequest`) to avoid
      `TransactionTooLargeException` during large multi-selects or "Free up space".
* **Server Trash API (`core/network/api/PhotosApiService.kt`, `MediaMutationRepository`):**
    * Add `DELETE /api/trash/soft-delete` (and `POST /api/trash/restore` for optional Undo) taking
      `TrashBatchRequestDto(ids: List<String>)` keyed by `cloudId`.
* **Unified `DeleteMediaUseCase`:**
    * Support `DeleteMode` (`DEVICE_ONLY`, `SERVER_ONLY`, `EVERYWHERE`) across single items and mixed-status batches.
    * Guard against `mutatingMediaIds` / `activeTransferIds` (cancelling/skipping items actively `HASHING` or `UPLOADING`),
      delete affected `QUEUED`/`FAILED` rows in `upload_queue` (`deleteByMediaIds` + `pruneOrphaned`), and clear
      `staleLocalOverwriteIds`.
    * **Device deletion (`DEVICE_ONLY` / `EVERYWHERE`):** Run chunked `MediaDeleteConsent` first (aborting cleanly on
      denial before touching the server). Inside one Room `@Transaction`, for each confirmed deleted local row:
      `LOCAL_ONLY` → delete row; `SYNCED` with another surviving sibling local row sharing the same `cloudId` → delete
      only this row; `SYNCED` with no surviving local sibling (including when all siblings in a batch are deleted
      together) → transition the final row to `CLOUD_ONLY` (`localContentUri = null`, `bucketId = null`,
      `bucketName = null`, `relativePath = null`).
    * **Server deletion (`SERVER_ONLY` / `EVERYWHERE`):** Require online connectivity; call `DELETE /api/trash/soft-delete`
      with distinct `cloudId`s, then in one Room `@Transaction` delete `CLOUD_ONLY` rows and revert any surviving local
      rows (`SYNCED`, including unselected duplicate local siblings) to `LOCAL_ONLY` with `autoBackupSuppressed = true`
      (their timeline visibility automatically follows `device_folder.backup_enabled`).
    * Evict deleted `cloudId`s from `MediaDetailsRepository`, `FullResFileStore`, `ShareCache`, and Coil caches.
* **`FreeUpSpaceUseCase`:**
    * Query all `SYNCED` rows with `localContentUri != null` (across both canonical and duplicate local copies, excluding
      items in `mutatingMediaIds` / `pendingRotationIds`), resolve readable/existing `MediaStore` URIs + total reclaimable
      bytes, run chunked `MediaDeleteConsent`, and apply the device-deletion Room transition per succeeded chunk.
* **Verification (4A):**
    * JVM unit tests for `DeleteMediaUseCase` and `FreeUpSpaceUseCase` covering all 3 `SyncStatus`es, duplicate local
      siblings (single-copy vs. all-siblings batch delete), `autoBackupSuppressed = true` on server delete,
      `upload_queue` / `staleLocalOverwriteIds` cleanup, consent denial/partial chunk cancellation, and offline guards.

### 4B: Multi-Select Grid (`JustifiedMediaGrid`), Drag-to-Select & Contextual Actions

* **Selection State & Drag-to-Select (`JustifiedMediaGrid`, `TimelineTile`):**
    * Add reusable multi-selection state (`isSelectionMode`, `selectedIds`) shared by `TimelineViewModel` and
      `DeviceFolderDetailViewModel`.
    * Long-press (`HapticFeedbackType.LongPress`) enters selection mode; continuous drag-to-select calculates the
      contiguous range from the anchor item across `LazyColumn` rows + auto-scrolls near viewport top/bottom edges while
      disabling `PullToRefresh` and `TimelineScrubber`.
    * Render tile selection visuals per `Style_and_Layout.md` §6.4 (top-left circle outline / filled checkmark badge,
      `~0.92f` inward scale, `16.dp`–`20.dp` rounded frame + tonal border) with zero composition overhead during normal
      browsing.
    * Handle `BackHandler(enabled = isSelectionMode)` to clear selection cleanly.
* **Contextual Top Bar & Floating Action Pill:**
    * Swap the top bar to a contextual selection header (`×` close, selected count in Montserrat, `Select all` / `Clear`).
    * Show a floating `CircleShape` bottom contextual action pill (replacing `FloatingBottomNav` on `MainScreen` and
      pinned above navigation bars on `DeviceFolderDetailScreen`):
        * **Share** (`Intent.ACTION_SEND_MULTIPLE` via `MediaFileSharer`, or single share when 1 item is selected).
        * **Back up** (visible when selection includes `LOCAL_ONLY` items, calling `EnqueueBackupUseCase.enqueueManual`).
        * **Delete / Bin** (opens 4C's unified deletion dialog/sheet).
        * **Add to** (placeholder/disabled until Phase 5).

### 4C: Unified Deletion Sheet, Viewer Bin & Free Up Space UI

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
    * On-device check: long-press + drag-select + edge auto-scroll, `MediaStore.createDeleteRequest` allow/deny/multi-chunk
      for Free Up Space, all 3 delete modes from viewer and multi-select, and offline "Delete from Device".