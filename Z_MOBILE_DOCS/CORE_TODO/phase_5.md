## Phase 5: Albums

A,B,C Done

*(Search, Map, People, Camera, Explore grids, and cross-server album invites (`generate_invite` / `check_invite` /
`accept_invite`) are deferred past Phase 5. Same-server collaborator management is included.)*

### 5A: Shared Proto (`common.proto`) & Backend Timestamp Enrichment

* /photos/geo has a params.include_timestamps param now. for whether to include timestamps in the proto response.
    * web doesnt need it, mobile does

* **Consolidate album & item protos into `common.proto`:**
    * Move `SimpleTimelineItem`, `FullAlbumMediaResponse`, `OrderedMediaResponse`, `CollaboratorSummary`, and
      `AlbumInfo` from `web.proto` into `server/crates/libs/common_types/proto/common.proto` (adding
      `import "common.proto";` in `web.proto`, plus `option java_package = "dev.ruurd.photos.core.network.proto";` and
      `option java_multiple_files = true;` in `common.proto`, and verifying `common_types/build.rs` compiles
      `common.proto`)
      so Android compiles album protos without pulling in Phase 6 messages (`SearchResponse`, `MapPhotosResponse`,
      `PersonInfo`, `CameraInfo`, `VisitedLocation`).
    * Keep `web/src/proto/` and `android/app/src/main/proto/` in sync, run `npm run proto:gen` in `web/`, and update
      `web/src/**` TypeScript imports from `generated/web` to `generated/common` (since `web/**` is touched, also
      commit a fresh `web/tests/perf/results/*.json` file for CI's `perf-gate.yml`).
* **Extend `SimpleTimelineItem`:**
    * Add `optional int64 sort_timestamp = 6;` and `optional sint32 timezone_offset_minutes = 7;`.
    * Populate both fields in `AlbumStore::list_sorted_media_items` (and update all other `SimpleTimelineItem` queries
      and struct literals across `common_services` so the workspace compiles): convert `mi.sort_timestamp` (
      `TIMESTAMPTZ`)
      to **epoch milliseconds** via `ROUND(EXTRACT(EPOCH FROM mi.sort_timestamp) * 1000)::BIGINT` (matching
      `timeline/sync.rs`) and derive `timezone_offset_minutes` via
      `ROUND(EXTRACT(EPOCH FROM (mi.taken_at_local - (mi.sort_timestamp AT TIME ZONE 'UTC'))) / 60.0)::INT` so
      `timezone_offset_minutes` is always present even when `timezone_offset_seconds` is `NULL`.
    * This lets shared/collaborator/public albums—whose photos may belong to other users (`mi.user_id != current_user`)
      and therefore do not exist in Room's `media_item` table—support month grouping, date scrubbing, and the viewer
      top bar offline and without extra `/api/photos/{id}/item` round-trips.
* **Verify backend contracts, permissions & offline SQLx cache:**
    * **Private shared-album media authorization:** Audit `/api/photos/{cloudId}/item`,
      `/api/photos/{cloudId}/download`,
      `/api/photos/{cloudId}/video`, and `/api/photos/{cloudId}/thumbnail` (`has_thumbnails == false`)—as well as
      `user/service.rs::update_user_profile`'s avatar accessibility query (`a.is_public = true OR mi.user_id = $2`)—so
      collaborators (`Owner`, `Contributor`, `Viewer`) on private shared albums (`is_public = false`) can view details,
      full-res zoom, original videos, and share/copy unowned items cleanly.
    * **Owner vs. Contributor authorization:** On the server, `PUT /api/album/{id}` (`name`, `description`,
      `thumbnailId`,
      `isPublic`), `DELETE /api/album/{id}`, and `POST /api/album/{id}/collaborators` require `AlbumRole::Owner`
      (`is_album_owner`). `Contributor` (`can_edit_album`) can only add/remove items and reorder (`PUT /media/reorder`).
      `DELETE /api/album/{id}/collaborators/{collaboratorId}` accepts either the album owner or self-removal (leaving a
      shared album), keyed by `CollaboratorSummary.id` (**not** `userId`). Note `PUT /api/album/{id}` validates
      `UpdateField::Value(thumbnail_id)` via `AlbumStore::has_media_item` and returns `400 Bad Request` if that item is
      not in `album_media_item`, so the Android cover picker must only allow items already present on the server album
      (not `LOCAL_ONLY` / pending additions). Also note `create_album` on the server does not reject blank/whitespace
      `name`, so validate `name.trim().isNotEmpty()` on Android.
    * **Serialization, query & trigger quirks:**
        * `AlbumSort` (`DateAsc`, `DateDesc`, `AddedAsc`, `AddedDesc`, `None`) and `AddCollaboratorRequest.role`
          (`Contributor`, `Viewer`) serialize as PascalCase, whereas `CollaboratorSummary.role` from
          `FullAlbumMediaResponse` is lowercase (`"owner"`, `"contributor"`, `"viewer"`).
        * `GetSortedAlbumItemsRequest` uses `#[serde(rename_all = "camelCase")]`, so the query parameter on
          `GET /api/album/{albumId}/media/sorted` is **`sortMode`** (`?sortMode=DateAsc`), not `sort_mode`. Note that
          `reorder_media_items` clears ranks and ignores `media_item_ids` whenever `sort_mode != AlbumSort::None`, so
          switching to `DateAsc`/`DateDesc`/`AddedAsc`/`AddedDesc` can pass `mediaItemIds = emptyList()` directly to
          `PUT /media/reorder` and refresh `GET /api/album/{id}` (only `AlbumSort.None` requires all server `cloudId`s
          in
          order).
        * `FullAlbumMediaResponse.album.first_date` / `last_date` format via Rust `DateTime::to_string()`
          (`"YYYY-MM-DD HH:MM:SS UTC"`), whereas `created_at` and `GET /api/album` JSON use RFC3339.
        * Adding/removing/reordering album items updates `media_count` and earliest/latest timestamps via triggers
          without
          bumping `album.updated_at`, so always refresh `GET /api/album/{id}` on album open rather than gating on
          `updated_at`.
        * `remove_media_from_album` only picks a replacement `thumbnail_id` when `album.media_count > 0`, leaving a
          stale
          `thumbnail_id` pointing at the last removed photo when an album is emptied (`media_count == 0`), and
          `update_album_stats_on_media_item_soft_delete_stmt` does not clear `album.thumbnail_id` when a cover photo is
          soft-deleted (`deleted = true`) while `media_count > 0`. Treat `mediaCount == 0` on Android as having no
          server
          cover (falling back to pending items or the empty cover) and ensure cover `AsyncImage` views degrade
          gracefully
          to the empty/placeholder cover on HTTP 404.
        * None of `Album`, `AlbumInfo`, or `MediaItemAlbumRefDto` carries `hasThumbnails` for `thumbnailId`; verify
          `/api/photos/{id}/thumbnail?size=...` in `photos/handlers.rs` and resolve `hasThumbnails` (plus
          `localContentUri`)
          from cached `media_item` / `album_media_item` rows when present (falling back to
          `/api/photos/{thumbnailId}/thumbnail?size=...` when unknown).
    * **Viewer-role & public URL checks:** `AlbumStore::list_with_count_by_user_id` already `LEFT JOIN`s
      `album_collaborator ac` for `user_id = $1`, while `add_media_to_album` returns `404 NotFound` (not `403`) for
      `Viewer`s. Return `user_role` on `GET /api/album` via a `UserAlbum` wrapper with
      `#[serde(rename_all = "camelCase")]`
      and `#[serde(flatten)] album: Album` + `user_role: Option<AlbumRole>` (selecting
      `COALESCE(ac.role, CASE WHEN a.owner_id = $1 THEN 'owner'::album_role END)` in `list_with_count_by_user_id` and
      keeping `Album` and `AlbumStore::find_by_id` untouched) so `AlbumPickerBottomSheet` knows `Viewer`-only albums
      before they are opened, and verify the exact public album web route in `web/src/scripts/plugins/router.ts` before
      constructing share links on Android.
    * Regenerate `server/.sqlx/` (`./scripts/update_sqlx.ps1`) before opening the MR, and verify with `just clippy`,
      `just test`, and web `npm run build`.

### 5B: Room Schema (`AppDatabase` v6), Album API, Repository & Pending Local Additions

* **Room Tables & `MIGRATION_5_6` (`AppDatabase.VERSION = 6`):**
    * `AlbumEntity` (`album` table): `id`, `ownerId`, `name`, `description`, `thumbnailId`, `isPublic`, `sortMode`,
      `mediaCount`, `earliestTimestampMs`, `latestTimestampMs`, `createdAt`, `updatedAt`, plus `userRole`.
    * `AlbumMediaItemEntity` (`album_media_item` table): composite PK `(albumId, cloudId)`, indices on
      `(albumId, position)` and `cloudId`, `position: Int` (preserving server sort/manual order), and cached
      `SimpleTimelineItem` fields (`ratio`, `isVideo`, `durationMs`, `hasThumbnails`, `sortTimestamp`,
      `timezoneOffsetMinutes`) so cached albums work offline even for unowned items.
    * `PendingAlbumAdditionEntity` (`pending_album_addition` table): composite PK `(mediaId, albumId)` + `createdAtMs`,
      indexed on `albumId`, with `ON DELETE CASCADE` on `album(id)` so deleted albums drop their pending additions. Do
      **not** add an `ON DELETE CASCADE` foreign key to `media_item(id)` (because `PassTwoReconciler` deletes
      `local_<id>`
      before upserting `cloud_<cloudId>`); prune deleted local items via `pruneOrphaned()` instead.
    * Export `6.json` under `app/schemas/` (`exportSchema = true`) matching KSP-generated `AppDatabase_Impl` DDL.
    * Update `DefaultAppContainer.clearSessionData()` to await `pendingAlbumFlusher.awaitIdle()` and clear all album
      tables (`album`, `album_media_item`, `pending_album_addition`) on sign-out / 401 token revocation.
* **Album & Collaborator API (`PhotosApiService`, `AlbumDtos.kt`, `AlbumRepository`):**
    * Wire `GET /api/album` (with `AlbumSortField` & `SortDirection`), `POST /api/album`, `GET /api/album/{albumId}`
      (`Protobuf<FullAlbumMediaResponse>`), `PUT /api/album/{albumId}` (reusing `PatchField<String>` for `description`
      and `thumbnailId` so partial edits never wipe unrelated fields), `DELETE /api/album/{albumId}`,
      `POST /api/album/{albumId}/media`, `DELETE /api/album/{albumId}/media/{mediaItemIds}` (chunked to keep path
      lengths bounded), `GET /api/album/{albumId}/media/sorted` (`@Query("sortMode")`), and
      `PUT /api/album/{albumId}/media/reorder`.
    * Reconcile deleted/removed albums on `GET /api/album` sync: diff returned album IDs against Room's `album` table
      and
      delete any albums no longer returned by the server (alongside their `album_media_item` and
      `pending_album_addition`
      rows).
    * In `AlbumDao`'s album summary/list queries, `LEFT JOIN` `album.thumbnail_id` against `media_item` and
      `album_media_item` so cached covers resolve `hasThumbnails` and `localContentUri` automatically.
    * Wire same-server collaborator endpoints: `GET /api/user` (`SmallUserDto`: `id`, `name`, `avatarId`),
      `POST /api/album/{albumId}/collaborators` (`AddCollaboratorRequestDto(userId, role)` returning
      `AlbumCollaboratorDto`), and `DELETE /api/album/{albumId}/collaborators/{collaboratorId}` (keyed on
      `CollaboratorSummary.id`).
    * **Reactive hydration without duplicate local copies (plus optimistic pending items):** Back `AlbumRepository`'s
      album-media stream with a reactive Room `@Query` `Flow` joining `album_media_item` (`ORDER BY position ASC`) and
      `pending_album_addition` against `media_item` (rather than a one-shot `getAllByCloudIds` lookup per
      `album_media_item` change) so updates that only touch `media_item` (`hasThumbnails`, `EditMediaDateTimeUseCase`,
      Pass-1 linking, local deletion) immediately re-emit `AlbumDetailScreen` and `AlbumProjectionSource`. Select at
      most **one** canonical `MediaEntity` per `cloudId` using a SQLite window-function CTE
      (
      `ROW_NUMBER() OVER (PARTITION BY cloud_id ORDER BY (sync_status = 'SYNCED') DESC, (local_content_uri IS NOT NULL) DESC, id ASC)`)
      so duplicate `SYNCED` local copies sharing a `cloud_id` collapse deterministically while preferring local playback
      and full-res zoom, and fall back to an ephemeral `TimelineMediaProjection(id = "cloud_${item.cloudId}", cloudId =
    item.cloudId, syncStatus = SyncStatus.CLOUD_ONLY, ...)` for unowned shared-album items. Union
      `pending_album_addition` rows for that `albumId` (deduplicated by `cloudId`/`mediaId` so a flushing item never
      renders twice):
        * When `sortMode` is `DateAsc` or `DateDesc` (`BY_MONTH`), sort **all** hydrated items (server + pending) by
          `(yearMonth, sortTimestamp, id)` (ascending for `DateAsc`, descending for `DateDesc`). Because the server
          sorts
          by UTC `mi.sort_timestamp` rather than `year_month`, cross-timezone photos around month boundaries would
          otherwise
          split a month header and crash `LazyColumn` with duplicate `"header_$yearMonth"` keys in
          `CalculateTimelineLayoutUseCase`.
        * When `FLAT`, place optimistic pending items at the **start** for `AddedDesc` and at the **end** for `AddedAsc`
          and `None` (matching `AlbumStore::add_media_items` appending `MAX(rank) + ...`).
    * **Adding `LOCAL_ONLY` items to albums (Google Photos behavior):**
        * Items with an existing `cloudId` are added immediately via `POST /api/album/{albumId}/media`.
        * `LOCAL_ONLY` items are inserted into `pending_album_addition` and passed to
          `EnqueueBackupUseCase.enqueueManual(localIds)` (leaving the folder's `backupEnabled` setting untouched). When
          creating a brand-new album with only `LOCAL_ONLY` items, create the album with `mediaItemIds = emptyList()`
          first, then record `pending_album_addition` rows against the returned `albumId` (the server's
          `add_media_to_album` automatically picks a representative cover once the first upload is added).
        * Update `PassTwoReconciler` so merging `local_<id>` → `cloud_<cloudId>` inside its `@Transaction` also
          reassigns
          `pending_album_addition.media_id` **before** `deleteById(local.id)` using conflict-safe insert/delete (
          handling
          PK collisions). Likewise, prune orphaned `pending_album_addition` rows alongside `upload_queue` in
          `ScanLocalMediaUseCase` (`LocalMediaReconciler.removeLocalFile`) and `DeleteMediaUseCase` (`cleanup`), and
          reassign `pending_album_addition.media_id` before deleting a `SYNCED` duplicate sibling in
          `applyDeviceDeletion`
          when another copy/cloud row survives.
        * Implement `PendingAlbumFlusher` (serialized with a `Mutex`, checking `sessionManager.isSessionActive` around
          network calls, running after `SyncTimelineUseCase` commits—covering Pass-1 links that keep `local_<id>` as
          well
          as Pass 2—after `UploadQueueRunner` Pass-2 dedup, and when connectivity returns): batch newly-reconciled
          `cloudId`s per `albumId` into `POST /api/album/{albumId}/media`, delete flushed rows by `(albumId, cloudId)` (
          or
          under the flusher mutex) so concurrent `PassTwoReconciler` `media_id` reassignments mid-`POST` never orphan
          rows,
          and drop rows on non-retryable `404`/`403` when the album was deleted or permissions were revoked; refresh the
          album, and evict affected `cloudId`s from `MediaDetailsRepository` via
          `mediaRefreshCoordinator.invalidateCloudItems` (alongside `POST`/`DELETE /api/album/{id}/media`). Catch
          non-cancellation network/HTTP errors inside `PendingAlbumFlusher.flush()` (or run asynchronously on
          `appScope`)
          so an album flush failure never marks `SyncTimelineUseCase` failed (`SyncState.ERROR`) or aborts
          `UploadQueueRunner`'s post-upload reconciliation loop. Also coordinate `"Remove from album"` on pending items
          with
          the flusher mutex so an in-flight `POST` cannot re-add a just-removed item.
    * **Viewer integration (`AlbumProjectionSource`, `ViewerSource.Album`, ownership & cross-feature sync):**
        * Implement `AlbumProjectionSource(albumId, ...)` implementing `TimelineProjectionSource` (scoped with
          `SharingStarted.WhileSubscribed(5_000)` like `DeviceFolderProjectionSource`) and wire `ViewerSource.Album` in
          `AppContainer.projectionSourceFor()`.
        * Ensure `MediaViewerViewModel` handles `AlbumProjectionSource`'s `Loading` → `Loaded` transition cleanly when
          `mediaRepository.getById(initialMediaId)` returns `null` for an unowned album item (do not trip
          `isActiveItemMissing` while `isProjectionLoading` is true), and let `ViewerMetadataLoader.readLocalInfo` fall
          back to `item.sortTimestamp` / `item.durationMs` when `mediaRepository.getById(item.id)` is `null` offline.
        * Track owned vs. unowned item IDs without breaking existing `MediaDao` queries (`getTimelineStage1`,
          `getTimelineStage2`, `getTimelineByBucket`): either select `1 AS is_owned` in those `MediaDao` queries if
          adding `isOwned` to `TimelineMediaProjection`, or expose `unownedMediaIds: StateFlow<Set<String>>` on
          `TimelineProjectionSource` / `AlbumProjectionSource`. Pass ownership into:
            * `MediaMutationPolicy` (`isOwned: Boolean = true` on `canRotate`, `isReprocessVisible`, `canEditDateTime`,
              `canEditTimezone`),
            * `MediaViewerViewModel` / `MediaViewerScreen` (`deleteSummary` only sets `hasCloud = true` when owned), and
            * `SelectionSummary` (`hasOwnedCloud: Boolean`, defaulting to `hasCloud` on timeline/device folders) so
              `SelectionChrome` hides **Bin** on unowned-only selections while keeping `Share`, `Copy`, `About`,
              `Add to`,
              and `Remove from album` (for `Owner`/`Contributor`) working.
        * Update `album_media_item` (and matching `album.thumbnailId`) inside the **same** Room `@Transaction` as
          `media_item` when `RotateMediaUseCase` swaps `oldCloudId` → `newCloudId` or `DeleteMediaUseCase` bins library
          items (also decrementing/clamping `album.mediaCount` or triggering an album refresh) so
          `AlbumProjectionSource`
          never breaks viewer anchoring or displays stale IDs/counts. Also trigger an album refresh in
          `DeleteMediaUseCase.undo()` (`POST /api/trash/restore`) so restored items reappear in cached/open albums.
* **Verification (5B):**
    * JVM unit tests for `PatchField` album updates, `AlbumSort` / `AddCollaboratorRequest` / `UserAlbum` serialization,
      `AlbumRepository` reactive hydration, `BY_MONTH` cross-timezone sorting, duplicate-copy collapsing (`ROW_NUMBER()`
      CTE), deleted-album sync pruning, `PendingAlbumAddition` creation/reassignment/flushing (including `404`/`403`
      cleanup, concurrent remove, and error isolation), `SelectionSummary.hasOwnedCloud` / `MediaMutationPolicy.isOwned`
      guards, `RotateMediaUseCase`/`DeleteMediaUseCase` album sync (plus `undo` refresh), and `AlbumProjectionSource`.

### 5C: Collections Tab, `AlbumsScreen`, `AlbumDetailScreen` & Same-Server Collaborators

* **Collections Tab (`CollectionsTabContent.kt`) & `AlbumsOverviewScreen` (`AlbumsRoute`):**
    * Add `AlbumsRoute` to `NavRoutes.kt` and `AuthenticatedSession.kt` (alongside `DeviceFoldersRoute` and
      `AlbumDetailRoute`).
    * Replace the `"Albums"` placeholder in `CollectionsTabContent.kt` with a horizontal `LazyRow` carousel of album
      cards
      (`"View all"` → `AlbumsRoute`, plus a `"New"` / `+` create-album button), matching `"On this device"` and keeping
      `"People and pets"` below until Phase 6.
    * Build `AlbumsOverviewScreen` (`AlbumsRoute`): source of truth for `CollectionOverviewComponents`
      (`Style_and_Layout.md §6.8`) — frameless 2-column grid (`16.dp` cover radius) / `64.dp` list toggle, inline
      search, filter pills (`All`, `Shared with me`, `My albums`), sort/direction dropdown (`UpdatedAt`, `LatestPhoto`,
      `Name`), cover thumbnail (`480`/`240` ladder heights, with fallback to first pending item if
      `thumbnailId == null` or `mediaCount == 0` or on image load error), title, formatted item count, shared/public
      indicator, and `"New album"` action.
* **`AlbumDetailScreen` (`AlbumDetailRoute(albumId)`):**
    * Reuse `JustifiedMediaGrid` + `rememberTimelineLazyListState()` +
      `scrollToMediaIfNeeded(..., leadingItemCount = 1)`
        + Phase 4B's `MediaSelectionController` & `SelectionChrome` + an overlay top bar with fixed top `contentPadding`
          (matching `DeviceFolderDetailScreen` so long-press selection never shifts tiles under the finger).
    * Pass the album header (`AlbumDetailHeader`: title, optional description, item count & date range, collaborator
      avatars/chips opening the collaborator sheet, public share badge, sort mode selector) as `leadingContent` (stays
      mounted during `isSyncing`).
    * Map `album.sortMode` to `TimelineGroupingMode`: `BY_MONTH` for `DateAsc`/`DateDesc`, and `FLAT` (single continuous
      rounded block + thumb-only scrubber) for `AddedAsc`/`AddedDesc`/`None`.
    * Preserve offline cached album items when `GET /api/album/{albumId}` fails due to missing/unreachable network
      (showing subtle offline feedback without clearing Room rows), and only delete the local `AlbumEntity` and pop back
      when the server returns `404` or `403`.
    * Fix `AuthenticatedSession.kt` so `ViewerSource.Album(albumId)` routes `pendingAlbumScrollMediaId` and
      `hiddenMediaId` to `AlbumDetailScreen` instead of scrolling `TimelineScreen`.
    * **Owner-only controls:** edit title/description (validating non-blank name), change cover photo (`thumbnailId`
      restricted to server-backed items already in the album), toggle `isPublic` + copy share link, manage
      collaborators,
      and delete album (`Owner` only, confirming library media stays intact).
    * **Owner & Contributor controls:** add items, **"Remove from album"** in selection mode (distinct from **"Bin"**—
      removing either server `cloudId`s or `pending_album_addition` rows, while `SelectionChrome` hides **Bin** when
      `summary.hasOwnedCloud == false` and `DeleteMediaSheet` warns that unowned items stay untouched on mixed
      selections), switch sort mode (`PUT /media/reorder` with `emptyList()` for sorted modes + `GET /api/album/{id}`
      refresh), and manual reorder (`AlbumSort.None`) via a dedicated uniform reorder mode/grid (e.g. a
      `LazyVerticalGrid` of square tiles like web's `SimpleTimeline` / `ReorderGridItem`, suppressing `SelectionChrome`
      with `BackHandler(enabled = isReordering)` and excluding un-uploaded `pending_album_addition` items from the
      reordered `cloudId` list submitted to `PUT /media/reorder`) rather than dragging inside variable-height
      `TimelineRowUiItem` rows; refresh `GET /api/album/{albumId}` after reorder/sort saves so concurrent collaborator
      additions aren't missed.
    * **Same-server collaborator management (`CollaboratorSheet`):**
        * View all collaborators (`CollaboratorSummary` list with owner badge and roles).
        * **Owner:** tap **"Add people"** → fetch `GET /api/user` (`SmallUserDto`), filter out existing collaborators,
          pick
          a server user + role (`Contributor` = *"Can add & remove items"* or `Viewer` = *"View only"*), and call
          `POST /api/album/{albumId}/collaborators`; also change an existing collaborator's role or remove them via
          `DELETE /api/album/{albumId}/collaborators/{collaborator.id}` (using `CollaboratorSummary.id`).
        * **Non-owner (`Contributor` / `Viewer`):** **"Leave album"** action calling
          `DELETE /api/album/{albumId}/collaborators/{selfCollaboratorId}`, clearing the album from Room, and popping
          back.

### 5D: Shared `AlbumPickerBottomSheet`, Multi-Select & Viewer Integration

* **Shared `AlbumPickerBottomSheet`:**
    * Search input (`Search all albums`), filter chips (`All`, `My albums`, `Shared with me` via `ownerId`), inline
      `New album` creation row/dialog (validating `name.trim().isNotEmpty()`), and scrollable list of editable albums
      (`Owner` or `Contributor`, excluding `Viewer`-only albums; displaying thumbnails, item counts, and visual state
      when an item is already in an album). Require online connectivity to create/pick albums, while allowing
      `LOCAL_ONLY` items in the selection to be backed up and added asynchronously.
* **Multi-Select Integration (`SelectionChrome` across Timeline, Device Folders & Albums):**
    * Replace Phase 4's `"Add to album"` action button placeholder and `AlbumPlaceholderSection()` (`"View all"` +
      placeholder boxes) with real editable albums + `AlbumPickerBottomSheet`.
    * Show clear snackbar feedback when `LOCAL_ONLY` items trigger auto-backup (`"Added to album (backing up N local
    items)"`).
* **Viewer Integration (`MediaViewerScreen`, `ViewerBottomBar`, `MediaInfoPanel`):**
    * Enable **`Add to`** in `ViewerBottomBar.kt` (gated on `isOnline && activeDetails?.isMissing != true`) to open
      `AlbumPickerBottomSheet` for `activeItem` (handling `LOCAL_ONLY` via `PendingAlbumAdditionEntity` +
      `enqueueManual`, and allowing unowned shared-album items to be added when online).
    * Extend `AlbumRef` with `thumbnailId` and `mediaCount` (already parsed by `MediaItemAlbumRefDto` in
      `MediaItemDtos.kt`)
      so `MediaInfoPanel` (`MediaAlbumPreviewRow`) renders album cover thumbnails (using cached `hasThumbnails` /
      `localContentUri` or the `/api/photos/{thumbnailId}/thumbnail?size=...` fallback) and item counts, and wire row
      taps
      to cleanly dismiss the viewer overlay (`viewerLaunch = null`, `pendingFolderScrollMediaId = null`,
      `pendingAlbumScrollMediaId = null`, `clearViewerStore()`, letting `ViewerSystemBarsEffect` restore system bars)
      and check the top back-stack `NavBackStackEntry` (`AlbumDetailRoute` with the same `albumId`) before navigating to
      `AlbumDetailRoute(album.id)` so tapping the currently open album doesn't push a duplicate route.
* **Verification (5D):**
    * Run `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests,
      debug/release/benchmark builds).
    * On-device check: create/rename/edit/delete album, add/remove backed-up and `LOCAL_ONLY` photos (verifying folder
      `backupEnabled` stays unchanged for unbacked folders), emptying an album clears cover display, switch sort modes
      (`BY_MONTH` vs `FLAT`) + manual reorder, add/change-role/remove same-server collaborators + leave shared album,
      `ViewerSource.Album` hero transitions & scroll sync, private/public shared album viewing (including unowned
      items),
      tapping `AlbumRef` inside `MediaInfoPanel` (same album vs. different album), and offline album browsing.