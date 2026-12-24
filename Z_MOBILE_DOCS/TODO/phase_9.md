## Phase 9: Search, Filters & Find Similar Images

*(Uploaded & processed server items only; `LOCAL_ONLY` and unanalyzed items are excluded. Visual search from an arbitrary picked image (`POST /api/search/image` / `/api/search/image/uuid/{uuid}`) is explicitly excluded on mobile per `general.md` — use **Find similar images** on backed-up library items instead.)*

* **Subphase map:**
    * **9A:** Shared search protos (`common.proto`) & backend search audit/fixes.
    * **9B:** Android search DTOs, API contracts, repository, history/placeholder persistence & filter-ranges cache.
    * **9C:** Search tab core & infrastructure (`MainDestination.SEARCH`, `RemoteTimelineProjectionSource`/`JustifiedMediaGrid` updates, `SearchViewModel`, autocomplete suggestions & `MainScreen` chrome).
    * **9D:** Search filter sheet, active filter chips, sort toggle & reusable date-range picker (shared with Phase 10 Map).
    * **9E:** Find similar images (`SimilarSearchRoute`), viewer & multi-select integration, `ViewerSource.Search` routing & verification.

---

### 9A: Shared Proto (`common.proto`) & Backend Search Audit / Fixes

**Goal:** Relocate Search protobuf definitions into `common.proto` and fix small server edge cases before wiring Android clients.

* **Move Search protos into `common.proto`:**
    * Move `SearchResponse`, `SuggestionType`, `SearchSuggestion`, and `SearchSuggestionsResponse` from `server/crates/libs/common_types/proto/web.proto` (lines 36–57) into `server/crates/libs/common_types/proto/common.proto` with the same package, field numbers, and field names:
        * `SearchResponse`: `repeated SimpleTimelineItem items = 1; optional string session_id = 2;`
        * `SuggestionType`: `SEARCH = 0; ALBUM = 1; PERSON = 2; LOCATION = 3;`
        * `SearchSuggestion`: `string text = 1; SuggestionType suggestion_type = 2; optional string id = 3;`
        * `SearchSuggestionsResponse`: `repeated SearchSuggestion suggestions = 1;`
    * `server/crates/libs/common_types/build.rs` already registers `serde::Serialize`/`serde::Deserialize` `type_attribute` entries for `.api.SearchResponse`, `.api.SearchSuggestionsResponse`, `.api.SearchSuggestion`, and `.api.SuggestionType` (`.api` defaults to `camelCase`). No `build.rs` changes are needed; `web.proto` keeps `import "common.proto";`.
    * Android's `common.proto` already declares `java_package = "dev.ruurd.photos.core.network.proto"` and `java_multiple_files = true`.
    * Keep `web/src/proto/common.proto` and `android/app/src/main/proto/common.proto` byte-for-byte in sync with `server/crates/libs/common_types/proto/common.proto`, and update `web/src/proto/web.proto` in lockstep when removing the moved search messages.
    * In `web/`, run `npm run proto:gen` and update imports from `@/scripts/types/generated/web.ts` to `@/scripts/types/generated/common.ts` in:
        * `web/src/scripts/services/searchService.ts` (`SearchResponse`, `SearchSuggestionsResponse`)
        * `web/src/vues/components/ui/SearchBar.vue` (`SuggestionType`)
    * Commit regenerated `web/src/scripts/types/generated/{common,web}.ts`. Because `web/**` changes, also commit a fresh `web/tests/perf/results/*.json` file for CI's `perf-gate.yml`.
    * Do **not** move unrelated web-only messages (`MapPhotoItem`, `VisitedLocation`, `StorageSummaryResponse`, etc.) in this phase.
