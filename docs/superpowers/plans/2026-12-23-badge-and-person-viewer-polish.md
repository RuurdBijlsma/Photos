# Timeline Badge Shrink + Person Viewer/Header Polish

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Five UI refinements requested 2026-12-23 (chat, after the slim viewer-people work):

1. Timeline tile badges ~10% smaller (video duration, motion photo, cloud/backup status, selection), driven by one scaling number if cheap.
2. Person tile ripple in the viewer bottom info sheet has square corners — make them rounded.
3. Person header: move the "Separate" button inline to the right of the face-cluster picker row; remove the "Main photo" label text.
4. Person header: make the edit-name button plain (icon only, no background).
5. Viewer info panel: a person tile must be inert + subtly highlighted when the viewer was opened from that person's page (same mechanism as albums).

**Architecture:** All five are Compose-local changes. The timeline tile badges live entirely in `TimelineTile.kt`, so a file-private scale constant suffices — and because every media grid shares `TimelineTile` via `JustifiedMediaGrid`, the shrink applies consistently on timeline, camera, person, album-detail, bin, and device-folder grids. The album-reorder grid, cover/add-media pickers, upload activity, and folder-cover icons have separate badge code and stay out of scope (the request was timeline badges). The current-person mechanism mirrors the existing `sourceAlbumId` chain exactly (`ViewerSource.Person(personId)` already carries the id). No repository, ViewModel logic, proto, Room, or DI-graph changes beyond one extra factory local.

**Tech Stack:** Kotlin, Jetpack Compose, Material 3.

**Spec:** The five bullets above. Line anchors are as of HEAD `db178536` (clean tree).

## Global Constraints

- Android only; no backend/web/proto/Room/dependency changes.
- Do not change person merge/edit/unmerge behavior, `PeopleEditController`, or navigation semantics — `openPersonFromViewer` stays as-is.
- `./gradlew qualityCheck` must stay green after every task (Spotless, lint with warnings-as-errors, JVM tests, all builds).
- Conventional-commit prefixes per task; one commit each.
- One new unit test: the `sourcePersonId` VM→uiState pass-through (Task 3, mirroring the existing `sourceAlbumId` test). Everything else is visual or a trivial Compose conditional; the existing suite must stay green, and on-device checks (Task 5) are the real gate for the visual items.

## Review Focus

