# Phase 10B — MapLibre SDK, Styles, Data Layer, Preferences & Grid Scale Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Integrate MapLibre Android lazily with isolated networking, add map styles/models/GeoJSON helpers, persist map preferences and grid scale, and load/cache geotagged photos through a deduplicated repository with live refresh invalidation.

**Architecture:** SDK and Compose wrapper stay cold until first map composition; no startup initialization. Pure map models/helpers remain JVM-testable and emit compact `MapPhotoPoint`s and minimal-property MapLibre GeoJSON. `MapRepositoryImpl` owns an application-scoped in-memory snapshot, deduplicates loads through `SingleFlightGroup`, and reacts to `MediaRefreshCoordinator` by removing deletes immediately, dirty-marking upserts, and rewriting `cloud_` redirects. Preferences and repository are lazy in `AppContainer`; sign-out clears both.

**Tech Stack:** Kotlin, Jetpack Compose, MapLibre Android SDK `org.maplibre.gl:android-sdk`, MapLibre GeoJSON, Retrofit/protobuf, DataStore Preferences, kotlinx.coroutines Flow, JUnit 4.

**Spec:** `Z_MOBILE_DOCS/TODO/phase_10.md` §10B (lines 59–100).

## Global Constraints

- Min SDK is 35; target SDK is 37. Use a 16 KB-page-aligned MapLibre Android SDK release; verify the AAR/APK `.so` alignment before committing.
- Never call `MapLibre.getInstance(context)` in `PhotosApplication.onCreate` or `AppContainer.warmUp()`. Initialize lazily inside `MapLibreView` only.
- Never configure MapLibre's `HttpRequestUtil` with the app `OkHttpClient`, cookie jar, or `DynamicBaseUrlInterceptor`; tile hosts must use MapLibre's isolated networking.
- Retrofit converter order remains `Scalars` → `Proto` → `kotlinx-serialization`.
- Default style follows app dark mode until the user selects one (`stylePreset == null`). Styles are only `LIBERTY`, `DARK_COLORFUL`, `SATELLITE`; omit Stadia styles and satellite terrain/terrarium.
- Keep `MapPreferencesStore` and `MapRepository` lazy and out of `AppContainer.warmUp()`.
- Run Android commands from `android/`; commit with conventional prefixes.

## Review Focus

- A process cold start must not initialize MapLibre or open map DataStore → verify `rg "MapLibre\\.getInstance"` only finds `MapLibreView.kt`, `MapPreferencesStore` is absent from `warmUp()`, and merged benchmark manifest has no new unexpected startup initializer.
- MapLibre tile requests must never carry app auth cookies or base-URL rewrites → verify no `HttpRequestUtil` / `okHttpClient` wiring in map code, and `MapLibreView` creates a fresh `MapView` only inside composition.
- Coordinates around the date line must not disappear when `west > east` → `filterMapPointsByBounds` anti-meridian test covers points on both sides and excludes points outside.
- A failed refresh must not wipe already-visible map data → `MapRepositoryImplTest` returns cached points on HTTP failure while keeping dirty state retryable.
- Redirect events are media IDs, not bare cloud IDs; only both-`cloud_` pairs rewrite points → redirect test covers `cloud_`→`cloud_`, Room→`cloud_`, and non-cloud prefixes.

---

