## Phase 11: Explore & Collections Places

*(Uploaded & processed server items only. `LOCAL_ONLY` items and items awaiting server ingest/analysis do not appear in Visited Places, Location Details, Histograms, or the Explore Browser until backed up and processed.)*

* **Subphase map:**
    * **11A:** Shared Explore/Location protos (`common.proto`) & backend Explore/Locations audit & fixes.
    * **11B:** Android Explore/Places DTOs, Retrofit API, repository, domain models & grid scale.
    * **11C:** Visited Places carousel (`Collections → Places`), `SearchSuggestionKind.LOCATION` routing & optional overview note.
    * **11D:** `LocationDetailScreen` (`LocationDetailRoute`, MapLibre dots header with drill-down, `BY_MONTH` grid & `ViewerSource.Location`).
    * **11E:** Explore tab shell (`MainDestination.EXPLORE`: Map card, `ExploreViewModel` & Activity Histograms).
    * **11F:** Explore Browser, metric sort/pagination, 3-way `ViewerSource.Explore` wiring & end-to-end verification.

---

### 11A: Shared Proto (`common.proto`) & Backend Explore / Locations Audit & Fixes

**Goal:** Relocate Explore/Location protobuf definitions into `common.proto`, enrich `LocationMediaItem` and `ExploreMediaItem` with timestamp/aspect-ratio fields for `RemoteMediaHydrator` parity, and stabilize pagination before wiring Android clients.

* **Move Explore/Location protos into `common.proto`:**
    * Move `VisitedLocation`, `LocationMediaItem`, and `LocationDetailsResponse` from `server/crates/libs/common_types/proto/web.proto` (lines 64–90) into `server/crates/libs/common_types/proto/common.proto` with the same package, field numbers, and field names:
        * `VisitedLocation`: `string id = 1; string name = 2; optional string admin1 = 3; optional string admin2 = 4; string country_code = 5; string country_name = 6; int64 photo_count = 7; optional string thumbnail_id = 8;`
        * `LocationMediaItem`: `string id = 1; int32 location_id = 2; bool is_video = 3; bool has_thumbnails = 4; optional int32 duration_ms = 5; float ratio = 6; optional double latitude = 7; optional double longitude = 8;` plus **new**:
            * `optional int64 sort_timestamp = 9;` (UTC epoch millis of `media_item.sort_timestamp`)
            * `optional sint32 timezone_offset_minutes = 10;` (offset of `taken_at_local` vs `sort_timestamp` in minutes)
        * `LocationDetailsResponse`: `VisitedLocation location = 1; repeated LocationMediaItem items = 2;`
    * `server/crates/libs/common_types/build.rs` already registers `#[derive(serde::Serialize, serde::Deserialize)]` for `.api.VisitedLocation`, `.api.LocationMediaItem`, and `.api.LocationDetailsResponse` (`.api` defaults to `camelCase`). No `build.rs` changes are needed; `web.proto` keeps `import "common.proto";`.
    * Android's `common.proto` already declares `java_package = "dev.ruurd.photos.core.network.proto"` and `java_multiple_files = true`.
    * Keep `web/src/proto/common.proto` and `android/app/src/main/proto/common.proto` byte-for-byte in sync with `server/crates/libs/common_types/proto/common.proto`, and update `web/src/proto/web.proto` in lockstep when removing the moved messages.
    * Do **not** move unrelated web-only messages (`TimelineRatiosResponse`, `TimelineMonthRatios`, `TimelineItemsResponse`, `TimelineMonthItems`, `TimelineItem`, `StorageReviewItem`, `StorageReviewResponse`, `StorageSummaryResponse`) in this phase.
    * In `web/`, run `npm run proto:gen` and update imports from `@/scripts/types/generated/web.ts` to `@/scripts/types/generated/common.ts` in:
        * `web/src/scripts/services/exploreService.ts` (`LocationDetailsResponse`, `VisitedLocation`)
        * `web/src/scripts/stores/exploreStore.ts` (`LocationDetailsResponse`, `VisitedLocation`)
        * `web/src/vues/components/explore/ExploreLocationRow.vue` (`VisitedLocation`)
        * `web/src/vues/components/map/LocationMediaMap.vue` (`LocationMediaItem`)
    * Before moving, run `rg "VisitedLocation|LocationMediaItem|LocationDetailsResponse"` to confirm no other server/web files import them beyond the four web files above.
    * Commit regenerated `web/src/scripts/types/generated/{common,web}.ts`. Because `web/**` changes, also commit a fresh `web/tests/perf/results/*.json` file for CI's `perf-gate.yml`.
