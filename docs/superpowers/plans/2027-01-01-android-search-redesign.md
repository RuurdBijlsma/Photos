# Android Search Redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Reshape the Android search screen into a bottom-pill, Material 3, Google Photos-style experience with a useful zero-query landing screen, polished suggestions, a sort header, and filter sheet polish — without changing search functionality or server/web contracts.

**Architecture:** Pure Compose restructure of `features/search` plus one small `SearchViewModel`/`SearchModels` data addition for the landing people strip. The bottom search bar and slim top bar are stateless composables; the ViewModel exposes existing state (`isSuggestionsFocused`, `activeQuery`, `hasSearched`, `isLoading`, `landingPeople`) and existing callbacks remain the only mutation paths. MainScreen only changes bottom inset/snackbar/nav-pill visibility for the SEARCH destination.

**Tech Stack:** Kotlin, Jetpack Compose, Material 3 (dynamic color), kotlinx-collections-immutable, Coil 3, JUnit 4 + kotlinx-coroutines-test.

**Spec:** `docs/superpowers/specs/2027-01-01-android-search-redesign.md`

## Global Constraints

- Branch: `mobile-app`; commit messages use conventional prefixes (`feat:`, `refactor:`, `test:`); one commit per task.
- Android-only changes. Do not modify `server/`, `web/`, migrations, protos, or `.sqlx`; do not run `update_sqlx.ps1` or the web perf suite.
- No new dependencies. `androidx.compose.material.icons.extended` is already present.
- No search query/backend behavior changes. No new network calls except the session-cached `PeopleRepository.ensurePeopleLoaded()` triggered from `onSearchTabOpened()`.
- `SearchViewModel.init` must stay network-free.
- Keep existing offsets/dimensions: `SearchFilterChipsRowHeight = 48.dp`, `SimilarSeedStripHeight = 75.dp`, `PhotosTopBarHeight = 56.dp`, `FloatingBottomNavHeight = 86.dp`. New pinned constants: `SearchTopBarHeight = 56.dp`, `SearchBottomBarHeight = 80.dp`, `SearchSortHeaderHeight = 48.dp`.
- Strings use curly quotes `“ ”` exactly where the existing placeholder uses them.
- Run Gradle from `android/` using the wrapper (`./gradlew`). Final gate is `./gradlew qualityCheck` (Spotless, lint warnings-as-errors, Compose lint, JVM unit tests, builds).
- Do not leave unused imports/params after removing `SearchBarHeader.kt` or the sort pill (lint fails on warnings).

## Review Focus

1. **IME + bottom pill + suggestions overlay:** focusing the pill with the keyboard closing/opening must keep the pill above the IME, keep the suggestions list between top bar and pill, and preserve back precedence (dismiss selection → dismiss suggestions → leave search).
2. **Selection mode and similar-seed mode over the new chrome:** the bottom search bar must be hidden while `SelectionChrome` is visible; the grid inset must switch to `SelectionBottomSheetPeekHeight`; `SimilarSeedStrip` and active-filter chips must sit below the slim top bar without overlap; the month date pill and pull-to-refresh indicator must stay under the chrome.
3. **Idle/landing transitions and offline/filter-ranges gaps:** clearing a query returns to landing without extra network calls; when `filterRanges` is null or the latest month is absent, shortcuts degrade gracefully (no month row, no crash); tapping a person shortcut runs a filter-only browse.
4. **Sort header edge cases:** filter-only browse never shows the sort menu; similar mode and query results do; switching sort still re-runs search and flips grouping (flat vs month headers).
5. **Snackbar and bottom padding on Search:** snackbars clear the bottom pill, grid content is never hidden permanently under the pill, and the landing screen's bottom scroll padding equals the search bottom inset.

---

## File Structure

- Create `android/app/src/main/java/dev/ruurd/photos/features/search/SearchBottomBar.kt` — bottom pill + placeholder helper + `SearchBottomBarHeight`.
- Create `android/app/src/main/java/dev/ruurd/photos/features/search/SearchTopBar.kt` — slim top app bar + `SearchTopBarHeight`.
- Delete `android/app/src/main/java/dev/ruurd/photos/features/search/SearchBarHeader.kt` (Task 2).
- Create `android/app/src/main/java/dev/ruurd/photos/features/search/SearchSortHeader.kt` — "Most relevant"/"Most recent" header + dropdown menu + `sortHeaderLabel`.
- Create `android/app/src/main/java/dev/ruurd/photos/features/search/SearchLandingContent.kt` — zero-query landing UI.
- Modify `android/app/src/main/java/dev/ruurd/photos/features/search/SearchScreen.kt` — layout restructure, landing switch, sort header, progress, callbacks.
- Modify `android/app/src/main/java/dev/ruurd/photos/features/search/SearchSuggestionsPanel.kt` — window-inset insets, `Search "…"` row, tonal icons, chevrons.
- Modify `android/app/src/main/java/dev/ruurd/photos/features/search/SearchFilterChipsRow.kt` — remove sort pill, keep removable filter chips.
- Modify `android/app/src/main/java/dev/ruurd/photos/features/search/SearchFilterSheet.kt` — tonal chips, footer surface, date presets.
- Modify `android/app/src/main/java/dev/ruurd/photos/features/main/MainScreen.kt` — hide nav pill on SEARCH, search bottom inset, snackbar offset.
- Modify `android/app/src/main/java/dev/ruurd/photos/domain/model/SearchModels.kt` — landing helper functions, `SearchDatePreset`.
- Modify `android/app/src/main/java/dev/ruurd/photos/features/search/SearchViewModel.kt` — `landingPeople` in ui state, lazy people load.
- Tests: `features/search/SearchBarTextTest.kt` (new), `features/search/SearchSortHeaderTest.kt` (new), `domain/model/SearchLandingModelsTest.kt` (new), `domain/model/SearchDatePresetsTest.kt` (new), `features/search/SearchViewModelTest.kt` (modify).