### Task 1: Map models, pure helpers, GeoJSON builder and heatmap constants

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/domain/model/MapModels.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/domain/model/MapModelsTest.kt`

**Interfaces:**
- Consumes: `DateFilterGranularity`, `computeYearMonth` / wall-clock helpers from `domain.model`, `org.maplibre.geojson.Feature`, `FeatureCollection`, `Point`.
- Produces:
  - `@Immutable enum class MapLayerMode(val storageKey: String) { MARKERS, DOTS, HEATMAP }` with `Default = MARKERS`, `fromStorageKey(String?)`.
  - `@Immutable enum class MapStylePreset(val storageKey: String, val styleUrl: String?) { LIBERTY, DARK_COLORFUL, SATELLITE }` with `fromStorageKey`, `defaultForDarkTheme(isDark)`, and top-level `SATELLITE_STYLE_JSON` plus `resolveMapStylePreset(preferred, isDark)`.
  - `@Immutable data class MapPhotoPoint(cloudId, latitude, longitude, isVideo, hasThumbnails, durationMs, ratio, sortTimestamp, timezoneOffsetMinutes, yearMonth)`.
  - `filterMapPointsByDateRange`, `deriveAvailableMapMonths`, `filterMapPointsByBounds`, `computeInitialMapCamera`, `buildMapPhotoFeatureCollection`, and `MapHeatmapConfig`.

- [ ] **Step 1: Write failing `MapModelsTest` tests**

Create tests that pin:
- Style presets: `LIBERTY` URL `https://tiles.openfreemap.org/styles/liberty`; `DARK_COLORFUL` URL `https://tiles.versatiles.org/assets/styles/eclipse/style.json`; `SATELLITE` inline JSON contains the four `mt0`–`mt3.google.com/vt/lyrs=s&x={x}&y={y}&z={z}` tile URLs, `"tileSize": 256`, explicit attribution, a numeric `maxzoom`, and contains neither `"terrarium"` nor `"terrain"`. `resolveMapStylePreset(null, isDark = true) == DARK_COLORFUL`, `resolveMapStylePreset(null, false) == LIBERTY`, and an explicit preset wins over theme.
- `MapPhotoPoint` stores `yearMonth` and does not retain a proto object.
- Date filtering: no bounds returns all; month-only start/end inclusive; day-granularity uses local wall-clock date derived from `sortTimestamp + timezoneOffsetMinutes * 60_000L` (test a UTC timestamp whose local date crosses midnight); points without the required timestamp are excluded when a day boundary applies; `availableMonths` are distinct ascending months.
- Bounds filtering: normal box inclusive; anti-meridian box `west = 170, east = -170` includes longitudes `175` and `-175`, excludes `0`; latitude outside range excluded; `south > north` yields empty.
- Initial camera: focus lat/lon → `Center(zoom = 16.0)`; empty → default `Center(40.0, 0.0, 3.0)`; one point → `Center(point, 11.0)`; multiple → `FitBounds` with min/max bounds, `paddingPx = 80`, `maxZoom = 14.0`.
- GeoJSON: features use `[longitude, latitude]`, preserve order, and each feature has exactly properties `id`, `isVideo`, `hasThumbnails` (no `ratio`, `durationMs`, `sortTimestamp`, or `timezoneOffsetMinutes`).
- Heatmap constants match `web/src/scripts/mapUtils/heatmapConfig.ts`: pointMinZoom `13`, heatmapMaxZoom `16`, intensity `0→0.2, 5→0.35, 10→0.7, 14→1.0`, radius `0→12, 5→18, 10→30, 16→25`, opacity `12→0.75, 16→0.0`, and the seven color stops in order.

Run from `android/`:

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.domain.model.MapModelsTest
```

Expected: FAIL because `MapModels.kt` does not exist.

- [ ] **Step 2: Implement `MapModels.kt`**

Use these exact semantics:
- `MapStylePreset.storageKey`s: `"liberty"`, `"dark_colorful"`, `"satellite"`; `fromStorageKey` returns `null` for unknown/missing. `SATELLITE_STYLE_JSON` is a Style JSON v8 document with a raster source named `satellite` and one raster layer, four Google satellite tile URLs, `tileSize = 256`, `maxzoom = 22`, `attribution = "Imagery © Google"`, and no DEM/terrain fields.
- `MapLayerMode.fromStorageKey` returns `MARKERS` for unknown/missing.
- Date filtering:
  - `startDate == null && endDate == null` returns all points as `ImmutableList`.
  - For a `MONTH` boundary compare `YearMonth`; for a `DAY` boundary compare the point's wall-clock `LocalDate` computed from `sortTimestamp` and `timezoneOffsetMinutes`, or exclude the point if `sortTimestamp <= 0`. Derive the point month from `yearMonth` when `> 0`, otherwise from wall-clock timestamp+offset. Inclusive start/end. Preserve input order.
  - `deriveAvailableMapMonths` returns distinct `YearMonth`s ascending, skipping points with no month; use `yearMonth` when present, else derive from timestamp+offset.
- Bounds: inclusive latitude `south..north`; if `south > north` return empty; if `west <= east` require `longitude in west..east`, else require `longitude >= west || longitude <= east`. Preserve input order.
- `MapInitialCamera` is a sealed interface with `Center(latitude, longitude, zoom)` and `FitBounds(bounds: MapBounds, paddingPx: Int = 80, maxZoom: Double = 14.0)`; `MapBounds(west, south, east, north)`. `computeInitialMapCamera(points, focusLatitude = null, focusLongitude = null)` uses focus only when both are non-null.
- `buildMapPhotoFeatureCollection` maps each point to a MapLibre `Feature.fromGeometry(Point.fromLngLat(longitude, latitude))` with only `id`, `isVideo`, `hasThumbnails` properties, then returns `FeatureCollection.fromFeatures(features)`.
- `MapHeatmapConfig` constants use the exact values tested above (color stop strings copied from `heatmapConfig.ts`).

Run targeted tests:

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.domain.model.MapModelsTest
```

