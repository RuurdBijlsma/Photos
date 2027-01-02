## Phase 10: Map, Viewer Mini-Map & GPS Location Editing

*(Map & mini-map browse uploaded geotagged server items only; GPS location editing updates server + local files. `LOCAL_ONLY` items do not appear on the full Map until backed up and processed.)*

* **Subphase map:**
    * **10A:** Shared map protos (`common.proto`) & backend geo / GPS audit & fixes.
    * **10B:** MapLibre Android SDK setup, styles, Map DTOs/API/repository, preferences & grid scale.
    * **10C:** Map entry points, full Map screen (`MapRoute`), `Dots` & `Heatmap` layers, date filter, bottom sheet & `ViewerSource.Map` wiring.
    * **10D:** Clustered photo thumbnail `Markers` layer (Coil bitmap pipeline, LRU cache, cluster leaves & GL badges).
    * **10E:** Media Info Panel mini-map card (with `MapSnapshotter` / `HorizontalPager` & gesture safety).
    * **10F:** GPS location editing (`EditMediaLocationUseCase`, `ViewerLocationCoordinator`, `LocationPickerDialog`, `LOCAL_ONLY` EXIF + `ACCESS_MEDIA_LOCATION` guards) & verification.

---

### 10A: Shared Proto (`common.proto`) & Backend Geo / GPS Audit & Fixes

**Goal:** Relocate Map protobuf definitions into `common.proto` and fix blocking `exiftool` GPS writes on the server before wiring Android clients.

* **Move Map protos into `common.proto`:**
    * Move `MapPhotoItem` and `MapPhotosResponse` from `server/crates/libs/common_types/proto/web.proto` (lines 36–44) into `server/crates/libs/common_types/proto/common.proto` with the same package, field numbers, and field names:
        * `MapPhotoItem`: `double latitude = 1; double longitude = 2; SimpleTimelineItem item = 3;`
        * `MapPhotosResponse`: `repeated MapPhotoItem items = 1;`
    * `server/crates/libs/common_types/build.rs` already registers `#[derive(serde::Serialize, serde::Deserialize)]` for `.api.MapPhotoItem` and `.api.MapPhotosResponse` (`.api` defaults to `camelCase`). No `build.rs` changes are needed; `web.proto` keeps `import "common.proto";`.
    * Android's `common.proto` already declares `java_package = "dev.ruurd.photos.core.network.proto"` and `java_multiple_files = true`.
    * Keep `web/src/proto/common.proto` and `android/app/src/main/proto/common.proto` byte-for-byte in sync with `server/crates/libs/common_types/proto/common.proto`, and update `web/src/proto/web.proto` in lockstep when removing the moved messages.
    * In `web/`, run `npm run proto:gen` and update imports from `generated/web` to `generated/common` in:
        * `web/src/scripts/services/mediaItemService.ts` (`MapPhotosResponse`)
        * `web/src/vues/views/main/MapView.vue` (`MapPhotosResponse`)
        * `web/src/vues/components/map/map-view/MapContainer.vue` (`MapPhotosResponse`)
        * `web/src/vues/components/map/map-view/MapDotsLayer.vue` (`MapPhotosResponse`)
        * `web/src/vues/components/map/map-view/MapHeatmapLayer.vue` (`MapPhotosResponse`)
        * `web/src/vues/components/map/map-view/MapMarkersLayer.vue` (`MapPhotosResponse`)
        * `web/src/scripts/mapUtils/mapUtils.ts` (`MapPhotoItem`, `MapPhotosResponse`)
    * Commit regenerated `web/src/scripts/types/generated/{common,web}.ts`. Because `web/**` changes, also commit a fresh `web/tests/perf/results/*.json` file for CI's `perf-gate.yml`.
    * Do **not** move Phase 11 messages (`VisitedLocation`, `LocationMediaItem`, `LocationDetailsResponse`, `StorageSummaryResponse`, etc.) in this phase.
* **Backend GPS write responsiveness fix (`common_services/src/api/photos/service.rs`, `common_services/src/utils.rs`):**
    * `update_media_item` currently calls `apply_gps_write(&file_path, gps)` synchronously inside an `async fn` (unlike `apply_datetime_write`, which already uses `tokio::task::spawn_blocking`). Because `write_media_gps` and `remove_media_gps` shell out to `exiftool` (up to 5 sequential subprocess calls for photos: 1 `MIMEType` read + 4 separate tag writes), move `apply_gps_write` into `task::spawn_blocking(...)` so GPS edits do not block Tokio workers in `photos_app` (matching `AGENTS.md`). Validate GPS coordinates *up front* alongside `timezone_offset_seconds` and `taken_at_local` — before stage 1 `apply_orientation_update` can rewrite the file, wipe thumbnails, or change `media_item_id` (`(-90.0..=90.0).contains(&x)` already rejects `NaN` and `±inf`) — and map join/exiftool errors to `AppError::Internal` matching `apply_datetime_write`.
    * Recommended efficiency win while touching `utils.rs`: batch the 4 photo GPS tags in `write_media_gps` / `remove_media_gps` into a single `et.execute_raw(&args)` call (matching `write_media_datetime`, cutting 4 full-file rewrites down to 1 and reducing time held in `spawn_blocking`). Keep `-P -n -overwrite_original` on writes (`remove_media_gps` currently omits `-n` and passes `-P -overwrite_original`) so `mtime` stays preserved. Note: `write_media_gps` also spawns an extra `exiftool` `read_tag("MIMEType")` round-trip even though `media_item.is_video` is already in Postgres (like `apply_datetime_write` selects); consider skipping that probe when `is_video` is known, and note `reprocess_media_item` calls `media_analyzer::MediaAnalyzer::builder().build().await` on every GPS save (worth profiling/reusing if edits feel slow).
    * Note (optional audit): `remove_media_gps` currently clears `all:GPSLatitude`, `all:GPSLatitudeRef`, `all:GPSLongitude`, `all:GPSLongitudeRef` (or `all:GPSCoordinates` for videos), leaving auxiliary tags like altitude/GPS timestamps untouched. Decide whether server-side removal should also clear those tags to match Android's `LOCAL_ONLY` clear.