---

### Task 1: Search bar composables and placeholder helper

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchBottomBar.kt`
- Create: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchTopBar.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/features/search/SearchBarTextTest.kt`

**Interfaces:**
- Consumes: existing `SearchBarHeader` layout/behaviour as reference only (do not delete it yet).
- Produces:
  - `val SearchBottomBarHeight = 80.dp` (in `SearchBottomBar.kt`)
  - `val SearchTopBarHeight = 56.dp` (in `SearchTopBar.kt`)
  - `internal fun searchPlaceholderText(placeholderSuggestion: String?): String`
  - `@Composable fun SearchBottomBar(query: String, placeholderSuggestion: String?, isFocused: Boolean, focusRequester: FocusRequester, onQueryChange: (String) -> Unit, onFocusChange: (Boolean) -> Unit, onSearchSubmit: () -> Unit, onClearQuery: () -> Unit, activeFilterCount: Int, onOpenFilters: () -> Unit, modifier: Modifier = Modifier)`
  - `@Composable fun SearchTopBar(title: String?, statusBarHeight: Dp, onBack: () -> Unit, modifier: Modifier = Modifier)`

- [ ] **Step 1: Write the failing placeholder tests**

Create `SearchBarTextTest.kt`:

```kotlin
package dev.ruurd.photos.features.search

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchBarTextTest {
    @Test
    fun `placeholder quotes trimmed suggestion`() {
        assertEquals("Search “colourful sunsets”", searchPlaceholderText("  colourful sunsets "))
    }

    @Test
    fun `placeholder falls back when suggestion is blank or null`() {
        assertEquals("Search photos", searchPlaceholderText(null))
        assertEquals("Search photos", searchPlaceholderText("   "))
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.features.search.SearchBarTextTest"`
Expected: compilation FAIL with unresolved reference `searchPlaceholderText`.

- [ ] **Step 3: Implement `SearchBottomBar.kt`**

Create the file with package `dev.ruurd.photos.features.search`:

- `val SearchBottomBarHeight = 80.dp`.
- `searchPlaceholderText(placeholderSuggestion: String?): String` reproduces the current placeholder logic exactly:
  trim, take if non-empty, `"Search “$it”"` else `"Search photos"`.
- `SearchBottomBar` renders a `Box` (`fillMaxWidth().height(SearchBottomBarHeight).padding(horizontal = 8.dp)`) containing a `Row(verticalAlignment = CenterVertically)`:
  - Pill `Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp, modifier = Modifier.weight(1f).height(56.dp))` with the existing inner `Row` (`padding(start = 16.dp, end = 4.dp)`): search icon, 10dp spacer, `Box(weight(1f))` containing placeholder `Text` and `BasicTextField` (same keyboard options/actions/focusRequester/onFocusChanged as current `SearchBarHeader`), clear `IconButton` when `query.isNotEmpty()`, and a submit `IconButton` when `isFocused && query.isNotEmpty()` using `Icons.AutoMirrored.Filled.Send`, `contentDescription = "Search"`, calling `onSearchSubmit`.
  - Keep `LaunchedEffect(isFocused) { if (!isFocused) focusManager.clearFocus(force = true) }` from `SearchBarHeader`.
  - Trailing tune `IconButton` with the existing `BadgedBox`/`Badge`/`Icons.Default.Tune` logic (`activeFilterCount`, `onOpenFilters`).
- Do not draw an opaque strip behind the bar; it floats over the grid.

- [ ] **Step 4: Implement `SearchTopBar.kt`**

Create the file with package `dev.ruurd.photos.features.search`:

- `val SearchTopBarHeight = 56.dp`.
- `SearchTopBar` renders `Box(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(top = statusBarHeight).height(SearchTopBarHeight))` with a `Row(verticalAlignment = CenterVertically)`: back `IconButton` (`Icons.AutoMirrored.Filled.ArrowBack`, `contentDescription = "Back"`, `tint = onSurface`) and, when `title != null`, `Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp, end = 16.dp))`.

- [ ] **Step 5: Run the tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.features.search.SearchBarTextTest"`
Expected: PASS.

- [ ] **Step 6: Compile and commit**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL (old `SearchBarHeader.kt` still compiles, nothing references the new files yet).

```bash
git add android/app/src/main/java/dev/ruurd/photos/features/search/SearchBottomBar.kt android/app/src/main/java/dev/ruurd/photos/features/search/SearchTopBar.kt android/app/src/test/java/dev/ruurd/photos/features/search/SearchBarTextTest.kt
git commit -m "feat: add bottom search bar and slim top bar composables"
```

---

### Task 2: Chrome integration in SearchScreen, MainScreen, and suggestions inset

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchScreen.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/main/MainScreen.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchSuggestionsPanel.kt`
- Delete: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchBarHeader.kt`