Expected: PASS.

- [ ] **Step 3: Commit**

```powershell
git add android/app/src/main/java/dev/ruurd/photos/domain/model/MapModels.kt android/app/src/test/java/dev/ruurd/photos/domain/model/MapModelsTest.kt
git commit -m "feat: add map models and pure map helpers"
```

---

### Task 2: MapLibre dependency and lazy Compose `MapLibreView`

**Files:**
- Modify: `android/gradle/libs.versions.toml`
- Modify: `android/app/build.gradle.kts`
- Create: `android/app/src/main/java/dev/ruurd/photos/features/map/components/MapLibreView.kt`

**Interfaces:**
- Consumes: `MapStylePreset`, `MapInitialCamera` from Task 1; `MapLibre` SDK types `MapView`, `MapLibreMapOptions`, `MapLibreMap`, `Style`, `UiSettings`, `CameraPosition`, `LatLngBounds`.
- Produces:
  - `fun MapLibreView(modifier: Modifier = Modifier, stylePreset: MapStylePreset, initialCamera: MapInitialCamera? = null, attributionBottomInset: Dp = 0.dp, onMapReady: (MapLibreMap) -> Unit = {}, onStyleLoaded: (Style) -> Unit = {})`
  - Reusable `@Composable` wrapper with lifecycle forwarding, `textureMode(true)`, compact attribution, and style/camera updates.

- [ ] **Step 1: Add the pinned MapLibre dependency**

In `android/gradle/libs.versions.toml`, add version `maplibre = "13.8.1"` and library:

```toml
maplibre-android-sdk = { group = "org.maplibre.gl", name = "android-sdk", version.ref = "maplibre" }
```

In `android/app/build.gradle.kts` add `implementation(libs.maplibre.android.sdk)`.

- [ ] **Step 2: Verify 16 KB `.so` alignment before relying on the version**

Build debug and inspect the MapLibre native libraries (`libmaplibre.so` / `libmapbox-gl.so` under the merged APK/AAR) with Android Studio APK Analyzer or `llvm-readelf -l`. Confirm every native `LOAD` segment has `p_align >= 0x4000` (16384). If `13.8.1` fails, move to the newest 13.8.x/13.7.x release that passes and update the version before continuing. Record the verified version in the commit message.

- [ ] **Step 3: Create `MapLibreView.kt`**

