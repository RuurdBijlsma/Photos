# Mobile App Roadmap (Phases 5.5–16)

Refined implementation plan for the remaining features on Android (`minSdk = 35`, `targetSdk = 37`), aligned with the
current Android, backend (`server/`), and web (`web/`) codebases.


----

To be added

* motion photo support in media viewer
* 3d panorama support, if reasonably possible

---

## Explicit Exclusions

- **Dynamic theme engine:** Keep existing Android Material 3 dynamic color (`dynamicLightColorScheme` /
  `dynamicDarkColorScheme`) + `LocalSemanticColors`.
- **Pets:** Do not implement pet detection/filtering (rename `"People and pets"` in `CollectionsTabContent.kt` to
  `"People"`).
- **Server Large & Blurry storage review (`StorageReviewView`):** Keep web-only (mobile includes only the Server Storage
  Overview summary).

## Shared Foundations Across Phases

- Reuse `JustifiedMediaGrid`, `SelectionChrome`, and a shared `SimpleTimelineItem` → `TimelineMediaProjection`
  Room-hydration mapper (`MediaRepository` lookup when owned for local playback/zoom, falling back to `CLOUD_ONLY`
  projection) across all new collection screens.
- **`TimelineGroupingMode.BY_MONTH`** for chronological collections (`People`, `Camera`, `Location`, date-sorted
  `Search`, date-sorted `Map` selections) with year/month `TimelineScrubber` and `FloatingDatePillOverlay`.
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

- [ ] **Stackable viewer overlay (`AuthenticatedSession.kt`, `SessionViewModelStoreHolder.kt`):**
    - Replace the single `viewerLaunch` slot and single `viewerStore` in `SessionViewModelStoreHolder` with a per-
      `NavBackStackEntry` viewer state stack (`entryId -> ViewerLaunchRequest` + `Map<String, ViewModelStore>`).
    - When navigating out of `MediaViewerScreen` to another route (`AlbumDetailRoute`, `PersonDetailRoute`,
      `CameraDetailRoute`, `LocationDetailRoute`, `MapRoute`, `Search`), **suspend** the current `NavBackStackEntry`'s
      viewer state instead of calling `viewerLaunch = null` and `clearViewerStore()`.
    - When the user presses **Back** from that pushed destination, `NavHost` pops back to the spawning
      `NavBackStackEntry` and immediately restores its viewer overlay at the active `mediaId` (supporting multi-hop
      chains like `Timeline → Viewer → Album → Viewer → Person → Back → Viewer → Album → Back → Viewer → Timeline`).
    - Clear a viewer `ViewModelStore` only when its viewer is actually dismissed (or its owning `NavBackStackEntry` is
      popped).
- [ ] **Preserve predictive back end-to-end:**
    - Keep `NavHost`'s `predictivePopEnterTransition` / `predictivePopExitTransition` active for all pushed routes (
      returning into the restored viewer cleanly).
    - Replace `BackHandler` in `MediaViewerScreen.kt` with `PredictiveBackHandler` so system edge-back gestures
      interactively shrink/fade `MediaViewerScreen` over the live underlying grid and cancel smoothly if the user aborts
      the gesture.
- [ ] **Jump to Timeline (`ViewerTopBar.kt`):**
    - When `source != ViewerSource.Timeline`, make the top-center date/time pill in `ViewerTopBar` tappable (with a
      subtle visual cue such as a small chevron/underline).
    - Tapping it **pops back to root `MainRoute`** (`navController.popBackStack<MainRoute>(inclusive = false)`), clears
      the viewer stack, switches `MainViewModel` to `MainDestination.PHOTOS`, and scrolls/highlights the active
      `mediaId` in `timelineListState` (popping to root avoids duplicating `MainViewModel`/`TimelineViewModel` memory
      and prevents circular `Timeline → Album → Timeline` back stacks).

---

## Phase 6: Timeline Pinch-to-Zoom & Shared Remote Collection Plumbing

