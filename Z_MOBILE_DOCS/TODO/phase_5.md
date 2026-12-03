## Phase 5: Albums

* Add Room `AlbumEntity` / `AlbumDao`, `AlbumRepository`, and album API integration.
* **Backend proto extension (`SimpleTimelineItem`):**
  * Add `optional int64 sort_timestamp = 6;` and `optional sint32 timezone_offset_minutes = 7;` to
    `SimpleTimelineItem`. Move `SimpleTimelineItem` into `common.proto` (adding `option java_package =
    "dev.ruurd.photos.core.network.proto";` and `option java_multiple_files = true;` so Android compiles `common.proto`
    cleanly) or mirror `web.proto` on Android, keep `web/src/proto/` in sync + run `npm run proto:gen` in `web/`, and
    update all `sqlx::query_as!(SimpleTimelineItem, ...)` queries and `SimpleTimelineItem { ... }` struct literals
    across `common_services` (regenerating `server/.sqlx/` before opening the MR).
  * Populate `sort_timestamp` (`(EXTRACT(EPOCH FROM mi.sort_timestamp) * 1000)::BIGINT`) and
    `timezone_offset_minutes` in `AlbumStore::list_sorted_media_items` (and the other `SimpleTimelineItem` endpoints:
    search, people, camera, map, locations) using the same
    `ROUND(EXTRACT(EPOCH FROM (mi.taken_at_local - (mi.sort_timestamp AT TIME ZONE 'UTC'))) / 60.0)::INT` derivation as
    `timeline/sync.rs` so `timezone_offset_minutes` is always populated even when `timezone_offset_seconds` is `NULL`.
  * This ensures shared/collaborator/public albums—whose photos may belong to other users (`mi.user_id != current_user`)
    and therefore do not exist in Room's `media_item` table—still carry full capture timestamps and timezone offsets for
    month grouping, date scrubbing, and the viewer top bar without extra `/api/photos/{id}/item` round-trips.
* **Client projection hydration & reusable grid:**
  * Hydrate server-returned `SimpleTimelineItem` lists against Room's `media_item` table (chunked `getAllByCloudIds`,
    preferring `SYNCED` / `backupEnabled` rows so `localContentUri` and `syncStatus` stay intact for local playback and
    full-res zoom), falling back to ephemeral `TimelineMediaProjection` instances built from the proto fields for
    unowned/unsynced items.
  * Build `AlbumsScreen` (grid of album cards, wired into `CollectionsTabContent`) and `AlbumDetailScreen` (reusing
    `JustifiedMediaGrid` + `rememberTimelineLazyListState()` + `scrollToMediaIfNeeded(...)` + Phase 4B's multi-select
    mode, passing the album header as `leadingContent`—which stays mounted during `isSyncing` refreshes of empty
    albums—and choosing `TimelineGroupingMode.BY_MONTH` for `date_desc`/`date_asc` albums vs.
    `TimelineGroupingMode.FLAT` with a thumb-only scrubber for `added_desc`/`added_asc`/`none` manual-order albums, and
    opening `MediaViewerScreen` via `ViewerSource.Album`).
* **Shared Generic Album Selector & Multi-Select / Viewer Integration:**
  * Build a reusable **`AlbumPickerBottomSheet`** (`Search all albums` input, filter chips e.g. `All` / `Shared with me`
    / `My albums`, `New album` creation row, and scrollable album list with thumbnails + item counts).
  * Replace the Phase 4 placeholders in the multi-select bottom sheet:
    * Populate the horizontally scrollable **"Add to album"** album carousel with real albums.
    * Wire both the **"Add to album"** action button and **"View all"** in the selection bottom sheet to open the
      generic `AlbumPickerBottomSheet`.
  * Wire the **Add to** button in `MediaViewerScreen`'s bottom pill (`ViewerBottomBar`) to open the same generic
    `AlbumPickerBottomSheet` (and support creating new albums inline).

### Phase 5+: Search, Map, People, Camera & Explore Grids

* Reuse `JustifiedMediaGrid` and the same `SimpleTimelineItem` Room-hydration mapper across future collection pages:
  * **Chronological collections (`People`, `Camera`, `Location` / `Explore`, date-sorted `Map` selections):** Use
    `TimelineGroupingMode.BY_MONTH` with the year/month scrubber and `FloatingDatePillOverlay`.
  * **Non-chronological collections (`Search` relevance ranking, `StorageReview` size/quality ranking):** Use
    `TimelineGroupingMode.FLAT` so server ordering is preserved with a single rounded grid block and thumb-only
    scrubber (plus `isScrubbing` Coil cache gating).