# Mobile App Roadmap (Phases 6–12)

High-level implementation plan for the remaining features from `high-level.md`.

## Explicit Exclusions

- **Dynamic theme engine:** Keep existing Android Material 3 dynamic color (`dynamicLightColorScheme` /
  `dynamicDarkColorScheme`) + `LocalSemanticColors`.
- **Pets:** Do not implement pet detection/filtering (rename existing `"People and pets"` placeholders to `"People"`).

## Shared Foundations Across Phases

- Reuse `JustifiedMediaGrid`, `SelectionChrome`, and a shared `SimpleTimelineItem` Room-hydration mapper (
  `MediaRepository` lookup with `CLOUD_ONLY` fallback) across all new collection screens.
- **`TimelineGroupingMode.BY_MONTH`** for chronological collections (`People`, `Camera`, `Location`, date-sorted `Map`
  selections) with year/month scrubber and `FloatingDatePillOverlay`.
- **`TimelineGroupingMode.FLAT`** for non-chronological collections (`Search` by relevancy, `Bin` if ordered by deletion
  date, or ranked lists) with thumb-only scrubber and `isScrubbing` Coil cache gating.
- Move required protobuf messages (`SearchResponse`, `PersonInfo`, `CameraInfo`, `MapPhotosResponse`, `VisitedLocation`,
  `LocationDetailsResponse`, etc.) from `web.proto` into `common.proto` as each phase is built, keeping `web` and
  `android` proto files in sync.

---

## Phase 6: Timeline Pinch-to-Zoom & Shared Collection Infra

- [ ] **Pinch-to-zoom timeline grid scale:**
    - Support two-finger pinch gestures on `JustifiedMediaGrid` (starting with `TimelineScreen`) to smoothly step
      between 4 scale modes:
        1. **Small squares** (compact uniform square grid)
        2. **Normal squares** (larger uniform square grid)
        3. **Justified small** (dense justified rows - current default)
        4. **Justified big** (tall justified rows)
    - Extend `CalculateTimelineLayoutUseCase` with a square-grid partitioning mode alongside justified rows, persist the
      selected scale in DataStore, and keep scroll position anchored on the focal item across mode transitions.
- [ ] **Shared remote-collection viewer plumbing:**
    - Add reusable `TimelineProjectionSource` and `ViewerSource` support for remote/ephemeral item lists (`People`,
      `Camera`, `Search`, `Location`, `Map`, `Bin`) so tapping any grid tile opens `MediaViewerScreen` with transitions
      and multi-select intact.

---

## Phase 7: Collections — People, Cameras & Bin

- [ ] **Collections tab updates (`CollectionsTabContent`):**
    - Rename `"People and pets"` to `"People"` and wire the people carousel + `"View all"`.
    - Add `"Cameras"` and `"Bin"` entries/sections in Collections (and optionally link `"Bin"` from `AvatarMenuSheet`).
- [ ] **People (`GET /api/people`, `GET /api/people/{id}`):**
    - People overview grid (`PersonInfo` face thumbnails, names, photo counts) with search/filter for named vs. unnamed
      clusters.
    - Person detail screen using `JustifiedMediaGrid` (`BY_MONTH`) + `ViewerSource`.
    - Rename person (`PATCH /api/people/{id}`), merge duplicate person clusters (`POST /api/people/{id}/merge`), and
      unmerge (`POST /api/people/{id}/unmerge`).
    - long press -> drag/drop to merge people on view all persons page
    - on the person view, allow unmerge. similar to how web does it. See web implementation
- [ ] **Cameras (`GET /api/camera`, `GET /api/camera/{make}/{model}`):**
    - Cameras overview list/grid showing make, model, photo count, and cover thumbnail.
    - Camera detail screen using `JustifiedMediaGrid` (`BY_MONTH`) + `ViewerSource`.
- [ ] **Bin (`GET /api/trash`, `POST /api/trash/restore`, `DELETE /api/trash/hard-delete`):**
    - Bin screen showing soft-deleted server items with multi-select support.
    - Actions to **Restore** items back to the library or **Delete permanently** (single and batch), triggering timeline
      delta sync / Room updates so restored items reappear immediately.

---

## Phase 8: Search & Filters

