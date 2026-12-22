# Android People UI (Phase 8C) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship the Collections People carousel, the Material 3 Expressive People overview with inline naming/merge dialogs, and long-press drag-to-merge on top of the existing 8B People repository.

**Architecture:** Pure logic (sections/grid layout, drag hit-testing, name/collision/merge flows) lives in testable helpers and one `PeopleEditController`; `PeopleViewModel` combines `PeopleRepository` state, controller state, and drag-drop entry points; screens stay declarative. All avatars go through one Coil helper.

**Tech Stack:** Kotlin, Jetpack Compose/Material3 (`PullToRefreshBox`, `LazyVerticalGrid`, `graphicsLayer`), Coil 3, kotlinx-coroutines/Flow, JUnit + `StandardTestDispatcher`.

**Spec:** `Z_MOBILE_DOCS/TODO/phase_8.md` §8C (lines 280–501). 8A/8B are already on this branch.

## Global Constraints

- No Room storage, no face clustering, no server/web/Rust changes; all reads/mutations go through 8B's `PeopleRepository`.
- `PeopleViewModel.init` performs no network call; keep `peopleRepository` out of `AppContainer.warmUp()`.
- Shared Coil helper: direct `$baseUrl/hosted/face-clusters/$clusterId.webp` when a cluster ID exists, else `$baseUrl/api/people/$personId/thumbnail`; two size tiers `256×256` and `384×384`; `crossfade(false)` in cars/grids; local tonal `Icons.Outlined.Person` fallback.
- Fixed merge direction: dropped-on card survives (`source`), dragged card is deleted (`target`). Name-collision survivor is `current` only when `current.photoCount > existing.photoCount` (ties keep `existing`).
- On mutation failure/offline, dialogs stay open with the spec's inline errors and retry; block double-submit and back/outside dismissal while saving/merging.
- No drag reorder/removal while dragging; do not add scroll anchoring fights. Pointer MOVE must not recompose the grid.
- Copy strings, content descriptions, and button labels must match the spec verbatim.
- Out of scope: Person detail page/viewer/Person page rename (8D/8E).

## Review Focus

- Blank/whitespace name clears to `null`/Unnamed; unchanged name closes without a network call; collision matching is case-insensitive and locale-stable.
- Collision: failed PATCH stays in the name dialog and never opens Merge; cancel after a successful PATCH leaves both same-named people.
- Both-unnamed merge: failed PATCH never calls merge; successful PATCH + failed merge retries only the merge.
- Drag cancel, self-drop, empty-space drop, and a person removed by refresh do nothing (except the missing-person snackbar); offline/mutating drag aborts with feedback.
- Unnamed pill is the only rename hit target; avatar/background/named text opens person detail; TalkBack merge action is reachable and follows the same flow.
- Cached carousel/grid stays visible during refresh/failure; offline without cache offers retry; 448dp uses 3 columns.

---

### Task 1: Shared person avatar requests and components

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/core/image/PersonImageRequests.kt`
- Create: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleComponents.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/core/image/PersonImageRequestsTest.kt`

- [x] Define `PersonAvatarSize` tiers (`Compact` = 256×256 for ≤80dp avatars, `Detail` = 384×384 for 104–128dp headers) and `PersonImageRequests.avatarUrl(baseUrl, personId, clusterId)` / `avatarRequest(context, baseUrl, personId, clusterId, size, crossfade = false)` preferring the direct cluster URL and falling back to `/api/people/{id}/thumbnail` only when no cluster ID exists.
- [x] Add shared `PersonAvatar` (circular `AsyncImage` crop, loading/error tonal fallback icon, optional halo/border) and `photoCountText(count)` ("1 photo", "N photos", locale formatting) in `PeopleComponents.kt`.
- [x] Test URL preference/fallback, size tiers, and singular/plural count text. Run `./gradlew :app:testDebugUnitTest --tests "*PersonImageRequestsTest"` from `android/`.

