# Phase 11B — Android Explore / Places Data Layer Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the online-only Explore & Places data layer (DTOs, Retrofit API, domain models, pure formatting/histogram/scope helpers, repository with LRU + invalidation, `GridScaleViewer.LOCATION`, and session cleanup) with no UI changes.

**Architecture:** JSON DTOs live in `core/network/dto/ExploreDtos.kt`; `LocationDetailsResponse` stays protobuf and routes through the existing `ProtoConverterFactory`, while the other three endpoints route through kotlinx-serialization. Pure domain models and JVM-testable helpers live in `domain/model/ExploreModels.kt`. `ExploreRepositoryImpl` mirrors `MapRepositoryImpl`: `SingleFlightGroup` deduplication, `StateFlow` caches, a synchronized access-ordered LRU for location details, `MediaRefreshCoordinator` collectors, and a `clearInMemoryState()` hook in `DefaultAppContainer.clearSessionData()`.

**Tech Stack:** Kotlin, Retrofit + OkHttp, kotlinx-serialization, protobuf-lite generated classes (`dev.ruurd.photos.core.network.proto`), kotlinx-collections-immutable, coroutines/StateFlow, JUnit 4 + kotlinx-coroutines-test.

**Spec:** `Z_MOBILE_DOCS/TODO/phase_11.md` §11B (lines 64–108), with interface foresight from §11C–§11F.

## Global Constraints

- Branch: `mobile-app`. Commit messages use conventional prefixes (`feat:`, `test:`, etc.) — one commit per task.
- No UI/screen/ViewModel/NavRoutes changes in 11B; no Room schema or migration changes; no new production dependencies; no web/server changes.
- Repository is lazily created in `AppContainer` and **must not** be added to `warmUp()`; cold-start TTID must be unaffected.
- `DefaultAppContainer.clearSessionData()` calls `exploreRepository.clearInMemoryState()` only when `exploreRepositoryLazy.isInitialized()`.
- Use existing `SingleFlightGroup`, `MediaRefreshCoordinator`, `AppDispatchers`, and `RemoteMediaSeed`; do not add new abstractions for them.
- API paths are relative without a leading slash (`api/explore/...`), matching existing `PhotosApiService` annotations.
- `LocationDetailsResponse` is protobuf; `/locations`, `/histograms`, and `/table` are JSON (camelCase, matching server serde). Do not add protobuf wrappers for JSON endpoints.
- All optional strings from the server (`admin1`, `admin2`, `thumbnailId`) are normalized with `.ifBlank { null }` when mapped to domain.
- Domain collections exposed as `ImmutableList`; repository flows are `StateFlow`; domain value classes used as Compose state carry `@Immutable` where they contain only immutable values.
- Formatting must use `Locale.US` and guard non-finite values (`NaN`/`Infinity`), nulls, and zero/negative denominators.
- Do not run `./scripts/update_sqlx.ps1`; do not run the web perf suite.
- Verification commands run from `android/` and use the Gradle wrapper (`./gradlew`). `./gradlew qualityCheck` includes Spotless, Android Lint (warnings as errors), compose-lint-checks, JVM unit tests, and builds.
- SQL / backend / web gates from 11A are out of scope here; 11B is Android-only.

## Review Focus

1. **`@Path` keys with colons, spaces, accents, and slashes** (`admin1:NL:Noord-Holland`): Retrofit must encode the value so the server path segment decodes back to the exact `locationKey`; Task 2 pins `pathSegments` for `admin1:NL:Noord-Holland`.
2. **Blank or absent optional fields** (`admin1`, `admin2`, `thumbnailId`) from DTOs and proto `optional` fields: mapping must yield `null`, so fallback labels and context links never produce `admin1:NL:` or an empty secondary label; Task 3 tests both JSON and proto mappings.
3. **Histogram gaps and out-of-range buckets**: the server omits zero buckets and may return ISO week 53; normalization must always yield 7 day bars (Mon–Sun, never `"Unknown"`), 24 hour bars, 52 week bars with week 53 merged into 52, ignore invalid bucket keys, and keep each max count at least 1; Task 4 tests these.
4. **Awkward metric values**: nulls, zero/negative/NaN/Infinity values, sub-second shutter speeds, and very large byte counts must never render `NaN`, `Infinity`, empty units, or locale-comma decimals; Task 4 tests fractions, nulls, non-finite values, and pretty bytes.
5. **Invalidation and session races**: deletion pruning and redirect rewrites must update cached `LocationDetails` immediately; upserts/deletes must mark caches stale without network calls until the next load; `clearInMemoryState()` must cancel in-flight loads and prevent stale writes; 404 must not be masked by a cached response; Task 6 tests all of these.

---

## File Structure

- Create `android/app/src/main/java/dev/ruurd/photos/core/network/dto/ExploreDtos.kt` — Explore JSON DTOs (locations, table page + media item, histograms).
- Modify `android/app/src/main/java/dev/ruurd/photos/core/network/api/PhotosApiService.kt` — four Explore endpoints.
- Modify `android/app/src/test/java/dev/ruurd/photos/testing/StubPhotosApiService.kt` — default-success overrides for the four endpoints.
- Create `android/app/src/main/java/dev/ruurd/photos/domain/model/ExploreModels.kt` — domain models, mappings, location helpers, seeds, sort enum, metric formatters, histogram normalization.
- Modify `android/app/src/main/java/dev/ruurd/photos/domain/model/TimelineGridScale.kt` — add `GridScaleViewer.LOCATION`.
- Create `android/app/src/main/java/dev/ruurd/photos/domain/repository/ExploreRepository.kt` — repository interface.
- Create `android/app/src/main/java/dev/ruurd/photos/data/repository/ExploreRepositoryImpl.kt` — implementation.
- Modify `android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt` — lazy repository property and guarded clear-session call.
- Tests: `core/network/dto/ExploreDtosTest.kt` (new), `di/PhotosApiConvertersTest.kt` (modify), `domain/model/ExploreModelsTest.kt` (new), `core/network/GridScalePreferencesTest.kt` (modify), `data/repository/ExploreRepositoryImplTest.kt` (new).

---