- `BADGE_SCALE` applies to sizes/fonts only — hairline borders (1.5.dp) and insets (6.dp) stay unscaled; judge ring weight and alignment on device.
- Including `SelectionBadge` in the shrink is a judgment call ("whichever else there might be"); one-line revert if it looks wrong.
- `sourcePersonId` must be threaded through every `sourceAlbumId` hop; a missed hop silently disables the highlight.
- The inert current-person tile must have no click semantics and its description must read as status, not action ("Open …" only for tappable tiles).
- After removing the "Main photo" label, the `isUpdatingCover` spinner must survive (inline before the Separate button) and the offline helper text stays.
- Rejected alternative (documented, do not rebuild): a unified "current entity" abstraction across album/camera/person. Cameras have no current-source inert mechanism today, and the sealed-type refactor would touch 6+ files for two nullable fields. Person mirrors the album pattern; unify only if a third entity needs it.
- Camera tiles deliberately keep their current behavior: tapping the current camera still *dismisses* the viewer (`openCameraFromViewer`'s `alreadyOnCamera` branch) because camera cards are not inert today. Mention the mismatch at delivery so it is not a surprise.

---

### Task 1: Shrink Timeline Tile Badges 10%

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/timeline/components/TimelineTile.kt`

**Interfaces:**
- Produces: `private const val BADGE_SCALE = 0.9f` (file-private, next to `SELECTION_BADGE_DP`/`SELECTION_BADGE_INSET_DP` at ~line 439). No public API changes.

- [x] **Step 1: Add the scale constant**

Add `private const val BADGE_SCALE = 0.9f` beside the existing badge constants.

- [x] **Step 2: Apply the scale at every badge site**

All sizes/fonts get `* BADGE_SCALE`; borders, strokes, and insets do not:

- Video duration text (~line 265): `fontSize = 14.sp` → `(14f * BADGE_SCALE).sp`, `lineHeight = 18.sp` → `(18f * BADGE_SCALE).sp`.
- Video play circle (~line 275): `.size(19.dp)` → `(19f * BADGE_SCALE).dp`; inner icon (~line 283): `.size(15.dp)` → `(15f * BADGE_SCALE).dp`; keep `border(1.5.dp, …)`.
- `MotionPhotoBadge` (~line 326): `.size(23.dp)` → `(23f * BADGE_SCALE).dp`.
- `UploadStateBadge` (~line 383): `.size(18.dp)` → `(18f * BADGE_SCALE).dp`; keep 2.dp progress strokes.
- `SelectionBadge` (~line 338): `.size(SELECTION_BADGE_DP.dp)` → `(SELECTION_BADGE_DP * BADGE_SCALE).dp` (keep the 22f base constant so the scale stays single-sourced); check icon (~line 361): `.size(14.dp)` → `(14f * BADGE_SCALE).dp`; keep `SELECTION_BADGE_INSET_DP`.

- [x] **Step 3: Verify**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL. (Visual check happens on device in Task 5.)

- [x] **Step 4: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/features/timeline/components/TimelineTile.kt
git commit -m "feat: shrink timeline tile badges by ten percent"
```

### Task 2: Round the Person Tile Ripple

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaInfoSections.kt` (`MediaPersonPreview`, ~lines 113-120)

**Interfaces:**
- No signature changes. The clickable `Column` gains `.clip(RoundedCornerShape(16.dp))` before `.clickable`, matching `MediaAlbumPreviewRow`'s clip-first pattern (~line 180) so the ripple/highlight follows the rounded shape. `clip` and `RoundedCornerShape` are already imported in this file.

- [x] **Step 1: Clip before clickable**

Change the tile modifier chain from
`Modifier.width(88.dp).clickable { … }.semantics { … }`
to
`Modifier.width(88.dp).clip(RoundedCornerShape(16.dp)).clickable { … }.semantics { … }`.

- [x] **Step 2: Verify**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL.

- [x] **Step 3: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaInfoSections.kt
git commit -m "fix: round the person tile ripple in the viewer info panel"
```

### Task 3: Inert + Highlighted Current Person in the Viewer Info Panel

**Files (thread order — every hop mirrors `sourceAlbumId`):**
- Modify: `android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt` (~lines 966, 997)
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerViewModel.kt` (~lines 89, 105)
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerUiState.kt` (~line 102)
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaViewerPager.kt` (~lines 282, 378, 402)
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaInfoPanel.kt` (~line 61, People section ~lines 200-207)
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaInfoSections.kt` (`MediaPeopleSection`, `MediaPersonPreview`)
- Test: `android/app/src/test/java/dev/ruurd/photos/features/viewer/MediaViewerViewModelTest.kt`

**Interfaces:**
- `MediaViewerViewModel(..., sourcePersonId: String? = null)` (optional trailing param; all test constructions use named args, so source-compatible).
- `MediaViewerUiState.sourcePersonId: String? = null`.
- `MediaInfoPanel(..., sourcePersonId: String? = null)`; `MediaPeopleSection(people, baseUrl, isOnline, sourcePersonId, onOpenPerson, modifier: Modifier = Modifier)` (keeps its existing trailing `modifier`); `MediaPersonPreview(person, baseUrl, isOnline, isCurrentPerson, onClick: (() -> Unit)?)` — `onClick` nullable like `MediaAlbumPreviewRow`'s.

- [x] **Step 1: Write the failing mirror test**

Add `sourcePersonId surfaces in ui state` to `MediaViewerViewModelTest.kt`, mirroring the existing `sourceAlbumId surfaces in ui state` test (~lines 2632-2653): construct the ViewModel with `sourcePersonId = "person-1"`, collect uiState, `runCurrent()`, assert `uiState.value.sourcePersonId == "person-1"`.
Run: `./gradlew :app:testDebugUnitTest --tests "*MediaViewerViewModelTest*"`
Expected: FAIL — the test does not compile until the constructor param exists (that is the red).

- [x] **Step 2: Thread `sourcePersonId` through the chain**

1. `AppContainer.mediaViewerViewModelFactory`: add `val sourcePersonId = (source as? ViewerSource.Person)?.personId` beside `sourceAlbumId` and pass it to `MediaViewerViewModel`.
2. `MediaViewerViewModel`: add constructor param `sourcePersonId: String? = null`, set it into the initial `MediaViewerUiState`.
3. `MediaViewerUiState`: add `val sourcePersonId: String? = null` beside `sourceAlbumId`.
4. `MediaViewerPager`: pass `sourcePersonId = uiState.sourcePersonId` into `InlineMediaInfoPanelLayout`; add the param there and forward to `MediaInfoPanel`.
5. `MediaInfoPanel`: add `sourcePersonId: String? = null` beside `sourceAlbumId`; pass it to `MediaPeopleSection`.

- [x] **Step 3: Inert + highlight the current person tile**

In `MediaPeopleSection`: per item compute `isCurrentPerson = person.id == sourcePersonId`; pass `onClick = if (isCurrentPerson) null else { onOpenPerson(person.id) }` and `isCurrentPerson`.

In `MediaPersonPreview` (mirroring the album "status card, not a link" treatment):
- Modifier chain, in this order: `width(88.dp)` → `clip(RoundedCornerShape(16.dp))` → if current: `background(MaterialTheme.colorScheme.surfaceContainerHigh)` → `clickable` only when `onClick != null` → `padding(vertical = 4.dp, horizontal = 6.dp)` (applied to every tile so the row stays aligned) → `semantics`. `clickable` before `padding` mirrors `MediaAlbumPreviewRow` exactly: the ripple fills the highlight card while content insets.
- Content description: tappable tiles keep `"Open ${displayName}"` / `"Open Unnamed person"`; the current person reads as status: `displayName` or `"Unnamed person"` (no "Open" prefix).
- Remove the now-redundant `onOpenPerson(person.id)` call inside the tile (the callback moves to the section).

Leave `openPersonFromViewer`'s same-person dismiss branch untouched — it becomes unreachable from the panel but stays as the defensive mirror of `openAlbumFromViewer` (whose `alreadyOnAlbum` branch is equally dead and kept).

- [x] **Step 4: Verify**

Run: `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL, 0 failures — including the new mirror test (green).

- [x] **Step 5: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerViewModel.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerUiState.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaViewerPager.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaInfoPanel.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaInfoSections.kt android/app/src/test/java/dev/ruurd/photos/features/viewer/MediaViewerViewModelTest.kt
git commit -m "feat: inert and highlight the current person in the viewer info panel"
```

### Task 4: Person Header — Inline Separate Button, Drop "Main photo", Plain Edit Icon

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/people/PersonHeader.kt`

**Interfaces:**
- No signature changes; `PersonHeaderLogicTest` helpers untouched.

- [x] **Step 1: Plain edit button**

At ~lines 172-180 replace `FilledTonalIconButton` with `IconButton` (same `onClick`, `Modifier.size(48.dp)`, icon, and content description). Swap imports: add `androidx.compose.material3.IconButton`, remove `FilledTonalIconButton` (its only use is here; `FilledTonalButton` for Separate stays).

- [x] **Step 2: Separate button inline, remove "Main photo" label**

Restructure the subcluster block (~lines 197-283):

- Keep the existing `Spacer(12.dp)` (line 198) — do not add another.
- Delete the label Row (`Text("Main photo")` + `isUpdatingCover` spinner, ~lines 199-214) and its `Spacer(4.dp)` (line 215).
- New structure inside `if (showPersonSubclusters(person))`, after the kept Spacer:
  - `Row(verticalAlignment = CenterVertically)`:
    - the existing cluster `LazyRow` with `modifier = Modifier.weight(1f)` (items unchanged),
    - `Spacer(8.dp)`,
    - `if (isUpdatingCover)` the existing `CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))` + `Spacer(8.dp)` (keep the pending-cover feedback at its current size),
    - the existing `FilledTonalButton` ("Separate", icon + text, `enabled = !isUnmerging`, same onClick) — no style change requested.
  - the `!isOnline` helper text ("Connect to change the main photo.") stays, after the Row with `Spacer(4.dp)`.
- Delete the old trailing `Spacer(10.dp)` + standalone button block (~lines 268-283).

- [x] **Step 3: Verify**

Run: `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest --tests "*PersonHeader*"`
Expected: BUILD SUCCESSFUL, 0 failures.

- [x] **Step 4: Commit**

```bash
git add android/app/src/main/java/dev/ruurd/photos/features/people/PersonHeader.kt
git commit -m "feat: inline separate button and plain edit icon in person header"
```

### Task 5: Final Quality Gate + On-Device Checklist

**Files:** none unless verification reveals fixes.

- [x] **Step 1: Run `./gradlew qualityCheck`** from `android/` — Expected: BUILD SUCCESSFUL (Spotless, lint, 652+ JVM tests, debug/release/benchmark builds).

- [x] **Step 2: On-device checklist**

1. Timeline — and every grid sharing `TimelineTile` (camera, person, album detail, bin, device folders): video duration pill, play ring, motion-photo glyph, backup/cloud badge, and selection check are all ~10% smaller; rings still read cleanly at small sizes; badges don't collide with tile corners. Album-reorder/picker/upload/folder-cover badges are intentionally unchanged.
2. Viewer info panel: person tile press highlight has rounded corners.
3. Open a photo from person A's page where the photo contains person A: A's tile shows the subtle highlighted background and does nothing when tapped; other tiles still open; back returns to the exact photo.
4. Person header (multi-cluster person): face-cluster row and the Separate button sit on one line, button at the right; no "Main photo" text; picking a new cover still shows the spinner; edit-name button is a bare icon; Separate dialog behavior unchanged.

- [x] **Step 3: Commit any verification-only fixes**

If and only if Steps 1-2 required code changes, re-run the affected targeted checks and commit with the matching conventional prefix.