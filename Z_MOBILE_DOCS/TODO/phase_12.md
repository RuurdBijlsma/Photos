## Phase 12: Daily Cards & Collection Slideshow Viewer

*(Uploaded & processed server items only. `LOCAL_ONLY` items and items awaiting server ingest/analysis do not appear in Daily Cards or the Daily Collection Viewer until backed up and processed.)*

* **Subphase map:**
    * **12A:** Backend daily cards consistency fixes & contract/payload audit (`service.rs`, `cluster_card.rs`, `generate_daily_cards.rs`).
    * **12B:** Android Daily Cards DTOs, Retrofit API, Room `daily_card` cache (`AppDatabase` v7 → v8), repository & session cleanup.
    * **12C:** Timeline Daily Cards carousel (`TimelineScreen.kt`, `MainScreen.kt` scroll/top-pin fixes & `Style_and_Layout.md §6.3` sync).
    * **12D:** Full-screen Daily Collection Viewer (`DailyViewerRoute`, story slideshow, video playback, inline `MediaInfoPanel` sheet, expandable `JustifiedMediaGrid`, `ViewerSource.DailyCard`) & end-to-end verification.

---

### 12A: Backend Consistency Fixes & Contract Audit

**Goal:** Make `GET /api/daily-cards` consistent across Web, Android foreground, and Android background notification checks (Phase 14), and prevent cluster regeneration from wiping cards already claimed for today.

*(No protobuf, `common.proto`, `web/` proto, or DB migration changes are needed in Phase 12 — both endpoints are small JSON endpoints and `daily_card.payload` is `JSONB`.)*