### Task 1: Explore JSON DTOs

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/core/network/dto/ExploreDtos.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/core/network/dto/ExploreDtosTest.kt`

**Interfaces:**
- Consumes: kotlinx-serialization `@Serializable`.
- Produces:
  - `VisitedLocationDto(id: String = "", name: String = "", admin1: String? = null, admin2: String? = null, countryCode: String = "", countryName: String = "", photoCount: Long = 0, thumbnailId: String? = null)`
  - `ExploreMediaItemDto` with fields `id: String = ""`, `filename: String = ""`, `isVideo: Boolean = false`, `hasThumbnails: Boolean = false`, `durationMs: Long? = null`, `takenAtLocal: String = ""`, `latitude: Double? = null`, `longitude: Double? = null`, `altitude: Double? = null`, `temperature: Float? = null`, `windSpeed: Float? = null`, `relativeHumidity: Int? = null`, `precipitation: Float? = null`, `snow: Int? = null`, `iso: Int? = null`, `exposureTime: Float? = null`, `aperture: Float? = null`, `focalLength: Float? = null`, `sizeBytes: Long? = null`, `ratio: Float = 1f`, `sortTimestamp: Long = 0L`, `timezoneOffsetMinutes: Int = 0`
  - `PaginatedExploreTableResponseDto(data: List<ExploreMediaItemDto> = emptyList(), total: Long = 0, limit: Long = 0, offset: Long = 0)`
  - `HistogramResponseDto(dayOfWeek: List<DayOfWeekBucketDto> = emptyList(), weekOfYear: List<WeekOfYearBucketDto> = emptyList(), hourOfDay: List<HourOfDayBucketDto> = emptyList())`
  - `DayOfWeekBucketDto(day: Int = 0, label: String = "", count: Long = 0)`, `WeekOfYearBucketDto(week: Int = 0, count: Long = 0)`, `HourOfDayBucketDto(hour: Int = 0, count: Long = 0)`

- [ ] **Step 1: Write the failing DTO tests**

In `ExploreDtosTest.kt`, use `private val json = Json { ignoreUnknownKeys = true }` and these tests:

```kotlin
@Test fun `visited location dto decodes server camelCase json`() {
    val payload = """
        [{"id":"place:1","name":"Amsterdam","admin1":"North Holland","admin2":null,
          "countryCode":"NL","countryName":"Netherlands","photoCount":42,"thumbnailId":"thumb-1"},
         {"id":"place:2","name":"Leiden","countryCode":"NL","countryName":"Netherlands","photoCount":3}]
    """.trimIndent()
    val decoded = json.decodeFromString<List<VisitedLocationDto>>(payload)
    assertEquals("place:1", decoded[0].id)
    assertEquals("North Holland", decoded[0].admin1)
    assertEquals(42L, decoded[0].photoCount)
    assertNull(decoded[1].admin1)
    assertNull(decoded[1].thumbnailId)
}
```

- `explore media item dto decodes all metric and parity fields`: decode an object containing all `ExploreMediaItemDto` fields (`temperature: 12.3`, `windSpeed: 4.5`, `relativeHumidity: 80`, `precipitation: 0.2`, `snow: 1`, `iso: 400`, `exposureTime: 0.004`, `aperture: 2.8`, `focalLength: 35.0`, `sizeBytes: 1234567`, `durationMs: 1500`, `ratio: 1.5`, `sortTimestamp: 1741064767000`, `timezoneOffsetMinutes: 60`, all GPS fields) plus an unknown field; assert every value (float delta `0.001f`), and assert an object with only `id`/`takenAtLocal` decodes `durationMs == null`, `snow == null`, `relativeHumidity == null`, `ratio == 1f`, `sortTimestamp == 0L`, `timezoneOffsetMinutes == 0`.
- `explore table page decodes data and pagination`: decode `{"data":[{"id":"abc","takenAtLocal":"2025-03-04T05:06:07"}],"total":3,"limit":50,"offset":100}`; assert `data.size == 1`, `items[0].id == "abc"`, `total == 3L`, `limit == 50L`, `offset == 100L`.
- `histogram response decodes buckets and defaults missing lists`: decode a full payload with `dayOfWeek: [{"day":1,"label":"Monday","count":2}]`, `weekOfYear: [{"week":52,"count":7}]`, `hourOfDay: [{"hour":14,"count":9}]`; assert bucket fields; assert `HistogramResponseDto()` (and `{}` decoded) has three empty lists.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.core.network.dto.ExploreDtosTest"`
Expected: compilation FAIL with unresolved references to `VisitedLocationDto`, `ExploreMediaItemDto`, `PaginatedExploreTableResponseDto`, `HistogramResponseDto`, and bucket DTOs.

- [ ] **Step 3: Implement `ExploreDtos.kt`**

Add the file with `package dev.ruurd.photos.core.network.dto`, `import kotlinx.serialization.Serializable`, and the `@Serializable` data classes with the exact names, fields, order, types, and defaults in the Interfaces block. Add a short KDoc on `VisitedLocationDto` noting `/api/explore/locations` returns JSON, not protobuf. No `@SerialName` annotations are needed because server JSON is camelCase.

- [ ] **Step 4: Run the DTO tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.core.network.dto.ExploreDtosTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/core/network/dto/ExploreDtos.kt android/app/src/test/java/dev/ruurd/photos/core/network/dto/ExploreDtosTest.kt
git commit -m "feat: add Android Explore API DTOs"
```

---

### Task 2: Explore Retrofit Endpoints & Converter Routing

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/core/network/api/PhotosApiService.kt`
- Modify: `android/app/src/test/java/dev/ruurd/photos/testing/StubPhotosApiService.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/di/PhotosApiConvertersTest.kt`

**Interfaces:**
- Consumes: Task 1 DTOs; proto `LocationDetailsResponse`.
- Produces on `PhotosApiService`:
  - `@GET("api/explore/locations") suspend fun getVisitedPlaces(): Response<List<VisitedLocationDto>>`
  - `@GET("api/explore/locations/{locationKey}") suspend fun getLocationDetails(@Path("locationKey") locationKey: String): Response<LocationDetailsResponse>`
  - `@GET("api/explore/histograms") suspend fun getExploreHistograms(): Response<HistogramResponseDto>`
  - `@GET("api/explore/table") suspend fun getExploreTable(@Query("limit") limit: Int? = null, @Query("offset") offset: Int? = null, @Query("sort") sort: List<String>? = null): Response<PaginatedExploreTableResponseDto>`

- [ ] **Step 1: Write the failing converter tests**

Add to `PhotosApiConvertersTest.kt` (reuse its `createService`-style helper or the inline `Retrofit.Builder` pattern; the interceptor switches on `chain.request().url.encodedPath`):

```kotlin
@Test fun `explore location details decodes as protobuf and routes colons in path`() = runBlocking {
    val payload = LocationDetailsResponse.newBuilder()
        .setLocation(VisitedLocation.newBuilder().setId("place:1").setName("Amsterdam").setCountryCode("NL"))
        .addItems(LocationMediaItem.newBuilder().setId("cloud-a").setRatio(1.5f))
        .build().toByteArray()
    var seenPathSegment = ""
    val client = OkHttpClient.Builder().addInterceptor { chain ->
        seenPathSegment = chain.request().url.pathSegments.last()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK")
            .body(payload.toResponseBody("application/x-protobuf".toMediaType())).build()
    }.build()
    val response = createService(client).getLocationDetails("admin1:NL:Noord-Holland")
    assertEquals("admin1:NL:Noord-Holland", seenPathSegment)
    assertEquals("Amsterdam", response.body()?.location?.name)
    assertEquals("cloud-a", response.body()?.itemsList?.single()?.id)
}
```

