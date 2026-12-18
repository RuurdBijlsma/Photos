## Phase 8: Collections — People

*(Uploaded & processed server items only; `LOCAL_ONLY` items do not appear in People. `ViewerSource.Person`,
`ViewerStackState` encoding/restoration, `RemoteMediaHydrator`, `RemoteTimelineProjectionSource`,
`MediaSelectionUseCase.shareProjections`, `ViewerHost` `projectionSourceOverride`, `PatchField<T>`, and
`MediaDetailsRepository.clear()` are already in place from Phases 2D, 5.5, 6B, and 7.)*

---

### 8A: Shared Protos (`common.proto`), Soft-Delete Fix & `/item` Enrichment

**Goal:** Consolidate People protos into `common.proto`, fix `photo_count` drift from soft-deleted items, and include
recognized people in `GET /api/photos/{cloudId}/item` so the Info panel can link directly to `PersonDetailRoute`.

- [ ] **Move People protos into `common.proto`:**
    - Move `PersonInfo`, `ListPeopleResponse`, and `FullPersonMediaResponse` from
      `server/crates/libs/common_types/proto/web.proto` into `server/crates/libs/common_types/proto/common.proto`
      (`common_types/build.rs` already configures serde derives for `.api.PersonInfo`, `.api.ListPeopleResponse`, and
      `.api.FullPersonMediaResponse`).
    - Keep `web/src/proto/` and `android/app/src/main/proto/` in sync, run `npm run proto:gen` in `web/`, update web
      imports (`peopleService.ts`, `peopleStore.ts`, `PeopleLibrary.vue`, `PersonNameDialog.vue`,
      `MergePersonDialog.vue`, etc.) from `generated/web` to `generated/common`, verify `npm run lint` +
      `npm run build`, and commit a fresh `web/tests/perf/results/*.json` file for CI's `perf-gate.yml`.
