## Phase 7: Collections — Cameras & Bin

*(Uploaded & processed server items only; `LOCAL_ONLY` items do not appear in Cameras or Bin. `ViewerSource.Camera`,
`ViewerSource.Bin`, `ViewerStackState` encoding/restoration, `RemoteMediaHydrator`, `RemoteTimelineProjectionSource`,
`MediaSelectionUseCase.shareProjections`, `ViewerHost` `projectionSourceOverride` / `allowJumpToTimeline = false`, and
`POST /api/trash/restore` are already in place from Phase 5.5 and Phase 6B.)*

---

### ✅ 7A: Shared Protos (`common.proto`) & Backend Bin Fixes

**Goal:** Consolidate Camera protos into `common.proto` and fix server `/item` and `/trash` gaps so Bin works
consistently for both Android and Web (`ViewPhoto.vue` / `BinView.vue`).

- [x] **Move Camera protos into `common.proto`:**
    - Move `CameraInfo`, `ListCameraResponse`, and `FullCameraPhotosResponse` from
      `server/crates/libs/common_types/proto/web.proto` into `server/crates/libs/common_types/proto/common.proto`
      (`common_types/build.rs` already configures serde attributes for `.api.CameraInfo`, `.api.ListCameraResponse`, and
      `.api.FullCameraPhotosResponse`).
    - Keep `web/src/proto/` and `android/app/src/main/proto/` in sync, run `npm run proto:gen` in `web/`, update web
      imports (`cameraService.ts`, `cameraStore.ts`, `CamerasLibrary.vue`, etc.) from `generated/web` to
      `generated/common` (plus `encodeURIComponent` in `cameraService.get`), verify `npm run lint` + `npm run build`,
      and commit a fresh `web/tests/perf/results/*.json` file for CI's `perf-gate.yml`.
- [x] **Allow owners to inspect soft-deleted items via `GET /api/photos/{id}/item` (`media_item.rs`,
  `media_item_store.rs`, `photos/handlers.rs`, `zip_handler.rs`):**
    - Add `pub deleted: bool` to `FullMediaItem` / `FullMediaItemRow`
      (`server/crates/libs/common_services/src/database/tables/media_item/media_item.rs`) and remove
      `AND mi.deleted = false` from `MediaItemStore::find_by_id` so soft-deleted items still return full metadata
      instead of `404` when viewed in Bin on Android or Web (`ViewPhoto.vue`, which hides Rotate / Move to bin / options
      when `deleted` is true).
    - Audit every `MediaItemStore::find_by_id` caller and soft-deleted mutation endpoints:
        - `photos/handlers.rs::get_full_item_handler`: explicitly reject non-owner access to soft-deleted items
          (`if item.deleted && item.user_id != user.id { return Err(AppError::NotFound(media_item_id)); }`). Note
          `AlbumStore::list_for_media_item` already joins `AND mi.deleted = false`, so `albums` returns `[]` for
          soft-deleted items (preventing stale album chips in Bin).
        - `photos/service.rs::update_media_item` and `photos/handlers.rs::reprocess_media_item_handler`: reject
          `deleted = true` items (`400 BadRequest` for owner, `404 NotFound` for non-owner) so binned items cannot be
          mutated or reprocessed.
        - `album/service.rs::get_album_media_item`: already checks `AlbumStore::has_media_item` (`mi.deleted = false`);
          keep defensive `!item.deleted` enforcement.
        - `photos/zip_handler.rs::download_zip_stream_handler`: filter `!item.deleted` alongside
          `item.user_id == user.id` so library zip exports do not bundle soft-deleted items.
        - `photos/handlers.rs::get_pano_config`: on `photos_public_router`, keeping deleted panorama configs reachable
          by ID is accepted since they hold no sensitive data.
    - Verify collaborator access controls: `AlbumStore::can_user_view_media_item` already filters `mi.deleted = false`
      and `trash/service.rs` calls `cached_store().invalidate_all_album_view_access()`, so `download_full_file_by_id`
      and `stream_video_handler` cannot expose soft-deleted items to non-owner shared-album collaborators, while
      `cached_store().get_rel_path_and_user_id_for_media_item` omits `deleted = false` so owners can still preview,
      download, and stream soft-deleted items in Bin.