- [ ] **Wire `MainDestination.SEARCH` (`GET /api/search`, `/api/search/suggestions`, `/api/search/params`):**
    - Search bar with live autocomplete suggestions (`SEARCH`, `ALBUM`, `PERSON`, `LOCATION`) and random suggestion
      placeholder (`GET /api/search/suggestions/random`).
    - Sort mode toggle between **Relevancy** (`TimelineGroupingMode.FLAT`) and **Date** (`BY_MONTH` / chronological).
- [ ] **Search Filters (Web Parity):**
    - Filter sheet / chips populated via `GET /api/search/params`:
        - **Start & end datetime** range picker
        - **People** multi-select (with optional match-all-faces toggle)
        - **Country** multi-select
        - **Media type** (`All`, `Photo`, `Video`, `Panorama`)
        - **Exclude query** (`negativeQuery`)
- [ ] **Viewer & Multi-Select Integration:**
    - Open search results directly in `MediaViewerScreen` (`ViewerSource.Search`) and support `SelectionChrome`
      actions (Share, Add to album, Bin).

---

## Phase 9: Map & Viewer Info Mini-Map

TODO: is maplibre the best map type? What about other options / a more native android map? Idk what's available. Do want
to keep it free for self-hosters though.

lets add the link to the map page in explore tab, as the first item under places.

---

- [ ] **Map SDK setup:**
    - Integrate MapLibre Android SDK (with map style matching the app's light/dark theme).
- [ ] **Full Map Screen (`GET /api/photos/geo?includeTimestamps=true`):**
    - Display geotagged library items with marker clustering and heatmap toggle.
    - Date range filter bar to scope visible map items.
    - Expandable bottom sheet listing photos in the current viewport or selected cluster using `JustifiedMediaGrid` (
      `BY_MONTH`) and `ViewerSource.Map`.
- [ ] **Media Viewer Info Sheet Mini-Map:**
    - Embed a compact mini-map card inside `MediaInfoPanel` when `latitude`/`longitude` are present, keeping
      `"Open in Maps"` and tapping through to the in-app Map centered on that photo.

---

## Phase 10: Explore & Location Pages

- [ ] **Wire `MainDestination.EXPLORE` (Web `ExploreView` parity):**
    - **Visited Places** section (`GET /api/explore/locations`) linking to Location detail pages.
    - **Activity Histograms** (`GET /api/explore/histograms`: hour of day, day of week, week of year charts).
    - **Explore Table / Highlights** (`GET /api/explore/table` with sortable metadata facets such as temperature,
      altitude, ISO, aperture, focal length, and file size) with tap-to-view support.
- [ ] **Location Detail Screen (`GET /api/explore/locations/{locationKey}`):**
    - Include `sort_timestamp` and `timezone_offset_minutes` on `LocationMediaItem` (or reuse `SimpleTimelineItem`) in
      `common.proto` so location grids render with `JustifiedMediaGrid` (`BY_MONTH`), `TimelineScrubber`, and
      `ViewerSource.Location`.

---

## Phase 11: Daily Cards & Location Estimatr

- [ ] **Timeline Daily Cards Carousel (`GET /api/daily-cards`):**
    - Render a horizontal card strip at the top of `TimelineScreen` (matching `Style_and_Layout.md` §6.3) with card
      cover thumbnails, titles/subtitles, and local dismiss state.
    - Validate media / handle `cluster`, `on_this_day`, `person_through_the_years`, and `estimatr` card types.
- [ ] **Daily Collection Viewer:**
    - Full-screen story-style slideshow viewer (segmented top progress bars, tap left/right to navigate, hold/tap to
      pause, video playback) with a scrollable `JustifiedMediaGrid` below and viewer launch support.
- [ ] **Location Estimatr Game (`estimatr` card type):**
    - Native Compose + MapLibre guessing game: inspect the photo, place a pin on the world map, submit guess, view
      distance/score against the actual location, and track multi-round completion.

---

## Phase 12: App Settings Screen

- [ ] **Settings Screen (`SettingsRoute`, linked from `AvatarMenuSheet`):**
    - **Timeline & Display:** Default grid scale/density preference (synced with Phase 6 pinch scale).
    - **Media & Playback:** Default cloud video quality (Wi-Fi vs. metered), auto-play, loop, and default playback
      speed.
    - **Storage & Caches:** Show disk usage and provide clear actions for Coil `image_cache` and `full_res_cache` (plus
      quick link to **Free up space**).
    - **Backup & Account:** Quick links to `BackupSettingsRoute`, `UploadActivityRoute`, and server/account summary.