Implement the composable with these exact behaviors:
- `AndroidView(factory = ...)` calls `MapLibre.getInstance(context.applicationContext)` lazily, creates `MapView(context, MapLibreMapOptions().textureMode(true))` with `mapView.onCreate(null)`, and calls `mapView.getMapAsync` to publish `MapLibreMap`.
- Apply the style on map ready and on `stylePreset` change: URL presets use `Style.Builder().fromUri(stylePreset.styleUrl!!)`; `SATELLITE` uses `Style.Builder().fromJson(SATELLITE_STYLE_JSON)`. Invoke `onStyleLoaded` when the style finishes loading.
- Apply `initialCamera` using `CameraPosition.Builder().target(LatLng(...)).zoom(...)` or `LatLngBounds.Builder().include(...).build()` with `paddingPx` / `maxZoom`; for `Bounds`, use MapLibre's `CameraUpdateFactory.newLatLngBounds(bounds, paddingPx)` and `maxZoom` preference.
- Keep compact attribution/logo visible and accessible. When `map` is ready or `attributionBottomInset` changes, set `UiSettings` attribution and logo bottom margins from `attributionBottomInset.toPx()`; do not disable attribution. Callers pass settled bottom-sheet inset, never per-drag values.
- Forward lifecycle with `DisposableEffect(lifecycleOwner)`: `ON_START`→`onStart`, `ON_RESUME`→`onResume`, `ON_PAUSE`→`onPause`, `ON_STOP`→`onStop`, `ON_DESTROY`→`onDestroy`. Register a `ComponentCallbacks2` (or equivalent trim callback) that calls `mapView.onLowMemory()` and unregisters it on dispose. Remove both observers and call `onDestroy` once; do not touch a destroyed `MapView` after disposal.
- Do not retain a `MapView` across configuration changes; let Compose recreate it cleanly and apply `initialCamera` again. Do not call any MapLibre client/network setup APIs.
- Keep `stylePreset` and camera state in `remember`/`rememberUpdatedState` so updates do not recreate the `MapView`.

- [ ] **Step 4: Verify build and startup/network invariants**

Run from `android/`:

```powershell
./gradlew :app:compileDebugKotlin
```

Expected: succeeds. Then inspect source and manifest:

```powershell
rg -n "MapLibre\\.getInstance|HttpRequestUtil" app/src/main
```

Expected: `MapLibre.getInstance` only in `MapLibreView.kt`; no `HttpRequestUtil` usage anywhere. Build `:app:assembleBenchmark` and inspect the merged manifest under `app/build/intermediates/merged_manifest/benchmark/` for `androidx.startup.InitializationProvider` entries; confirm no unexpected initializer from MapLibre/transitive dependencies (if an unused initializer appears per `android/AGENTS.md`, remove it with `tools:node="remove"` and rerun). Confirm `PhotosApplication.onCreate` and `DefaultAppContainer.warmUp()` are unchanged.

- [ ] **Step 5: Commit**

```powershell
git add android/gradle/libs.versions.toml android/app/build.gradle.kts android/app/src/main/java/dev/ruurd/photos/features/map/components/MapLibreView.kt
git commit -m "feat: integrate lazy MapLibre view wrapper"
```

---

### Task 3: Map preferences store and `GridScaleViewer.MAP`

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/core/network/MapPreferencesStore.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/domain/model/TimelineGridScale.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/core/network/MapPreferencesSourceTest.kt`
- Modify: `android/app/src/test/java/dev/ruurd/photos/core/network/GridScalePreferencesTest.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/di/StorageModule.kt`

**Interfaces:**
- Produces:
  - `@Immutable data class MapPreferences(val stylePreset: MapStylePreset? = null, val layerMode: MapLayerMode = MapLayerMode.MARKERS)`
  - `interface MapPreferencesSource { val preferences: StateFlow<MapPreferences>; suspend fun setStylePreset(stylePreset: MapStylePreset?); suspend fun setLayerMode(layerMode: MapLayerMode); suspend fun clearAll() }`
  - `MapPreferencesStore(context, scope)` using a DataStore named `map_prefs`; `InMemoryMapPreferencesSource(initial = MapPreferences())`.
  - `GridScaleViewer.MAP("grid_scale_map", TimelineGridScale.NORMAL_SQUARES)`.

- [ ] **Step 1: Extend grid scale test and add map preference tests first**

In `GridScalePreferencesTest.kt`, assert `GridScalePreferences().gridScale(GridScaleViewer.MAP) == TimelineGridScale.NORMAL_SQUARES` and that preview/commit of `MAP` stays independent from other viewers.

Create `MapPreferencesSourceTest.kt` using `InMemoryMapPreferencesSource`:
- defaults: `stylePreset == null`, `layerMode == MARKERS`;
- set `stylePreset = SATELLITE` and `layerMode = HEATMAP`, verify each updates independently;
- `setStylePreset(null)` returns to theme-following `null` while preserving `layerMode`;
- `clearAll()` restores both defaults;
- `MapLayerMode.fromStorageKey` and `MapStylePreset.fromStorageKey` handle valid/invalid keys.

Run:

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.core.network.MapPreferencesSourceTest --tests dev.ruurd.photos.core.network.GridScalePreferencesTest
```