### Task 2: Pure People overview layout logic

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleOverviewLogic.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/features/people/PeopleOverviewLogicTest.kt`

- [x] Add `buildPeopleSections(people)`: named first (no synthetic header), unnamed separately; both stable-sorted `photoCount DESC`, tie-break by id; empty sections omitted.
- [x] Add `buildPeopleGridEntries(sections)` with explicit entries/types (`person_card`, `unnamed_header` full-span with count) and `peopleGridColumns(widthDp)` breakpoints `<340 → 2`, `<600 → 3`, `<840 → 5`, `>=840 → 6`.
- [x] Add deterministic `personCardToneIndex(personId)` across the six Material role pairs (safe for `hashCode()` overflow).
- [x] Test partition/order, empty headers omitted, unnamed count, grid entry order/types, 448dp→3 (plus boundary widths), and deterministic tone index. Run the test class.

### Task 3: Pure drag-to-merge helpers

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleDragLogic.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/features/people/PeopleDragLogicTest.kt`

- [x] Add `resolveHoveredTarget(pointerInRoot, boundsById, draggedId, previousTargetId, viewport)`: ignore dragged/offscreen cards, accept pointer inside bounds expanded by 8dp, prefer the previous target with ~6dp hysteresis, otherwise nearest card center within 24dp; return null when none.
- [x] Add `edgeAutoScrollDelta(pointerY, viewportTop, viewportBottom, edgePx = 72f, maxStepPx = 16f)` (proportional/clamped, negative near top, positive near bottom) and `mergeDropDirection(dragged, droppedOn)` (dropped-on is source/survivor).
- [x] Test expanded hit, nearest-center fallback, hysteresis, dragged exclusion, viewport exit/cancel, edge deltas, and drop direction. Run the test class.

### Task 4: Shared People edit logic and controller

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleEditLogic.kt`
- Create: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleEditController.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/features/people/PeopleEditControllerTest.kt`

- [ ] Pure helpers in `PeopleEditLogic.kt`: trim/normalize name to `String?`, unchanged-name check, `buildNameSuggestions` (other named people, pre-sorted once with `Locale.ROOT` lowercase keys, query match, cap ~25), case-insensitive collision lookup, collision survivor (`current.photoCount > existing.photoCount` else existing).
- [ ] `PeopleEditController(peopleRepository, scope)` owns dialog state (`None`, `Name`, `Merge`, `NameMerge`, `Picker`), draft, suggestions, people-list loading/error, saving flag, inline error, and completed-merge info. Methods: `requestRename`, `requestMergePicker`, `onPickerSelected`, `onDraftChanged`, `confirm`, `dismiss`, `retryPeopleLoad`.
- [ ] Flows: opening Name runs `ensurePeopleLoaded()` and disables Save until loaded (with offline/failure retry); confirm handles unchanged/clear/plain rename; collision PATCHes current name first and only then shows Merge; Merge confirm calls `mergePeople`; both-unnamed `NameMerge` validates name, PATCHes source, then merges and tracks `hasNamedSourceForMerge` so retry after merge failure repeats only merge. Picker selection treats the picked person as dropped-on survivor and the action owner as dragged target.
- [ ] On any failure keep the open dialog with the spec's error message; on success clear dialog and emit completion/snackbar info (`"Merged into ${trimmed}"` for both-unnamed). Emit merge outcome so 8D/8E can redirect dead person routes later.
- [ ] Tests with a fake `PeopleRepository` + `StandardTestDispatcher`: unchanged no-call, blank clear, collision case-insensitivity, strict `>` survivor, PATCH failure short-circuit, both-unnamed PATCH→merge order and retry-only-merge, merge retry, cancel-leaves-both, picker direction, suggestion filtering/cap.

### Task 5: Shared People dialogs UI

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleDialogs.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleComponents.kt`

- [ ] Implement `PersonNameDialog` per spec: 28dp dialog radius/24dp padding, title `"Edit person name"`, `OutlinedTextField` with leading icon, clear `X`, supporting text, autocomplete list (36dp avatar via shared helper, name, count), loading row / `"Couldn't load existing names"` + Retry, Save disabled until people load, autofocus after settle + `imePadding`, Cancel/Save with inline spinner, double-submit block, Enter submits, inline `"Couldn't update person"`.
- [ ] Implement `MergePersonDialog`: 28dp/surfaceContainerHigh, icon badge, title `"Are these the same person?"`, subtitle `"They can be merged together"`, target 64dp → source 72dp avatars with counts, divider, `MERGED`, result 96–104dp avatar using source cover → target cover → source fallback, result name trimmed source else trimmed target else italic `"Unnamed"`, count sum preview; buttons `"No, keep separate"` / `"Merge"`, spinner/disabled, non-dismissible while merging, inline `"Couldn't merge people"`.
- [ ] Implement `NameMergedPersonDialog` (`"Name merged person"`, description, Name field/placeholder `"Unnamed"`, blank/busy-disabled `"Merge"`, `imePadding`, marshalling errors `"Couldn't name this person"` / `"Couldn't merge people"`) and `MergePersonPickerDialog` (list other people sorted, excludes current, shared avatars/counts) for the TalkBack merge action.
- [ ] Add a `PeopleEditDialogHost(state, actions, baseUrl, isOnline)` composable that renders the active dialog; screen code only wires state/callbacks. No Compose unit test; state logic is covered by Task 4.

### Task 6: `PeopleViewModel` and `AppContainer` factory

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleViewModel.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/features/people/PeopleViewModelTest.kt`