**Interfaces:**
- Consumes: `SearchTopBar`, `SearchTopBarHeight`, `SearchBottomBar`, `SearchBottomBarHeight` from Task 1.
- Produces: Search destination layout contract — MainScreen passes `bottomInset = navBarBottom + (SelectionBottomSheetPeekHeight | SearchBottomBarHeight)`; SearchScreen consumes `bottomInset` unchanged.

- [ ] **Step 1: Update `MainScreen.kt`**

Import `dev.ruurd.photos.features.search.SearchBottomBarHeight`. Change:

```kotlin
val bottomInset = navBarBottom + when {
    uiState.destination == MainDestination.SEARCH ->
        if (isSearchSelectionMode) SelectionBottomSheetPeekHeight else SearchBottomBarHeight
    isAnySelectionMode -> SelectionBottomSheetPeekHeight
    else -> FloatingBottomNavHeight
}
```

Snackbar bottom padding becomes:

```kotlin
bottom = when {
    isAnySelectionMode -> SelectionBottomSheetPeekHeight + 4.dp
    isImeVisible -> 8.dp
    uiState.destination == MainDestination.SEARCH -> SearchBottomBarHeight + 4.dp
    else -> FloatingBottomNavHeight + 4.dp
},
```

Nav pill visibility becomes `if (!isAnySelectionMode && !isImeVisible && uiState.destination != MainDestination.SEARCH)` and drop the `showSearchButton = uiState.destination != MainDestination.SEARCH` argument (the default `true` is always correct there).

- [ ] **Step 2: Restructure `SearchScreen.kt` layout**

Remove the `SearchBarHeader` import and the top `Column` wrapper that hosted it. New `Box` child order (back to front):

1. `JustifiedMediaGrid` (unchanged content) with `contentPadding = PaddingValues(top = topContentPadding, bottom = bottomInset)`, `topBarHeight = chromeBarHeight`, `datePillTopPadding = topContentPadding`.
2. `SearchSuggestionsPanel` (when `uiState.isSuggestionsFocused`) with `topPadding = statusBarHeight + SearchTopBarHeight`, `bottomPadding = SearchBottomBarHeight` (replaces the old `bottomInset`).
3. `SearchTopBar` aligned `TopCenter`:
   ```kotlin
   SearchTopBar(
       title = uiState.activeQuery.takeIf { !uiState.isSuggestionsFocused && it.isNotBlank() },
       statusBarHeight = statusBarHeight,
       onBack = {
           if (uiState.isSuggestionsFocused) {
               viewModel.dismissSuggestions()
           } else {
               onBack()
           }
       },
       modifier = Modifier.align(Alignment.TopCenter),
   )
   ```
4. Overlay `Column` aligned `TopCenter` with `Modifier.fillMaxWidth().padding(top = statusBarHeight + SearchTopBarHeight)` containing, in order, `SimilarSeedStrip` (when `showSeedStrip`) and `SearchFilterChipsRow` (when `showFilterChipsRow`). Keep their existing parameters for now (sort params are removed in Task 3).
5. `SearchBottomBar` when `!isSelectionMode`, aligned `BottomCenter`:
   ```kotlin
   SearchBottomBar(
       query = uiState.queryText,
       placeholderSuggestion = uiState.placeholderSuggestion,
       isFocused = uiState.isSuggestionsFocused,
       focusRequester = focusRequester,
       onQueryChange = viewModel::onQueryChanged,
       onFocusChange = viewModel::onSuggestionsFocusChanged,
       onSearchSubmit = viewModel::submitSearch,
       onClearQuery = viewModel::clearQuery,
       activeFilterCount = uiState.filters.activeFilterCount,
       onOpenFilters = openFilters,
       modifier = Modifier
           .align(Alignment.BottomCenter)
           .windowInsetsPadding(
               WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom),
           ),
   )
   ```
6. Existing filter sheet and `SelectionChrome` stay last.

Update `chromeBarHeight` to use `SearchTopBarHeight` instead of `SearchBarContentHeight`:
```kotlin
val chromeBarHeight = SearchTopBarHeight +
    (if (showFilterChipsRow) SearchFilterChipsRowHeight else 0.dp) +
    (if (showSeedStrip) SimilarSeedStripHeight else 0.dp)
```

- [ ] **Step 3: Update `SearchSuggestionsPanel.kt` window insets**

Replace `Modifier.imePadding()` on the `LazyColumn` with:

```kotlin
.windowInsetsPadding(
    WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom),
)
```

Add the needed `androidx.compose.foundation.layout` imports (`WindowInsets`, `WindowInsetsSides`, `only`, `union`, `windowInsetsPadding`) and remove the `imePadding` import.

- [ ] **Step 4: Delete `SearchBarHeader.kt`**

```bash
git rm android/app/src/main/java/dev/ruurd/photos/features/search/SearchBarHeader.kt
```

- [ ] **Step 5: Verify compilation**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL, no unresolved references and no unused imports (Spotless/lint run in Task 8; run `./gradlew spotlessApply` from `android/` before committing if needed).

- [ ] **Step 6: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/features/search/SearchScreen.kt android/app/src/main/java/dev/ruurd/photos/features/search/SearchSuggestionsPanel.kt android/app/src/main/java/dev/ruurd/photos/features/main/MainScreen.kt
git commit -m "feat: move Android search bar to the bottom and hide nav pill on search"
```

---

### Task 3: Results sort header, chip cleanup, and linear progress

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchSortHeader.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchFilterChipsRow.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchScreen.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/features/search/SearchSortHeaderTest.kt`