Expected: FAIL until implementation and `MAP` enum entry exist.

- [ ] **Step 2: Implement `MapPreferencesStore.kt` and enum entry**

Mirror `GridScalePreferencesStore` / `SearchPreferencesStore` patterns:
- `private val Context.mapDataStore: DataStore<Preferences> by preferencesDataStore(name = "map_prefs")`.
- Keys: `stringPreferencesKey("map_style_preset")`, `stringPreferencesKey("map_layer_mode")`.
- On DataStore read failure keep defaults; map missing/invalid style key to `null`; map missing/invalid layer key to `MARKERS`.
- `setStylePreset(null)` removes the style key; non-null stores `storageKey`.
- `setLayerMode` stores `storageKey` and updates state immediately; writes in `withContext(NonCancellable)`.
- `clearAll()` resets state to `MapPreferences()` and removes both keys.
- `InMemoryMapPreferencesSource` updates the same `StateFlow` and `clearAll()` resets to defaults.
- Add `MAP` to `GridScaleViewer` with `preferenceKey = "grid_scale_map"` and default `NORMAL_SQUARES`.
- Add lazy `val mapPreferencesSource: MapPreferencesSource by lazy { MapPreferencesStore(context = appContext, scope = applicationScope) }` to `StorageModule`. Do not add it to `warmUp()`.

- [ ] **Step 3: Run tests**

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.core.network.MapPreferencesSourceTest --tests dev.ruurd.photos.core.network.GridScalePreferencesTest
```

Expected: PASS.

- [ ] **Step 4: Commit**

```powershell
git add android/app/src/main/java/dev/ruurd/photos/core/network/MapPreferencesStore.kt android/app/src/main/java/dev/ruurd/photos/domain/model/TimelineGridScale.kt android/app/src/main/java/dev/ruurd/photos/di/StorageModule.kt android/app/src/test/java/dev/ruurd/photos/core/network/MapPreferencesSourceTest.kt android/app/src/test/java/dev/ruurd/photos/core/network/GridScalePreferencesTest.kt
git commit -m "feat: persist map preferences and map grid scale"
```

---

### Task 4: `getGeoPhotos` API and converter coverage

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/core/network/api/PhotosApiService.kt`
- Modify: `android/app/src/test/java/dev/ruurd/photos/testing/StubPhotosApiService.kt`
- Modify: `android/app/src/test/java/dev/ruurd/photos/di/PhotosApiConvertersTest.kt`

**Interfaces:**
- Consumes: generated `dev.ruurd.photos.core.network.proto.MapPhotosResponse`, `MapPhotoItem`.
- Produces:
  ```kotlin
  @GET("api/photos/geo")
  suspend fun getGeoPhotos(
      @Query("startDate") startDate: String? = null,
      @Query("endDate") endDate: String? = null,
      @Query("includeTimestamps") includeTimestamps: Boolean = true,
  ): Response<MapPhotosResponse>
  ```

- [ ] **Step 1: Add converter test**

In `PhotosApiConvertersTest.kt`, add a test `geo photos endpoint decodes protobuf and sends default timestamps flag` that:
- builds a `MapPhotosResponse` with one item (`latitude = 52.37`, `longitude = 4.91`, `SimpleTimelineItem` id `"cloud-1"`, `isVideo = false`, `hasThumbnails = true`, `sortTimestamp = 1234`);
- installs an interceptor asserting request path is `/api/photos/geo` and query `includeTimestamps=true`;
- returns `application/x-protobuf` bytes;
- asserts the decoded item coordinates and id.