* **Backend `get_location` updates (`server/crates/libs/common_services/src/api/explore/locations.rs`):**
    * Select the exact same timestamp/offset SQL expressions used in `common_services/src/api/timeline/sync.rs` (safe and non-null given `CHECK (width > 0)`, `CHECK (height > 0)`, `sort_timestamp TIMESTAMPTZ NOT NULL`, and `taken_at_local TIMESTAMP NOT NULL` in `20251004204735_init.sql`):
        * `(EXTRACT(EPOCH FROM m.sort_timestamp) * 1000)::BIGINT AS "sort_timestamp!"` → `Some(r.sort_timestamp)`
        * `ROUND(EXTRACT(EPOCH FROM (m.taken_at_local - (m.sort_timestamp AT TIME ZONE 'UTC'))) / 60.0)::INT AS "timezone_offset_minutes!"` → `Some(r.timezone_offset_minutes)`
    * `ORDER BY m.sort_timestamp, m.id` is currently ascending. Recommended: update to `ORDER BY m.sort_timestamp DESC, m.id DESC` so Web's `LocationView.vue` also shows newest-first (note: unlike `find_all_geo_by_user_id`, `idx_media_item_geo_lookup` stores `id` in `INCLUDE` rather than as a key column, so adding `, m.id DESC` will insert a `Sort` node; either accept that sort for scoped `get_location` queries or order by `m.sort_timestamp DESC` only and let Android's hydrator tie-break by `id DESC`).
    * Keep `get_visited_places`'s `recent_locs` query ordering by `MIN(m.sort_timestamp) DESC` (`first_sort_timestamp`, first photo at that location) — do **not** change it to `MAX`. Explore is for discoverability, so this bucket should surface newly discovered first-time destinations rather than everyday/home locations already covered by `common`.
    * Note on `resolve_locations`: `admin1` and `admin2` are non-null DB strings wrapped unconditionally as `Some(loc.admin1)` / `Some(loc.admin2)`, so missing values arrive as `Some("")` rather than `None` (handled with `.ifBlank { null }` on Android).
    * **Backend perf optimizations (applied):**
        * `get_visited_places` combines the 3 `GROUP BY` aggregations into a single `WITH loc_stats AS (...)` CTE, deduplicates selected places before resolving thumbnails, fetches `global_centroid` once via `get_representative_thumbnail_with_centroid`, and caps candidate IDs to 300 recent items per location via `ROW_NUMBER()`.
        * `get_location` uses a scoped `sqlx::QueryBuilder` (explicit `WHERE` per `Place`/`Country`/`Admin1` instead of `($n IS NULL OR ...)`) and evenly samples up to 300 candidate IDs for `get_representative_thumbnail` on broad scopes.
        * Remaining optional follow-ups: persist/cache representative thumbnails per `(user_id, location_id)`, consider an optional `includeTotal=false` param on `get_explore_table` to skip `COUNT(*)` when `offset > 0`, and check `EXPLAIN ANALYZE` on `get_histograms` / `idx_media_item_geo_lookup`.
* **Backend `get_explore_table` updates (`common_services/src/api/explore/{interfaces.rs,service.rs}` & `web/src/scripts/types/api/explore.ts`):**
    * Add three fields to `ExploreMediaItem` (keeping `camelCase` via serde):
        * `pub ratio: f32` (`(m.width::REAL / m.height::REAL) AS ratio`)
        * `pub sort_timestamp: i64` (`(EXTRACT(EPOCH FROM m.sort_timestamp) * 1000)::BIGINT AS sort_timestamp`)
        * `pub timezone_offset_minutes: i32` (`ROUND(EXTRACT(EPOCH FROM (m.taken_at_local - (m.sort_timestamp AT TIME ZONE 'UTC'))) / 60.0)::INT AS timezone_offset_minutes`)
    * Because `get_explore_table` uses runtime `sqlx::QueryBuilder` + `FromRow` (not compile-time `sqlx::query!`), verify the exact SQL column aliases (`ratio`, `sort_timestamp`, `timezone_offset_minutes`) against a live DB / integration test.
    * Update `web/src/scripts/types/api/explore.ts` (`ExploreMediaItem`) to match (`web/src/vues/components/explore/ExploreTable.vue` already passes `item.ratio`). (Existing quirks in `ExploreTable.vue`: header key `'relative_humidity'` works since backend accepts both snake_case and camelCase; `relativeHumidity` and `snow` are formatted with `.toFixed(1)` despite being `Option<i32>` — leave alone unless cleaning up.)
    * **Deterministic pagination tie-breaker & two-phase join (`service.rs::get_explore_table`):** Append `, m.id DESC` when `!sorts.iter().any(|s| s.column == "m.id")` (covering both `id:asc` and `id:desc`) so `LIMIT/OFFSET` pagination across ties never duplicates or skips items across pages. `NULLS LAST` is omitted on non-null columns (`m.taken_at_local`, `m.id`) so Postgres can use `idx_media_item_explore_date` (`20261231100000_add_explore_date_index.sql`). Pagination runs inside `WITH page_ids AS MATERIALIZED (...)` joining only the satellite table(s) referenced in `ORDER BY`, then joins all 4 satellite tables only for the page rows.
