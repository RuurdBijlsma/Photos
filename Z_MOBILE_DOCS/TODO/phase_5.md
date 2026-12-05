## Phase 5: Albums

*(Search, Map, People, Camera, Explore grids, and cross-server album invites (`generate_invite` / `check_invite` /
`accept_invite`) are deferred past Phase 5. Same-server collaborator management is included.)*

### 5A: Shared Proto (`common.proto`) & Backend Timestamp Enrichment

* **Consolidate album & item protos into `common.proto`:**
  * Move `SimpleTimelineItem`, `FullAlbumMediaResponse`, `OrderedMediaResponse`, `CollaboratorSummary`, and
    `AlbumInfo` from `web.proto` into `server/crates/libs/common_types/proto/common.proto` (adding
    `import "common.proto";` in `web.proto`, plus `option java_package = "dev.ruurd.photos.core.network.proto";` and
    `option java_multiple_files = true;` in `common.proto`) so Android compiles album protos without pulling in
    Phase 6 messages (`SearchResponse`, `MapPhotosResponse`, `PersonInfo`, `CameraInfo`, `VisitedLocation`).
  * Keep `web/src/proto/` and `android/app/src/main/proto/` in sync, run `npm run proto:gen` in `web/`, and update
    `web/src/**` TypeScript imports from `generated/web` to `generated/common` (since `web/**` is touched, also
    commit a fresh `web/tests/perf/results/*.json` file for CI's `perf-gate.yml`).
* **Extend `SimpleTimelineItem`:**
  * Add `optional int64 sort_timestamp = 6;` and `optional sint32 timezone_offset_minutes = 7;`.
  * Populate both fields in `AlbumStore::list_sorted_media_items` (and update all other `SimpleTimelineItem` queries
    and struct literals across `common_services` so the workspace compiles) using the same
    `ROUND(EXTRACT(EPOCH FROM (mi.taken_at_local - (mi.sort_timestamp AT TIME ZONE 'UTC'))) / 60.0)::INT` derivation as
    `timeline/sync.rs` so `timezone_offset_minutes` is always present even when `timezone_offset_seconds` is `NULL`.
  * This lets shared/collaborator/public albums—whose photos may belong to other users (`mi.user_id != current_user`)
    and therefore do not exist in Room's `media_item` table—support month grouping, date scrubbing, and the viewer
    top bar offline and without extra `/api/photos/{id}/item` round-trips.
* **Verify backend contracts, permissions & offline SQLx cache:**
  * **Private shared-album media authorization:** Audit `/api/photos/{cloudId}/item`, `/api/photos/{cloudId}/download`,
    `/api/photos/{cloudId}/video`, and `/api/photos/{cloudId}/thumbnail` (`has_thumbnails == false`) so collaborators
    (`Owner`, `Contributor`, `Viewer`) on private shared albums (`is_public = false`) can view details, full-res zoom,
    original videos, and share/copy unowned items cleanly.
  * **Owner vs. Contributor authorization:** On the server, `PUT /api/album/{id}` (`name`, `description`, `thumbnailId`,
    `isPublic`), `DELETE /api/album/{id}`, and `POST /api/album/{id}/collaborators` require `AlbumRole::Owner`
    (`is_album_owner`). `Contributor` (`can_edit_album`) can only add/remove items and reorder (`PUT /media/reorder`).
    `DELETE /api/album/{id}/collaborators/{collaboratorId}` accepts either the album owner or self-removal (leaving a
    shared album), keyed by `CollaboratorSummary.id` (**not** `userId`).
  * **Serialization & timestamp quirks:**
    * `AlbumSort` (`DateAsc`, `DateDesc`, `AddedAsc`, `AddedDesc`, `None`) and `AddCollaboratorRequest.role`
      (`Contributor`, `Viewer`) serialize as PascalCase, whereas `CollaboratorSummary.role` from
      `FullAlbumMediaResponse` is lowercase (`"owner"`, `"contributor"`, `"viewer"`).
    * `FullAlbumMediaResponse.album.first_date` / `last_date` format via Rust `DateTime::to_string()`
      (`"YYYY-MM-DD HH:MM:SS UTC"`), whereas `created_at` and `GET /api/album` JSON use RFC3339.
    * Adding/removing/reordering album items updates `media_count` and earliest/latest timestamps via triggers without
      bumping `album.updated_at`, so always refresh `GET /api/album/{id}` on album open rather than gating on
      `updated_at`.
  * **Viewer-role & public URL checks:** Verify `Viewer`-role detection on `GET /api/album` (consider including the
    caller's role on `GET /api/album` or guarding cached `Viewer` albums and `404` responses cleanly in
    `AlbumPickerBottomSheet`), and verify the exact public album web route in `web/src/scripts/plugins/router.ts`
    before constructing share links on Android.
  * Regenerate `server/.sqlx/` (`./scripts/update_sqlx.ps1`) before opening the MR, and verify with `just clippy`,
    `just test`, and web `npm run build`.

### 5B: Room Schema (`AppDatabase` v6), Album API, Repository & Pending Local Additions

* **Room Tables & `MIGRATION_5_6` (`AppDatabase.VERSION = 6`):**
  * `AlbumEntity` (`album` table): `id`, `ownerId`, `name`, `description`, `thumbnailId`, `isPublic`, `sortMode`,
    `mediaCount`, `earliestTimestampMs`, `latestTimestampMs`, `createdAt`, `updatedAt`, plus optional cached
    `userRole`.
  * `AlbumMediaItemEntity` (`album_media_item` table): composite PK `(albumId, cloudId)`, indices on
    `(albumId, position)` and `cloudId`, `position: Int` (preserving server sort/manual order), and cached
    `SimpleTimelineItem` fields (`ratio`, `isVideo`, `durationMs`, `hasThumbnails`, `sortTimestamp`,
    `timezoneOffsetMinutes`) so cached albums work offline even for unowned items.
  * `PendingAlbumAdditionEntity` (`pending_album_addition` table): composite PK `(mediaId, albumId)` + `createdAtMs`,
    indexed on `albumId`, so `LOCAL_ONLY` items added to an album are backed up automatically and attached to the server
    album once their `cloudId` reconciles. Do **not** add an `ON DELETE CASCADE` foreign key to `media_item(id)`
    (because `PassTwoReconciler` deletes `local_<id>` before upserting `cloud_<cloudId>`); prune deleted local items
    via `pruneOrphaned()` instead.
  * Update `DefaultAppContainer.clearSessionData()` to clear all album tables on sign-out / 401 token revocation.
* **Album & Collaborator API (`PhotosApiService`, `AlbumDtos.kt`, `AlbumRepository`):**
  * Wire `GET /api/album` (with `AlbumSortField` & `SortDirection`), `POST /api/album`, `GET /api/album/{albumId}`
    (`Protobuf<FullAlbumMediaResponse>`), `PUT /api/album/{albumId}` (reusing `PatchField<String>` for `description`
    and `thumbnailId` so partial edits never wipe unrelated fields), `DELETE /api/album/{albumId}`,
    `POST /api/album/{albumId}/media`, `DELETE /api/album/{albumId}/media/{mediaItemIds}` (chunked to keep path
    lengths bounded), `GET /api/album/{albumId}/media/sorted`, and `PUT /api/album/{albumId}/media/reorder`.
  * Wire same-server collaborator endpoints: `GET /api/user` (`SmallUserDto`: `id`, `name`, `avatarId`),
    `POST /api/album/{albumId}/collaborators` (`AddCollaboratorRequestDto(userId, role)` returning
    `AlbumCollaboratorDto`), and `DELETE /api/album/{albumId}/collaborators/{collaboratorId}` (keyed on
    `CollaboratorSummary.id`).
  * **Hydration without duplicate local copies (plus optimistic pending items):** In `AlbumRepository`, combine
    `album_media_item` (`ORDER BY position ASC`) with `mediaRepository.getAllByCloudIds(...)`, selecting at most
    **one** canonical `MediaEntity` per `cloudId` (preferring `SYNCED` rows with `localContentUri != null` so local
    playback and full-res zoom stay intact) and falling back to an ephemeral `TimelineMediaProjection(id =
    "cloud_${item.cloudId}", cloudId = item.cloudId, syncStatus = SyncStatus.CLOUD_ONLY, ...)` for unowned
    shared-album items. Union `pending_album_addition` rows for that `albumId` (resolved from `media_item` and
    deduplicated by `cloudId`/`mediaId` so a flushing item never renders twice): when `sortMode` is `DateAsc` or
    `DateDesc` (`BY_MONTH`), merge optimistic items in `(yearMonth, sortTimestamp, id)` order so
    `CalculateTimelineLayoutUseCase` never splits month headers; when `FLAT`, place them cleanly at the start/end per
    sort order.
  * **Adding `LOCAL_ONLY` items to albums (Google Photos behavior):**
    * Items with an existing `cloudId` are added immediately via `POST /api/album/{albumId}/media`.
    * `LOCAL_ONLY` items are inserted into `pending_album_addition` and passed to
      `EnqueueBackupUseCase.enqueueManual(localIds)` (leaving the folder's `backupEnabled` setting untouched). When
      creating a brand-new album with only `LOCAL_ONLY` items, create the album with `mediaItemIds = emptyList()`
      first, then record `pending_album_addition` rows against the returned `albumId` (the server's
      `add_media_to_album` automatically picks a representative cover once the first upload is added).
    * Update `PassTwoReconciler` so merging `local_<id>` → `cloud_<cloudId>` inside its `@Transaction` also reassigns
      `pending_album_addition.media_id` **before** `deleteById(local.id)` using conflict-safe insert/delete (handling
      PK collisions).
    * Implement `PendingAlbumFlusher` (serialized with a `Mutex`, checking `sessionManager.isSessionActive` around
      network calls, running after `SyncTimelineUseCase` commits, after `UploadQueueRunner` Pass-2 dedup, and when
      connectivity returns): posts rows whose `media_item.cloud_id` is now non-null, deletes flushed rows (and drops
      rows on non-retryable `404`/`403` when the album was deleted or permissions were revoked), and refreshes the album.
      Prune orphaned entries when local items are deleted before upload completes.
  * **Viewer integration (`AlbumProjectionSource`, `ViewerSource.Album`, ownership & cross-feature sync):**
    * Implement `AlbumProjectionSource(albumId, ...)` implementing `TimelineProjectionSource` (scoped with
      `SharingStarted.WhileSubscribed(5_000)` like `DeviceFolderProjectionSource`) and wire `ViewerSource.Album` in
      `AppContainer.projectionSourceFor()`.
    * Ensure `MediaViewerViewModel` handles `AlbumProjectionSource`'s `Loading` → `Loaded` transition cleanly when
      `mediaRepository.getById(initialMediaId)` returns `null` for an unowned album item (do not trip
      `isActiveItemMissing` while `isProjectionLoading` is true), and let `ViewerMetadataLoader.readLocalInfo` fall
      back to `item.sortTimestamp` / `item.durationMs` when `mediaRepository.getById(item.id)` is `null` offline.
    * Track owned vs. unowned item IDs so `MediaViewerViewModel` / `MediaMutationPolicy` hides/disables `Rotate`,
      `EditDateTime`, `Reprocess`, and server `Bin` on another user's shared-album photos (and `AlbumDetailScreen`'s
      `SelectionChrome` hides/guards `Bin` for unowned selections), while keeping `Share`, `Copy`, `About`, `Add to`,
      and `Remove from album` (for `Owner`/`Contributor`) working.
    * Update `album_media_item` (and matching `album.thumbnailId`) inside the **same** Room `@Transaction` as
      `media_item` when `RotateMediaUseCase` swaps `oldCloudId` → `newCloudId` or `DeleteMediaUseCase` bins library
      items so `AlbumProjectionSource` never breaks viewer anchoring or displays stale IDs.
* **Verification (5B):**
  * JVM unit tests for `PatchField` album updates, `AlbumSort` / `AddCollaboratorRequest` serialization,
    `AlbumRepository` hydration & duplicate-copy collapsing, `PendingAlbumAddition` creation/reassignment/flushing
    (including `404`/`403` cleanup & `BY_MONTH` ordering), `RotateMediaUseCase`/`DeleteMediaUseCase` album sync, and
    `AlbumProjectionSource`.

### 5C: Collections Tab, `AlbumsScreen`, `AlbumDetailScreen` & Same-Server Collaborators

* **Collections Tab (`CollectionsTabContent.kt`) & `AlbumsOverviewScreen` (`AlbumsRoute`):**
  * Replace the `"Albums"` placeholder in `CollectionsTabContent.kt` with a horizontal `LazyRow` carousel of album cards
    (`"View all"` → `AlbumsRoute`, plus a `"New"` / `+` create-album button), matching `"On this device"` and keeping
    `"People and pets"` below until Phase 6.
  * Build `AlbumsOverviewScreen` (`AlbumsRoute`): 2-column grid of album cards (`24.dp` outer / `16.dp` nested radii,
    cover thumbnail with fallback to first pending item if `thumbnailId == null`, title, item count, shared/public
    indicator), sort-order selector (`UpdatedAt`, `LatestPhoto`, `Name`), and `"New album"` dialog.
* **`AlbumDetailScreen` (`AlbumDetailRoute(albumId)`):**
  * Reuse `JustifiedMediaGrid` + `rememberTimelineLazyListState()` + `scrollToMediaIfNeeded(...)` + Phase 4B's
    `MediaSelectionController` & `SelectionChrome` + an overlay top bar with fixed top `contentPadding` (so long-press
    selection never shifts tiles under the finger).
  * Pass the album header (`AlbumDetailHeader`: title, optional description, item count & date range, collaborator
    avatars/chips opening the collaborator sheet, public share badge, sort mode selector) as `leadingContent` (stays
    mounted during `isSyncing`).
  * Map `album.sortMode` to `TimelineGroupingMode`: `BY_MONTH` for `DateAsc`/`DateDesc`, and `FLAT` (single continuous
    rounded block + thumb-only scrubber) for `AddedAsc`/`AddedDesc`/`None`.
  * Fix `AuthenticatedSession.kt` so `ViewerSource.Album(albumId)` routes `pendingAlbumScrollMediaId` and
    `hiddenMediaId` to `AlbumDetailScreen` instead of scrolling `TimelineScreen`.
  * **Owner-only controls:** edit title/description, change cover photo (`thumbnailId` via selection or photo picker),
    toggle `isPublic` + copy share link, manage collaborators, and delete album (`Owner` only, confirming library media
    stays intact).
  * **Owner & Contributor controls:** add items, **"Remove from album"** in selection mode (distinct from **"Bin"**—
    removing either server `cloudId`s or `pending_album_addition` rows), switch sort mode (`GET /media/sorted` +
    `PUT /media/reorder`), and manual reorder (`AlbumSort.None`) via a dedicated uniform reorder mode/grid (e.g. a
    `LazyVerticalGrid` of square tiles like web's `SimpleTimeline` / `ReorderGridItem`) rather than dragging inside
    variable-height `TimelineRowUiItem` rows.
  * **Same-server collaborator management (`CollaboratorSheet`):**
    * View all collaborators (`CollaboratorSummary` list with owner badge and roles).
    * **Owner:** tap **"Add people"** → fetch `GET /api/user` (`SmallUserDto`), filter out existing collaborators, pick
      a server user + role (`Contributor` = *"Can add & remove items"* or `Viewer` = *"View only"*), and call
      `POST /api/album/{albumId}/collaborators`; also change an existing collaborator's role or remove them via
      `DELETE /api/album/{albumId}/collaborators/{collaborator.id}` (using `CollaboratorSummary.id`).
    * **Non-owner (`Contributor` / `Viewer`):** **"Leave album"** action calling
      `DELETE /api/album/{albumId}/collaborators/{selfCollaboratorId}`, clearing the album from Room, and popping back.

### 5D: Shared `AlbumPickerBottomSheet`, Multi-Select & Viewer Integration

* **Shared `AlbumPickerBottomSheet`:**
  * Search input (`Search all albums`), filter chips (`All`, `My albums`, `Shared with me` via `ownerId`), inline
    `New album` creation row/dialog, and scrollable list of editable albums (`Owner` or `Contributor`, excluding
    `Viewer`-only albums; displaying thumbnails, item counts, and visual state when an item is already in an album).
    Require online connectivity to create/pick albums, while allowing `LOCAL_ONLY` items in the selection to be backed
    up and added asynchronously.
* **Multi-Select Integration (`SelectionChrome` across Timeline, Device Folders & Albums):**
  * Replace Phase 4's `"Add to album"` action button placeholder and `AlbumPlaceholderSection()` (`"View all"` +
    placeholder boxes) with real editable albums + `AlbumPickerBottomSheet`.
  * Show clear snackbar feedback when `LOCAL_ONLY` items trigger auto-backup (`"Added to album (backing up N local
    items)"`).
* **Viewer Integration (`MediaViewerScreen`, `ViewerBottomBar`, `MediaInfoPanel`):**
  * Enable **`Add to`** in `ViewerBottomBar` to open `AlbumPickerBottomSheet` for `activeItem` (handling `LOCAL_ONLY`
    via `PendingAlbumAdditionEntity` + `enqueueManual`).
  * Extend `AlbumRef` with `thumbnailId` and `mediaCount` (already returned by `/item` in `MediaItemAlbumRefDto`) so
    `MediaInfoPanel` (`MediaAlbumPreviewRow`) renders album cover thumbnails and item counts, and wire row taps to
    cleanly dismiss the viewer overlay (`viewerLaunch = null`, `clearViewerStore()`, restore system bars) before
    navigating to `AlbumDetailRoute(album.id)` (avoiding duplicate routes if already viewing that album).
* **Verification (5D):**
  * Run `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests,
    debug/release/benchmark builds).
  * On-device check: create/rename/edit/delete album, add/remove backed-up and `LOCAL_ONLY` photos (verifying folder
    `backupEnabled` stays unchanged for unbacked folders), switch sort modes (`BY_MONTH` vs `FLAT`) + manual reorder,
    add/change-role/remove same-server collaborators + leave shared album, `ViewerSource.Album` hero transitions &
    scroll sync, private/public shared album viewing (including unowned items), and offline album browsing.