- [x] **Populate timestamps in `GET /api/trash` (`trash/service.rs::get_trash_items`):**
    - Update `get_trash_items` SQL to select
      `ROUND(EXTRACT(EPOCH FROM sort_timestamp) * 1000)::BIGINT AS "sort_timestamp?"` and
      `ROUND(EXTRACT(EPOCH FROM (taken_at_local - (sort_timestamp AT TIME ZONE 'UTC'))) / 60.0)::INT AS "timezone_offset_minutes?"`
      (matching `camera/service.rs::get_camera_photos` and `album_store.rs::list_sorted_media_items`, and ordering by
      `sort_timestamp DESC, id DESC` for deterministic `FLAT` tie-breaking) so trashed items display accurate local
      capture timestamps in `ViewerTopBar` / `MediaInfoPanel` even offline or before `/item` resolves.
- [x] **Verification (7A):**
    - Add `test_integration` coverage for `GET /api/photos/{id}/item` and `/download` on soft-deleted owner items vs.
      non-owner shared-album collaborators, soft-deleted `PUT /item` & `POST /reprocess` rejection, `/api/trash`
      timestamps, and `/api/trash/restore` / `/api/trash/hard-delete`.
    - Regenerate `server/.sqlx/` (`./scripts/update_sqlx.ps1`) and run `just clippy` + `just test`.

---

### 7B: Android Network Contracts, Repositories & Restore Reconciliation

**Goal:** Wire Camera, Bin, and System Stats endpoints/repositories cleanly with `allowFileDeletion` gating,
`hardDelete` cache eviction, and Room hash re-linking on Bin restores.