* **Backend contract reference (no table or router changes; adds `idx_media_item_explore_date` migration):**
    * All endpoints live under `explore_protected_router` (authenticated via session cookies):
        * `GET /api/explore/locations` → **`Json<Vec<VisitedLocation>>`** (not protobuf; `fastrand::shuffle` returns up to 12 distinct places: 3 common from top 10, 3 rare from ranks 11–30, 3 legendary with `5..=20` items, 3 newest first-time destinations ordered by `MIN(m.sort_timestamp) DESC` with `>= 3` items). Treat as a discovery strip rather than a deterministically paginated list.
        * `GET /api/explore/locations/{location_key}` → **`Protobuf<LocationDetailsResponse>`**. `LocationScope::parse` accepts `place:<id>`, `country:<code>`, `admin1:<code>:<name>`, and bare numeric `<id>` (case-sensitive SQL equality on `country_code` and `admin1`). Note for `LocationScope::Admin1`, `location.admin1` echoes `admin1` and `admin2` is `None`; for `Country`, both `admin1` and `admin2` are `None`. `search/service.rs` emits `country:<country_code>`, `admin1:<country_code>:<admin1>`, and `place:<MIN(l.id)>` (grouped by `l.name`, so duplicate city names pick `MIN(l.id)`). Verify URL-encoding of `:` / spaces / non-ASCII names (e.g., `admin1:NL:Noord-Holland`) round-trips cleanly through Retrofit `@Path` and Axum `{location_key}`, and watch for `/` (`%2F`) in `admin1` names if any exist behind a reverse proxy.
        * `GET /api/explore/histograms` → **`Json<HistogramResponse>`** (`dayOfWeek`: `{ day: 0..6 (0=Sunday), label, count }`, `weekOfYear`: `{ week: 1..53, count }`, `hourOfDay`: `{ hour: 0..23, count }`). Postgres `GROUPING SETS` omits zero-count buckets, so clients fill missing days/hours/weeks with `0`.
        * `GET /api/explore/table` → **`Json<PaginatedExploreTableResponse>`** (`data`, `total`, `limit`, `offset`). Query params: `page`, `limit` (default `50`, clamped `1..=100`), `offset`, and repeatable/comma-separated `sort` (`<field>:<asc|desc>`). Supported fields in `map_explore_field_to_column`: `id`, `filename`, `isVideo`, `takenAtLocal`, `durationMs`, `latitude`, `longitude`, `altitude`, `temperature`/`temp`, `windSpeed`, `relativeHumidity`, `precipitation`, `snow`, `iso`, `exposureTime`/`shutterSpeed`, `aperture`, `focalLength`, `sizeBytes`. Note `durationMs` is `Option<i64>` (`BIGINT`), and `snow` / `relativeHumidity` are `Option<i32>` (integers). `takenAtLocal` is a `NaiveDateTime` ISO string without `Z`.
* **Verification (11A):**
    * Run in `server/`: `cargo fmt --all -- --check`, `cargo clippy --all-features`, and `just test` (release profile). Because `locations.rs` modifies compile-time `sqlx::query!` queries (and `20261231100000_add_explore_date_index.sql` is a new migration), run against a migrated DB and regenerate `server/.sqlx/` (`./scripts/update_sqlx.ps1`) as an explicit MR-prep step (per `AGENTS.md`, AI agents do not run it unless asked or preparing an MR).
    * Run in `web/`: `npm run proto:gen`, `npm run lint`, `npm run build`, and commit regenerated proto/perf files.

---

### 11B: Android Explore / Places DTOs, API, Repository, Domain Models & Grid Scale

**Goal:** Build the online-only Explore & Places data layer, pure JVM-testable chart/sorting/scope helpers, and session cleanup with zero UI changes yet.

* **Network DTOs (`core/network/dto/ExploreDtos.kt`):**
    * `VisitedLocationDto` (for `GET /api/explore/locations`, which returns JSON rather than protobuf): `id`, `name`, `admin1: String? = null`, `admin2: String? = null`, `countryCode`, `countryName`, `photoCount: Long`, `thumbnailId: String? = null`.
    * `ExploreMediaItemDto`: all fields from `ExploreMediaItem` including new `ratio: Float = 1f`, `sortTimestamp: Long = 0L`, `timezoneOffsetMinutes: Int = 0` (`durationMs: Long? = null`, `snow: Int? = null`, `relativeHumidity: Int? = null`).
    * `PaginatedExploreTableResponseDto(data, total, limit, offset)`.
    * `HistogramResponseDto`, `DayOfWeekBucketDto`, `WeekOfYearBucketDto`, `HourOfDayBucketDto`.
* **Retrofit API (`core/network/api/PhotosApiService.kt`):**
    * `@GET("api/explore/locations") suspend fun getVisitedPlaces(): Response<List<VisitedLocationDto>>`
    * `@GET("api/explore/locations/{locationKey}") suspend fun getLocationDetails(@Path("locationKey") locationKey: String): Response<LocationDetailsResponse>`
    * `@GET("api/explore/histograms") suspend fun getExploreHistograms(): Response<HistogramResponseDto>`
    * `@GET("api/explore/table") suspend fun getExploreTable(@Query("limit") limit: Int? = null, @Query("offset") offset: Int? = null, @Query("sort") sort: List<String>? = null): Response<PaginatedExploreTableResponseDto>`
    * Verify converter ordering (`Scalars` → `Proto` → `kotlinx-serialization`) routes `LocationDetailsResponse` through `ProtoConverterFactory` and the three JSON endpoints through kotlinx-serialization (extend `PhotosApiConvertersTest.kt`).
