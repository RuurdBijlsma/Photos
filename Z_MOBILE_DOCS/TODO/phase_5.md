## Phase 5: Albums

* Add Room `AlbumEntity` / `AlbumDao`, `AlbumRepository`, and album API integration.
* **Backend proto extension (`SimpleTimelineItem`):**
  * Add `optional int64 sort_timestamp = 6;` and `optional sint32 timezone_offset_minutes = 7;` to
    `SimpleTimelineItem` (in `web.proto` or a shared message in `common.proto`) and populate them in
    `AlbumStore::list_sorted_media_items` (and the other `SimpleTimelineItem` endpoints: search, people, camera, map,
    locations).
  * This ensures shared/collaborator/public albums—whose photos may belong to other users (`mi.user_id != current_user`)
    and therefore do not exist in Room's `media_item` table—still carry full capture timestamps and timezone offsets for
    month grouping, date scrubbing, and the viewer top bar without extra `/api/photos/{id}/item` round-trips.
* **Client projection hydration & reusable grid:**
  * Hydrate server-returned `SimpleTimelineItem` lists against Room's `media_item` table (chunked `getAllByCloudIds`,
    preferring `SYNCED` / `isVisibleInTimeline` rows so `localContentUri` and `syncStatus` stay intact for local
    playback and full-res zoom), falling back to ephemeral `TimelineMediaProjection` instances built from the proto
    fields for unowned/unsynced items.
  * Build `AlbumsScreen` (grid of album cards) and `AlbumDetailScreen` (reusing `JustifiedMediaGrid` +
    `rememberTimelineLazyListState()` + `scrollToMediaIfNeeded(...)`, passing the album header as `leadingContent` and
    choosing `TimelineGroupingMode.BY_MONTH` for `date_desc`/`date_asc` albums vs. `TimelineGroupingMode.FLAT` with a
    thumb-only scrubber for `added_desc`/`added_asc`/`none` manual-order albums, and opening `MediaViewerScreen` via
    `ViewerSource.Album`).
* Support creating new albums and wire the **Add to** button in `MediaViewerScreen`'s bottom pill as well as Phase 4's
  multi-select action bar.

### Phase 5+: Search, Map, People, Camera & Explore Grids

* Reuse `JustifiedMediaGrid` and the same `SimpleTimelineItem` Room-hydration mapper across future collection pages:
  * **Chronological collections (`People`, `Camera`, `Location` / `Explore`, date-sorted `Map` selections):** Use
    `TimelineGroupingMode.BY_MONTH` with the year/month scrubber and `FloatingDatePillOverlay`.
  * **Non-chronological collections (`Search` relevance ranking, `StorageReview` size/quality ranking):** Use
    `TimelineGroupingMode.FLAT` so server ordering is preserved with a single rounded grid block and thumb-only
    scrubber (plus `isScrubbing` Coil cache gating).