- [ ] `PeopleViewModel(peopleRepository)` exposes `uiState: StateFlow<PeopleUiState>` (people, sections, grid entries, load state, edit dialog state, `isMutating`/saving) and one-shot `messages` for snackbars. Init performs no network call.
- [ ] Methods: `refreshPeople()` (force refresh, repository coalesces), `ensureLoaded()`, `onPersonDropped(draggedId, droppedOnId)` (no target → no-op; missing person → `"That person is no longer available."`; both unnamed → NameMerge; otherwise Merge), `onAccessibilityMerge(personId)` (opens picker), plus controller delegates (`onDraftChanged`, `confirm`, `dismiss`, `onPickerSelected`, `retryPeopleLoad`). Expose `canStartDrag(isOnline)` (online && not mutating).
- [ ] Add `peopleViewModelFactory()` to `AppContainer`/`DefaultAppContainer` constructing the VM with `peopleRepository`; no changes to `warmUp()` or session clearing (already handled in 8B).
- [ ] JVM tests: no API call on init, sections derived/updated on repository emissions, drag drop opens correct dialog / ignores missing persons with message, offline/mutating drag rejected, dialog + message flows delegate correctly.

### Task 7: Expressive People overview screen (static layout)

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleOverviewScreen.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleComponents.kt`

- [ ] Build full-screen screen with back top bar, `"People"` heading + `"${total} ${person|people}"` supporting line, and drag hint pill `"Press and hold a person, then drop onto another to merge."` when people exist.
- [ ] Body: `PullToRefreshBox` wrapping `BoxWithConstraints` + `LazyVerticalGrid` using `peopleGridColumns`, 16dp side/8dp top/bottom-nav+24dp padding, 10dp/12dp gaps, explicit `contentType` `"person_card"` / `"unnamed_header"`, and full-span Unnamed header (count pill + `"Tap a name to name this person."`).
- [ ] Implement states: 150ms-delayed loading indicator/skeleton when no cache, refresh keeps cards, no-cache error (`CloudOff`, `"Couldn't load people"`, offline `"Connect to load people."`, `"Try again"`), empty (`"No people yet"` + copy), never an unexplained empty grid.
- [ ] Implement `PersonGridCard`: 24dp card shape (~160–168dp at 3 columns), deterministic six-role tonal pair with matching `on*` colors, soft clipped decorative circle + subtle border, 72–80dp avatar with halo/ring and fallback, name (2-line ellipsis) or italic Unnamed pill, `photoCountText`; separate hit layers so the full card opens detail while only the Unnamed pill opens rename; card semantics (`"$displayName, $count"`, `"Open person"`), pill semantics (`"Set name for unnamed person"`, ≥48dp target), custom accessibility action `"Merge with another person"` opening the picker.
- [ ] Wire `PeopleEditDialogHost`, snackbar host for VM messages, pull-to-refresh, initial `ensureLoaded()`, and `onPersonClick`/`onBack`. Do not add the drag gesture yet.

### Task 8: Drag-to-merge gesture layer on overview

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleBoundsRegistry.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleOverviewScreen.kt`

- [ ] Add plain (non-observable) `PeopleBoundsRegistry` of person id → `LayoutCoordinates`, registered/unregistered from cards via `onGloballyPositioned`/dispose, with bounds lookup for hit-testing.
- [ ] Host `detectDragGesturesAfterLongPress` on the container `Box` above the grid (not per card); hit-test start from registry; on start emit `LongPress` haptic, reject offline/`!canStartDrag` with snackbar `"Connect to merge people."` (or mutating abort), and leave normal taps/clickable layers untouched.
- [ ] While dragging: keep original slot at `alpha 0.35f` with dashed `primary` outline; render a lifted ghost card in a root overlay driven only by `graphicsLayer` translation/scale (`1.04f`) + shadow; disable grid scroll (`userScrollEnabled = !isDragging`); frame loop applies `edgeAutoScrollDelta` via `LazyGridState.scrollBy` and recomputes target; animate hovered target (`scale 1.03f`, 2dp primary ring, drop hint) and emit tick haptic only when target id changes.
- [ ] On release/cancel: clear visuals and re-enable scroll; no target/self/off-screen cancels silently; valid target calls `viewModel.onPersonDropped(draggedId, targetId)` using resolved direction; rotation/cancel settles cleanly.

