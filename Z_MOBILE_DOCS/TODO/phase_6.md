## Phase 6: Timeline Pinch-to-Zoom, Shared Collection Plumbing & Viewer Quick Actions

### 6A: Pinch-to-Zoom Timeline Grid Scale & Stepped Corner Clipping

**Goal:** Add 4-step pinch-to-zoom density switching (`SMALL_SQUARES`, `NORMAL_SQUARES`, `JUSTIFIED_SMALL`,
`JUSTIFIED_BIG`) with persistent preferences, pixel-accurate stepped month corners, focal-item scroll anchoring, and
an updated baseline profile.

- [ ] **Grid scale preference (`TimelineGridScale`, `core/network/TimelinePreferencesStore.kt`):**
    - Define `TimelineGridScale` (`SMALL_SQUARES`, `NORMAL_SQUARES`, `JUSTIFIED_SMALL` default, `JUSTIFIED_BIG`) and
      persist it via `TimelinePreferencesSource` / DataStore `TimelinePreferencesStore` (mirroring
      `VideoPreferencesStore` + `InMemoryVideoPreferencesSource` so `TimelineViewModel` stays JVM-testable and Phase 15
      Settings stays in sync).
    - Wire `TimelinePreferencesSource` into `StorageModule` / `AppContainer` and `TimelineViewModel` (updating
      `TimelineLayoutParams` when `gridScale` changes).
- [ ] **Square-grid & tall-justified layout math (`CalculateTimelineLayoutUseCase.kt`, `TimelineLayout.kt`):**
    - Add `gridScale: TimelineGridScale = TimelineGridScale.JUSTIFIED_SMALL` to `TimelineLayoutParams` and
      `TimelineLayoutIndex` (keeping `TimelineListItem` / `TimelineRowUiItem` structure intact so `TimelineScrubber`,
      `FloatingDatePillOverlay`, `SelectionChrome`, and `TimelineTopPinEffect` work unchanged):
        1. **`SMALL_SQUARES`:** Uniform square columns derived from `containerWidthDp` (`~76.dp` target, min `5` columns
           on phone portrait, scaling up on tablets).
        2. **`NORMAL_SQUARES`:** Larger uniform square columns (`~118.dp` target, min `3` columns on phone portrait).
        3. **`JUSTIFIED_SMALL`:** Current default justified rows (`180.dp` phone / `240.dp` wide `>= 600.dp`).
        4. **`JUSTIFIED_BIG`:** Tall justified rows (`260.dp` phone / `340.dp` wide `>= 600.dp`).
    - On full square rows, distribute `leftover` (`0..(columns - 1)` px) as `+1 px` across the last `leftover` tiles so
      rows end flush without visibly stretching one tile; keep `flushToWidth = false` on incomplete final rows.
    - Verify `thumbnailHeightFor(heightPx)` steps down to `240` / `360` on square tiles so compact grids do not over-fetch
      `720p` AVIFs.
- [ ] **Per-tile corner clipping & stepped penultimate rows (`TimelineRows.kt`, `TimelineTile.kt`):**
    - Flag stepped penultimate rows (`hasSteppedBottomEnd`) in `CalculateTimelineLayoutUseCase` whenever a non-final
      section row is followed by a narrower final section row (`lastRowWidthDp < prevRowWidthDp - threshold`) so the
      penultimate row's overhanging last tile gets `bottomEndDp = 24f` in `TileCornerRadii`.
    - Move `24.dp` section-corner clipping from `TimelineRow`'s outer `Row` onto `TimelineTile`'s outer `Box` (using
      `cornerRadii`) so overhanging tiles on incomplete square/justified rows round cleanly and `TimelineTileBoundsRegistry`
      / `HeroImageOverlay` match rendered tile corners 1:1.
- [ ] **Pinch gesture & focal scroll anchoring (`JustifiedMediaGrid.kt`, `TimelineScreen.kt`):**
    - Add optional `gridScale` and `onGridScaleChange: ((TimelineGridScale) -> Unit)?` parameters to `JustifiedMediaGrid`
      (wired on `TimelineScreen` first, leaving `DeviceFolderDetailScreen` and `AlbumDetailScreen` unaffected).
    - Detect two-pointer pinch gestures on `PointerEventPass.Initial` (disabled when `isSelectionMode`,
      `isDragSelecting`, or `isScrubbing` is active; `dragSelectModifier` already aborts on `> 1` pointer). While
      `isPinching` is true, set `LazyColumn` `userScrollEnabled = false` and suppress `pullToRefreshState` and
      `TimelineScrubber` so vertical scroll does not steal the gesture.
    - Apply subtle clamped centroid preview scaling during the pinch and step `gridScale` across span thresholds with a
      haptic tick (`SegmentFrequentTick` / `ContextClick`), resetting baseline span after each step.
    - Capture the focal `anchorMediaId` (via `boundsRegistry.mediaIdAt(centroid + origin)` or first visible
      `TimelineRowUiItem`) and its viewport top offset before changing `gridScale`, and restore it via
      `listState.scrollToItem(...)` once `TimelineLayoutIndex` emits the matching `gridScale` so `LazyColumn`
      key-anchoring across repackaged rows does not jump; verify `TimelineTileBoundsRegistry` unregisters disposed rows
      cleanly.