- [ ] **Step 2: Run test to verify failure**

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.di.PhotosApiConvertersTest
```

Expected: FAIL because `getGeoPhotos` / stub override is missing.

- [ ] **Step 3: Implement endpoint and stub override**

Add the endpoint exactly above to `PhotosApiService.kt`. Add the matching override in `StubPhotosApiService.kt` returning `Response.success(MapPhotosResponse.getDefaultInstance())`. Leave `photosApiConverterFactories()` order unchanged.

- [ ] **Step 4: Run test**

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.di.PhotosApiConvertersTest
```

Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add android/app/src/main/java/dev/ruurd/photos/core/network/api/PhotosApiService.kt android/app/src/test/java/dev/ruurd/photos/testing/StubPhotosApiService.kt android/app/src/test/java/dev/ruurd/photos/di/PhotosApiConvertersTest.kt
git commit -m "feat: add map geo photos endpoint and converter test"
```

---

### Task 5: `MapRepository`, caching and `AppContainer` wiring

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/domain/repository/MapRepository.kt`
- Create: `android/app/src/main/java/dev/ruurd/photos/data/repository/MapRepositoryImpl.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/data/repository/MapRepositoryImplTest.kt`

**Interfaces:**
- Consumes: `PhotosApiService.getGeoPhotos`, `MediaRefreshCoordinator.cloudItemsChanges`, `MediaRefreshCoordinator.redirectedMediaIds`, `SingleFlightGroup`, `AppDispatchers`, `RemoteMediaSeed`/`SimpleTimelineItem.toRemoteMediaSeed()`, `computeYearMonth`, `MapPhotoPoint`.
- Produces:
  ```kotlin
  interface MapRepository {
      val points: StateFlow<ImmutableList<MapPhotoPoint>?>
      val isDirty: StateFlow<Boolean>
      suspend fun ensureLoaded(force: Boolean = false): Result<ImmutableList<MapPhotoPoint>>
      fun clearInMemoryState()
  }
  ```
  and lazy `AppContainer.mapRepository` / `AppContainer.mapPreferencesSource`.

- [ ] **Step 1: Write `MapRepositoryImplTest` first**

Use `StubPhotosApiService`, `TestAppDispatchers(StandardTestDispatcher(scope.testScheduler))`, and a fake `MediaRefreshCoordinator` exposing `MutableSharedFlow<CloudItemsChange>` and `MutableSharedFlow<Pair<String, String>>`. Cover:
- concurrent `ensureLoaded()` calls are single-flighted (one API call, both return same points; second non-force call uses cache);
- response items map to compact `MapPhotoPoint`s with precomputed `yearMonth` and normalized invalid ratio to `1f`;
- initial HTTP failure returns `Result.failure`, leaves `points == null`;
- load, then emit `CloudItemsChange(upserted = setOf("cloud-a"))`: cached points remain unchanged, `isDirty` becomes true, no background refetch occurs; a subsequent `ensureLoaded()` (without force) refetches and clears dirty;
- `force = true` refetches even when clean, and transient failure returns cached points (`Result.success(cached)`) while keeping cache; if dirty, it remains true for retry;
- emit `CloudItemsChange(deleted = setOf("cloud-a"))`: matching cached point disappears immediately;
- emit redirects: `"cloud-old"`→`"cloud-new"` rewrites cached `cloudId` to `"cloud-new"`; `"local-1"`→`"cloud-new"` and `"cloud-old"`→`"local-2"` are ignored; redirect does not mark dirty;
- `clearInMemoryState()` nulls points, clears dirty, cancels in-flight work via `SingleFlightGroup.clear()`, and next `ensureLoaded()` fetches again.

