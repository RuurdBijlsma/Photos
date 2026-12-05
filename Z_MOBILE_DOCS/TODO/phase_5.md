## Phase 5: Albums

*(Search, Map, People, Camera, and Explore grids are deferred to Phase 6.)*

### 5A: Shared Proto (`common.proto`) & Backend Timestamp Enrichment

* **Consolidate album & item protos into `common.proto`:**
  * Move `SimpleTimelineItem`, `FullAlbumMediaResponse`, `OrderedMediaResponse`, `CollaboratorSummary`, and
    `AlbumInfo` from `web.proto` into `server/crates/libs/common_types/proto/common.proto` (adding
    `import "common.proto";` in `web.proto`, plus `option java_package = "dev.ruurd.photos.core.network.proto";` and
    `option java_multiple_files = true;` in `common.proto`) so Android compiles album protos without pulling in
    Phase 6 messages (`SearchResponse`, `MapPhotosResponse`, `PersonInfo`, `CameraInfo`, `VisitedLocation`).
  * Keep `web/src/proto/` and `android/app/src/main/proto/` in sync, and run `npm run proto:gen` in `web/`.
* **Extend `SimpleTimelineItem`:**
  * Add `optional int64 sort_timestamp = 6;` and `optional sint32 timezone_offset_minutes = 7;`.
  * Populate both fields in `AlbumStore::list_sorted_media_items` (and update all other `SimpleTimelineItem` queries
    and struct literals across `common_services` so the workspace compiles) using the same
    `ROUND(EXTRACT(EPOCH FROM (mi.taken_at_local - (mi.sort_timestamp AT TIME ZONE 'UTC'))) / 60.0)::INT` derivation as
    `timeline/sync.rs` so `timezone_offset_minutes` is always present even when `timezone_offset_seconds` is `NULL`.
  * This lets shared/collaborator/public albums—whose photos may belong to other users (`mi.user_id != current_user`)
    and therefore do not exist in Room's `media_item` table—support month grouping, date scrubbing, and the viewer
    top bar offline and without extra `/api/photos/{id}/item` round-trips.
* **Verify backend contracts & offline SQLx cache:**
  * Note `AlbumSort` has no `#[serde(rename_all)]` on the server, so `GET /api/album/{id}/media/sorted?sortMode=...`,
    `PUT /api/album/{id}/media/reorder`, and `Album.sortMode` / `AlbumInfo.sort_mode` all use PascalCase variants
    (`DateAsc`, `DateDesc`, `AddedAsc`, `AddedDesc`, `None`).
  * Verify `Viewer`-role detection (`GET /api/album` exposes `ownerId` for `"My albums"` vs `"Shared with me"`, while
    `role` currently only comes from `FullAlbumMediaResponse.album.collaborators`; consider including the caller's
    role in `GET /api/album` or guarding read-only shared albums cleanly in `AlbumPickerBottomSheet`), and verify
    whether collaborators on private shared albums need read access on `/api/photos/{cloudId}/item` or if falling back
    to `SimpleTimelineItem` fields is sufficient.
  * Regenerate `server/.sqlx/` (`./scripts/update_sqlx.ps1`) before opening the MR, and verify with `just clippy`,
    `just test`, and web `npm run build`.

### 5B: Room Schema (`AppDatabase` v6), Album API, Repository & Pending Local Additions