**Interfaces:**
- Consumes: `SearchSortBy` (`Relevancy`, `Date`), `SearchUiState.effectiveSortBy`, `SearchUiState.isFilterOnlyBrowse`, `SearchUiState.hasSearched`, `SearchUiState.isLoading`, `SearchUiState.itemCount`, `SearchViewModel.setSortBy`, `JustifiedMediaGrid.leadingContent`.
- Produces:
  - `val SearchSortHeaderHeight = 48.dp`
  - `internal fun sortHeaderLabel(sortBy: SearchSortBy): String` — `Relevancy` → `"Most relevant"`, `Date` → `"Most recent"`.
  - `@Composable fun SearchSortHeader(effectiveSortBy: SearchSortBy, onSortByChange: (SearchSortBy) -> Unit, modifier: Modifier = Modifier)`
  - `SearchFilterChipsRow(filters, filterRanges, onClearDateFilter, onClearMediaTypeFilter, onClearPeopleFilter, onClearCountriesFilter, onClearNegativeQueryFilter, onClearAllFilters, onOpenFilters, modifier = Modifier)` (sort parameters removed).

- [ ] **Step 1: Write the failing sort label test**

Create `SearchSortHeaderTest.kt`:

```kotlin
package dev.ruurd.photos.features.search

import dev.ruurd.photos.core.network.dto.SearchSortBy
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchSortHeaderTest {
    @Test
    fun `relevancy is labelled Most relevant`() {
        assertEquals("Most relevant", sortHeaderLabel(SearchSortBy.Relevancy))
    }

    @Test
    fun `date is labelled Most recent`() {
        assertEquals("Most recent", sortHeaderLabel(SearchSortBy.Date))
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.features.search.SearchSortHeaderTest"`
Expected: compilation FAIL with unresolved reference `sortHeaderLabel`.

- [ ] **Step 3: Implement `SearchSortHeader.kt`**

- `val SearchSortHeaderHeight = 48.dp`.
- `sortHeaderLabel` as above.
- `SearchSortHeader` renders a `Box` containing a `Row` (`fillMaxWidth().height(SearchSortHeaderHeight).clip(CircleShape).clickable { expanded = true }.padding(horizontal = 16.dp)`) with the label (`MaterialTheme.typography.titleMedium`, `FontWeight.SemiBold`) and `Icon(Icons.Default.ArrowDropDown, contentDescription = "Change sort order")`; tapping opens a Material 3 `DropdownMenu(expanded, onDismissRequest = { expanded = false })` with two `DropdownMenuItem`s: `"Most relevant"` → `onSortByChange(SearchSortBy.Relevancy)` and `"Most recent"` → `onSortByChange(SearchSortBy.Date)`, each closing the menu.

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.features.search.SearchSortHeaderTest"`
Expected: PASS.

- [ ] **Step 5: Clean up `SearchFilterChipsRow.kt`**

Delete `SortTogglePill`, the parameters `effectiveSortBy`, `isFilterOnlyBrowse`, `showSortToggle`, `onSortByChange`, and the unused imports (`Lock`, `SwapVert`, `AssistChip`, `FilterChip`). Keep the chip height, removable chips, and `"Clear all"` when more than one chip group is active. Update the KDoc to describe only active-filter chips.

- [ ] **Step 6: Wire `SearchScreen.kt`**

- Add `leadingContent` to `JustifiedMediaGrid`:
  ```kotlin
  leadingContent = if (uiState.hasSearched && !uiState.isFilterOnlyBrowse) {
      {
          SearchSortHeader(
              effectiveSortBy = uiState.effectiveSortBy,
              onSortByChange = viewModel::setSortBy,
          )
      }
  } else {
      null
  },
  ```
- Change `showFilterChipsRow` to `!uiState.isSuggestionsFocused && uiState.filters.hasActiveFilters`.
- Update the `SearchFilterChipsRow` call: drop the removed sort parameters, keep the clear callbacks and `onOpenFilters`.
- Append to the top overlay `Column`:
  ```kotlin
  if (uiState.isLoading && uiState.itemCount > 0) {
      LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
  }
  ```

- [ ] **Step 7: Verify and commit**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.features.search.SearchSortHeaderTest"` and `./gradlew :app:compileDebugKotlin`
Expected: PASS / BUILD SUCCESSFUL.

```bash
git add android/app/src/main/java/dev/ruurd/photos/features/search/SearchSortHeader.kt android/app/src/main/java/dev/ruurd/photos/features/search/SearchFilterChipsRow.kt android/app/src/main/java/dev/ruurd/photos/features/search/SearchScreen.kt android/app/src/test/java/dev/ruurd/photos/features/search/SearchSortHeaderTest.kt
git commit -m "feat: replace sort chip with results sort header and progress bar"
```

---