- [ ] **Fix soft-deleted media counts & deterministic ordering (`person_store.rs`):**
    - Update `PersonStore::list_by_user_id` and `PersonStore::find_by_id` to exclude soft-deleted rows inside the
      `LEFT JOIN ... ON` clauses so people whose photos are all trashed remain visible with `photo_count = 0` instead
      of being dropped:
        - `LEFT JOIN visual_analysis va ON f.visual_analysis_id = va.id AND va.deleted = false`
        - `LEFT JOIN media_item mi ON va.media_item_id = mi.id AND mi.deleted = false`
        - Count `COUNT(DISTINCT mi.id)::INT as "photo_count!"` (matching `get_person_media_items`).
    - Add a deterministic tie-breaker (`ORDER BY sub.sort_timestamp DESC, sub.id DESC`) in
      `PersonStore::get_person_media_items` (and consider ordering `array_agg(DISTINCT fc.id ORDER BY fc.id)` so
      `face_cluster_ids` doesn't reshuffle across refreshes).
- [ ] **Enrich `GET /api/photos/{media_item_id}/item` with recognized people (`album/interfaces.rs`,
  `person_store.rs`, `photos/handlers.rs`, `fullPhoto.ts`):**
    - Add `MediaItemPersonRef` (`id: String`, `name: Option<String>`, `face_thumb_id: Option<String>`) and
      `pub people: Vec<MediaItemPersonRef>` to `MediaItemWithAlbums` (using `snake_case`, matching `MediaItemAlbumRef`).
    - Add `PersonStore::list_for_media_item(executor, user_id, media_item_id)`: query distinct `person` rows reachable via
      `visual_analysis va` (`va.media_item_id = $2 AND va.deleted = false`) → `face f` → `face_cluster fc` →
      `person p` (`p.user_id = $1`), resolving `face_thumb_id` via
      `COALESCE(p.face_thumb_id, (SELECT fc2.id FROM face_cluster fc2 WHERE fc2.person_id = p.id ORDER BY fc2.id ASC LIMIT 1))`
      so clients can load static face thumbnails directly without redirecting, ordered with named people first then
      `LOWER(p.name) ASC, p.id ASC`.
    - In `photos/handlers.rs::get_full_item_handler`: fetch `people` only when `item.user_id == user.id && !item.deleted`
      (returning `Vec::new()` for unowned shared-album items so collaborators never receive another user's private
      person IDs/names, and keeping soft-deleted Bin items clean like `albums: []`).
    - Add optional `people?: MediaItemPersonRef[]` to `web/src/scripts/types/api/fullPhoto.ts` (and verify
      `test_photos.rs` / `test_trash.rs` deserialize `MediaItemWithAlbums` cleanly).
- [ ] **Existing backend contract quirks to account for on Android (no server rewrite required):**
    - **Thumbnail endpoint:** `GET /api/people/{id}/thumbnail` (`get_person_thumbnail_redirect_handler`) uses
      `.fetch_one` without `LIMIT 1`, which can return `500` when `face_thumb_id` is `NULL` on a multi-cluster person.
      Load static WebP thumbnails directly from `${baseUrl}/hosted/face-clusters/${clusterId}.webp` (public route,
      `Cache-Control: public, max-age=86400`), using `faceThumbId ?: faceClusterIds.firstOrNull()`, and show the
      placeholder avatar when neither is present.
    - **Merge direction:** `POST /api/people/{sourceId}/merge` with `{ "targetPersonId": targetId }` keeps
      `sourceId` and **deletes** `targetPersonId` (using `COALESCE(source.name, target.name)` and
      `COALESCE(source.face_thumb_id, target.face_thumb_id)`).
    - **Unmerge scope:** `POST /api/people/{id}/unmerge` keeps `face_thumb_id` (or the lowest sorted `cluster_id`) on
      the original `person.id` (preserving its `name`) and moves **every other** cluster into a brand-new unnamed
      person. Individual cluster splitting is not supported by the backend.
    - **Name trimming:** `PersonStore::update` does not trim blank names server-side; trim on Android and send
      `PatchField.SetNull` when cleared/blank.
- [ ] **Verification (8A):**
    - Add `test_integration` coverage for `PersonStore` soft-delete count exclusion, `/item` `people` for owners vs.
      collaborators vs. soft-deleted Bin items, `PATCH /api/people/{id}`, `merge`, and `unmerge`.
    - Regenerate `server/.sqlx/` (`./scripts/update_sqlx.ps1`) and run `just clippy` + `just test`.

---

### 8B: Android Network Contracts, `PeopleRepository` & Info Panel People Chips

**Goal:** Wire People APIs, DTOs, repository state/cache invalidation, face thumbnail URLs, and clickable person chips
in `MediaInfoPanel`.

- [ ] **API contracts & DTOs (`PhotosApiService.kt`, `PeopleDtos.kt`, `MediaItemDtos.kt`, `MediaImageRequests.kt`):**
    - Add Retrofit endpoints in `PhotosApiService.kt`:
        - `@GET("api/people")` → `Response<ListPeopleResponse>`
        - `@GET("api/people/{personId}")` → `Response<FullPersonMediaResponse>`
        - `@PATCH("api/people/{personId}")` (`UpdatePersonRequestDto` reusing `PatchField<String>` for `name` and
          `faceThumbId`, `camelCase`, `encodeDefaults = false`) → `Response<Unit>`
        - `@POST("api/people/{personId}/merge")` (`MergePersonRequestDto(targetPersonId: String)`) → `Response<Unit>`
        - `@POST("api/people/{personId}/unmerge")` → `Response<Unit>`
    - Add `MediaItemPersonRefDto(id, name, @SerialName("face_thumb_id") faceThumbId)` and
      `val people: List<MediaItemPersonRefDto> = emptyList()` to `MediaItemWithAlbumsDto`.
    - Add `MediaImageRequests.faceClusterThumbnailUrl(baseUrl: String, clusterId: String?): String?` returning
      `"$baseUrl/hosted/face-clusters/$clusterId.webp"` when both are non-blank.
- [ ] **Domain model & `/item` mapping (`MediaDetails.kt`, `MediaDetailsRepositoryImpl.kt`, `MediaInfoUiModel.kt`):**
    - Add `@Immutable data class PersonRef(val id: String, val name: String? = null, val faceThumbId: String? = null)`
      and `val people: List<PersonRef> = emptyList()` (default at the end) to `MediaDetails`; map `people` in
      `MediaItemWithAlbumsDto.toDomain(cloudId)` (trimming blank names to `null`).
    - Add `val people: List<PersonRef>` to `MediaInfoUiModel` (populated from `details?.people.orEmpty()`).
    - Update `MediaDetailsMappingTest` for `people` parsing and blank-name normalization.
- [ ] **Implement `PeopleRepository` (`domain/repository/PeopleRepository.kt`,
  `data/repository/PeopleRepositoryImpl.kt`):**
    - Expose `people: StateFlow<ImmutableList<PersonSummary>>` (or lightweight cached list for the Collections carousel
      and name-autocomplete suggestions) plus `isLoading` and `removedPersonIds: SharedFlow<String>` (emitted after
      `merge` deletes `targetPersonId` or `unmerge` resets a person).
    - Support `refreshPeople()`, `getPersonMedia(personId)` (preserving HTTP `404` so deleted/merged people pop back
      cleanly), `updatePerson(personId, name: PatchField<String>, faceThumbId: PatchField<String>)`,
      `mergePeople(sourcePersonId, targetPersonId)`, and `unmergePerson(personId)`.
    - **Cache invalidation:** Call existing `mediaDetailsRepository.clear()` after successful `updatePerson`,
      `mergePeople`, or `unmergePerson` so cached `/item` details in open/reopened viewers never show stale person
      names, avatars, or deleted `personId`s. (Also refresh `people` after mutations.)
    - **Session cleanup (`AppContainer.kt`):** Clear `PeopleRepository`'s in-memory state inside
      `DefaultAppContainer.clearSessionData()` on sign-out or 401 token revocation (`mediaDetailsRepository.clear()` is
      already called there).
- [ ] **Clickable People chips in `MediaInfoPanel` (`MediaInfoSections.kt`, `MediaInfoPanel.kt`,
  `MediaViewerPager.kt`, `MediaViewerScreen.kt`, `AuthenticatedSession.kt`):**
    - Render a `"People"` section in `MediaInfoPanel` when `model.people.isNotEmpty()`: horizontal `LazyRow` of compact
      circular face avatars (`faceClusterThumbnailUrl`, placeholder `Icons.Outlined.Person` on null/error) paired with
      name or italic `"Unnamed"`.
    - Plumb `onOpenPerson: ((personId: String) -> Unit)? = null` through `MediaViewerScreen` → `MediaViewerPager`
      (`MediaViewerPageContent`) → `MediaInfoPanel`, enabling it only when
      `item.cloudId != null && isOnline && !uiState.isBinMode && isOwned` (matching `onOpenCamera` in Phase 7).
    - Add `openPersonFromViewer(sourceEntryId, personId)` in `AuthenticatedSession.kt` mirroring `openAlbumFromViewer` /
      `openCameraFromViewer`: if the top back-stack entry is already `PersonDetailRoute(personId)`, dismiss the viewer
      instead of pushing a duplicate route; otherwise call `viewerStack.suspendForPush(sourceEntryId)` and navigate to
      `PersonDetailRoute(personId)`.
- [ ] **Verification (8B):**
    - JVM unit tests for `PeopleRepositoryImpl` (`update` `PatchField` encoding, `merge` direction, `404` handling,
      `mediaDetailsRepository.clear()` invoked on rename/merge/unmerge), `MediaDetailsMappingTest`, and
      `MediaImageRequests` face URL formatting.

---

### 8C: Collections Tab, `PeopleOverviewScreen`, Naming & Merge-by-Drag

**Goal:** Replace the Collections placeholder with a live People carousel and build `PeopleOverviewScreen` with
grouping, naming (including rename-to-merge), and drag-and-drop merging.

- [ ] **Navigation (`NavRoutes.kt`, `AuthenticatedSession.kt`):**
    - Add `@Serializable data object PeopleRoute` and `@Serializable data class PersonDetailRoute(val personId: String)`
      to `NavRoutes.kt`, and wire both in `AuthenticatedSession.kt`'s `NavHost` (holding a session-scoped
      `PeopleViewModel` alongside `AlbumsViewModel` and `DeviceFoldersViewModel`).