* **Backend contract reference (no schema, migration, or router changes):**
    * `GET /api/photos/geo` (`photos_protected_router`) → `Protobuf<MapPhotosResponse>`:
        * `gps` already has `PRIMARY KEY (media_item_id)`, so the join is indexed. Payload is ~45–55 bytes/item on the wire (~500 KB uncompressed for 10k items, ~2.5 MB for 50k). `server/crates/apps/api/src/server.rs` already mounts `CompressionLayer::new()` globally; just verify `Content-Encoding` on `/api/photos/geo` once rather than adding middleware.
        * `GeoPhotosParams` (`#[serde(rename_all = "camelCase")]`): `startDate` (`Option<DateTime<Utc>>`), `endDate` (`Option<DateTime<Utc>>`), `includeTimestamps` (`bool`, default `false`).
        * `MediaItemStore::find_all_geo_by_user_id` already populates `sort_timestamp` (UTC epoch ms) and `timezone_offset_minutes` when `includeTimestamps=true`.
        * Filters against **`mi.sort_timestamp`** (unlike `/api/search`, which filters `mi.taken_at_utc`).
        * Orders only by `mi.sort_timestamp DESC` — **do not** add `, mi.id DESC`: `idx_media_item_geo_lookup` (`20261207205200_geo_lookup_include_taken_at_local.sql`) stores `id` in `INCLUDE` (not as a key column), so adding `, mi.id DESC` would break the pre-sorted Index-Only Scan and insert a `Sort` node. Android already re-sorts `(yearMonth, sortTimestamp, id) DESC` client-side.
    * `PUT /api/photos/{cloudId}/item` (`photos_protected_router`):
        * `gps` is `UpdateField<GpsEdit>` (`Ignore` / `SetNull` / `Value { latitude, longitude }`); coordinates validated to `-90..=90` and `-180..=180` (`400 BadRequest` otherwise).
        * Unlike orientation, `cloudId` does **not** change and thumbnails are **not** wiped (`ReprocessScope::MetadataOnly`). `exiftool` rewrites the file on disk (changing `size_bytes` and BLAKE3 `hash`, preserving `mtime`), and updates `gps`, `location`, `weather`, and `updated_at` synchronously before returning `200 OK` with `{ "mediaItemId": "<sameCloudId>" }`.
        * Rejects unowned (`403 Forbidden`, or `404` when deleted), binned (`400 BadRequest`), and missing-from-disk (`400 BadRequest`) items.
        * Note: the backend has **no** forward-geocoding search endpoint (`media_analyzer` geolocation is reverse-only).
* **Verification (10A):**
    * Existing `write_media_gps_updates_photo_and_video`, `remove_media_gps_clears_photo_and_video`, and `metadata_writes_preserve_file_modify_date` tests in `common_services/src/utils.rs` continue to pass.
    * Run in `server/`: `cargo fmt --all -- --check`, `cargo clippy --all-features`, and `just test` (release profile). No SQL queries change in 10A, so `./scripts/update_sqlx.ps1` is not needed.
    * Run in `web/`: `npm run proto:gen`, `npm run lint`, `npm run build`, and commit regenerated proto/perf files.

---

### 10B: MapLibre SDK Setup, Styles, Data Layer, Preferences & Grid Scale

**Goal:** Integrate MapLibre Native Android SDK with zero startup regression and build the online map data/caching layer and reusable style/GeoJSON helpers.