- `explore json endpoints decode as json and encode repeated sort params`: interceptor checks:
  - `/api/explore/locations` returns `[{"id":"place:1","name":"Amsterdam","countryCode":"NL","countryName":"Netherlands","photoCount":2}]` with `application/json`; call `getVisitedPlaces()` and assert the single DTO name/photoCount.
  - `/api/explore/histograms` returns `{"dayOfWeek":[{"day":1,"label":"Monday","count":2}],"weekOfYear":[],"hourOfDay":[{"hour":14,"count":9}]}`; call `getExploreHistograms()` and assert counts.
  - `/api/explore/table` captures `request.url.queryParameter("limit")`, `"offset"`, and `request.url.queryParameterValues("sort")`; returns `{"data":[{"id":"abc","takenAtLocal":"2025-03-04T05:06:07","ratio":1.5,"sortTimestamp":123,"timezoneOffsetMinutes":60}],"total":1,"limit":50,"offset":100}`; call `getExploreTable(limit = 50, offset = 100, sort = listOf("temperature:desc", "iso:asc"))`; assert query values `50`, `100`, `listOf("temperature:desc", "iso:asc")`, and decoded item `abc` / `ratio == 1.5f` / `sortTimestamp == 123L`.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.di.PhotosApiConvertersTest"`
Expected: compilation FAIL with unresolved references to the new `PhotosApiService` methods.

- [ ] **Step 3: Add the endpoints, stub overrides, and imports**

Add the four methods exactly as in the Interfaces block (imports: `Explore` DTOs, `List`, proto `LocationDetailsResponse`). In `StubPhotosApiService.kt`, add default-success overrides returning `Response.success(emptyList())`, `Response.success(LocationDetailsResponse.getDefaultInstance())`, `Response.success(HistogramResponseDto())`, and `Response.success(PaginatedExploreTableResponseDto())`. Do not change `photosApiConverterFactories()` ordering; the test proves `ProtoConverterFactory` still wins for `LocationDetailsResponse` while JSON DTOs hit kotlinx-serialization.

- [ ] **Step 4: Run the converter tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.di.PhotosApiConvertersTest"`
Expected: PASS (all existing and new tests).

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/core/network/api/PhotosApiService.kt android/app/src/test/java/dev/ruurd/photos/testing/StubPhotosApiService.kt android/app/src/test/java/dev/ruurd/photos/di/PhotosApiConvertersTest.kt
git commit -m "feat: wire Android Explore API endpoints"
```

---

### Task 3: Explore Domain Models, Location Helpers & Media Seeds

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/domain/model/ExploreModels.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/domain/model/ExploreModelsTest.kt`

**Interfaces:**
- Consumes: Task 1 DTOs; proto `LocationMediaItem`, `VisitedLocation`, `LocationDetailsResponse`; `RemoteMediaSeed`; `ImmutableList`/`toImmutableList`.
- Produces:
  - `@Immutable data class VisitedPlace(id: String, name: String, admin1: String? = null, admin2: String? = null, countryCode: String, countryName: String, photoCount: Long, thumbnailId: String? = null)`
  - `@Immutable data class LocationContextLink(label: String, locationKey: String)`
  - `data class LocationDetails(location: VisitedPlace, items: ImmutableList<LocationMediaItem>)`
  - `@Immutable data class ExploreMediaItem(...)` with the same 22 fields and types as `ExploreMediaItemDto` (no defaults required except `ratio: Float = 1f`, `sortTimestamp: Long = 0L`, `timezoneOffsetMinutes: Int = 0`; all nullable fields nullable).
  - `@Immutable data class ExploreTablePage(items: ImmutableList<ExploreMediaItem>, total: Long, limit: Int, offset: Int)`
  - `class LocationNotFoundException(locationKey: String) : Exception("Location not found: $locationKey")`
  - `internal fun VisitedLocationDto.toDomain(): VisitedPlace`
  - `internal fun VisitedLocation.toDomain(): VisitedPlace`
  - `internal fun ExploreMediaItemDto.toDomain(): ExploreMediaItem`
  - `fun VisitedPlace.secondaryLabel(): String`
  - `fun isPlaceScope(locationKey: String): Boolean`
  - `fun placeKeyFromLocationId(locationId: Int): String = "place:$locationId"`
  - `fun locationContextLinks(place: VisitedPlace): ImmutableList<LocationContextLink>`
  - `fun LocationMediaItem.toRemoteMediaSeed(): RemoteMediaSeed`
  - `fun ExploreMediaItem.toRemoteMediaSeed(): RemoteMediaSeed`

Rules to pin:
- DTO mapping normalizes `admin1?.ifBlank { null }`, `admin2?.ifBlank { null }`, `thumbnailId?.ifBlank { null }`; proto mapping uses `if (hasAdmin1()) admin1.ifBlank { null } else null` and likewise for `admin2`/`thumbnailId`.
- `secondaryLabel()`: if `admin1` non-blank, `admin1 != name`, and `countryCode == "US" || countryCode == "CA"`, return `admin1`; otherwise return `countryName.ifBlank { admin1.orEmpty() }` (matching `ExploreLocationRow.vue`).
- `isPlaceScope`: `locationKey.startsWith("place:") || (locationKey.isNotEmpty() && locationKey.all(Char::isDigit))`.
- `locationContextLinks`: compute `code = place.countryCode.uppercase()`; if `code` is blank return `persistentListOf()`; emit admin1 link (`LocationContextLink(admin1, "admin1:$code:$admin1")`) when `admin1` non-blank and `admin1 != place.name`, then country link (`LocationContextLink(countryName, "country:$code")`) when `countryName` non-blank and `countryName != place.name`.
- `LocationMediaItem.toRemoteMediaSeed()`: `cloudId = id`, `isVideo`, `hasThumbnails`, `durationMs = if (hasDurationMs()) durationMs else null`, `ratio`, `sortTimestamp = if (hasSortTimestamp()) sortTimestamp else 0L`, `timezoneOffsetMinutes = if (hasTimezoneOffsetMinutes()) timezoneOffsetMinutes else 0`.
- `ExploreMediaItem.toRemoteMediaSeed()`: `durationMs = durationMs?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt()`, pass `ratio`, `sortTimestamp`, `timezoneOffsetMinutes`.

- [ ] **Step 1: Write the failing model tests**

In `ExploreModelsTest.kt`, write helper builders (`place(...)`, `dto(...)`, `protoLocation(...)`, `protoItem(...)`, `protoDetails(...)`) and tests:

- `optional strings normalize blank to null in dto and proto mappings`: DTO with `admin1 = " "`, `admin2 = ""`, `thumbnailId = " "` maps to all null; proto `VisitedLocation` with `setAdmin1("")`, `setAdmin2("  ")`, `setThumbnailId("")` maps to null; non-blank values survive (`thumbnailId = "thumb"`).
- `secondaryLabel matches web fallback rules`: US with distinct `admin1 = "California"` → `"California"`; CA likewise; `admin1 = "Amsterdam"` equal to `name` → country name; NL with `admin1 = "North Holland"` → `"Netherlands"`; `countryName = ""`, `admin1 = "North Holland"` → `"North Holland"`; both blank → `""`.
- `isPlaceScope accepts place prefix and bare digits`:

```kotlin
assertTrue(isPlaceScope("place:123"))
assertTrue(isPlaceScope("123"))
assertFalse(isPlaceScope("admin1:NL:Noord-Holland"))
assertFalse(isPlaceScope("country:NL"))
assertFalse(isPlaceScope(""))
assertFalse(isPlaceScope("abc"))
assertFalse(isPlaceScope("-1"))
assertFalse(isPlaceScope("12a"))
```

- `locationContextLinks emits uppercase admin1 then country links only when distinct`: `VisitedPlace(id = "place:1", name = "Amsterdam", admin1 = "North Holland", countryCode = "nl", countryName = "Netherlands", photoCount = 1)` → `[LocationContextLink("North Holland", "admin1:NL:North Holland"), LocationContextLink("Netherlands", "country:NL")]`; admin1 == name → only country link; countryName == name → only admin link; admin1 null and countryName == name → empty; `countryCode = " "` → empty even with admin1/countryName.
- `placeKeyFromLocationId prefixes place`: `placeKeyFromLocationId(42) == "place:42"`.
- `location media item maps optional timestamp fields to seed`: proto with id `abc`, video `true`, thumbnails `true`, duration `1500`, ratio `1.5f`, sortTimestamp `1741064767000L`, timezoneOffsetMinutes `60` → exact `RemoteMediaSeed`; proto with only id → `durationMs == null`, `ratio == 1f`, `sortTimestamp == 0L`, `timezoneOffsetMinutes == 0`.
- `explore media item dto maps all fields and coerces duration safely`: DTO with all metric values maps to matching `ExploreMediaItem`; `durationMs = 1500` → seed `1500`; `durationMs = Long.MAX_VALUE` → seed `Int.MAX_VALUE`; `durationMs = -5` → seed `0`; `durationMs = null` → seed `null`; ratio/sortTimestamp/timezoneOffsetMinutes preserved in seed. Also map a full page via `ExploreTablePage`? (Page mapping happens in Task 6; here assert `ExploreMediaItemDto.toDomain()` field mapping and seed conversion.)

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.domain.model.ExploreModelsTest"`
Expected: compilation FAIL with unresolved references to `VisitedPlace`, `isPlaceScope`, `toRemoteMediaSeed`, etc.

- [ ] **Step 3: Implement the models, mappings, and helpers in `ExploreModels.kt`**

Add the file with `package dev.ruurd.photos.domain.model`, the exact declarations from Interfaces, and imports for `androidx.compose.runtime.Immutable`, `kotlinx.collections.immutable.ImmutableList`, `persistentListOf`, `toImmutableList`, `dev.ruurd.photos.core.network.dto.*`, `dev.ruurd.photos.core.network.proto.LocationMediaItem`, `VisitedLocation`, `dev.ruurd.photos.data.repository.RemoteMediaSeed`. Keep data class property order consistent with the DTOs; no repository or network calls here.

- [ ] **Step 4: Run the model tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.domain.model.ExploreModelsTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/domain/model/ExploreModels.kt android/app/src/test/java/dev/ruurd/photos/domain/model/ExploreModelsTest.kt
git commit -m "feat: add Android Explore domain models and helpers"
```

---

### Task 4: Explore Sort Fields, Metric Formatting & Histogram Normalization

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/domain/model/ExploreModels.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/domain/model/ExploreModelsTest.kt`

**Interfaces:**
- Consumes: `ExploreMediaItem` from Task 3; `HistogramResponseDto` and bucket DTOs from Task 1; `SortDirection` from `dev.ruurd.photos.core.network.dto` (already has `wireValue`, `Desc`, `Asc`).
- Produces:
  - `enum class ExploreSortField(val wireField: String, val defaultDirection: SortDirection)` with entries in this exact order: `DATE("takenAtLocal", SortDirection.Desc)`, `TEMPERATURE("temperature", Desc)`, `WIND("windSpeed", Desc)`, `HUMIDITY("relativeHumidity", Desc)`, `PRECIPITATION("precipitation", Desc)`, `SNOW("snow", Desc)`, `ISO("iso", Desc)`, `SHUTTER("exposureTime", Asc)`, `APERTURE("aperture", Asc)`, `FOCAL_LENGTH("focalLength", Desc)`, `ALTITUDE("altitude", Desc)`, `FILE_SIZE("sizeBytes", Desc)`; plus `fun wireSort(direction: SortDirection): String = "$wireField:${direction.wireValue}"`.
  - `fun formatDate(takenAtLocal: String): String` (returns `takenAtLocal.substringBefore('T').ifBlank { "-" }`)
  - `fun formatTemperature(value: Float?): String` — `"%.1f°C"` or `"-"`
  - `fun formatWindSpeed(value: Float?): String` — `"%.1f km/h"` or `"-"`
  - `fun formatHumidity(value: Int?): String` — `"%.1f%%"` or `"-"`
  - `fun formatPrecipitation(value: Float?): String` — `"%.1f mm"` or `"-"`
  - `fun formatSnow(value: Int?): String` — `"%.1f mm"` or `"-"`
  - `fun formatIso(value: Int?): String` — raw integer string or `"-"`
  - `fun formatShutterSpeed(seconds: Float?): String` — `seconds >= 1f` → `"%.1fs"`, `0 < seconds < 1` → `"1/${Math.round(1f / seconds)}s"`, otherwise `"-"`
  - `fun formatAperture(value: Float?): String` — `"f/%.1f"` or `"-"`
  - `fun formatFocalLength(mm: Float?): String` — `"${Math.round(mm)}mm"` or `"-"`
  - `fun formatAltitude(meters: Double?): String` — `"${Math.round(meters)}m"` or `"-"`
  - `fun formatFileSize(bytes: Long?): String` — `prettyBytes` equivalent (1024-based units `B, KB, MB, GB, TB, PB, EB, ZB, YB`; 0 → `"0 B"`; decimals = 0 when integer part has ≥ 3 digits else 1; trim trailing `.0`; negative/null → `"-"`)
  - `fun formatExploreMetric(field: ExploreSortField, item: ExploreMediaItem): String` — dispatches each enum entry to the corresponding helper (`DATE` uses `formatDate(item.takenAtLocal)`).
  - `@Immutable data class HistogramBar(key: Int, label: String, count: Long)`
  - `@Immutable data class ExploreHistograms(dayOfWeek: ImmutableList<HistogramBar>, hourOfDay: ImmutableList<HistogramBar>, weekOfYear: ImmutableList<HistogramBar>, maxDayCount: Long, maxHourCount: Long, maxWeekCount: Long)`
  - `fun normalizeHistograms(dto: HistogramResponseDto): ExploreHistograms`