- [ ] **Collections tab updates (`CollectionsTabContent.kt`, `MainScreen.kt`):**
    - Rename `"People and pets"` to `"People"`.
    - Replace `PlaceholderSectionCard` with a horizontal `LazyRow` carousel of circular/rounded person cards (face
      thumbnail, name or `"Unnamed"`, `"View all"` → `PeopleRoute`), keeping a clean empty card when no people have been
      clustered yet (matching `"Albums"` and `"On this device"`).
- [ ] **`PeopleOverviewScreen` (`features/people/PeopleOverviewScreen.kt`, `PeopleViewModel.kt`):**
    - Sort and group matching `PeopleLibrary.vue`: **Named** people first (no section header), then **Unnamed** section
      header with count, sorted by `photoCount DESC, id ASC` within each group (stable sort so cards don't jump).
    - Responsive `LazyVerticalGrid` of person cards (circular face avatar using `faceThumbId ?:
      faceClusterIds.firstOrNull()` with fallback placeholder, name or italic clickable `"Unnamed"`, and formatted photo
      count). Include top bar with person count, pull-to-refresh, loading, offline/error retry, and empty state
      (`"No people found"`).
- [ ] **Naming dialog (`PersonNameDialog.kt`):**
    - Mirrors `web/src/vues/components/rename-people/PersonNameDialog.vue`:
        - Text field with clear action + filtered autocomplete list of other named people (`id != person.id`, sorted
          alphabetically, showing face avatar + name + photo count).
        - Validate no-op saves (trimmed equality skips request); blank/cleared input sends `PatchField.SetNull`.
        - **Rename-to-merge without premature mutation:** If the submitted trimmed name matches another existing named
          person (case-insensitive), **do not** call `PATCH` before confirmation (avoiding web's `PersonNameDialog.vue`
          bug where declining the merge still left the person renamed). Instead, open `MergePersonDialog` directly with
          whichever person has the higher `photoCount` as `sourcePerson` (kept) and the other as `targetPerson`
          (deleted).
- [ ] **Merge confirmation dialog (`MergePersonDialog.kt`):**
    - Mirrors `web/src/vues/components/rename-people/MergePersonDialog.vue`: visual preview showing `target` (deleted)
      → `source` (kept) and the merged result (`source.faceThumbId ?: target.faceThumbId ?:
      source.faceClusterIds.firstOrNull()`, `source.name ?: target.name ?: "Unnamed"`, summed `photoCount` noted as an
      approximate upper bound since shared photos aren't double-counted once merged).
    - Guard against double-submits while `POST /api/people/{sourceId}/merge` is in flight; surface network/HTTP errors
      cleanly without dismissing the dialog.
- [ ] **Long-press drag-and-drop merge on `LazyVerticalGrid`:**
    - Track drag state (`draggedPersonId`, pointer position in root coords, `dropTargetPersonId`, and visible card
      bounds recorded via `onGloballyPositioned` in root coordinates and removed on dispose).
    - Long-press (`HapticFeedbackType.LongPress`) enters drag mode (disabled while offline or mutating): disable grid
      scrolling, draw a floating ghost avatar following the pointer, highlight the hovered target card with a `primary`
      border/tonal tint, and auto-scroll near the top/bottom viewport edges.
    - On drop onto a different person (`source = dropTarget`, `target = dragged`):
        - If **both** are unnamed, open a `"Name merged person"` prompt first (matching `PeopleLibrary.vue`); cancel
          without mutating if dismissed/blank, else `PATCH` `source.id` with the trimmed name and then `POST` merge.
        - Otherwise open `MergePersonDialog`.
    - Also expose an accessible non-drag `"Merge with…"` entry in a person's overflow menu (or `PersonDetailScreen`) so
      merging stays reachable under TalkBack or across very long grids.
- [ ] **Verification (8C):**
    - JVM unit tests for `PeopleViewModel` (Named/Unnamed grouping + `photoCount DESC, id ASC` sorting, blank name →
      `SetNull`, rename-to-merge choosing higher `photoCount` as `source` without premature `PATCH`, both-unnamed
      prompt flow).

---

### 8D: `PersonDetailScreen`, Subclusters, Unmerge & Verification

**Goal:** Build `PersonDetailScreen` with `BY_MONTH` justified grid, cover-face selection, unmerge flow, and full
viewer integration.

- [ ] **`PersonDetailScreen` (`features/people/PersonDetailScreen.kt`, `PersonDetailViewModel.kt`):**
    - Register `PersonDetailRoute` inside `ViewerHost` in `AuthenticatedSession.kt` (`allowJumpToTimeline = true`,
      `projectionSourceOverride = personDetailViewModel.projectionSource`).
    - Hydrate `GET /api/people/{personId}` through `RemoteMediaHydrator` (`TimelineGroupingMode.BY_MONTH`, sorting
      contiguously by `(yearMonth, sortTimestamp, id) DESC`) into a screen-owned
      `RemoteTimelineProjectionSource(groupingMode = BY_MONTH, linkLocalCopies = true, removeOnCloudDelete = true)`.
    - Reuse `JustifiedMediaGrid` (`BY_MONTH`), `rememberTimelineLazyListState()`,
      `scrollToMediaIfNeeded(..., leadingItemCount = 1)`, `PendingScrollSignal` handling,
      `BackHandler(enabled = isSelectionMode)`, `SelectionChrome` (`Share` via `shareProjections`, `Add to album`,
      `Bin`, `Delete from device`, `Back up` for local copies, `onUndoAvailable`), and an overlay top bar with fixed top
      `contentPadding` (matching `DeviceFolderDetailScreen` / `CameraDetailScreen`).
    - **Header (`leadingContent`):**
        - Large circular face avatar (`faceThumbId ?: faceClusterIds.firstOrNull()`, placeholder on null/error).
        - Name (or italic `"Unnamed"`, tappable to open `PersonNameDialog`) + Edit name icon button. If renaming to an
          existing person triggers a merge that deletes this `personId`, navigate/replace to
          `PersonDetailRoute(sourcePerson.id)` (matching `PersonNameDialog.vue`).
        - Formatted photo count.
        - **Subcluster strip & unmerge** (shown when `person.faceClusterIds.size > 1`):
            - Horizontally scrollable circular avatars for each cluster (deterministically ordered with `faceThumbId`
              first, then lexicographical `id`), highlighting the active `faceThumbId` with a `primary` ring. Tapping a
              non-active cluster calls `PATCH /api/people/{personId}` with `faceThumbId = PatchField.Value(clusterId)`
              (disabled when offline or in flight).
            - **"Separate merged people"** button (`POST /api/people/{personId}/unmerge`) opening a confirmation dialog
              warning that it splits this person into separate groups (all clusters at once — matching `PersonView.vue`).
              On success, clear `MediaDetailsRepository`, refresh `PeopleRepository`, and pop back to `PeopleRoute`.
    - **Remote sync & edge cases:**
        - Treat HTTP `404` on refresh (e.g., merged/deleted on another device) by refreshing `PeopleRepository` and
          popping back (with a brief snackbar) or showing an empty/not-found state.
        - Refresh `GET /api/people/{personId}` when `mediaRefreshCoordinator.cloudItemsChanges` emits non-empty
          `upserted` (so items restored via `Undo` reappear automatically, matching `CameraDetailViewModel`), and
          update/refresh counts after `soft-delete` or `DEVICE_ONLY` deletes.
        - Empty state (`"No photos found"`), pull-to-refresh, and `ViewerSource.Person(personId)`.
- [ ] **Verification (8D):**
    - JVM unit tests for `PersonDetailViewModel` (`BY_MONTH` hydration, subcluster `faceThumbId` update, rename-to-merge
      redirect target emission, `unmerge` pop signal, `404` handling, `cloudItemsChanges` refresh) and
      `MediaViewerViewModel` (`onOpenPerson` gating on offline / `isBinMode` / unowned).
    - Run `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests,
      debug/release/benchmark builds).
    - On-device check:
        - Collections → People carousel & `PeopleOverviewScreen` grouping/sorting, naming an unnamed person, clearing a
          name back to `Unnamed`, rename-to-merge (both accepting and declining to confirm no premature rename).
        - Drag-and-drop merge (with edge auto-scroll) for Named+Unnamed, Named+Named, and Unnamed+Unnamed (name prompt
          first).
        - `PersonDetailScreen`: `BY_MONTH` grid + `TimelineScrubber`, `ViewerSource.Person` + `Jump to Timeline`,
          tapping a subcluster avatar to change cover, **Separate merged people** confirmation + return to `PeopleRoute`,
          and verifying the face count matches after binning a photo.
        - `MediaInfoPanel`: tapping a person chip opens `PersonDetailRoute` with predictive back to the suspended
          viewer (and tapping the same person already underneath dismisses without pushing a duplicate route), while
          `Bin` and unowned shared-album items show no person chips.