- [ ] **Pinch-to-zoom timeline grid scale (`JustifiedMediaGrid`, `CalculateTimelineLayoutUseCase`):**
    - Support two-finger pinch gestures on `JustifiedMediaGrid` (starting with `TimelineScreen`, disabled during active
      `isSelectionMode` or `isScrubbing`) to step smoothly between 4 scale modes:
        1. **Small squares** (compact uniform square grid, higher column count)
        2. **Normal squares** (larger uniform square grid)
        3. **Justified small** (dense justified rows — current default)
        4. **Justified big** (tall justified rows)
    - Extend `CalculateTimelineLayoutUseCase` / `TimelineLayoutParams` with a square-grid partitioning mode alongside
      justified rows (keeping `TimelineListItem` / `TimelineRowUiItem` structure, `2.dp` gaps, and `24.dp` outer
      month/section block corners intact).
    - Persist the chosen grid scale in DataStore and anchor scroll position on the focal visible media item across mode
      transitions.
- [ ] **Shared remote-collection viewer plumbing:**
    - Add a shared `SimpleTimelineItem` → `TimelineMediaProjection` Room-hydration mapper and reusable remote
      `TimelineProjectionSource` + `ViewerSource` variants (`Camera`, `Bin`, `Person`, `Search`, `Location`, `Map`) so
      every collection grid supports `MediaViewerScreen` transitions and `SelectionChrome` multi-select.

---

## Phase 7: Collections — Cameras & Bin

- [ ] **Backend fixes required for Bin (consistent for Web & Android):**
    - Update `GET /api/photos/{id}/item` (`MediaItemStore::find_by_id` / `get_full_item_handler`) so soft-deleted
      items (`deleted = true`) still return metadata **when `item.user_id == user.id`** (while keeping them hidden from
      non-owner shared-album collaborators), fixing the `/item` `404` bug in Bin for both Android and Web (
      `ViewPhoto.vue`).
    - Populate `sort_timestamp` and `timezone_offset_minutes` in `trash/service.rs::get_trash_items` (
      `SimpleTimelineItem`) so trashed items display accurate local capture timestamps in `ViewerTopBar` /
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
    - Build `BinScreen` (`BinRoute`) listing soft-deleted server items with `JustifiedMediaGrid` (
      `TimelineGroupingMode.FLAT`, matching server `sort_timestamp DESC` order), `SelectionChrome` multi-select, and
      `ViewerSource.Bin` (hiding/adapting inappropriate viewer actions like `Add to album`, `Rotate`, `Reprocess`, and
      `Copy`/`Share` if restricted, while enabling `Restore` and `Delete permanently`).
    - Support single and batch **Restore** and **Delete permanently** (with confirmation), syncing restored/purged items
      back to Room via `MediaRefreshCoordinator` / `SyncTimelineUseCase` so restored items reappear in the timeline
      immediately (and re-linking reverted `LOCAL_ONLY` copies cleanly).

---

## Phase 8: Collections — People

- [ ] **Collections tab updates (`CollectionsTabContent.kt`):**
    - Rename `"People and pets"` placeholder to `"People"`.
    - Add a horizontal `LazyRow` carousel of people (`PersonInfo` face thumbnails, names, `"View all"` → `PeopleRoute`).
- [ ] **Backend enrichment (`GET /api/photos/{id}/item`):**
    - Move `PersonInfo`, `ListPeopleResponse`, `FullPersonMediaResponse` into `common.proto`.
    - Enrich `MediaItemWithAlbums` / `get_full_item_handler` with recognized **people** in the photo (`id`, `name`,
      `face_thumb_id`) so `MediaInfoPanel` can display clickable person chips that open `PersonDetailRoute`.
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
    - Body using `JustifiedMediaGrid` (`BY_MONTH`), `SelectionChrome`, and `ViewerSource.Person(personId)`.

---

## Phase 9: Search, Filters & Find Similar Images

- [ ] **Move search protos to `common.proto`:**
    - Move `SearchResponse`, `SuggestionType`, `SearchSuggestion`, `SearchSuggestionsResponse` into `common.proto`.
- [ ] **Wire `MainDestination.SEARCH` (`GET /api/search`, `/api/search/suggestions`, `/api/search/suggestions/random`,
  `/api/search/params`):**
    - Search bar with live autocomplete suggestions (`SEARCH`, `ALBUM`, `PERSON`, `LOCATION`) and random suggestion
      placeholder hint (`GET /api/search/suggestions/random`).
    - **Navigation rule:** Tapping an `ALBUM`, `PERSON`, or `LOCATION` suggestion navigates directly to
      `AlbumDetailRoute`, `PersonDetailRoute`, or `LocationDetailRoute`; tapping a `SEARCH` suggestion or submitting
      from the keyboard always executes `GET /api/search` with that query text (even if it matches a
      person/album/location name).
    - Sort mode toggle between **Relevancy** (`TimelineGroupingMode.FLAT`) and **Date** (
      `TimelineGroupingMode.BY_MONTH`).