Formatting/normalization rules:
- Use `Locale.US`; treat `null` or non-finite floats as `"-"`. For shutter, also treat `<= 0f` as `"-"`.
- `formatDate`: date part before `T`; if empty or no `T`? `substringBefore('T')` on `"2025-03-04T05:06:07"` gives `"2025-03-04"`; on `""` gives `""` → `"-"`; on `"2025-03-04"` gives itself.
- `normalizeHistograms`: static weekday names `arrayOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")`; day order `intArrayOf(1, 2, 3, 4, 5, 6, 0)` so labels become `Monday..Sunday`; each day count from matching bucket, 0 when absent; hour labels `"${hour}:00 - ${(hour + 1) % 24}:00"`; week labels `"Week $week"`; week `52` count = bucket 52 + bucket 53 (both optional); weeks `1..52`; ignore out-of-range bucket keys (`day !in 0..6`, `hour !in 0..23`, `week !in 1..53`) and sum duplicate keys if present; `max*` = max bucket count coerced to at least `1L` (so empty histograms yield max `1L`).

- [ ] **Step 1: Write the failing metric and histogram tests**

Append to `ExploreModelsTest.kt`:

- `explore sort fields expose wire names and default directions`: assert `DATE.wireField == "takenAtLocal"`, `DATE.defaultDirection == SortDirection.Desc`, `SHUTTER.defaultDirection == SortDirection.Asc`, `APERTURE.wireField == "aperture"`, `APERTURE.defaultDirection == SortDirection.Asc`, `TEMPERATURE.wireSort(SortDirection.Asc) == "temperature:asc"`, and `ExploreSortField.entries.map { it.wireField }` equals the 12-item list in Interfaces order.
- `metric formatters match web ExploreTable formatting`:

```kotlin
assertEquals("34.2°C", formatTemperature(34.2f))
assertEquals("-3.0°C", formatTemperature(-3f))
assertEquals("125.0 km/h", formatWindSpeed(125f))
assertEquals("50.0%", formatHumidity(50))
assertEquals("1.7 mm", formatPrecipitation(1.74f))
assertEquals("2.0 mm", formatSnow(2))
assertEquals("12800", formatIso(12800))
assertEquals("1/250s", formatShutterSpeed(0.004f))
assertEquals("1/2s", formatShutterSpeed(0.5f))
assertEquals("2.0s", formatShutterSpeed(2f))
assertEquals("f/1.4", formatAperture(1.4f))
assertEquals("35mm", formatFocalLength(34.6f))
assertEquals("4120m", formatAltitude(4120.4))
assertEquals("0 B", formatFileSize(0))
assertEquals("1.5 KB", formatFileSize(1536))
assertEquals("1 GB", formatFileSize(1024L * 1024 * 1024))
assertEquals("1.2 GB", formatFileSize(1_288_490_188))
assertEquals("2025-03-04", formatDate("2025-03-04T05:06:07"))
```

- `metric formatters return dash for null non-finite and invalid values`: assert `"-"` for `formatTemperature(null)`, `formatTemperature(Float.NaN)`, `formatWindSpeed(Float.POSITIVE_INFINITY)`, `formatHumidity(null)`, `formatPrecipitation(null)`, `formatSnow(null)`, `formatIso(null)`, `formatShutterSpeed(null)`, `formatShutterSpeed(0f)`, `formatShutterSpeed(Float.NaN)`, `formatAperture(null)`, `formatFocalLength(Float.NaN)`, `formatAltitude(Double.NaN)`, `formatFileSize(null)`, `formatDate("")`.
- `formatExploreMetric dispatches every field and handles nulls`: build one `ExploreMediaItem` with representative values (`takenAtLocal = "2025-03-04T05:06:07"`, `temperature = 34.2f`, `windSpeed = 125f`, `relativeHumidity = 50`, `precipitation = 1.7f`, `snow = 2`, `iso = 12800`, `exposureTime = 0.004f`, `aperture = 1.4f`, `focalLength = 34.6f`, `altitude = 4120.4`, `sizeBytes = 1536`) and assert `formatExploreMetric(field, item)` equals the expected string for all 12 enum entries; assert an all-null/padded item returns `"-"` for every non-date field.
- `normalizeHistograms reorders Monday to Sunday with zero filling and static labels`: input `dayOfWeek = [DayOfWeekBucketDto(day = 0, label = "", count = 5), DayOfWeekBucketDto(day = 1, label = "Monday", count = 2), DayOfWeekBucketDto(day = 3, label = "Wed", count = 4)]`; assert `dayOfWeek.map { it.key } == listOf(1,2,3,4,5,6,0)`, `dayOfWeek.map { it.label } == listOf("Monday","Tuesday","Wednesday","Thursday","Friday","Saturday","Sunday")`, `dayOfWeek.map { it.count } == listOf(2L,0L,4L,0L,0L,0L,5L)`, `maxDayCount == 5L`; assert empty `HistogramResponseDto()` yields 7 zero bars with labels Monday..Sunday and `maxDayCount == 1L`.
- `normalizeHistograms fills hours 0 to 23`: input only `hour = 23, count = 3`; assert 24 bars, first `key == 0`, label `"0:00 - 1:00"`, last `key == 23`, label `"23:00 - 0:00"`, count `3`, all other counts `0`, `maxHourCount == 3L`; empty input yields 24 zero bars and `maxHourCount == 1L`.
- `normalizeHistograms merges week 53 into week 52 and fills weeks 1 to 52`: input weeks `1 -> 2`, `52 -> 3`, `53 -> 4`; assert 52 bars, week 1 count `2`, week 52 count `7` (label `"Week 52"`), all others `0`, `maxWeekCount == 7L`; input only week 53 (`4`) yields week 52 count `4`; empty input yields 52 zero bars and `maxWeekCount == 1L`.
- `normalizeHistograms ignores out-of-range buckets and sums duplicate keys`: day 7/-1, hour 24/-1, week 0/54 ignored (lengths remain 7/24/52 and those counts absent); duplicate day 1 buckets `2` and `3` sum to `5`.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.domain.model.ExploreModelsTest"`
Expected: compilation FAIL with unresolved references to `ExploreSortField`, formatters, `normalizeHistograms`.