Run:

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.data.repository.MapRepositoryImplTest
```

Expected: FAIL because repository files do not exist.

- [ ] **Step 2: Implement `MapRepositoryImpl`**

Details:
- Hold `SingleFlightGroup<Unit, Result<ImmutableList<MapPhotoPoint>>>(scope, dispatchers.io)`, `_points = MutableStateFlow<ImmutableList<MapPhotoPoint>?>(null)`, `_isDirty = MutableStateFlow(false)`.
- `ensureLoaded(force = false)`:
  - `val cached = _points.value`; if `!force && !_isDirty.value && cached != null` return `Result.success(cached)`.
  - Otherwise `load(Unit) { _, isCurrent -> fetch(isCurrent) }`. On success write `_points` and set `_isDirty = false` only if `isCurrent()`. On failure, return `cached?.let { Result.success(it) } ?: failure` (so transient errors retain shown points); do not clear `_isDirty` on failure.
  - If single-flight returns `null` (cancelled), fall back to cached success or cancellation failure.
- `fetch`: call `getGeoPhotos(includeTimestamps = true)`, check `isSuccessful` and body; map on `withContext(dispatchers.default)` using `item.toRemoteMediaSeed()`, skip blank ids, compute `yearMonth = computeYearMonth(seed.sortTimestamp, seed.timezoneOffsetMinutes)`, normalize non-positive/non-finite ratio to `1f`, and convert to `ImmutableList`. Re-throw `CancellationException`; map other exceptions/non-2xx to `Result.failure` (no new exception type required).
- `init` collectors on `scope.launch(dispatchers.default)`:
  - `cloudItemsChanges`: for non-empty `deleted`, remove matching `cloudId`s from cached points immediately (sync/atomic `update`); for non-empty `upserted` while cache exists, set `_isDirty = true` without fetching.
  - `redirectedMediaIds`: rewrite only when both old and new start with `"cloud_"`; strip exactly one `"cloud_"` prefix, rewrite matching cached points' `cloudId`; ignore all other pairs. Do not mark dirty.
- `clearInMemoryState()`: `fetches.clear()`, `_points.value = null`, `_isDirty.value = false`.

- [ ] **Step 3: Wire lazy container and sign-out cleanup**

In `AppContainer.kt`:
- Add `val mapRepository: MapRepository` and `val mapPreferencesSource: MapPreferencesSource` to the interface.
- Expose `mapPreferencesSource` from `StorageModule`; add `private val mapRepositoryLazy = lazy { MapRepositoryImpl(apiService = photosApiService, mediaRefreshCoordinator = mediaRefreshCoordinator, scope = applicationScope, dispatchers = dispatchers) }` and `override val mapRepository by mapRepositoryLazy`.
- Do not add either to `warmUp()`.
- In `clearSessionData()`, add `if (mapRepositoryLazy.isInitialized()) { mapRepository.clearInMemoryState() }` next to the search repo cleanup. Inside the existing `withContext(dispatchers.io)` block call `mapPreferencesSource.clearAll()` unconditionally next to `searchPreferencesSource.clearAll()`.

- [ ] **Step 4: Run repository tests**

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.data.repository.MapRepositoryImplTest
```

Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add android/app/src/main/java/dev/ruurd/photos/domain/repository/MapRepository.kt android/app/src/main/java/dev/ruurd/photos/data/repository/MapRepositoryImpl.kt android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt android/app/src/test/java/dev/ruurd/photos/data/repository/MapRepositoryImplTest.kt
git commit -m "feat: add cached map repository with refresh invalidation"
```

---

### Task 6: Full Android quality gate

**Files:**
- None expected; fix only failures uncovered.

- [ ] **Step 1: Format and run the full gate**

From `android/`:

```powershell
./gradlew spotlessApply
./gradlew qualityCheck
```

Expected: Spotless, Android Lint with warnings as errors, all JVM unit tests, and debug/release/benchmark builds pass. Fix any lint/test failures in the owning task's files and amend/add a follow-up commit as appropriate.

- [ ] **Step 2: Verify final invariants**

From repo root:

```powershell
rg -n "MapLibre\\.getInstance|HttpRequestUtil" android/app/src/main
git status --short
```

Expected: `MapLibre.getInstance` only in `MapLibreView.kt`, no `HttpRequestUtil`; `git status` contains only intended 10B Android changes (leave pre-existing `server/test-output.log` untouched). Confirm `warmUp()` still contains no MapLibre or map preference/repository initialization and `clearSessionData()` clears map repository when initialized plus map preferences inside IO.

- [ ] **Step 3: Commit any verification fixes**

Only if Step 1–2 changed files; use a conventional message describing the fix.