- [ ] **Verification (6A):**
    - JVM unit tests (`CalculateTimelineLayoutUseCaseTest`): square column counts across phone/tablet widths, `+1 px`
      leftover distribution, incomplete final rows (`flushToWidth = false`), `hasSteppedBottomEnd` on stepped month
      blocks, `thumbnailTargetHeightPx` scaling (`240` / `360`), and `JUSTIFIED_BIG` row heights.
    - Re-record `app/src/main/baseline-prof.txt` (with `-PbaselineProfileRecording`) and update
      `benchmark/perf/baseline.json` after modifying `JustifiedMediaGrid` / `TimelineRows` / `TimelineTile`, then run
      `./gradlew qualityCheck` and verify pinch-to-zoom + hero transitions on device.

---

### 6B: Shared Remote-Collection Hydration & Viewer Plumbing

**Goal:** Build the shared Room-hydration mapper, screen-owned remote projection source, process-death-safe `ViewerSource`
persistence, and projection-backed multi-select sharing needed by all Phase 7–11 collection screens.

- [ ] **Shared Room hydrator (`RemoteMediaHydrator`):**
    - Implement a shared hydrator converting `List<SimpleTimelineItem>` (and Phase 10–11 `MapPhotoItem` /
      `LocationMediaItem`) into `ImmutableList<TimelineMediaProjection>`:
        - Batch `mediaRepository.getAllByCloudIds(...)` in chunks (e.g. `500`) to stay below SQLite's bind-parameter limit
          on large Search/Map results.
        - Collapse duplicate `SYNCED` local copies deterministically per `cloudId` (preferring `SYNCED` + non-null
          `localContentUri` + lowest `id`, matching `AlbumDao`), and fall back to `"cloud_${item.id}"` `CLOUD_ONLY`
          projections when absent (such as unowned items or soft-deleted `Bin` items).
        - Preserve caller sort order (`FLAT` for Search/Bin/Explore vs. contiguous `(yearMonth, sortTimestamp, id) DESC`
          for `BY_MONTH` collections).
- [ ] **Reusable `RemoteTimelineProjectionSource` & `ViewerHost` override plumbing:**
    - Add `RemoteTimelineProjectionSource` implementing `TimelineProjectionSource` (backed by a
      `MutableStateFlow<TimelineProjectionState>` updated by the collection's ViewModel and reacting to
      `MediaRefreshCoordinator.redirectedMediaIds` / `changedCloudIds` so rotations/deletes/syncs stay live without
      duplicating API fetches when opening `MediaViewerScreen`).
    - Update `ViewerHost`, `SessionMediaViewer`, `AppContainer.mediaViewerViewModelFactory`, and `MediaViewerViewModel`
      to accept an optional screen-owned `projectionSourceOverride: TimelineProjectionSource?` alongside
      `allowJumpToTimeline: Boolean` (set to `false` for `ViewerSource.Bin` so trashed items never advertise a timeline
      jump).
- [ ] **`ViewerSource` & `ViewerStackState.Saver` updates (`NavRoutes.kt`, `AuthenticatedSession.kt`):**
    - Prepare `ViewerSource` and `ViewerStackState.Saver` for Phase 7–11 variants:
        - Persist route-reconstructible sources (`Camera(make, model)`, `Bin`, `Person(personId)`,
          `Location(locationKey)`) across configuration changes and process death (ensuring `MediaViewerViewModel` waits
          cleanly while `isProjectionLoading` is true).
        - Drop ephemeral session-only sources (`Search`, `Map`, `Explore`) in `decodeViewerSource` on process-death
          restore (as planned in Phase 5.5) so restoration lands cleanly on the underlying destination without crashing.
- [ ] **Projection-backed sharing (`MediaSelectionUseCase.kt`):**
    - Add `shareProjections(items: List<TimelineMediaProjection>)` alongside `share(mediaIds: List<String>)` so
      `SelectionChrome` can share remote collections whose items are absent from Room's `media_item` table (such as
      `Bin` or unowned items).
