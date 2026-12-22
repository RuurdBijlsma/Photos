# Android People (Phase 8B) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Add Android's People network layer, domain models, in-memory application-scoped repository with invalidation hooks, and `/item` people exposure — no UI.

**Architecture:** Retrofit protobuf for reads (`GET /api/people`, `GET /api/people/{id}`), existing `PatchField` JSON DTOs for PATCH/merge, and one `PeopleRepositoryImpl` owning in-memory `StateFlow` caches plus a `SharedFlow<PeopleInvalidation>`.

**Tech Stack:** Kotlin, Retrofit, kotlinx-serialization, protobuf (`common.proto`), kotlinx-coroutines/Flow, Compose `@Immutable`, JUnit + `StandardTestDispatcher`.

**Spec:** `Z_MOBILE_DOCS/TODO/phase_8.md` §8B (lines 160–277). 8A is already on this branch (protos + `/item` people exist).

## Global Constraints

- No Room schema/store; People stay online-only and in memory.
- Keep `photosApiConverterFactories()` order: `Scalars` → `Proto` → `kotlinx`.
- PATCH bodies use `PatchField` and camelCase (`name`, `faceThumbId`); never send `""` for unnamed — blank input sends `SetNull`.
- On every successful mutation, strict order: `mediaDetailsRepository.clear()` → emit `PeopleInvalidation` → force-refresh affected detail(s) + people list.
- Error typing: `CancellationException` rethrown; non-2xx = `MutationException`; offline/network = `IOException`; missing person = `PersonNotFoundException`; invalid cover = `IllegalArgumentException`.
- Out of scope: `PeopleViewModel` / `PersonDetailViewModel` factories and `MediaViewerViewModel` wiring (those ViewModels arrive in 8C/8D/8E). No UI/navigation changes.

## Review Focus (edge cases pinned in tests)

- Blank/whitespace names from server or callers become Unnamed / `name: null`; duplicate `/item` people keep the first occurrence.
- A stale pre-mutation detail response cannot overwrite the cache after a forced refresh or `clearAll()`.
- A failed post-mutation refresh never turns an already-successful PATCH/merge/unmerge into a failure.
- Refresh/network failure keeps the last cached `people` list and cached person media; load state exposes the error.
- 404 on detail removes the person from list + detail cache; cover change for an unknown or already-current cluster makes no network call.
- `clearAll()` cancels in-flight list/detail fetches and empties every flow.

---

### Task 1: People JSON DTOs and `/item` people DTO

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/core/network/dto/PeopleDtos.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/core/network/dto/MediaItemDtos.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/core/network/dto/PeopleDtosTest.kt`

- [x] Write tests first: `UpdatePersonRequestDto()` → `{}`; both `SetNull` → `{"name":null,"faceThumbId":null}`; `Value` fields; `MergePersonRequestDto("p2")` → `{"targetPersonId":"p2"}`; decode `MediaItemWithAlbumsDto` with snake_case `people` incl. `face_thumb_id` and missing `people` defaulting to empty.
- [x] Add `MediaItemPersonRefDto(id, name?, @SerialName("face_thumb_id") faceThumbId?)`, add `people: List<MediaItemPersonRefDto> = emptyList()` to `MediaItemWithAlbumsDto`, add `UpdatePersonRequestDto(name: PatchField<String> = Ignore, faceThumbId: PatchField<String> = Ignore)` and `MergePersonRequestDto(targetPersonId: String)`.
- [x] Run `./gradlew :app:testDebugUnitTest --tests "*PeopleDtosTest"` (from `android/`).

### Task 2: People Retrofit endpoints, stubs, converter contract

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/core/network/api/PhotosApiService.kt`
- Modify: `android/app/src/test/java/dev/ruurd/photos/testing/StubPhotosApiService.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/di/PhotosApiConvertersTest.kt`