- [ ] **Search filters (Web parity via `GET /api/search/params`):**
    - Filter sheet / chips for:
        - **Start & end datetime** range picker
        - **People** multi-select + `allFacesRequired` toggle
        - **Country** multi-select
        - **Media type** (`All`, `Photo`, `Video`, `Panorama`)
        - **Exclude query** (`negativeQuery`)
- [ ] **Find similar images (`GET /api/search/by-media-items/{mediaItemIds}`):**
    - Add **"Find similar images"** to `MediaViewerScreen`'s top-right `⋮` menu (for cloud-backed items) and
      `SelectionChrome` multi-select action row, launching `Search` pre-seeded in similarity mode (`mode = similar`,
      `ids = ...`) with filter/sort support.
- [ ] **Viewer & multi-select integration:**
    - Open search and find-similar results in `MediaViewerScreen` (`ViewerSource.Search`) with full `SelectionChrome`
      actions (Share, Add to album, Bin, Find similar).

---

## Phase 10: Map & Viewer Info Mini-Map

small edit to this phase:

* explore tab should also get a link to the map.

- [ ] **MapLibre Android SDK setup:**
    - Integrate **MapLibre Android SDK** (keeping self-hosting 100% free with zero API keys).
    - Configure map styles matching `web/src/vues/components/map/BaseMap.vue` (OpenFreeMap Liberty for light mode,
      VersaTiles Eclipse/Dark for dark mode, plus optional satellite/terrain style toggle).
- [ ] **Collections → Places entry:**
    - Add a **Places** section in `CollectionsTabContent` with **Map** as the first entry card (`MapRoute`). (Explore
      tab does not host the map.)
- [ ] **Full Map screen (`MapRoute`, `GET /api/photos/geo?includeTimestamps=true`):**
    - Move `MapPhotoItem` and `MapPhotosResponse` into `common.proto` (`includeTimestamps=true` is already implemented
      in `media_item_store.rs`).
    - Render GeoJSON marker clustering, dot layer, and heatmap toggle using native MapLibre layers.
    - Add a date range filter control (reusing the Search date range picker component).
    - Add an expandable bottom sheet listing items in the current map viewport or tapped cluster using
      `JustifiedMediaGrid` (`BY_MONTH`), `SelectionChrome`, and `ViewerSource.Map`.
- [ ] **Media Info Panel mini-map (`MediaInfoSections.kt`):**
    - Embed a compact MapLibre mini-map card inside `MediaLocationSection` when `latitude`/`longitude` are present,
      keeping `"Open in Maps"` (`geo:` intent) and tapping the mini-map card to navigate into `MapRoute(lat, lon)`
      centered on that photo (pushing cleanly onto the Phase 5.5 navigation stack).

---

## Phase 11: Explore & Collections Places

- [ ] **Visited
  Places (`Collections → Places`, `GET /api/explore/locations`, `GET /api/explore/locations/{locationKey}`):**
    - Move `VisitedLocation`, `LocationMediaItem`, and `LocationDetailsResponse` into `common.proto`.
    - Add `optional int64 sort_timestamp` and `optional sint32 timezone_offset_minutes` to `LocationMediaItem` (and
      populate both in `server/.../api/explore/locations.rs::get_location`) so location grids support `BY_MONTH`
      grouping, date scrubbing, and offline viewer titles.
    - Render the **Visited Places** carousel/overview under `Collections → Places` (after the Map entry card).
    - Build `LocationDetailScreen` (`LocationDetailRoute(locationKey)`) matching `LocationView.vue`:
        - Top header combining a MapLibre map of photo dots in the area with overlaid location title, clickable
          higher-admin context links (`admin1:<country>:<name>`, `country:<code>`), and item count.
        - Tapping a dot on the map zooms/navigates directly into that sub-location's `LocationDetailRoute` (e.g.,
          tapping a dot in Lelystad while viewing Flevoland navigates to Lelystad).
        - Below the header: `JustifiedMediaGrid` (`BY_MONTH`), `SelectionChrome`, and
          `ViewerSource.Location(locationKey)`.
