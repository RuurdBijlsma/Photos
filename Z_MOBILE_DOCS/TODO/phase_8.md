## Phase 8: Collections — People

*(Uploaded & processed server items only. People are created by the server's face clustering; Android never clusters faces or stores people in Room. Online-only reads and mutations use `GET /api/people`, `GET /api/people/{id}`, `PATCH /api/people/{id}`, `POST /api/people/{id}/merge`, and `POST /api/people/{id}/unmerge`.)*

* **Subphase map:**
    * **8A:** Shared protos, `/item` people enrichment, and `PersonStore` soft-delete counts.
    * **8B:** Android People DTOs, API, repository/cache, and invalidation hooks.
    * **8C:** Collections tab carousel, responsive Material 3 Expressive People overview, inline naming, and drag-to-merge.
    * **8D:** Person detail page, `ViewerSource.Person` wiring (already encoded), and person projection on the existing remote projection/hydration stack.
    * **8E:** Viewer info-panel People section, shared edit/merge dialogs, and cross-feature invalidation.

---

### 8A: Shared Proto (`common.proto`) & Backend People Contracts

* **Move People messages into `common.proto`:**
    * Move `PersonInfo`, `ListPeopleResponse`, and `FullPersonMediaResponse` from `server/crates/libs/common_types/proto/web.proto`
      (currently under `// --- Person`, around lines 60–73) into `server/crates/libs/common_types/proto/common.proto` with the
      same package, field numbers, and field names:
      * `PersonInfo`: `id = 1`, `optional name = 2`, `photo_count = 3`, `optional face_thumb_id = 4`,
        `repeated string face_cluster_ids = 5`.
      * `ListPeopleResponse`: `repeated PersonInfo people = 1`.
      * `FullPersonMediaResponse`: `PersonInfo person = 1`, `repeated SimpleTimelineItem items = 2`.
    * `common.proto` on the branch already holds `CameraInfo`, `ListCameraResponse`, and `FullCameraPhotosResponse` (moved out of
      `web.proto`), and `common_types/build.rs` already compiles `proto/common.proto`, `proto/mobile.proto`, and `proto/web.proto`
      with explicit `type_attribute` entries for `.api.PersonInfo`, `.api.ListPeopleResponse`, and `.api.FullPersonMediaResponse`
      (all `#[derive(serde::Serialize, serde::Deserialize)]`, with `.api` defaulting to `rename_all = "camelCase"`). Moving the
      People messages is therefore a pure proto relocation: no `build.rs` change is needed, and `web.proto` keeps its
      `import "common.proto";`. Android's `common.proto` already emits `dev.ruurd.photos.core.network.proto` with
      `java_multiple_files = true`, so no Android proto options or manual Java generation are needed.
    * Keep `web/src/proto/common.proto` and `android/app/src/main/proto/common.proto` byte-for-byte in sync with the server proto.
      `web/package.json`'s `proto:gen` runs `protoc` with `--ts_proto_out=./src/scripts/types/generated` over
      `src/proto/common.proto src/proto/web.proto` (generated `common.ts` and `web.ts` already exist). Run `npm run proto:gen` in
      `web/` and update every TypeScript import of the moved People messages from `generated/web` to `generated/common`:
      * `web/src/scripts/services/peopleService.ts` (`FullPersonMediaResponse`, `ListPeopleResponse`)
      * `web/src/scripts/stores/peopleStore.ts` (`FullPersonMediaResponse`, `PersonInfo`)
      * `web/src/vues/views/library/PeopleLibrary.vue` (`PersonInfo`)
      * `web/src/vues/components/rename-people/PersonNameDialog.vue` (`PersonInfo`)
      * `web/src/vues/components/rename-people/MergePersonDialog.vue` (`PersonInfo`)
      * Any API type barrel that re-exports them (keep hand-written request DTOs in `scripts/types/api/people.ts` unchanged).
      Commit the regenerated `common.ts` / `web.ts`. Since `web/**` changes, commit a fresh `web/tests/perf/results/*.json`
      result as required by `perf-gate.yml`.
    * Do not move unrelated web-only messages (`SearchResponse`, map/explore messages) as part of this phase; `CameraInfo` and
      its list/full responses are already in `common.proto`. Keep scope to People so Android's generated common types stay small.
* **Enrich `GET /api/photos/{cloudId}/item` with recognized people:**
    * Add `MediaItemPersonRef { id: String, name: Option<String>, face_thumb_id: Option<String> }` in
      `common_services/src/api/album/interfaces.rs` (alongside `MediaItemAlbumRef`) and add
      `pub people: Vec<MediaItemPersonRef>` to `MediaItemWithAlbums`. Because `MediaItemWithAlbums` has **no** rename rule, the
      JSON keys are snake_case: `media_item`, `albums`, `people` (each ref uses `id`, `name`, `face_thumb_id`).
    * In `common_services`, add `PersonStore::list_for_media_item(executor, user_id, media_item_id)` (or keep the logic in
      `PersonStore` and call it from `people/service.rs` / the handler) that returns each distinct person once:
      * Join `face_cluster fc` → `face f ON f.face_cluster_id = fc.id` → `visual_analysis va ON f.visual_analysis_id = va.id`
        → `person p ON p.id = fc.person_id`.
      * Filter `va.media_item_id = $3`, `p.user_id = $2`, `va.deleted = false`, and require the item itself belongs to the
        requesting user (`JOIN media_item mi ON mi.id = va.media_item_id AND mi.user_id = $2 AND mi.deleted = false`) so a
        collaborator viewing an unowned shared-album item never sees the owner's private people or cluster IDs.
      * Group by `p.id` (a person can appear through multiple clusters/faces in the same photo), select `p.id`, `p.name`,
        and `p.face_thumb_id`, and order deterministically for the mobile panel: named people first, case-insensitive by
        trimmed name, then unnamed people by `p.id` (or equivalently let the client apply the same stable ordering; the server
        order should already be deterministic).
    * Fetch people in `get_full_item_handler` **only after** verifying `item.user_id == user.id && !item.deleted` (avoiding
      unnecessary queries for unowned shared-album items or soft-deleted items), and include `people` in the JSON response.
      Soft-deleted items viewed in **Bin** (Phase 7A) therefore intentionally return `people: []` (matching `albums: []` and
      preventing links to a person page that excludes the deleted photo). Update the `MediaItemWithAlbums` struct literal in
      `server/crates/apps/api/src/routes/photos/handlers.rs` (and optionally `web/src/scripts/types/api/fullPhoto.ts` if web
      should type the new field). Do **not** add people to the `PUT /api/photos/{cloudId}/item` response.
    * The people list must include **both named and unnamed** recognized people: the viewer needs unnamed rows so the user can
      tap **"Unnamed"** to name them (see 8E). `face_thumb_id` remains optional; clients fall back to
      `GET /api/people/{id}/thumbnail`, which redirects to `/hosted/face-clusters/{clusterId}.webp` (using `face_thumb_id` if
      set, else the first `face_cluster`). That public thumbnail route is unauthenticated and cacheable for 300s, so **never**
      put private cluster IDs in it; cluster IDs are only used through the existing public hosted face-cluster URL.
* **Fix soft-deleted media in `PersonStore` counts:**
    * `PersonStore::list_by_user_id` and `PersonStore::find_by_id` currently left-join `visual_analysis` without filtering
      `deleted`, so `photo_count` and the list ordering count photos that `get_person_media_items` excludes. Also, aggregating
      `COUNT(DISTINCT ...)` and `array_agg(DISTINCT fc.id)` in the same join multiplies `fc.id` across every face row (sorting
      thousands of duplicate cluster IDs instead of a handful per person). Because `trg_media_item_soft_delete` in
      `20251105174807_triggers.sql` keeps `visual_analysis.deleted` in sync with `media_item.deleted` (for both soft-deletes
      and restores) and hard deletes cascade from `media_item` to `visual_analysis`, you can avoid joining `media_item` at all
      and split cluster IDs and photo counts into separate per-person aggregates:
      ```sql
      WITH cluster_ids AS (
          SELECT fc.person_id, array_agg(fc.id ORDER BY fc.id) AS face_cluster_ids
          FROM face_cluster fc
          WHERE fc.user_id = $1
          GROUP BY fc.person_id
      ),
      photo_counts AS (
          SELECT fc.person_id, COUNT(DISTINCT va.media_item_id)::INT AS photo_count
          FROM face_cluster fc
          JOIN face f ON f.face_cluster_id = fc.id
          JOIN visual_analysis va ON f.visual_analysis_id = va.id
              AND va.deleted = false AND va.user_id = $1
          WHERE fc.user_id = $1
          GROUP BY fc.person_id
      )
      SELECT
          p.id,
          p.name,
          p.face_thumb_id,
          COALESCE(pc.photo_count, 0) AS "photo_count!",
          COALESCE(ci.face_cluster_ids, '{}') AS "face_cluster_ids!"
      FROM person p
      LEFT JOIN cluster_ids ci ON ci.person_id = p.id
      LEFT JOIN photo_counts pc ON pc.person_id = p.id
      WHERE p.user_id = $1
      ORDER BY "photo_count!" DESC, p.id ASC
      ```
      (Apply the same split pattern scoped to `p.id = $1 AND p.user_id = $2` in `find_by_id`.) If you prefer joining
      `media_item` for defense-in-depth, join on `mi.id = va.media_item_id AND mi.deleted = false AND mi.user_id = p.user_id`
      — never `mi.media_item_id`.
    * Do not move non-deleted filters into `WHERE`: that would drop people with zero remaining photos and break cluster-only
      people created by `unmerge`. Verify a person whose only photo is soft-deleted still appears with `photo_count = 0`
      (matching web's `people` array membership) while `photo_count` is no longer inflated.
    * Keep `PersonStore::get_person_media_items` filtering `mi.user_id = $2 AND mi.deleted = false` and `DISTINCT ON (mi.id)`
      deduplication. It orders only by `sort_timestamp DESC`; Android performs the final
      `(yearMonth, sortTimestamp, id) DESC` sort client-side (8D).
* **Audit existing People endpoint semantics (no schema or router changes):**
    * `GET /api/people` (`ListPeopleResponse`, Protobuf), `GET /api/people/{id}` (`FullPersonMediaResponse`, Protobuf),
      `PATCH /api/people/{id}`, `POST /api/people/{id}/merge`, and `POST /api/people/{id}/unmerge` are already routed under
      `people_protected_router` and scoped to `ApiUser.id`; confirm every handler returns `AppError::NotFound` for another
      user's person ID and propagates 401 through the existing auth middleware. Also note
      `get_person_thumbnail_redirect_handler` currently falls back to `SELECT id FROM face_cluster WHERE person_id = $1` with
      `.fetch_one(&pool)` (no `ORDER BY id LIMIT 1`, and no explicit `RowNotFound` → `AppError::NotFound` mapping when a
      person is missing or has zero clusters); tighten that query while touching `people` handlers if desired.
    * `PATCH` uses `UpdateField<String>`: omitted fields stay unchanged, `"name": null` clears the name (so the person becomes
      **Unnamed**), `"name": "Ada"` sets it, and `"faceThumbId": "<clusterId>"` sets the cover. There is no server-side
      uniqueness check on names; duplicate-name merging is a client flow (8C/8E). The server also does not verify that
      `face_thumb_id` belongs to `person_id`/`user_id` (only FK existence in `face_cluster`), so Android must validate
      membership client-side (8B/8D). Blank strings are technically accepted by the server, so Android must validate and send
      `null` when clearing, never `""`.
    * `POST /api/people/{id}/merge` takes `{ "targetPersonId": "<id>" }` in camelCase. Path `{id}` is the **source/survivor**;
      target is deleted. The server moves all target clusters to source, deletes target, keeps `COALESCE(source.name, target.name)`
      and `COALESCE(source.face_thumb_id, target.face_thumb_id)`, and treats `source == target` as a no-op after checking the
      person exists. A photo containing faces from both people appears once in the survivor because item queries use
      `DISTINCT ON (mi.id)`; the survivor's `photo_count` is a union count, not necessarily `source + target`.
    * `POST /api/people/{id}/unmerge` splits **all** merged clusters on that person at once (matching web
      `PersonStore::unmerge` / `PersonView.vue`), not one selected cluster at a time. The kept cluster is the sorted-first
      cluster unless the current `face_thumb_id` is among the clusters, in which case that cluster stays on the original person
      and gets `face_thumb_id = keptClusterId`; every other cluster gets a new `nice_id(10)` person with `face_thumb_id` set to
      that cluster and no name. Original person keeps its name. If the person has `<= 1` cluster, the server no-ops; Android
      only shows the unmerge action when `faceClusterIds.size > 1`. Document this all-clusters behavior on the confirmation
      dialog and in code comments.
    * Regenerate `server/.sqlx/` only when the merged MR is prepared (`./scripts/update_sqlx.ps1`); no new migration is
      required for this phase.
* **Verification (8A):**
    * Server contract tests (unit or `test_integration`): `/api/photos/{cloudId}/item` includes distinct named and unnamed
      people refs, excludes other users' people, omits both people refs and private metadata for unowned shared-album items,
      and returns `people: []` for de-duplicated/zero-face photos; verify snake_case keys and optional `name`/`face_thumb_id`.
    * `PersonStore` tests: soft-deleted media is excluded from `list_by_user_id` and `find_by_id` counts while people with zero
      visible photos remain in the list; counts match `get_person_media_items().len()` for normal, merged, and unmerged people.
    * API tests: `PATCH` clear-to-null vs omit vs set name and cover, merge source/target name and cover precedence, self-merge
      no-op, unmerge keeps the current cover cluster (or sorted-first when null) and creates unnamed persons for the rest,
      and cross-user IDs return 404.
    * Run in `server/`: `cargo fmt --all -- --check`, `cargo clippy --all-features`, and the relevant `test_integration`
      people/photo tests (run the full suite release-profile when preparing the MR). In `web/`: `npm run proto:gen`,
      `npm run build`, `npm run lint`, and commit the regenerated proto/perf artifacts.

---

### 8B: Android People DTOs, API, Repository & Cache Invalidation

* **Networking and DTOs (`core/network/dto/PeopleDtos.kt`, `MediaItemDtos.kt`, `PhotosApiService.kt`):**
    * Generate People protobuf types from `common.proto` (`ListPeopleResponse`, `PersonInfo`, `FullPersonMediaResponse` in the
      existing `dev.ruurd.photos.core.network.proto` package); use them directly as Retrofit return types (matching
      `getAlbumMedia(): Response<FullAlbumMediaResponse>`), mapping into domain models in the repository.
    * `NetworkModule.photosApiConverterFactories()` already orders `ScalarsConverterFactory` → `ProtoConverterFactory` →
      kotlinx `Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = true }`; keep that order and verify
      protobuf People responses hit the proto converter while JSON PATCH/merge bodies hit kotlinx-serialization.
    * Add/update JSON DTOs:
      * `MediaItemPersonRefDto`: `id`, `name: String? = null`, `@SerialName("face_thumb_id") faceThumbId: String? = null`.
      * Extend `MediaItemWithAlbumsDto` (already hand-written with snake_case `media_item`/`albums`) with
        `val people: List<MediaItemPersonRefDto> = emptyList()` (snake_case body from hand-written `MediaItemWithAlbums`; keep
        `@SerialName` on `face_thumb_id` and do **not** apply a global camelCase rename rule).
      * Reuse the existing `PatchField<T>` in `core/network/dto/PatchField.kt` (`Ignore` / `SetNull` / `Value`). Add
        `UpdatePersonRequestDto(name: PatchField<String> = PatchField.Ignore, faceThumbId: PatchField<String> = PatchField.Ignore)`.
        The server expects camelCase (`name`, `faceThumbId`). `Ignore` must stay the default and the shared Json's
        `encodeDefaults = false` omits it, `PatchField.Value("Ada")` writes a string, and `PatchField.SetNull` writes `null`.
        Never send `""` for an unnamed person.
      * `MergePersonRequestDto(targetPersonId: String)` (camelCase; no default omission issues).
    * Add Retrofit endpoints to `PhotosApiService`:
      * `@GET("api/people") suspend fun listPeople(): Response<ListPeopleResponse>`
      * `@GET("api/people/{personId}") suspend fun getPersonMedia(@Path("personId") personId: String): Response<FullPersonMediaResponse>`
      * `@Headers("Content-Type: application/json") @PATCH("api/people/{personId}") suspend fun updatePerson(@Path("personId") personId: String, @Body request: UpdatePersonRequestDto): Response<Unit>`
      * `@Headers("Content-Type: application/json") @POST("api/people/{personId}/merge") suspend fun mergePerson(@Path("personId") personId: String, @Body request: MergePersonRequestDto): Response<Unit>`
      * `@POST("api/people/{personId}/unmerge") suspend fun unmergePerson(@Path("personId") personId: String): Response<Unit>`
    * `PATCH` is a JSON body endpoint; ensure the shared converter order (`Scalars` → `Proto` → `kotlinx-serialization`) still
      routes protobuf People responses through the proto converter and JSON requests/responses through kotlinx-serialization
      (extend `PhotosApiConvertersTest` if needed).
* **Domain models and repository (`domain/model/Person.kt`, `domain/model/MediaDetails.kt`, `domain/repository/PeopleRepository.kt`, `data/repository/PeopleRepositoryImpl.kt`):**
    * Domain models:
      * `@Immutable Person(id, name: String?, photoCount: Int, faceThumbId: String?, faceClusterIds: ImmutableList<String>)`
        with helpers `displayName` (`name?.trim()?.takeIf { it.isNotEmpty() }`), `isUnnamed`, and
        `mainClusterId = faceThumbId ?: faceClusterIds.firstOrNull()`.
      * `PersonMedia(person: Person, items: ImmutableList<SimpleTimelineItem>)` (or mapped DTO items retaining `id`,
        `isVideo`, `hasThumbnails`, `durationMs`, `ratio`, `sortTimestamp`, `timezoneOffsetMinutes`).
      * `PersonRef(id, name, faceThumbId)` for `/item` people; extend the existing `MediaDetails` (which currently has
        `albums: List<AlbumRef>` but no people) with `people: List<PersonRef> = emptyList()`, and extend
        `MediaInfoUiModel`/`mediaInfoUiModel(...)` with `people: List<MediaPersonUi>` (display name or `"Unnamed"` +
        `isUnnamed`, `id`, `faceThumbId`).
    * `PeopleRepository` interface + implementation, application-scoped and cleared on sign-out/session revocation:
      * `val people: StateFlow<ImmutableList<Person>>` (last successful list in memory; no Room schema this phase) and
        `val peopleLoadState: StateFlow<PeopleLoadState>` (`Idle`, `Loading`, `Refreshing`, `Loaded`, `Error(message)`).
      * `val personMedia: StateFlow<Map<String, PersonMedia>>` (recent detail responses cached in memory, capped tightly —
        e.g. `8–12` entries or ~`20k` total `SimpleTimelineItem`s across cached people, evicting oldest non-active entries
        first — since top people can each hold thousands of items and the overview/carousel only need `people` summaries).
      * `val invalidations: SharedFlow<PeopleInvalidation>` (or a revision counter) emitted after successful person
        name/cover/merge/unmerge operations.
      * `suspend fun refreshPeople(force: Boolean = true): Result<Unit>` → `GET /api/people`; coalesce concurrent calls with
        `SingleFlightGroup`/mutex so Collections, overview, dialogs, and detail do not stampede. On failure keep the existing
        cached list and expose an error without blanking the UI. `ensurePeopleLoaded()` fetches only when the cache is empty
        and no request is in flight.
      * `suspend fun refreshPersonMedia(personId: String, force: Boolean = false): Result<PersonMedia>` →
        `GET /api/people/{id}`; deduplicate in-flight requests per ID when `force == false`. When `force == true` (such as
        post-mutation refreshes), cancel/fence any pre-mutation in-flight load via a generation counter so a stale response can
        neither be awaited nor overwrite the refreshed cache. Update `personMedia[personId]` and also merge the
        returned `person` summary into the cached `people` list so overview/carousel counts/names stay consistent. A `404`
        removes the person from the list and detail cache and returns a typed not-found result; network errors keep the last
        cached data and return a retryable failure.
      * `fun observePersonMedia(personId: String): Flow<PersonMedia?>` or `personMedia.map { it[personId] }` for
        `PersonDetailViewModel` (which pushes the loaded items into its `RemoteTimelineProjectionSource`).
      * Mutations (all require connectivity; return a typed `Result` distinguishing HTTP/offline/cancelled so screens can keep
        dialogs open on failure and show retryable messages):
        * `suspend fun updatePersonName(personId, name: String?): Result<Unit>` → `PATCH` with
          `name = name?.trim()?.takeIf { it.isNotEmpty() }?.let(PatchField.Value) ?: PatchField.SetNull`. On success run
          `mediaDetailsRepository.clear()`, then emit invalidation, then force-refresh `GET /api/people/{id}` and
          `GET /api/people` (in parallel where possible; dedicated update returns 200 with empty body, so refetch is required
          to learn server-normalized state).
        * `suspend fun updatePersonCover(personId, clusterId: String): Result<Unit>` → `PATCH { faceThumbId: Value(clusterId) }`;
          validate `clusterId` is in the cached person's `faceClusterIds`, no-op if it is already the current cover; on success
          run `mediaDetailsRepository.clear()`, emit invalidation, then force-refresh.
        * `suspend fun mergePeople(sourcePersonId: String, targetPersonId: String): Result<Unit>` → `POST /api/people/{sourceId}/merge`
          with `MergePersonRequestDto(targetPersonId)`. Source survives; on success remove target from cached `people` and
          `personMedia`, run `mediaDetailsRepository.clear()`, emit invalidation, then force-refresh source detail and people
          list (target's active projection snapshot is retained in 8D/8E).
        * `suspend fun unmergePerson(personId: String): Result<Unit>` → `POST /api/people/{id}/unmerge`; on success run
          `mediaDetailsRepository.clear()`, emit invalidation, then force-refresh person detail (if still present) and people
          list. Newly created unnamed people arrive via `GET /api/people`; the kept person remains with the kept cluster.
      * Every successful mutation must follow the strict order **`mediaDetailsRepository.clear()` → emit `PeopleInvalidation`
        → force-refresh `people` / `personMedia`** so any collector reacting to the invalidation never hits a stale LRU entry
        before `clear()` runs. `MediaDetailsRepositoryImpl` backs `clear()` with a 64-entry `LruCache<String, MediaDetails>`
        plus `SingleFlightGroup` (`peek` is cache-only, `get` single-flights `GET /item`, `evict(cloudIds)` cancels in-flight
        fetches and removes entries, `clear()` calls `fetches.clear()` and `cache.evictAll()`). `evict(cloudIds)` is not
        enough for person mutations because we do not know every photo containing a person; clearing the small 64-item LRU
        is intentional and cheap. In `DefaultAppContainer.clearSessionData()`, keep the existing sequence
        (`timelineProjectionStore.stop()` → `withContext(dispatchers.io)` clearing `albumRepository`, `mediaRepository`,
        stores/caches, `mediaDetailsRepository.clear()`, file/share/motion caches → `timelineProjectionStore.reset()`) and
        add `peopleRepository.clearAll()` inside that same IO block alongside `mediaDetailsRepository.clear()`.
    * Extend `MediaItemWithAlbumsDto.toDomain` in `MediaDetailsRepositoryImpl.kt` (the hand-written mapping currently maps
      `mediaItem` and `albums` only) to map `people` into `PersonRef` preserving order, trimming blank names to `null`, and
      deduplicating by `id` defensively (keep the first occurrence). Attach the mapped list to `MediaDetails.people`. Do not
      cache failed `/item` responses (existing `fetch` already returns `null` without caching).
* **Application wiring (`di/AppContainer.kt`):**
    * Expose `val peopleRepository: PeopleRepository` as an app-scoped lazy dependency (constructed after `photosApiService`
      and `mediaDetailsRepository`, with `applicationScope` and `dispatchers`), alongside the existing `mediaDetailsRepository`,
      `albumRepository`, `gridScalePreferencesSource`, and `mediaRefreshCoordinator`.
    * Expose factories as needed: `peopleViewModelFactory()` for the session-scoped Collections/overview view model,
      `personDetailViewModelFactory(personId)` for entry-scoped detail, and inject `peopleRepository` into
      `mediaViewerViewModelFactory` (for viewer People actions/invalidation). `mediaViewerViewModelFactory` already computes
      `effectiveAllowJump = allowJumpToTimeline && source != Timeline && source != Bin`, builds the viewer with
      `timelineProjectionStore = projectionSourceOverride ?: projectionSourceFor(source)`, and passes
      `mainTimelineProjectionSource = timelineProjectionStore.takeIf { effectiveAllowJump }`; extend
      `projectionSourceFor(ViewerSource.Person)` in 8D rather than adding a parallel viewer path.
    * Keep `clearSessionData()` ordering safe: it calls `timelineProjectionStore.stop()` before `withContext(dispatchers.io)`
      and `timelineProjectionStore.reset()` after, clearing `peopleRepository` alongside `mediaDetailsRepository` inside the
      IO block; do not hold repository mutexes across network teardown or session teardown.
* **Verification (8B):**
    * JVM tests for `PeopleDtos`/`MediaDetailsRepositoryImpl`: `UpdatePersonRequestDto` omits untouched fields, serializes
      explicit `SetNull` as `"name":null`/`"faceThumbId":null`, `MergePersonRequestDto` uses `targetPersonId`; protobuf
      `ListPeopleResponse`/`FullPersonMediaResponse` mapping preserves optional names/covers and cluster IDs; `/item` people
      mapping handles missing/blank names, duplicates, and empty lists.
    * `PeopleRepositoryImplTest` (fake API + test dispatchers): refresh deduplicates concurrent requests, keeps cached list on
      failure, detail refresh merges summary back into list, 404 removes the person, mutation success refreshes sources and
      calls `mediaDetailsRepository.clear()`, merge removes target, update cover no-ops for missing/same cluster, and
      `clearAll()` cancels in-flight requests and empties state.
    * Run `./gradlew :app:testDebugUnitTest` and `./gradlew :app:lintDebug` while developing; finish with `./gradlew
      qualityCheck`.

---

### 8C: Collections Tab Carousel, Expressive People Overview & Drag-to-Merge

* **Navigation, state & Collections tab (`core/navigation/NavRoutes.kt`, `AuthenticatedSession.kt`, `MainScreen.kt`, `features/folders/CollectionsTabContent.kt`):**
    * Add `@Serializable data object PeopleRoute` and `@Serializable data class PersonDetailRoute(val personId: String)` to
      `core/navigation/NavRoutes.kt` (the route file lives in `core/navigation`, not `features/main`; `ViewerSource.Person` already
      exists there for 8D). Add routes in `AuthenticatedSession` in 8C/8D; `PeopleRoute` is pushed from Collections and opens a
      full-screen overview with a back arrow (standard `NavHost` transitions and predictive pop).
    * Add a session-scoped `PeopleViewModel` in `AuthenticatedSession` (`viewModel(key = "${userKey}_people", factory =
      container.peopleViewModelFactory())`) backed by `PeopleRepository`. Collect its `people`/`loadState` and pass
      `people`, `peopleLoading`, `onPersonClick`, `onViewAllPeopleClick`, and `onRefreshPeople` through `MainScreen` into
      `CollectionsTabContent`. Because `AuthenticatedSession` instantiates session ViewModels eagerly on mount, keep
      `PeopleViewModel.init` free of network calls and keep `peopleRepository` out of `AppContainer.warmUp()` so cold-start
      TTID/TTFD are unaffected. Do not put People networking into `MainViewModel` or `DeviceFoldersViewModel`.
    * Extend `CollectionsTabContent` (`features/folders/CollectionsTabContent.kt`, currently taking `folders`, `albums`,
      `isAutoBackupEnabled`, `baseUrl`, `isOnline`, folder/album callbacks, `onCreateAlbum`, `modifier`, `contentPadding`,
      `onAlbumCreated`, `onCreateAlbumError`) with optional People params defaulting to empty/loading-safe values so existing
      callers compile: `people: ImmutableList<Person> = persistentListOf()`, `peopleLoading: Boolean = false`,
      `isPeopleLoadingDelayed: Boolean = false` (or a small `PeopleCarouselState` holder), `onPersonClick: (String) -> Unit`,
      `onViewAllPeopleClick: () -> Unit`, `onRefreshPeople: () -> Unit`, plus the `baseUrl`/`isOnline` it already receives.
      `MainScreen` passes these only from the Collections destination; People state stays repository-backed.
    * Replace the `"People and pets"` placeholder (`item(key = "people_section")`, currently `SectionHeader(title = "People and pets")`
      + `PlaceholderSectionCard(icon = Icons.Outlined.Face, text = "People and pets will appear here in a later update.")`) with:
      * `SectionHeader(title = "People", actionLabel = if (people.isNotEmpty()) "View all" else null, onActionClick = onViewAllPeopleClick)`.
      * Non-empty: horizontal `LazyRow` (same `contentPadding = PaddingValues(horizontal = 16.dp)`, `spacedBy(8.dp)` as
        folders/albums, and the existing `CarouselCardWidth = 106.dp` / `CarouselCardHeight = 146.dp` constants) of
        `PersonCollectionCard`s aligned with `DeviceFolderCard`/`AlbumCollectionCard`. Card content:
        tonal rounded surface (`PhotosRadii.NestedCard = 16.dp`, mirroring `surfaceContainerHigh` carousel cards), circular person
        avatar (~72.dp) with subtle halo, centered name or italic `"Unnamed"`, and a small photo-count line (`"12 photos"`,
        singular-aware). Whole card click opens `PersonDetailRoute(person.id)` (even for unnamed people; only the **People
        overview** gives the unnamed label its own rename action).
      * Loading with empty cache: 4 skeleton cards of the same size with a circular placeholder and two short text bars (avoid
        layout jump); only show after ~150ms to avoid flicker. Keep an existing cached row visible while refreshing.
      * Empty/error: reuse `PlaceholderSectionCard` styling: empty success copy "People will appear here after faces are
        detected and clustered on the server."; no-cache error copy "Couldn't load people. Tap to retry." with `CloudOff` icon
        and clickable retry (`onRefreshPeople`). If offline with no cache, show "Connect to load people." with retry.
      * Trigger `onRefreshPeople()` lazily when the Collections destination becomes active (e.g. `LaunchedEffect` gated on
        `MainDestination.COLLECTIONS` and repository state; repository dedupes), and on app resume/pull if desired—do not poll.
    * Route all People avatar loads (carousel, overview, detail header, subcluster strip, dialogs, viewer info rows) through
      one shared Coil helper (alongside `MediaImageRequests`) that prefers direct cluster URL
      `"$baseUrl/hosted/face-clusters/$clusterId.webp"` when a `clusterId` exists (`faceThumbId ?: faceClusterIds.firstOrNull()`,
      falling back to `"$baseUrl/api/people/$personId/thumbnail"` only when no cluster ID is known — avoiding the
      `Redirect::temporary` round-trip and duplicate cache key), buckets pixel sizes to two shared tiers (`256×256` for avatars
      `<= 80dp`, `384×384` for the `104–128dp` detail header) so one WebP decode hits memory cache across every surface,
      sets `crossfade(false)` in scrolling lists/grids/carousels, and provides a local tonal fallback icon
      (`Icons.Outlined.Person` inside `CircleShape`). The URL changes when cover changes, so Coil does not show a stale cover.
* **Expressive People overview (`features/people/PeopleOverviewScreen.kt`, `PeopleViewModel.kt`, shared `PeopleComponents.kt`):**
    * **Visual direction:** Material 3 Expressive, not a web copy (intentional exception to the standard square-cover
      `CollectionOverviewComponents` pattern in `Style_and_Layout.md §6.8`): warm tonal group headers, large shape personalities,
      oversized circular avatars framed by soft themed halos, pill-shaped labels/counts, and a light, spacious grid. Use existing
      theme roles (`primaryContainer`, `secondaryContainer`, `tertiaryContainer`, `surfaceContainer*`, matching `on*` roles),
      existing `PhotosRadii` tokens (`Sheet = 30.dp`, `Dialog = 28.dp`, `Card = 24.dp`, `NestedCard = 16.dp`), Montserrat for
      headings/names and Roboto for supporting text. No hard-coded brand colors, no stock Google Photos styling, and no
      content that depends on a remote image loading successfully.
    * **Layout:**
      * Full-screen `Scaffold`/`Box` with back arrow top bar, large heading `"People"` and supporting line showing total count
        (`"${total} ${if (total == 1) "person" else "people"}"`); when people exist show a small drag hint under the heading:
        `"Press and hold a person, then drop onto another to merge."` (secondary `bodySmall` in `surfaceContainerHigh` pill).
      * Body: `PullToRefreshBox` wrapping a `LazyVerticalGrid`; use `BoxWithConstraints` to compute columns from available
        width:
        * `< 340.dp` → 2 columns, `< 600.dp` → **3 columns** (so Pixel 8 Pro-sized phones in portrait, ~448dp, get 3),
          `< 840.dp` → 5 columns, `>= 840.dp` → 6 columns. Landscape phones/tablets use the same width-driven rule.
        * Content padding: start/end 16.dp, top 8.dp, bottom `navigationBars + 24.dp`; `horizontalArrangement = spacedBy(10.dp)`,
          `verticalArrangement = spacedBy(12.dp)`. On tablets cap card height implicitly by column width; do not stretch cards
          into giant portrait posters.
      * **Section order must match web `PeopleLibrary.vue`:** named people first with **no "Named" header**, then the
        **"Unnamed"** section only if non-empty. Within each section sort `photoCount DESC` (tie-break by existing server order,
        then `id`; do not reorder unstable web-like counts differently). Compute this partitioned/sorted state once in
        `PeopleViewModel` (not in composable `remember`), and assign explicit `contentType` values (`"person_card"` and
        `"unnamed_header"`) in `LazyVerticalGrid`. Full-span header (`GridItemSpan(maxLineSpan)`) for Unnamed: title
        `"Unnamed"` + tonal count pill `"${count}"` + optional one-line hint `"Tap a name to name this person."`. Do not render
        an empty Named section or empty state header.
      * Initial loading (no cache): delayed-by-150ms centered `CircularProgressIndicator` + `"Loading people…"` or skeleton
        cards in the grid. Pull refresh with existing data keeps cards visible and shows the pull indicator. No-cache error:
        centered illustration icon (`CloudOff`/`Outline`), `"Couldn't load people"`, secondary reason (`"Connect to load
        people."` when offline), and `FilledTonalButton("Try again")`. Empty: centered people-search icon, `"No people yet"`,
        supporting copy "People appear here after faces are detected and clustered on your server." Never show an empty grid
        without explanation.
    * **Person grid card (`PersonGridCard`):**
      * Root `Surface` with `RoundedCornerShape(PhotosRadii.Card)`, height roughly 160–168dp at 3-column width (~132dp),
        tonal container chosen deterministically from `person.id.hashCode()` across a small set of Material role pairs
        (`primaryContainer`, `secondaryContainer`, `tertiaryContainer`, `primaryFixedDim`, `secondaryFixedDim`,
        `tertiaryFixedDim`); pair `*Container` with `on*Container` and `*FixedDim` with `on*Fixed` / `on*FixedVariant`
        (not `on*Container`), and verify dark-mode saturation/contrast on device (falling back to standard container roles if
        `*FixedDim` looks too bright in dark theme). Add one soft oversized
        decorative circle in `drawBehind` clipped to the card (low alpha) and a subtle 1dp inner border if needed for dark
        theme separation. No gradient over the face image.
      * Circular avatar 72–80dp centered near the top, with a 5–6dp outer halo ring (`colorScheme.surface`/container at
        alpha) and 2dp tonal border; `AsyncImage` `ContentScale.Crop`, `clip(CircleShape)`, loading/error fallback icon.
      * Name below avatar: centered `titleSmall`/`titleMedium` (semibold, max 2 lines, ellipsis); named people render plain
        text. Unnamed people render an **Unnamed name pill** (`Surface`, `CircleShape`, `tertiaryContainer`/`onTertiaryContainer`
        or `surfaceContainerHighest`, italic `"Unnamed"` + small `Edit` glyph 14dp) only for the name control. The pill is the
        only part of an unnamed card that opens the naming dialog; every other area (avatar/photo, background, count, top
        decorations) opens `PersonDetailRoute`. Named cards open detail from anywhere including the name text. Implement as
        separate hit-test layers (full-card open-detail clickable behind content, Unnamed pill as a sibling clickable above
        it) so the child click does not require fragile nested-clickable semantics.
      * Photo count: centered `labelMedium`/`bodySmall` `"N photos"` (singular `"1 photo"`, locale-formatted number) in
        `on*Container` at ~75% alpha; count is not a separate button.
      * Accessibility: card exposes `contentDescription = "${displayName}, ${photoCountText}"`, click label
        `"Open person"`; Unnamed pill has contentDescription `"Set name for unnamed person"`; add a custom accessibility
        action `"Merge with another person"` that opens the merge picker (same flow as dragging, without changing visual
        affordances) so merge is reachable via TalkBack. Long-press drag semantics do not replace the normal tap target;
        touch targets for the pill should be at least 48dp tall (use padding/minimumInteractiveComponentSize while keeping the
        compact pill visual).
* **Inline naming (`PersonNameDialog`, shared):**
    * Tapping the Unnamed pill on the overview opens the shared `PersonNameDialog(person = currentPerson)` (8E uses the same
      dialog for viewer/Person page). It is a Material 3 dialog/sheet with `PhotosRadii.Dialog = 28.dp`, 24dp padding,
      Montserrat title `"Edit person name"` (matching web), name `OutlinedTextField` with leading icon, clear (`X`) trailing
      button, and supporting text. Autocomplete
      is a `LazyColumn` dropdown/list of other **named** people from `peopleRepository.people`, excluding the current person,
      pre-sorted once per `people` emission with precomputed lowercase search keys (not re-sorted/lowercased per keystroke) and
      capped to the top ~`20–30` matches; each row shows a 36dp avatar (via the shared `256×256` Coil helper), name, and photo
      count, and selecting fills the field.
      If the people list is not loaded, call `ensurePeopleLoaded()` and show a small progress row inside the suggestions area;
      keep Save disabled until loaded successfully so duplicate-name detection is never skipped (clearing to blank cannot
      collide, though disabling Save until loaded keeps the state machine simple and consistent). Offline or load failure shows
      `"Couldn't load existing names"` with Retry and disables Save.
    * Initial field text = current `name ?: ""`; autofocus only after the dialog settles (keyboard does not cover actions; use
      `imePadding`/inset-aware dialog). Actions: `Cancel` text button and `Save` tonal/filled button; Save shows inline spinner
      while pending and blocks double-submit. Enter/Done submits when enabled.
    * Submit semantics (match web `PersonNameDialog.vue`):
      * `trimmed = draft.trim()`, `nextName = trimmed.ifEmpty { null }`, `currentName = person.name?.trim().orEmpty()`.
        If `(nextName ?: "") == currentName`, simply close with no network call. If blank and current was named, send `SetNull`
        to clear the name.
      * Collision check: find another named person in the loaded list whose `name.trim().lowercase()` equals
        `trimmed.lowercase()` (case-insensitive; use a locale-stable lowercase such as `lowercase(Locale.ROOT)`). Only when
        `trimmed` is non-empty.
      * No collision (or clearing): call `updatePersonName(person.id, nextName)`. On success close dialog; on failure keep it
        open, re-enable actions, and show `"Couldn't update person"` inline/snackbar. On success the overview refreshes via
        repository state (renamed person moves to Named section; counts/order unchanged).
      * Collision: first `PATCH` the current person with `{ name: trimmed }`. If that fails, stay in the name dialog (no merge
        prompt). If it succeeds, hide the name dialog and show `MergePersonDialog` with:
        * source (surviving) = `current` if `current.photoCount > existing.photoCount`, else `existing` (equal counts keep the
          existing person, matching web's strict `>`); target = the other one.
        * If the user confirms, call `mergePeople(source.id, target.id)` and refresh; if current was the target, the current
          person is deleted and an open `PersonDetailRoute(current.id)` must be replaced with `PersonDetailRoute(source.id)`
          (overview just refreshes). If the user cancels, close the merge dialog and leave both same-named people (the PATCH
        already succeeded, matching web); merge failure keeps the merge dialog open with a retryable error.
* **Drag-to-merge on the overview (`PeopleOverviewScreen` / `PeopleViewModel`):**
    * **Gesture & visual feedback:**
      * Host the long-press-drag detector (`detectDragGesturesAfterLongPress`) on the **container `Box` above
        `LazyVerticalGrid`**, hit-testing the starting card from the recorded root-bounds map (same pattern as
        `JustifiedMediaGrid`'s drag-select) rather than attaching `pointerInput(person.id)` to individual grid cards. Otherwise
        edge auto-scroll disposing the dragged card mid-scroll would cancel the active drag coroutine. Normal taps still open
        detail or the Unnamed pill as specified; the long-press timer uses `ViewConfiguration.longPressTimeoutMillis` (~500ms).
        On `onDragStart` emit `HapticFeedbackType.LongPress`; if offline or a mutation/dialog is already active, cancel the
        drag and show a short snackbar ("Connect to merge people." offline).
      * Do **not** reorder or remove the dragged card in the grid while dragging. Keep the original slot in place at
        `alpha = 0.35f` with a dashed `primary` outline; render a lifted ghost card in a root `Box` overlay above the
        `LazyVerticalGrid` (never inside the lazy grid) that tracks the pointer in root coordinates with a slight scale
        (`1.04f`), elevation/shadow, and translation so the card visibly lifts. This avoids Compose lazy-grid scroll-anchoring
        fighting live reorder/removal (see `android/AGENTS.md` lazy-grid gotcha).
      * Record each visible card's root bounds in a **plain mutable registry object** (like `TimelineTileBoundsRegistry`,
        **never** `mutableStateOf`) via `onGloballyPositioned`/`boundsInRoot`, pruning entries that leave composition. Drive
        the lifted ghost card's translation and scale strictly inside `Modifier.graphicsLayer { ... }` (draw/layout phase only)
        so 60–120 Hz pointer `MOVE` events never recompose `PeopleOverviewScreen` or `LazyVerticalGrid`. While dragging,
        disable user scroll (`userScrollEnabled = !isDragging`) and implement edge auto-scroll: when pointer is within 72dp of
        the grid viewport top/bottom, scroll the grid with `LazyGridState.scrollBy` at a speed proportional to edge proximity
        (frame loop, ~12–16dp/frame max), updating target hit-testing from the latest root bounds each frame.
      * Target hover: consider cards other than the dragged one whose bounds (expanded by ~8dp for forgiveness, with ~6dp
        hysteresis against the previous target to prevent flicker) contain the pointer or whose center is nearest within a
        24dp threshold. Only update `hoveredTargetId` state when the target ID actually changes (never on every move event).
        The hovered target animates to `scale = 1.03f` with a 2dp `primary` ring/tonal emphasis and switches the ghost to a
        "drop to merge" hint; emit a light haptic tick (`TextHandleMove`/segment tick) when the target changes. Exclude the
        dragged card and cards scrolled out of view. If the pointer leaves the screen or gesture is cancelled (back/cancel),
        settle the ghost and clear hover without a dialog.
      * On release over a valid target: clear drag visuals, re-enable scrolling, then decide:
        * Let `source = dropped-on card` (survives) and `target = dragged card` (deleted), matching web's comment and web
          `PeopleLibrary.vue` behavior. Never reverse this.
        * Both unnamed (neither `name?.trim()` non-empty): do **not** call merge yet. Store pending merge and open
          `NameMergedPersonDialog`: title `"Name merged person"`, description `"Give this person a name before merging these
          two groups."`, text field (initial blank, autofocus), confirm button `"Merge"` disabled while blank/saving, Cancel.
          On confirm: trim validation (`isNotEmpty`), sequentially `PATCH source` with `{ name: trimmed }`; only after that
          succeeds call `POST source/merge { targetPersonId: target.id }`. Track an explicit `hasNamedSourceForMerge: Boolean`
          (or compare `source.name?.trim() == trimmed`) so if the name PATCH succeeds and the merge fails, retrying only
          repeats `POST source/merge`. On name PATCH failure keep the dialog open and show `"Couldn't name this person"`; on
          merge failure keep it open with `"Couldn't merge people"`. On success dismiss and show a brief confirmation snackbar
          (e.g. `"Merged into ${trimmed}"`). This prompt intentionally has no duplicate-name autocomplete/cascade, matching
          web's generic prompt for the both-unnamed overview case.
        * At least one named: open shared `MergePersonDialog(source, target)` without mutating; confirm calls
          `mergePeople(source.id, target.id)`; cancel/close/back leaves data unchanged.
        * No target (dropped on empty space or same card): animate the ghost back/cancel and do nothing.
    * **`NameMergedPersonDialog` and `MergePersonDialog` (shared UI):**
      * `MergePersonDialog` uses `Dialog`/`AlertDialog` with `PhotosRadii.Dialog = 28.dp`, `surfaceContainerHigh` background,
        icon badge (Material equivalent such as `Icons.Outlined.GroupAdd` or `Icons.Outlined.MergeType` — web's
        `AccountMultiplePlus` is MDI-only), title `"Are these the same person?"`, subtitle `"They can be merged together"`.
        Preview: target avatar 64dp + arrow (`→`) + source avatar 72dp with photo counts, divider, `"MERGED"` uppercase label
        (letterSpacing ~0.05em), result avatar 96–104dp (use source cover if source has `faceThumbId`, else target cover if
        present, else source's cluster/fallback; matching server COALESCE), result name = trimmed source name, else trimmed
        target name, else italic `"Unnamed"`, and result count = `source.photoCount + target.photoCount` (preview only; note
        server dedupes overlapping photos). Buttons: `"No, keep separate"` (text) and `"Merge"` (filled tonal/primary) with
        spinner/disabled while pending; block outside/back dismissal while merging (`dismissOnBackPress/ClickOutside = !isMerging`).
        On failure keep dialog open, show inline error `"Couldn't merge people"` and retry. No navigation decisions live in
        the dialog; the caller's success callback handles route redirects/cleanup.
      * `NameMergedPersonDialog` uses the same dialog styling, single `OutlinedTextField(label = "Name", placeholder =
        "Unnamed")`, `imePadding`, supporting explanatory copy, confirm `"Merge"` disabled when `trim().isEmpty()` or busy.
    * **Overview ViewModel state:** expose people list/sections (named/unnamed computed in a testable function), loading/error
      state, `pendingMerge`/`nameMergePending`, `isMutating`, and one-shot messages/snackbars. Coalesce refresh/mutation
      calls; while a mutation is running, ignore new drag starts or dialog confirms. On success repository state updates
      sections and counts; remove stale target selection/pending state. If a person disappears between drag start and drop
      (refresh), abort with no-op and snackbar `"That person is no longer available."`.
* **Verification (8C):**
    * JVM unit tests for pure overview logic: named/unnamed partitioning and ordering (`photoCount DESC` + tie-break), no
      Named header / Unnamed header count, empty sections omitted, column count breakpoints (including 448dp → 3), target
      hit-testing/hysteresis and drop cancel behavior, merge source/target direction (dropped-on survives; dragged deleted),
      both-unnamed sequential PATCH→merge and failure short-circuit (no merge after failed PATCH), name validation/trim/clear,
      collision detection case-insensitivity and survivor selection (strict `>` tie keeps existing), and duplicate-name
      cancel leaving both people.
    * UI/state tests where Compose test harness is available; otherwise cover state reducers thoroughly and verify gestures on
      device.
    * On-device matrix:
        * Pixel 8 Pro portrait (448dp): People overview shows 3 columns, avatars/names/counts legible, Unnamed pills hit only
          the pill for naming while avatar/background/named names open detail. Verify tablet portrait/landscape (5/6 columns)
          and phone landscape, font scaling (130–200%), and dark/light themes.
        * Inline-name an unnamed person, clear a named person to Unnamed, type an existing name and confirm/cancel the cascade
          merge prompt; verify section movement and counts.
        * Long-press then drag with `adb shell input motionevent` (hold >500ms, not `input swipe`): drop on named card,
          drop on unnamed card, both-unnamed name prompt, drop on empty/self cancel, edge auto-scroll, rotation during drag
          cancels cleanly, and TalkBack custom merge action. Verify failed PATCH keeps dialog open and does not merge; failed
          merge can retry without repeating the name PATCH.
        * Offline: cached list remains (if loaded), mutations/drag show offline feedback, no-cache state offers retry; pull
          refresh and retry recover.
    * Run `./gradlew qualityCheck` after the UI lands.

---

### 8D: Person Detail Page, `ViewerSource.Person` Wiring & Person Projection on the Remote Stack

* **Branch primitives already present (verify and wire, do not rebuild):**
    * `ViewerSource.Person(val personId: String)` already exists in `core/navigation/NavRoutes.kt`; `ViewerSource.encode()` emits
      `"person:$personId"` and `decodeViewerSource()` maps the `person:` prefix back to `ViewerSource.Person`. `ViewerStackState.Saver`
      saves `(entryId, latestMediaId, source.encode())` triples and drops session-only `Search`/`Map`/`Explore` entries on restore;
      restored entries set `animateOnAppear = false` and drop rect/corners. Extend the unit tests to lock this round trip instead of
      adding new encode/decode branches.
    * `ViewerHost` and `SessionMediaViewer` already accept `projectionSourceOverride` and `allowJumpToTimeline`; `SessionMediaViewer`
      computes `effectiveAllowJump = allowJumpToTimeline && source != ViewerSource.Timeline && source != ViewerSource.Bin`, and
      `DefaultAppContainer.mediaViewerViewModelFactory` resolves `timelineProjectionStore = projectionSourceOverride ?:
      projectionSourceFor(source)`, passing `mainTimelineProjectionSource = timelineProjectionStore.takeIf { effectiveAllowJump }` so
      "Jump to timeline" still works by ID lookup for a person viewer. `projectionSourceFor` currently maps `ViewerSource.Person`
      (with Camera/Bin/Location/Search/Map/Explore) to `EmptyTimelineProjectionSource`; replace only the Person branch.
    * `RemoteTimelineProjectionSource(mediaRepository, mediaRefreshCoordinator, scope, dispatchers, groupingMode, linkLocalCopies,
      removeOnCloudDelete, hydrator)` already exists as the screen-owned remote projection source (initial `Loading`; `ensureStarted()`
      in `init` observes `mediaRefreshCoordinator.cloudItemsChanges` deletions/upserts and `redirectedMediaIds`; exposes `setLoading()`,
      `setItems()`, `hydrateAndSet(items)`, `hydrateAndSetSeeds(seeds)` with epoch guards and final dedupe + `BY_MONTH` sorting through
      `RemoteMediaHydrator.sortByMonth`). It has no production call sites yet and its observer job is tied to the `scope` passed in
      (it does not stop on subscriber loss), so use it deliberately rather than adding a second projection engine.
    * `RemoteMediaHydrator` already maps `SimpleTimelineItem.toRemoteMediaSeed()`, hydrates Room rows via chunked
      `mediaRepository.getAllByCloudIds`, picks the canonical duplicate deterministically (prefers `SYNCED`, then a local content URI,
      then lowest id), links local copies, falls back to `id = "cloud_${cloudId}"` `CLOUD_ONLY` projections, computes `yearMonth` with
      the shared `domain.model.computeYearMonth(sortTimestamp, timezoneOffsetMinutes)` helper, and sorts with `BY_MONTH_COMPARATOR`
      (`yearMonth`, `sortTimestamp`, `id` DESC). Do not duplicate that helper or sort order in Person code.
* **Person detail data, route wiring & projection (`PersonDetailViewModel.kt`, `PersonDetailScreen.kt`):**
    * Route/view-model wiring in `AuthenticatedSession`:
      * `composable<PersonDetailRoute> { backStackEntry -> ... }` reads `personId = backStackEntry.toRoute<PersonDetailRoute>().personId`,
        obtains an entry-scoped `PersonDetailViewModel` keyed `"${userKey}_person_$personId"` via
        `container.personDetailViewModelFactory(personId)` (do not use the session-scoped overview view model for detail
        network state).
      * Wrap the screen in the existing `ViewerHost` (same pattern as `AlbumDetailRoute`/`DeviceFolderDetailRoute`) so its viewer can
        suspend/push/pop, and pass `entryId`, `isTopEntry = entryId == currentTopEntryId`, `viewerLaunch = viewerStack[entryId]`,
        `hiddenMediaId = hiddenMediaByEntry[entryId]`, `pendingScrollSignal = pendingScrollSignalFor(entryId)`,
        `projectionSourceOverride = personDetailViewModel.projectionSource`, and the other existing `ViewerHost` callbacks.
        `ViewerHost` invokes its content with `(isViewerOpen, hiddenMediaId, pendingScrollSignal)`; the screen still needs
        `isTopEntry = entryId == currentTopEntryId`, session-level `isTopEntryViewerOpen` (`currentTopEntryId != null &&
        currentTopEntryId in viewerStack`, matching `AuthenticatedSession.kt:576`), and `skipStatusBarRestoreOnDispose`
        mirroring `AlbumDetailScreen`'s guard (only include `PersonDetailRoute` in `AlbumDetailScreen`'s
        `skipStatusBarRestoreOnDispose` check if `PersonDetailScreen` actually uses dark-hero status bars rather than standard
        tonal surface bars) so a restored suspended viewer's system bars are not clobbered on dispose.
      * `onOpenAlbum`/`onOpenNewAlbum` from the viewer reuse `openAlbumFromViewer(entryId, albumId, ...)`; `onAlbumAdded` uses
        `offerAlbumAdded`; `onJumpToTimeline = ::jumpToTimeline`; `onOpenPerson = { targetId -> openPersonFromViewer(entryId,
        targetId) }` (8E).
      * `onMediaClick = { mediaId, sourceRect, sourceCorners -> openViewer(entryId, mediaId, sourceRect, sourceCorners,
        ViewerSource.Person(personId)) }` so hero open/close bounds attach to the Person grid.
      * `onUndoAvailable = ::offerUndo` and pass shared `albumPickerState`/`albumPickerActions` through `ViewerHost` so
        "Add to" continues to work from a person viewer.
    * **Person projection ownership (reuse `RemoteTimelineProjectionSource` + `RemoteMediaHydrator`):**
      * Expose `val projectionSource: TimelineProjectionSource` from `PersonDetailViewModel`, created with the existing
        `RemoteTimelineProjectionSource(mediaRepository, mediaRefreshCoordinator, scope = viewModelScope, dispatchers = dispatchers,
        groupingMode = TimelineGroupingMode.BY_MONTH, linkLocalCopies = true, removeOnCloudDelete = true)`. Because its scope is the
        entry's `viewModelScope`, its coordinator observers stop when the detail entry is cleared; pass it into this entry's
        `ViewerHost` as `projectionSourceOverride`, which forwards it through `SessionMediaViewer` to
        `mediaViewerViewModelFactory` so `ViewerSource.Person(personId)` uses the same instance.
      * Update `DefaultAppContainer.projectionSourceFor(ViewerSource.Person)` from `EmptyTimelineProjectionSource` to a real source
        construction as a fallback for any viewer created without the entry override (e.g. a restored/detached Person viewer). Prefer
        a thin `stateIn(WhileSubscribed(5_000))` adapter that maps `peopleRepository.observePersonMedia(personId)` through
        `RemoteMediaHydrator` — mapping `null` (not cached yet) to `TimelineProjectionState.Loading` (never `Loaded(emptyList())`)
        and triggering `refreshPersonMedia(personId)` if the cache is empty when started (so it does not leak a
        `RemoteTimelineProjectionSource` observer in `applicationScope`), or add a stop/close hook to
        `RemoteTimelineProjectionSource` before using it with application scope. Do not leave the Person branch on
        `EmptyTimelineProjectionSource`.
      * On init, observe `peopleRepository.observePersonMedia(personId)` and ensure a fresh load:
        * If cached media exists, render it immediately from `hydrateAndSet(items)` and silently refresh
          (`refreshPersonMedia(personId, force = true)` when online; on failure keep cached items and surface non-fatal
          offline/snackbar feedback). Short-circuit no-op silent refreshes (`newMedia == cachedMedia` — same `person` and
          `items`) so re-opening a cached top person doesn't trigger redundant chunked Room queries, sorting, and layout work.
        * If no cache, show loading header/state and call `refreshPersonMedia(personId, force = true)`; on 404 show a
          non-retryable `"Person not found"` state with Back to People (and remove stale cached entry); on network error show
          retry.
      * Push each loaded item list into the source with `projectionSource.hydrateAndSet(items)` (or `hydrateAndSetSeeds` after mapping
        to `RemoteMediaSeed`), keeping stale results from overwriting newer ones (hydrate epoch + ViewModel request generation). Do not
        call `setLoading()`/`setItems(emptyList())` during a refresh that already has items; retain the last successful projection
        while a refresh or deletion-triggering merge is in flight so swipe/drag/rotation never snaps to empty. On a 404/first-load
        failure without cached items, clear the source to `Loaded(emptyList())`/not-found so stale items never show. If the active
        person is deleted as a merge target while a viewer in this entry is open, ignore `null` emissions from
        `observePersonMedia(personId)` once `projectionSource` already holds `Loaded` items so the open viewer keeps its last
        snapshot until the entry/viewer is closed; new viewers opened from the survivor use the survivor ID.
      * All person items belong to the current user, so `unownedMediaIds` stays empty. Hydration links local copies through Room rows
        (usable local `id`/`localContentUri` when present, else `cloud_${cloudId}` `CLOUD_ONLY`) so delete/share/backup use the same
        IDs as album/folder screens. `PersonStore::get_person_media_items` only orders by `sort_timestamp DESC`; the hydrator's
        `BY_MONTH` sort `(yearMonth, sortTimestamp, id) DESC` is required before `CalculateTimelineLayoutUseCase` so cross-timezone
        boundary photos never create duplicate `"header_$yearMonth"` keys. Person detail always uses `TimelineGroupingMode.BY_MONTH`
        (no flat/album sort toggles).
      * `MediaViewerViewModel` already tolerates `Loading` → `Loaded`: ensure restoration with `animateOnAppear = false` resolves the
        initial media ID/`initialIndex` from the sorted projection and does not trip `isActiveItemMissing` while
        `isProjectionLoading` is true; if the requested ID truly disappeared from the final projection, preserve existing
        missing-item behavior.
    * **`PersonDetailViewModel` inputs & state:**
      * Mirror `AlbumDetailViewModel`/`DeviceFolderDetailViewModel` constructor wiring: `personId`, `peopleRepository`,
        `mediaRepository`, `mediaRefreshCoordinator`, `calculateTimelineLayoutUseCase`, `uploadQueueStore`, `dispatchers`,
        `selectionUseCase: MediaSelectionUseCase?`, `imageRevisions`, `isOnlineFlow`, `currentUserIdFlow`, `serverUrlFlow`,
        `initialWidthPx`/`initialDensity`, and `gridScalePreferencesSource = InMemoryGridScalePreferencesSource()`. Expose
        `val selection = MediaSelectionController()` and `imageRevisions` (mirroring `AlbumDetailViewModel`).
      * Viewport/layout recomputation combines `viewport` (`onViewportChanged(widthPx, density)`) with the grid-scale flow
        `gridScalePreferencesSource.preferences.map { it.gridScale(GridScaleViewer.PERSON) }.distinctUntilChanged()` exactly like
        `AlbumDetailViewModel` builds `viewportWithGridScale`; run `calculateTimelineLayoutUseCase(...)` downstream through
        `.mapLatest { ... }` with `debounceAfterFirst` (so overlapping refreshes or pinch steps cancel superseded layout
        passes) and retain the previous layout while refreshing. Add `GridScaleViewer.PERSON("grid_scale_person",
        TimelineGridScale.JUSTIFIED_SMALL)` to `domain/model/TimelineGridScale.kt` (persisted by `GridScalePreferencesStore`, which
        iterates `GridScaleViewer.entries`), with `previewGridScale()`/`commitGridScale()` methods calling
        `gridScalePreferencesSource.previewGridScale`/`commitGridScale` like `AlbumDetailViewModel`; if the team prefers no new
        preference key, pin the person grid to the existing justified default without pinch handlers instead of silently borrowing
        another viewer's scale.
      * Selection actions mirror `AlbumDetailViewModel`: `startSelection`, `extendSelectionTo`, `toggleSelection`, `selectAll`,
        `clearSelection`, `selectionSummary = selectionSummaryOf(layout, selectedIds, unownedIds = emptySet())`,
        `shareSelection()` uses `selectionUseCase?.shareProjections(selectedProjections)` (projection-backed path for remote
        collections whose items may be absent from Room; same pattern as `AlbumDetailViewModel`), `backUpSelection()`, and
        `deleteSelection(mode)`.
      * Expose `uiState`: person header summary (name, photoCount, faceThumbId, faceClusterIds), `layout`/items, loading/error
        flags, `isRefreshing`, `isUpdatingName/Cover/Unmerging`, `personMissing`, selection state (or delegate to existing selection
        controller), one-shot messages/refresh events.
      * Screen callbacks: `refresh()` (pull-to-refresh force=true), `updateCover(clusterId)` (validate cluster exists, no-op
        if current, call `peopleRepository.updatePersonCover`; success updates header via refreshed person; failure shows
        `"Couldn't update main photo"`; disable further cover taps while pending), `updateName(name)` via shared name dialog,
        `unmerge()` (only when `faceClusterIds.size > 1`; call repository; success emits `onUnmerged` to navigate to People
        overview), and `consumeNavigationEvent()` so navigation happens once across recomposition.
    * **Responsive Person detail UI (`PersonDetailScreen.kt`, `PersonHeader.kt`):**
      * Reuse `JustifiedMediaGrid` (`rememberTimelineLazyListState()`), `SelectionChrome`, `MediaSelectionController`, and
        the `DeviceFolderDetailScreen`/`AlbumDetailScreen` pattern. Pass the person header as `JustifiedMediaGrid(leadingContent = {
        PersonHeader(...) }, gridScale = layout.gridScale, onGridScaleChange = viewModel::previewGridScale,
        onGridScaleCommit = viewModel::commitGridScale, isOnline = isOnline, selection = selectionState, isSelectionMode =
        isSelectionMode, ...)`: the grid derives `leadingItemCount = if (leadingContent != null) 1 else 0` internally (there is no
        `leadingItemCount` parameter on `JustifiedMediaGrid`), and `onViewportChanged = viewModel::onViewportChanged` drives layout.
        Supply fixed top overlay padding (`statusBarHeight + barHeight + 4.dp`, bottom `navBarBottom +
        if (isSelectionMode) SelectionBottomSheetPeekHeight else 0.dp`), `topBarHeight`, `topBarVisible = !isSelectionMode`,
        `hiddenMediaId`, and `emptyContent` so long-press selection never shifts tiles and the header scrolls with the grid. Keep
        `hiddenMediaId` wired for the viewer's hero transition.
      * Pending scroll: mirror `DeviceFolderDetailScreen` with `LaunchedEffect(pendingScrollSignal, uiState.isLoading)` returning while
        loading, collecting `pendingScrollSignal.requests`, calling `listState.scrollToMediaIfNeeded(mediaId, latestLayout,
        leadingItemCount = PERSON_DETAIL_LEADING_ITEM_COUNT)` (`PERSON_DETAIL_LEADING_ITEM_COUNT = 1`, matching the one leading
        `leadingContent` item) and `pendingScrollSignal.clear()` even when the item is not found (e.g. deleted while viewing), so
        stale signals never linger. If a person source viewer is suspended and popped, its active item restores scroll/visibility
        just like album/device-folder routes.
      * Top chrome: overlay back `IconButton` + scroll-aware/tonal top bar or standard `TopAppBar` that hides/reveals with grid
        scroll (mirroring `FolderDetailTopBar`/`AlbumDetailScreen` status-bar scrim + restore guard); in selection mode render
        `SelectionChrome(selection = selectionState, summary = viewModel::selectionSummary, snackbarHostState = snackbarHostState,
        snackbarScope = coroutineScope, albumPickerState = albumPickerState, albumPickerActions = albumPickerActions, onShare =
        viewModel::shareSelection, onBackUp = viewModel::backUpSelection, onDelete = viewModel::deleteSelection, isOnline = isOnline,
        onUndoAvailable = onUndoAvailable, onSelectAll = viewModel::selectAll, onClear = viewModel::clearSelection, onOpenAlbum =
        onOpenAlbum, onAlbumCreated = onAlbumCreated)` and `BackHandler(enabled = isSelectionMode) { viewModel.clearSelection() }`.
        Tapping a tile opens the viewer at that exact item; long-press enters selection exactly like timeline/album.
      * **Header composition (all states):**
        * Compact phone (`< 600.dp`): horizontal hero block with 104dp circular avatar on the left (tonal halo, `AsyncImage`
          crop, fallback icon) and a weighted copy column on the right: name row (`headlineSmall`/`titleLarge`, Montserrat
          semibold, max 2–3 lines with ellipsis/`overflow-wrap`-like wrapping; Unnamed in italic `onSurfaceVariant` using a
          tertiary clickable text/pill), pencil icon button (`FilledTonalIconButton`/`IconButton` with tonal container,
          contentDescription `"Edit name"`/`"Set name"`) always visible for any person. Tapping the **Unnamed** name text
          opens the shared `PersonNameDialog`; the pencil opens the same dialog for named or unnamed people. Named name text
          itself is not a rename trigger (pencil is), matching web. Below the name: `"N photos"` (plural-aware, `bodyMedium`
          onSurfaceVariant); if `faceClusterIds.size > 1`, a `"Main photo"` label row and horizontally scrollable subcluster
          avatar strip. At `>= 600.dp` (tablet/landscape), enlarge avatar to 120–128dp and title to `headlineMedium`, keeping
          the same controls; ensure header max width/centering feels intentional rather than stretched edge-to-edge.
        * Subcluster strip (only when `faceClusterIds.size > 1`): `LazyRow` with `key = { it }` of 44–48dp circular avatars
          (loaded through the shared `256×256` Coil helper with `crossfade(false)`), spacing 8dp, each wrapped in a 48dp touch
          target — so heavily merged people (20–40+ clusters) don't compose and decode offscreen avatars up front. The current
          cover: highlight the cluster matching `currentClusterId = faceThumbId ?: faceClusterIds.firstOrNull()` (when
          `faceThumbId` is null the server falls back to the first cluster) with a 2dp primary ring and no click indication,
          disabled click, contentDescription `"Current main photo"`.
          Other clusters are clickable with contentDescription `"Use as main photo"`; tap sends `PATCH { faceThumbId:
          clusterId }`, optimistically shows a small spinner/disabled strip until completion, then refreshes header and
          overview; offline shows `"Connect to change the main photo."` and does not PATCH. Long-press tooltip optional but
          content descriptions mandatory.
        * Unmerge action: alongside/under the strip when `faceClusterIds.size > 1`, a tonal `FilledTonalButton` with a
          Material icon equivalent (e.g. `Icons.Outlined.CallSplit` or `Icons.Outlined.GroupRemove` — web's
          `AccountMultipleRemove` is MDI-only) and label `"Separate"` (or icon button + visible label; ensure discoverability and
          48dp target). Tapping opens confirmation `AlertDialog` (28dp dialog radius): title `"Separate merged people?"`,
          body `"This will split this person into separate groups."`, warning/supporting line explaining that all other face
          groups become new unnamed people while this person keeps the main group/name, cancel `"Cancel"`, confirm
          `"Separate"` (tertiary/error emphasis, spinner/disabled while in flight, non-dismissible while pending). On success
          navigate to `PeopleRoute` with replace semantics (pop the current `PersonDetailRoute` entry; if a `PeopleRoute` is
          immediately underneath, pop to it, otherwise push `PeopleRoute` on top of the previous entry; if a viewer in this
          entry is closed/cleared along the way clear its entry store). On failure keep dialog/screen and show
          `"Couldn't separate people"` for retry. Never offer per-cluster unmerge; document the all-clusters limitation in
          the dialog copy and code.
        * Name/edit flows use the shared `PersonNameDialog` and collision `MergePersonDialog` logic from 8C. When the current
          person is deleted as the merge target (existing matched person has `>=` its photo count), replace
          `PersonDetailRoute(currentId)` with `PersonDetailRoute(survivorId)` so Back never returns to a dead person; when
          the current person survives, just refresh header/photo grid and show a confirmation snackbar. Rename success updates
          the title/People list immediately via repository state and updates any inline/overlay accessibility labels; clearing
          a name turns the title into the Unnamed clickable style.
      * **Grid/empty/loading/error states:** Initial loading shows the header skeleton/avatar placeholder + grid progress;
        existing cached data remains visible during refresh. Empty (loaded, zero items) shows the header (still editable) and
        centered `ImageSearch`/`Photo` icon + `"No photos found"` in the grid body; initial error shows retry; 404/missing shows
        a dedicated centered state with Back. Pull-to-refresh wraps the grid (same as timeline/album) and calls force refresh.
        Offline with cached data renders normally (mutations disabled/feedback); offline without cache shows retry.
        Content padding accounts for status bar/top bar and bottom navigation-inset; selection mode adds
        `SelectionBottomSheetPeekHeight` bottom padding.
      * UI performance: header images load via Coil with stable URLs and no giant bitmap decoding beyond needed size; grid
        uses `JustifiedMediaGrid`'s existing image requests and image revision map; do not recompute layout on every
        recomposition (derive from items/width/density keys).
* **Verification (8D):**
    * JVM tests for `PersonDetailViewModel`/projection: client sort `(yearMonth, sortTimestamp, id) DESC` including cross-timezone
      month-boundary entries (no duplicate month keys), hydration picks the canonical Room local row when available and falls
      back to `cloud_${cloudId}` `CLOUD_ONLY`, empty list vs missing person/404/network error states, cover selection
      no-op/validation/offline, unmerge hidden when `<=1` cluster, success emits navigation once, failure preserves state, and
      grid-scale preview/commit (`GridScaleViewer.PERSON` or pinned default) persists independently per viewer.
    * Projection tests on the existing stack: `RemoteTimelineProjectionSource` with `groupingMode = BY_MONTH` +
      `hydrateAndSet(items)` from `FullPersonMediaResponse.items` emits `Loading` → sorted `Loaded`, dedupes, keeps last items
      during in-flight refresh/deletion, drops items removed via `mediaRefreshCoordinator.cloudItemsChanges`, updates redirects/
      local-copy upserts, and stops observing when its `viewModelScope` is cleared. Keep/extend `decodeViewerSource` unit tests for
      `ViewerSource.Person("abc")` ↔ `"person:abc"` and malformed strings, and verify `ViewerStackState.Saver` restore of a Person
      viewer (same entry/mediaId/source, `animateOnAppear = false`, session-only sources dropped).
    * UI/state tests (or pure reducer tests) for header unnamed-vs-named tap rules, pencil always opening rename, collision
      redirect behavior, selection mode padding/back precedence, and pending-scroll signal clearing even when the ID is
      missing.
    * On-device: open Person detail from People overview and Collections carousel; verify hero open from a tile to
      `ViewerSource.Person` and drag-dismiss back to the same tile (or `onPreSyncScroll` after scrolling away); swipe pages
      only through that person's photos in date order; rotate/process-death while on Person detail/viewer restores exact
      active item without fade replay. Verify subcluster cover tap updates header/overview/viewer avatar, unnamed/named
      rename + duplicate-name merge redirect, unmerge confirmation creates multiple unnamed people and lands on People
      overview, empty person state, selection share/delete/bin chrome, offline cached browsing, pinch/grid scale if added, and
      tablet/phone layouts at large font scale/light/dark themes. Run `./gradlew qualityCheck`.

---

### 8E: Viewer Info-Panel People Section, Shared Edit Dialogs & Cross-Feature Invalidation

* **Viewer data & section (`MediaDetails.kt`, `MediaInfoUiModel.kt`, `MediaInfoPanel.kt`, `MediaViewerScreen.kt`, `MediaViewerPager.kt`):**
    * Extend `MediaDetails` with `people: List<PersonRef>` (mapped from `/item` in 8B) and `MediaInfoUiModel` with
      `people: List<MediaPersonUi>` where each row has `id`, `displayName = name?.trim()?.takeIf { it.isNotEmpty() } ?:
      "Unnamed"`, `faceThumbId`, and `isUnnamed = rawName.isNullOrBlank()`. Keep `mediaInfoUiModel` formatting pure/testable and
      preserve server order (named first case-insensitive, then unnamed by id). The current `MediaInfoUiModel` has
      `albums: List<AlbumRef>` but no people; extend `mediaInfoUiModel(details, localInfo, item, isOnline, isDetailsLoading,
      hasDetailsFailed)` to derive `people` from `details?.people` (already computed by the panel's `remember(details, localInfo,
      item, isOnline, isDetailsLoading, hasDetailsFailed)`), and emit an empty list when `details` is null/loading/failed.
    * In `MediaInfoPanel` (current signature: `details`, `localInfo`, `item`, `modifier`, `isOnline = true`,
      `isDetailsLoading = false`, `hasDetailsFailed = false`, `canEditDateTime = false`, `canEditTimezone = false`,
      `onEditDateTime = {}`, `canEditCaption = false`, `onEditCaption = {}`, `baseUrl = ""`, `onOpenAlbum = {}`) add
      `onOpenPerson: (personId: String) -> Unit = {}`, `onEditPersonName: (personId: String) -> Unit = {}`, and
      `onMergePerson: (personId: String) -> Unit = {}`. Render a `People` section (using the existing `MediaInfoSectionTitle`
      style) **after Albums and before Location**, only when `model.people.isNotEmpty()` (soft-deleted items in Bin
      intentionally return `people: []`, so the section stays hidden there). Because `InlineMediaInfoPanelLayout` measures
      `MediaInfoPanel` with `Constraints.Infinity` height, consider collapsing very large group photos (e.g. > ~12 faces)
      behind a `"Show all N"` toggle so swiping onto a crowd shot doesn't eagerly compose dozens of rows and avatar requests.
      Do not reserve an empty section or placeholder when nobody is recognized. Rows are rounded `Surface`/row containers
      (nested-card corner or expressive pill);
      the panel's existing vertical spacing (16dp) and horizontal 20dp padding stay unchanged. Keep content height stable during
      merge by refreshing the whole list atomically.
    * **Person row (`MediaPersonPreviewRow`, new composable in `MediaInfoSections.kt`, sharing the row rhythm of
      `MediaAlbumPreviewRow`):** 42–44dp circular avatar (`AsyncImage` from
      `"$baseUrl/hosted/face-clusters/$faceThumbId.webp"` if `faceThumbId != null`, else
      `"$baseUrl/api/people/$personId/thumbnail"`; fallback `Person` icon on tonal circle), name/Unnamed label with weight
      1f, and a trailing merge icon button (Material equivalent such as `Icons.Outlined.GroupAdd` or
      `Icons.Outlined.MergeType` — web's `AccountMultiplePlus` is MDI-only, 48dp touch target,
      contentDescription `"Merge ${displayName} with another person"`). Taps:
        * Avatar/photo, named name text, row background/count area → `onOpenPerson(person.id)`.
        * **Only** the italic `"Unnamed"` label on an unnamed row → `onEditPersonName(person.id)`. Make it a visually tappable
          tertiary pill/text + tiny edit glyph with a 48dp-high interactive hit region, laid out as a sibling inside the `Row`
          between the avatar and trailing spacer/merge icon (not overlaid across the row) so its touch target never overlaps
          the avatar or merge icon and the rest of the row still opens the person page. Named rows have no name-edit tap in
          the viewer (they open detail; rename lives on the person page, matching the agreed tap rules); the trailing merge
          action (`onMergePerson(person.id)`) is available for all rows.
        * Row content must not leak into the gesture-dismiss area of the info panel; rows remain inside the panel's existing
          scroll/drag mechanism, and merge icon taps do not trigger viewer drag/tap-to-hide-chrome.
* **Viewer plumbing & actions (`MediaViewerScreen`, `MediaViewerPager`, `MediaViewerViewModel`, `AuthenticatedSession`):**
    * Thread `onOpenPerson: (personId: String) -> Unit` from `AuthenticatedSession`'s `ViewerHost`/`SessionMediaViewer` →
      `MediaViewerScreen` (add beside its existing `onOpenAlbum` param) → `MediaViewerPager` (all three composable layers:
      `MediaViewerPager`, its page content, and `InlineMediaInfoPanelLayout`, same path `onOpenAlbum` takes) → `MediaInfoPanel`.
      Also pass viewer-local callbacks `onEditPersonName`/`onMergePerson` (or a shared People edit controller exposed by
      `MediaViewerViewModel`) through the same chain. In `AuthenticatedSession`, implement `openPersonFromViewer(sourceEntryId,
      personId)` mirroring `openAlbumFromViewer`:
        * Only act when `navController.currentBackStackEntry?.id == sourceEntryId`.
        * Same-route guard: if the top entry is already `PersonDetailRoute` with the same `personId`, remove
          `hiddenMediaByEntry[sourceEntryId]`, clear `pendingScrollSignals[sourceEntryId]`, `viewerStack.remove(sourceEntryId)`,
          and `sessionHolder.clearViewerStore(sourceEntryId)` (dismiss the viewer) instead of pushing a duplicate.
        * Otherwise remove `hiddenMediaByEntry[sourceEntryId]`, call `viewerStack.suspendForPush(sourceEntryId)` (keeping the
          viewer suspended in its entry; `animateOnAppear = false` on return), and `navController.navigate(PersonDetailRoute(personId))`.
          Tapping a different person from a viewer opened from a Person page pushes the next Person page; popping returns to
          the suspended viewer at exact `activeMediaId`. The same flow from a Timeline/Album/Folder viewer pushes Person
          detail over the suspended viewer. While a Person page is untracked as a viewer-capable route it must still be in
          the per-entry prune logic via the shared `ViewerHost` setup (8D).
    * Inject `peopleRepository` into `MediaViewerViewModel` (or pass a narrow `PeopleActions` object from `AppContainer`) so
      the viewer can ensure people are loaded and perform name/merge mutations while keeping `MediaViewerScreen` declarative.
      Expose `peopleListState` (or collect repository state in the screen via ViewModel) and methods returning result objects
      for: `ensurePeopleLoaded`, `updatePersonName`, `mergePeople`, and `nameAndMerge` (both-unnamed flow), all delegating to
      `PeopleRepository` so cache-clearing/invalidation is centralized.
    * `onOpenPerson` is passed from session; viewer-scoped people handling lives in a dedicated `ViewerPeopleCoordinator`
      following the existing `ViewerCaptionCoordinator`/`ViewerDateTimeCoordinator` pattern (constructed in
      `MediaViewerViewModel` with `viewModelScope`, `appScope`, `uiState`, `peopleRepository`, `mediaDetailsRepository`, and
      an image/details invalidator), delegating name/collision/merge dialog state and mutations to the shared
      `PeopleEditController` below so state is not duplicated across coordinators. Keep dialog state savable where practical
      (person IDs / dialog mode), and clear it when the viewer is dismissed, the active media item changes, or
      `onDismissFinished` runs (so rotation/restoration cannot apply a person edit to the wrong photo). Never leave pending
      dialog state across an active item switch.
    * Keep the existing info panel refresh/paging behavior; the People section is data-driven from `uiState.detailsById`,
      so it appears automatically when `/item` details arrive for each active page and hides while details are loading/failed.
* **Viewer naming, merge picker & both-unnamed flow (shared coordinator/dialogs):**
    * Extract one shared `PeopleEditController`/state holder (and composable dialog host) wrapped by `PeopleViewModel`,
      `PersonDetailViewModel`, and `ViewerPeopleCoordinator` so the three entry points cannot drift or duplicate dialog state.
      It owns dialog state and performs sequential operations through `PeopleRepository`;
      screens only supply presentation flags (`isOnline`) and handle navigation results (`Merged(sourceId, targetId)`,
      `Renamed(personId)`, `NameCleared(personId)`, `Unmerged`).
    * Unnamed row tap in viewer:
        * Ensure People list is loaded (`ensurePeopleLoaded()`). If the cache is empty and offline, keep the dialog open with
          offline copy, disabled Save, and Retry. Resolve the full `Person` for `personId` from `peopleRepository.people` (or
          force refresh once if missing) so `photoCount`, `faceClusterIds`, and suggestions are available; show a small loading
          state inside the dialog until resolved. Then open the same `PersonNameDialog` as 8C with full duplicate-name
          detection/cascade logic. If Save returns a plain rename, close; if it requests a merge, show shared
          `MergePersonDialog` with the computed source (larger count; tie keeps existing) and target; confirm calls
          `mergePeople`, cancel leaves both same-named people as in web.
        * Viewer-specific results: on successful rename/clear/merge, the repository's invalidation (below) refreshes active
          `/item`, so the row updates/removes or turns named immediately. If the current person became the merge target and a
          Person page/viewer is underneath, follow 8C/8D redirect rules for that screen; the viewer itself stays on its item
          and simply reloads people.
    * Merge control on a viewer row:
        * Tapping the trailing merge icon opens a searchable `MergePersonPickerSheet` (`ModalBottomSheet`, `PhotosRadii.Sheet =
          30.dp`, or width-capped dialog in landscape/tablet) titled `"Merge with…"`, excluding the current person. Pre-derive
          the `"In this photo"` and `"All people"` groups (named alphabetically case-insensitive, then unnamed by count/id,
          deduped by person ID) along with lowercase search keys once per open/emission rather than inside item lambdas, and
          render in a `LazyColumn` with explicit `key` and `contentType`. Search filters case-insensitively by display name
          (Unnamed matches `"unnamed"`); rows show avatar (shared `256×256` Coil helper), name/Unnamed, photo count, and
          radio-free tap-to-choose semantics. When the picker opens, `ensurePeopleLoaded()` runs; show loading rows/error with
          retry. Selecting a target immediately closes the picker and hands off to the shared merge flow:
          * Both source (tapped row, **survives**) and target (picked person, deleted) unnamed: open `NameMergedPersonDialog`
            (same copy/validation as 8C) and on confirm perform `PATCH source name` then `POST source/merge { target }`
            (stop on PATCH failure; retry only merge after name succeeds).
          * Otherwise open `MergePersonDialog(source = tapped row person, target = picked person)`, confirm runs merge, cancel
            leaves both untouched. Note the direction explicitly in labels/preview so the tapped row is clearly the survivor;
            this mirrors web's `POST /api/people/{source}/merge`.
        * Empty/only-one-person states: disable the merge icon when there is no other person (or after list load shows one
          person) with contentDescription still explaining; if the list has no candidates, show a short snackbar
          `"There's no one else to merge with yet."` rather than an empty sheet. Offline: disable merge/name mutations and
          show `"Connect to merge people."` on tap (or disabled state with helper copy).
    * Merge dialog copy/preview/buttons are the shared `MergePersonDialog` from 8C; keep the preview result cover rule
      (source cover → target cover → source fallback) and source/target photo counts. In the viewer, after success keep the
      info panel scrolled at the current offset if possible (merging may remove a row); the active item remains open and
      details reload atomically.
* **Cross-feature invalidation & consistency:**
    * Single source of truth: all person mutations go through `PeopleRepository`. On successful `PATCH name`, `PATCH
      faceThumbId`, `merge`, or `unmerge`, it:
        1. Clears `/item` cache with `mediaDetailsRepository.clear()` (existing LRU+SingleFlight clear; cancels in-flight
           fetches so a pre-mutation response cannot repopulate stale people). `evict(cloudIds)` remains available for
           item-scoped changes but is insufficient here.
        2. Emits `PeopleInvalidation` (person ID/revision) from `invalidations`.
        3. Refreshes affected `GET /api/people/{id}` and `GET /api/people` (for merge, survivor detail + list; for unmerge,
           list + kept person; for rename/cover, person + list) so People overview, Collections carousel, Person detail, and
           viewer dialogs all update from shared repository state.
    * `MediaViewerViewModel` collects `peopleRepository.invalidations` for its lifetime:
        * For each actual mutation, call a new `ViewerMetadataLoader.invalidatePeopleDetails()` mirroring
          `invalidateCloudIds(changedCloudIds)`: inside `uiState.update`, synchronously replace every cached `detailsById` value
          with `details.copy(people = emptyList())` (so no pre-mutation name/ID/avatar can show while refetching), clear people-
          affected loading/failed sets, leave non-people info (albums/location/camera/caption) intact on screen, and reload only
          the active item's details via `loadActiveItemInfo` (which force-fetches from the now-clear `mediaDetailsRepository.get`).
          The existing `invalidateCloudIds` only touches IDs in `changedCloudIds` and keeps active details visible until reload;
          `invalidatePeopleDetails` must strip people from all cached entries because a person edit/merge affects unknown photos.
          Non-active items reload lazily when swiped. If reload fails/offline, the People section simply stays absent for that
          item until the next successful load—never show pre-mutation people. `MediaDetailsRepository.clear()` already cancels
          in-flight single-flight fetches, so a stale pre-mutation `/item` response cannot repopulate the cache.
        * Viewer mutation success messages come from the dialog/controller; failure messages do not invalidate caches.
        * When a viewer is suspended behind Person detail (`setActive(false)` stops projection observers and calls
          `metadataLoader.cancelNonEssentialWork()`), synchronously strip `people` from `detailsById` in `viewModelScope`, but
          do **not** call `loadActiveItemInfo()` while inactive. On resume, `setActive(true)`'s existing
          `metadataLoader.evictStaleDetails(mediaDetailsRepository)` already detects every entry cleared by
          `mediaDetailsRepository.clear()` and reloads the active item cleanly without wasted background fetches.
    * Navigation/consistency edge cases:
        * Person renamed/merged/unmerged while a Person detail entry for the deleted target is underneath or on top: redirect
         /replace dead `PersonDetailRoute(targetId)` entries to the survivor as described in 8C/8D; popping back must not land
          on a 404 person. People overview removes deleted targets and adds unmerged unnamed people after refresh.
        * `ViewerSource.Person(oldId)` already-open projection: keep its last item snapshot (8D) while the person ID is
          superseded, so the open viewer remains usable; its `/item` details reload via invalidation and show survivor names.
        * Collections carousel and `PeopleRoute` both observe repository state; no manual cross-screen refresh callbacks
          besides pull-to-refresh. Cover updates change avatar URLs (cluster ID) and clear details so viewer/overview avatars
          stay in sync. Sign-out/session revocation clears repository state, cached details, and pending viewer invalidation
          collectors (no mutations survive a user change).
* **Verification (8E):**
    * JVM tests: `MediaDetails` people mapping/UI model display names + order; viewer invalidation strips people from all
      `detailsById` entries, reloads only the active item, ignores stale in-flight responses, and does not repopulate cache
      from a pre-clear fetch; `PeopleRepository` mutation callbacks trigger `mediaDetailsRepository.clear()` + invalidations
      only on success; shared controller tests for unnamed tap opening name flow, collision merge source selection, cancel
      semantics, viewer picker `"In this photo"` grouping/dedupe/exclusion/search, both-unnamed picker flow sequential
      PATCH→merge and retry behavior, and offline/error states.
    * On-device:
        * Open a timeline viewer on a photo with named and unnamed people; verify People section appears after Albums, avatars
          load or show fallback, named text/avatar opens `PersonDetailRoute` (suspending the viewer), only Unnamed label opens
          the autocomplete name dialog, unresolved people-list shows loading/disabled Save, offline disables mutations with
          feedback. Return from Person detail via back/predictive back and verify the suspended viewer restores at exact item
          with no hero replay and people refreshed.
        * From the viewer: rename unnamed (plain and duplicate-name cascade merge with both >/< count directions), clear a name
          then verify overview moves it to Unnamed and viewer updates after reload; merge via picker onto named/unnamed and
          verify dropped-on/tapped source survives, target removed, photo count/rows update, and both-unnamed flow prompts
          name before merge; cancel/back/rotation while dialogs open; process death with viewer open (source encoding
          restore) and with a suspended viewer behind Person detail. Verify tapping a person in a viewer over Person A that is
          the same person dismisses the viewer, while a different person pushes a new Person detail.
        * Cover change on Person detail updates avatar in viewer info panel/People overview/Collections carousel after return.
          Unmerge on Person detail creates new unnamed people in overview/carousel and viewer People rows no longer list the
          survivor's clusters as separate people (server items dedupe by `DISTINCT ON (mi.id)`); viewer reopened on a survivor
          item shows the surviving person only. Offline cached viewer keeps working; people mutations fail gracefully and do
          not blank existing non-people info.
        * Final quality gate from `android/`: `./gradlew qualityCheck` (Spotless, Android Lint + compose-lint-checks, JVM
          tests, debug/release/benchmark builds). Backend MR gate from `server/`: `cargo fmt --all -- --check`,
          `cargo clippy --all-features`, full `just test` (release profile) with fresh SQLx cache if any query changed; web gate:
          `npm run proto:gen`, `npm run build`, `npm run lint`, plus committed perf result.