- [x] Add endpoints exactly: `@GET("api/people") listPeople(): Response<ListPeopleResponse>`, `@GET("api/people/{personId}") getPersonMedia(personId): Response<FullPersonMediaResponse>`, `@Headers("Content-Type: application/json") @PATCH("api/people/{personId}") updatePerson(personId, UpdatePersonRequestDto): Response<Unit>`, `@POST("api/people/{personId}/merge") mergePerson(personId, MergePersonRequestDto): Response<Unit>`, `@POST("api/people/{personId}/unmerge") unmergePerson(personId): Response<Unit>`.
- [x] Implement default-success overrides in `StubPhotosApiService` (default proto instances / `Response.success(Unit)`).
- [x] Extend converter test: protobuf `ListPeopleResponse` / `FullPersonMediaResponse` decode through `photosApiConverterFactories()`; PATCH request body is JSON (`{"name":"Ada"}` etc.) through the same converter list.
- [x] Run `./gradlew :app:testDebugUnitTest --tests "*PhotosApiConvertersTest"`.

### Task 3: Domain models, `/item` people mapping, UI-model projection

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/domain/model/Person.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/domain/model/MediaDetails.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/domain/model/MediaInfoUiModel.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/data/repository/MediaDetailsRepositoryImpl.kt`
- Tests: modify `MediaDetailsMappingTest.kt`, `MediaInfoUiModelTest.kt`; new `PersonTest.kt`

- [x] Add `@Immutable Person(id, name?, photoCount, faceThumbId?, faceClusterIds: ImmutableList<String>)` with `displayName`, `isUnnamed`, `mainClusterId = faceThumbId ?: faceClusterIds.firstOrNull()`; `PersonRef(id, name?, faceThumbId?)`; `PersonMedia(person: Person, items: ImmutableList<SimpleTimelineItem>)`; internal `PersonInfo.toDomain()` mapping blank name/cover to null.
- [x] Extend `MediaDetails` with `people: List<PersonRef> = emptyList()`. In `MediaItemWithAlbumsDto.toDomain`, map `people` preserving order, trimming blank names to null, deduping by `id` keep-first.
- [x] Add `@Immutable MediaPersonUi(id, displayName, isUnnamed, faceThumbId?)` and `MediaInfoUiModel.people`; derive from `details?.people.orEmpty()` (blank/null name → `"Unnamed"`, `isUnnamed=true`), empty when details null, order preserved.
- [x] Tests: Person helpers, blank/duplicate/empty `/item` people, UI model order + Unnamed + null details. Run the affected test classes.

### Task 4: `PeopleRepository` contract and typed failures

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/domain/repository/PeopleRepository.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/domain/model/Person.kt`

- [x] Define interface exactly: `people: StateFlow<ImmutableList<Person>>`, `peopleLoadState: StateFlow<PeopleLoadState>`, `personMedia: StateFlow<Map<String, PersonMedia>>`, `invalidations: SharedFlow<PeopleInvalidation>`, `refreshPeople(force = true): Result<Unit>`, `ensurePeopleLoaded(): Result<Unit>`, `refreshPersonMedia(personId, force = false): Result<PersonMedia>`, `observePersonMedia(personId): Flow<PersonMedia?>`, `updatePersonName(personId, name?): Result<Unit>`, `updatePersonCover(personId, clusterId): Result<Unit>`, `mergePeople(sourcePersonId, targetPersonId): Result<Unit>`, `unmergePerson(personId): Result<Unit>`, `fun clearAll()`.
- [x] Define `sealed interface PeopleLoadState { Idle; Loading; Refreshing; Loaded; data class Error(message) }`, `data class PeopleInvalidation(personId: String, revision: Long)`, `class PersonNotFoundException : Exception`.
- [x] Verify compilation: `./gradlew :app:compileDebugKotlin`.