* **MapLibre Android SDK integration (`android/gradle/libs.versions.toml`, `android/app/build.gradle.kts`):**
    * Add a current **16 KB page-size aligned** release of `org.maplibre.gl:android-sdk` (verify OpenGL `android-sdk` vs. `android-sdk-vulkan` stability on test devices and confirm 16 KB ELF alignment for `minSdk = 35` / `targetSdk = 37`).
    * **Cold-start protection (`android/AGENTS.md`):** Do **not** call `MapLibre.getInstance(context)` in `PhotosApplication.onCreate` or `AppContainer.warmUp()`. Initialize lazily on first map composable entry (`MapRoute`, mini-map mount, or pin picker). Check the merged benchmark manifest for any unexpected `androidx.startup` initializers added by transitive dependencies (note: MapLibre's native `.so` adds ~10–15 MB per ABI to APK size, but is not loaded into RAM until initialized).
    * **Network isolation:** Do **not** configure MapLibre's global `HttpRequestUtil` with the app's auth `OkHttpClient`. Tile requests hit third-party hosts (`tiles.openfreemap.org`, `tiles.versatiles.org`, `mt0-3.google.com`) — passing `PersistentCookieJar` or `DynamicBaseUrlInterceptor` would leak session cookies or rewrite external tile URLs.
    * **Lifecycle & Compose interop (`features/map/components/MapLibreView.kt`):**
        * Reusable `AndroidView` wrapper forwarding `LocalLifecycleOwner` events (`onStart`/`onResume`/`onPause`/`onStop`/`onDestroy`/`onLowMemory`) and keeping state clean across configuration changes.
        * Support `textureMode(true)` (`MapLibreMapOptions`) so Compose clipping (`RoundedCornerShape`), `graphicsLayer` transforms, bottom sheets, dialogs, and predictive-back slides render cleanly without `SurfaceView` z-order/clipping glitches (mandatory for the mini-map card and pin-picker dialog).
        * Keep compact attribution visible/accessible on interactive maps (OpenStreetMap / OpenFreeMap / VersaTiles attribution requirement), snapping MapLibre's attribution/logo `UiSettings` margins to settled bottom-sheet states (peek vs. expanded) rather than updating them on every drag frame.
* **Map styles (`domain/model/MapModels.kt`, matching working styles in `web/src/vues/components/map/BaseMap.vue`):**
    * `LIBERTY` (light default): `https://tiles.openfreemap.org/styles/liberty`
    * `DARK_COLORFUL` (dark default): `https://tiles.versatiles.org/assets/styles/eclipse/style.json`
    * `SATELLITE`: inline MapLibre Style JSON v8 raster source with `https://mt0.google.com/vt/lyrs=s&x={x}&y={y}&z={z}` (through `mt3`), `tileSize = 256`, explicit attribution and appropriate `maxzoom` — **omitting** `BaseMap.vue`'s `terrarium` DEM source and `terrain` block.
    * **Omit** Stadia Maps styles (`TERRAIN`, `WATERCOLOR`, `DARK`), which require paid API keys off-localhost.
    * Default style follows app dark mode (`DARK_COLORFUL` vs. `LIBERTY`) until the user explicitly picks one.
* **Preferences & Grid scale:**
    * Add `MapPreferencesStore` (`core/network/MapPreferencesStore.kt`, DataStore + `InMemoryMapPreferencesSource` for tests, mirroring `GridScalePreferencesStore` / `SearchPreferencesStore`) persisting optional `stylePreset: MapStylePreset?` (`null` = follow theme) and `layerMode: MapLayerMode` (`MARKERS` default). Keep it lazy / **out** of `AppContainer.warmUp()` to avoid cold-start DataStore I/O.
    * Add `MAP("grid_scale_map", TimelineGridScale.NORMAL_SQUARES)` to `GridScaleViewer` in `TimelineGridScale.kt` (no migration needed; extend `GridScalePreferencesTest.kt`).
* **Retrofit API (`PhotosApiService.kt`):**
    * `@GET("api/photos/geo") suspend fun getGeoPhotos(@Query("startDate") startDate: String? = null, @Query("endDate") endDate: String? = null, @Query("includeTimestamps") includeTimestamps: Boolean = true): Response<MapPhotosResponse>`
    * Verify converter ordering (`Scalars` → `Proto` → `kotlinx-serialization`) routes `MapPhotosResponse` through `ProtoConverterFactory` (extend `PhotosApiConvertersTest.kt`).
* **Domain models & pure helpers (`domain/model/MapModels.kt`):**
    * `@Immutable MapPhotoPoint`: store compact coordinate + `RemoteMediaSeed` / primitive fields (plus precomputed `yearMonth` mapped once on `dispatchers.default`), rather than retaining full generated `SimpleTimelineItem` proto objects alongside `TimelineMediaProjection` and C++ MapLibre `Feature`s across 10k–50k items.
    * `@Immutable enum class MapLayerMode { MARKERS, DOTS, HEATMAP }`
    * `@Immutable enum class MapStylePreset { LIBERTY, DARK_COLORFUL, SATELLITE }`
    * Pure JVM-testable helpers:
        * Date-range filtering over `MapPhotoPoint` (using `sortTimestamp` / precomputed `yearMonth` when present) and deriving `availableMonths: ImmutableList<YearMonth>` directly from the loaded geotagged items (avoiding an extra `/api/search/params` call and keeping month bars exact for geotagged media).
        * Viewport bounding-box filtering (`filterByBounds(points, west, south, east, north)`, handling anti-meridian wrap cleanly).
        * Initial camera calculation (focus `(lat, lon)` at zoom `~16` if passed, single point at zoom `~11`, bounds fit with padding & `maxZoom = 14` otherwise — matching `MapContainer.vue`).
        * Native MapLibre `Feature` / `FeatureCollection.fromFeatures(...)` builder run on **`dispatchers.default`** (only calling `source.setGeoJson(collection)` on the main thread; avoiding both main-thread wrapper allocation drops and large JSON string serialization/parsing in C++) carrying **minimal** properties only (`id`, `isVideo`, `hasThumbnails` — do **not** duplicate `ratio`, `durationMs`, `sortTimestamp`, or `timezoneOffsetMinutes` into C++ GeoJSON memory) + heatmap curve constants matching `web/src/scripts/mapUtils/heatmapConfig.ts`.
* **Repository (`domain/repository/MapRepository.kt`, `data/repository/MapRepositoryImpl.kt`):**
    * Application-scoped lazy dependency in `AppContainer` (NOT added to `warmUp()`).
    * In-memory `StateFlow<ImmutableList<MapPhotoPoint>?>` backed by `SingleFlightGroup` deduplication (`ensureLoaded(force = false)`), keeping cached points on transient refresh errors.
    * Subscribe to `MediaRefreshCoordinator`:
        * `cloudItemsChanges`: remove `deleted` cloud IDs immediately; mark cache stale/dirty when `upserted` IDs arrive (without eagerly refetching in the background, so GPS edits from the viewer or web trigger a fresh fetch next time the map is opened, resumed, or refreshed — this also covers in-place `SYNCED` rotations, which emit `upserted` rather than `redirectedMediaIds`).
        * `redirectedMediaIds`: note this emits media IDs (`oldMediaId` to `newMediaId`), not bare `cloudId`s (e.g. `"cloud_<old>"` → `"cloud_<new>"` for `CLOUD_ONLY` rotations, or Room ID → `"cloud_<id>"` on Pass 2 merge; `SYNCED` rotations keep `oldId == newId` and don't emit it). Only strip `"cloud_"` and rewrite cached points when both IDs carry the `"cloud_"` prefix.
    * `clearInMemoryState()` called in `DefaultAppContainer.clearSessionData()` guarded with `if (mapRepositoryLazy.isInitialized())`; unconditionally call `mapPreferencesSource.clearAll()` inside `withContext(dispatchers.io)` on sign-out.
* **Verification (10B):**
    * JVM unit tests: `MapModelsTest` (date filtering, `availableMonths` derivation, bounding-box filtering incl. anti-meridian, initial camera target, GeoJSON builder), `MapRepositoryImplTest` (single-flight load, delete/redirect handling, dirty mark on upsert, `clearInMemoryState`), `MapPreferencesSourceTest`, `GridScalePreferencesTest` (`GridScaleViewer.MAP`), and `PhotosApiConvertersTest` (`MapPhotosResponse`).

---

### 10C: Map Entry Points, Full Map Screen (`MapRoute`), `Dots` & `Heatmap` Layers & `ViewerSource.Map`

**Goal:** Ship the working end-to-end interactive Map screen with pure GL `Dots` and `Heatmap` layers, date range filter, expandable viewport photo sheet, and full viewer integration (before adding the Coil→GL clustered thumbnail `Markers` layer in 10D).

* **Navigation & entry points (`NavRoutes.kt`, `CollectionsTabContent.kt`, `MainScreen.kt`):**
    * Add `@Serializable data class MapRoute(val focusLat: Double? = null, val focusLon: Double? = null)`.
    * `ViewerSource.Map` already exists in `NavRoutes.kt` and is already classified as ephemeral in `ViewerStackState`'s `decodeViewerSource` (dropped on process-death restore, while `MapRoute` stays reconstructible).
    * **`CollectionsTabContent.kt`:** Add a **Places** section (between **People** and **Library**, matching Phase 11's layout) with **Map** as the first entry card (`onOpenMapClick`, threaded through `MainScreen` / `AuthenticatedSession`), leaving clean room for Phase 11's Visited Places carousel.
    * **`MainScreen.kt` (`MainDestination.EXPLORE`):** Add a **Map** entry card inside Explore (replacing the bare `PlaceholderTabContent` with a minimal Explore shell that Phase 11 expands with Histograms & Explore Browser).
* **Map ViewModel (`features/map/MapViewModel.kt`):**
    * Entry-scoped per `backStackEntry.id` (`"${userKey}_map_$entryId"`).
    * Owns a screen-owned `RemoteTimelineProjectionSource(groupingMode = TimelineGroupingMode.BY_MONTH, linkLocalCopies = true, removeOnCloudDelete = true, scope = viewModelScope)`. `RemoteTimelineProjectionSource` has no `stop()`/`cancel()` method — its private `observerJob` is cancelled automatically when `viewModelScope` cancels in `onCleared()`.
    * Loads full geotagged dataset once via `mapRepository.ensureLoaded()` (and re-checks the repository's dirty flag on `ON_RESUME` / returning to top entry so GPS edits made from the viewer refresh pins automatically; also exposes pull/button refresh with `force = true`), derives `availableMonths`, applies `DateRangeSelection` locally in `dispatchers.default` (instant apply feedback, zero network churn; for `DateFilterGranularity.DAY`, compare against each item's local wall-clock date derived from `sortTimestamp` + `timezoneOffsetMinutes` matching `yearMonth`, not raw UTC), and only pushes a new GeoJSON `FeatureCollection` when the date filter or loaded dataset changes (never on pan/zoom).
    * **Hydrate once, filter in memory:** Hydrate the loaded `MapPhotoPoint` list once into a `Map<String, TimelineMediaProjection>` keyed by `cloudId` (owned by `MapViewModel`, released in `onCleared()` — never stored in application-scoped `MapRepository`), and keep that map in sync with `MediaRefreshCoordinator.cloudItemsChanges` (`deleted` + `upserted`), `localCopiesRemoved`, and `redirectedMediaIds` (otherwise `RemoteTimelineProjectionSource` only updates the currently visible slice and the next pan/zoom restores stale rows). On pan/zoom, track `visibleBounds` and optional `selectedClusterItemIds: ImmutableSet<String>?` strictly from **`onCameraIdle`** (never `onCameraMove`), debounce `~150–250ms`, **explicitly deduplicate and sort by `(yearMonth, sortTimestamp, id) DESC`** (because `setItems(...)` bypasses `RemoteTimelineProjectionSource.finalizeItems`), and push the slice via **`projectionSource.setItems(...)`** rather than calling `hydrateAndSet(...)` (which would re-query SQLite via chunked `getAllByCloudIds` on every pan). While the bottom sheet is collapsed to peek, **only** update the `"In View · N"` header count and defer `projectionSource.setItems(...)` + `CalculateTimelineLayoutUseCase` until the sheet moves past peek.
    * Reuses `CalculateTimelineLayoutUseCase` (`BY_MONTH`, `GridScaleViewer.MAP`), `MediaSelectionController`, and `MediaSelectionUseCase` (matching `CameraDetailViewModel` / `PersonDetailViewModel` / `SearchViewModel`).
    * Ensures `BY_MONTH` ordering: `RemoteMediaHydrator` sorts `(yearMonth, sortTimestamp, id) DESC` client-side since `find_all_geo_by_user_id` only orders by `sort_timestamp DESC`.
    * Handles `MediaRefreshCoordinator` deletions, local-copy removals, and redirects seamlessly through `RemoteTimelineProjectionSource`.
* **Pure GL MapLibre layers (`features/map/components/MapLayers.kt`):**
    * Re-register GeoJSON source and layers on every style load (`onDidFinishLoadingStyle`), since switching styles clears runtime MapLibre layers/images.
    * **Dots (`MapDotsLayer.vue` parity):** Native `CircleLayer` with zoom-interpolated radius (`1→4`, `8→5`, `13→7`, `16→9`), theme `primary` fill, white `1.5dp` stroke, `0.85` opacity.
    * **Heatmap (`MapHeatmapLayer.vue` + `heatmapConfig.ts` parity):** Native `HeatmapLayer` (`maxzoom = 16`, intensity/radius/opacity curves and thermal color stops matching `HEATMAP_CONFIG`) fading into a high-zoom `CircleLayer` (`minzoom = 13`).
    * Note: Until 10D adds the thumbnail `Markers` layer, render `MapLayerMode.MARKERS` via `Dots` as a temporary fallback (keeping the `MapPreferencesStore` default unchanged so users automatically upgrade to `Markers` once 10D lands).
* **Map Screen UI (`features/map/MapScreen.kt`):**
    * Edge-to-edge map using `WindowInsets.statusBarsIgnoringVisibility` (matching `MainScreen` so hero bounds stay pixel-exact when viewer toggles system bars).
    * Floating Material 3 controls (`CircleShape` / `PhotosRadii.Card` opaque tonal surfaces per `Style_and_Layout.md`):
        * **Top bar:** Back button, item count / loading indicator pill, **Date range** filter button with active indicator dot/chip (opening the reused **`DateRangeFilterSheet`** from Phase 9D — keep apply-on-button, no live slider `setGeoJson` rebuilds), and **Layers / Style** button opening a clean bottom sheet/popover (`Dots` / `Heatmap` here, plus `Markers` enabled in 10D, and `Light` / `Dark` / `Satellite`).
        * **Fit all** FAB/pill when zoomed into a focus coordinate or empty area.
    * **Expandable bottom sheet** (`BottomSheetScaffold` or peek/half/full sheet, `PhotosRadii.Sheet = 30.dp`):
        * Header: `"In View · N"` (or `"Cluster · N"` with `"Show all in view"` clear chip when a cluster is selected in 10D).
        * Content: **`JustifiedMediaGrid`** (`BY_MONTH`, `TimelineScrubber`, `FloatingDatePillOverlay`, `GridScaleViewer.MAP`, `SelectionChrome` with `Share`, `Add to album`, `Bin`, `Back up`, `Delete from device`, `Find similar`).
        * Empty viewport state: `"No items in this area"` + `"View all photos"` button (fits bounds to all filtered items).
    * Clean full-screen states: initial loading, offline with no cache (`"Connect to load your map."` + retry), empty library (`"No geotagged photos yet."`), and error retry.
    * **`BackHandler` precedence** (lowest → highest): exit `MapRoute` → collapse expanded sheet / clear cluster selection → clear `SelectionChrome` selection.
* **`ViewerHost` & `AuthenticatedSession.kt` wiring:**
    * Add `composable<MapRoute>` wrapped in `ViewerHost` with `projectionSourceOverride = mapViewModel.projectionSource`, `allowJumpToTimeline = true`, `onOpenAlbum`, `onOpenPerson`, `onOpenCamera`, `onFindSimilar`, `onJumpToTimeline`, and `hiddenMediaId` / `pendingScrollSignal` (matching `SimilarSearchRoute` / `PersonDetailRoute` / `CameraDetailRoute`).
    * Add `openMapFromViewer(sourceEntryId, lat, lon)` helper in `AuthenticatedSession.kt` matching `openAlbumFromViewer` / `openPersonFromViewer` / `openCameraFromViewer`:
        * If the top entry is already `MapRoute`, clear the viewer overlay and trigger an explicit fly-to signal (e.g., a per-entry signal mirroring `pendingScrollSignals`, or calling `flyTo(lat, lon)` on the top entry's `MapViewModel`) rather than stacking a duplicate `MapRoute` (`MapRoute` nav args are immutable, so dismissing the viewer alone will not move the camera).
        * Otherwise suspend the viewer via `viewerStack.suspendForPush(sourceEntryId)` and `navController.navigate(MapRoute(focusLat = lat, focusLon = lon))`.
    * `AppContainer.kt`'s `projectionSourceFor(ViewerSource.Map)` remains `EmptyTimelineProjectionSource` because `ViewerHost` supplies `projectionSourceOverride`.
* **Verification (10C):**
    * `MapViewModelTest` covering initial load/error/offline states, date filter application & `availableMonths`, viewport bounds filtering, cluster selection/clear, `BY_MONTH` cross-timezone sort, `GridScaleViewer.MAP` persistence, and `MediaRefreshCoordinator` deletion/redirect updates.
    * On-device smoke test of entry points, `Dots` & `Heatmap` layers, style switching, date filter, bottom sheet grid & selection, and `ViewerSource.Map` open/dismiss + Jump to Timeline.

---

### 10D: Clustered Photo Thumbnail `Markers` Layer

**Goal:** Add the native GL clustered photo-thumbnail `Markers` mode (`MapMarkersLayer.vue` parity) with bounded Coil decoding, style-independent bitmap caching, and cluster/marker tap selection.

*(Note: 10E and 10F do not depend on 10D, so 10C → 10E → 10F → 10D is also a valid execution order if you want viewer mini-map and GPS editing working earliest.)*

* **Clustered GeoJSON source & GL layers (`features/map/components/MapLayers.kt`):**
    * Primary clustered GeoJSON source with `cluster = true`, `clusterMaxZoom = 17`, `clusterRadius = 48` (matching `MapMarkersLayer.vue`).
    * Use native GL `SymbolLayer` + `CircleLayer` (never thousands of Android `View` markers).
    * Show a fallback `CircleLayer` dot immediately while thumbnails load or when offline so points are always visible.
    * **Separate display & selection sources (important MapLibre constraint):** Auto-generated cluster features only carry `cluster`, `cluster_id`, `point_count`, and `point_count_abbreviated` — they do **not** expose a representative photo's `cloudId`. Maintain a **small unclustered display `GeoJSONSource`** containing only the currently visible clusters and unclustered points (each with `{ thumbId, pointCount, isVideo }`) populated on `onCameraIdle`, so the thumbnail `SymbolLayer` can reference `thumbId` directly. Keep the currently selected marker/cluster in a **separate 1-feature highlight source** (never mutate `selected` in the main clustered source, which would re-cluster the entire library on every tap).
    * Render cluster count badges (`primary` pill, white border), video indicators (accent border matching `#ff9800` in `MapMarkersLayer.vue` or tiny play icon), and selected-marker highlight rings via **native GL layer expressions** driven by the display/highlight sources. Because GL `SymbolLayer` cannot CSS-clip bitmaps to circles or rounded squares, mask/round-crop the `Bitmap` once when placing it in the LRU (keyed by shape + `cloudId`, keeping count text and selection rings out of the bitmap so `12 → 13` and selection toggles still trigger zero bitmap redraws or GPU re-uploads).
* **Coil → MapLibre bitmap pipeline & LRU cache:**
    * Fetch thumbnails through the app's Coil `ImageLoader` using `MediaImageRequests.previewModel(..., bypassPlatformThumbnail = false)` — **critical:** the default `bypassPlatformThumbnail = !isVideo` skips `ContentResolver.loadThumbnail` and decodes full-res 12–50 MP camera originals on disk for `SYNCED` photos (alternatively fetch `144p.avif` directly when `hasThumbnails == true` and online, keeping `MediaStore` as fallback). Keep requests through Coil (never MapLibre's HTTP stack) to preserve auth cookies for the `hasThumbnails == false` `/api/photos/{cloudId}/thumbnail?size=...` fallback and reuse Coil's 1 GB disk cache, defaulting to ladder-snapped **`heightPx = 144`** (~81 KB ARGB_8888 vs. 2.8× more memory/decode for `240`).
    * Configure the Coil `ImageRequest` with **`.allowHardware(false)`** (hardware `Bitmap`s crash `Style.addImage` / `Canvas`) **and `.memoryCachePolicy(CachePolicy.DISABLED)`** (otherwise software marker bitmaps miss Coil's hardware timeline entries, duplicate RAM across both caches, and evict timeline grid tiles). When inserting into the LRU, copy/mask into **`Bitmap.Config.ARGB_8888`** (`LibavifDecoder` outputs 2×-size `RGBA_F16` for 10-bit HDR AVIFs).
    * Bound concurrent fetches to **`Semaphore(3–4)`** (not 6 — `PhotosImageLoader` configures `LibavifDecoder` with `threads = 2` and shares `okHttpClient`, so higher concurrency competes with MapLibre's tile workers, `RenderThread`, and API calls), cancelling out-of-viewport requests on the next `onCameraIdle`. Register images on the main thread guarded by `style === currentStyle` / `!isDisposed`.
    * Keep the decoded `Bitmap` LRU separate from MapLibre's style registration set so switching styles (`onDidFinishLoadingStyle`) re-uploads cached textures instantaneously without re-decoding AVIFs. **Evict GPU textures too:** track registered style image IDs and call `style.removeImage(id)` when an entry leaves the LRU (skipping IDs still referenced by the active display `GeoJSONSource`); clear the LRU on `onLowMemory` / `onDestroy`.
* **Cluster preview & tap interactions:**
    * Use `source.getClusterLeaves(clusterFeature, 1, 0)` when picking a cluster's preview thumbnail on pan/zoom (avoiding loading thousands of leaves for large city clusters on every move), **cache `clusterId → thumbId` per GeoJSON generation** (invalidated only when `setGeoJson` changes), and cancel stale leaf-lookup coroutines on the next `onCameraIdle` before updating the small display `GeoJSONSource`. Trigger `queryRenderedFeatures` strictly on `onCameraIdle` (plus style load / GeoJSON update), never per `onCameraMove` frame.
    * **Cluster & marker taps:** Tapping a cluster with `pointCount` above a reasonable cap (e.g. `> 500–1,000`) should zoom in via `getClusterExpansionZoom` instead of pulling thousands of leaves over JNI into the bottom sheet; smaller clusters query `source.getClusterLeaves(clusterFeature, count, 0)` to filter the sheet (and/or zoom in on second tap). Tapping an unclustered marker selects that item; tapping empty map space clears cluster selection.
    * Enable **`Markers`** in `MapScreen`'s Layers / Style switcher and remove the 10C temporary `Dots` fallback.
* **Verification (10D):**
    * On-device verification of dense city panning (smooth frame pacing, bounded memory, zero hardware-bitmap crashes), `Markers` thumbnail loading (incl. `hasThumbnails == false` fallback and video accent border), cluster count badges, tapping clusters to filter the sheet vs. tapping empty space to clear, style switching re-uploading textures without re-decoding, and offline fallback dots.

---

### 10E: Media Info Panel Mini-Map

**Goal:** Show a compact, crisp mini-map preview inside `MediaLocationSection` that navigates directly to `MapRoute(lat, lon)` without spawning GL contexts on offscreen viewer pages or fighting viewer gestures.

* **UI (`MediaInfoSections.kt`, `MediaInfoPanel.kt`):**
    * Inside `MediaLocationSection`, when `latitude != null && longitude != null`, embed a compact rounded MapLibre mini-map card (`~160–180.dp` height, rounded top/inner corners matching `20.dp` / `PhotosRadii.NestedCard`) centered on `(latitude, longitude)` at zoom `~11–12` with a `primary`-colored pin marker, matching the current app dark/light style (`DARK_COLORFUL` vs. `LIBERTY`).
    * Keep the existing place label, formatted coordinates, and **`"Open in Maps"`** (`geo:` intent with OpenStreetMap web fallback).
    * Split click targets cleanly inside `MediaLocationSection` (do **not** keep the whole row clickable for external `geo:` Maps as today): tapping the mini-map card invokes `onOpenMap(latitude, longitude)` → `openMapFromViewer(...)` (suspending the viewer and pushing `MapRoute(focusLat, focusLon)`), tapping `"Open in Maps"` launches the external `geo:` intent, and tapping `"Edit"` / `"Add location"` opens `LocationPickerDialog`.
* **Critical `HorizontalPager` & gesture safety:**
    * `MediaViewerPager` uses `beyondViewportPageCount = 1` and mounts `InlineMediaInfoPanelLayout` whenever `transition.shouldShowInfoPanel || infoPanelAlpha > 0.005f`.
    * **Never** keep live MapLibre GL/Vulkan contexts mounted on offscreen pager neighbors (`N ± 1`), during rapid horizontal swiping, or while dragging/closing the viewer.
    * Pass `isMiniMapActive = isSettledPage && transition.isInfoPanelActive && isTopEntry` down through `MediaViewerPager` → `InlineMediaInfoPanelLayout` → `MediaInfoPanel` → `MediaLocationSection` (verify `transition.isInfoPanelActive` / `panel.isActive` turns `true` reliably for both swipe-up and programmatic `"About"` opens, and clears when closing or dragging away):
        * **Recommended primary path (`MapSnapshotter`):** For a non-interactive static preview card, prefer rendering via `MapSnapshotter` into a **small** LRU `Bitmap` cache (e.g. `4–6` bitmaps / `~8–12 MB`, since one `1080 × 510` `ARGB_8888` snapshot is `~2.2 MB`; prefer `RGB_565` or slightly lower `pixelRatio` to halve RAM) keyed by `(roundedLat, roundedLon, isDark, sizeBucket)` — rounding `lat`/`lon` to ~3 decimals (`~100 m`, matching zoom 11–12 where 1 px is `30–75 m`) so burst/trip shots share cached snapshots — and displaying a plain Compose `Image`. This avoids spawning persistent `MapView` EGL contexts, eliminates `textureMode` compositing cost, eliminates gesture conflicts, and renders instantaneously on revisit or when stepping Next/Prev with the info panel open (keeping live `MapView` strictly for `MapRoute` and `LocationPickerDialog`). Note that `MapSnapshotter` still spins up an offscreen GL/EGL context internally: initialize `MapLibre.getInstance(context)` lazily first, debounce (`~100–150ms`) or serialize snapshots (at most one active at a time during rapid swiping), explicitly call `cancel()` in `DisposableEffect` on dispose / page change / `isTopEntry == false`, and handle `ErrorHandler` callbacks cleanly when offline so the card falls back to the tonal placeholder instead of hanging or retrying in a loop.
        * **Alternative (`textureMode(true)` live `MapView`):** When `isMiniMapActive == false`, render a lightweight tonal placeholder card matching the exact mini-map height (preventing layout jumps as `infoPanelAlpha` fades or pages settle). When `isMiniMapActive == true`, defer attachment by one frame (`withFrameNanos`) so the end of the swipe-up spring does not hitch, attach a non-interactive `MapView` (`uiSettings.setAllGesturesEnabled(false)`, compass/logo/attribution clutter hidden or compact) covered by a transparent Compose click-only overlay, and cleanly pause/stop/destroy it in `DisposableEffect` on dispose, page change, `isTopEntry == false`, or info panel close.
* **Verification (10E):**
    * On-device check swiping rapidly through geotagged photos in `MediaViewerScreen` (no GL lag, no OOM, no gesture conflict with swipe-up/swipe-down/horizontal paging), tapping the mini-map pushes `MapRoute` centered on the photo, and predictive back returns cleanly to the suspended viewer + info panel.

---

### 10F: GPS Location Editing (`EditMediaLocationUseCase`) & End-to-End Verification

**Goal:** Add full Add / Edit / Remove GPS location support for `CLOUD_ONLY`, `SYNCED`, and `LOCAL_ONLY` items, with strict permission, ownership, MIME, and active-upload guards.

* **Eligibility & pure helpers (`domain/model/MediaMutationPolicy.kt`):**
    * Add `canEditLocation(item, details, localInfo, isOnline, isTransferring, isOwned, hasLocationPermission)`:
        * `!isOwned` → `false` (unowned shared-album items are read-only)
        * `isTransferring` → `false` (checked both at UI/dialog open **and** directly against `uploadQueueStore.getByMediaId(item.id)?.status?.isActiveTransfer == true` at commit time, matching `ViewerDateTimeCoordinator`)
        * `item.cloudId != null` → `isOnline && details != null && !details.isMissing` (covers `CLOUD_ONLY` and `SYNCED` photos & videos; note server `exiftool` expects QuickTime `Keys:GPSCoordinates` for videos and may reject `.mkv`/`.avi`/`.webm`, so surface HTTP errors cleanly without mutating Room)
        * `LOCAL_ONLY` → `!item.isVideo && item.localContentUri != null && hasLocationPermission && (localInfo?.mimeType?.lowercase(Locale.US) in LOCAL_EXIF_WRITABLE_MIME_TYPES)` (restricted to `JPEG`, `PNG`, `WebP` — disabled for `LOCAL_ONLY` videos & `HEIC`/`AVIF`/`GIF` until backed up, and gated on `ACCESS_MEDIA_LOCATION` so OS-stripped EXIF never falsely looks locationless).
    * Add `buildGpsUpdateRequest(initialLat, initialLon, editedLat, editedLon): UpdateMediaItemRequestDto?`: returns `null` on no-op, `PatchField.SetNull` on removal, or `PatchField.Value(GpsEditDto(lat, lon))` on add/edit (leaving all other `PatchField`s `Ignore`).
    * Add `isValidCoordinates(lat, lon)` (`isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0`) and cardinal formatting helper (`"52.3676° N, 4.9041° E"`, matching `EditLocationCard.vue`). Note: `MediaInfoFormat.coordinates(lat, lon)` already exists and formats `"%.5f, %.5f"` — decide whether to keep `"%.5f, %.5f"` in `MediaLocationSection` or unify both surfaces on the cardinal format.
* **`MediaLocationSection` & `MediaInfoPanel` updates (`MediaInfoPanel.kt`, `MediaInfoSections.kt`):**
    * Stop hiding `MediaLocationSection` when GPS is null: render whenever `(model.latitude != null && model.longitude != null) || model.placeLabel != null || canEditLocation || needsLocalLocationPermission` (hidden when `isBinMode == true`).
    * Three states:
        1. **Coordinates present:** Mini-map card + place label + coordinates + `"Open in Maps"` + **`"Edit"`** action (when `canEditLocation`).
        2. **No coordinates & `canEditLocation`:** Compact row with location icon, `"No location"`, and **`"Add location"`** action.
        3. **`LOCAL_ONLY` missing `ACCESS_MEDIA_LOCATION`:** Show a subtle permission row (`"Allow location access to view or edit GPS metadata"` when locally writable, or `"Allow location access to view GPS metadata"` for `LOCAL_ONLY` videos / non-writable MIMEs like `HEIC`) with a button triggering the `ACCESS_MEDIA_LOCATION` permission launcher (falling back to app settings / hint if permanently denied, since `MainScreen.kt` already prompts once on launch) — never displaying `"No location"` / `"Add location"` over potentially existing OS-stripped EXIF tags. Immediately reload `localInfo` for the active item after the permission is granted (verifying `ViewerMetadataLoader` forces a fresh read rather than keeping a cached OS-stripped `localInfoById` entry) so coordinates and `"Add location"` appear without leaving the viewer.
    * Wire `canEditLocation`, `needsLocationPermission`, `onEditLocation`, `onRequestLocationPermission`, and `onOpenMap` through `MediaViewerPager` and `MediaViewerScreen`.
* **`LocalFileOverwriteHelper.kt` GPS methods:**
    * Add `writeGps(contentUri: String, latitude: Double, longitude: Double): Long?` calling `editLocalExif { setLatLong(latitude, longitude) }`.
    * Add `removeGps(contentUri: String): Long?` calling `editLocalExif` and explicitly clearing all 11 core tags to `null` before `saveAttributes()` (also consider clearing `TAG_GPS_IMG_DIRECTION`/`REF`, `TAG_GPS_SPEED`/`REF`, `TAG_GPS_DEST_BEARING`/`REF`, and `TAG_GPS_H_POSITIONING_ERROR`, which modern Pixel/iPhone cameras commonly write):
        * `ExifInterface.TAG_GPS_LATITUDE`
        * `ExifInterface.TAG_GPS_LATITUDE_REF`
        * `ExifInterface.TAG_GPS_LONGITUDE`
        * `ExifInterface.TAG_GPS_LONGITUDE_REF`
        * `ExifInterface.TAG_GPS_ALTITUDE`
        * `ExifInterface.TAG_GPS_ALTITUDE_REF`
        * `ExifInterface.TAG_GPS_DATESTAMP`
        * `ExifInterface.TAG_GPS_TIMESTAMP`
        * `ExifInterface.TAG_GPS_PROCESSING_METHOD`
        * `ExifInterface.TAG_GPS_AREA_INFORMATION`
        * `ExifInterface.TAG_GPS_DOP`
    * Reuses existing `editLocalExif` (`openFileDescriptor("rw")` → `saveAttributes()` → `queryDataPath` → `awaitMediaScan` → `querySize`). Verify on device that `MediaStore` / `ExifInterface` re-reads cleared GPS cleanly across JPEG, PNG, and WebP.
* **`EditMediaLocationUseCase.kt` (mirroring `EditMediaDateTimeUseCase.kt`):**
    * **`CLOUD_ONLY`:** Call `PUT /api/photos/{cloudId}/item` (`Value` or `SetNull`) → evict `fullResFileCache.evict(cloudId)`, `shareCache.evict(cloudId)` + `shareCache.evict(item.id)`, `mediaDetailsRepository.evict(listOf(cloudId))`, `mediaRefreshCoordinator.invalidateCloudItems(listOf(cloudId))` (also invalidates `MapRepository`), and `syncNowAndAwait()`.
    * **`SYNCED`:**
        * *Photos (`!item.isVideo`):* Obtain `MediaStore.createWriteRequest` **before** calling `PUT` (throwing `WriteConsentDeniedException` if denied, matching `EditMediaDateTimeUseCase`). Call `PUT` → evict `fullResFileCache` & `shareCache` → overwrite local photo via `localFileOverwriteHelper.overwriteFromCloud(...)` so local `size_bytes` and BLAKE3 match the server (known tradeoff matching `EditMediaDateTimeUseCase`: the server runs `exiftool` + `MediaAnalyzer` reverse geocoding/weather synchronously before returning `200 OK`, and `overwriteFromCloud` then re-downloads the full original photo — expect multi-second saves on cellular or large originals) → update Room (`sizeBytes`, `autoBackupSuppressed = false`, `blake3Hash = null`) and track `markLocalOverwriteStale` / `clearLocalOverwriteStale` → invalidate details & coordinator + `syncNowAndAwait()`.
        * *Videos (`item.isVideo`):* Skip `createWriteRequest` and skip local file overwrite (avoiding multi-GB re-downloads). Call `PUT` → evict `shareCache` → invalidate details & coordinator + `syncNowAndAwait()`.
    * **`LOCAL_ONLY` (JPEG, PNG, WebP only):** Obtain `MediaStore.createWriteRequest` → call `localFileOverwriteHelper.writeGps(...)` or `removeGps(...)` → update Room (`sizeBytes`, reset `blake3Hash = null`) → evict `shareCache.evict(item.id)`.
    * Note: `MediaWriteConsent` is already hosted at `AuthenticatedSession` root above `NavHost` and `MediaViewerScreen`, so write consent requests survive dialog/viewer transitions cleanly.
* **`ViewerLocationCoordinator.kt` (mirroring `ViewerDateTimeCoordinator.kt`):**
    * Add `locationEditState: LocationEditState?` to `MediaViewerUiState`.
    * Run commit on `commitScope` (`applicationScope`) under `mutatingIds` lock with direct Room `uploadQueueStore?.getByMediaId(item.id)?.status?.isActiveTransfer == true` re-check.
    * Immediately update `localInfoById[item.id]` for `LOCAL_ONLY` edits/removals so the mini-map and coordinates update instantly; for server-backed items, reload `/item` after invalidation so the server's reverse-geocoded place label and weather appear.
    * Surface clear retry/error messaging when a `SYNCED` photo's server `PUT` succeeded while `overwriteFromCloud` failed.
* **Interactive pin-picker dialog (`features/viewer/components/LocationPickerDialog.kt`):**
    * Use a full-width Material 3 `Dialog` (`usePlatformDefaultWidth = false`, `PhotosRadii.Dialog = 28.dp`) — **or** a `ModalBottomSheet` with `sheetGesturesEnabled = false` — so panning the MapLibre map never fights sheet-dismiss gestures.
    * Interactive MapLibre map (`textureMode(true)`): tap anywhere to place/move the pin (starts centered on current coordinates at zoom `~12`, or world view zoom `~2` when adding), matching `EditLocationCard.vue`.
    * Toggleable manual Latitude / Longitude inputs with inline validation, tappable cardinal coordinate badge to copy, **`"Remove location"`** (only shown when editing existing coordinates), **`"Cancel"`**, and **`"Save"`** (with inline saving spinner).
    * **Place search (explicit note):** Because the server exposes no forward-geocoding endpoint, keep search optional & submit-only (never per-keystroke): use Android's **async listener-based API 33+ `Geocoder.getFromLocationName(..., listener)`** (since `minSdk = 35`, never the deprecated blocking overload) when `Geocoder.isPresent()`, ignoring stale callbacks if resubmitted or dismissed (falling back cleanly on devices without a geocoder backend; optionally allow submit-only Nominatim with a custom `User-Agent` and ≥1s throttle if desired), while pan/tap + manual lat/lon always work without Play Services.
    * Layer `BackHandler` inside `LocationPickerDialog` above `MediaViewerScreen` (dismisses picker when not saving).
* **Verification (10F):**
    * **JVM unit tests:**
        * `MediaMutationPolicyTest`: `canEditLocation` across `CLOUD_ONLY`, `SYNCED`, `LOCAL_ONLY` (MIME, video, missing `ACCESS_MEDIA_LOCATION`, `isTransferring`, unowned, missing on disk), `buildGpsUpdateRequest` (`Ignore` / `SetNull` / `Value` / no-op), and coordinate validation/formatting.
        * `EditMediaLocationUseCaseTest`: `CLOUD_ONLY` (cache eviction + sync), `SYNCED` photo (consent-before-`PUT`, overwrite success & failure/stale flag), `SYNCED` video (skips consent & overwrite), `LOCAL_ONLY` (write & 11-tag remove, `blake3Hash = null`, `sizeBytes` update), and `CancellationException` propagation.
        * `MediaViewerViewModelTest`: opening/saving/removing location, `ViewerSource.Map` active-item sync, and `isActiveItemMissing` / `mutatingIds` guards.
        * `ViewerStackState` test confirming `ViewerSource.Map` remains dropped on restore while `MapRoute` stays reconstructible.
    * **Quality gate (`android/`):** `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests, debug/release/benchmark builds).
    * **On-device verification matrix:**
        * Entry points from `Collections → Places → Map` and `Explore → Map`.
        * Map styles (`LIBERTY`, `DARK_COLORFUL`, `SATELLITE` — zero API keys, zero errors) and layer modes (`Markers` with thumbnails/clusters/video border, `Dots`, `Heatmap`), plus style switches re-registering layers cleanly.
        * Date range filter (`DateRangeFilterSheet` reused from Phase 9D) updates map points and bottom sheet immediately; clearing restores all items.
        * Viewport bottom sheet (`JustifiedMediaGrid`, `BY_MONTH`, `GridScaleViewer.MAP`, `SelectionChrome`), tapping a cluster filters to its leaves, tapping a tile opens `MediaViewerScreen` (`ViewerSource.Map`) with hero open/dismiss and **Jump to Timeline**.
        * Mini-map in `MediaInfoPanel`: smooth pager swiping (no offscreen GL lag), gesture isolation, tapping opens/flies `MapRoute(lat, lon)` and back returns to the suspended viewer + info panel; `"Open in Maps"` launches `geo:` intent.
        * GPS editing: Add/Edit/Remove on `CLOUD_ONLY` photo & video, `SYNCED` photo (verify local copy bytes/size match server after overwrite and `MapRoute` updates), `SYNCED` video (verify no local re-download), `LOCAL_ONLY` JPEG/PNG/WebP (verify `ExifInterface` + `MediaScannerConnection` persists new coords and clears all 11 tags on remove), and verify `LOCAL_ONLY` without `ACCESS_MEDIA_LOCATION` shows the permission prompt instead of `"No location"`.
        * Offline behavior (no-cache prompt, retry recovery, server GPS editing disabled while `LOCAL_ONLY` works) and sign-out cleanup (`mapRepository` + `mapPreferencesSource` wiped).
    * **Backend / Web gates (from 10A):**
        * `server/`: `cargo fmt --all -- --check`, `cargo clippy --all-features`, `just test` (release profile). No SQL queries change in 10A, so `./scripts/update_sqlx.ps1` is not needed.
        * `web/`: `npm run proto:gen`, `npm run lint`, `npm run build`, and committed `web/tests/perf/results/*.json`.