* **Atomic dateless card claiming (`server/crates/libs/common_services/src/api/daily_cards/service.rs`):**
    * **Current bugs:**
        1. `get_daily_cards` fetches `date_cards` (`WHERE user_id = $1 AND card_date = $2`), then queries `SELECT DISTINCT card_type FROM daily_card WHERE user_id = $1 AND card_date IS NULL AND shown = false` *without* excluding `card_type`s already assigned to `target_date`.
        2. Dateless rows are selected with a plain `SELECT ... ORDER BY created_at LIMIT $3` (no row locking) and updated with `UPDATE daily_card SET shown = true, updated_at = now() WHERE id = ANY($1)` while leaving `card_date = NULL` — so the first client or background worker to call `GET /api/daily-cards` hides those cards from every other device.
        3. The trailing `UPDATE` also re-writes `shown = true` and `updated_at = now()` on already-dated cards during repeat reads.
    * **Fix:**
        * Collect the `card_type`s already present in `date_cards` into a `HashSet<String>` and skip querying/claiming additional dateless cards for any `card_type` already assigned to `target_date`.
        * *Note on `chance < 1.0`:* If a dateless `card_type` rolls `false` against `settings.daily_cards.dateless` (e.g., `person_through_the_years` at `chance: 0.33`), no row is stamped for `target_date`, so a subsequent call can re-roll until one hits. (Acceptable for Phase 12; avoid hammering `/api/daily-cards` on every tab resume client-side.)
        * Serialize claiming per `(user_id, target_date)` inside the transaction **before** reading `date_cards` using a transaction-scoped advisory lock:
          ```sql
          SELECT pg_advisory_xact_lock(hashtextextended($1, 0))
          ```
          with `$1 = format!("daily_cards:{user_id}:{target_date}")` (or a two-arg `pg_advisory_xact_lock(const_namespace, user_id)`). `FOR UPDATE SKIP LOCKED` alone does **not** prevent two concurrent requests from both seeing zero `date_cards` and claiming two *different* dateless rows for the same `(user_id, target_date)`; the advisory lock forces the second request to wait until the first commits, then read and return the exact same stamped row(s).
        * Claim dateless cards atomically inside the transaction so the returned `DailyCardResponse.card_date` immediately reflects `Some(target_date)` (keeping `FOR UPDATE SKIP LOCKED` as defense in depth):
          ```sql
          UPDATE daily_card
          SET card_date = $4, shown = true, updated_at = now()
          WHERE id IN (
              SELECT id FROM daily_card
              WHERE user_id = $1
                AND card_type = $2
                AND card_date IS NULL
                AND shown = false
              ORDER BY created_at
              LIMIT $3
              FOR UPDATE SKIP LOCKED
          )
          RETURNING id, card_date, card_type, title, subtitle, thumbnail_media_item_id, payload
          ```
        * Only run `UPDATE daily_card SET shown = true, updated_at = now() WHERE id = ANY($1) AND shown = false` for `date_cards` (so repeat reads don't unnecessarily churn `updated_at` on already-shown rows).
* **No index changes needed:** `idx_daily_card_user_date (user_id, card_date)` (`server/migrations/20260613165054_daily_cards.sql:19`) already serves both the `card_date = $2` and `card_date IS NULL` lookups (Postgres btrees index NULLs by default), and per-user row counts are small. If unshown dateless rows ever grow large, a partial index `WHERE card_date IS NULL AND shown = false` is an easy future tweak. The per-`(user_id, target_date)` advisory lock only serializes same-user/same-day calls inside a short transaction — no cross-user contention, negligible pressure on the `max_connections: 20` pool (`server/config/settings.yaml`).
* **Protect today's claimed cluster cards (`server/crates/apps/worker/src/handlers/common/daily_cards/cluster_card.rs:49`):**
    * Currently `ClusterCardGenerator` runs `DELETE FROM daily_card WHERE user_id = $1 AND card_type = 'cluster'` whenever `photo_cluster.updated_at` advances, which wipes **even already-claimed cards for today** (`card_date = today`), breaking cross-device card ID consistency and deep links.
    * Narrow the delete to unclaimed rows: `DELETE FROM daily_card WHERE user_id = $1 AND card_type = 'cluster' AND card_date IS NULL` (optionally adding `AND shown = false` so legacy pre-fix rows wait for nightly cleanup). Avoid `OR card_date < $today` with `Utc::now().naive_utc().date()`, which can wipe an active local "today" card for users in negative UTC offsets; nightly cleanup handles expired rows.
* **Cleanup & timezone contract (`server/crates/apps/worker/src/handlers/generate_daily_cards.rs:23`):**
    * Nightly cleanup runs `DELETE FROM daily_card WHERE card_date < $1 OR (card_date IS NULL AND shown = true)` against `Utc::now().naive_utc().date()`. Keep the `OR (card_date IS NULL AND shown = true)` clause as a safety net for any legacy rows claimed before this fix.
    * Note: Web's `dailyCardStore.ts` sends local date (`en-CA`) for today and UTC `toISOString().substring(0, 10)` when prefetching tomorrow; Android should consistently send `LocalDate.now()` (`YYYY-MM-DD`).
* **Backend contract & payload schema reference (no router changes):**
    * Both endpoints live under `daily_cards_protected_router` (authenticated via session cookies):
        * `GET /api/daily-cards?date=YYYY-MM-DD` → **`Json<Vec<DailyCardResponse>>`** (`id: i32`, `cardDate: Option<NaiveDate>`, `cardType: String`, `title: String`, `subtitle: Option<String>`, `thumbnailMediaItemId: Option<String>`, `payload: serde_json::Value`).
            * **Note:** `DailyCardResponse` omits `hasThumbnails` at the top level.
            * **Sort order:** Align `service.rs` to `on_this_day` (0) → `cluster` (1) → `person_through_the_years` (2) → `estimatr` (3) so Web, Android, and Phase 14's notification priority stay identical.
        * `POST /api/daily-cards/validate-media` (`{ mediaItemIds: Vec<String> }`) → **`Json<Vec<String>>`** (returns active IDs where `user_id = $1 AND id = ANY($2) AND deleted = false`).
            * **Important soft-delete edge case:** `daily_card.thumbnail_media_item_id` is `ON DELETE SET NULL`, so hard deletes clear it, while **soft deletes (binning)** leave it pointing at the binned item. Clients should include `thumbnailMediaItemId` in validation and fall back to the first surviving payload item when it is no longer active.
    * **Payload shapes by `card_type` (note differences!):**
        * `on_this_day`: `{ mediaItems: [{ id, ratio, durationMs, hasThumbnails, isVideo, width, height, usePanoramaViewer, takenAtLocal }] }`.
        * `cluster`: `{ mediaItems: [{ id, ratio, durationMs, hasThumbnails, isVideo, width, height, usePanoramaViewer }] }` (**no `takenAtLocal`** — must be nullable on Android!).
        * `person_through_the_years`: `{ personId, personName, mediaItems: [ ...same as on_this_day... ] }`.
        * `estimatr`: `{ rounds: [{ mediaItem: { ...same as on_this_day... }, latitude, longitude }], areaKm2 }` (**no `mediaItems` key** — cover metadata lives under `rounds[].mediaItem`!).
        * Across all generators, `durationMs` is `Option<i64>` (`BIGINT`) and `ratio` is `f64` (`Double` / `Float`).
    * **Config reference (`server/config/settings.yaml`):** `daily_cards.dateless`: `cluster` (`chance: 1.0`, `min_cards: 1`, `max_cards: 3`), `person_through_the_years` (`chance: 0.33`, `min_cards: 1`, `max_cards: 1`). `daily_cards.estimatr`: `rounds_per_day: 3`, `excluded_top_clusters: 2`.
* **Verification (12A):**
    * Add tests verifying: concurrent `GET /api/daily-cards` requests return the **exact same card IDs** (and never claim multiple dateless cards for the same `(user_id, target_date)`); claimed dateless cards return `card_date = Some(target_date)` and persist across repeat calls for the same date; a `chance < 1.0` miss does not block subsequent rolls; `cluster_card.rs` regeneration preserves today's claimed card; `validate-media` excludes soft-deleted items.
    * Run in `server/`: `cargo fmt --all -- --check`, `cargo clippy --all-features`, and `just test` (release profile). Because `service.rs` (and `cluster_card.rs` if changed) modify compile-time `sqlx::query!` / `sqlx::query_as!` queries, regenerate `server/.sqlx/` via `./scripts/update_sqlx.ps1` as an explicit MR-prep step (per `AGENTS.md`, AI agents do not run it unless asked or preparing an MR).

---

### 12B: Android DTOs, Retrofit API, Room Cache & Repository

**Goal:** Persist daily cards by date in Room (ready for offline browsing and Phase 14's cold-start notification deep links), validate soft-deleted media when online, and resolve `thumbnailMediaItemId`'s `hasThumbnails` cleanly.

* **Network DTOs (`core/network/dto/DailyCardDtos.kt`):**
    * `DailyCardResponseDto`: `id: Int`, `cardDate: String? = null`, `cardType: String`, `title: String`, `subtitle: String? = null`, `thumbnailMediaItemId: String? = null`, `payload: JsonObject`.
    * `DailyCardMediaItemDto`: `id: String`, `ratio: Float = 1f`, `durationMs: Long? = null`, `hasThumbnails: Boolean = false`, `isVideo: Boolean = false`, `width: Int = 0`, `height: Int = 0`, `usePanoramaViewer: Boolean = false`, `takenAtLocal: String? = null` (nullable because `cluster` omits it!).
    * `CardCollectionPayloadDto`: `mediaItems: List<DailyCardMediaItemDto> = emptyList()`, `personId: String? = null`, `personName: String? = null`.
    * `EstimatrRoundPreviewDto` / `EstimatrPayloadPreviewDto` (just enough for extracting `rounds[].mediaItem` IDs and `hasThumbnails` for validation & cover lookup; full round scoring lives in Phase 13).
    * `ValidateMediaRequestDto(val mediaItemIds: List<String>)`.
* **Retrofit API (`core/network/api/PhotosApiService.kt`):**
    * `@GET("api/daily-cards") suspend fun getDailyCards(@Query("date") date: String? = null): Response<List<DailyCardResponseDto>>`
    * `@Headers("Content-Type: application/json") @POST("api/daily-cards/validate-media") suspend fun validateDailyCardMedia(@Body request: ValidateMediaRequestDto): Response<List<String>>`
    * Extend `PhotosApiConvertersTest.kt` to confirm both JSON endpoints route through kotlinx-serialization after `Scalars` → `Proto`.
* **Room `daily_card` table (`AppDatabase.kt` v7 → v8):**
    * Add `DailyCardEntity` (`tableName = "daily_card"`):
        * `id: Int` (`@PrimaryKey`)
        * `cacheDate: String` (`cache_date`, indexed, `YYYY-MM-DD` local date bucket)
        * `serverCardDate: String?` (`server_card_date`, raw `cardDate` from server)
        * `cardType: String` (`card_type`)
        * `title: String`
        * `subtitle: String?`
        * `thumbnailMediaItemId: String?` (`thumbnail_media_item_id`)
        * `payloadJson: String` (`payload_json`, raw JSONB string preserved losslessly so Phase 13 `estimatr` rounds and Phase 14 cold-start lookups work without re-fetching)
        * `sortOrder: Int` (`sort_order`)
        * `fetchedAtMs: Long` (`fetched_at_ms`)
    * Add `DailyCardDao`:
        * `observeForDate(date: String): Flow<List<DailyCardEntity>>` (`ORDER BY sort_order ASC, id ASC`)
        * `getForDate(date: String): List<DailyCardEntity>`
        * `getById(id: Int): DailyCardEntity?` (powers `DailyViewerRoute(cardId)` & Phase 14 cold-start notification launches!)
        * `countForDate(date: String): Int`
        * `replaceForDate(date: String, cards: List<DailyCardEntity>)` (transaction: delete old rows for `date`, upsert new rows)
        * `deleteBefore(minDate: String)` (`WHERE cache_date < :minDate`)
        * `clearAll()`
    * Bump `AppDatabase.VERSION` from `7` to `8`, add explicit `MIGRATION_7_8` creating `daily_card` and `index_daily_card_cache_date`, and commit the exported Room schema `android/app/schemas/dev.ruurd.photos.core.database.AppDatabase/8.json`.
* **Domain models & pure helpers (`domain/model/DailyCardModels.kt`):**
    * `@Immutable enum class DailyCardType { ON_THIS_DAY, CLUSTER, PERSON_THROUGH_THE_YEARS, ESTIMATR, UNKNOWN }` (gracefully ignoring unknown future server types).
    * `@Immutable DailyCardSummary` (for carousel & Phase 14 notifications): `id`, `cardType`, `title`, `subtitle`, `thumbnailMediaItemId`, `thumbnailHasThumbnails: Boolean`, `thumbnailLocalContentUri: String?`, `thumbnailIsVideo: Boolean`, `itemCount: Int`.
    * `@Immutable DailyCardDetail`: full parsed collection items (`DailyCardMediaItem` incl. `takenAtLocal: String?`) + `personId`/`personName` + raw `payloadJson` fallback.
    * **Pure `hasThumbnails` & cover resolution helper:**
        1. Look up `thumbnailMediaItemId` in the card's embedded payload (`payload.mediaItems` for collection cards, `payload.rounds[].mediaItem` for `estimatr`).
        2. Fall back to Room via ONE batched `mediaRepository.getAllByCloudIds(thumbnailIds)` call for ALL cards' cover IDs (distinct, non-blank; `MediaRepositoryImpl` chunks by 500 like `CameraRepositoryImpl.getCameras` — do not call `mediaDao` directly and do not query per card). It also provides `localContentUri` for fast local `MediaStore` thumbnails on `SYNCED` copies; if multiple rows ever share a `cloudId`, prefer one with a non-null `localContentUri`.
        3. If still unknown, default `hasThumbnails = false` so `MediaImageRequests.previewModel(...)` uses `/api/photos/{id}/thumbnail?size=...` instead of risking a 404 on `/thumbnails/{id}/...avif`.
    * **Pure validation/filtering helper:**
        * Given active IDs from `POST /api/daily-cards/validate-media` (plus deleted IDs from `MediaRefreshCoordinator`):
            * Filter removed IDs out of `mediaItems` (and `rounds`).
            * If `thumbnailMediaItemId` was removed/binned, fall back to the first surviving payload item's ID (or `null` if none).
            * Drop cards whose filtered collection/rounds list is empty so users never tap into an empty story.
    * **Display ordering helper:** Sort `on_this_day` → `cluster` → `person_through_the_years` → `estimatr` (matching 12A's server sort and Phase 14's notification priority; keep one explicit helper shared by carousel and Phase 14).
    * **`DailyCardMediaItem.toRemoteMediaSeed(): RemoteMediaSeed`:** Convert `durationMs?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt()`, parse `takenAtLocal` (when present) into `yearMonth` / `sortTimestamp` or preserve slideshow order via `TimelineGroupingMode.FLAT`.
* **Repository & session cleanup (`domain/repository/DailyCardRepository.kt`, `data/repository/DailyCardRepositoryImpl.kt`, `di/AppContainer.kt`):**
    * Application-scoped lazy dependency in `AppContainer` — **do NOT add to `warmUp()`** (keep cold-start TTID untouched).
    * `todayCards: StateFlow<ImmutableList<DailyCardSummary>>` backed by a `MutableStateFlow<LocalDate>` (`todayDate`, updated in `ensureLoadedForDate()` so midnight rollover never leaves the flow stuck on yesterday) + `flatMapLatest { dailyCardDao.observeForDate(it) }` + `SingleFlightGroup` deduplication for network fetches (mirroring `MapRepositoryImpl` / `ExploreRepositoryImpl`).
    * `ensureLoadedForDate(date: LocalDate = LocalDate.now(), forceRefresh: Boolean = false)`:
        * Update `todayDate.value` when `date` advances, and prune expired cache rows (`deleteBefore(today)`) on `dispatchers.io` — gated behind `lastPrunedDate: LocalDate?` so only the first call per calendar day issues the DELETE (tab resumes otherwise open a 0-row Room write transaction each time; the gate still fires correctly across midnight since `today` changes). Reset `lastPrunedDate = null` in `clearInMemoryState()`. Keep it distinct from `lastFetchedDate`: a failing fetch must not re-trigger the prune on every resume.
        * Track `lastFetchedDate: LocalDate?` (in memory or DataStore) alongside Room row checks so Room can distinguish "never fetched today" from "fetched today and received `[]`" — avoiding re-hitting `/api/daily-cards` (and re-rolling `0.33` `person_through_the_years`) on every tab resume for users with zero eligible cards.
        * When `!forceRefresh` and either rows already exist in Room for `date` or `lastFetchedDate == date`: emit immediately and skip re-fetching `/api/daily-cards`.
        * When online and not yet fetched (or `forceRefresh == true`): call `GET /api/daily-cards?date=YYYY-MM-DD`, store in Room, record `lastFetchedDate = date` on success, and re-throw `CancellationException` before catching generic errors. Keep existing cached rows on transient network errors.
    * `validateTodayCardsIfOnline()`: collect distinct IDs across `mediaItems`, `rounds[].mediaItem`, and `thumbnailMediaItemId`; **skip the call entirely when the distinct list is empty** (no cached cards yet, or everything already validated) to avoid a pointless round trip; otherwise call `POST /api/daily-cards/validate-media`; update the excluded/invalidated ID set in memory (never clearing cards when offline or if validation fails).
    * `suspend fun getCardById(cardId: Int): DailyCardDetail?`: read directly from Room (`dailyCardDao.getById(cardId)`) **and apply the same excluded/invalidated ID set + cover fallback** as `todayCards`, so `DailyViewerRoute` works offline and on Phase 14 cold-start launches without resurrecting soft-deleted items that vanished from the carousel.
    * Run `getCardById`'s `payloadJson` parsing, Room cover fallback, and `toRemoteMediaSeed()` mapping inside `withContext(dispatchers.io)` / `dispatchers.default` (mirroring `RemoteMediaHydrator.hydrateSeeds`): it's suspend but called from `viewModelScope` (Main) by `DailyViewerRoute`, so large `estimatr` round payloads would otherwise parse on the caller's thread. The `todayCards` StateFlow needs no such wrap — Room is built with `setQueryCoroutineContext(Dispatchers.IO)` (`AppDatabase.kt`), so `observeForDate` emits on IO and the `map` runs there.
    * Subscribe to `MediaRefreshCoordinator.cloudItemsChanges`: immediately add `deleted` cloud IDs to the excluded set so binned items disappear from carousel thumbnails and story collections without waiting for network validation.
    * **Session cleanup (`DefaultAppContainer.clearSessionData()`):**
        * Guard `dailyCardRepository.clearInMemoryState()` with `if (dailyCardRepositoryLazy.isInitialized())`.
        * Unconditionally call `dailyCardDao.clearAll()` inside `withContext(dispatchers.io)` so cached user cards are wiped even if the user signs out before visiting the timeline.
* **Verification (12B):**
    * JVM unit tests: `DailyCardDtosTest` (all 4 card shapes, missing `takenAtLocal` on `cluster`, `estimatr` `rounds`, `durationMs: Long?`), `DailyCardModelsTest` (`hasThumbnails` resolution order, binned cover fallback, empty card filtering, ordering, `durationMs` clamping), `DailyCardRepositoryImplTest` (Room read/write, single-flight dedup, midnight rollover, empty-`[]` repeat suppression vs. `forceRefresh`, expired-date cleanup (prune runs at most once per day — no DELETE on same-day resumes), offline error retention, `validateMedia` filtering & failure tolerance, `getCardById` exclusion filtering, `MediaRefreshCoordinator` deletion pruning, `clearInMemoryState`), `PhotosApiConvertersTest` (JSON endpoints), and Room `7 → 8` migration test.

---

### 12C: Timeline Daily Cards Carousel

**Goal:** Render the Daily Cards horizontal carousel at the top of `TimelineScreen` above the first month header, keeping scroll-sync, top-pinning, and cold-start TTID rock solid.

* **Carousel composable (`features/timeline/components/DailyCardsCarousel.kt`):**
    * Full-bleed horizontal `LazyRow` (`contentPadding = PaddingValues(horizontal = 16.dp)`, `horizontalArrangement = Arrangement.spacedBy(10.dp)`) so the next card peeks in from the right (`Style_and_Layout.md §6.3`).
    * Card geometry: portrait aspect ratio (~`156.dp × 220.dp`, ~`2:3`–`3:4`), `PhotosRadii.Card` (`24.dp`), clipped thumbnail loaded via `MediaImageRequests.previewRequest(..., bypassPlatformThumbnail = false, heightPx = 720)` (or `480` — ladder-snapped to `[144, 240, 360, 480, 720, 1080, 1440]`; `previewRequest` attaches the Coil `Size`, never hand a bare `previewModel` to `AsyncImage` — see 12D).
        * Keep the card at a **fixed `220.dp` height regardless of image load state** (never let the decoded aspect ratio drive it): `JustifiedMediaGrid` reads `leadingContentHeightPx` in its body (`JustifiedMediaGrid.kt:203-210`, measured via `onSizeChanged` at `:640`), so any height shift recomposes the grid and re-offsets `TimelineScrubber` / pinch-anchor math.
        * `heightPx = 480` snaps the cloud URL to `480p.avif` and decodes ~2.25× fewer pixels than `720` (`MediaImageRequests.kt:108-120,144`; `LibavifDecoder.computeTargetDimensions` caps at the fetched file's height), which matters for CPU contention against timeline AVIFs right after launch (`LibavifDecoder.Factory(threads = 2)`, `PhotosImageLoader.kt:23`, up to 4 parallel decodes). But `480` upscales on xxhdpi (a `220.dp` card is 660 px at 3×) — keep `720` as the default unless `scripts/measure_startup.ps1` / `connectedBenchmarkAndroidTest` shows decode contention justifies the softness. If the carousel registers its decode via `onCacheKey` → `MemoryCacheKeyRegistry` (like `TimelineTile.kt:159`), the viewer's `placeholderMemoryCacheKey` (`ZoomablePhotoRequests.kt:57`) still seeds the slideshow's first frame while the 1440p preview finishes.
    * Overlays:
        * Bottom vertical dark gradient scrim (`Color.Transparent` → `Color.Black.copy(alpha = 0.72f)`).
        * Title in **Montserrat SemiBold**, 1-line subtitle in **Roboto** (`maxLines = 1, overflow = TextOverflow.Ellipsis`).
        * Subtle tonal placeholder (`Icons.Outlined.Image`) when `thumbnailMediaItemId == null` or image fails to load.
        * Optional subtle game badge (`Icons.Outlined.Explore` / controller icon) on `estimatr` cards matching `DailyCard.vue`.
        * **No `×` dismiss button** (intentional deviation from `DailyCard.vue` / current `Style_and_Layout.md §6.3` — update `Style_and_Layout.md §6.3` in the same PR to keep docs in sync!).
    * Key items by `card.id` (`key = { it.id }`). Ignore/suppress card taps while `isSelectionMode == true` so accidental taps never exit multi-selection.
    * Renders nothing (`leadingContent = null`) when the card list is empty or while offline with no cached cards — no empty gap or loading spinner above the timeline.
* **`TimelineViewModel` & `TimelineScreen` wiring (`features/timeline/TimelineViewModel.kt`, `TimelineScreen.kt`):**
    * Expose `dailyCards: StateFlow<ImmutableList<DailyCardSummary>>` separately from `uiState` (same pattern as `uploadStates` and `selection` so card loads/validation never re-run `CalculateTimelineLayoutUseCase`!).
    * Trigger `dailyCardRepository.ensureLoadedForDate()` from a one-shot `LaunchedEffect` in `TimelineScreen` that waits for the first frame (`withFrameNanos { }` — same pattern as the existing `reportFullyDrawn()` effect, `TimelineScreen.kt:65-70`), never from `TimelineViewModel.init` or `warmUp()`: the Room read, `deleteBefore(today)`, and OkHttp/NetworkMonitor work must not change Frame 1 or compete with initial composition (TTID = Frame 1, `android/AGENTS.md`). Never gate `reportFullyDrawn()` on it — keep it driven solely by `!uiState.isLoading && layout.rows.isNotEmpty()`.
    * When online after cached cards load (and on pull-to-refresh online), run `validateTodayCardsIfOnline()`. Wire `MainScreen.kt`'s `pullToRefreshState` (`onRefresh` / `MainViewModel.refreshTimeline`, lines 205–210) to also call `ensureLoadedForDate(forceRefresh = true)` and `validateTodayCardsIfOnline()` when refreshing the timeline online, without flashing away cached cards on error.
    * Pass the carousel into **`JustifiedMediaGrid(leadingContent = if (dailyCards.isNotEmpty()) { { DailyCardsCarousel(...) } } else null)`** — `JustifiedMediaGrid` already measures `leadingContentHeightPx`, sets `leadingItemCount = 1`, adjusts `TimelineScrubber` / `FloatingDatePillOverlay` offsets, and translates the whole `LazyColumn` smoothly during pull-to-refresh (note: `enablePullCascade` applies only to `layout.rows`, so the carousel moves cleanly as one block via `translationY`). Verify `TimelineScreen` passes `0.dp` horizontal `contentPadding` so the carousel stays truly full-bleed with its own `PaddingValues(horizontal = 16.dp)`. Keep the `leadingContent` lambda stable (`remember` it, or let `DailyCardsCarousel` collect `dailyCards` itself) so an unrelated `TimelineScreen` recomposition — e.g. `uploadStates` emissions during uploads — doesn't re-invoke the carousel's item content: the grid keys the slot (`key = "leading_content"`) but does not memoize the lambda (`JustifiedMediaGrid.kt:179, 636-644`), so a fresh lambda instance recomposes the leading item on every such recomposition.
* **Critical `MainScreen.kt` & `TimelineTopPinEffect.kt` fixes (must not miss!):**
    * **Fix `leadingItemCount` in `MainScreen.kt`:** `TimelinePendingScrollEffect` (`MainScreen.kt:591`) and `TimelineJumpScrollEffect` (`MainScreen.kt:669`) currently call `timelineListState.scrollToMediaIfNeeded(mediaId, layout)` with default `leadingItemCount = 0`. Pass `leadingItemCount = if (hasDailyCards) 1 else 0` to both so viewer dismiss scroll-sync and **Jump to Timeline** never land one row off! Read `hasDailyCards` via `rememberUpdatedState` in `TimelinePendingScrollEffect` (alongside `latestLayout`) so card arrival doesn't restart the `LaunchedEffect` and drop a queued scroll signal.
    * **Update `TimelineTopPinEffect.kt`:** Currently `topChanged` only compares `activeLayout.rows.firstOrNull()?.id != lastTopRowId`, so when `dailyCards` loads asynchronously after Frame 1 and flips `leadingContent` from `null` → non-null, `topRowId` does **not** change and `LazyColumn` key-anchoring on the first month header will push the carousel above the viewport. Pass `hasLeadingContent: Boolean` into `TimelineTopPinEffect`, include it in the `snapshotFlow` tuple, and pin back to index `0` once when `hasLeadingContent` flips `false → true` while `atTopBeforeUpdate && !listState.isScrollInProgress`.
* **Verification (12C):**
    * Verify `TimelineScreen` scroll position with `hasDailyCards == true` vs. `false` across viewer dismiss and **Jump to Timeline**.
    * On-device check of card geometry, peeking right card, gradient readability, Montserrat title, offline empty collapse, pull-to-refresh refresh, and selection-mode tap suppression.
    * Check cold-start TTID/TTFD with `scripts/measure_startup.ps1` (≥10 samples; ignore sub-50 ms deltas per `android/AGENTS.md`) and run `:benchmark:benchmarkAndCheck` for scroll/scrub regressions against `perf/baseline.json`. Adding `leadingContent` changes Frame 1 if cached cards load before Frame 1 (TTID measures Frame 1), so keep the carousel load lazy/non-blocking; if Frame 1 legitimately changes, re-record the baseline via `:benchmark:updatePerfBaseline`. If the hot timeline composables (`JustifiedMediaGrid`, `TimelineTopPinEffect`, `TimelineRows`, …) end up refactored *or renamed* this phase, also re-record `app/src/main/baseline-prof.txt` with `-PbaselineProfileRecording` — a stale profile reads as a false scrub `frameDurationCpuMs` regression. If `checkPerfRegression` fails, verify the failing metric is one you touched (timeline content changes can fail it without a code change).

---

### 12D: Full-Screen Daily Collection Viewer & End-to-End Verification

**Goal:** Implement `DailyViewerRoute(cardId)` with a story-style full-screen slideshow (`on_this_day`, `cluster`, `person_through_the_years`), inline `MediaInfoPanel` modal sheet, expandable `JustifiedMediaGrid` wired into `ViewerHost`, and a clean placeholder for `estimatr` until Phase 13.

* **Navigation & process-death safety (`NavRoutes.kt`, `AuthenticatedSession.kt`):**
    * Add `@Serializable data class DailyViewerRoute(val cardId: Int)`.
    * Add `ViewerSource.DailyCard(val cardId: Int)` to `ViewerSource` (encoded as `"daily:$cardId"`, decoded in `decodeViewerSource` with `.toIntOrNull()` validation so malformed strings return `null`). Route-reconstructible — persists across process death because `daily_card` is cached in Room!
    * `AppContainer.projectionSourceFor(ViewerSource.DailyCard)` returns `EmptyTimelineProjectionSource` (since `ViewerHost` supplies `projectionSourceOverride`, matching `Album` / `Person` / `Camera` / `Location`).
    * Extend `ViewerStackStateTest.kt` to cover `ViewerSource.DailyCard` round-trip and invalid inputs (`"daily:"`, `"daily:abc"`).
    * **Handling `estimatr` cards in Phase 12:** Tapping an `estimatr` card navigates to `DailyViewerRoute(cardId)`, which renders a clean tonal placeholder (`"Location Estimatr is coming soon"` + Back button) until Phase 13 replaces it with `LocationEstimatrScreen`.
* **ViewModel (`features/daily/DailyCollectionViewModel.kt`):**
    * Entry-scoped per `backStackEntry.id` (`"${userKey}_daily_$entryId"`).
    * Loads `dailyCardRepository.getCardById(cardId)` from Room (so Phase 14 notification cold-start launches work immediately without hitting `/api/daily-cards`). If missing/expired, expose a clean unavailable state with a Back action (never crash or spin indefinitely).
    * Owns a screen-owned `RemoteTimelineProjectionSource(groupingMode = TimelineGroupingMode.FLAT, linkLocalCopies = true, removeOnCloudDelete = true, scope = viewModelScope)`.
    * Hydrates surviving `mediaItems` via `projectionSource.hydrateAndSetSeeds(...)` (linking local `SYNCED` copies for fast thumbnails & playback, preserving slideshow order via `FLAT`).
    * Tracks slideshow state: `currentIndex`, `progress` (`0f..1f`), `isUserPaused`, `isPausedByHold`, `isPausedByScroll`, `isPausedByInfoSheet`, `isPausedByLifecycle`, `isPausedByViewerOverlay`, `isMuted` (default `true` matching `DailyCollectionViewer.vue`, with mute/unmute toggle). Effective `isRunning` = none of the pause flags are set and `items.isNotEmpty()`.
    * Keep `progress` **out of `uiState`**: a `Float` ticking at ~30ms inside the `StateFlow` would recompose everything reading `uiState` (slideshow photo, blurred backdrop, video surface, top bar) ~33×/s for the whole photo dwell. Mirror `ViewerVideoController.positionMsProvider` (`ViewerVideoController.kt:70`): expose `val progressProvider: () -> Float = { progressState }` backed by `mutableFloatStateOf` that the tick loop writes, and read it **only in the draw phase** of the segmented progress bars' `Canvas` (exact pattern of `VideoSeekBar`, `VideoControlsBar.kt:330`). `currentIndex` and the pause flags stay in `uiState` — they change rarely.
    * Preserves manual pause state cleanly when opening/closing the Info sheet (`isPausedByInfoSheet` is an independent flag, so dismissing the Info sheet resumes only if the slideshow was playing before Info opened!).
    * Reuses `CalculateTimelineLayoutUseCase` (`TimelineGroupingMode.FLAT`), `MediaSelectionController`, and `MediaSelectionUseCase` for the expandable grid below.
    * Subscribes to `MediaRefreshCoordinator.cloudItemsChanges` so soft-deleted items vanish from both slideshow and grid (clamping `currentIndex` safely if the active item is deleted!).
    * Fetches `MediaInfo` on demand when the Info button is tapped: `mediaDetailsRepository.get(cloudId)` + `localMediaInfoReader.read(localContentUri)` when the hydrated item has a local copy.
* **Story Slideshow & Expandable Grid UI (`features/daily/DailyCollectionScreen.kt`, `DailySlideshowSection.kt`):**
    * **Single-axis scrolling layout (critical Compose constraint):** Do **not** nest a vertically scrolling `JustifiedMediaGrid` (`LazyColumn`) inside a `verticalScroll` `Column`. Instead, wrap `JustifiedMediaGrid` in `BoxWithConstraints` and host the **full-viewport-height Story Slideshow** (`Modifier.height(maxHeight)`) as **`JustifiedMediaGrid`'s `leadingContent`**, followed immediately by the grid header (`title`, `subtitle`, `"N items"`) and the `FLAT` justified photo grid! *(Note: `JustifiedMediaGrid`'s `leadingContent` is `@Composable () -> Unit`, not `LazyItemScope.() -> Unit`, so `Modifier.fillParentMaxHeight()` won't compile inside it; explicit `maxHeight` from `BoxWithConstraints` also avoids `contentPadding` subtracting from the slideshow height.)* This gives smooth native scrolling, real recycling, working `TimelineScrubber`, `SelectionChrome`, `scrollToMediaIfNeeded`, and trivial scroll-pause detection (`firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset < pauseThresholdPx`).
    * **Use a plain `rememberLazyListState()` for this screen — not `rememberTimelineLazyListState()`:** that helper attaches `LazyLayoutCacheWindow(aheadFraction = 0.75f, behindFraction = 0.4f)` through the deprecated state constructor, whose strategy takes precedence over `LazyColumn`'s default window, so item 0 — the full-viewport slideshow (`TextureView` surface + `ExoPlayer` + blurred backdrop) — stays composed until ~1.4 viewports of scroll, i.e. it is retained in memory/GPU while the user browses grid rows. A daily collection is short (~2–30 items) and needs no oversized window: plain state disposes the slideshow once it scrolls out of the viewport, while `LazyColumn`'s default ahead window (10–50% of viewport, zero behind retention) keeps scrolling and scrubbing smooth. `TimelineScrubber`, `scrollToMediaIfNeeded`, `SelectionChrome`, and the `firstVisibleItemIndex`-based pause detection all work with a plain `LazyListState`. Trade-off: scrolling back up re-composes the slideshow (fast — Coil memory cache); video decoding is already covered by the pause flags, so this is purely about composition/memory retention, not playback.
    * **Canvas & system bars:** True `#000000` backdrop on the slideshow section, forcing light status/nav icons (`isAppearanceLightStatusBars = false`, `isAppearanceLightNavigationBars = false`) while on the slideshow and restoring in `DisposableEffect` on exit (matching `MediaViewerScreen`). Keep `WindowInsets.statusBarsIgnoringVisibility` for stable geometry when transitioning into `MediaViewerScreen`.
    * **Top story chrome (over top dark gradient scrim, `statusBarsPadding()`):**
        * Segmented progress bars across all items (completed = `1f`, active = live fraction, upcoming = `0f`).
        * Close (`×`) button, card title & subtitle, optional formatted `takenAtLocal` subline for the current item (when non-null — absent on `cluster`), **Info** (`Icons.Outlined.Info`) button, **Mute/Unmute** button (visible on video slides), and **Play/Pause** button.
    * **Media rendering & smooth playback:**
        * Photos: Coil preview via **`MediaImageRequests.previewRequest(..., heightPx = ...)`** (ladder-snapped to screen height `1080` / `1440`, keeping local `MediaStore` fallback for `SYNCED` copies) — never hand a bare `previewModel` result to `AsyncImage`: only `previewRequest` attaches the Coil `Size` (square `size(heightPx, heightPx)` for local `MediaStoreThumbnail`, height-only for cloud AVIF). Without it Coil 3 requests `Size.ORIGINAL`, and a `SYNCED` local photo (whose default `bypassPlatformThumbnail = true` skips `loadThumbnail` and decodes through the regular pipeline) lands in memory at **native resolution**. Ambient backdrop: a second request via `previewRequest(..., heightPx = 144)` (ladder floor) under `Modifier.blur` — cheap on `minSdk = 35`; keep the blur radius constant if you add slide transitions — crossfade the image layers' alpha, never animate the `RenderEffect` blur radius per frame. Preload the **next photo** with the *identical* `previewRequest(..., heightPx = <the height the slide renders at>)` so the memory-cache key hits (`ThumbnailKeyer` encodes size; cloud URLs encode the ladder height) instead of decoding twice — matching `ViewerPrefetchEffect`'s pattern, so slide advances don't flash black.
        * Videos: reuse **`rememberViewerVideoController`** / **`ViewerVideoController`** (`ExoPlayer`, `OkHttpDataSource` cookie auth, local-first + `480p` fallback, `ON_STOP` pause) with `PlayerSurface(SURFACE_TYPE_TEXTURE_VIEW)`, adding small targeted API extensions:
            * `setMuted(Boolean)` — isolated from shared `VideoPreferences` so slideshow mute never leaks into `MediaViewerScreen`.
            * Explicit `play()` / `resume()` (since `loadOrUpdateSource` returns early on identical `sourceKey` and `togglePlayPause()` is race-prone across multiple pause flags).
            * `onEnded` callback to advance to the next slide on `Player.STATE_ENDED` (do not loop).
            * **Muted audio-focus handling:** `ExoPlayer` currently sets `handleAudioFocus = true`, which would pause the user's background music/podcast even when `volume == 0f`. Keep audio focus disabled while muted and request it only when unmuted.
            * Keep `isChromeVisible = true` while a video slide is active (or drive video progress directly from `positionMsProvider`). Pause handling per flag: `isPausedByScroll` / `isPausedByHold` / `isPausedByInfoSheet` use `pause()` (keeps position and the 15–30 s `DefaultLoadControl` buffer warm for instant resume), but `isPausedByViewerOverlay` uses `stopAndClear()` instead — the full-screen `MediaViewerScreen` owns its own `ViewerVideoController`, so releasing the slideshow player's source frees its buffer memory and any held decoder (`stopAndClear` also zeroes position, so on return re-`loadOrUpdateSource` + `play()` restarts the current slide from 0 — acceptable for story slides, which auto-advance on `STATE_ENDED` anyway).
        * Timer: `5_000 ms` for photos; actual `player.duration` when available for videos (falling back to `item.durationMs ?: 10_000 ms`). Drive ticks cleanly (~30ms / `withFrameNanos`) inside a lifecycle-aware `LaunchedEffect` keyed on `currentIndex` and `isRunning`; each tick writes `progressState` (via the provider above), never emitting a new `uiState`. For single-item collections, hold at `100%` once complete instead of flashing/resetting every 5s.
    * **Gestures:**
        * Tap left zone (`~35%`) → previous slide (wrapping or clamping cleanly; `DailyCollectionViewer.vue` wraps).
        * Tap right zone (`~65%`) → next slide.
        * Long-press / hold → sets `isPausedByHold = true` until finger releases.
        * Bottom `"Scroll down for all photos"` chevron hint smoothly animates scroll to the collection grid (`listState.animateScrollToItem(1)`).
        * Exit via Close (`×`) button and system predictive back (avoid competing downward drag-to-dismiss on top of the `LazyColumn` scroll to the grid; if added later, gate it on overscroll at `index == 0 && offset == 0` via `NestedScrollConnection`).
* **Info button → `MediaInfoPanel` in `ModalBottomSheet`:**
    * Tapping **Info** sets `isPausedByInfoSheet = true`, triggers `viewModel.loadActiveItemInfo()`, and shows a Material 3 `ModalBottomSheet` (`shape = RoundedCornerShape(topStart = PhotosRadii.Sheet, topEnd = PhotosRadii.Sheet)`, `containerColor = Color.Transparent`, `tonalElevation = 0.dp`, `contentWindowInsets = { WindowInsets(0) }`, **`dragHandle = null`** because `MediaInfoPanel` draws its own rounded `Surface`, drag handle pill, and `navigationBarsPadding()`).
    * Wrap **`MediaInfoPanel`** in `Modifier.verticalScroll(rememberScrollState())` (it renders a plain `Column` with no internal scroll) and pass `details`, `localInfo`, `item`, `isOnline`, `isDetailsLoading`, `hasDetailsFailed`, `baseUrl`, and read-only edit flags (`canEditDateTime = false`, `canEditTimezone = false`, `canEditCaption = false`, `canEditLocation = false` — metadata editing lives in the full `MediaViewerScreen` opened from the collection grid below, avoiding duplicating the viewer's mutation coordinators).
    * Wire `onOpenAlbum`, `onOpenPerson`, `onOpenCamera`, and `onOpenMap` to dismiss the sheet and navigate to `AlbumDetailRoute`, `PersonDetailRoute`, `CameraDetailRoute`, or `MapRoute`.
    * On dismiss without navigation, clear `isPausedByInfoSheet = false` (resuming playback only if no other pause flag is active).
* **Expandable grid & `ViewerHost` wiring (`AuthenticatedSession.kt`):**
    * Wrap `composable<DailyViewerRoute>` in `ViewerHost` with `projectionSourceOverride = dailyCollectionViewModel.projectionSource`, `allowJumpToTimeline = true`, `hiddenMediaId`, `pendingScrollSignal`, `onOpenAlbum`, `onOpenPerson`, `onOpenCamera`, `onOpenMap`, `onFindSimilar`, and `onJumpToTimeline` — reusing all of `MediaViewerScreen`'s zoom, motion photo, editing, and hero-transition machinery.
    * Set `isPausedByViewerOverlay = viewerOpen` so opening a photo from the grid stops the slideshow video/timer in the background.
    * Pass `leadingItemCount = 1` to `scrollToMediaIfNeeded(...)` (the slideshow section occupies index `0`!).
    * **`BackHandler` precedence** (highest → lowest): Info `ModalBottomSheet` → `MediaViewerScreen` overlay → `SelectionChrome` selection → scroll back to slideshow / exit `DailyViewerRoute`.
* **Verification (12D & Phase 12 end-to-end):**
    * **JVM unit tests:**
        * `DailyCollectionViewModelTest`: Room lookup by `cardId`, missing/expired card state, slideshow next/prev/wrap, independent pause flags (especially Info open/close preserving manual pause), video end advance, `FLAT` hydration + `SYNCED` local-copy linking, and `MediaRefreshCoordinator` deletion clamping `currentIndex`.
        * `ViewerStackStateTest`: `ViewerSource.DailyCard` encode/decode round-trip and malformed string rejection.
        * Combined with 12B tests (`DailyCardDtosTest`, `DailyCardModelsTest`, `DailyCardRepositoryImplTest`, `PhotosApiConvertersTest`, Room `7 → 8` migration test).
    * **Quality gate (`android/`):** `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests, debug/release/benchmark builds).
    * **On-device verification matrix:**
        * Cross-device consistency: call `GET /api/daily-cards` on Web and Android (and verify DB `card_date` is stamped on claimed dateless cards so both devices show the exact same cards).
        * `TimelineScreen` carousel: renders `on_this_day`, `cluster`, `person_through_the_years`, and `estimatr` cards above the first month header with no `×` button, peeking next card, `24.dp` radius, Montserrat title, `hasThumbnails` fallback (no 404s on un-thumbnailed items), and clean collapse when offline with no cache.
        * Scroll/pin safety: viewer dismiss and **Jump to Timeline** land on the exact photo row both with and without cards (`leadingItemCount = 1` vs. `0`); carousel appearing after Frame 1 doesn't scroll offscreen.
        * Slideshow viewer: segmented progress bars, 5s photo timer, smooth muted video playback + mute toggle + auto-advance on end, tap left/right, hold to pause, Play/Pause button, `takenAtLocal` shown on `on_this_day`/`person_through_the_years` and omitted cleanly on `cluster`.
        * Info sheet: pauses timer & video, displays `MediaInfoPanel` (no duplicate drag handle), handles offline/loading/error cleanly, navigates to album/person/camera/map, and resumes on dismiss only if Info caused the pause.
        * Expandable grid: scrolling down auto-pauses and scrolling up resumes; `SelectionChrome` works; tapping a grid item opens `MediaViewerScreen` (`ViewerSource.DailyCard`) with hero transition, edits, and **Jump to Timeline**; soft-deleting an item removes it from both grid and slideshow.
        * `estimatr` card tap shows clean `"coming soon"` placeholder (ready for Phase 13).
        * Cold-start lookup & sign-out cleanup: `getCardById(cardId)` resolves straight from Room (ready for Phase 14 deep links); signing out clears `daily_card` table and in-memory state.
    * **Backend gates (from 12A):**
        * `server/`: `cargo fmt --all -- --check`, `cargo clippy --all-features`, `just test` (release profile), plus `./scripts/update_sqlx.ps1` before the MR (for modified `sqlx::query!` / `sqlx::query_as!` queries).
    * **Docs sync:** Update `Z_MOBILE_DOCS/Style_and_Layout.md §6.3` when removing the `×` dismiss button in 12C (and drop `*(Future / Defined Look)*` from the section heading).