### Task 5: `PeopleRepositoryImpl` — list load, refresh coalescing, load state

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/data/repository/PeopleRepositoryImpl.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/data/repository/PeopleRepositoryImplTest.kt`

- [x] Constructor `(apiService, mediaDetailsRepository, scope, dispatchers)`; provide `people`, `peopleLoadState` (`Idle` → `Loading` when cache empty / `Refreshing` when cached → `Loaded`; failure keeps cached list and sets `Error(message)`).
- [x] `refreshPeople(force)`: coalesce concurrent callers with `SingleFlightGroup` (or mutex); `force=false` returns cached success without network; `ensurePeopleLoaded()` fetches only when never loaded and no request in flight.
- [x] Tests: concurrent calls = one API request; cached `force=false` skips network; failure keeps cached list + error state; success maps proto list to immutable `Person` list.

### Task 6: `PeopleRepositoryImpl` — person media cache, 404, force fencing

**Files:** modify `PeopleRepositoryImpl.kt`; extend `PeopleRepositoryImplTest.kt`

- [x] `personMedia` map capped at 8 entries or 20,000 total items (evict LRU entries); `observePersonMedia` maps the flow; success merges returned `person` summary into the people list (replace at same index).
- [x] `refreshPersonMedia`: dedupe in-flight per ID when `force=false`; `force=true` bumps a per-ID generation counter + cancels old in-flight so a stale response can neither be awaited nor write cache; 404 removes person from people list + personMedia and returns `PersonNotFoundException`; network error keeps cache and returns failure.
- [x] Tests: summary merged into list; 404 removal; stale forced-load fencing; cache cap eviction; failure preserves cached data.

### Task 7: `PeopleRepositoryImpl` — mutations and invalidation order

**Files:** modify `PeopleRepositoryImpl.kt`; extend `PeopleRepositoryImplTest.kt`

- [x] `updatePersonName`: normalize `name?.trim()?.takeIf { it.isNotEmpty() }` → `PatchField.Value` else `PatchField.SetNull`; on success `clear()` → emit invalidation (`personId`, incrementing revision) → force-refresh detail + list in parallel (best-effort; mutation still succeeds).
- [x] `updatePersonCover`: validate `clusterId` in cached `faceClusterIds` (else `IllegalArgumentException`, no call); no-op success if equals cached `mainClusterId`; otherwise PATCH `faceThumbId = Value(clusterId)` and same success sequence.
- [x] `mergePeople`: POST `/merge` with source/target; on success remove target from `people` + `personMedia`, then clear → emit(source) → force-refresh source detail + list.
- [x] `unmergePerson`: POST `/unmerge`; on success clear → emit(personId) → force-refresh kept detail if present + list (new unnamed people come from list).
- [x] Any failure/offline returns failure with no `clear()` and no invalidation emission.
- [x] Tests: event order (`clear` before emission before refetch); failure side effects absent; cover validation/no-op; merge removes target; unmerge refresh.

### Task 8: `clearAll()` and `AppContainer` session wiring

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/data/repository/PeopleRepositoryImpl.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt`
- Extend: `PeopleRepositoryImplTest.kt`

- [x] `clearAll()`: cancel all in-flight list/detail loads, bump generations, reset people to `persistentListOf()`, load state to `Idle`, person media to `emptyMap()`, loaded flag false.
- [x] `AppContainer`: add `val peopleRepository: PeopleRepository`, build lazily with `photosApiService`, `mediaDetailsRepository`, `applicationScope`, `dispatchers`; in `clearSessionData()` inside the `withContext(dispatchers.io)` block next to `mediaDetailsRepository.clear()`, call `clearAll()` only if the lazy repo was initialized. Keep it out of `warmUp()`.
- [x] Test that `clearAll()` cancels an in-flight fetch and empties state/flows.
- [x] Run `./gradlew :app:testDebugUnitTest --tests "*PeopleRepositoryImplTest"`.

### Task 9: Full quality gate

- [x] Run `./gradlew spotlessApply` then `./gradlew qualityCheck` from `android/`; fix all failures.
- [x] Confirm no server/web changes are needed for 8B.
