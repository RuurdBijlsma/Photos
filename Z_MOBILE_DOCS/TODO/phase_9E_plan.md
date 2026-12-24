# Phase 9E Completion Plan (Find Similar Images)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Finish phase 9E: fix the broken `SimilarSearchRoute` build, add the missing similarity seed chip strip, and add the 9E unit tests + quality gates the spec requires.

**Architecture:** Most of 9E is already committed (`02418742`). What remains is one broken composable block (invented `PendingScrollSignal` API), one missing UI feature (seed strip), and test/verification coverage. No new navigation, repositories, or ViewModels — everything hangs off existing 9B/9C infrastructure.

**Tech Stack:** Kotlin, Jetpack Compose, Coil 3 (`coil3.compose.AsyncImage`), Gradle (`android/`).

**Spec:** `Z_MOBILE_DOCS/TODO/phase_9.md` § 9E (lines 225–270).

## Global Constraints

- All commands run from `android/` unless stated otherwise.
- Quality gate: `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks` with `warningsAsErrors`, JVM unit tests, debug/release/benchmark builds).
- Never add `app/lint.xml` entries to silence findings — fix code (`android/AGENTS.md`).
- Commit messages use conventional prefixes (`feat:`, `fix:`, `refactor:`, `test:`) per root `AGENTS.md`.
- Do not touch `server/` or `web/` — the 9A backend/web work is already done and gated.
- Spec-pinned values: seed strip shows at most **8** thumbnails + a `+N` badge, tiles **65.dp**, image requests use `heightPx = 240`, clear button content description **"Clear similarity search"**, seed cap **50** (`SearchRepository.MAX_SIMILAR_SEED_IDS`).

## Current state (read before starting)

Committed on `02418742 "Similar images (half implemented)"` and **verified present**:

- `SimilarSearchRoute(mediaItemIds: String)` in `core/navigation/NavRoutes.kt`.
- `MainRoute` ViewerHost fix (dynamic `projectionSourceOverride`, source-routed hidden/scroll signals) — already done in 9C, `features/main/AuthenticatedSession.kt:531-535, 577-580`.
- `SimilarSearchRoute` destination in `AuthenticatedSession.kt` (~lines 1200–1320): entry-scoped `SearchViewModel` keyed `"${userKey}_similar_$entryId"`, seeded via `container.searchViewModelFactory(initialSimilarIds = seedIds)`, own `ViewerHost` with `projectionSourceOverride`, recursive `onFindSimilar`, `onJumpToTimeline`.
- Viewer overflow "Find similar images" in `ViewerTopBar.kt` / `ViewerChromeOverlay.kt` / `MediaViewerScreen.kt` with spec gating; `openFindSimilarFromViewer` + `navigateToSimilarSearch` (50-cap + snackbar) in `AuthenticatedSession.kt`; Bin excluded via `takeIf { source != ViewerSource.Bin }` and `!uiState.isBinMode`.
- Multi-select: `SelectionSummary.hasAnalyzedCloud`, `selectedAnalyzedCloudIdsOf` in `core/common/MediaSelectionController.kt`, "Find similar" action in `SelectionChrome.kt`, wired across Timeline/Main/Search/Album/Camera/DeviceFolder/Person screens.
- `SearchViewModel.onSearchTabOpened` executes the initial similar search once (guarded by `initialSimilarSearchExecuted`) and skips the placeholder suggestion.
- `SearchRepositoryImpl` maps similar-mode HTTP 404 → `SearchException.AnalysisNotReady`; `SearchViewModel` maps it to `"Analysis isn't ready for this item yet."` (`SearchViewModel.kt:886`).
- `ViewerStackStateTest` already covers `ViewerSource.Search` being dropped on process-death restore (spec's ViewerStackState test requirement: **already satisfied**, do not rewrite).

**Broken:** `:app:compileDebugKotlin` fails with compile errors only in the `SimilarSearchRoute` block at `AuthenticatedSession.kt:1276-1288` (verified: nothing else in the module fails) — it calls `pendingScrollSignal.mediaId` / `.consume()` (don't exist; real API is `requests: SharedFlow<String>` + `clear()`) and `scrollToMediaIfNeeded(listState = ...)` (it is a `LazyListState` extension, not a top-level function).

## Review Focus

Inputs/failure modes the spec implies that no task's tests exercise directly — each is pinned to a task below:

- Unowned shared-album or `LOCAL_ONLY` items in a selection must never reach `search_by_media_items` (server 404s them) → `selectedAnalyzedCloudIdsOf` test, Task 4.
- >50 selected IDs → capped to first 50 with snackbar; repository also caps defensively → on-device check, Task 5 (session lambda is not unit-testable).
- Missing embedding / analysis pending → clean 404 → "Analysis isn't ready for this item yet.", not a generic error or crash → `SearchViewModelTest`, Task 4.
- Offline → Find similar disabled in both viewer overflow and selection sheet, no request fired → `MediaMutationPolicyTest`, Task 2 + on-device, Task 5.
- Process death inside `SimilarSearchRoute` → route reconstructible from `mediaItemIds` arg; hosted viewer source dropped → covered by existing `ViewerStackStateTest` (verify it passes, Task 5); seed strip must survive reconstruction because seeds live in the route, not the ViewModel.

---

### Task 1: Fix the `SimilarSearchRoute` scroll-sync block and green the unit suite

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/main/AuthenticatedSession.kt:1276-1288`
- Test: `android/app/src/test/java/dev/ruurd/photos/core/common/MediaSelectionControllerTest.kt` (expected to need updates — see step 3)

**Interfaces:**
- Consumes: `PendingScrollSignal.requests: SharedFlow<String>` / `clear()` (`features/timeline/components/JustifiedMediaGrid.kt:122-143`); `suspend fun LazyListState.scrollToMediaIfNeeded(mediaId: String, layout: TimelineLayoutIndex, leadingItemCount: Int = 0): Boolean` (same file, line 97); pattern to mirror: `MainScreen.SearchPendingScrollEffect` (`features/main/MainScreen.kt:550-569`).
- Produces: a compiling `SimilarSearchRoute` whose viewer "Jump to Timeline"-style pending scrolls land on the similar grid.

- [ ] **Step 1: Replace the broken block**

In `AuthenticatedSession.kt`, inside `composable<SimilarSearchRoute>`'s `ViewerHost` content lambda, replace:

```kotlin
                    ) { _, entryHiddenMediaId, pendingScrollSignal ->
                        val pendingScrollId by pendingScrollSignal.mediaId.collectAsState()
                        val similarUiState by similarSearchViewModel.uiState.collectAsState()
                        LaunchedEffect(pendingScrollId, similarUiState.layout) {
                            val targetId = pendingScrollId ?: return@LaunchedEffect
                            if (similarUiState.layout.itemOffsets.isEmpty()) return@LaunchedEffect
                            scrollToMediaIfNeeded(
                                listState = similarListState,
                                layout = similarUiState.layout,
                                mediaId = targetId,
                            )
                            pendingScrollSignal.consume(targetId)
                        }
```

with the `SearchPendingScrollEffect` pattern:

```kotlin
                    ) { _, entryHiddenMediaId, pendingScrollSignal ->
                        val similarUiState by similarSearchViewModel.uiState.collectAsState()
                        val similarLayout by rememberUpdatedState(similarUiState.layout)
                        LaunchedEffect(pendingScrollSignal, similarUiState.isLoading) {
                            if (similarUiState.isLoading) return@LaunchedEffect
                            pendingScrollSignal.requests.collect { mediaId ->
                                similarListState.scrollToMediaIfNeeded(
                                    mediaId = mediaId,
                                    layout = similarLayout,
                                )
                                pendingScrollSignal.clear()
                            }
                        }
```

Add `import androidx.compose.runtime.rememberUpdatedState` (not yet imported; `LaunchedEffect` and the `scrollToMediaIfNeeded` extension import are already present).

- [ ] **Step 2: Verify compilation**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL (the errors at lines 1277–1287 are gone).

- [ ] **Step 3: Run the unit suite and repair HEAD-caused failures**

Run: `./gradlew :app:testDebugUnitTest`
Expected: `MediaSelectionControllerTest.selectionSummaryOf reflects mixed sync statuses and unowned shared album items` (`:106-141`) **fails — this is expected, not a broken build**: HEAD changed `selectionSummaryOf`'s early-exit (now also requires `hasAnalyzedCloud`) and added the field, but never touched the test, whose tiles produce `hasAnalyzedCloud = true` against default-false expectations. Update the test's expected `SelectionSummary` values to the new intended behavior. Do not revert production code; the new early-exit is what the 9E spec requires. Any OTHER failing test: investigate before changing anything.

- [ ] **Step 4: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/features/main/AuthenticatedSession.kt
# plus MediaSelectionControllerTest.kt (expected change per step 3)
git commit -m "fix: wire SimilarSearchRoute scroll sync to PendingScrollSignal requests"
```

### Task 2: Extract Find-similar viewer capability checks into `MediaMutationPolicy` (TDD)

The visibility logic currently lives inline in the `MediaViewerScreen` composable (untestable). The spec requires capability-check tests; `MediaMutationPolicy` is the established home for viewer action gating (`isReprocessVisible`, `isBackUpVisible`).

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/domain/model/MediaMutationPolicy.kt` (next to `isReprocessVisible`, line 112)
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerScreen.kt:567-572`
- Test: `android/app/src/test/java/dev/ruurd/photos/domain/model/MediaMutationPolicyTest.kt`

**Interfaces:**
- Produces (exact signatures):
  - `fun isFindSimilarVisible(item: TimelineMediaProjection?, isOwned: Boolean): Boolean`
  - `fun isFindSimilarEnabled(isOnline: Boolean, details: MediaDetails?): Boolean`
- Bin gating (`!uiState.isBinMode`) and callback presence (`onFindSimilar != null`) stay in `MediaViewerScreen` — they are UI wiring, not item capability. Do not move them into the policy.
- Style note: sibling policy functions take a non-null `item` and let callers null-check (`isReprocessVisible`, call site `MediaViewerScreen.kt:561-566`); `isFindSimilarVisible` deliberately takes a nullable `item` so the call site folds the null-check in. Accepted deviation, keep it.

- [ ] **Step 1: Write the failing tests**

In `MediaMutationPolicyTest.kt`, build projections the same way the existing tests in that file do, then add:

```kotlin
@Test
fun `isFindSimilarVisible requires owned analyzed cloud item`() {
    // owned + cloudId + hasThumbnails -> true
    // isOwned = false (unowned shared-album item) -> false
    // cloudId = null (LOCAL_ONLY) -> false
    // hasThumbnails = false -> false
    // item = null -> false
}

@Test
fun `isFindSimilarEnabled requires online and non-missing details`() {
    // isOnline = false -> false
    // details?.isMissing == true -> false
    // online, details present and not missing -> true
    // online, details = null -> true
}
```

(Assert each case with `assertTrue`/`assertFalse`; the comments are the case list, write them as real assertions. The file's `item()` helper hardcodes `hasThumbnails = true` (`:31`) — for the false-case use `item(...).copy(hasThumbnails = false)`; `TimelineMediaProjection` is a data class.)

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "*MediaMutationPolicyTest*"`
Expected: COMPILATION ERROR — `isFindSimilarVisible` / `isFindSimilarEnabled` unresolved.

- [ ] **Step 3: Implement the two policy functions**

In `MediaMutationPolicy.kt`:

```kotlin
    /**
     * Find similar needs an owned, analyzed cloud item: `search_by_media_items` scopes visual
     * analysis by `user_id` and 404s unowned items and items without embeddings.
     */
    fun isFindSimilarVisible(
        item: TimelineMediaProjection?,
        isOwned: Boolean,
    ): Boolean = item != null && item.cloudId != null && item.hasThumbnails && isOwned

    fun isFindSimilarEnabled(
        isOnline: Boolean,
        details: MediaDetails?,
    ): Boolean = isOnline && details?.isMissing != true
```

Then in `MediaViewerScreen.kt` replace the inline expressions with:

```kotlin
            val isFindSimilarVisible = !uiState.isBinMode &&
                onFindSimilar != null &&
                MediaMutationPolicy.isFindSimilarVisible(activeItem, isActiveOwned)
            val isFindSimilarEnabled = MediaMutationPolicy.isFindSimilarEnabled(isOnline, activeDetails)
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "*MediaMutationPolicyTest*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/domain/model/MediaMutationPolicy.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerScreen.kt android/app/src/test/java/dev/ruurd/photos/domain/model/MediaMutationPolicyTest.kt
git commit -m "refactor: extract find-similar viewer capability checks into MediaMutationPolicy"
```

### Task 3: Similarity seed chip strip in `SimilarSearchRoute`

The one missing 9E feature: spec (phase_9.md line 166, 242) — a compact horizontal strip of seed thumbnails (up to 8 + `+N`, matching web `SearchView.vue:265-293`) with a clear `×` that pops back. Only `SimilarSearchRoute` can show it (`SearchUiState.similarIds` is non-empty only there), so gate on `uiState.isSimilarMode`.

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/search/SimilarSeedStrip.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchScreen.kt:128-132` (chrome height) and the top `Column` after `SearchBarHeader` (~line 235)

**Interfaces:**
- Consumes: `SearchUiState.similarIds: ImmutableList<String>` (`SearchViewModel.kt:102`; `isLoading` `:104`, `serverUrl` `:110`, `isSimilarMode` `:120`), `SearchScreen`'s existing `onBack: () -> Unit` (in `SimilarSearchRoute` it is `navController.popBackStack()` — clearing seeds therefore pops the route, per spec).
- Produces: `val SimilarSeedStripHeight = 75.dp` and
  `@Composable fun SimilarSeedStrip(seedIds: ImmutableList<String>, baseUrl: String, onClear: () -> Unit, modifier: Modifier = Modifier)`.

- [ ] **Step 1: Create `SimilarSeedStrip.kt`**

Model the file on `SearchFilterChipsRow.kt` (same package, `Row` + `Modifier.horizontalScroll(rememberScrollState())`, fixed `height`, same 8.dp inter-item spacing as the chips row). Structure:

- `val SimilarSeedStripHeight = 75.dp` (65.dp tiles + 5.dp vertical padding).
- Root: `Row` with `fillMaxWidth().height(SimilarSeedStripHeight).horizontalScroll(...).background(MaterialTheme.colorScheme.background)` — the opaque background is required: both neighboring chrome elements paint it (`SearchBarHeader.kt:78`, `SearchFilterChipsRow.kt:101`) and the strip floats over `JustifiedMediaGrid`, so without it scrolled results bleed through the gaps. Also `verticalAlignment = Alignment.CenterVertically` and horizontal padding matching `SearchFilterChipsRow`.
- Tiles: `seedIds.take(8)`, each `remember(seedId, baseUrl)`-memoized:

```kotlin
val request = MediaImageRequests.previewRequest(
    context = context,
    localContentUri = null,
    cloudId = seedId,
    isVideo = false,
    hasThumbnails = true,
    baseUrl = baseUrl,
    heightPx = 240,
)
```

(seeds are always owned analyzed cloud items — the find-similar gate guarantees `hasThumbnails`; the cloud thumbnail endpoint keys on `cloudId` only, so `isVideo = false` is fine for video seeds too). Render in a `Surface(shape = RoundedCornerShape(PhotosRadii.Card), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(65.dp))` wrapping `AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())` — `coil3.compose.AsyncImage` as used in `SearchSuggestionsPanel.kt:256`.
- Overflow badge: if `seedIds.size > 8`, a `65.dp` circular `Surface` (`surfaceContainerHigh`) with bold `onSurface` text `"+${seedIds.size - 8}"`.
- Trailing: `IconButton(onClick = onClear)` with `Icons.Default.Close`, `contentDescription = "Clear similarity search"`.

- [ ] **Step 2: Wire into `SearchScreen.kt`**

Replace the chrome-height computation (lines 130-131; leave `topContentPadding` on line 132 unchanged — it derives from `chromeBarHeight`) with:

```kotlin
    val showSeedStrip = uiState.isSimilarMode
    val chromeBarHeight = SearchBarContentHeight +
        (if (showFilterChipsRow) SearchFilterChipsRowHeight else 0.dp) +
        (if (showSeedStrip) SimilarSeedStripHeight else 0.dp)
```

And inside the top `Column`, directly after the `SearchBarHeader(...)` call and before the `if (showFilterChipsRow)` block:

```kotlin
            if (showSeedStrip) {
                SimilarSeedStrip(
                    seedIds = uiState.similarIds,
                    baseUrl = uiState.serverUrl,
                    onClear = onBack,
                )
            }
```

Leave the suggestions panel `topPadding` unchanged (the filter chips row doesn't adjust it either — consistent overlay behavior).

- [ ] **Step 3: Verify**

Run: `./gradlew :app:compileDebugKotlin :app:lintDebug`
Expected: BUILD SUCCESSFUL, no new lint findings. (No unit test: the repo has no Compose UI test suite and the strip contains no pure logic; it is verified on-device in Task 5.)

- [ ] **Step 4: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/features/search/SimilarSeedStrip.kt android/app/src/main/java/dev/ruurd/photos/features/search/SearchScreen.kt
git commit -m "feat: add similarity seed strip to SimilarSearchRoute"
```

### Task 4: Add the missing 9E unit tests (similar-mode 404, analyzed-cloud selection)

**Files:**
- Test: `android/app/src/test/java/dev/ruurd/photos/features/search/SearchViewModelTest.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/core/common/MediaSelectionControllerTest.kt`

**Interfaces:**
- Consumes: `FakeSearchRepository(searchHandler = ...)` (`SearchViewModelTest.kt:540`), `createViewModel(searchRepository = ..., initialSimilarIds = ...)` (line 499); `SearchException.AnalysisNotReady` (`domain/model/SearchModels.kt:176`); `selectedAnalyzedCloudIdsOf(layout, selectedIds, unownedIds = emptySet(), limit = Int.MAX_VALUE)` (`MediaSelectionController.kt`).
- Produces: regression coverage for the spec's 9E verification bullets. (`ViewerStackState` process-death coverage already exists; the placeholder-skip test `onSearchTabOpened refreshes placeholder once and skips in similar mode` already exists at line 93 — do not duplicate either.)

- [ ] **Step 1: Add the similar-mode 404 test**

In `SearchViewModelTest.kt`:

```kotlin
@Test
fun `similar search surfaces friendly AnalysisNotReady message on 404`() = testScope.runTest {
    val repo = FakeSearchRepository(
        searchHandler = { _, _, _, _ -> Result.failure(SearchException.AnalysisNotReady()) },
    )
    val vm = createViewModel(searchRepository = repo, initialSimilarIds = listOf("seed1"))
    // REQUIRED: uiState is stateIn(..., WhileSubscribed(5_000)) — without a subscriber the
    // upstream combine never runs and uiState.value stays the initial value. Same collector
    // idiom as the existing tests (e.g. SearchViewModelTest.kt:483-491).
    val stateJob = launch { vm.uiState.collect {} }
    runCurrent()
    vm.onSearchTabOpened()
    runCurrent()
    assertEquals("Analysis isn't ready for this item yet.", vm.uiState.value.errorMessage)
    assertEquals(SearchContentState.ERROR, vm.uiState.value.contentState)
    stateJob.cancel()
}
```

(`onSearchTabOpened` triggers the initial similar search via the HEAD-commit change; `executeSearch` sets `hasSearched` before the request, writes `errorMessageState` on failure (`SearchViewModel.kt:892`), and `resolveContentState` yields `ERROR` for any `errorMessage != null` with zero items.)

- [ ] **Step 2: Add selection tests**

In `MediaSelectionControllerTest.kt`, build tiles/layouts with the same helpers as `selectionSummaryOf reflects mixed sync statuses and unowned shared album items` (line 106) — but note its `projection()` helper derives `hasThumbnails = syncStatus != LOCAL_ONLY` (`:31`), so extend the helper with a `hasThumbnails: Boolean = true` parameter (or use `.copy(...)`) to express the owned-but-unanalyzed case. Then add:

```kotlin
@Test
fun `hasAnalyzedCloud requires an owned cloud item with thumbnails`() {
    // owned + cloudId + hasThumbnails selected -> summary.hasAnalyzedCloud == true
    // owned + cloudId, hasThumbnails == false -> false
    // unowned id (in unownedIds) + hasThumbnails -> false
}

@Test
fun `selectedAnalyzedCloudIdsOf returns owned analyzed cloud ids in visual order`() {
    // Visual order: [owned+thumbs "c1", unowned "u1", LOCAL_ONLY, owned-no-thumbs, owned+thumbs "c1" (dup), owned+thumbs "c2"]
    // all selected, unownedIds = {"u1"} -> listOf("c1", "c2")   (unowned excluded, dup cloudId deduped,
    //                                                             LOCAL_ONLY and no-thumbnail tiles skipped)
    // limit = 1 -> listOf("c1")
    // empty selectedIds -> emptyList()
}
```

- [ ] **Step 3: Run the tests**

Run: `./gradlew :app:testDebugUnitTest --tests "*SearchViewModelTest*" --tests "*MediaSelectionControllerTest*"`
Expected: PASS. If the 404 test fails: first verify the `stateJob` collector is present (the `WhileSubscribed` upstream is the usual culprit, not timing); only then advance with additional `runCurrent()` calls. Do not change production code — the mapping already exists.

- [ ] **Step 4: Commit**

```bash
git add android/app/src/test/java/dev/ruurd/photos/features/search/SearchViewModelTest.kt android/app/src/test/java/dev/ruurd/photos/core/common/MediaSelectionControllerTest.kt
git commit -m "test: cover find-similar 404 handling and analyzed-cloud selection"
```

### Task 5: Quality gate + on-device verification

**Files:** none (verification only).

- [ ] **Step 1: Full quality gate**

Run: `./gradlew qualityCheck`
Expected: BUILD SUCCESSFUL — Spotless, lint (warningsAsErrors + compose rules), all JVM tests, all build variants. Fix any findings in code; never in `app/lint.xml`. Run `./gradlew spotlessApply` first if formatting fails.

- [ ] **Step 2: Confirm the existing process-death test still passes**

Run: `./gradlew :app:testDebugUnitTest --tests "*ViewerStackStateTest*"`
Expected: PASS (covers `ViewerSource.Search` dropped on restore — spec requirement already satisfied by 9C).

- [ ] **Step 3: On-device checklist (spec lines 260-267, 9E subset)**

With a signed-in device, verified backend, and a library containing analyzed + unanalyzed items:

1. Find similar from the viewer `⋮` menu on Timeline, Album, Camera, Person, and Search results; from Search it re-pushes recursively.
2. Predictive/system back returns directly to the exact suspended source viewer or detail screen.
3. Seed strip: shows up to 8 thumbnails + `+N` for larger selections; `×` pops back to the source screen; tiles render (no broken placeholders) for photo and video seeds.
4. "Find similar images" hidden in Bin, for unowned shared-album items, `LOCAL_ONLY` items, and items without thumbnails; disabled when offline or details missing.
5. Item whose analysis/embedding is missing → friendly "Analysis isn't ready for this item yet." snackbar/empty state, no crash, no 500-style error.
6. Selecting >50 analyzed items → snackbar "Finding similar images for the first 50 selected items." and only 50 seeds.
7. Multi-select "Find similar" on each of the six screens produces the same route with the selected owned analyzed IDs (visual order, unowned excluded).

- [ ] **Step 4: Done**

No commit (verification only). If step 3 uncovers a defect, fix it in the owning task's file and re-run `./gradlew qualityCheck`.

---

## Self-review notes

- Spec 9E coverage: route/ViewerHost wiring (done at HEAD + Task 1), seed strip (Task 3), viewer action (done + Task 2 tests), multi-select (done + Task 4 tests), verification bullets (Tasks 2/4/5). The 9A backend/web gates are historical (already shipped) and intentionally excluded.
- Known deliberate omissions: `openFindSimilarFromViewer` does not call `flushPendingRotation()` (spec says "if desired"); the suggestions-panel `topPadding` ignores the seed strip height (consistent with the filter chips row); "hidden in Bin" (spec verification bullet) has no unit test — Bin gating is UI wiring (`!uiState.isBinMode` + `takeIf { source != ViewerSource.Bin }`) covered only by the on-device checklist, a partial deviation from the spec's verification bullet.
- `SearchViewModel.selectedAnalyzedCloudIds()` / `TimelineViewModel`'s omit `unownedIds` — consistent with their `selectionSummary()` (own-library grids have no unowned items); `AlbumDetailViewModel` passes them. No change needed.