* **Domain models & pure helpers (`domain/model/ExploreModels.kt`):**
    * `@Immutable VisitedPlace(id, name, admin1, admin2, countryCode, countryName, photoCount, thumbnailId)` + helper `secondaryLabel()` matching `ExploreLocationRow.vue` (`admin1` for US/CA when distinct from `name`, else `countryName` or `admin1`). Normalize `admin1` / `admin2` with `.ifBlank { null }` when mapping DTO/proto → domain since `locations.rs` sends `Some("")` for missing strings.
    * **Location scope helpers (matching `LocationScope::parse`):**
        * `isPlaceScope(locationKey: String): Boolean = locationKey.startsWith("place:") || (locationKey.isNotEmpty() && locationKey.all(Char::isDigit))` (safer than `LocationView.vue`'s `!includes(':')`).
        * `locationContextLinks(place: VisitedPlace): ImmutableList<LocationContextLink>`: generates `admin1:<UPPER_COUNTRY>:<admin1>` (when `admin1` non-blank and `!= name`) and `country:<UPPER_COUNTRY>` (when `countryName` non-blank and `!= name`).
        * `placeKeyFromLocationId(locationId: Int): String = "place:$locationId"`.
    * `LocationMediaItem.toRemoteMediaSeed(): RemoteMediaSeed` (using `sortTimestamp` / `timezoneOffsetMinutes` when present, defaulting to `0L` / `0`, and `ratio`).
    * `ExploreMediaItem` + `toRemoteMediaSeed(): RemoteMediaSeed` (converting `durationMs?.toInt()` safely, e.g. `coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()`).
    * **Explore sort fields enum (`ExploreSortField`):** `DATE("takenAtLocal", DESC)`, `TEMPERATURE("temperature", DESC)`, `WIND("windSpeed", DESC)`, `HUMIDITY("relativeHumidity", DESC)`, `PRECIPITATION("precipitation", DESC)`, `SNOW("snow", DESC)`, `ISO("iso", DESC)`, `SHUTTER("exposureTime", ASC)`, `APERTURE("aperture", ASC)`, `FOCAL_LENGTH("focalLength", DESC)`, `ALTITUDE("altitude", DESC)`, `FILE_SIZE("sizeBytes", DESC)` — with pure metric formatting helpers matching `ExploreTable.vue` (temperature `°C`, wind `km/h`, humidity `%`, precipitation/snow `mm`, ISO, shutter `1/Ns` or `Xs`, aperture `f/X.X`, focal `Nmm`, altitude `Nm`, file size bytes). Note `aperture` is supported by the backend even though Web's `ExploreTable.vue` omitted it.
    * **Histogram normalization helpers (`normalizeHistograms(dto)`):**
        * `dayOfWeek`: reorder Mon–Sun (`[1, 2, 3, 4, 5, 6, 0]`), filling missing days with `0`. Use a static weekday name map (`0 = "Sunday"`, …, `6 = "Saturday"`) instead of echoing `bucket?.label` so zero-count days never fall back to `"Unknown"` (unlike `ExploreHistograms.vue`).
        * `hourOfDay`: `0..23`, filling missing hours with `0`.
        * `weekOfYear`: `1..52`, merging ISO week `53` into week `52` (matching `ExploreHistograms.vue`), filling missing weeks with `0`.
        * Precompute `maxCount` per chart (minimum `1` to avoid divide-by-zero).
* **Grid scale (`domain/model/TimelineGridScale.kt`):**
    * Add `LOCATION("grid_scale_location", TimelineGridScale.NORMAL_SQUARES)` to `GridScaleViewer` (no migration needed; extend `GridScalePreferencesTest.kt`).
* **Repository & session cleanup (`domain/repository/ExploreRepository.kt`, `data/repository/ExploreRepositoryImpl.kt`, `di/AppContainer.kt`):**
    * Application-scoped lazy dependency in `AppContainer` (NOT added to `warmUp()` so cold-start TTID is unaffected).
    * In-memory `StateFlow`s backed by `SingleFlightGroup` deduplication:
        * `visitedPlaces: StateFlow<ImmutableList<VisitedPlace>?>` (`ensureVisitedPlacesLoaded(force = false)`)
        * `histograms: StateFlow<ExploreHistograms?>` (`ensureHistogramsLoaded(force = false)`)
        * Small bounded LRU cache of `LocationDetails` (e.g. `8–12` entries keyed by `locationKey`) so tapping into a sub-location and returning back feels instant.
    * Subscribe to `MediaRefreshCoordinator`:
        * `cloudItemsChanges`: prune `deleted` cloud IDs from cached `LocationDetails` items immediately; mark `visitedPlaces`, `histograms`, and cached `LocationDetails` stale when `upserted` or `deleted` arrives (so GPS/delete edits refresh on next open/resume/pull-to-refresh).
        * `redirectedMediaIds`: rewrite matching `"cloud_<old>"` IDs inside cached `LocationDetails` when both IDs carry the `"cloud_"` prefix (matching `MapRepositoryImpl`).
    * `getExploreTable(sortField, direction, limit = 50, offset = 0): Result<ExploreTablePage>` (direct call, no long-lived cache needed beyond the ViewModel's loaded list).
    * `clearInMemoryState()` called in `DefaultAppContainer.clearSessionData()` guarded with `if (exploreRepositoryLazy.isInitialized())` (alongside `searchRepository` and `mapRepository`).
* **Verification (11B):**
    * JVM unit tests: `ExploreDtosTest`, `ExploreModelsTest` (`isPlaceScope` incl. `place:`, bare digits, `admin1:`, `country:`, empty string; `locationContextLinks`; `secondaryLabel`; histogram Mon–Sun reorder + week-53 merge + zero filling; metric formatting incl. shutter fractions & nulls; `durationMs` safe `Long→Int`), `ExploreRepositoryImplTest` (single-flight load, LRU eviction, refresh/dirty marking, deletion/redirect handling, `clearInMemoryState`), `GridScalePreferencesTest` (`GridScaleViewer.LOCATION`), and `PhotosApiConvertersTest` (`LocationDetailsResponse` + Explore JSON endpoints).

---

### 11C: Visited Places Carousel (`Collections → Places`) & Search `LOCATION` Routing

**Goal:** Surface Visited Places directly under `Collections → Places` (right after the Map card) and upgrade Search's existing `LOCATION` suggestion fallback to navigate to `LocationDetailRoute`.

* **Route definition (`core/navigation/NavRoutes.kt`):**
    * Add `@Serializable data class LocationDetailRoute(val locationKey: String)`.
    * `ViewerSource.Location(val locationKey: String)` and `ViewerSource.Explore` already exist in `NavRoutes.kt`, and `AppContainer.kt::projectionSourceFor` already returns `EmptyTimelineProjectionSource` for both (since `ViewerHost` supplies `projectionSourceOverride`).
    * Harden `decodeViewerSource` in `AuthenticatedSession.kt`: add `.takeIf { it.isNotBlank() }` to the `location:` branch (matching `person:`; colons inside `admin1:NL:Noord-Holland` already survive because `removePrefix("location:")` strips only the leading prefix). Confirm `ViewerSource.Location(locationKey)` persists across process death (route-reconstructible) and `ViewerSource.Explore` stays dropped (already asserted in `ViewerStackStateTest.kt:38`).
* **`CollectionsTabContent.kt` (`places_section` already exists):**
    * Keep the **Map** `CollectionNavigationCard` first inside `places_section`.
    * Directly below it, render the **Visited Places** horizontal `LazyRow` (circular `82.dp` avatar cards with ladder-snapped `heightPx = 144` thumbnails, `MediaImageRequests.previewModel(..., bypassPlatformThumbnail = false)`, `name` + `secondaryLabel()`, and fallback `Icons.Outlined.Place` placeholder when `thumbnailId == null` — matching `ExploreLocationRow.vue`).
    * Include clean loading skeleton, offline (`"Connect to load visited places."`), error retry, and empty states matching `people_section`.
    * Trigger `ensureVisitedPlacesLoaded()` lazily when `MainDestination.COLLECTIONS` opens (alongside `onEnsurePeopleLoaded()` in `MainScreen.kt`), and note `get_visited_places` shuffles results so treat the carousel as a discovery strip (optionally offering a refresh icon on the subheader).
    * **Optional "View all" note (deferred out of 11C):** Only add a dedicated `VisitedPlacesOverviewScreen` later if desired beyond the ~12 shuffled server discovery items. If added, reuse `ui/components/CollectionOverviewComponents.kt` (`Style_and_Layout.md §6.8`: clean top bar + inline search, sort dropdown, grid/list toggle, `COLLECTION_GRID_THUMB_HEIGHT_PX = 480` / `COLLECTION_LIST_THUMB_HEIGHT_PX = 240`).
* **Wire Search `LOCATION` suggestions (`SearchViewModel.kt`, `SearchScreen.kt`, `AuthenticatedSession.kt`):**
    * In `SearchViewModel.kt`, add `data class OpenLocation(val locationKey: String) : SearchEvent`.
    * Update `SearchSuggestionKind.LOCATION` in `onSuggestionClicked` (replacing the Phase 11 fallback comment): emit `SearchEvent.OpenLocation(id)` when `suggestion.id` is non-blank (falling back to `submitSearch(suggestion.text)` if `id` is null/blank).
    * Handle `SearchEvent.OpenLocation` in `SearchScreen.kt` → `onOpenLocation` → `navController.navigate(LocationDetailRoute(locationKey))` in `AuthenticatedSession.kt` (both `MainRoute` and `SimilarSearchRoute`).
* **Verification (11C):**
    * `SearchViewModelTest`: `LOCATION` suggestion with `id` emits `OpenLocation(locationKey)`, blank/null `id` falls back to text search.
    * `ViewerStackStateTest`: confirm `ViewerSource.Location` round-trips keys containing colons (`place:123`, `admin1:NL:Noord-Holland`, `country:NL`) and rejects blank `"location:"` (`ViewerSource.Explore` drop is already covered on line 38).

---

### 11D: `LocationDetailScreen` (`LocationDetailRoute`) & `ViewerSource.Location`

**Goal:** Ship the Location Detail page matching `LocationView.vue` with a MapLibre dots header, clickable admin/country context links, sub-location drill-down, `BY_MONTH` justified grid, selection chrome, and full viewer integration.

* **ViewModel (`features/places/LocationDetailViewModel.kt`):**
    * Entry-scoped per `backStackEntry.id` (`"${userKey}_location_$entryId"`).
    * Owns a screen-owned `RemoteTimelineProjectionSource(groupingMode = TimelineGroupingMode.BY_MONTH, linkLocalCopies = true, removeOnCloudDelete = true, scope = viewModelScope)`.
    * Loads `exploreRepository.getLocationDetails(locationKey)` (with pull-to-refresh `force = true` and `ON_RESUME` dirty check so GPS edits / deletions made from the viewer refresh cleanly). Keep existing items visible during background dirty refreshes (no full-screen spinner flash), and transition cleanly to the `404` empty state if the edited item was the last remaining photo at that location.
    * Hydrates `LocationDetailsResponse.items` via `projectionSource.hydrateAndSetSeeds(items.map(LocationMediaItem::toRemoteMediaSeed))` so items link local `SYNCED` copies for fast thumbnails/playback and sort cleanly by `(yearMonth, sortTimestamp, id) DESC`.
    * Reuses `CalculateTimelineLayoutUseCase` (`BY_MONTH`, `GridScaleViewer.LOCATION`), `MediaSelectionController`, and `MediaSelectionUseCase` (matching `CameraDetailViewModel` / `PersonDetailViewModel`).
    * Exposes `mapPoints: ImmutableList<LocationMapPoint>` (compact `{ cloudId, locationId, lat, lon }` list derived once on `dispatchers.default` from items with valid coordinates) and `isPlace: Boolean` (`isPlaceScope(locationKey)`).
    * Handles `404 NotFound` cleanly (e.g., if all photos at a place were moved/binned) with a friendly empty state and link back.
* **Screen UI (`features/places/LocationDetailScreen.kt`):**
    * **Top bar:** Back button, location title (collapsed title when scrolled past header), optional overflow / refresh or **"Open on Map"** button launching `MapRoute` centered on the location bounds.
    * **Header inside `JustifiedMediaGrid`'s `leadingContent` (matching `LocationView.vue`):**
        * Rounded tonal card (`PhotosRadii.Card` / `PhotosRadii.NestedCard`, `~260–300.dp` height) combining:
            * **When `mapPoints.isNotEmpty()`:** `MapLibreView` (`textureMode(true)`, matching current app light/dark `MapStylePreset`, `CircleLayer` dots with zoom-interpolated radius `1→4`, `10→6`, `15→9`, theme `primary` fill — intentionally using theme `primary` rather than `LocationMediaMap.vue`'s hardcoded `rgb(80, 30, 120)` — white `1.5dp` stroke, `0.85` opacity, fitted to bounds with padding & `maxZoom = 15`).
                * **Nested-scroll gesture safety:** Keep the header map strictly non-interactive in 11D (`uiSettings.setAllGesturesEnabled(false)`, defer any fullscreen interactive map toggle) so vertical scrolling inside `JustifiedMediaGrid`'s `LazyColumn` never gets hijacked; handle only single-tap hit detection via `queryRenderedFeatures` (or tap-to-open-`MapRoute` when `isPlace`).
                * **Sub-location drill-down:** On map tap when `!isPlace`, query `queryRenderedFeatures` against the dots `CircleLayer`; read numeric `locationId`, map to `placeKeyFromLocationId(locationId)` (`"place:$locationId"`), and navigate to `LocationDetailRoute("place:$locationId")` (e.g., tapping a Lelystad dot while viewing Flevoland opens Lelystad). When `isPlace`, tapping the map card can open `MapRoute(focusLat, focusLon)` centered on the place (or remain static).
            * **When `mapPoints.isEmpty()`:** Fall back to the location's `thumbnailId` (`heightPx = 720`/`1080`) or a tonal `Icons.Outlined.Place` placeholder.
            * **Bottom gradient scrim overlay** with `name` (headline), clickable secondary context links (`admin1:<UPPER_COUNTRY>:<name>`, `country:<UPPER_COUNTRY>` navigating to `LocationDetailRoute`), and formatted item count (`"128 items"`).
    * **Grid & chrome below the header:**
        * `JustifiedMediaGrid` (`BY_MONTH`, `TimelineScrubber`, `FloatingDatePillOverlay`, `GridScaleViewer.LOCATION`, pull-to-refresh).
        * `SelectionChrome` (`Share`, `Add to album`, `Bin`, `Back up`, `Delete from device`, `Find similar`).
        * Clean loading, offline, empty (`"No photos found for this location"`), and error retry states.
        * `BackHandler` clears selection before popping `LocationDetailRoute`.
* **`ViewerHost` & `AuthenticatedSession.kt` wiring:**
    * Add `composable<LocationDetailRoute>` wrapped in `ViewerHost` with `projectionSourceOverride = locationDetailViewModel.projectionSource`, `allowJumpToTimeline = true`, `onOpenAlbum`, `onOpenPerson`, `onOpenCamera`, `onOpenMap`, `onFindSimilar`, `onJumpToTimeline`, `hiddenMediaId`, and `pendingScrollSignal` (matching `CameraDetailRoute` / `PersonDetailRoute` / `MapRoute`).
    * Note: clicking the same context link or same `place:<id>` dot should guard against pushing a duplicate route with the exact same `locationKey`.
* **Verification (11D):**
    * `LocationDetailViewModelTest`: initial load/error/offline/`404`, `BY_MONTH` cross-timezone sorting, `isPlace` detection (`place:`, bare digits, `admin1:`, `country:`), `mapPoints` extraction skipping null coordinates, `GridScaleViewer.LOCATION` persistence, and `MediaRefreshCoordinator` deletion/redirect updates.

---

### 11E: Explore Tab Shell & Activity Histograms

**Goal:** Replace the temporary `ExploreTabContent` placeholder in `MainScreen.kt` with the edge-to-edge scrollable Explore shell, session-scoped `ExploreViewModel`, Map entry card, and Activity Histograms (leaving the sortable Explore Browser and 3-way `ViewerHost` refactor for 11F).

* **Explore ViewModel (`features/explore/ExploreViewModel.kt`):**
    * Session-scoped in `AuthenticatedSession` (`key = "${userKey}_explore"`, matching `searchViewModel` and `timelineViewModel` so tab switches keep state and sign-out clears it).
    * **No eager startup work:** Keep `ExploreViewModel.init` free of network calls. Load `histograms` lazily the first time `MainDestination.EXPLORE` opens (plus pull-to-refresh `force = true` and `ON_RESUME` dirty check).
    * Expose histogram loading/offline/error state isolated cleanly so histogram failures never block the Map card (or 11F's Explore Browser).
* **Explore UI (`features/explore/ExploreScreen.kt`, `ExploreHistogramsSection.kt`):**
    * Replace `ExploreTabContent` in `MainScreen.kt`. Render a single scrollable `LazyColumn` with `contentPadding = PaddingValues(top = topInset, bottom = bottomInset)` (instead of `Modifier.padding(top = topInset, bottom = bottomInset)` so content scrolls edge-to-edge behind the floating top bar and bottom nav, matching `CollectionsTabContent`). Add pull-to-refresh wired to `exploreViewModel.refresh()`.
    * **1. Entry card(s):**
        * **Map** entry card (`MapRoute()`) styled consistently with `ExploreTabContent`'s current card (leaving clean room for Phase 13's **Endless Location Estimatr** entry card right below/beside it).
    * **2. Activity Histograms (`ExploreHistogramsSection.kt`):**
        * Three tonal rounded cards (`PhotosRadii.Card`, `surfaceContainerLow`/`surfaceContainer`):
            * **Weekly Habits** (`dayOfWeek`, Mon–Sun, 7 bars).
            * **Daily Rhythm** (`hourOfDay`, `0h`–`23h`, 24 bars, label every 6h to avoid mobile collisions).
            * **Seasonal Trends** (`weekOfYear`, weeks `1`–`52` with week 53 merged into 52, alternate month labels `Jan`, `Mar`, `May`, `Jul`, `Sep`, `Nov` matching `ExploreHistograms.vue`).
        * Draw lightweight pure Compose bars (no heavy charting library dependency) with animated heights and tap-to-inspect readout (highlighting the selected bar and showing e.g. `"Saturday: 1,420 items"`, `"14:00 – 15:00: 890 items"`, `"Week 28: 612 items"` — mobile equivalent of Web's hover `title` tooltip).
        * Show clean inline skeleton/offline/retry states inside the section without blocking the Map card.
* **Verification (11E):**
    * `ExploreViewModelTest` (histogram slice): lazy load on first Explore open (zero work in `init`), `ON_RESUME` dirty check, pull-to-refresh `force = true`, and histogram offline/error isolation.
    * On-device check of Explore shell scrolling edge-to-edge behind floating bars, Map card navigation, and all three histograms + tap-to-inspect labels.

---

### 11F: Explore Browser, Metric Pagination, `ViewerSource.Explore` & Verification

**Goal:** Add the sortable Explore Browser with incremental pagination and `MediaRefreshCoordinator` sync to `ExploreViewModel` / `ExploreScreen`, wire `MainRoute`'s 3-way `ViewerHost` routing for `ViewerSource.Explore`, and run full end-to-end verification.

* **Extend `ExploreViewModel` (`features/explore/ExploreViewModel.kt`):**
    * Own a screen-owned `RemoteTimelineProjectionSource(groupingMode = TimelineGroupingMode.FLAT, linkLocalCopies = true, removeOnCloudDelete = true, scope = viewModelScope)` keeping `Explore` viewer order strictly synced with the active metric sort order.
    * Load the first Explore table page (`limit = 50`, `offset = 0`) lazily alongside histograms on first `MainDestination.EXPLORE` open.
    * **Metric sort & pagination:**
        * Track `sortField: ExploreSortField` (default `DATE`) and `sortDirection: SortDirection` (default field direction). Tapping the active chip flips `ASC` ↔ `DESC`; tapping a new chip switches to that chip's default direction.
        * Cancel superseded table requests and gate writes with a monotonic `requestGeneration` counter (matching `SearchViewModel`).
        * On `loadMore()` (near end of `LazyColumn`, guarded by `!isLoading && !isLoadingMore && hasMore && isOnline`), advance `nextOffset += rawPage.data.size` before dedupe, hydrate **only** the new page via `remoteMediaHydrator.hydrateSeeds(...)`, and commit through `projectionSource.appendHydratedPage(hydrated, expectedToken)` (reusing the 9C infrastructure!).
        * **Dedupe `tableItems` by `id`** before emitting to Compose so offset pagination skew (e.g. an item deleted mid-scroll) never duplicates a key and crashes `LazyColumn(key = { it.id })`.
    * **`MediaRefreshCoordinator` sync on `tableItems`:**
        * Prune `cloudItemsChanges.deleted` IDs immediately so removed items vanish from the browser list as well as `projectionSource`.
        * Rewrite `redirectedMediaIds` when both IDs carry the `"cloud_"` prefix (e.g. `"cloud_<old>"` → `"cloud_<new>"` on `CLOUD_ONLY` rotation) so `tableItems` never retains stale `cloudId`s that disagree with `projectionSource`.
    * **`cloudId → projectionId` resolution:** `ExploreMediaItem.id` is a bare `cloudId`, whereas `TimelineMediaProjection.id` is `"cloud_<cloudId>"` for `CLOUD_ONLY` items or Room's surrogate ID for `SYNCED` items. Expose a lookup from `projectionSource.state.value` when opening the viewer and when matching `hiddenMediaId` / `pendingScrollSignal` so `SYNCED` rows open and hero-hide properly.
* **Explore Browser UI (`features/explore/ExploreBrowserRow.kt`, `ExploreScreen.kt`):**
    * Section header `"Media Catalog"` (with total item count).
    * Horizontal scrollable `LazyRow` of Material 3 `FilterChip`s for every `ExploreSortField` (`Date`, `Temp`, `Wind`, `Humidity`, `Downfall`, `Snow`, `ISO`, `Shutter`, `Aperture`, `Focal`, `Altitude`, `Size`) showing a compact up/down arrow icon on the active chip.
    * Keyed `LazyColumn` items (`key = { it.id }`) — compact rounded rows/cards (`~72–80.dp` height) showing:
        * Square/rounded ladder-snapped **`heightPx = 240`** thumbnail (`MediaImageRequests.previewModel(..., bypassPlatformThumbnail = false)`), with a tiny video icon/duration badge when `isVideo`.
        * Prominent active-metric pill/value formatted cleanly (e.g. `34.2°C`, `125.0 km/h`, `ISO 12800`, `1/4000s`, `f/1.4`, `4,120 m`, `1.8 GB`, or `—` when null).
        * Secondary metadata line (local date from `takenAtLocal` + compact context chips like temp/ISO/size or coordinates icon when available).
    * Tapping any row resolves its `projectionId` and opens `MediaViewerScreen` (`ViewerSource.Explore`, `TimelineGroupingMode.FLAT`, preserving metric sort order). Register row thumbnail bounds with `TimelineTileBoundsRegistry` (optional — matching `TimelineTile` keys for crisp hero transitions) or open cleanly with `sourceRect = null`.
    * Trailing spinner when `isLoadingMore`, plus clean offline/error/empty states matching `SearchScreen`.
* **`MainRoute` `ViewerHost` 3-way routing (`AuthenticatedSession.kt`, `MainScreen.kt`):**
    * Generalize `MainRoute`'s current `isMainSearchViewer` boolean to handle `Timeline`, `Search`, and `Explore`:
        * `projectionSourceOverride`:
            * `ViewerSource.Search` → `searchViewModel.projectionSource`
            * `ViewerSource.Explore` → `exploreViewModel.projectionSource`
            * else → `null` (`timelineProjectionStore`)
        * Route `hiddenMediaId` and `pendingScrollSignal` to `TimelineScreen`, `SearchScreen`, or `ExploreScreen` (adding `ExplorePendingScrollEffect` if `ExploreListState` is hoisted like `searchListState`, clearing pending scroll signals on tab switch in `MainScreen.kt`).
        * Keep `allowJumpToTimeline = true` for `ViewerSource.Explore`, and clear `exploreViewModel` state cleanly on `jumpToTimeline` / sign-out.
        * Keep `onOpenAlbum`, `onOpenPerson`, `onOpenCamera`, `onOpenMap`, and `onFindSimilar` active when viewing items from `ViewerSource.Explore` or `ViewerSource.Location`.
* **Verification (11F & Phase 11 end-to-end):**
    * **JVM unit tests:**
        * `ExploreViewModelTest` (table slice): sort chip switching & direction toggle, `requestGeneration` race cancellation, incremental `loadMore()` hydration (only new page hits Room), `tableItems` dedupe across page boundaries, `FLAT` order preserved in `projectionSource`, `cloudId → projectionId` lookup for `SYNCED` vs. `CLOUD_ONLY`, and `MediaRefreshCoordinator` deletion + `redirectedMediaIds` rewrite updates.
        * Combined with 11B/11C/11D/11E tests (`ExploreDtosTest`, `ExploreModelsTest`, `ExploreRepositoryImplTest`, `LocationDetailViewModelTest`, `SearchViewModelTest` `LOCATION` dispatch, `GridScalePreferencesTest`, `PhotosApiConvertersTest`, `ViewerStackStateTest`).
    * **Quality gate (`android/`):** `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests, debug/release/benchmark builds).
    * **On-device verification matrix:**
        * `Collections → Places`: Map card first, Visited Places carousel loads below with circular `144px` thumbnails, offline/empty/retry states clean, tapping a place opens `LocationDetailRoute("place:<id>")`.
        * Search `LOCATION` suggestion navigates directly to `LocationDetailRoute` (including `admin1:<code>:<name>` with spaces/accents and `country:<code>`).
        * `LocationDetailScreen`: MapLibre header renders dots cleanly without hijacking vertical scroll; tapping a dot on a `country:` / `admin1:` page drills into `place:<id>`; tapping context links navigates to `admin1:` / `country:`; `BY_MONTH` grid + scrubber + `GridScaleViewer.LOCATION` + `SelectionChrome` + `ViewerSource.Location` open/dismiss & **Jump to Timeline** all work smoothly; locations with no coordinates fall back to `thumbnailId`.
        * `Explore` tab: Map card opens `MapRoute`; Activity Histograms render Mon–Sun, 0h–23h, and 52-week bars (week 53 merged) with tap-to-inspect labels; Explore Browser sorts by every metric (`ASC`/`DESC`, incl. `Aperture` & `NULLS LAST` pagination past 50 items without duplicates), tapping both `CLOUD_ONLY` and `SYNCED` rows opens `MediaViewerScreen` (`ViewerSource.Explore`) in exact metric sort order with Next/Prev + **Jump to Timeline**.
        * Offline behavior (no-cache prompts, retry recovery) and sign-out cleanup (`exploreRepository` in-memory state wiped).
    * **Backend / Web gates (from 11A):**
        * `server/`: `cargo fmt --all -- --check`, `cargo clippy --all-features`, `just test` (release profile), plus `./scripts/update_sqlx.ps1` before the MR (because `locations.rs` modifies a compile-time `sqlx::query!`).
        * `web/`: `npm run proto:gen`, `npm run lint`, `npm run build`, and committed `web/tests/perf/results/*.json`.