### Task 4: Landing helpers and ViewModel people flow

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/domain/model/SearchModels.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchViewModel.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/domain/model/SearchLandingModelsTest.kt`
- Modify: `android/app/src/test/java/dev/ruurd/photos/features/search/SearchViewModelTest.kt`

**Interfaces:**
- Consumes: `Person` (`id`, `name`, `isUnnamed`, `mainClusterId`), `PeopleRepository.people`, `PeopleRepository.hasLoadedPeople`, `PeopleRepository.ensurePeopleLoaded()`.
- Produces:
  - `const val MAX_LANDING_PEOPLE = 20`
  - `fun landingPeopleFrom(people: ImmutableList<Person>, max: Int = MAX_LANDING_PEOPLE): ImmutableList<Person>`
  - `fun searchMonthLabel(month: YearMonth): String` (Locale.US `"MMMM yyyy"`, e.g. `"December 2025"`)
  - `fun searchMonthFilter(month: YearMonth): SearchFilters` (start = first day, end = last day, default granularity)
  - `fun mediaTypeFilters(mediaType: SearchMediaType): SearchFilters`
  - `SearchUiState.landingPeople: ImmutableList<Person>` (default `persistentListOf()`)
  - `SearchViewModel.onSearchTabOpened()` now also triggers `peopleRepository.ensurePeopleLoaded()` when `peopleRepository != null && !peopleRepository.hasLoadedPeople` (after the similar-mode early return).

- [ ] **Step 1: Write the failing landing model tests**

Create `domain/model/SearchLandingModelsTest.kt`:

```kotlin
package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.network.dto.SearchMediaType
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class SearchLandingModelsTest {
    @Test
    fun `landing people drops unnamed people and keeps order`() {
        val people = persistentListOf(
            Person("p1", "Alice", 10, "c1", persistentListOf()),
            Person("p2", null, 5, "c2", persistentListOf()),
            Person("p3", "Bob", 3, null, persistentListOf()),
            Person("p4", "   ", 1, null, persistentListOf()),
        )
        assertEquals(listOf("p1", "p3"), landingPeopleFrom(people, max = 20).map { it.id })
    }

    @Test
    fun `landing people caps at max`() {
        val people = (1..5)
            .map { Person("p$it", "Person $it", it, null, persistentListOf()) }
            .toImmutableList()
        assertEquals(listOf("p1", "p2"), landingPeopleFrom(people, max = 2).map { it.id })
    }

    @Test
    fun `month label uses full month name and year`() {
        assertEquals("December 2025", searchMonthLabel(YearMonth.of(2025, 12)))
    }

    @Test
    fun `month filter covers whole month`() {
        assertEquals(
            SearchFilters(
                startDate = LocalDate.of(2025, 12, 1),
                endDate = LocalDate.of(2025, 12, 31),
            ),
            searchMonthFilter(YearMonth.of(2025, 12)),
        )
    }

    @Test
    fun `media type filter maps video and panorama`() {
        assertEquals(
            SearchFilters(mediaType = SearchMediaType.Video),
            mediaTypeFilters(SearchMediaType.Video),
        )
        assertEquals(
            SearchFilters(mediaType = SearchMediaType.Panorama),
            mediaTypeFilters(SearchMediaType.Panorama),
        )
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.domain.model.SearchLandingModelsTest"`
Expected: compilation FAIL with unresolved references to the four new functions.

- [ ] **Step 3: Implement the helpers in `SearchModels.kt`**

Add to `domain/model/SearchModels.kt` (imports `java.util.Locale`):

```kotlin
const val MAX_LANDING_PEOPLE = 20

fun landingPeopleFrom(
    people: ImmutableList<Person>,
    max: Int = MAX_LANDING_PEOPLE,
): ImmutableList<Person> = people
    .asSequence()
    .filter { !it.isUnnamed }
    .take(max)
    .toList()
    .toImmutableList()

private val LANDING_MONTH_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)

fun searchMonthLabel(month: YearMonth): String = month.atDay(1).format(LANDING_MONTH_FORMATTER)

fun searchMonthFilter(month: YearMonth): SearchFilters = SearchFilters(
    startDate = month.atDay(1),
    endDate = month.atEndOfMonth(),
)

fun mediaTypeFilters(mediaType: SearchMediaType): SearchFilters = SearchFilters(mediaType = mediaType)
```

- [ ] **Step 4: Run the landing model tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.domain.model.SearchLandingModelsTest"`
Expected: PASS.

- [ ] **Step 5: Write failing ViewModel tests**

In `SearchViewModelTest.kt`:

- Add imports `dev.ruurd.photos.domain.model.PeopleLoadState`, `dev.ruurd.photos.domain.model.Person`, `dev.ruurd.photos.domain.repository.PeopleRepository`, `dev.ruurd.photos.testing.FakePeopleRepository`.
- Extend the private `createViewModel` helper with `peopleRepository: PeopleRepository? = null` and pass `peopleRepository = peopleRepository` to `SearchViewModel(...)`.
- Add tests:

```kotlin
@Test
fun `onSearchTabOpened loads people once when not yet loaded`() = testScope.runTest {
    val peopleRepo = FakePeopleRepository()
    val vm = createViewModel(peopleRepository = peopleRepo)
    vm.onSearchTabOpened()
    runCurrent()
    assertEquals(1, peopleRepo.ensurePeopleLoadedCalls)

    peopleRepo.peopleLoadState.value = PeopleLoadState.Loaded
    createViewModel(peopleRepository = peopleRepo).onSearchTabOpened()
    runCurrent()
    assertEquals(1, peopleRepo.ensurePeopleLoadedCalls)
}

@Test
fun `similar mode does not load people`() = testScope.runTest {
    val peopleRepo = FakePeopleRepository()
    val vm = createViewModel(
        searchRepository = FakeSearchRepository(),
        initialSimilarIds = listOf("seed1"),
        peopleRepository = peopleRepo,
    )
    vm.onSearchTabOpened()
    runCurrent()
    assertEquals(0, peopleRepo.ensurePeopleLoadedCalls)
}

@Test
fun `landing people exposes named people from repository`() = testScope.runTest {
    val peopleRepo = FakePeopleRepository()
    val vm = createViewModel(peopleRepository = peopleRepo)
    val stateJob = launch { vm.uiState.collect {} }
    runCurrent()

    peopleRepo.people.value = persistentListOf(
        Person("p1", "Alice", 10, "c1", persistentListOf()),
        Person("p2", null, 5, "c2", persistentListOf()),
    )
    runCurrent()
    assertEquals(listOf("p1"), vm.uiState.value.landingPeople.map { it.id })
    stateJob.cancel()
}
```

- [ ] **Step 6: Run them to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.features.search.SearchViewModelTest"`
Expected: FAIL / compilation error for missing `landingPeople` and `peopleRepository` helper parameter.

- [ ] **Step 7: Implement the ViewModel changes**

In `SearchViewModel.kt`:

- Add `val landingPeople: ImmutableList<Person> = persistentListOf()` to `SearchUiState`.
- Add a flow `private val peopleFlow: Flow<ImmutableList<Person>> = peopleRepository?.people ?: MutableStateFlow(persistentListOf())`.
- Add `val people: ImmutableList<Person>` to the private `FilterAndSort` data class.
- Extend `filterAndSortFlow` to the 5-flow `combine(filtersState, sortByState, similarIdsState, searchPreferencesSource.history.map { ... }, peopleFlow) { filters, sortBy, similarIds, recentHistory, people -> FilterAndSort(filters, sortBy, similarIds, recentHistory, people) }`.
- In the `uiState` combine, set `landingPeople = landingPeopleFrom(filterAndSort.people)`.
- In `onSearchTabOpened()`, after the `normalizedInitialSimilarIds` early-return block and before the placeholder attempt:
  ```kotlin
  if (peopleRepository != null && !peopleRepository.hasLoadedPeople) {
      viewModelScope.launch {
          peopleRepository.ensurePeopleLoaded()
      }
  }
  ```

- [ ] **Step 8: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.features.search.SearchViewModelTest" --tests "dev.ruurd.photos.domain.model.SearchLandingModelsTest"`
Expected: PASS (all existing ViewModel tests still pass — in particular the existing `init triggers no eager network work` test must still see zero calls).

- [ ] **Step 9: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/domain/model/SearchModels.kt android/app/src/main/java/dev/ruurd/photos/features/search/SearchViewModel.kt android/app/src/test/java/dev/ruurd/photos/domain/model/SearchLandingModelsTest.kt android/app/src/test/java/dev/ruurd/photos/features/search/SearchViewModelTest.kt
git commit -m "feat: expose landing search people and shortcut helpers"
```

---

### Task 5: Zero-query landing screen UI

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchLandingContent.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchScreen.kt`

**Interfaces:**
- Consumes: Task 4 helpers (`landingPeopleFrom` result via `SearchUiState.landingPeople`, `searchMonthLabel`, `searchMonthFilter`, `mediaTypeFilters`), `PersonImageRequests.avatarRequest`, `PersonAvatarSize.Compact`, `MediaImageRequests` not needed, existing `SearchFilterRanges.availableMonths`.
- Produces: `@Composable fun SearchLandingContent(placeholderSuggestion: String?, recentHistory: ImmutableList<String>, people: ImmutableList<Person>, availableMonths: ImmutableList<YearMonth>, baseUrl: String, topPadding: Dp, bottomPadding: Dp, onPersonClick: (String) -> Unit, onApplyFilters: (SearchFilters) -> Unit, onHistoryClick: (String) -> Unit, modifier: Modifier = Modifier)`

- [ ] **Step 1: Implement `SearchLandingContent.kt`**

Package `dev.ruurd.photos.features.search`. Content, top to bottom, inside a `Column` with `modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = topPadding, bottom = bottomPadding, start = 16.dp, end = 16.dp)`, `verticalArrangement = Arrangement.spacedBy(16.dp)`:

1. **Tip card:** `Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth())` containing a `Row` with `Icons.Default.Lightbulb` (tint `primary`) and a `Column`:
   - Title `"Try describing what you want"` (`titleMedium`, `SemiBold`).
   - Body `"Say things like “$first” or “$second”"` (`bodyMedium`, `onSurfaceVariant`).
   - Pick two phrases once per composition from a private `SEARCH_TIP_PHRASES = listOf("colourful sunsets", "Alice and me laughing", "beach at golden hour", "city lights at night")` using `remember { SEARCH_TIP_PHRASES.shuffled().take(2) }`. If `placeholderSuggestion` is non-blank, include it as the first phrase instead of one random phrase.

2. **People strip:** when `people.isNotEmpty()`, a `LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp))`; each item is a 56dp circular `AsyncImage` (`PersonImageRequests.avatarRequest(context, baseUrl, person.id, person.mainClusterId, PersonAvatarSize.Compact)`) with a `CircleShape` clip, `ContentScale.Crop`, `background(surfaceContainerHigh)`, `contentDescription = person.displayName`, and `.clickable { onPersonClick(person.id) }`. Skip rendering the strip when `baseUrl.isBlank()`.

3. **Shortcut rows** built as a local list in order:
   - `"Videos"` → `Icons.Default.Movie` → `onApplyFilters(mediaTypeFilters(SearchMediaType.Video))`.
   - `"360 Photos"` → `Icons.Default.Panorama` → `onApplyFilters(mediaTypeFilters(SearchMediaType.Panorama))`.
   - Latest month, only if `availableMonths.isNotEmpty()`: `availableMonths.max()` → label `searchMonthLabel(month)` → `Icons.Default.CalendarMonth` → `onApplyFilters(searchMonthFilter(month))`.
   Each row: `Row(fillMaxWidth().clickable { ... }.padding(vertical = 8.dp), verticalAlignment = CenterVertically)` with a 40dp `Box` (`CircleShape`, `surfaceContainerHigh`) containing a 20dp icon (`onSurfaceVariant`), 14dp spacer, `Text(label, bodyLarge)`, and trailing `Icons.Default.ChevronRight` (`onSurfaceVariant`).

4. **Recent searches:** if `recentHistory.isNotEmpty()`, a small label `"Recent searches"` (`labelLarge`, `onSurfaceVariant`) followed by the same `FlowRow` of `SuggestionChip(onClick = { onHistoryClick(entry) })` currently in `SearchScreen`'s old idle state.

- [ ] **Step 2: Wire it into `SearchScreen.kt`**

- Add `val showLanding = uiState.contentState == SearchContentState.IDLE && !uiState.isSimilarMode`.
- In the `Box`, replace the single `JustifiedMediaGrid(...)` call with:
  ```kotlin
  if (showLanding) {
      SearchLandingContent(
          placeholderSuggestion = uiState.placeholderSuggestion,
          recentHistory = uiState.recentHistory,
          people = uiState.landingPeople,
          availableMonths = uiState.filterRanges?.availableMonths ?: persistentListOf(),
          baseUrl = uiState.serverUrl,
          topPadding = statusBarHeight + SearchTopBarHeight,
          bottomPadding = bottomInset,
          onPersonClick = { personId ->
              viewModel.applyFilters(SearchFilters(personIds = persistentListOf(personId)))
          },
          onApplyFilters = viewModel::applyFilters,
          onHistoryClick = viewModel::onHistoryChipClicked,
          modifier = Modifier.fillMaxSize(),
      )
  } else {
      JustifiedMediaGrid(...)
  }
  ```
  (reuse the existing `JustifiedMediaGrid` arguments unchanged except add `leadingContent` from Task 3).
- Remove the old IDLE content from `SearchEmptyOrStatusContent`: change the `IDLE, RESULTS ->` branch to return nothing (e.g. `SearchContentState.IDLE, SearchContentState.RESULTS -> Unit`), delete the now-unused `recentHistory` / `onHistoryClick` parameters and their call-site arguments, and remove imports that become unused (`FlowRow`, `SuggestionChip`, `FontWeight` if only used there, etc.). `LOADING`, `OFFLINE`, `ERROR`, `EMPTY_RESULTS` branches stay unchanged.

- [ ] **Step 3: Compile**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/features/search/SearchLandingContent.kt android/app/src/main/java/dev/ruurd/photos/features/search/SearchScreen.kt
git commit -m "feat: add zero-query landing screen to Android search"
```

---

### Task 6: Suggestions polish and explicit search row

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchSuggestionsPanel.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchScreen.kt`

**Interfaces:**
- Consumes: `SearchSuggestionKind`, `SearchSuggestionUiItem`, `PersonImageRequests`, existing highlight logic.
- Produces: `SearchSuggestionsPanel(..., onSearchSubmit: (String) -> Unit, ...)` (new parameter; SearchScreen passes `viewModel::submitSearch`).

- [ ] **Step 1: Add the explicit search row**

Add an `onSearchSubmit: (String) -> Unit` parameter to `SearchSuggestionsPanel`. In the `LazyColumn`, in the `else` branch (non-blank query), add before the suggestion items:

```kotlin
item(key = "search_row") {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSearchSubmit(query.trim()) }
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = "Search “${query.trim()}”",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
```

In `SearchScreen.kt`, pass `onSearchSubmit = viewModel::submitSearch` to `SearchSuggestionsPanel`.

- [ ] **Step 2: Tonal leading icons and navigation chevrons**

In `SearchSuggestionsPanel.kt`:

- Update `SuggestionLeadingIcon` so non-avatar kinds pick container/content colors:
  - `ALBUM` → `secondaryContainer` / `onSecondaryContainer`
  - `LOCATION` → `tertiaryContainer` / `onTertiaryContainer`
  - `SEARCH` → `primaryContainer` / `onPrimaryContainer`
  - `HISTORY` / fallback → `surfaceContainerHigh` / `onSurfaceVariant`
  - `PERSON` avatar keeps the existing `surfaceContainerHigh` placeholder while loading.
- In `SuggestionRow`, add trailing `Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))` when the suggestion kind is `ALBUM`, `PERSON`, or `LOCATION` and `!suggestion.id.isNullOrBlank()`. Do not add it for `SEARCH` or `HISTORY` rows, and do not show both a chevron and the history remove button.
- Keep `highlightMatch` behaviour and the existing `suggestionSubtitle` labels.

- [ ] **Step 3: Compile**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/features/search/SearchSuggestionsPanel.kt android/app/src/main/java/dev/ruurd/photos/features/search/SearchScreen.kt
git commit -m "feat: polish Android search suggestions with search row and tonal icons"
```

---

### Task 7: Filter sheet polish and date presets

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/domain/model/SearchModels.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/search/SearchFilterSheet.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/domain/model/SearchDatePresetsTest.kt`

**Interfaces:**
- Consumes: `SearchFilters.startDate/endDate/startGranularity/endGranularity`, `DateFilterGranularity.MONTH`, existing `FilterChip`.
- Produces:
  - `enum class SearchDatePreset(val label: String) { THIS_YEAR("This year"), LAST_YEAR("Last year") }`
  - `fun SearchDatePreset.range(today: LocalDate): Pair<LocalDate, LocalDate>` — `THIS_YEAR` returns Jan 1 .. Dec 31 of `today.year`; `LAST_YEAR` returns Jan 1 .. Dec 31 of `today.year - 1`.

- [ ] **Step 1: Write the failing preset tests**

Create `domain/model/SearchDatePresetsTest.kt`:

```kotlin
package dev.ruurd.photos.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class SearchDatePresetsTest {
    @Test
    fun `this year covers january 1 to december 31 of current year`() {
        assertEquals(
            LocalDate.of(2026, 1, 1) to LocalDate.of(2026, 12, 31),
            SearchDatePreset.THIS_YEAR.range(LocalDate.of(2026, 6, 15)),
        )
    }

    @Test
    fun `last year handles january boundary`() {
        assertEquals(
            LocalDate.of(2025, 1, 1) to LocalDate.of(2025, 12, 31),
            SearchDatePreset.LAST_YEAR.range(LocalDate.of(2026, 1, 1)),
        )
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.domain.model.SearchDatePresetsTest"`
Expected: compilation FAIL with unresolved `SearchDatePreset`.

- [ ] **Step 3: Implement `SearchDatePreset` in `SearchModels.kt`**

Add the enum and extension exactly as pinned in the Interfaces block.

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.domain.model.SearchDatePresetsTest"`
Expected: PASS.

- [ ] **Step 5: Wire presets and polish into `SearchFilterSheet.kt`**

- Inside the Date range section, below `SectionTitle("Date range")` and above the `OutlinedCard`, add a `FlowRow` of three `FilterChip`s:
  - `"Any time"`, selected when `draft.startDate == null && draft.endDate == null`, onClick clears `startDate`/`endDate`.
  - Each `SearchDatePreset.entries`: selected when `draft.startDate == preset.range(today).first && draft.endDate == preset.range(today).second`; onClick sets `startDate`/`endDate` to the computed range and `startGranularity = DateFilterGranularity.MONTH`, `endGranularity = DateFilterGranularity.MONTH`.
  - `val today = remember { LocalDate.now() }` near the other state declarations.
- Media-type `FilterChip`s: set explicit tonal colors via `FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primaryContainer, selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer)`.
- Wrap the footer `Row` in `Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 3.dp)` keeping the existing `Reset` / `Show results` actions and padding; keep `Show results` enabled as today.

- [ ] **Step 6: Compile and run preset tests**

Run: `./gradlew :app:testDebugUnitTest --tests "dev.ruurd.photos.domain.model.SearchDatePresetsTest"` and `./gradlew :app:compileDebugKotlin`
Expected: PASS / BUILD SUCCESSFUL.

- [ ] **Step 7: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/domain/model/SearchModels.kt android/app/src/main/java/dev/ruurd/photos/features/search/SearchFilterSheet.kt android/app/src/test/java/dev/ruurd/photos/domain/model/SearchDatePresetsTest.kt
git commit -m "feat: polish Android search filter sheet and add date presets"
```

---

### Task 8: Full verification and manual device checklist

**Files:**
- Verify only; no code changes expected.

- [ ] **Step 1: Run the quality gate**

Run from `android/`: `./gradlew qualityCheck`
Expected: BUILD SUCCESSFUL (Spotless, Android Lint with warnings-as-errors, Compose lint, JVM unit tests, debug/release/benchmark builds).

- [ ] **Step 2: Verify scope stayed Android-only**

Run: `git status --short` and `git diff --stat main...`
Expected: changes only under `android/` plus the two docs files (`docs/superpowers/specs/2027-01-01-android-search-redesign.md`, `docs/superpowers/plans/2027-01-01-android-search-redesign.md`). No `server/` or `web/` files.

- [ ] **Step 3: Manual device checklist**

Build and install debug on a device signed in with a populated library, then verify:

1. Search tab opens with bottom pill "Search your photos" (or quoted placeholder), slim top bar with back arrow only, no floating nav pill.
2. Landing shows tip card, people avatar strip, Videos / 360 Photos / latest-month shortcuts, and recent search chips; no centered "Search your library" placeholder.
3. Tapping a person avatar runs a filter-only results browse; tapping Videos / 360 Photos / month shows results sorted by date with no sort header.
4. Tapping the pill opens the keyboard with the pill above the IME and the suggestions list between top bar and pill; typing shows `Search "…"` as the first row plus suggestions with tonal icons and chevrons on album/person/place rows.
5. Submitting a query shows the top bar title, sort header "Most relevant" with working dropdown to "Most recent" (month headers then appear), and filter chips only after filters are applied; filter changes show a thin linear progress bar while replacing results.
6. Pressing back with suggestions focused dismisses suggestions first; back again leaves search. With selection active, bottom search bar is hidden and selection chrome is usable.
7. Snackbar (e.g. offline search action) appears above the bottom pill. Clearing the query returns to landing without a jump or extra loading spinner.
8. Similar-search route shows the seed strip below the top bar and the sort header above results.

- [ ] **Step 4: No commit unless fixes were needed**

If Step 1 or Step 3 finds a defect, fix it in the owning task's files and commit under that task's conventional prefix.