- [ ] **Verification (6B):**
    - JVM unit tests: `RemoteMediaHydratorTest` (chunked `getAllByCloudIds`, duplicate `SYNCED` collapse, `CLOUD_ONLY`
      fallback, `redirectedMediaIds` swap), `RemoteTimelineProjectionSourceTest`, `ViewerStackState` encode/decode
      (persistent vs. ephemeral source drop), `MediaViewerViewModelTest` (`allowJumpToTimeline = false` & loading guard),
      and `MediaSelectionUseCaseTest` (`shareProjections`).

---

### 6C: Viewer Quick Actions — Edit User Caption & Set as Wallpaper

**Goal:** Let users add/edit/clear `userCaption` in the Media Info panel and launch the system wallpaper/lock-screen
cropper for still photos from the viewer overflow menu.

- [ ] **Edit user caption (`MediaInfoPanel.kt`, `CaptionEditDialog.kt`, `MediaMutationPolicy.kt`):**
    - Add `MediaMutationPolicy.canEditCaption(item, details, isOnline, isOwned)` (owned, `cloudId != null`, online,
      `details != null`; `user_caption` is DB-only on the server, so `cloudId`, thumbnails, and local file bytes stay
      untouched—though `isOwned && isOnline && details != null` keeps offline/unowned captions safely read-only).
    - Update `MediaInfoPanel.kt` to render a tappable caption card whenever `model.caption != null || canEditCaption`
      (showing `"Add a caption…"` when empty and editable, or keeping `model.caption` read-only when offline/unowned).
    - Build `CaptionEditDialog` with multiline text input, Clear action, inline saving spinner, and
      `BackHandler(enabled = isSaving)` guard (matching `DateTimeEditDialog`).
    - Wire save in `MediaViewerViewModel` / `ViewerCaptionCoordinator`: trim input, skip no-op saves, send
      `UpdateMediaItemRequestDto(userCaption = PatchField.SetNull)` when blank/cleared or `PatchField.Value(trimmed)`
      otherwise via `MediaMutationRepository.updateItem`, then call `mediaDetailsRepository.evict(listOf(cloudId))` and
      `mediaRefreshCoordinator.onCloudItemsChanged(listOf(cloudId), emptyList())` so `ViewerMetadataLoader` refreshes
      immediately.
- [ ] **Set as wallpaper / lock screen (`AndroidManifest.xml`, `ViewerTopBar.kt`, `MediaViewerScreen.kt`,
  `MediaFileSharer.kt`):**
    - Declare `<queries>` in `AndroidManifest.xml` for `android.service.wallpaper.CROP_AND_SET_WALLPAPER` and
      `android.intent.action.ATTACH_DATA` (`image/*`) so `WallpaperManager.getCropAndSetWallpaperIntent` resolves
      system wallpaper croppers on Android 11+ (`minSdk = 35`).
    - Add **"Set as wallpaper"** (`Icons.Outlined.Wallpaper`) to `ViewerTopBar.kt`'s overflow menu for still photos
      (hidden on videos and when `missing_since != null` without a readable local copy, with a loading/in-flight guard in
      `MediaViewerUiState` to prevent double-taps while downloading or transcoding).
    - Stage via `ShareCache` + `FileProvider` (reusing `DefaultMediaFileSharer.stagedPhoto` so `ContentResolver.getType`
      always resolves `image/*`). For non-`JPEG`/`PNG`/`WebP` stills (`AVIF`, `HEIC`, `GIF`, `TIFF`, `TGA`), decode a
      software `Bitmap` (`ImageDecoder` with `ALLOCATOR_SOFTWARE` and max-dimension downsampling to `~4096px`, falling
      back to Coil `ImageLoader` for `TIFF`/`TGA`) and encode a temporary JPEG into `share_cache`.
    - Call `WallpaperManager.getInstance(context).getCropAndSetWallpaperIntent(uri)` with
      `Intent.FLAG_GRANT_READ_URI_PERMISSION` inside `try/catch` (`IllegalArgumentException` /
      `ActivityNotFoundException`), falling back to an `Intent.ACTION_ATTACH_DATA` chooser (`setDataAndType(uri,
      mimeType)`, `ClipData.newRawUri(null, uri)`, `FLAG_GRANT_READ_URI_PERMISSION`).
- [ ] **Verification (6C):**
    - JVM unit tests: `MediaMutationPolicyTest` (`canEditCaption` across `LOCAL_ONLY`/offline/unowned/owned,
      `buildCaptionUpdateRequest` producing `SetNull` on blank/cleared, `Ignore` on unchanged, and trimmed `Value`), plus
      `MediaViewerViewModelTest` (caption save, cache eviction, error retention).
    - Run `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests,
      debug/release/benchmark builds).
    - On-device check: add/edit/clear caption (verifying persistence across swipe/reopen and read-only state offline),
      and launch **"Set as wallpaper"** on local JPEG, local/cloud AVIF, and HEIC stills (both Home and Lock screen).
