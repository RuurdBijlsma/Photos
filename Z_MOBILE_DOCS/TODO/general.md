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
- **Standard collection overview screens ("View all"):** Reuse `ui/components/CollectionOverviewComponents.kt`
  (`Style_and_Layout.md §6.8`, with `AlbumsOverviewScreen` as source of truth): clean top bar + inline search, sort
  dropdown with divider & direction row, grid/list toggle, frameless `16.dp` 2-column grid cards, `64.dp` (`12.dp`
  radius) list rows, and `COLLECTION_GRID_THUMB_HEIGHT_PX` (`480`) / `COLLECTION_LIST_THUMB_HEIGHT_PX` (`240`) matching
  the server AVIF ladder (`[144, 240, 360, 480, 720, 1080, 1440]`). Keep `MediaImageRequests` ladder-snapped so
  pre-generated cloud thumbnails never 404.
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
