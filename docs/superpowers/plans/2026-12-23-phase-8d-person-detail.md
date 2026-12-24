# Phase 8D — Person Detail Page & `ViewerSource.Person` Wiring

**Goal:** Replace the Person detail placeholder with a real person page whose photos hydrate through the existing remote projection stack and open the viewer with `ViewerSource.Person`.

**Spec:** `Z_MOBILE_DOCS/TODO/phase_8.md` §8D (8A–8C already landed).

**Constraints:** Android only; no backend/Room schema changes. Reuse `RemoteTimelineProjectionSource`, `RemoteMediaHydrator`, `PeopleRepository`, `PeopleEditController`/dialogs, `PersonAvatar`, and `JustifiedMediaGrid`. Keep People state out of app startup/warm-up. 8E viewer info-panel People rows and `onOpenPerson` UI stay out of scope.

---

### Task 1: Lock existing `ViewerSource.Person` and saver contracts

**Files:** `features/main/ViewerStackStateTest.kt` (extend)
- Add encode/decode round-trip tests for `ViewerSource.Person("abc")` → `"person:abc"` and malformed encodings.
- Verify `ViewerStackState.Saver` restores `(entryId, latestMediaId, source)` with `animateOnAppear = false` and drops session-only sources.
- Fix only if tests expose a defect.

**Check:** `./gradlew :app:testDebugUnitTest --tests "*ViewerStackStateTest*"`

### Task 2: Add independent Person grid-scale preference

**Files:** `domain/model/TimelineGridScale.kt`, `domain/model/TimelineGridScaleTest.kt`, `core/network/GridScalePreferencesTest.kt`
- Add `GridScaleViewer.PERSON("grid_scale_person", TimelineGridScale.JUSTIFIED_SMALL)`.
- Test that Person scale persists independently from timeline/album/folder/bin/camera.

**Check:** targeted grid-scale unit tests.

### Task 3: Real fallback projection for `ViewerSource.Person`

**Files:** new `data/repository/PersonProjectionSource.kt` (or equivalent small adapter), `di/AppContainer.kt`, unit test
- Build a subscription-scoped `TimelineProjectionSource` that observes `peopleRepository.observePersonMedia(personId)`, maps items through `RemoteMediaHydrator` with `BY_MONTH`, maps `null` → `Loading` (never `Loaded(emptyList())`), triggers `refreshPersonMedia(personId)` when started with an empty cache, and stops with `WhileSubscribed`.
- Replace the `ViewerSource.Person` branch in `projectionSourceFor` with this adapter; leave other sources untouched.
- Test cache → hydrated sorted items, empty cache refresh trigger, Loading while unresolved, stop on unsubscribe.

**Check:** new unit test passes.

### Task 4: Viewer restore through `Loading → Loaded`

**Files:** `features/viewer/MediaViewerViewModelTest.kt` (extend), `MediaViewerViewModel.kt` only if needed
- Add test for process-death/restored viewer with `animateOnAppear = false` while projection starts `Loading`: initial media ID resolves after hydration without transient `isActiveItemMissing`.
- Preserve existing missing-item behavior when the ID is absent from final projection.

**Check:** targeted viewer unit tests.

### Task 5: Person detail ViewModel — load, cache, hydration, errors

**Files:** new `features/people/PersonDetailViewModel.kt`, new `PersonDetailViewModelTest.kt`, extend `RemoteTimelineProjectionSourceTest.kt`
- Mirror detail ViewModel wiring (personId, repository, media repo/coordinator, layout use case, upload queue, selection use case, image revisions, online/server/user flows, initial viewport, grid-scale source).
- Own `RemoteTimelineProjectionSource(scope = viewModelScope, groupingMode = BY_MONTH, linkLocalCopies = true, removeOnCloudDelete = true)`; expose it as `projectionSource` for the entry's viewer.
- On init observe `observePersonMedia(personId)`: hydration-if-cached + silent force refresh; skip identical refresh payloads; initial loading when no cache; 404 → non-retryable missing state; network error → retry; never blank existing items during refresh; ignore `null` emissions once a snapshot is loaded (merge-target deletion); clear stale items only on first-load failure.
- Add request-generation/epoch guards so stale responses cannot overwrite newer state.
- Tests: cached/no-cache/404/network/empty, refresh dedupe/no-op, stale-response fence, cross-timezone month-boundary sorting with no duplicate month keys, canonical Room local row vs `cloud_${cloudId}` fallback, coordinator delete/redirect/local-copy updates, source stops with scope.

**Check:** targeted ViewModel/projection unit tests.

### Task 6: Person detail ViewModel — layout, selection, edits, unmerge