- [ ] **Explore tab (`MainDestination.EXPLORE`):**
    - Build **Activity Histograms** (`GET /api/explore/histograms`: hour of day, day of week, week of year charts).
    - Build a mobile-friendly **Explore Browser** (`GET /api/explore/table`): sortable card/list browser with sort
      chips (temperature, wind, precipitation, ISO, aperture, focal length, altitude, file size) where tapping an item
      opens `MediaViewerScreen` (`ViewerSource.Explore`).
    - Add an entry card/link to **Endless Location Estimatr** (Phase 13).

---

## Phase 12: Daily Cards & Collection Slideshow Viewer

- [ ] **Backend consistency fix (`daily_cards/service.rs` & `generate_daily_cards.rs`):**
    - Currently `get_daily_cards` sets `shown = true` while leaving `card_date = NULL` on dateless cards (`cluster`,
      `person_through_the_years`, `estimatr`), meaning the first client or background worker to call
      `GET /api/daily-cards` hides those cards from other devices.
    - Update `get_daily_cards` to stamp `card_date = target_date, shown = true` when picking dateless cards for
      `target_date`, and skip picking additional dateless cards for any `card_type` / `target_date` already assigned for
      `target_date`. Nightly cleanup (`DELETE ... WHERE card_date < today`) continues to purge old days while keeping
      Web, Android foreground, and Android notification checks consistent.
- [ ] **Room Daily Cards cache (`daily_card` table):**
    - Cache `GET /api/daily-cards?date=YYYY-MM-DD` in Room by date (mirroring `web/.../dailyCardStore.ts`), cleaning
      expired dates and calling `POST /api/daily-cards/validate-media` when online to filter out deleted items.
- [ ] **Timeline Daily Cards carousel (`TimelineScreen.kt`, `Style_and_Layout.md §6.3`):**
    - Render a horizontal `LazyRow` at the top of `TimelineScreen` above the first month header for `on_this_day`,
      `cluster`, `person_through_the_years`, and `estimatr` cards (**without** a `×` dismiss button).
- [ ] **Full-screen Daily Collection Viewer (`DailyViewerRoute(cardId)`):**
    - Story-style full-screen slideshow for `on_this_day`, `cluster`, and `person_through_the_years` cards: segmented
      top progress bars, tap left/right to navigate, hold/tap to pause, smooth video playback, and an expandable
      collection grid below.
    - Add an **Info** button on the slideshow chrome that pauses playback and opens `MediaInfoPanel` in a
      `ModalBottomSheet` (fetching details via `MediaDetailsRepository`).

---

## Phase 13: Location Estimatr (Daily Card & Endless Mode)

- [ ] **Backend shared round generator & endless endpoint (`common_services`, `api/routes/daily_cards` or `explore`):**
    - Extract the round-selection logic (10 km home exclusion zone from `most_frequent_location`, `total_area_sq_km`
      scoring area, random geotagged media SQL) out of `LocationEstimatrCardGenerator` (`estimatr_card.rs`) into
      `common_services`.
    - Add an endless round-generator endpoint (e.g., `GET /api/daily-cards/estimatr/rounds?count=5`) so Endless mode
      works cleanly on both Android and Web while client apps keep round/score state locally.
- [ ] **Location Estimatr UI (`LocationEstimatrScreen`):**
    - Support both daily `estimatr` cards (`DailyViewerRoute`) and **Endless Location Estimatr** (launched from
      `Explore`, fetching fresh batches of rounds continuously).
    - Interactive MapLibre guessing map: inspect/zoom photo, place guess pin, submit guess, reveal actual location +
      great-circle distance line & round score, and view final multi-round summary (for daily cards) or running
      score/streak (for endless mode).

---

## Phase 14: Daily Card Notifications

- [ ] **Notification preferences & channel:**
    - Add a **Daily Card Notifications** frequency preference (`Off`, `Daily`, `Every few days`, `Weekly`) in DataStore.
    - Create a dedicated notification channel (`POST_NOTIFICATIONS` permission is already declared in
      `AndroidManifest.xml`).