- [ ] **Step 3: Implement the enum, formatters, histogram models/normalization in `ExploreModels.kt`**

Add the declarations exactly as in Interfaces. Implement formatting with `String.format(Locale.US, ...)` and an `isFinite` helper for nullable floats; implement `prettyBytes` as a private helper replicating `web/src/scripts/utils.ts::prettyBytes` (1024 base, 0 → `0 B`, decimals rule by integer-digit count, trim trailing zeros). Implement histogram normalization with maps built from each bucket list, validating keys and summing duplicates before filling the fixed key ranges and computing maxes via `.maxOrNull()?.coerceAtLeast(1L) ?: 1L`.

- [ ] **Step 4: Run the model tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.domain.model.ExploreModelsTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/domain/model/ExploreModels.kt android/app/src/test/java/dev/ruurd/photos/domain/model/ExploreModelsTest.kt
git commit -m "feat: add Explore sort fields metric formatting and histograms"
```

---

### Task 5: `GridScaleViewer.LOCATION`

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/domain/model/TimelineGridScale.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/core/network/GridScalePreferencesTest.kt`

**Interfaces:**
- Consumes: existing `GridScaleViewer` enum constructor `(preferenceKey: String, defaultScale: TimelineGridScale)`.
- Produces: `GridScaleViewer.LOCATION("grid_scale_location", TimelineGridScale.NORMAL_SQUARES)`.

- [ ] **Step 1: Write the failing test updates**

In `GridScalePreferencesTest.kt`:
- In `viewers default to their starting scale`, add `assertEquals(TimelineGridScale.NORMAL_SQUARES, prefs.gridScale(GridScaleViewer.LOCATION))`.
- In `preview and commit keep viewer scales independent`, add a non-default round-trip and independence check, e.g.:

```kotlin
source.previewGridScale(GridScaleViewer.LOCATION, TimelineGridScale.JUSTIFIED_BIG)
assertEquals(TimelineGridScale.JUSTIFIED_BIG, source.preferences.value.gridScale(GridScaleViewer.LOCATION))
assertEquals(TimelineGridScale.NORMAL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.MAP))
source.commitGridScale(GridScaleViewer.LOCATION, TimelineGridScale.SMALL_SQUARES)
assertEquals(TimelineGridScale.SMALL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.LOCATION))
assertEquals(TimelineGridScale.SMALL_SQUARES, source.preferences.value.gridScale(GridScaleViewer.TIMELINE))
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.core.network.GridScalePreferencesTest"`
Expected: compilation FAIL with `Unresolved reference: LOCATION`.

- [ ] **Step 3: Add the enum entry**

Append `LOCATION("grid_scale_location", TimelineGridScale.NORMAL_SQUARES),` to `GridScaleViewer` (after `MAP`). No DataStore migration is needed: existing preferences fall back to `defaultScale` for unknown/missing keys.

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.core.network.GridScalePreferencesTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/domain/model/TimelineGridScale.kt android/app/src/test/java/dev/ruurd/photos/core/network/GridScalePreferencesTest.kt
git commit -m "feat: add location grid scale preference"
```

---

### Task 6: Explore Repository, LRU Cache, Invalidation & Session Cleanup

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/domain/repository/ExploreRepository.kt`
- Create: `android/app/src/main/java/dev/ruurd/photos/data/repository/ExploreRepositoryImpl.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/data/repository/ExploreRepositoryImplTest.kt`

**Interfaces:**
- Consumes: Task 1 DTOs; Task 2 `PhotosApiService` endpoints; Task 3 domain models + mappers + seeds; Task 4 `ExploreSortField`, `normalizeHistograms`; `SingleFlightGroup`, `MediaRefreshCoordinator`, `CloudItemsChange`, `AppDispatchers`, `ImmutableList`, `MutableStateFlow`/`asStateFlow`.
- Produces:
  - `interface ExploreRepository` in `domain/repository/ExploreRepository.kt`:

```kotlin
interface ExploreRepository {
    val visitedPlaces: StateFlow<ImmutableList<VisitedPlace>?>
    val histograms: StateFlow<ExploreHistograms?>

    suspend fun ensureVisitedPlacesLoaded(force: Boolean = false): Result<ImmutableList<VisitedPlace>>
    suspend fun ensureHistogramsLoaded(force: Boolean = false): Result<ExploreHistograms>
    suspend fun getLocationDetails(locationKey: String, force: Boolean = false): Result<LocationDetails>
    suspend fun getExploreTable(
        sortField: ExploreSortField = ExploreSortField.DATE,
        direction: SortDirection = sortField.defaultDirection,
        limit: Int = DEFAULT_EXPLORE_TABLE_LIMIT,
        offset: Int = 0,
    ): Result<ExploreTablePage>
    fun clearInMemoryState()

    companion object {
        const val DEFAULT_EXPLORE_TABLE_LIMIT = 50
        const val MAX_CACHED_LOCATIONS = 10
    }
}
```

  - `class ExploreRepositoryImpl(private val apiService: PhotosApiService, private val mediaRefreshCoordinator: MediaRefreshCoordinator, scope: CoroutineScope, private val dispatchers: AppDispatchers) : ExploreRepository`
  - `AppContainer` interface: `val exploreRepository: ExploreRepository`; `DefaultAppContainer`: `private val exploreRepositoryLazy = lazy { ExploreRepositoryImpl(...) }`, `override val exploreRepository by exploreRepositoryLazy`.