* **Room Tables & `MIGRATION_5_6` (`AppDatabase.VERSION = 6`):**
  * `AlbumEntity` (`album` table): `id`, `ownerId`, `name`, `description`, `thumbnailId`, `isPublic`, `sortMode`,
    `mediaCount`, `earliestTimestampMs`, `latestTimestampMs`, `createdAt`, `updatedAt`, plus optional cached
    `userRole`.
  * `AlbumMediaItemEntity` (`album_media_item` table): composite PK `(albumId, cloudId)`, `position: Int` (preserving
    server sort/manual order), and cached `SimpleTimelineItem` fields (`ratio`, `isVideo`, `durationMs`,
    `hasThumbnails`, `sortTimestamp`, `timezoneOffsetMinutes`) so cached albums work offline even for unowned items.
  * `PendingAlbumAdditionEntity` (`pending_album_addition` table): composite PK `(mediaId, albumId)` + `createdAtMs` so
    `LOCAL_ONLY` items added to an album are backed up automatically and attached to the server album once their
    `cloudId` reconciles.
  * Update `DefaultAppContainer.clearSessionData()` to clear all album tables on sign-out / 401 token revocation.
* **Album API & Repository (`PhotosApiService`, `AlbumDtos.kt`, `AlbumRepository`):**
  * Wire `GET /api/album` (with `AlbumSortField` & `SortDirection`), `POST /api/album`, `GET /api/album/{albumId}`
    (`Protobuf<FullAlbumMediaResponse>`), `PUT /api/album/{albumId}` (reusing `PatchField<String>` for `description`
    and `thumbnailId` so partial edits never wipe unrelated fields), `DELETE /api/album/{albumId}`,
    `POST /api/album/{albumId}/media`, `DELETE /api/album/{albumId}/media/{mediaItemIds}` (chunked to keep path
    lengths bounded), `GET /api/album/{albumId}/media/sorted`, and `PUT /api/album/{albumId}/media/reorder`.
  * **Hydration without duplicate local copies (plus optimistic pending items):** In `AlbumRepository`, combine
    `album_media_item` (`ORDER BY position ASC`) with `mediaRepository.getAllByCloudIds(...)`, selecting at most
    **one** canonical `MediaEntity` per `cloudId` (preferring `SYNCED` rows with `localContentUri != null` so local
    playback and full-res zoom stay intact) and falling back to an ephemeral `TimelineMediaProjection(id =
    "cloud_${item.cloudId}", cloudId = item.cloudId, syncStatus = SyncStatus.CLOUD_ONLY, ...)` for unowned
    shared-album items. Union any `pending_album_addition` rows for that `albumId` (resolved from `media_item`) so
    newly added `LOCAL_ONLY` items appear immediately in the album grid with their live upload progress badge.
  * **Adding `LOCAL_ONLY` items to albums (Google Photos behavior):**
    * Items with an existing `cloudId` are added immediately via `POST /api/album/{albumId}/media`.
    * `LOCAL_ONLY` items are inserted into `pending_album_addition` and passed to
      `EnqueueBackupUseCase.enqueueManual(localIds)` (leaving the folder's `backupEnabled` setting untouched). When
      creating a brand-new album with only `LOCAL_ONLY` items, create the album with `mediaItemIds = emptyList()`
      first, then record `pending_album_addition` rows against the returned `albumId` (the server's
      `add_media_to_album` automatically picks a representative cover once the first upload is added).
    * Update `PassTwoReconciler` so merging `local_<id>` → `cloud_<cloudId>` inside its `@Transaction` also updates
      `pending_album_addition.media_id` (`reassignMediaId`), and run a `PendingAlbumFlusher` after
      `SyncTimelineUseCase` commits, after `UploadQueueRunner` Pass-2 dedup, and when connectivity returns to post
      any rows whose `media_item.cloud_id` is now non-null, delete the flushed rows, and refresh the album. Prune
      entries whose `media_item` was deleted from the device before upload finished.
  * **Viewer integration (`AlbumProjectionSource`, `ViewerSource.Album`, ownership & cross-feature sync):**
    * Implement `AlbumProjectionSource(albumId, ...)` implementing `TimelineProjectionSource` (scoped with
      `SharingStarted.WhileSubscribed(5_000)` like `DeviceFolderProjectionSource`) and wire `ViewerSource.Album` in
      `AppContainer.projectionSourceFor()`.
    * Track owned vs. unowned item IDs so `MediaViewerViewModel` / `MediaMutationPolicy` hides/disables `Rotate`,
      `EditDateTime`, `Reprocess`, and server `Bin` on another user's shared-album photos, while keeping `Share`,
      `Copy`, `About`, and `Add to` working.
    * Update/refresh affected `album_media_item` rows when `RotateMediaUseCase` swaps `oldCloudId` → `newCloudId` or
      `DeleteMediaUseCase` bins library items.
* **Verification (5B):**
  * JVM unit tests for `PatchField` album updates, `AlbumSort` serialization, `AlbumRepository` hydration &
    duplicate-copy collapsing, `PendingAlbumAddition` creation/reassignment/flushing, and `AlbumProjectionSource`.

### 5C: Collections Tab, `AlbumsScreen` & `AlbumDetailScreen`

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
    chips/avatars, public share badge, sort mode selector) as `leadingContent` (stays mounted during `isSyncing`).
  * Map `album.sortMode` to `TimelineGroupingMode`: `BY_MONTH` for `DateAsc`/`DateDesc`, and `FLAT` (single continuous
    rounded block + thumb-only scrubber) for `AddedAsc`/`AddedDesc`/`None`.
  * Fix `AuthenticatedSession.kt` so `ViewerSource.Album(albumId)` routes `pendingAlbumScrollMediaId` and
    `hiddenMediaId` to `AlbumDetailScreen` instead of scrolling `TimelineScreen`.
  * Owner/Contributor controls: edit title/description, change cover photo (`thumbnailId`), toggle `isPublic` + copy
    share link, switch sort mode / manual reorder (`PUT /api/album/{id}/media/reorder`), **"Remove from album"** in
    selection mode (distinct from **"Bin"**—removing either server `cloudId`s or `pending_album_addition` rows), and
    delete album (`Owner` only, confirming library media stays intact).

