# Mobile App Roadmap (Phases 5.5–18)

Refined implementation plan for the remaining features on Android (`minSdk = 35`, `targetSdk = 37`), aligned with the
current Android (`android/`), backend (`server/`), and web (`web/`) codebases.

---

## Explicit Exclusions & Scope Boundaries

- **Dynamic theme engine:** Keep existing Android Material 3 dynamic color (`dynamicLightColorScheme` /
  `dynamicDarkColorScheme`) + `LocalSemanticColors`.
- **Pets:** Do not implement pet detection/filtering (rename `"People and pets"` in `CollectionsTabContent.kt` to
  `"People"`).
- **Server Large & Blurry storage review (`StorageReviewView`):** Keep web-only (mobile includes only the Server Storage
  Overview summary).
- **Biometric app lock:** Explicitly left out (not planned for the Android app).
- **Generic duplicate photo removal tool:** Explicitly left out (not planned for the Android app).
- **Visual search from an arbitrary picked image (`POST /api/search/image`):** Left out on mobile (use **"Find similar
  images"** on backed-up library items instead).
- **Uploaded & processed media scope:** **Search, Find Similar, People, Cameras, Map, Places, Explore, Daily Cards,
  Location Estimatr, and Bin** operate on **uploaded & server-processed media only**. `LOCAL_ONLY` items (or items
  still awaiting server ingest/analysis) do not appear in those views until backed up and processed.

## Shared Foundations Across Phases

- Reuse `JustifiedMediaGrid`, `SelectionChrome`, and a shared `SimpleTimelineItem` → `TimelineMediaProjection`
  Room-hydration mapper (`MediaRepository` lookup when owned for local playback/zoom, falling back to `CLOUD_ONLY`
  projection) across all new collection screens.
- **`TimelineGroupingMode.BY_MONTH`** for chronological collections (`People`, `Camera`, `Location`, date-sorted
  `Search`, date-sorted `Map` selections) with year/month `TimelineScrubber` and `FloatingDatePillOverlay`. Callers must
  guarantee contiguous `yearMonth` runs sorted by `(yearMonth, sortTimestamp, id) DESC` before invoking
  `CalculateTimelineLayoutUseCase` so cross-timezone items never split month headers.
- **`TimelineGroupingMode.FLAT`** for non-chronological collections (relevancy-ranked `Search`, `Bin`) with thumb-only
  scrubber and `isScrubbing` Coil cache gating.
- Move required protobuf messages (`CameraInfo`, `ListCameraResponse`, `FullCameraPhotosResponse`, `PersonInfo`,
  `ListPeopleResponse`, `FullPersonMediaResponse`, `SearchResponse`, `SearchSuggestion`, `SearchSuggestionsResponse`,
  `MapPhotoItem`, `MapPhotosResponse`, `VisitedLocation`, `LocationMediaItem`, `LocationDetailsResponse`,
  `StorageSummaryResponse`, etc.) from `server/crates/libs/common_types/proto/web.proto` into `common.proto` as each
  phase is built:
    - Keep `web/src/proto/` and `android/app/src/main/proto/` in sync.
    - Run `npm run proto:gen` in `web/` and update imports from `generated/web` to `generated/common`.
    - Whenever `web/**` is modified, commit a fresh `web/tests/perf/results/*.json` file for CI's `perf-gate.yml`.
- Regenerate `server/.sqlx/` (`./scripts/update_sqlx.ps1`) and verify `just clippy` / `just test` whenever backend SQL
  queries change.

---

## Phase 5.5: Viewer Navigation Stack, Predictive Back & Jump to Timeline

*(Pre-Phase 6 foundation so deep links out of `MediaViewerScreen` behave identically to web without breaking
visible-grid drag-to-dismiss or predictive back.)*

- [ ] **Per-destination stackable viewer overlay (`AuthenticatedSession.kt`, `SessionViewModelStoreHolder.kt`):**
    - Move `SessionMediaViewer` from the single overlay above `NavHost` into a shared per-destination `ViewerHost`
      wrapper inside each viewer-capable `composable<...>` destination (keeping `MediaWriteConsent`,
      `MediaDeleteConsent`, and `SnackbarHost` at the session root), and replace the global `viewerLaunch` /
      `hiddenMediaId` / `pending*ScrollMediaId` slots and single `viewerStore` in `SessionViewModelStoreHolder` with a
      per-`NavBackStackEntry` state stack (`entryId -> ViewerLaunchRequest` + `Map<String, ViewModelStore>`, pruning
      popped entries as `currentBackStack` updates).
    - Survive configuration changes / process death per entry (`animateOnAppear = false` on restore, keeping `mediaId`
      synced across ID redirects while suspended, clearing stale `sourceRect` bounds, falling back to scale-to-center +
      fade when `TimelineTileBoundsRegistry` has no attached bounds, and dropping unrecoverable ephemeral remote sources
      in Phase 6+).
    - When navigating out of `MediaViewerScreen` (`AlbumDetailRoute`, `PersonDetailRoute`, `CameraDetailRoute`,
      `LocationDetailRoute`, `MapRoute`, `Search`), **suspend** that `NavBackStackEntry`'s viewer state (except the
      same-route guard, which clears only that `entryId`) and scope `isViewerOpen`, `hiddenMediaId`, and
      `pendingScrollMediaId` per entry (clearing `pendingScrollMediaId` even if `scrollToMediaIfNeeded` returns
      `false`).
    - Because each destination owns its own viewer inside `NavHost`, predictive pop smoothly reveals the suspended
      viewer behind the exiting screen with zero grid flash or snap (`Timeline → Viewer → Album → Viewer → ...`). Gate
      `VideoPlayerPage` auto-play and `ViewerSystemBarsEffect` on `isTopEntry` (`entry.id == currentBackStackEntry?.id`)
      so suspended videos don't play or flip system bars mid-pop, and add `animateOnAppear: Boolean = true` on
      `ViewerHeroTransition` (`hasFinishedOpening = true`, `openProgress = 1f`, `fallbackFadeIn = 1f`, `playOpening()`
      no-op when `false`).
    - Clear a viewer `ViewModelStore` only when its viewer is dismissed or its owning `NavBackStackEntry` is popped.