- [ ] **Background notification worker (`WorkManager`):**
    - Schedule periodic `WorkManager` job matching the user's frequency setting to read today's cards (from Phase 12's
      Room cache or `GET /api/daily-cards?date=today`, safe against cross-device theft thanks to Phase 12's `card_date`
      server fix).
    - Pick a highlight card (`on_this_day` → `cluster` → `person_through_the_years` → `estimatr`), load its
      `thumbnailMediaItemId` bitmap via Coil/OkHttp, and post a rich `BigPictureStyle` notification (e.g.,
      `"On this day · 1 year ago"`, cluster title `"Exploring ancient ruins"`, or `"Location Estimatr"`).
- [ ] **Deep link handling (`MainActivity.kt`, `AuthenticatedSession.kt`):**
    - Tapping a notification opens `MainActivity` with the target `cardId` and navigates straight into
      `DailyViewerRoute(cardId)` (falling back gracefully if the user is signed out or the card expired).

---

## Phase 15: Account & Settings Page (Replacing `AvatarMenuSheet`)

- [ ] **Replace `AvatarMenuSheet` (`AuthenticatedSession.kt`, `MainScreen.kt`, `PhotosTopBar.kt`):**
    - Remove `AvatarMenuSheet` modal sheet; tapping the top-right user avatar navigates directly to *
      *`AccountSettingsRoute`**.
- [ ] **Account & Sync section:**
    - User avatar, name, email, server URL, live connection status (`NetworkMonitor` / `SyncState`), and **Sign Out**.
    - **Force full resync** button (`syncNow(forceFullSnapshot = true)`), preserving full-snapshot recovery while
      pull-to-refresh remains a fast delta sync.
- [ ] **Backup & Device Storage section:**
    - Live upload status summary card linking to `UploadActivityRoute`.
    - Quick entries to **Backup settings** (`BackupSettingsRoute`) and **Free up space** (`FreeUpSpaceRoute`).
- [ ] **Server Storage Overview (`GET /api/storage/summary`):**
    - Move `StorageSummaryResponse` into `common.proto`.
    - Display server media folder and app-data disk usage overview (explicitly omitting Large & Blurry review screens,
      which remain web-only).
- [ ] **App Preferences & Local Caches:**
    - Default timeline grid scale (synced with Phase 6 pinch-to-zoom).
    - Default cloud video quality (Wi-Fi vs. metered), playback speed, and loop toggle (synced with
      `VideoPreferencesStore`).
    - Daily card notification frequency selector (Phase 14).
    - Local cache size readouts + clear buttons for Coil `image_cache` and `full_res_cache` (without touching
      `share_cache` active transfers or Room sync state).

---

## Phase 16: Default Gallery App, Lock-Screen Camera & Share-to-Upload

- [ ] **Default gallery & external media viewing (`AndroidManifest.xml`, `MainActivity.kt`):**
    - Register `<intent-filter>`s for `android.intent.action.VIEW`, `com.android.camera.action.REVIEW`, and
      `android.provider.MediaStore.ACTION_REVIEW` (`image/*`, `video/*`) so Ruurd Photos can act as a default gallery
      handler for external `content://` / `file://` URIs.
    - Render external review/view intents in a dedicated standalone viewer flow (supporting zoom, video playback, share,
      and optional delete/edit where URI permissions permit).
- [ ] **Lock-screen secure camera mode (`MediaStore.ACTION_REVIEW_SECURE` & `KeyguardManager`):**
    - Register `MediaStore.ACTION_REVIEW_SECURE` and inspect `KeyguardManager.isKeyguardLocked` on launch.
    - When locked, **strictly isolate** the viewer to only the explicit `Uri`(s) passed by the camera intent (supporting
      multi-capture `ClipData` / `ArrayList` extras if provided): do not query Room's library, do not open `MainScreen`
      /timeline/albums/settings, and require unlocking via `KeyguardManager.requestDismissKeyguard()` before any
      transition into the full app.
- [ ] **Receive Share-to-Upload (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`):**
    - Register share-target `<intent-filter>`s for `image/*` and `video/*` so users can share media from other apps to
      Ruurd Photos to back it up via `UploadWorker` / TUS upload (copying transient shared content URIs safely into app
      staging before uploading if the caller's read grant is temporary, and authenticating/queuing cleanly).