- [x] **API contracts & DTOs (`PhotosApiService.kt`, `SystemStatsDto.kt`):**
    - Cameras: `@GET("api/camera")` (`Response<ListCameraResponse>`) and `@GET("api/camera/{make}/{model}")`
      (`Response<FullCameraPhotosResponse>`).
    - Bin: `@GET("api/trash")` (`Response<OrderedMediaResponse>`) and
      `@Headers("Content-Type: application/json") @HTTP(method = "DELETE", path = "api/trash/hard-delete", hasBody = true)`
      (`TrashBatchRequestDto` → `Response<Unit>`, matching `softDeleteMedia` since Retrofit's `@DELETE` forbids `@Body`).
    - System stats: `@GET("api/system/stats")` (`Response<SystemStatsDto>` with `allowFileDeletion: Boolean`,
      `allowFileModifications: Boolean`, `isIngesting: Boolean`, `mediaFolderAvailable: Boolean`, parsed with
      `ignoreUnknownKeys = true`).
- [x] **Extend `MediaMutationRepository` & `MediaDao`:**
    - Add `hardDelete(cloudIds: List<String>, onChunkConfirmed: suspend (List<String>) -> Unit = {}): Result<Unit>`
      (or return confirmed chunk IDs / chunk at `BinRepository` level in batches of `200`–`500`) to
      `MediaMutationRepository` / `MediaMutationRepositoryImpl` (reusing `trashBatch` and preserving HTTP `403` / `400`
      codes via `MutationException`). Because server `perma_delete_items` deletes per request without cross-chunk
      transactions, chunking with per-chunk confirmation ensures a failure on chunk 2+ (e.g., during `"Empty Bin"`)
      still evicts caches and removes items for already-confirmed chunks (matching `DeleteMediaUseCase.deleteFromServer`).
    - Add `getHashedLocalOnlyRows()` (`WHERE sync_status = 'LOCAL_ONLY' AND blake3_hash IS NOT NULL`) on `MediaDao` /
      `MediaRepository` for Bin restore re-linking.
- [x] **Implement `CameraRepository`:**
    - Fetch `GET /api/camera` and enrich non-blank `CameraInfo.thumbnailId` (`.takeIf { it.isNotBlank() }`) cover
      `hasThumbnails` / `localContentUri` from Room via `MediaRepository.getAllByCloudIds(...)` +
      `RemoteMediaHydrator.indexPreferredByCloudId` (collapsing duplicate `SYNCED` copies deterministically, and falling
      back to `hasThumbnails = false` → `/api/photos/{thumbnailId}/thumbnail?size=...` when absent from Room, because
      `CameraInfo` does not carry `has_thumbnails`).
    - Fetch `GET /api/camera/{make}/{model}` (guarding `!make.isBlank() && !model.isBlank()` so empty `@Path` segments
      cannot produce `//`), treating HTTP `404` on both initial load and refreshes as an empty item list (`0` items) so
      binning the last photo of a camera, restoring an emptied camera after process death, or opening a recently emptied
      camera from the Info panel degrades cleanly to an empty camera state instead of surfacing an error banner.
- [x] **Implement `BinRepository` (`GET /api/trash`, `GET /api/system/stats`, `restore`, `hardDelete`):**
    - Fetch `GET /api/trash` and `GET /api/system/stats`, exposing `allowFileDeletion: StateFlow<Boolean>` (defaulting
      conservatively to `false` until confirmed `true` so `"Empty Bin"` and `"Delete permanently"` never flash enabled
      when disabled or unreachable, updating reactively for process-death-restored `ViewerSource.Bin`, and resetting to
      `false` if `hardDelete` returns `403`).
    - Expose a `SharedFlow<Set<String>>` (e.g., `removedBinCloudIds`) emitted after confirmed `restore` and
      `hardDelete` chunks so `BinViewModel` stays synchronized across both `BinScreen` multi-select and single-item
      viewer actions without extra `ViewerHost` callback plumbing.
    - **On permanent delete (`DELETE /api/trash/hard-delete`):** Per confirmed chunk, evict deleted `cloudId`s from
      `MediaDetailsRepository`, `FullResFileStore`, and `ShareCache`, and emit them on `removedBinCloudIds`. Leave any
      `LOCAL_ONLY` (`autoBackupSuppressed = true`) phone copies the user kept via "Delete from Server" untouched in Room.
    - **On restore (`POST /api/trash/restore`, chunked per 500 IDs):**
        - **Hash re-linking *before* delta sync:** Unlike `DeleteMediaUseCase.undo()` (which retains an in-memory
          `revertedLinks` map), restoring later from Bin has no `revertedLinks`. Because `POST /api/trash/restore` has
          already committed `deleted = false` on the server, query `getHashedLocalOnlyRows()` (filtering out items where
          `mediaRefreshCoordinator.hasPendingOrActiveMutation(row.id)` is true), call chunked
          `POST /api/upload/check-hashes` (filtered to confirmed `restoredCloudIds`), run `PassTwoReconciler`, and call
          `uploadQueueStore.pruneOrphaned()` **before** `mediaRefreshCoordinator.syncNowAndAwait()` (matching
          `DeleteMediaUseCase.undo()`). This re-links previously-uploaded `LOCAL_ONLY` (`autoBackupSuppressed = true`)
          items with `> 24h` timestamp drift (e.g., screenshots without EXIF) directly to `SYNCED`
          (`autoBackupSuppressed = false`) while preserving their `local_<id>` row identity instead of creating a
          transient `CLOUD_ONLY` duplicate during sync (items with `blake3Hash == null` still re-link via Pass 1 within
          `±24h` or appear as `CLOUD_ONLY` otherwise).
        - Emit restored `cloudId`s on `removedBinCloudIds`, call
          `mediaRefreshCoordinator.invalidateCloudItems(restoredCloudIds)` (which evicts `MediaDetailsRepository` and
          emits `upserted` on `cloudItemsChanges` for any open `CameraDetailScreen`), then run best-effort
          `mediaRefreshCoordinator.syncNowAndAwait()` (falling back to `syncNow()` on error) and
          `albumRepository.refreshCachedAlbums()` so restored items reappear immediately in the timeline and cached
          albums. Wrap all post-`restore` reconciliation/sync/album steps in non-cancellation `try/catch` blocks so a
          transient failure after the server committed never leaves restored items in `BinScreen`.
- [x] **Session cleanup (`AppContainer.kt`):**
    - Clear any in-memory `CameraRepository` / `BinRepository` / `SystemStats` state (resetting `allowFileDeletion` to
      `false`) inside `DefaultAppContainer.clearSessionData()` on sign-out or 401 revocation.
- [x] **Verification (7B):**
    - JVM unit tests for `MediaMutationRepositoryImpl` (`hardDelete` chunking, per-chunk confirmation on partial
      failure, and `403`/`400` parsing), `CameraRepository` (Room enrichment via `indexPreferredByCloudId`, blank
      make/model & `thumbnailId` guards, and `404` empty refresh), and `BinRepository` (`allowFileDeletion`
      gating/`403` reset, `hardDelete` per-chunk cache eviction, and `restore` post-commit error isolation +
      `check-hashes` re-linking).

---

### 7C: Collections Tab, Cameras Overview & Camera Detail Screen

**Goal:** Wire Cameras and Bin into Collections, build `CamerasOverviewScreen` and `CameraDetailScreen`, and make the
Info sheet's camera card clickable.

- [x] **Navigation & `ViewerHost` wiring (`NavRoutes.kt`, `AuthenticatedSession.kt`):**
    - Add `@Serializable data object CamerasRoute`,
      `@Serializable data class CameraDetailRoute(val make: String, val model: String)`, and
      `@Serializable data object BinRoute` to `NavRoutes.kt`.
    - Register `CamerasRoute`, `CameraDetailRoute` (inside `ViewerHost` with `allowJumpToTimeline = true` and
      `CameraDetailViewModel`'s `RemoteTimelineProjectionSource`), and `BinRoute` (inside `ViewerHost` with
      `allowJumpToTimeline = false` and `BinViewModel`'s `RemoteTimelineProjectionSource`) in `AuthenticatedSession.kt`
      's `NavHost` (note `CameraDetailScreen` and `BinScreen` use standard background top bars rather than
      `AlbumDetailScreen`'s dark hero cover, so neither needs `skipStatusBarRestoreOnDispose`).
- [x] **Collections tab updates (`CollectionsTabContent.kt`, `MainScreen.kt`):**
    - Add **Cameras** (`CamerasRoute`) and **Bin** (`BinRoute`) navigation entries/cards under a dedicated Library /
      Utilities section **below** the `people_section` item (keeping it cleanly separated from Phase 8C's
      `people_section` replacement, using the existing tonal card styling).
- [x] **Cameras overview (`CamerasOverviewScreen`, `CamerasViewModel`):**
    - Reuse `CollectionOverviewComponents` (`Style_and_Layout.md §6.8`, matching `AlbumsOverviewScreen`): clean top bar
      + inline search (filtering by model or make), sort/direction dropdown (`Photo count`, `Brand`, `Model`, using
      `String.CASE_INSENSITIVE_ORDER` + deterministic tie-breakers; default `Photo count` descending), grid/list
      toggle, frameless 2-column `16.dp` grid cards / `64.dp` (`12.dp` radius) list rows, 1:1 cover thumbnail via
      `MediaImageRequests.previewModel` at server ladder heights (`480` grid / `240` list) with camera icon fallback,
      model title, `"$make • $formattedCount"` subtitle, pull-to-refresh, loading, offline/error retry, and empty /
      search-empty states.
- [x] **Camera detail (`CameraDetailScreen`, `CameraDetailViewModel`):**
    - Hydrate `GET /api/camera/{make}/{model}` through `RemoteMediaHydrator` (`TimelineGroupingMode.BY_MONTH`, sorting
      contiguously by `(yearMonth, sortTimestamp, id) DESC` since `camera/service.rs` orders only by
      `sort_timestamp DESC`) into a screen-owned
      `RemoteTimelineProjectionSource(groupingMode = BY_MONTH, linkLocalCopies = true, removeOnCloudDelete = true)`.
      Call `projectionSource.setItems(persistentListOf())` on `404` **and** on initial load failure when no items are
      loaded (preserving existing `Loaded` items on later refresh errors) so a process-death-restored
      `ViewerSource.Camera` never hangs in `Loading`.
    - Reuse `JustifiedMediaGrid` (`BY_MONTH`, pinning `onGridScaleChange = null` at `TimelineGridScale.JUSTIFIED_SMALL`
      matching `CameraView.vue`, and using `JustifiedMediaGrid`'s built-in `pullToRefreshState: PullToRefreshState`
      rather than wrapping with `PullToRefreshBox`), `rememberTimelineLazyListState()`,
      `scrollToMediaIfNeeded(..., leadingItemCount = 1)`, `PendingScrollSignal` handling,
      `BackHandler(enabled = isSelectionMode)`, `SelectionChrome` (`Share` via `shareProjections`, `Add to album`,
      `Bin`, `Delete from device`, `Back up` for local copies, and `onUndoAvailable`), and an overlay top bar with fixed
      top `contentPadding` (matching `DeviceFolderDetailScreen` so long-press drag-select never shifts tiles under the
      finger).
    - Pass a header card (`leadingContent`: camera icon container, model title, brand + item count matching
      `CameraView.vue`—retaining `make`/`model` from `CameraDetailRoute` even when `404` yields `0` items), empty state
      (`"No media found for this camera"`), and `ViewerSource.Camera(make, model)`.
    - Keep `RemoteTimelineProjectionSource` current across `Undo` and `DEVICE_ONLY` deletes:
        - Coalesce/debounce `GET /api/camera/{make}/{model}` refreshes when `mediaRefreshCoordinator.cloudItemsChanges`
          emits non-empty `upserted` (so `DeleteMediaUseCase.undo()`'s back-to-back `invalidateCloudItems` +
          `syncNowAndAwait()` do not trigger duplicate fetches, and items removed during soft-delete reappear after
          `Undo`).
        - Add a dedicated `localCopiesChanged` / `localCopiesRemoved` `Flow<Set<String>>` of `cloudId`s on
          `MediaRefreshCoordinator` emitted by `DeleteMediaUseCase.deleteFromDevice` when `SYNCED` rows transition to
          `CLOUD_ONLY` (or lose a local sibling), and observe it in `RemoteTimelineProjectionSource` to re-hydrate those
          `cloudId`s from Room without evicting `MediaDetailsRepository` or `FullResFileStore`—handling `DEVICE_ONLY`
          deletes from both `CameraDetailScreen` multi-select and `MediaViewerScreen(ViewerSource.Camera)`.
- [x] **Clickable camera header in Info panel (`MediaInfoFormat.kt`, `MediaInfoUiModel.kt`, `MediaDetailCards.kt`,
  `MediaInfoSections.kt`, `MediaInfoPanel.kt`, `MediaViewerPager.kt`, `MediaViewerScreen.kt`,
  `AuthenticatedSession.kt`):**
    - Add camera route normalization in `MediaInfoFormat` matching `MediaInfoPanel.vue` and `camera/service.rs`: trim
      `camera.make` and `camera.model`, strip trailing `Regex("""\s*\(.*\)$""")` from `camera.model.trim()`, require
      non-empty `normalizedMake` / `normalizedModel`, `normalizedMake != "--"`, `normalizedModel != "--"`, and
      `!normalizedMake.equals("unknown", ignoreCase = true)`, exposing `cameraRouteTarget: Pair<String, String>?` on
      `MediaInfoUiModel` inside `mediaInfoUiModel(...)` (since `cameraName` already combines make and model).
    - Plumb `onOpenCamera: ((make: String, model: String) -> Unit)?` through `ViewerHost` / `SessionMediaViewer` →
      `MediaViewerScreen` → `MediaViewerPager` (`MediaViewerPageContent` & `InlineMediaInfoPanelLayout`) →
      `MediaInfoPanel` → `MediaDetailsSection` → `CameraHeaderCard` (adding a subtle trailing chevron/tap affordance),
      enabled only when `isOwned && item.cloudId != null && isOnline && model.cameraRouteTarget != null &&
      onOpenCamera != null` (disabled in `ViewerSource.Bin`, unowned shared-album items, `LOCAL_ONLY`, and offline).
    - In `AuthenticatedSession.kt`, implement `openCameraFromViewer(sourceEntryId, make, model)` mirroring
      `openAlbumFromViewer`: if the top back-stack entry is already `CameraDetailRoute` for the same camera
      (`route.make.trim().equals(make.trim(), ignoreCase = true)` and
      `route.model.trim().equals(model.trim(), ignoreCase = true)`), dismiss the viewer instead of pushing a duplicate
      route; otherwise call `viewerStack.suspendForPush(sourceEntryId)` and navigate to `CameraDetailRoute(make, model)`.
- [x] **Verification (7C):**
    - JVM unit tests for camera make/model normalization (`"Pixel 8 Pro (USA)"` → `"Pixel 8 Pro"`, `"--"` / `"unknown"`
      excluded, `MediaInfoUiModel.cameraRouteTarget`), `CamerasViewModel` sorting, `RemoteTimelineProjectionSource`
      `localCopiesRemoved` re-hydration (preserving `MediaDetailsRepository`), and `CameraDetailViewModel` (`404` and
      initial network error → `Loaded(emptyList())` and coalesced `upserted` refresh).

---

### 7D: Bin Screen & Bin-Mode Media Viewer (`ViewerSource.Bin`)

**Goal:** Build `BinScreen` and gate `MediaViewerScreen` under `ViewerSource.Bin` so trashed photos and videos can be
inspected, restored, or permanently deleted without exposing library mutations.

- [ ] **Bin screen (`BinScreen`, `BinViewModel`):**
    - Hydrate `GET /api/trash` through `RemoteMediaHydrator` into a screen-owned
      `RemoteTimelineProjectionSource(groupingMode = TimelineGroupingMode.FLAT, linkLocalCopies = false, removeOnCloudDelete = false)`
      so trashed items render in server `sort_timestamp DESC` order as `"cloud_${id}"` `CLOUD_ONLY` projections (never
      binding to stale `SYNCED` rows or reacting to unrelated timeline deletes). Set
      `projectionSource.setItems(persistentListOf())` on initial empty/error load (keeping prior items on subsequent
      refresh failures) so restored `ViewerSource.Bin` never hangs in `Loading`.
    - Reuse `JustifiedMediaGrid` (`TimelineGroupingMode.FLAT`, `showDatePill = false`, `onGridScaleChange = null` pinned
      to `TimelineGridScale.JUSTIFIED_SMALL`, built-in `PullToRefreshState`, and thumb-only `TimelineScrubber` with
      `isScrubbing` gating), `rememberTimelineLazyListState()`, and an overlay top bar with fixed top `contentPadding`
      (constant when toggling selection mode). Match `scrollToMediaIfNeeded(..., leadingItemCount = ...)` to
      `leadingContent != null` (`leadingItemCount = 1` if `"Bin"` + item count + `"Empty Bin"` sits in a `leadingContent`
      header card, or `0` if placed in the overlay `TopAppBar` with `leadingContent = null`—noting `JustifiedMediaGrid`
      hides `leadingContent` while `isLoading == true` and keeps it mounted once loaded).
    - Render header (`"Bin"` + item count), empty state (`"Bin is empty"`), and an **"Empty Bin"** action button (shown
      only when `items.isNotEmpty() && allowFileDeletion && isOnline`, matching `BinView.vue`).
    - **Bin multi-select (`SelectionChrome` Bin mode / `BinSelectionChrome`):** Make `SelectionTopChrome` and
      `SelectionAction` `internal` in `SelectionChrome.kt` (or add a Bin mode to `SelectionChrome`) to reuse the top
      chrome (`×` + count + `Select all` / `Clear selection`) and peek-height bottom sheet surface
      (`SelectionBottomSheetPeekHeight + navBottom` matching `contentPadding.bottom`, without the expand drag gesture or
      drag handle, adding `~12.dp` top padding so action buttons don't sit flush against the top edge, since
      `AlbumPickerStrip` is hidden), exposing **Restore** (`enabled = isOnline && !isBusy`) and—when
      `allowFileDeletion == true`—**Delete permanently** (`enabled = isOnline && !isBusy`) while hiding `Share`,
      `Add to album`, `Bin`, `Back up`, `Delete from device`, and `AlbumPickerStrip`.
    - **Destructive confirmation dialog:** Shared by **"Empty Bin"**, multi-select **"Delete permanently"**, and viewer
      **"Delete permanently"**—explicitly warn that permanent deletion deletes original files from server storage and
      cannot be undone, guard against duplicate submits and set
      `DialogProperties(dismissOnBackPress = !isBusy, dismissOnClickOutside = !isBusy)` while in flight, and surface
      `403` (also updating `allowFileDeletion` to `false`) / `400` / network errors cleanly.
- [ ] **Bin-mode Media Viewer (`ViewerSource.Bin`, `AppContainer.kt`, `AuthenticatedSession.kt`, `MediaViewerScreen`,
  `MediaViewerPager`, `MediaViewerViewModel`, `ViewerChromeOverlay`, `ViewerTopBar`, `ViewerBottomBar`,
  `MediaInfoSections`, `MediaInfoPanel`):**
    - Pass `isBinMode = (source == ViewerSource.Bin)` and observe `BinRepository.allowFileDeletion` into
      `MediaViewerUiState.allowPermanentDelete` (injected optionally on `MediaViewerViewModel`, defaulting to `null` so
      existing tests compile) and `MediaViewerScreen`:
        - **Bottom floating bar (`ViewerBottomBar`):** Render **Restore** (`enabled = isOnline && !isMutating`) and
          (when `allowPermanentDelete`) **Delete permanently** (`enabled = isOnline && !isMutating`, opening the shared
          permanent-delete confirmation dialog rather than `DeleteMediaSheet`); hide `Share`, `Add to`, regular
          soft-delete `Bin`, and `LocalOverwriteRetryPill`.
        - **Top bar & overflow menu (`ViewerTopBar`):** Keep **Back**, non-clickable date/time pill
          (`canJumpToTimeline = false`), **About**, and video **Playback speed** / **Loop video**; hide **`Copy`**,
          **`Rotate`**, **`Reprocess`**, **`Back up`**, and **`Set as wallpaper`** (and future
          **`Find similar images`**) when `isBinMode == true`.
        - **Inline Info panel (`MediaViewerPager.kt`, `MediaInfoSections.kt`, `MediaInfoPanel.kt`,
          `MediaInfoUiModel.kt`):** Gate `canEditDateTime`, `canEditTimezone`, `canEditCaption`, and
          `onOpenCamera = null` in `MediaViewerPager.MediaViewerPageContent` when `uiState.isBinMode == true`, plumb
          `isBinMode` into `MediaInfoPanel` / `mediaInfoUiModel` / `MediaDetailsSection` to hide `SyncStatusCard`
          (updating `hasDetailsSection`) or render a Bin-specific status card instead of *"Backed up · Cloud only"*,
          and hide album chips (server returns `[]`), keeping EXIF metrics, camera/lens labels, filename copy, weather,
          location (`"Open in Maps"`), and capture date/time read-only.
        - **Single-item Restore & Delete permanently in viewer:** Add `restoreActiveItem()` and
          `hardDeleteActiveItem()` on `MediaViewerViewModel` guarded by `mutatingIds` (preventing concurrent taps while
          in flight). `BinRepository` emits removed `cloudId`s on `removedBinCloudIds` so `BinViewModel`'s
          `RemoteTimelineProjectionSource` drops the item immediately and
          `MediaViewerViewModel.observeProjectionUpdates()` advances cleanly to the adjacent item or triggers
          `isActiveItemMissing` to auto-dismiss back to `BinScreen` when the last item is removed. Surface outcomes
          via `Toast` (matching `MediaViewerScreen.deleteActiveItem`) or `BinRoute`'s `onShowMessage`
          (`SnackbarHostState`), never a viewer-local `SnackbarHostState` that unmounts when the last item closes the
          viewer.
- [ ] **Verification (7D):**
    - JVM unit tests for `BinViewModel` (`allowFileDeletion = false` hiding `Empty Bin` / `Delete permanently`,
      `restoreSelection`, `hardDeleteSelection`, `emptyBin`, projection updates, initial error → `Loaded(emptyList())`)
      and `MediaViewerViewModel` (`isBinMode` / `allowJumpToTimeline = false`, `mutatingIds` duplicate-submit guard on
      restore/hard-delete, capability gating, `SyncStatusCard` Bin-mode gating, and pager auto-advance/dismiss when Bin
      empties).
    - Run `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests,
      debug/release/benchmark builds).
    - On-device check:
        - Collections → Cameras: verify sorting, `BY_MONTH` detail grid, `ViewerSource.Camera` + `Jump to Timeline`,
          tapping camera header in Info sheet → `CameraDetailRoute` + predictive back to suspended viewer (and tapping
          same camera dismisses without duplicate route), `DEVICE_ONLY` deletion from both grid and viewer, and binning
          the last photo of a camera cleanly shows the empty state.
        - Collections → Bin: verify `allowFileDeletion` `true` vs. `false`, viewing trashed photos & videos + `/item`
          Info panel with read-only gating, single & batch Restore (verifying immediate timeline + album reappearance,
          last-item auto-dismiss feedback, and hash re-linking for items with >24h drift), and single & batch Delete
          permanently + Empty Bin confirmation.