- [ ] **Preserve predictive back end-to-end:**
    - Keep `NavHost`'s `predictivePopEnterTransition` / `predictivePopExitTransition` active for all pushed routes (
      revealing the suspended viewer underneath cleanly).
    - Replace `MediaViewerScreen`'s `BackHandler` with `DateTimeEditDialog` + `BackHandler(enabled =
      transition.isInfoPanelActive)` above `PredictiveBackHandler` (gated on `!transition.isInfoPanelActive &&
      uiState.dateTimeEditState == null && !transition.isClosing`), adding explicit `BackEventCompat.progress`-driven
      scale/offset/backdrop fields on `ViewerDragState` / `MediaViewerTransitionState` (since `ViewerDragState`
      currently derives them solely from `distanceY`) so horizontal edge-back interactively shrinks/fades over the live
      grid, transitions straight into `startClosing(...)` on commit, and settles back cleanly on `CancellationException`.
- [ ] **Jump to Timeline (`ViewerTopBar.kt`):**
    - When `source != ViewerSource.Timeline` **and** the active item exists in the main timeline (via an O(1)
      `Set<String>` mapped on `Dispatchers.Default` from `TimelineProjectionStore`, excluding unowned shared-album items
      and unbacked-up local folders), make the top-center date/time pill in `ViewerTopBar` tappable (ellipsizing
      `topTitle` cleanly beside a trailing indicator icon, keeping the no-op `.clickable` absorber when disabled).
    - Tapping it **pops back to root `MainRoute`** (`navController.popBackStack<MainRoute>(inclusive = false)`), clears
      the viewer stack, clears any active selection mode on `TimelineViewModel`, switches `MainViewModel` to
      `MainDestination.PHOTOS`, and sets a `pendingTimelineScrollMediaId` consumed inside `MainScreen` (alongside
      `topBarVisibility.reveal()`)—never clearing it on Stage 1 of `ObserveTimelineUseCase` while
      `TimelineProjectionStore` is `Loaded` and still contains `mediaId`.

---

## Phase 6: Timeline Pinch-to-Zoom, Shared Collection Plumbing & Viewer Quick Actions

- [ ] **Pinch-to-zoom timeline grid scale (`JustifiedMediaGrid`, `CalculateTimelineLayoutUseCase`):**
    - Support two-finger pinch gestures on `JustifiedMediaGrid` (starting with `TimelineScreen`, disabled during active
      `isSelectionMode` or `isScrubbing`, detecting 2-pointer span on `PointerEventPass.Initial` and disabling
      `LazyColumn` `userScrollEnabled` while pinching so vertical scroll doesn't steal the gesture, while
      `dragSelectModifier` stays single-pointer so pinch never triggers selection) to step smoothly between 4 scale
      modes:
        1. **Small squares** (compact uniform square grid, higher column count)
        2. **Normal squares** (larger uniform square grid)
        3. **Justified small** (dense justified rows — current default)
        4. **Justified big** (tall justified rows)
    - Extend `CalculateTimelineLayoutUseCase` / `TimelineLayoutParams` with a square-grid partitioning mode alongside
      justified rows (keeping `TimelineListItem` / `TimelineRowUiItem` structure, `2.dp` gaps, and equal column widths
      with `flushToWidth = false` on incomplete final rows; switch `TimelineRow` in `TimelineRows.kt` from clipping only
      the outer `Row` to per-tile corner clipping via `TileCornerRadii` so overhanging penultimate-row tiles on stepped
      final rows don't leave sharp corners), match `thumbnailTargetHeightPx` to actual square tile size so small squares
      don't over-fetch `720p` thumbnails, and invalidate stale `TimelineTileBoundsRegistry` bounds across mode switches.
    - Persist the chosen grid scale in DataStore and anchor scroll position on the focal visible media item across mode
      transitions.
- [ ] **Shared remote-collection viewer plumbing:**
    - Add a shared `SimpleTimelineItem` → `TimelineMediaProjection` Room-hydration mapper and reusable remote
      `TimelineProjectionSource` + `ViewerSource` variants (`Camera`, `Bin`, `Person`, `Search`, `Location`, `Map`,
      `Explore`) so every collection grid supports `MediaViewerScreen` transitions and `SelectionChrome` multi-select.
- [ ] **Edit user caption (`MediaInfoPanel.kt`, `PUT /api/photos/{cloudId}/item`):**
    - Add an editable caption row/dialog in `MediaInfoPanel` for owned server-backed items (tapping existing caption or
      `"Add a caption…"` when empty), reusing `UpdateMediaItemRequestDto.userCaption: PatchField<String>` (`SetNull`
      when cleared or blank) and invalidating `MediaDetailsRepository` (`userCaption` is DB-only on the server, so
      `cloudId` and local file bytes remain untouched).
- [ ] **Set as wallpaper / lock screen (`MediaViewerScreen`, `ViewerTopBar.kt`):**
    - Add **"Use as"** / **"Set as wallpaper"** to `MediaViewerScreen`'s overflow menu for still photos (hidden for
      videos and `missing_since != null`), staging via `share_cache` + `FileProvider` (with
      `FLAG_GRANT_READ_URI_PERMISSION`; transcode non-`JPEG`/`PNG`/`WebP` stills such as `AVIF`/`HEIC` to a temporary
      JPEG in `share_cache` since system wallpaper croppers commonly reject them) and launching
      `WallpaperManager.getCropAndSetWallpaperIntent(uri)` inside a `try/catch` (with `Intent.ACTION_ATTACH_DATA`
      chooser fallback).

---

## Phase 7: Collections — Cameras & Bin

- [ ] **Backend fixes required for Bin (consistent for Web & Android):**
    - Update `GET /api/photos/{id}/item` (`MediaItemStore::find_by_id` / `get_full_item_handler`) so soft-deleted
      items (`deleted = true`) still return metadata **when `item.user_id == user.id`** (exposing `deleted: bool` on
      `FullMediaItem` and checking `if item.deleted && item.user_id != user.id` explicitly in `get_full_item_handler`,
      plus ensuring `can_view_media_item` in `album/service.rs` filters `mi.deleted = false` so
      `download_full_file_by_id`, `stream_video_handler`, and `AlbumStore::list_for_media_item` cannot expose
      soft-deleted items to non-owner shared-album collaborators), fixing the `/item` `404` bug in Bin for both Android
      and Web (`ViewPhoto.vue`).
      (`cached_store().get_rel_path_and_user_id_for_media_item`, `/download`, and `/video` already omit
      `deleted = false`; note `get_pano_config` on `photos_public_router` also calls `find_by_id`, and keeping deleted
      panorama configs reachable by ID is accepted since they hold no sensitive data.)
    - Populate `sort_timestamp` and `timezone_offset_minutes` in `trash/service.rs::get_trash_items`
      (`SimpleTimelineItem`) so trashed items display accurate local capture timestamps in `ViewerTopBar` /
      `MediaInfoPanel`.
- [ ] **Collections tab updates (`CollectionsTabContent.kt`):**
    - Add **Cameras** and **Bin** navigation entries/cards.
- [ ] **Cameras (`GET /api/camera`, `GET /api/camera/{make}/{model}`):**
    - Move `CameraInfo`, `ListCameraResponse`, `FullCameraPhotosResponse` into `common.proto`.
    - Build `CamerasLibraryScreen` (`CamerasRoute`) displaying make, model, photo count, and cover thumbnail.
    - Build `CameraDetailScreen` (`CameraDetailRoute(make, model)`) using `JustifiedMediaGrid` (`BY_MONTH`) +
      `ViewerSource.Camera`.
    - Make the camera header in `MediaInfoSections.kt` clickable when `cameraMake` / `cameraModel` are valid (mirroring
      `MediaInfoPanel.vue`'s trailing `(...)` normalization) to open `CameraDetailRoute`.
- [ ] **Bin (`GET /api/trash`, `POST /api/trash/restore`, `DELETE /api/trash/hard-delete`):**
    - Build `BinScreen` (`BinRoute`) listing soft-deleted server items with `JustifiedMediaGrid`
      (`TimelineGroupingMode.FLAT`, matching server `sort_timestamp DESC` order), an **"Empty Bin"** header action
      (with confirmation, matching `BinView.vue`), `SelectionChrome` multi-select, and `ViewerSource.Bin` (adding
      viewer capability gating in `MediaViewerScreen` to hide library mutations like `Add to album`, `Rotate`,
      `Reprocess`, `Edit date/time/location/caption`, `Copy`, and `Share` while exposing **Restore** and **Delete
      permanently**).
    - Check `allowFileDeletion` from `GET /api/system/stats` (matching `BinView.vue`) to hide/disable **"Delete
      permanently"** and **"Empty Bin"** when server file deletion is disabled (`403 Forbidden`).
    - Support single and batch **Restore** and **Delete permanently** (with confirmation), evicting `full_res_cache`,
      `share_cache`, and `MediaDetailsRepository` on permanent deletion, and syncing restored/purged items back to Room
      via `MediaRefreshCoordinator` / `SyncTimelineUseCase` so restored items reappear in the timeline immediately (noting
      that a `SYNCED` item previously reverted to `LOCAL_ONLY` with `autoBackupSuppressed = true` and >24h timestamp
      drift should also re-link via `blake3Hash` if present, or otherwise appear as `CLOUD_ONLY` until re-matched).

---

## Phase 8: Collections — People

*(Uploaded & processed server items only.)*

- [ ] **Collections tab updates (`CollectionsTabContent.kt`):**
    - Rename `"People and pets"` placeholder to `"People"`.
    - Add a horizontal `LazyRow` carousel of people (`PersonInfo` face thumbnails, names, `"View all"` → `PeopleRoute`).
- [ ] **Backend enrichment (`GET /api/photos/{id}/item`):**
    - Move `PersonInfo`, `ListPeopleResponse`, `FullPersonMediaResponse` into `common.proto`.
    - Enrich `MediaItemWithAlbums` / `get_full_item_handler` with recognized **people** in the photo (`id`, `name`,
      `face_thumb_id`) so `MediaInfoPanel` can display clickable person chips that open `PersonDetailRoute`, and add
      `clear()` / `invalidateAll()` on `MediaDetailsRepository` to call after person rename, merge, or unmerge so
      cached `/item` details never show stale names or IDs.
    - Fix `PersonStore::list_by_user_id` / `find_by_id` to exclude soft-deleted media inside the `LEFT JOIN ... ON`
      clauses (`va.deleted = false` and `LEFT JOIN media_item mi ON va.media_item_id = mi.id AND mi.deleted = false`,
      counting `COUNT(DISTINCT mi.id)`) so `PersonInfo.photo_count` matches `get_person_media_items` without dropping
      people from the `LEFT JOIN`.
- [ ] **People overview (`PeopleRoute`, `GET /api/people`):**
    - Sort and group matching `PeopleLibrary.vue`: **Named** people first (no section header), then **Unnamed** section,
      sorted by `photo_count DESC` within each.
    - Support inline/dialog naming (`PATCH /api/people/{id}`).
    - Support **long-press + drag-and-drop** onto another person card to merge (`POST /api/people/{id}/merge`, prompting
      for a name first if both groups are unnamed, and handling Compose `LazyGrid` scroll anchoring carefully during
      drag).
- [ ] **Person detail (`PersonDetailRoute(personId)`, `GET /api/people/{id}`):**
    - Header with circular face avatar, name + edit button (`PATCH /api/people/{id}`), photo count, subcluster face
      avatars (tap to set `face_thumb_id` cover), and **Separate merged people** (`POST /api/people/{id}/unmerge`).
    - *Documented limitation:* `unmerge` splits **all** merged clusters on that person back out at once (matching web
      `PersonView.vue`), not individual clusters.
    - Body using `JustifiedMediaGrid` (`BY_MONTH`, sorting `PersonStore::get_person_media_items` client-side by
      `(yearMonth, sortTimestamp, id) DESC` since the server orders only by `sort_timestamp DESC`), `SelectionChrome`,
      and `ViewerSource.Person(personId)`.

---

## Phase 9: Search, Filters & Find Similar Images

*(Uploaded & processed server items only; `LOCAL_ONLY` and unanalyzed items are excluded.)*

- [ ] **Move search protos to `common.proto`:**
    - Move `SearchResponse`, `SuggestionType`, `SearchSuggestion`, `SearchSuggestionsResponse` into `common.proto`.
- [ ] **Wire `MainDestination.SEARCH` (`GET /api/search`, `/api/search/suggestions`, `/api/search/suggestions/random`,
  `/api/search/params`):**
    - Search bar with live autocomplete suggestions (`SEARCH`, `ALBUM`, `PERSON`, `LOCATION`) and random suggestion
      placeholder hint (`GET /api/search/suggestions/random`).
    - **Navigation rule:** Tapping an `ALBUM`, `PERSON`, or `LOCATION` suggestion navigates directly to
      `AlbumDetailRoute`, `PersonDetailRoute`, or `LocationDetailRoute` (note: `LocationDetailRoute` is introduced in
      Phase 11, so either build/stub `LocationDetailRoute` early or fall back to executing text search for `LOCATION`
      suggestions until Phase 11 lands; also consider filtering `va.deleted = false` in `get_search_suggestions`'s
      `PERSON`/`OBJECT` CTEs); tapping a `SEARCH` suggestion or submitting from the keyboard always executes
      `GET /api/search` with that query text (even if it matches a person/album/location name).
    - Sort mode toggle between **Relevancy** (`TimelineGroupingMode.FLAT`) and **Date**
      (`TimelineGroupingMode.BY_MONTH`, sorting accumulated items contiguously by `(yearMonth, sortTimestamp, id) DESC`
      using the `sort_timestamp` & `timezone_offset_minutes` fields already populated by `search_variants.rs`).
    - Paginate results (`limit`/`offset`, noting `basic_search_media` defaults to `100` / max `1000` and
      `advanced_search_media` / `filter_only_search_media` / `search_by_media_items` default to `100` / max `500`; for
      `BY_MONTH`, re-sort the accumulated list client-side or request up to `500` so page boundaries never split a
      month).
- [ ] **Search filters (Web parity via `GET /api/search/params`):**
    - Filter sheet / chips for:
        - **Start & end datetime** range picker
        - **People** multi-select + `allFacesRequired` toggle
        - **Country** multi-select
        - **Media type** (`All`, `Photo`, `Video`, `Panorama`)
        - **Exclude query** (`negativeQuery`)
- [ ] **Find similar images (`GET /api/search/media-items/{mediaItemIds}`):**
    - Add **"Find similar images"** to `MediaViewerScreen`'s top-right `⋮` menu (for cloud-backed items with
      `hasThumbnails == true`, matching web's proxy for analysis completion) and `SelectionChrome` multi-select action
      row, launching `Search` pre-seeded in similarity mode (`mode = similar`, `ids = ...`) against
      `/api/search/media-items/{media_item_ids}` with filter/sort support. Handle HTTP `500`/missing-embedding failures
      gracefully (and optionally return `400`/`404` or empty results on the server when `visual_analysis` embeddings
      aren't ready yet).
- [ ] **Viewer & multi-select integration:**
    - Open search and find-similar results in `MediaViewerScreen` (`ViewerSource.Search`) with full `SelectionChrome`
      actions (Share, Add to album, Bin, Find similar).

---

## Phase 10: Map, Viewer Mini-Map & GPS Location Editing

*(Map & mini-map browse uploaded geotagged items; GPS location editing updates server + local files.)*

- [ ] **MapLibre Android SDK setup:**
    - Integrate **MapLibre Android SDK** (keeping self-hosting 100% free with zero API keys).
    - Configure map styles matching the working styles in `web/src/vues/components/map/BaseMap.vue`: OpenFreeMap
      `LIBERTY` for light mode, VersaTiles Eclipse (`DARK_COLORFUL`) for dark mode, and Google raster `SATELLITE`
      (`mt0-3.google.com/vt/lyrs=s`, omitting Stadia Maps styles such as `TERRAIN`/`WATERCOLOR`/`DARK` that require a
      paid API key off-localhost and omitting MapLibre GL JS `terrain` DEM config).
- [ ] **Map entry points:**
    - Add a **Places** section in `CollectionsTabContent` with **Map** as the first entry card (`MapRoute`).
    - Also add a **Map** entry card/link inside the **Explore** tab (`MainDestination.EXPLORE`).
- [ ] **Full Map screen (`MapRoute`, `GET /api/photos/geo?includeTimestamps=true`):**
    - Move `MapPhotoItem` and `MapPhotosResponse` into `common.proto` (`includeTimestamps=true` is already implemented
      in `media_item_store.rs`).
    - Render GeoJSON marker clustering, dot layer, and heatmap toggle using native MapLibre layers.
    - Add a date range filter control (reusing Phase 9's date range picker component).
    - Add an expandable bottom sheet listing items in the current map viewport or tapped cluster using
      `JustifiedMediaGrid` (`BY_MONTH`, sorting `(yearMonth, sortTimestamp, id) DESC` client-side since
      `find_all_geo_by_user_id` orders by `sort_timestamp DESC`), `SelectionChrome`, and `ViewerSource.Map`.
- [ ] **Media Info Panel mini-map (`MediaInfoSections.kt`):**
    - Embed a compact MapLibre mini-map card inside `MediaLocationSection` when `latitude`/`longitude` are present,
      keeping `"Open in Maps"` (`geo:` intent) and tapping the mini-map card to navigate into `MapRoute(lat, lon)`
      centered on that photo (pushing cleanly onto the Phase 5.5 navigation stack). Do not keep live MapLibre GL
      contexts mounted on offscreen `HorizontalPager` neighbors (`beyondViewportPageCount = 1`) or let map gestures
      fight `viewerVerticalGestures` (e.g., render a static/snapshot preview or attach a non-interactive `MapView` with
      gestures disabled and a click-only overlay only when `settledPage == pageIndex && transition.isInfoPanelActive`).
- [ ] **GPS location editing (`EditMediaLocationUseCase`, `MediaInfoSections.kt`):**
    - Render `MediaLocationSection` with an **"Add location"** action when no coordinates exist (currently hidden when
      GPS is null) alongside **"Edit"** / **"Remove location"** for owned items (gated on `missing_since == null`,
      `isOwned`, and not actively uploading in `upload_queue`, matching `EditMediaDateTimeUseCase` guards; also guard
      `LOCAL_ONLY` GPS UI/editing when `ACCESS_MEDIA_LOCATION` is missing so OS-stripped EXIF does not falsely look
      locationless).
    - Interactive MapLibre pin-picker dialog/sheet (search/pan/tap to place pin, or clear location):
        - **`CLOUD_ONLY` & `SYNCED`:** For `SYNCED` photos (`!isVideo`), obtain `MediaStore.createWriteRequest` **before**
          calling `PUT /api/photos/{cloudId}/item` (matching `RotateMediaUseCase` and `EditMediaDateTimeUseCase`), then
          call `PUT` with `UpdateMediaItemRequestDto(gps = PatchField.Value(GpsEditDto(...))` or `PatchField.SetNull)`
          (note `cloudId` does not change, thumbnails are preserved, and `exiftool` rewrites GPS on disk). Overwrite the
          `SYNCED` local photo copy via `LocalFileOverwriteHelper` so `size_bytes` and BLAKE3 stay identical to the
          server (skipping file overwrite for `SYNCED` videos); evict `full_res_cache`, `share_cache`, and
          `MediaDetailsRepository`, then trigger `MediaRefreshCoordinator` delta sync.
        - **`LOCAL_ONLY`:** Restricted to `ExifInterface`-writable photo MIME types (`JPEG`, `PNG`, `WebP` — disabled
          for `LOCAL_ONLY` videos & `HEIC`/`AVIF`/`GIF` until backed up). Obtain `MediaStore.createWriteRequest`, write
          GPS tags via `ExifInterface.setLatLong` (or on remove, explicitly clear `TAG_GPS_LATITUDE`,
          `TAG_GPS_LATITUDE_REF`, `TAG_GPS_LONGITUDE`, `TAG_GPS_LONGITUDE_REF`, `TAG_GPS_ALTITUDE`,
          `TAG_GPS_ALTITUDE_REF`, `TAG_GPS_DATESTAMP`, `TAG_GPS_TIMESTAMP`, `TAG_GPS_PROCESSING_METHOD`,
          `TAG_GPS_AREA_INFORMATION`, and `TAG_GPS_DOP` to `null`) + `saveAttributes()`, await
          `MediaScannerConnection.scanFile`, update `sizeBytes`, and reset `blake3Hash = null` in Room.

---

## Phase 11: Explore & Collections Places

*(Uploaded & processed server items only.)*

- [ ] **Visited Places (`Collections → Places`, `GET /api/explore/locations`,
  `GET /api/explore/locations/{locationKey}`):**
    - Move `VisitedLocation`, `LocationMediaItem`, and `LocationDetailsResponse` into `common.proto`.
    - Add `optional int64 sort_timestamp` and `optional sint32 timezone_offset_minutes` to `LocationMediaItem` and
      populate both in `server/.../api/explore/locations.rs::get_location`. Sort results newest-first
      `(yearMonth, sortTimestamp, id) DESC` (confirming whether updating `locations.rs`'s `ORDER BY m.sort_timestamp,
      m.id` to `DESC` is also desired for Web's `LocationView.vue`, or sorting client-side) so location grids support
      `BY_MONTH` grouping, date scrubbing, and offline viewer titles.
    - Render the **Visited Places** carousel/overview under `Collections → Places` (after the Map entry card; note
      `get_visited_places` shuffles results with `fastrand::shuffle`, so treat it as a discovery strip rather than a
      deterministically ordered paginated list).
    - Build `LocationDetailScreen` (`LocationDetailRoute(locationKey)`) matching `LocationView.vue`:
        - Top header combining a MapLibre map of photo dots in the area with overlaid location title, clickable
          higher-admin context links (`admin1:<UPPER_COUNTRY>:<name>`, `country:<UPPER_COUNTRY>`), and item count.
        - Detect place scope via `locationKey.startsWith("place:") || locationKey.all { it.isDigit() }` (matching
          `LocationScope::parse`, rather than `LocationView.vue`'s `!includes(':')`). Tapping a dot on the map maps
          numeric `LocationMediaItem.location_id` to `place:<id>` and zooms/navigates directly into that sub-location's
          `LocationDetailRoute` (e.g., tapping a dot in Lelystad while viewing Flevoland navigates to Lelystad).
        - Below the header: `JustifiedMediaGrid` (`BY_MONTH`), `SelectionChrome`, and
          `ViewerSource.Location(locationKey)`.
- [ ] **Explore tab (`MainDestination.EXPLORE`):**
    - Build **Activity Histograms** (`GET /api/explore/histograms`: hour of day, day of week, week of year charts).
    - Add `ratio`, `sort_timestamp`, and `timezone_offset_minutes` to `ExploreMediaItem`
      (`server/.../api/explore/interfaces.rs` & `service.rs::get_explore_table`) so items returned by
      `GET /api/explore/table` can hydrate `TimelineMediaProjection` and size `HeroImageOverlay` cleanly.
    - Build a mobile-friendly **Explore Browser** (`GET /api/explore/table`): sortable card/list browser with sort
      chips (temperature, wind, precipitation, ISO, aperture, focal length, altitude, file size) where tapping an item
      opens `MediaViewerScreen` (`ViewerSource.Explore`, using `TimelineGroupingMode.FLAT` to preserve metric sort
      order).
    - Include an entry card to **Map** (`MapRoute`) (adding the **Endless Location Estimatr** entry card in Phase 13
      once Estimatr is implemented).

---

## Phase 12: Daily Cards & Collection Slideshow Viewer

*(Uploaded & processed server items only.)*

- [ ] **Backend consistency fix (`daily_cards/service.rs` & `generate_daily_cards.rs`):**
    - Currently `get_daily_cards` sets `shown = true` while leaving `card_date = NULL` on dateless cards (`cluster`,
      `person_through_the_years`, `estimatr`), meaning the first client or background worker to call
      `GET /api/daily-cards` hides those cards from other devices.
    - Update `get_daily_cards` to claim dateless cards with `FOR UPDATE SKIP LOCKED` (or an atomic `UPDATE ... WHERE id
      IN (SELECT ... FOR UPDATE SKIP LOCKED) RETURNING ...`) stamping `card_date = target_date, shown = true` (and
      reflecting the stamped `card_date` on `DailyCardResponse`), and skip picking additional dateless cards for any
      `card_type` that already has cards assigned to `target_date` (noting that if a dateless `card_type` rolls `false`
      on `chance`, a subsequent call will re-roll, and `FOR UPDATE SKIP LOCKED` prevents concurrent Web/Android/worker
      requests from double-claiming). Nightly cleanup (`DELETE ... WHERE card_date < today`) continues to purge old days
      while keeping Web, Android foreground, and Android notification checks consistent.
- [ ] **Room Daily Cards cache (`daily_card` table):**
    - Cache `GET /api/daily-cards?date=YYYY-MM-DD` in Room by date (mirroring `web/.../dailyCardStore.ts`), cleaning
      expired dates and calling `POST /api/daily-cards/validate-media` when online to filter out deleted items.
- [ ] **Timeline Daily Cards carousel (`TimelineScreen.kt`, `Style_and_Layout.md §6.3`):**
    - Render a horizontal `LazyRow` at the top of `TimelineScreen` above the first month header for `on_this_day`,
      `cluster`, `person_through_the_years`, and `estimatr` cards (**without** a `×` dismiss button), resolving
      `thumbnailMediaItemId`'s `hasThumbnails` from Room / embedded `payload` items (or `/api/photos/{id}/thumbnail`
      fallback, since `DailyCardResponse` omits `hasThumbnails`).
- [ ] **Full-screen Daily Collection Viewer (`DailyViewerRoute(cardId)`):**
    - Story-style full-screen slideshow for `on_this_day`, `cluster`, and `person_through_the_years` cards: segmented
      top progress bars, tap left/right to navigate, hold/tap to pause, smooth video playback, and an expandable
      collection grid below.
    - Add an **Info** button on the slideshow chrome that pauses playback and opens `MediaInfoPanel` inside a
      `ModalBottomSheet` (fetching details via `MediaDetailsRepository`).

---

## Phase 13: Location Estimatr (Daily Card & Endless Mode)

- [ ] **Backend shared round generator & endless endpoint (`common_services`, `api/routes/daily_cards`):**
    - Extract the round-selection logic (10 km home exclusion zone from `most_frequent_location`, `total_area_sq_km`
      scoring area, random geotagged media SQL) out of `LocationEstimatrCardGenerator` (`estimatr_card.rs`) into
      `common_services`.
    - Add an endless round-generator endpoint (e.g., `GET /api/daily-cards/estimatr/rounds?count=5`) so Endless mode
      works cleanly on both Android and Web while client apps keep round/score state locally.
- [ ] **Location Estimatr UI (`LocationEstimatrScreen`):**
    - Support both daily `estimatr` cards (`DailyViewerRoute`) and **Endless Location Estimatr** (adding the entry card
      in `Explore` and fetching fresh batches of rounds continuously).
    - Interactive MapLibre guessing map: inspect/zoom photo, place guess pin, submit guess, reveal actual location +
      great-circle distance line & round score, and view final multi-round summary (for daily cards) or running
      score/streak (for endless mode).

---

## Phase 14: Daily Card Notifications

- [ ] **Notification preferences & channel:**
    - Add a **Daily Card Notifications** frequency preference (`Off`, `Daily`, `Every few days`, `Weekly`) in DataStore.
    - Create a dedicated notification channel and request the runtime `POST_NOTIFICATIONS` permission (declared in
      `AndroidManifest.xml`, required at runtime on Android 13+ / `minSdk = 35`) when enabling Daily Card
      Notifications in settings, degrading gracefully if denied.
- [ ] **Background notification worker (`WorkManager`):**
    - Schedule periodic `WorkManager` job matching the user's frequency setting to read today's cards (from Phase 12's
      Room cache or `GET /api/daily-cards?date=today`, safe against cross-device theft thanks to Phase 12's `card_date`
      server fix).
    - Pick a highlight card (`on_this_day` → `cluster` → `person_through_the_years` → `estimatr`), load its
      `thumbnailMediaItemId` bitmap via Coil/OkHttp, and post a rich `BigPictureStyle` notification (e.g.,
      `"On this day · 1 year ago"`, cluster title `"Exploring ancient ruins"`, or `"Location Estimatr"`).
- [ ] **Deep link handling (`MainActivity.kt`, `AuthenticatedSession.kt`):**
    - Tapping a notification opens `MainActivity` with the target `cardId` and navigates straight into
      `DailyViewerRoute(cardId)` (looking up the card from Phase 12's Room `daily_card` cache so cold-start launches
      work cleanly, and falling back gracefully if the user is signed out or the card expired).

---

## Phase 15: Account & Unified Settings Page

- [ ] **Replace `AvatarMenuSheet` with one consistent `AccountSettingsRoute` (`MainScreen.kt`,
  `AuthenticatedSession.kt`):**
    - Remove `AvatarMenuSheet.kt`, `MainUiState.isAvatarMenuOpen`, `MainViewModel.setAvatarMenuOpen`, and
      `BackupSettingsRoute` (retiring/folding `BackupSettingsScreen` into this unified hierarchy and removing the route
      from `NavRoutes.kt` / `AuthenticatedSession.kt`); tapping the top-right user avatar navigates directly to
      **`AccountSettingsRoute`**.
    - Keep `AccountSettingsScreen` as the single top-level Account & Settings hub, linking into focused sub-pages
      (`BackupOptionsRoute`, `BackupDeviceFoldersRoute`, `UploadActivityRoute`, `FreeUpSpaceRoute`) without duplicating
      controls between `AccountSettingsScreen` and `BackupSettingsScreen`.
- [ ] **Account & Sync section:**
    - User avatar, name, email, server URL, live connection status (`NetworkMonitor` / `SyncState`), and **Sign Out**.
    - Remove the redundant `"Sync Library Now"` button (pull-to-refresh handles delta sync) and provide **Force full
      resync** (`syncNow(forceFullSnapshot = true)`) for out-of-sync recovery.
- [ ] **Backup & Device Storage section:**
    - Master auto-backup toggle, live upload status summary card linking to `UploadActivityRoute`, `"Back up now"` /
      `"Retry"`, **Backup options & device folders** (`BackupOptionsRoute` / `BackupDeviceFoldersRoute`), **Mobile data /
      While charging** constraints, and **Free up space** (`FreeUpSpaceRoute`).
- [ ] **Server Storage Overview (`GET /api/storage/summary`):**
    - Move `StorageSummaryResponse` into `common.proto`.
    - Display server media folder and app-data disk usage overview (explicitly omitting Large & Blurry review screens,
      which remain web-only; note `media_folder_size_bytes` and `app_data_folder_size_bytes` reflect global server disk
      usage across all users, and `get_storage_summary` also computes `large_*`/`blurry_*` queries on each call—either
      display those user summary numbers too or consider a lightweight query flag if `blurry_task` is slow on large
      libraries).
- [ ] **App Preferences & Local Caches:**
    - Default timeline grid scale (synced with Phase 6 pinch-to-zoom).
    - Default cloud video quality (Wi-Fi vs. metered), playback speed, loop toggle (synced with `VideoPreferencesStore`),
      and Motion Photo autoplay toggle (Phase 16).
    - Daily card notification frequency selector (Phase 14).
    - Local cache size readouts + clear buttons for Coil `image_cache` and `full_res_cache` (without touching
      `share_cache` active transfers or Room sync state).

---

## Phase 16: Motion Photos & 3D Panoramas

- [ ] **Motion Photos (`MediaViewerScreen`, `FullMediaItemDto`):**
    - Extend `FullMediaItemDto` (`MediaFeaturesDto`) to deserialize `is_motion_photo` and
      `motion_photo_presentation_timestamp` (already selected by `MediaItemStore::find_by_id`).
    - Play Motion Photo video in `MediaViewerScreen` when enabled (and via hold/toggle pill on the still frame),
      coordinating `ZoomablePhotoPage` on `settledPage` with the viewer's shared `ExoPlayer` lifecycle (`isVideo == false`
      items still need vertical-drag pause, `ON_STOP` pause, and `stopAndClear()` on swipe away):
        - For `CLOUD_ONLY` items: stream `${BASE_URL}/thumbnails/{cloudId}/motion.mp4` (`mediaItemService.getMotionVideo`)
          only when `item.hasThumbnails == true` (handling HTTP `404` silently since `generate_motion_thumbs` may return
          `false` without producing `motion.mp4`), converting `motion_photo_presentation_timestamp` from **microseconds**
          to **milliseconds** (`ts / 1_000L`, or stopping at `duration / 2` if unset).
        - For `LOCAL_ONLY` / `SYNCED` items: parse Android XMP (`Container:Directory` `Item:Semantic="MotionPhoto"` +
          `Item:Length` as well as legacy `MicroVideoOffset` via `ExifInterface.TAG_XMP`) and feed the embedded MP4 byte
          range to `ExoPlayer` via a custom Media3 `BaseDataSource` (`androidx.media3.datasource.DataSource`, falling
          back to server `motion.mp4` when `SYNCED` and `hasThumbnails == true` if XMP parsing is unavailable).
- [ ] **3D Panoramas (`MediaViewerScreen`, `FullMediaItemDto.panoramaConfig` — Native OpenGL ES / Filament only):**
    - Attempt a native **OpenGL ES / Filament** equirectangular/cubemap panorama renderer using
      `FullMediaItemDto.panoramaConfig` (already included in `/api/photos/{cloudId}/item`, with `/pano-config` as
      fallback if needed; explicitly **no `WebView`**), toggling between flat zoom and 3D mode inside
      `MediaViewerPager`.
    - *Scope fallback:* If native OpenGL ES / Filament panorama rendering proves overly complex or unreliable for
      cubemap/tile configs, drop 3D panorama mode and continue rendering panoramas as standard zoomable photos.

---

## Phase 17: Google Cast

*(Supports local and cloud media via a phone-hosted LAN HTTP proxy; `ACCESS_LOCAL_NETWORK` permission for API 37 is
already declared in `AndroidManifest.xml`.)*

- [ ] **Cast SDK & MediaRouter integration (`play-services-cast-framework`, `media3-cast`):**
    - Request `ACCESS_LOCAL_NETWORK` at runtime on API 37+ before Cast discovery/proxy use.
    - Guard Cast `OptionsProvider` `<meta-data>` / `CastContext` initialization with `GoogleApiAvailability`
      (`ConnectionResult.SUCCESS`) so devices without Google Play Services gracefully hide the Cast button and never
      crash.
    - Run a `mediaPlayback` foreground service (paired with a `MediaSession`) while a Cast session is active so Android
      does not kill the phone-hosted LAN HTTP proxy when the screen locks or the app goes to the background.
    - Add Cast button to `MediaViewerScreen` chrome (and optionally top bar while an active Cast session is running).
    - Support casting still photos and videos with remote play/pause/seek controls, syncing active viewer swipes to the
      receiver, and handling disconnects cleanly.
- [ ] **Phone-hosted LAN HTTP media proxy:**
    - Serve Cast-compatible streams from a lightweight LAN HTTP server bound to `0.0.0.0` (protected by a random
      per-session URL token, supporting `HTTP 206 Partial Content`, `Accept-Ranges: bytes`, `Content-Length`, and
      `Content-Type` for video seeking) backed by `ContentResolver` (for `LOCAL_ONLY` / `SYNCED`) and upstream
      `OkHttpClient` fetches (for `CLOUD_ONLY` — handling session cookies, Tailscale/VPN routing, and self-signed TLS
      transparently, using Cast-compatible JPEG photos via `/api/photos/{id}/thumbnail?size=1440` or `/download` and
      Range-proxied video).
    - *(Optional later optimization: short-lived signed Cast URLs on the server for direct server-to-receiver `CLOUD_ONLY`
      video streaming.)*

---

## Phase 18: Default Gallery App, Lock-Screen Camera & Share-to-Upload

- [ ] **Default gallery & external media viewing (`AndroidManifest.xml`, `MainActivity.kt`):**
    - Register `<intent-filter>`s for `android.intent.action.VIEW`, `com.android.camera.action.REVIEW`, and
      `android.provider.MediaStore.ACTION_REVIEW` (`image/*`, `video/*`) so Ruurd Photos can act as a default gallery
      handler for external `content://` / `file://` URIs.
    - Render external review/view intents in a dedicated standalone viewer flow (supporting zoom, video playback, share,
      and optional delete/edit where URI permissions permit).
- [ ] **Lock-screen secure camera mode (`MediaStore.ACTION_REVIEW_SECURE` & `KeyguardManager`):**
    - Register `MediaStore.ACTION_REVIEW_SECURE` on a dedicated `SecureReviewActivity` (or isolated `Activity` with
      `taskAffinity=""`) rather than `MainActivity`, calling `setShowWhenLocked(true)` dynamically only when locked (never
      unconditionally in `AndroidManifest.xml`) so an already-running `MainActivity` task/session can never surface
      behind the lock screen.
    - When locked, **strictly isolate** the viewer to only the explicit `Uri`(s) passed by the camera intent (supporting
      multi-capture `ClipData` / `ArrayList` extras if provided): do not query Room's library, do not open
      `MainScreen` / timeline / albums / settings, and require unlocking via
      `KeyguardManager.requestDismissKeyguard()` before any transition into the full app.
- [ ] **Receive Share-to-Upload (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`):**
    - Register share-target `<intent-filter>`s for `image/*` and `video/*` so users can share media from other apps to
      Ruurd Photos to back it up via `UploadWorker` / TUS upload.
    - Copy incoming shared URIs immediately into **private app staging** (`filesDir/shared_uploads/`) before the
      caller's temporary read grant expires (avoiding duplicate gallery copies in `MediaStore`), exempt staged-share
      queue rows from `UploadQueueDao.pruneOrphaned`, support staged `file://` reads in `Blake3Hasher` /
      `TusUploadClient`, handle `media == null` (via a staged-share flag/branch) in `UploadQueueRunner`,
      `UploadQueueDao.observeQueueDetails()`, and `SyncTimelineUseCase` (`check-hashes` reconciliation without
      `PassTwoReconciler` requiring a `media_item` row), delete the staged file + queue row on `check-hashes` ingest
      confirmation as well as on individual cancel, "clear failed", and `clearSessionData()` sign-out, and handle
      incoming share-to-upload intents cleanly when signed out (routing to sign-in or notifying the user instead of
      queuing into an unauthenticated Room session).