* **Backend search fixes (`common_services/src/api/search/{service.rs,search_variants.rs}`, `test_search.rs`):**
    * **Filter soft-deleted visual analysis in suggestions (`service.rs`):**
        * In `get_search_suggestions`, add `AND va.deleted = false` to both the `PERSON` CTE and the `SEARCH` (`object`) CTE so binned photos cannot inflate suggestion counts or suggest tags/people that only existed on soft-deleted media.
        * In `get_random_search_suggestion`, add `AND va.deleted = false` to both the `PERSON` and `object` CTEs for the same reason.
        * Also escape SQL `LIKE` wildcards (`\`, `%`, `_` — in that order in Rust, keeping the raw SQL string `r#"..."#` so the single backslash reaches Postgres intact) in `get_search_suggestions` (`service.rs:501`) with `ESCAPE '\'` so literal inputs like `"100%"` or `"__"` do not act as wildcard patterns.
        * Also add `AND va.deleted = false` defensively to the `person_ids` `COUNT(DISTINCT p.id)` subqueries in `search_by_image` (both pathways), `advanced_search_media`, and `filter_only_search_media` (consistent with `va.deleted` sync triggers). While editing those subqueries, add `AND va.user_id = $user_id` (so Postgres can use `idx_visual_analysis_search_filters`) and drop the redundant `JOIN person p` (`fc.person_id` already holds the ID) — or optionally rewrite as a set-based `mi.id IN (...)` semi-join.
        * Minor/optional: the `ALBUM` CTE in `get_search_suggestions` joins `album_media_item` without checking `mi.deleted = false` (slightly inflating ranking counts), and `search_filter_ranges`'s `people` query can include named people whose photos are all soft-deleted.
    * **Avoid unnecessary ONNX model loading in search handlers (`handlers.rs`, `service.rs`):**
        * `handlers.rs:37` (`get_search_results`) unconditionally calls `get_or_load_text_embedder().await?` even when `query` is blank/whitespace (filter-only browse or empty query), where `search_media` never uses the embedder. Normalize `query` first and only load `text_embedder` when `query` is non-blank.
        * `handlers.rs:186-187` (`get_search_by_media_items`) unconditionally loads both `TextEmbedder` and `VisionEmbedder` on every Find Similar request, even though `search_by_media_items` computes `AVG(embedding)` purely in SQL (`VisionQuery::Embedding`) and never calls `vision_embedder`, and only needs `text_embedder` when `query` or `negative_query` is present.
        * Change `search_media` to accept `embedder: Option<Arc<TextEmbedder>>` and `search_by_media_items` / `search_by_image` to accept `text_embedder: Option<Arc<TextEmbedder>>` and `vision_embedder: Option<Arc<VisionEmbedder>>` (updating callers/examples; image-search handlers continue passing `Some(...)`). Stop loading `vision_embedder` for `search_by_media_items`, and only call `get_or_load_text_embedder()` when normalized `query` or `negative_query` is `Some`. (Actual inference in `cache.rs` is already wrapped in `spawn_blocking` and backed by a 10k Moka cache + DB embedding cache.)
    * **Normalize blank `query` and `negative_query` to `None` (`handler_utils.rs`, `service.rs`):**
        * In `search_by_image` (`service.rs:200`), `if let Some(q) = query` does not trim or check `is_empty()`, so `query=""` enters Pathway A, embeds `""`, runs an empty FTS query, and averages the empty text embedding into the image embedding. The same trap applies to `negative_query = Some("")`.
        * Normalize blank/whitespace-only `query` and `negative_query` to `None` in `to_search_config` / `search_by_media_items` (and in `search_by_image` before branching on `query`) so `search_media`, `has_active_filters`, `advanced_search_media`, and `search_by_image` all behave consistently.
    * **Clean `404` on missing embeddings in `search_by_media_items` (`service.rs`):**
        * Currently, when `AVG(embedding)` is `NULL` (e.g. item has `has_thumbnails = true` while `IngestAnalysis` is still pending, or non-owner/missing IDs), `search_by_media_items` returns `AppError::Internal` (HTTP `500`), which pollutes error alerts in Grafana/Loki.
        * Return `AppError::NotFound` (HTTP `404`, logged at `info!` in `app_error.rs`) when `row.embedding` is `None`, so Android can cleanly distinguish *"Analysis isn't ready yet"* from *"No similar photos found"*.
    * **Deterministic tie-breaking for pagination (`service.rs`, `search_variants.rs`):**
        * `basic_search_media` orders only by `sc.combined_score DESC`, and `advanced_search_media`, `filter_only_search_media`, and `search_by_image` lack `, mi.id DESC` on both relevancy and `DATE` sorts. Adding `, mi.id DESC` to the final `ORDER BY` (and tie-breaking the inner `fts` and `vec` `ROW_NUMBER() OVER (ORDER BY ...)` CTEs at `candidate_limit` cutoffs) stabilizes `offset` pagination across tied RRF scores and identical timestamps. (Android still re-sorts `(yearMonth, sortTimestamp, id) DESC` client-side via `RemoteMediaHydrator` for `BY_MONTH`.)
    * **Fix typo in `server/crates/test_integration/src/tests/test_search.rs`:**
        * Line 85 currently passes `("countryCode", "NL")` instead of `("countryCodes", "NL")`, so the country filter test silently sends no filter. Fix the param name and assert returned results are valid.
* **Backend contract reference (no schema or router changes):**
    * All endpoints live under `search_protected_router` (authenticated via session cookies):
        * `GET /api/search` → `Protobuf<SearchResponse>`
        * `GET /api/search/media-items/{media_item_ids}` (comma-separated IDs; excludes those seed IDs from results) → `Protobuf<SearchResponse>`
        * `GET /api/search/params` → `Json<SearchFilterRanges>`
        * `GET /api/search/suggestions?query=...&limit=...` (`limit` default `10`, max `50`) → `Protobuf<SearchSuggestionsResponse>`
        * `GET /api/search/suggestions/random` → plain `text/plain` `String` (empty string if none; **not** a JSON-quoted string literal)
    * `SearchParams` (`#[serde(rename_all = "camelCase")]`):
        * `query`: optional text query — **always omit (`null`) when blank** (especially for `search_by_media_items`). On `/api/search`, when blank and filters are active, server routes to `filter_only_search_media` (always sorted by date); when blank and no filters are active, returns `[]`.
        * `limit`: default `100`; server caps `basic_search_media` at `1000` and `advanced_search_media`, `filter_only_search_media`, and `search_by_media_items` at `500`. Note `candidate_limit = limit * 3 + 300`, so matching web's `SEARCH_LIMIT = 500` gives better recall and fewer month-boundary splits.
        * `offset`: default `0`.
        * `startDate` / `endDate`: RFC3339 UTC timestamps (`DateTime<Utc>`, e.g. `2024-05-01T00:00:00Z` / `2024-05-31T23:59:59.999Z`). Note: server filters against `mi.taken_at_utc` while sorting/returning `mi.sort_timestamp`, so items lacking `taken_at_utc` are excluded from date-filtered queries.
        * `mediaType`: lowercase (`all`, `photo`, `video`, `panorama`).
        * `sortBy`: lowercase (`relevancy`, `date`).
        * `negativeQuery`: **always omit (`null`) when blank** — sending `""` makes `config.negative_query.is_some()` true and needlessly pushes queries into `advanced_search_media` with an empty negative embedding task.
        * `countryCodes`: comma-separated ISO codes (`NL,DE`); omit (`null`) when empty.
        * `personIds`: comma-separated person IDs; omit (`null`) when empty.
        * `allFacesRequired`: `true` = AND (match all selected people), `false`/omitted = OR. Only meaningful when `personIds.size >= 2`.
    * `SearchFilterRanges` JSON shape (`#[serde(rename_all = "camelCase")]`):
        * `availableMonths`: `string[]` of `YYYY-MM-DD` dates (`NaiveDate`, ordered ascending) — **distinct month dates only, no per-month photo counts**.
        * `people`: `[name, personId][]` — **named people only, name first, ID second**.
        * `countries`: `[countryCode, countryName][]` — **code first, name second** (opposite tuple order from `people`!).
    * `SimpleTimelineItem` already carries `sort_timestamp` (epoch ms) and `timezone_offset_minutes` across all search query variants (`basic_search_media`, `advanced_search_media`, `filter_only_search_media`, and `search_by_image`).
    * `LOCATION` suggestions return `id` prefixed with `country:<code>`, `admin1:<code>:<admin1>`, or `place:<id>`.
* **Verification (9A):**
    * Extend `test_search.rs` to cover `countryCodes`, `personIds` + `allFacesRequired`, `filter_only`, `suggestions` (excluding soft-deleted people/objects), `suggestions/random`, `search/params`, and `search/media-items/{ids}` (including missing-embedding behavior).
    * Run in `server/`: `cargo fmt --all -- --check`, `cargo clippy --all-features`, and `just test` (release profile). Regenerate `server/.sqlx/` (`./scripts/update_sqlx.ps1`) when preparing the MR.
    * Run in `web/`: `npm run proto:gen`, `npm run lint`, `npm run build`, and commit the regenerated proto/perf files.

---

### 9B: Android Search DTOs, API, Repository, History & Filter Cache

**Goal:** Build the online-only search data layer, query model, history persistence, and session-scoped cleanup with zero UI changes yet.

* **Network DTOs & Retrofit endpoints (`core/network/dto/SearchDtos.kt`, `PhotosApiService.kt`):**
    * `SearchMediaType` (`All("all")`, `Photo("photo")`, `Video("video")`, `Panorama("panorama")`) and `SearchSortBy` (`Relevancy("relevancy")`, `Date("date")`).
    * `SearchFilterRangesDto(availableMonths: List<String> = emptyList(), people: List<List<String>> = emptyList(), countries: List<List<String>> = emptyList())` parsed with the shared kotlinx `Json` (`ignoreUnknownKeys = true`).
    * Map `people` defensively (`entry.size >= 2` → `SearchPersonFilter(id = entry[1], name = entry[0])`) and `countries` (`entry.size >= 2` → `SearchCountryFilter(code = entry[0], name = entry[1])`), documenting the reversed tuple order from `service.rs`. Parse `availableMonths` via `LocalDate.parse(...).let(YearMonth::from)` (since `YearMonth.parse` rejects `"YYYY-MM-DD"` day components), skipping malformed strings.
    * Add endpoints to `PhotosApiService`:
        * `@GET("api/search") suspend fun search(@Query("query") query: String?, @Query("limit") limit: Int?, @Query("offset") offset: Int?, @Query("startDate") startDate: String?, @Query("endDate") endDate: String?, @Query("mediaType") mediaType: String?, @Query("sortBy") sortBy: String?, @Query("negativeQuery") negativeQuery: String?, @Query("countryCodes") countryCodes: String?, @Query("personIds") personIds: String?, @Query("allFacesRequired") allFacesRequired: Boolean?): Response<SearchResponse>`
        * `@GET("api/search/media-items/{mediaItemIds}") suspend fun searchByMediaItems(@Path("mediaItemIds") mediaItemIds: String, /* same filter/sort/paging queries */): Response<SearchResponse>`
        * `@GET("api/search/params") suspend fun getSearchFilterRanges(): Response<SearchFilterRangesDto>`
        * `@GET("api/search/suggestions") suspend fun getSearchSuggestions(@Query("query") query: String, @Query("limit") limit: Int = 10): Response<SearchSuggestionsResponse>`
        * `@GET("api/search/suggestions/random") suspend fun getRandomSearchSuggestion(): Response<String>` (works cleanly because `ScalarsConverterFactory` runs first in `NetworkModule.photosApiConverterFactories()` and the endpoint returns raw `text/plain`, not a JSON-quoted string).
    * Verify converter ordering (`Scalars` → `Proto` → `kotlinx-serialization`) routes `SearchResponse`/`SearchSuggestionsResponse` through `ProtoConverterFactory`, `SearchFilterRangesDto` through kotlinx-serialization, and `getRandomSearchSuggestion` through `ScalarsConverterFactory` (extend `PhotosApiConvertersTest` if needed).
* **Domain models (`domain/model/SearchModels.kt`):**
    * `@Immutable SearchFilters(startDate: LocalDate? = null, endDate: LocalDate? = null, startGranularity: DateFilterGranularity = MONTH, endGranularity: DateFilterGranularity = MONTH, mediaType: SearchMediaType = All, personIds: ImmutableList<String> = persistentListOf(), allFacesRequired: Boolean = false, countryCodes: ImmutableList<String> = persistentListOf(), negativeQuery: String = "")` with helpers:
        * `hasActiveFilters: Boolean` (matches server `has_active_filters` + `negativeQuery.isNotBlank()`)
        * `activeFilterCount: Int` (for badge indicator on the Filters button)
        * `toStartIsoUtc(): String?` / `toEndIsoUtc(): String?` (start of day/month `T00:00:00Z`, end of day/month `T23:59:59.999Z`)
        * `normalizedNegativeQuery(): String?` (`trim().takeIf { it.isNotEmpty() }`)
    * `@Immutable SearchQueryRequest(text: String, filters: SearchFilters, sortBy: SearchSortBy, similarIds: ImmutableList<String>)`:
        * `isSimilarMode`: `similarIds.isNotEmpty()`
        * `isFilterOnlyBrowse`: `text.isBlank() && !isSimilarMode && filters.hasActiveFilters`
        * `isEmpty`: `text.isBlank() && !isSimilarMode && !filters.hasActiveFilters`
        * `effectiveSortBy`: `if (isFilterOnlyBrowse) SearchSortBy.Date else sortBy`
    * `@Immutable SearchSuggestionItem(text: String, type: SearchSuggestionKind, id: String?)` where `SearchSuggestionKind` = `HISTORY`, `SEARCH`, `ALBUM`, `PERSON`, `LOCATION`.
    * `@Immutable SearchFilterRanges(availableMonths: ImmutableList<YearMonth>, people: ImmutableList<SearchPersonFilter>, countries: ImmutableList<SearchCountryFilter>)`
    * Typed error/result handling distinguishing offline, `4xx` missing-embeddings (in similar mode), cancellation (`CancellationException` always rethrown), and generic network/HTTP errors.
* **Search history & placeholder store (`core/network/SearchPreferencesStore.kt`):**
    * DataStore-backed `SearchPreferencesSource` (plus `InMemorySearchPreferencesSource` for JVM unit tests, matching `VideoPreferencesStore` / `GridScalePreferencesStore`):
        * `history: StateFlow<ImmutableList<String>>` — deduplicated case-insensitively with newest first, trimmed, capped at `200` entries (intentional improvement over web `SearchBar.vue`'s case-sensitive `h !== trimmed`).
        * `placeholderSuggestion: StateFlow<String?>` — last fetched random suggestion string for `"Search “<term>”"`.
        * `recordHistory(query)`, `removeHistoryItem(query)`, `clearHistory()`, `setPlaceholder(text)`, `clearAll()`.
* **Repository (`domain/repository/SearchRepository.kt`, `data/repository/SearchRepositoryImpl.kt`):**
    * Application-scoped lazy dependency in `AppContainer` (NOT added to `warmUp()` so cold-start TTID is unaffected).
    * In-memory `filterRanges: StateFlow<SearchFilterRanges?>` with `SingleFlightGroup` deduplication (`ensureFilterRangesLoaded(force = false)`). Keep cached ranges on refresh failure or when `SingleFlightGroup.load(...)` returns `null` (last waiter left/cancelled) so the next open retries cleanly.
    * In-memory bounded LRU result cache (e.g. `12–16` entries keyed by `SearchQueryRequest` + `offset = 0`) for instant back/filter-toggle switching; bypassed on pull-to-refresh (`force = true`).
        * Cache raw `SearchPage` (`SimpleTimelineItem` list) only — never `TimelineMediaProjection` or `TimelineLayoutIndex`.
        * Prune deleted cloud IDs from cached entries on `MediaRefreshCoordinator.cloudItemsChanges` deletions **and** on `MediaRefreshCoordinator.redirectedMediaIds` (rotation replaces `cloudId` via redirect and may not emit `cloudItemsChanges.deleted` until a later delta sync), so re-running a recent search doesn't briefly resurrect a just-binned or rotated `oldCloudId`.
        * Normalize `similarIds` (sorted + distinct) if caching similar-search results, or skip caching them.
    * `suspend fun search(request: SearchQueryRequest, limit: Int = 500, offset: Int = 0, useCache: Boolean = true): Result<SearchPage>` returning `items: ImmutableList<SimpleTimelineItem>` (always omitting blank `query` and `negativeQuery` as `null`) and `hasMore: Boolean = items.size >= limit`.
        * Note: chunk/cap `similarIds` safely (e.g., trim/distinct/non-blank, cap at `50` items — IDs are 10-char alphanumeric, so 50 IDs is ~550 chars comma-separated, well under nginx's default 8 KB header buffer — with a user-facing note or documented cap).
    * `suspend fun getSuggestions(query: String, limit: Int = 10): Result<ImmutableList<SearchSuggestionItem>>` — returns empty for blank query; combines local history matches (up to `3`, case-insensitive substring match) before API suggestions, suppressing `SEARCH`-type API duplicates that match a history entry case-insensitively while always keeping `ALBUM`, `PERSON`, and `LOCATION` entities (matching `SearchBar.vue`), capped at `10` total.
    * `suspend fun refreshPlaceholderSuggestion()` — fetches `/api/search/suggestions/random`, persists non-blank result to `SearchPreferencesSource`, ignores transient errors silently.
    * `suspend fun clearSessionState()` — cancels in-flight requests, clears LRU result cache, clears `filterRanges`, and awaits `searchPreferencesSource.clearAll()`. (Also expose or split in-memory cleanup so `clearSessionData()` can wipe DataStore unconditionally even when `searchRepositoryLazy` is uninitialized.)
* **Grid scale & session cleanup (`TimelineGridScale.kt`, `AppContainer.kt`):**
    * Add `SEARCH("grid_scale_search", TimelineGridScale.NORMAL_SQUARES)` to `GridScaleViewer` (automatically persisted by `GridScalePreferencesStore` with no migration; update `GridScalePreferencesTest.kt` to cover the new entry).
    * In `DefaultAppContainer.clearSessionData()` (inside `withContext(dispatchers.io)` on sign-out / 401 revocation), **unconditionally** call `searchPreferencesSource.clearAll()` so persisted DataStore history/placeholder data is wiped even if the user restarted the app and signed out before opening the Search tab (`searchRepositoryLazy.isInitialized() == false`). Guard only the in-memory `searchRepository` cleanup (cancelling in-flight requests, clearing LRU cache and `filterRanges`) with `if (searchRepositoryLazy.isInitialized())`.
* **Verification (9B):**
    * JVM unit tests: `SearchDtosTest` (reversed `people` vs `countries` tuple order, malformed entries), `SearchModelsTest` (blank `query` and `negativeQuery` → `null`, `isFilterOnlyBrowse` forcing `Date` sort, RFC3339 start/end boundaries), `SearchPreferencesSourceTest` (history dedupe/recency/200 cap, `clearAll`), `SearchRepositoryImplTest` (history + API suggestion merge & dedupe, LRU cache hit vs `force = true`, `filterRanges` single-flight, missing-embedding `404` mapping, `clearSessionState`), `GridScalePreferencesTest` (`GridScaleViewer.SEARCH`), and `PhotosApiConvertersTest` (proto + JSON + plain-text string).

---

### 9C: Search Tab Core & Infrastructure (`MainDestination.SEARCH`)

**Goal:** Replace the `MainDestination.SEARCH` placeholder in `MainScreen` with a working end-to-end text/history/entity Search tab, shared grid/projection infrastructure updates, live suggestions, pagination, and `MainScreen` chrome coordination.

* **Search ViewModel (`features/search/SearchViewModel.kt`):**
    * Reusable for both `MainDestination.SEARCH` (session-scoped in `AuthenticatedSession`, keyed as `"${userKey}_search"` matching `timelineViewModel` so switching accounts discards in-memory state cleanly) and `SimilarSearchRoute` (entry-scoped in 9E).
    * Owns a screen-owned `RemoteTimelineProjectionSource(groupingMode = currentGroupingMode, linkLocalCopies = true, removeOnCloudDelete = true)` — **note:** `groupingMode` is currently an immutable `private val` in `RemoteTimelineProjectionSource.kt`, and `hydrateAndSet` reads it outside `mutationMutex` (`:95`). When toggling between `SearchSortBy.Relevancy` (`FLAT`) and `SearchSortBy.Date` (`BY_MONTH`), either rebuild the projection source or make `groupingMode` `@Volatile` and add a `setGroupingMode(mode)` method synchronized under `mutationMutex`/`stateLock` that also re-runs `finalizeItems()` under the lock (since `handleCloudItemsChange`, `handleRedirect`, and `handleLocalCopiesRemoved` run on `dispatchers.default` and call `finalizeItems()`).
    * Ensure `CalculateTimelineLayoutUseCase` always receives the `groupingMode` atomically paired with the emitted `items` (e.g., carry `groupingMode` inside `TimelineProjectionState.Loaded`, emit `(groupingMode, items)` together, or call `setLoading()` before changing `groupingMode` and triggering the new fetch) — combining `projectionSource.state` with a separate `groupingMode` flow can momentarily run `BY_MONTH` layout over `FLAT` items and crash Compose with duplicate `header_$yearMonth` `LazyColumn` keys.
    * **Result lifecycle & cancellation:**
        * Cancel any superseded search job (`searchJob?.cancel()`) and gate writes with a monotonic `requestGeneration` counter so slower earlier queries never overwrite newer results.
        * Advance `nextOffset += rawPage.items.size` using the **raw server page count before client-side `cloudId` dedupe** (matching `SearchView.vue:186-187`), so duplicate tie-breaker rows never shift the offset backwards.
        * On `loadMore()`, hydrate **only the newly fetched page** via `hydrator.hydrate(newPage, groupingMode = TimelineGroupingMode.FLAT, linkLocalCopies = true)`, and commit it through a mutex-guarded `appendHydratedPage(...)` (or `updateItems`) method on `RemoteTimelineProjectionSource` that checks `hydrateEpoch.get() == token` under `mutationMutex.withLock` (and bumps `stateEpoch`), dedupes by `cloudId` (falling back to `id` if null — note `finalizeItems()` currently dedupes only by `it.id` while `RemoteMediaHydrator.hydrateInMemory` dedupes by `cloudId`), and re-runs `finalizeItems()` when `groupingMode == BY_MONTH`. This avoids O(P²) SQLite `getAllByCloudIds` re-hydration, stale appends onto a newer query, and races with concurrent `handleCloudItemsChange`/`handleRedirect` mutations that calling `setItems(...)` directly would bypass.
        * Re-sort accumulated paginated results client-side:
            * `DATE` (`TimelineGroupingMode.BY_MONTH`): sort **all** accumulated items via `RemoteMediaHydrator` `(yearMonth, sortTimestamp, id) DESC` (and deduplicate by `cloudId`) so page boundaries and cross-timezone timestamps never split a month header or emit duplicate `header_$yearMonth` keys.
            * `RELEVANCY` (`TimelineGroupingMode.FLAT`): preserve server order and deduplicate by `cloudId`.
        * Support infinite scroll pagination (`loadMore()` when near the end of `LazyColumn`, guarded by `!isLoading && !isLoadingMore && hasMore && isOnline`), matching web's `SEARCH_LIMIT = 500`. Do **not** eagerly prefetch page 2 (each server page re-runs the full HNSW scan and `MATERIALIZED` CTE).
    * **Suggestions lifecycle:**
        * Debounce typing by `~150–200ms` (`distinctUntilChanged`), cancel superseded suggestion requests (`suggestionsJob?.cancel()` / `collectLatest`), and gate writes with a monotonic generation counter so slow earlier responses never overwrite newer ones.
        * Because Postgres `pg_trgm` GIN indexes cannot accelerate 1–2 char `ILIKE '%q%'` queries (causing seq scans across `object`, `location`, `person`, and `album`), consider serving **local-history-only** suggestions for 1-char input and only calling `/api/search/suggestions` once `query.trim().length >= 2`.
        * When input is focused and blank, show top `6` recent history items (with optional per-item delete `×` and `"Clear history"`).
        * Keep an optional `peopleRepository.people` lookup (in-memory only, no forced network call) to enrich `PERSON` suggestion avatars and filter-sheet people rows with `faceThumbId`/`mainClusterId` so `PersonImageRequests.avatarRequest(..., PersonAvatarSize.Compact)` avoids `/api/people/{id}/thumbnail` redirects when cached. Note that accessing `container.peopleRepository` inside `searchViewModelFactory()` initializes `peopleRepositoryLazy` in `AppContainer.kt:483` (safe as long as `PeopleRepositoryImpl` does no network call in `init`).
    * **Layout & selection:**
        * Mirror `CameraDetailViewModel` / `PersonDetailViewModel`: combine `viewport` with `gridScalePreferencesSource` (`GridScaleViewer.SEARCH`) and compute `TimelineLayoutIndex` via `CalculateTimelineLayoutUseCase` inside `.mapLatest { ... }` with `debounceAfterFirst`.
        * Expose `selection = MediaSelectionController()`, `selectionSummary` (`hasOwnedCloud = summary.hasCloud`), `shareSelection()` (via `MediaSelectionUseCase.shareProjections`), `backUpSelection()`, `deleteSelection(mode)`, and `findSimilarSelection()` (9E).
    * **No eager startup work:** Keep `SearchViewModel.init` free of network calls! Refresh the random placeholder suggestion lazily on `MainDestination.SEARCH` open **only** (at most once per session) — **skip it on `SimilarSearchRoute`**, which doesn't show the placeholder hint (`GET /api/search/suggestions/random` random-sorts all distinct object tags plus three location aggregations). (`filterRanges` lazy loading is wired in 9D when filters are introduced.)
* **Search UI (`features/search/SearchScreen.kt`, `SearchBarHeader.kt`, `SearchSuggestionsPanel.kt`):**
    * **Top search bar (replaces `PhotosTopBar` when `destination == MainDestination.SEARCH`):**
        * Back arrow (returns to `lastNonSearchTab` via `onBackFromSearch`, or pops `SimilarSearchRoute`), rounded pill text input (`CircleShape`, `surfaceContainerHigh`, `ImeAction.Search`, clear `×` button, and dynamic placeholder `"Search “${placeholder}”"` or `"Search photos"`). *(Trailing `Filters` button with active-count badge is wired in 9D.)*
        * In `SimilarSearchRoute` (9E), show a compact horizontal strip of seed item thumbnails (up to `8` + `"+N"` avatar, matching `SearchView.vue`) with a clear `×` button when exiting/clearing similarity seeds. Pass a ladder-snapped `heightPx = 240` to `MediaImageRequests.previewRequest()` (not its `1440`/`720` defaults) so tiny `65.dp` tiles hit `240p.avif`.
    * **Suggestions overlay (shown when search field is focused):**
        * Apply `imePadding()` (or IME-aware bottom content padding) so the bottom of the suggestion list isn't covered by the soft keyboard.
        * List of suggestions with distinct icons: `History` (`HISTORY`), `Search` (`SEARCH`), `PhotoAlbum` (`ALBUM`), `LocationOn` (`LOCATION`), and circular avatar via `PersonImageRequests.avatarRequest(..., Compact)` (`PERSON`).
        * Bold/highlight matched substring cleanly (pure Kotlin span builder, escaping no regex — use `indexOf(ignoreCase = true)`), memoized via `remember(suggestion.text, query)` so cursor blink and IME animation frames don't reallocate `AnnotatedString`s.
        * **Navigation rule (strictly matching web):**
            * `ALBUM` → navigate to `AlbumDetailRoute(suggestion.id)` (if non-null).
            * `PERSON` → navigate to `PersonDetailRoute(suggestion.id)` (if non-null).
            * `LOCATION` → **Phase 11 fallback:** `LocationDetailRoute` does not exist yet in `NavRoutes.kt`, so execute a text search with `suggestion.text` for now (leave a single helper hook in `AuthenticatedSession` / `SearchScreen` so Phase 11 swaps it straight to `LocationDetailRoute(locationKey)`).
            * `SEARCH` or `HISTORY` or keyboard `ImeAction.Search` → **always** execute `GET /api/search` with that text (even if the text happens to match an album, person, or location name).
    * **Results grid (`JustifiedMediaGrid`):**
        * Observe `selection` as `State<MediaSelectionState>` (matching `MainScreen.kt:138`) so toggling checkboxes only recomposes the affected tile and `SelectionChrome`, never `JustifiedMediaGrid` or `SearchBarHeader`.
        * Reuse `JustifiedMediaGrid` with `rememberTimelineLazyListState()`, `TimelineGroupingMode.BY_MONTH` (`Date` sort, showing month headers + year/month scrubber + date pill) or `TimelineGroupingMode.FLAT` (`Relevancy` sort, thumb-only scrubber), `gridScale = layout.gridScale`, `onGridScaleChange`/`onGridScaleCommit`, a dedicated `rememberPullToRefreshState` wired to `searchViewModel.refresh()` (bypassing the LRU cache, not `MainScreen`'s timeline-sync one), `SelectionChrome` (`Share`, `Add to album`, `Bin`, `Back up`, `Delete from device`, and `Find similar` in 9E).
        * `JustifiedMediaGrid` currently has no footer slot or near-end callback: add an optional `trailingContent: (@Composable () -> Unit)? = null` item inside the `else` branch after `itemsIndexed(layout.rows)` (rendered only when `!layout.isEmpty`, since empty loading already renders the centered spinner; leaves `leadingItemCount`, scrubber, date pill, and `scrollToMediaIfNeeded` indices unaffected) for the `isLoadingMore` spinner, and trigger `loadMore()` via `snapshotFlow` checking `lastVisibleIndex >= leadingItemCount + layout.rows.lastIndex - PREFETCH_ROW_THRESHOLD` so `leadingContent` doesn't skew the index check.
        * Clean states:
            * **Empty (no query/filters/seeds):** magnifying glass icon + `"Search your library"` + quick hint (e.g. `"Try describing a scene, person, place, or use filters."`) and recent history chips if present.
            * **Loading (no prior results):** centered spinner + `"Searching for “<query>”…"` (or `"Finding similar images…"`). Because `JustifiedMediaGrid` renders a bare `CircularProgressIndicator` when `isLoading = true`, either add a loader slot/label to `JustifiedMediaGrid` or pass `isLoading = false` and render the labeled loader in `emptyContent` (keeping `JustifiedMediaGrid` mounted so `onViewportChanged` retains measured width). Use a `~250ms` delay when replacing existing results to prevent spinner flicker.
            * **No matches:** clear `"No results found"` with `"Clear filters"` / `"Adjust search"` shortcut.
            * **Offline (no cached results):** `"Connect to search your library."` with retry.
            * **Error:** retryable error banner/empty state without clearing previously loaded results on refresh/loadMore errors.
    * **MainScreen chrome coordination (`MainScreen.kt`):**
        * Gate `PhotosTopBar` in `AnimatedVisibility(visible = uiState.destination != MainDestination.SEARCH && !hideTopBar && !isPhotosSelectionMode)`, and pass `statusBarHeight` computed with `WindowInsets.statusBarsIgnoringVisibility` (instead of `topInset`) to `SearchScreen` so hero open/dismiss bounds stay pixel-exact when the viewer toggles system bars. Because `StatusBarScrim` only renders on `MainDestination.PHOTOS`, give `SearchBarHeader` an opaque background spanning `statusBarHeight` + bar height so scrolled results don't bleed behind status bar icons.
        * Hoist `searchListState = rememberTimelineLazyListState()` in `AuthenticatedSession` alongside `timelineListState`, pass `searchViewModel`, `searchListState`, `hiddenSearchMediaId`, and `searchPendingScrollSignal` into `MainScreen` (which currently only accepts `timelineListState`, `hiddenTimelineMediaId`, and `pendingScrollSignal`), and add a `SearchPendingScrollEffect` mirroring `TimelinePendingScrollEffect` (gated on `uiState.destination == MainDestination.SEARCH`). Because `ViewerHost` on `MainRoute` shares one `pendingScrollSignal` per `entryId` across `Timeline` and `Search` (and `onDismissFinished` does not clear it), clear it on tab switch (or maintain separate signals per source) so a replayed request never fires after switching tabs.
        * Track `isSearchSelectionMode` alongside `isPhotosSelectionMode`: hide `FloatingBottomNav`, switch `bottomInset` to `SelectionBottomSheetPeekHeight`, and switch `SnackbarHost`'s bottom padding to `isPhotosSelectionMode || isSearchSelectionMode`. Add `imePadding()` on `SnackbarHost` and hide `FloatingBottomNav` when the soft keyboard is visible (`WindowInsets.isImeVisible`) so suggestions, filters, and snackbars aren't covered or squeezed by the IME.
        * Layer `BackHandler` precedence cleanly — in Compose, the **last** enabled `BackHandler` wins, so declare lowest-to-highest: `uiState.destination == MainDestination.SEARCH` (`onBackFromSearch()`) → `isSearchSuggestionsFocused` (dismiss focus/keyboard, inside `SearchScreen` after `MainScreen`'s tab-back handler) → `isSearchSelectionMode` (`clearSelection()`, declared **after** `SearchScreen` or inside `SelectionChrome` so it still wins if both are ever active).
        * Keep `SearchViewModel` alive across tab switches (`Photos` ↔ `Collections` ↔ `Search`) while session-scoped, clearing on sign-out.
* **Verification (9C):**
    * `SearchViewModelTest` covering initial empty/loading/error/offline states, debounced suggestions (including cancellation/generation guard and 1-char history-only gating if used), history vs `SEARCH`/`ALBUM`/`PERSON`/`LOCATION` dispatch, `requestGeneration` race cancellation, incremental page hydration on `loadMore()` (only new page hits Room), `BY_MONTH` cross-timezone sort across paginated pages (`offset = 0`, `offset = 500`), `hasMore` pagination, `GridScaleViewer.SEARCH` persistence, and `clearSelection`/back precedence.
    * Quick on-device smoke check of the Search tab (text query, history, entity suggestions, pagination, IME hiding `FloatingBottomNav`).

---

### 9D: Search Filter Sheet, Active Filter Chips, Sort Toggle & Reusable Date Range Picker

**Goal:** Add full search filtering, active filter chips, `Relevancy`/`Date` sort toggle (with filter-only lock), and the reusable date-range picker shared with Phase 10 Map.

* **Lazy `filterRanges` loading (`SearchViewModel.kt`, `SearchBarHeader.kt`):**
    * Trigger `searchRepository.ensureFilterRangesLoaded()` lazily the first time `MainDestination.SEARCH` opens (or the filter sheet opens; never in `SearchViewModel.init`).
    * Add the trailing `Filters` icon/pill button with active-count dot/badge to `SearchBarHeader.kt`.
* **Reusable date-range picker (`ui/components/DateRangePickerSheet.kt` or `features/search/components/DateRangeFilterSheet.kt`):**
    * Designed to be reused directly by Phase 10's `MapRoute`.
    * Supports both **month** granularity (presence/gap month bars or clean month/year range selectors derived from `SearchFilterRanges.availableMonths` — note `/api/search/params` returns distinct month dates with **no photo counts**, so true count-height histogram bars would require extending that endpoint) and **day** granularity (Material 3 `DateRangePicker`), with clear/reset action and UTC boundary formatting.
    * Keep pure range-bucketing and label-formatting logic in a JVM-testable helper, and memoize month bar models (`remember(availableMonths)`) so dragging range sliders never allocates per frame.
* **Active filter chips & sort row (scrollable horizontal row below search bar):**
    * Filter chips for active date range, media type, people (formatted `"A and B"` / `"A or B"`), countries (ISO code + name), and exclude query (`Exclude: "…"`), each individually removable, plus `"Clear all"` when >1 filter is active.
    * Sort toggle pill: **`Relevancy`** vs **`Date`**. Locked to `Date` (disabled / read-only indicator) when `isFilterOnlyBrowse == true`, matching `SearchFilterMenu.vue`.
* **Filter bottom sheet (`features/search/SearchFilterSheet.kt`, `ModalBottomSheet`, `PhotosRadii.Sheet = 30.dp`):**
    * **Date range** row/card opening `DateRangeFilterSheet` (month histogram + day range picker).
    * **Media type** segmented/chip group: `All`, `Photos`, `Videos`, `360 Photos`.
    * **People** searchable multi-select list (from `filterRanges.people`, circular avatars via `PersonImageRequests`) inside a keyed `LazyColumn` (so hundreds of named people don't compose or fire hundreds of simultaneous `256px` avatar requests at once) + `"Must include all selected people"` checkbox/switch shown when `selectedPeople.size >= 2`.
    * **Countries** searchable multi-select list (from `filterRanges.countries`) inside a keyed `LazyColumn`.
    * **Exclude** text input (`"E.g. orange"` — helper explaining semantic + text exclusion).
    * Keep draft filter state local to `SearchFilterSheet` (typing in **Exclude** or toggling checkboxes never recomposes the grid behind the scrim) and apply via explicit `"Show results"` / `"Reset"` footer so users don't fire intermediate network searches while picking filters; single chip removals on the results screen apply immediately. Allow the sheet to open even when `ensureFilterRangesLoaded()` failed (e.g., offline/flaky network), since **Date range** (manual day picker), **Media type**, and **Exclude** need no `/api/search/params` response; show a retry note inside **People**, **Countries**, and month bars when ranges aren't loaded.
* **Verification (9D):**
    * Unit tests for `DateRangeFilterSheet`'s pure range-bucketing and label-formatting helpers, plus `SearchViewModelTest` coverage for `isFilterOnlyBrowse` locking sort to `Date`, applying/clearing individual chips, and filter-sheet draft apply/reset.
    * Quick on-device check of date range (month & day), media type, multi-person (`OR`/`AND`), countries, exclude query, active chips, and `Relevancy` ↔ `Date` toggling.

---

### 9E: Find Similar Images, Viewer Integration & Verification

**Goal:** Wire `ViewerSource.Search` cleanly on both `MainRoute` and a pushed `SimilarSearchRoute`, and expose **Find similar images** from the media viewer and multi-select sheet.

* **Route & `ViewerHost` wiring (`NavRoutes.kt`, `AuthenticatedSession.kt`, `AppContainer.kt`):**
    * Add `@Serializable data class SimilarSearchRoute(val mediaItemIds: String)` (comma-separated cloud IDs, matching the server path format and keeping `SimilarSearchRoute` process-death-safe).
    * **Fix `MainRoute`'s `ViewerHost` for `ViewerSource.Search`:**
        * Currently `MainRoute` always passes `projectionSourceOverride = null` (so `ViewerHost` always binds `timelineProjectionStore`).
        * Switch `projectionSourceOverride` dynamically based on the active launch source:
          `if (viewerLaunch?.source == ViewerSource.Search) searchViewModel.projectionSource else null`.
        * Route `entryHiddenMediaId` and `pendingScrollSignal` to `TimelineScreen` when `viewerLaunch?.source == ViewerSource.Timeline` and to `SearchScreen` (via `hiddenSearchMediaId` / `searchPendingScrollSignal`) when `viewerLaunch?.source == ViewerSource.Search` (so hero open/dismiss bounds and idle scroll sync target the right grid!).
        * Keep `allowJumpToTimeline = true` for `ViewerSource.Search` (since `ViewerSource.Search != Timeline && != Bin`). Note `AuthenticatedSession.kt:380` already calls `mainViewModel.onTabSelected(MainNavTab.PHOTOS)` inside `jumpToTimeline` (optionally also clear `searchViewModel.clearSelection()` alongside `timelineViewModel.clearSelection()`).
        * `ViewerStackState.Saver` already drops ephemeral `ViewerSource.Search` on process-death restore (per `NavRoutes.kt`).
    * **Add `SimilarSearchRoute` destination in `AuthenticatedSession.kt`:**
        * Entry-scoped `SearchViewModel` keyed by `backStackEntry.id` (`"${userKey}_similar_$entryId"` — **not** `route.mediaItemIds`, which can be ~550 chars for 50 10-char IDs) and seeded with `initialSimilarIds = route.mediaItemIds.split(',').filter(String::isNotBlank)`.
        * Wrapped in its own `ViewerHost` with `projectionSourceOverride = similarSearchViewModel.projectionSource`, `allowJumpToTimeline = true`, `onOpenAlbum`, `onOpenPerson`, `onOpenCamera`, `onFindSimilar` (re-pushes `SimilarSearchRoute` if launched recursively from a similar result!), and `onJumpToTimeline`.
        * Predictive back pops directly back to the exact suspended viewer or `AlbumDetail`/`CameraDetail`/`PersonDetail` screen that launched **Find similar images**!
        * Clearing the similarity seed chip bar inside `SimilarSearchRoute` pops back directly (keeping `MainDestination.SEARCH` distinct from pushed `SimilarSearchRoute`).
    * Note: on `MainRoute`, `SessionMediaViewer` keys `MediaViewerViewModel` by `"${userKey}_viewer_$entryId"`. That is safe because `onDismissFinished` calls `sessionHolder.clearViewerStore(entryId)` before another `ViewerSource` can open on `MainRoute`.
    * Also handle `SearchViewModel` / `RemoteTimelineProjectionSource` updates cleanly on `localCopiesRemoved` (`DEVICE_ONLY` delete from grid or viewer) and `cloudItemsChanges` (soft-delete removes item, undo/reprocess re-hydrates) — already supported by `RemoteTimelineProjectionSource`!
* **Viewer "Find similar images" action (`ViewerTopBar.kt`, `ViewerChromeOverlay.kt`, `MediaViewerScreen.kt`, `AuthenticatedSession.kt`):**
    * Add `isFindSimilarVisible: Boolean = false`, `isFindSimilarEnabled: Boolean = false`, and `onFindSimilar: () -> Unit = {}` to `ViewerChromeOverlay` → `ViewerTopBar` → `ViewerOverflowMenuButton`.
    * Match `Reprocess` in `ViewerTopBar.kt`: show **Find similar images** (`Icons.Outlined.ImageSearch`) in the top-right `⋮` overflow menu when `!isBinMode && isActiveOwned && currentItem?.cloudId != null && currentItem.hasThumbnails` (`isActiveOwned` is required because `search_by_media_items` filters `visual_analysis.user_id = $1`, so unowned shared-album items would return HTTP `404`), and set `isFindSimilarEnabled = isOnline && activeDetails?.isMissing != true`.
    * Omit/pass `null` for `onFindSimilar` on `BinRoute` (matching `onOpenCamera`). On all other destinations, wire `onFindSimilar` through `ViewerHost` → `SessionMediaViewer` → `MediaViewerScreen` to a session helper `openFindSimilarFromViewer(entryId, cloudIds)` in `AuthenticatedSession.kt` (matching `openAlbumFromViewer`, `openPersonFromViewer`, and `openCameraFromViewer`: flush pending rotation via `viewModel.flushPendingRotation()` if desired — otherwise the 2.5s debounce continues in `applicationScope` — suspend the spawning viewer via `viewerStack.suspendForPush(entryId)`, and `navController.navigate(SimilarSearchRoute(cloudIds.joinToString(",")))`).
* **Multi-select "Find similar images" action (`SelectionChrome.kt`, `MediaSelectionController.kt`):**
    * Add `hasAnalyzedCloud: Boolean = false` (`cloudId != null && hasThumbnails && id !in unownedIds`, matching `search_by_media_items`'s `user_id = $1` scoping) to `SelectionSummary` in `MediaSelectionController.kt` so toggling selection never allocates a `List<String>` just to gate button visibility. Pass `tile.hasThumbnails` into `recordTile(...)` at both call sites (lines 62 & 70) and add `&& hasAnalyzedCloud` to `recordTile(...)`'s early-exit `return` (line 54) so selecting an unanalyzed `SYNCED` item (or an unowned shared-album item) before an owned analyzed item cannot short-circuit early and hide **Find similar**.
    * Add an optional `onFindSimilar: (() -> Unit)? = null` action (with `Icons.Outlined.ImageSearch`, label `"Find similar"`) to `SelectionActionSheet` in `SelectionChrome.kt` (never shown in `BinSelectionChrome`). Show when `onFindSimilar != null && summary.hasAnalyzedCloud`, disabled when `!isOnline`.
    * Compute the actual eligible owned cloud ID list (excluding `unownedIds`) only when the user taps **Find similar**; if more than `50` are selected, pass the first `50` and have the caller/ViewModel show the cap snackbar (keeping `SelectionChrome` decoupled from repository constants).
    * Wire `onFindSimilar` across `TimelineScreen`/`MainScreen`, `DeviceFolderDetailScreen`, `AlbumDetailScreen`, `CameraDetailScreen`, `PersonDetailScreen`, and `SearchScreen`.
* **Verification (9E):**
    * **JVM unit tests:**
        * `SearchViewModelTest`: `SimilarSearch` skipping `refreshPlaceholderSuggestion()` and handling missing-embedding `404` (alongside the 9C & 9D cases above).
        * `MediaViewerViewModelTest` / capability checks: `isFindSimilarVisible` hidden in Bin, hidden for unowned shared-album items, hidden for `LOCAL_ONLY`, and hidden when `!hasThumbnails`; `isFindSimilarEnabled` disabled when offline/missing and enabled for owned analyzed cloud/synced items.
        * `ViewerStackState` test confirming `ViewerSource.Search` stays dropped on process-death restore while `SimilarSearchRoute` remains reconstructible.
    * **Quality gate (`android/`):** `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests, debug/release/benchmark builds).
    * **On-device verification matrix:**
        * Bottom nav Search button hides `FloatingBottomNav`'s detached Search button, shows placeholder random suggestion, and hides `FloatingBottomNav` when the keyboard is open.
        * Typing shows debounced history + entity suggestions (`ALBUM` → `AlbumDetailRoute`, `PERSON` → `PersonDetailRoute` with avatar, `LOCATION` → text search fallback, `SEARCH`/Enter → semantic+FTS search).
        * Opening Search filter sheet: date range (month histogram & day picker), media type (`All`/`Photos`/`Videos`/`360`), multi-person (`OR` vs `AND`), multi-country, and exclude query; active chips display and clear individually.
        * Toggle `Relevancy` (`FLAT`, thumb-only scrubber) vs `Date` (`BY_MONTH`, month headers + year scrubber), paginate past 500 results without duplicate month headers, and pinch-to-zoom grid scale independently from Timeline.
        * Tap a result tile → `MediaViewerScreen` (`ViewerSource.Search`) hero transition + drag-dismiss back to the exact search tile + **Jump to Timeline** top pill navigates to `MainDestination.PHOTOS` scrolled to that item.
        * **Find similar images** from viewer overflow menu (`Timeline`, `Album`, `Camera`, `Person`, and recursive from `Search`) and from multi-select (`SelectionChrome`), verifying predictive back returns directly to the suspended source viewer, and verifying an unanalyzed/missing-embedding item shows a clean friendly error (HTTP `404`, no `500` crash).
        * Offline behavior (no-cache message, retry recovery, Find similar disabled) and sign-out cleanup (history, placeholder, filter ranges, and cached results wiped).
    * **Backend / Web gates (from 9A):**
        * `server/`: `cargo fmt --all -- --check`, `cargo clippy --all-features`, `just test` (release profile), plus `./scripts/update_sqlx.ps1` before the MR.
        * `web/`: `npm run proto:gen`, `npm run lint`, `npm run build`, and committed `web/tests/perf/results/*.json`.
