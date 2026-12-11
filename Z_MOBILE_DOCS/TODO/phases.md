# Mobile App Roadmap (Phases 6–12)

High-level implementation plan for the remaining features from `high-level.md`.


---

Before any of this, we probably have to refactor the media viewer. Currently, the following doesn't happen much, but
with
the items added in these phases, it will occur more:

* in media viewer whether access from timeline or somewhere else, I might press on the link to the album that this media
  item is in, or the person, or the map, or the camera, etc.
* when i then do the back gesture from the newly opened album/map/person/etc. page, I go back to the timeline, not the
  media viewer. this is incorrect currently.
* it _should_ go back to the media viewer, from which you can go back to the timeline again, or wherever you came from
  originally. This is how it currently works on web

Not sure what kind of change is required for this, but I see this as a phase 0 (phase 5.5?.. doesn't matter), I want to
have a good foundation for this. Navigation through the app should be fluid and as the user would expect. back brings
you to where you were, same as the web frontend.

---

We also need a phase for adding "Find similar images", which calls search with one or more images, to find similar
ones

---

other media viewer note: there needs to be some way to go from media viewer to the timeline, but only if the media
viewer wasnt spawned from the timeline. In web this is implemented by being able to click the datetime (at the top), if
you click it from a non-timeline origin, it takes you to the timeline to the proper position in the timeline for that
photo.

---

also needed: notifications at some frequency for the daily cards things, like google also has. So perhaps once a day a
notification (settings for frequency): "On this day - 1 year ago" and if you click it opens the daily card viewer for
that. Notification could also be to play location estimatr, or to view a named cluster ("Exploring ancient ruins", "
Kayaking on the river", "Cuddles and purrs", etc.). notification should include thumbnail of daily card.

---

Add way to set as default gallery app, and open from camera. is this even possible? If so, add it. Assuming it is
possible: do we need to support the locked state camera has? Where user doesnt unlock phone, opens camera, takes photos,
then views in gallery, but isnt able to view photos taken before.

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

i think we can split off people to a phase after this, it's more complex than the others.

- [ ] **Collections tab updates (`CollectionsTabContent`):**
    - Rename `"People and pets"` to `"People"` and wire the people carousel + `"View all"`.
    - Add `"Cameras"` and `"Bin"` entries/sections in Collections (and optionally link `"Bin"` from `AvatarMenuSheet`).
- [ ] **People (`GET /api/people`, `GET /api/people/{id}`):**
    - People overview grid (`PersonInfo` face thumbnails, names, photo counts) show named first, then unnamed.
    - Person detail screen using `JustifiedMediaGrid` (`BY_MONTH`) + `ViewerSource`.
    - Rename person (`PATCH /api/people/{id}`), merge duplicate person clusters (`POST /api/people/{id}/merge`), and
      unmerge (`POST /api/people/{id}/unmerge`).
    - long press -> drag/drop to merge people on view all persons page
    - on the person view, allow unmerge. similar to how web does it. See web implementation
    - we may have to alter backend to include persons that are in a photo in the full media item response, dont remember
- [ ] **Cameras (`GET /api/camera`, `GET /api/camera/{make}/{model}`):**
    - Cameras overview list/grid showing make, model, photo count, and cover thumbnail.
    - Camera detail screen using `JustifiedMediaGrid` (`BY_MONTH`) + `ViewerSource`.
- [ ] **Bin (`GET /api/trash`, `POST /api/trash/restore`, `DELETE /api/trash/hard-delete`):**
    - Bin screen showing soft-deleted server items with multi-select support.
    - Actions to **Restore** items back to the library or **Delete permanently** (single and batch), triggering timeline
      delta sync / Room updates so restored items reappear immediately.
    - current bug in web -> /item media item info is not available for deleted items, so viewing them in the regular
      viewer is buggy. Perhaps we can just allow the /item endpoint to return info for deleted items as well, unless
      there's a reason not to do this. Haven't looked deeply into this.

---

## Phase 8: Search & Filters

similar functionality to web.

in the search suggestions, if a PERSON is clicked, take user to that person page, not search. same for album and
location. on regular search (pressing submit on keyboard or something), even if the query matches a
person/location/album name, then do search with that query.

- [ ] **Wire `MainDestination.SEARCH` (`GET /api/search`, `/api/search/suggestions`, `/api/search/params`):**
    - Search bar with live autocomplete suggestions (`SEARCH`, `ALBUM`, `PERSON`, `LOCATION`) and random suggestion
      placeholder (`GET /api/search/suggestions/random`).
    - Sort mode toggle between **Relevancy** (`TimelineGroupingMode.FLAT`) and **Date** (`BY_MONTH` / chronological).
- [ ] **Search Filters (Web Parity):**
    - Filter sheet / chips populated via `GET /api/search/params`:
        - **Start & end datetime** range picker (see web for pretty implementation of this)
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
to keep it free for self-hosters though. Perhaps with the web's custom usage of maplibre maplibre is the best choice.

let's add the link to the map page in explore tab, as the first item under places.

---

- [ ] **Map SDK setup:**
    - Integrate MapLibre Android SDK (with map style matching the app's light/dark theme).
- [ ] **Full Map Screen (`GET /api/photos/geo?includeTimestamps=true`):**
    - Display geotagged library items with marker clustering and heatmap toggle.
    - Date range filter bar to scope visible map items. (same date range picker component could be used as the one from
      search possibly)
    - Expandable bottom sheet listing photos in the current viewport or selected cluster using `JustifiedMediaGrid` (
      `BY_MONTH`) and `ViewerSource.Map`.
- [ ] **Media Viewer Info Sheet Mini-Map:**
    - Embed a compact mini-map card inside `MediaInfoPanel` when `latitude`/`longitude` are present, keeping
      `"Open in Maps"` and tapping through to the in-app Map centered on that photo.

---

## Phase 10: Explore & Location Pages

- [ ] **Wire `MainDestination.EXPLORE` (Web `ExploreView` parity):**
    - **Activity Histograms** (`GET /api/explore/histograms`: hour of day, day of week, week of year charts).
    - sortable table to browse photos by weather/gps/etc. same as frontend
    - if you can think of something else fun to put here, it's a bit empty right now. Perhaps a link to endless location
      estimatr

## Phase 10.5 Collection -> places

- **Visited Places** section (`GET /api/explore/locations`) linking to Location detail pages. (actually this goes under
  collections, not explore)
- [ ] **Location Detail Screen (`GET /api/explore/locations/{locationKey}`):**
    - Include `sort_timestamp` and `timezone_offset_minutes` on `LocationMediaItem` (or reuse `SimpleTimelineItem`) in
      `common.proto` so location grids render with `JustifiedMediaGrid` (`BY_MONTH`), `TimelineScrubber`, and
      `ViewerSource.Location`.
        - similar UI as the web version, top part is map showing the area, including dots for the photos. overlayed is
          text with the location name, with below that the higher admin location names, and the amount of items
        - example:
            - Urk
            - Flevoland, The Netherlands
            - 20 items
        - You can then press Flevoland as a link to visit the flevoland location screen
        - or The Netherlands as a link to visit the netherlands location
        - on the map the user may click the little dots to visit the place where that dot is. Example:
            - when on the flevoland page
            - click the dot in lelystad
            - the map zooms to lelystad, the page content changes to lelystad place location details screen
        - example 2:
            - when on italy page
            - click on a dot in cagliary
            - page becomes the cagliary location page, map zooms to show cagliary

---

## Phase 11: Daily Cards

updates:
daily cards dont need to be dismissable from timeline

daily card viewer can be full screen

- [ ] **Timeline Daily Cards Carousel (`GET /api/daily-cards`):**
    - Render a horizontal card strip at the top of `TimelineScreen` (matching `Style_and_Layout.md` §6.3) with card
      cover thumbnails, titles/subtitles, and local dismiss state.
    - Validate media / handle `cluster`, `on_this_day`, `person_through_the_years`, and `estimatr` card types.
- [ ] **Daily Collection Viewer:**
    - Full-screen story-style slideshow viewer (segmented top progress bars, tap left/right to navigate, hold/tap to
      pause, video playback). add some way to view the bottom info sheet of media viewer here. (i dont know how
      difficult/complex this, so if too complex then dont add)
- [ ] location estimatr placeholder for now

## Phase 11.5: location estimatr

- [ ] **Location Estimatr Game (`estimatr` card type):**
    - Native Compose + MapLibre guessing game: inspect the photo, place a pin on the world map, submit guess, view
      distance/score against the actual location, and track multi-round completion.

---

## Phase 12: App Settings Screen

first, clean up current avatarmenusheet items, currently there's "Free up space" and "Backup settings", and "sync
library now".

I believe sync library now is obsolete (pull to refresh is same?)
backup settings & free up space can both be in a settings page somewhere.
settings page should probably be extended from current "backup settings" because they are pretty improtant settings, and
the upload status thing there is useful, shouldnt be too hidden.

actually, the whole avatar menu sheet can be removed and we can just have a page open as soon as you click avatar menu.
Doesnt need to be called settings, it's also things like view account, log out, storage use (see how web shows storage
use), free up space button, upload status, and of course backup settings

- [ ] **Settings Screen (`SettingsRoute`, linked from `AvatarMenuSheet`):**
    - **Timeline & Display:** Default grid scale/density preference (synced with Phase 6 pinch scale).
    - **Media & Playback:** Default cloud video quality (Wi-Fi vs. metered), auto-play, loop, and default playback
      speed.
    - **Storage & Caches:** Show disk usage and provide clear actions for Coil `image_cache` and `full_res_cache` (plus
      quick link to **Free up space**).
    - **Backup & Account:** Quick links to `BackupSettingsRoute`, `UploadActivityRoute`, and server/account summary.