**Files:** `PersonDetailViewModel.kt`, `PersonDetailViewModelTest.kt`
- Combine viewport + `GridScaleViewer.PERSON` with `mapLatest` layout calculation (`debounceAfterFirst`), expose preview/commit grid scale.
- Mirror selection API (`MediaSelectionController`, summary, share/backup/delete via projection-backed selection use case) and upload states.
- Expose header/loading/refresh/mutation flags and one-shot messages/navigation events.
- `updateCover`: validate cluster in `faceClusterIds`, no-op current cover, offline feedback, pending disable; failure message `"Couldn't update main photo"`.
- Integrate `PeopleEditController` for name/merge/collision flows; when current person is merge target emit redirect to survivor ID.
- `unmerge`: hidden/no-op when `faceClusterIds.size <= 1`; success emits navigate-to-People once; failure keeps state and shows `"Couldn't separate people"`.
- Tests: cover no-op/invalid/offline, unmerge visibility/success-once/failure, collision redirect direction, selection summary/share/back-up/delete, independent Person grid-scale persistence.

**Check:** targeted ViewModel tests.

### Task 7: DI factory + `PersonDetailRoute` / `ViewerHost` wiring

**Files:** `di/AppContainer.kt`, `features/main/AuthenticatedSession.kt`
- Add `personDetailViewModelFactory(personId)` to `AppContainer` and implementation with existing repository/coordinator/selection/grid-scale dependencies.
- Replace `PersonDetailPlaceholderScreen` (remove it) with entry-scoped `PersonDetailViewModel` keyed `${userKey}_person_$personId` and `ViewerHost` matching album/detail pattern:
  - pass `projectionSourceOverride = viewModel.projectionSource`, `allowJumpToTimeline = true`;
  - wire `entryId`, `isTopEntry`, viewer launch/hidden media/pending scroll, album picker + album callbacks, undo, jump-to-timeline;
  - compute session-level `isTopEntryViewerOpen` and status-bar restore guard for the person route;
  - `onMediaClick` opens `ViewerSource.Person(personId)` with hero rect/corners.
- Handle unmerge navigation: pop current `PersonDetailRoute`; pop to existing `PeopleRoute` if underneath, otherwise replace/push to `PeopleRoute`; clear viewer state for the popped entry.

**Check:** compile + existing route/ViewerHost tests; manual back/forward check.

### Task 8: Responsive `PersonHeader` and shared edit/unmerge dialogs

**Files:** new `features/people/PersonHeader.kt` (or section inside detail feature), `PersonDetailScreen.kt` callbacks; extend pure logic tests
- Header compact `<600dp` and larger layout: 104/120–128dp `PersonAvatar`, name or italic clickable Unnamed label, pencil always opens rename, photo count, offline notice.
- Unnamed text opens shared `PersonNameDialog`; named text does not rename; pencil opens same flow.
- Subcluster strip only when `faceClusterIds.size > 1`: `LazyRow` of cluster avatars through shared Coil helper, current cover ring/disabled state, tap cover updates with pending indicator and offline copy.
- Separate button when >1 clusters opens 28dp `AlertDialog` with all-clusters explanation, pending state, failure stays open; success route handled by Task 7.
- Mount shared `PeopleEditDialogHost` for rename/collision/merge; collision merge redirects replaced route when current is target.
- Tests for unnamed-vs-named tap rules, header count/copy helpers, cover current cluster selection, unmerge dialog copy/visibility.

**Check:** targeted logic tests.

### Task 9: `PersonDetailScreen` grid shell, chrome, selection, states

**Files:** new `features/people/PersonDetailScreen.kt`
- Use `JustifiedMediaGrid(leadingContent = { PersonHeader(...) })`, `rememberTimelineLazyListState`, `hiddenMediaId`, top bar with back arrow, content padding for status/top bar/nav bar/`SelectionBottomSheetPeekHeight`, `topBarVisible = !isSelectionMode`.
- Pending scroll: `leadingItemCount = 1`, clear signal even when media ID is missing or loading.
- Selection: `SelectionChrome`, `BackHandler`, share/back-up/delete/album callbacks mirroring album/folder screens.
- Pull-to-refresh force refresh; loading skeleton/progress, cached content during refresh, empty `"No photos found"`, initial error retry, 404/missing dedicated state with Back, offline cached browsing.
- Ensure grid layout derives only from items/width/density scale keys; image revisions/upload states wired.

**Check:** compile, targeted UI/state reducer tests where available.

### Task 10: Verification

**Files:** none unless tests reveal fixes
- Run `./gradlew qualityCheck` from `android/` (Spotless, lint, JVM tests, debug/release/benchmark builds).
- On-device checklist from spec §8D: open detail from People overview + Collections carousel; hero open/drag-dismiss to same tile; page only that person's photos in date order; rotate/process death restores active item without fade; subcluster cover updates header/overview/viewer avatar; rename/collision merge redirect; unmerge navigates to People overview; selection chrome; offline cached browsing; phone/tablet layouts, large font, light/dark.

**Check:** `qualityCheck` green + on-device checklist verified.
