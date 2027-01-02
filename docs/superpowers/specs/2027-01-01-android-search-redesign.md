# Android Search Redesign — Design

**Date:** 2027-01-01
**Scope:** Android app only (`android/`). No fastlane, no App's manifest, no server, no web.

## Intent

The Android search screen currently puts the search field at the top, keeps the bottom nav pill visible, and shows a
bare centered "Search your library" placeholder for the zero-query state. The goal is a Google Photos-like, Material 3
themed search experience: the search field lives at the bottom, browsing starts immediately on the landing screen,
and results use the horizontal space and the user's dynamic color.

## Goals

- Bottom-anchored search pill; slim top bar with back arrow and active query title.
- Hide the floating nav pill on the Search destination.
- Useful zero-query landing: tip card, people avatar strip, filter shortcuts, recent searches.
- Suggestions polish: explicit `Search "…"` row, kind-toned leading icons, chevrons on navigable rows.
- Results: "Most relevant" / "Most recent" sort header with menu, chips only for active filters, linear progress.
- Filter sheet polish and optional date presets.
- Keep existing search functionality, cache behavior, and server/API contracts unchanged.

## Non-goals

- No "Best match" / "Most recent" sectioned two-grid layout — we only have `Relevancy` and `Date` sort modes.
- No backend, API, proto, SQLx, or web changes. Web must keep working untouched.
- No new dependencies (material-icons-extended is already present).
- No new network calls except the session-cached `PeopleRepository.ensurePeopleLoaded()`, triggered lazily.
- No Compose UI test infrastructure; pure helpers get JVM unit tests, visual behavior gets a manual device checklist.

## Decisions

- Top app bar height `56.dp`, bottom bar total height `80.dp` (56 pill + 12 top/bottom padding).
- Grid `topBarHeight` / `datePillTopPadding` continue to be computed in `SearchScreen` from the new constants so
  `JustifiedMediaGrid`'s month headers, pull-to-refresh cascade, and scrubber stay aligned.
- Search field focus semantics are unchanged: focusing shows suggestions (`isSuggestionsFocused`); dismissing
  suggestions on back is unchanged.
- While the zero-query state is active, render the landing composable **instead of** `JustifiedMediaGrid`.
- Landing shortcuts map only to existing filters: `mediaType = Video`, `mediaType = Panorama`, latest available month.
- Landing people strip uses `PeopleRepository.people` (named people only, capped at 20); tapping applies the existing
  `personIds` filter. `PeopleRepository` is invoked lazily via `ensurePeopleLoaded()` the first time the search tab
  opens while not yet loaded.
- Sort menu replaces the Relevancy/Date `FilterChip`; filter-only browse hides it (date-only, as before).
- History matching in suggestions is already implemented in `SearchRepositoryImpl.getSuggestions`; no change needed.
- Backend additions are intentionally deferred. If counts or cover thumbnails are ever wanted in
  `/api/search/params`, they must be additive (web types are `string[][]` and ignore extra tuple elements).

## Constraints

- Follow Android house style: Compose Material 3 + dynamic color, `PhotosRadii`, `Timber` logging, Spotless formatting,
  lint warnings as errors (`./gradlew qualityCheck`).
- Performance: no eager work on cold start; keep the bottom bar out of the lazy grid; `SearchViewModel.init` remains
  network-free; landing does not compose the grid.
- Strings use the existing curly quotes (“ ”) for suggestion placeholders and the search row.

## What is left to the builder

Exact spacing, icon choices within the pinned constants, and on-device verification of IME/inset/pull-to-refresh
interactions.