### Task 9: Routes, session wiring, and `MainScreen` plumbing

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/core/navigation/NavRoutes.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/main/AuthenticatedSession.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/main/MainScreen.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/folders/CollectionsTabContent.kt`

- [ ] Add `@Serializable data object PeopleRoute` and `@Serializable data class PersonDetailRoute(val personId: String)` to `NavRoutes.kt`.
- [ ] In `AuthenticatedSession`, instantiate session-scoped `PeopleViewModel` with `viewModel(key = "${userKey}_people", factory = container.peopleViewModelFactory())`; collect its people/loadState and pass `people`, `peopleLoading`, `onPersonClick`, `onViewAllPeopleClick`, `onRefreshPeople` through `MainScreen` into `CollectionsTabContent`. `CollectionsTabContent` derives the 150ms-delayed skeleton visibility locally from `peopleLoading`/`people.isEmpty()`.
- [ ] Register `composable<PeopleRoute>` rendering `PeopleOverviewScreen` with `mainUiState.serverUrl`/`isOnline`, `onPersonClick = { navController.navigate(PersonDetailRoute(it)) }`, back = pop; register a temporary minimal `composable<PersonDetailRoute>` placeholder (back arrow + message) so 8C clicks do not crash — 8D replaces it.
- [ ] Extend `CollectionsTabContent` with optional People params defaulting to `persistentListOf()`/`false`/no-ops (existing callers stay valid); in `MainScreen` trigger `onRefreshPeople()` via `LaunchedEffect` only when `MainDestination.COLLECTIONS` becomes active (no polling, repository dedupes).
- [ ] Verify compilation/imports after wiring; no behavior change to existing tabs/routes.

### Task 10: Collections People carousel UI

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/folders/CollectionsTabContent.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/people/PeopleComponents.kt` (add `PersonCollectionCard` if shared)

- [ ] Replace the `people_section` placeholder with `SectionHeader(title = "People", actionLabel = if (people.isNotEmpty()) "View all" else null, onActionClick = onViewAllPeopleClick)`.
- [ ] Non-empty: horizontal `LazyRow` (16dp horizontal padding, 8dp spacing) of `PersonCollectionCard` at the existing `106×146dp` carousel size, 16dp nested-card surface, ~72dp shared avatar with halo, centered name or italic `"Unnamed"`, photo count line, whole card opens `onPersonClick(person.id)` (even unnamed).
- [ ] Empty/loading: 4 same-size skeleton cards with circular placeholder + two text bars, shown only after ~150ms; keep cached row visible while refreshing. Empty success copy `"People will appear here after faces are detected and clustered on the server."`; no-cache error `"Couldn't load people. Tap to retry."` with `CloudOff` + retry; offline no-cache `"Connect to load people."` + retry, matching `PlaceholderSectionCard` styling.

### Task 11: Verification and quality gate

- [ ] Run `./gradlew :app:testDebugUnitTest` from `android/` and fix all failures.
- [ ] On device (Pixel 8 Pro portrait 448dp): verify 3 columns, avatar/name/count legibility, Unnamed pill-only rename hit area, named/background cards open person route, font scale 130–200%, light/dark/tablet 5–6 columns.
- [ ] Inline-name an unnamed person, clear a named person to Unnamed, type an existing name and both confirm and cancel the cascade merge; verify section movement/counts and failure cases with server offline.
- [ ] Drag via `adb shell input motionevent` (hold >500ms): drop on named, drop on unnamed, both-unnamed prompt, empty/self cancel, edge auto-scroll, rotation mid-drag; verify failed PATCH keeps dialog open and retry after failed merge does not repeat PATCH; verify TalkBack custom merge action and offline drag snackbar.
- [ ] Run `./gradlew spotlessApply` and `./gradlew qualityCheck`; fix lint/format failures. Confirm no server/web files changed.