Implementation rules (pin the decisions):
- Three `SingleFlightGroup`s on injected `scope`/`dispatchers.io`: `visitedPlacesFetches: SingleFlightGroup<Unit, Result<ImmutableList<VisitedPlace>>>>`, `histogramFetches: SingleFlightGroup<Unit, Result<ExploreHistograms>>>`, `locationFetches: SingleFlightGroup<String, Result<LocationDetails>>>`.
- `_visitedPlaces = MutableStateFlow<ImmutableList<VisitedPlace>?>(null)`, `_histograms = MutableStateFlow<ExploreHistograms?>(null)`; expose `asStateFlow()`. Dirty state via `AtomicBoolean` for visited places and histograms.
- Location cache: `private val cacheLock = Any()`, `private val detailsCache = LinkedHashMap<String, LocationDetails>(16, 0.75f, true)` (access-order), `private val dirtyLocationKeys = mutableSetOf<String>()`. All cache/dirty reads and writes happen inside `synchronized(cacheLock)`. Insert then evict oldest entries while `detailsCache.size > MAX_CACHED_LOCATIONS`.
- `ensureVisitedPlacesLoaded(force)`: return cached success immediately when `!force && !dirty && cached != null`; otherwise `visitedPlacesFetches.load(Unit) { _, isCurrent -> fetchVisitedPlaces(isCurrent) }`; on success and `isCurrent()` store flow, set dirty false; on fetch failure return cached success if present (leaving dirty true) else failure; on `load == null` (cancelled) fall back to cached or `Result.failure(CancellationException("Visited places load cancelled"))`. `fetchVisitedPlaces` calls `apiService.getVisitedPlaces()`, maps body via `it.toDomain()` on `dispatchers.default` to `ImmutableList`, failure message `IllegalStateException("Failed to load visited places (HTTP ${response.code()})")`, rethrow `CancellationException`, wrap other exceptions as failure. `ensureHistogramsLoaded`/`fetchHistograms` mirror this, mapping with `normalizeHistograms(body)` and message `"Failed to load explore histograms (HTTP ${response.code()})"`.
- `getLocationDetails(locationKey, force)`: under lock return cached `LocationDetails` if `force == false && locationKey !in dirtyLocationKeys`; else `locationFetches.load(locationKey) { key, isCurrent -> fetchLocationDetails(key, isCurrent) }`; on success and `isCurrent()` put in `detailsCache`, evict LRU overflow, remove key from `dirtyLocationKeys`; on failure: if `LocationNotFoundException`, propagate immediately (the fetch already evicted the cache entry); for other failures return cached fallback if the key is still cached, else propagate failure. `fetchLocationDetails`: `apiService.getLocationDetails(locationKey)`; success → validate `body.hasLocation()` (failure `IllegalStateException("Location details response missing location")`), map `LocationDetails(location = body.location.toDomain(), items = body.itemsList.toImmutableList())`, map on default dispatcher; HTTP 404 → if `isCurrent()` remove the cache entry under lock, return `Result.failure(LocationNotFoundException(locationKey))`; other non-success/null body → `IllegalStateException("Failed to load location $locationKey (HTTP ${response.code()})")`.
- `getExploreTable`: direct `withContext(dispatchers.io)` call to `apiService.getExploreTable(limit = limit, offset = offset, sort = listOf(sortField.wireSort(direction)))`; on success map `PaginatedExploreTableResponseDto` to `ExploreTablePage(items = body.data.map { it.toDomain() }.toImmutableList(), total = body.total, limit = body.limit.toInt(), offset = body.offset.toInt())` on `dispatchers.default`; failure message `IllegalStateException("Failed to load explore table (HTTP ${response.code()})")`; catch `CancellationException` and rethrow, wrap other exceptions in `Result.failure`. No cache.
- `init` collectors on `scope.launch(dispatchers.default)`:
  - `cloudItemsChanges.collect { change -> ... }`: if `change.deleted.isNotEmpty()`, under lock replace any cached `LocationDetails.items` with `filterNot { it.id in change.deleted }` (only allocate new `ImmutableList` when an item was removed; compare `item.id` directly to deleted cloud IDs). For any non-empty `change.all` (`upserted` or `deleted`), set both visited/histogram dirty flags true and add all current `detailsCache.keys` to `dirtyLocationKeys`. Never fetch inside the collector.
  - `redirectedMediaIds.collect { (oldMediaId, newMediaId) -> ... }`: ignore unless both start with `"cloud_"`; strip prefix, ignore if either stripped ID is blank or equal; under lock rewrite every cached item with `item.id == oldId` via `item.toBuilder().setId(newId).build()` (only allocate updated list when changed); do not change dirty flags.
- `clearInMemoryState()`: clear all three `SingleFlightGroup`s, null both flows, set both dirty flags false, and under lock clear `detailsCache` and `dirtyLocationKeys`. In-flight fetches discard results via `isCurrent()` so a stale response cannot repopulate caches after sign-out.
- `AppContainer.kt`: add the property to the `AppContainer` interface next to `mapRepository`; add `exploreRepositoryLazy` next to `mapRepositoryLazy` using `apiService = photosApiService`, `mediaRefreshCoordinator`, `scope = applicationScope`, `dispatchers = dispatchers`; in `clearSessionData()` add `if (exploreRepositoryLazy.isInitialized()) { exploreRepository.clearInMemoryState() }` immediately after the `mapRepository` guard. Do **not** reference or instantiate `exploreRepository` in `warmUp()`.

- [ ] **Step 1: Write the failing repository tests**

Create `ExploreRepositoryImplTest.kt` with a `FakeRefreshCoordinator` copied from `MapRepositoryImplTest` (`cloudChanges`/`redirects` `MutableSharedFlow`, `onCloudItemsChanged`, `onItemIdRedirected`), `TestAppDispatchers(UnconfinedTestDispatcher(scope.testScheduler))`, `createRepo(this, api, coordinator)` using `scope.backgroundScope`, and response builders (`visitedDto`, `detailsResponse`, `histogramResponse`, `tableResponse`). Write these tests:

- `ensureVisitedPlacesLoaded single-flights concurrent calls and reuses cache`: API counts calls and `delay(100)`, returns two `VisitedLocationDto`s; start two `async { repo.ensureVisitedPlacesLoaded() }`, `advanceUntilIdle`; assert both results equal, `calls == 1`, `repo.visitedPlaces.value` matches, third call still `calls == 1`.
- `ensureHistogramsLoaded single-flights normalizes and refreshes on force`: API returns day 1 count `2`, week 52 count `3`, week 53 count `4`; assert flow `dayOfWeek` keys `[1,2,3,4,5,6,0]`, week 52 count `7`, two concurrent calls hit API once; `ensureHistogramsLoaded(force = true)` hits API again and clears dirty.
- `visited places and histograms failure keeps cache and dirty state`: seed both; emit coordinator upsert to mark dirty; make visited & histogram endpoints return HTTP 503; call `ensure...(force = false)` and `ensure...(force = true)`; assert each returns cached success (values unchanged), and a subsequent call after restoring HTTP 200 fetches fresh data (proving dirty remained set after failed refresh). Also assert initial HTTP 500 failure on empty repo returns failure and leaves flow `null`.
- `getLocationDetails caches in bounded LRU by location key`: API returns `LocationDetails` whose location id/name encode the requested key; issue sequential calls for keys `0..9` (`MAX_CACHED_LOCATIONS == 10`), assert 10 API calls; call key `5` again and assert no new call (cache hit, moves to MRU); call key `10` (new call, evicts key `0`); call key `5` (still cached, no call); call key `0` (cache miss, new call); total calls `12`.
- `getLocationDetails dirty cache refetches and force bypasses cache`: load key once (call 1); `force = true` returns updated payload (call 2); coordinator emits `onCloudItemsChanged(upserted = setOf("x"), deleted = emptyList())`, `advanceUntilIdle`; call with `force = false` refetches (call 3), returns updated payload, clears dirty so a following call hits cache (still call 3). To assert no eager refetch on coordinator event, check call count stays `1` right after `advanceUntilIdle` before the dirty call.
- `getLocationDetails maps 404 to LocationNotFoundException and evicts cache`: seed key with 200 (call 1); switch API to HTTP 404 and call `force = true` (call 2); assert `exceptionOrNull() is LocationNotFoundException`; call `force = false` again and assert API called again (`calls == 3`) and failure is `LocationNotFoundException` (evicted, not served stale). Also test non-404 refresh failure (HTTP 503) with seeded cache returns cached success (fallback) while 404 propagates.
- `cloud deletions prune cached details immediately and upserts refetch on next open`: seed `LocationDetails` with items `a`, `b`, and seed visited places + histograms; emit `deleted = setOf("a")`; `advanceUntilIdle`; switch API to HTTP 503 for location details and call `getLocationDetails(key)`; assert returned cached success items are `[b]` only (proves immediate prune + non-404 fallback). Also assert `ensureVisitedPlacesLoaded` and `ensureHistogramsLoaded` now call the API again (dirty was marked by deletion) and succeed with restored 200 responses.
- `redirectedMediaIds rewrites cloud_ pairs without marking dirty`: seed details with item ids `old`, `cloud_nested`, `local-1`, `keep`; emit redirects `cloud_old -> cloud_new`, `cloud_cloud_nested -> cloud_cloud_renamed`, `local-1 -> cloud_new`, `cloud_keep -> local-2`; `advanceUntilIdle`; call `getLocationDetails(key)`; assert API calls still `1` (cache hit, not dirty) and item ids are `["new", "cloud_renamed", "local-1", "keep"]`.
- `getExploreTable sends sort and maps page to domain`: stub captures `limit`, `offset`, `sort`; return page DTO with `total = 1`, `limit = 50`, `offset = 100`, one item with `durationMs = 1500`, ratio `1.5f`, `sortTimestamp = 123L`, `timezoneOffsetMinutes = 60`; call `repo.getExploreTable(ExploreSortField.TEMPERATURE, SortDirection.Desc, limit = 50, offset = 100)`; assert captured args `(50, 100, listOf("temperature:desc"))`, returned `items.single().durationMs == 1500L`, `total == 1L`, `limit == 50`, `offset == 100`; also assert default call sends `(50, 0, listOf("takenAtLocal:desc"))`; assert HTTP 500 returns failure.
- `clearInMemoryState cancels in-flight fetch nulls flows and clears caches`: API first `getVisitedPlaces` succeeds with one place, then on dirty-triggered call 2 `awaitCancellation()` with `finally { cancelled.set(true) }`; seed visited places, histograms, and location details first. Mark visited dirty via coordinator; start `async { repo.ensureVisitedPlacesLoaded() }`, `runCurrent()`; call `repo.clearInMemoryState()`, `advanceUntilIdle`; assert in-flight result `isFailure`, `cancelled.get() == true`, `repo.visitedPlaces.value == null`, `repo.histograms.value == null`; then restore API success and assert fresh calls repopulate flows and `getLocationDetails` misses cache and refetches (API call count increments). Also verify after clear a coordinator upsert does not resurrect old caches and next load still fetches.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.data.repository.ExploreRepositoryImplTest"`
Expected: compilation FAIL with unresolved references to `ExploreRepository`, `ExploreRepositoryImpl`.

- [ ] **Step 3: Implement `ExploreRepository.kt`, `ExploreRepositoryImpl.kt`, and wire `AppContainer.kt`**

Add the interface exactly as in Interfaces. Implement `ExploreRepositoryImpl` following the rules above; use `withContext(dispatchers.default)` for mapping DTO/proto collections and `withContext(dispatchers.io)` around the network call in `getExploreTable` (the other fetches run inside `SingleFlightGroup` on `dispatchers.io`). Catch `CancellationException` and rethrow it before the generic `Exception` catch in every fetch. In `AppContainer.kt`, add imports and the lazy property/interface property and guarded `clearSessionData` call; do not touch `warmUp()`.

- [ ] **Step 4: Run the repository tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.data.repository.ExploreRepositoryImplTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/domain/repository/ExploreRepository.kt android/app/src/main/java/dev/ruurd/photos/data/repository/ExploreRepositoryImpl.kt android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt android/app/src/test/java/dev/ruurd/photos/data/repository/ExploreRepositoryImplTest.kt
git commit -m "feat: add Android Explore repository with cache and cleanup"
```

---

### Task 7: Full Android Quality Gate

**Files:** none (verification only; fix any issue in the owning file and amend/add a commit if needed).

- [ ] **Step 1: Run the targeted 11B test set**

Run from `android/`:

```powershell
./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.core.network.dto.ExploreDtosTest" --tests "dev.ruurd.photos.di.PhotosApiConvertersTest" --tests "dev.ruurd.photos.domain.model.ExploreModelsTest" --tests "dev.ruurd.photos.core.network.GridScalePreferencesTest" --tests "dev.ruurd.photos.data.repository.ExploreRepositoryImplTest"
```

Expected: BUILD SUCCESSFUL with all new tests passing and no failures.

- [ ] **Step 2: Run the full Android quality check**

Run from `android/`:

```powershell
./gradlew qualityCheck
```

Expected: BUILD SUCCESSFUL (Spotless, lintDebug with warnings-as-errors, compose-lint-checks, all JVM unit tests, debug/release/benchmark builds). If Spotless reports formatting, run `./gradlew spotlessApply`, then rerun `./gradlew qualityCheck`; never hand-revert formatter changes.

- [ ] **Step 3: Confirm constraints**

Run from repo root: `git diff --stat` and `rg -n "exploreRepository|exploreRepositoryLazy" android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt`. Expected: the lazy property is declared/used only in the interface, lazy initializer, delegate, and guarded `clearSessionData()` call; zero references in `warmUp()`. No web/server/Room/migration files changed.

- [ ] **Step 4: Report final status**

Summarize the commits, tests run, and any skipped checks (none for Android; note that no web perf run is required because no `web/**` files changed).

---

## Self-Review Notes

- **Spec coverage:** DTOs (Task 1), Retrofit endpoints + converter ordering (Task 2), domain models + secondaryLabel + scope helpers + seeds + sort enum + metric formatters + histogram normalization (Tasks 3–4), grid scale `LOCATION` + preference test (Task 5), repository interface/impl + LRU + `MediaRefreshCoordinator` invalidation + table call + `AppContainer` lazy wiring/guarded cleanup + repository tests (Task 6), full verification (Task 7).
- **Review Focus coverage:** colon/space path key (Task 2), blank optional strings (Task 3), histogram gaps/week 53/invalid keys (Task 4), null/non-finite/large metric values (Task 4), invalidation/redirect/delete/404/clear races (Task 6).
- **Intentional non-goals:** no UI, no ViewModel, no `LocationDetailRoute`, no `ViewerSource` changes, no offline persistent cache (online-only data layer; in-memory flows/cache only), no `warmUp()` work.