### 5D: Shared `AlbumPickerBottomSheet`, Multi-Select & Viewer Integration

* **Shared `AlbumPickerBottomSheet`:**
  * Search input (`Search all albums`), filter chips (`All`, `My albums`, `Shared with me` via `ownerId`), inline
    `New album` creation row/dialog, and scrollable list of editable albums (thumbnails, item counts, and visual state
    when an item is already in an album). Require online connectivity to create/pick albums, while allowing
    `LOCAL_ONLY` items in the selection to be backed up and added asynchronously.
* **Multi-Select Integration (`SelectionChrome` across Timeline, Device Folders & Albums):**
  * Replace Phase 4's `"Add to album"` action button placeholder and `AlbumPlaceholderSection()` (`"View all"` +
    placeholder boxes) with real editable albums + `AlbumPickerBottomSheet`.
  * Show clear snackbar feedback when `LOCAL_ONLY` items trigger auto-backup (`"Added to album (backing up N local
    items)"`).
* **Viewer Integration (`MediaViewerScreen`, `ViewerBottomBar`, `MediaInfoPanel`):**
  * Enable **`Add to`** in `ViewerBottomBar` to open `AlbumPickerBottomSheet` for `activeItem` (handling `LOCAL_ONLY`
    via `PendingAlbumAdditionEntity` + `enqueueManual`).
  * Populate thumbnail previews on `AlbumRef` (`MediaItemAlbumRefDto.thumbnailId` is already returned by `/item`) in
    `MediaInfoPanel` (`MediaAlbumPreviewRow`), and make rows clickable to navigate to `AlbumDetailRoute(album.id)`
    after closing the viewer.
* **Verification (5D):**
  * Run `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests,
    debug/release/benchmark builds).
  * On-device check: create/rename/edit/delete album, add/remove backed-up and `LOCAL_ONLY` photos (verifying folder
    `backupEnabled` stays unchanged for unbacked folders), switch sort modes (`BY_MONTH` vs `FLAT`),
    `ViewerSource.Album` hero transitions & scroll sync, shared/public album viewing (including unowned items), and
    offline album browsing.