## Phase 6: Timeline Pinch-to-Zoom, Shared Collection Plumbing & Viewer Quick Actions

- [ ] **Pinch-to-zoom timeline grid scale (`JustifiedMediaGrid`, `CalculateTimelineLayoutUseCase`):**
    - Add `TimelineGridScale` (`SMALL_SQUARES`, `NORMAL_SQUARES`, `JUSTIFIED_SMALL` default, `JUSTIFIED_BIG`) persisted
      via a `TimelinePreferencesSource` / DataStore `TimelinePreferencesStore` (mirroring `VideoPreferencesStore` so
      ViewModels stay JVM-testable and Phase 15 Settings stays in sync).
    - Support two-finger pinch gestures on `JustifiedMediaGrid` (wired on `TimelineScreen` via optional `gridScale` /
      `onGridScaleChange`, disabled during `isSelectionMode`, `isDragSelecting`, or `isScrubbing`; detect 2-pointer span
      on `PointerEventPass.Initial` and set `userScrollEnabled = !isDragSelecting && !isPinching` on `LazyColumn` +
      suppress `pullToRefreshState` while pinching so vertical scroll doesn't steal the gesture, while
      `dragSelectModifier` aborts on `> 1` pointer). Apply subtle clamped centroid preview scaling during the pinch and
      step `gridScale` across thresholds with a haptic tick.
    - Extend `CalculateTimelineLayoutUseCase` / `TimelineLayoutParams` (`gridScale`) with square-grid and tall-justified
      modes while keeping `TimelineListItem` / `TimelineRowUiItem` structure:
        1. **`SMALL_SQUARES`:** Uniform square grid derived from container width (`~76.dp` target, min `5` columns on
           phone portrait, scaling up on tablets).
        2. **`NORMAL_SQUARES`:** Larger uniform square grid (`~118.dp` target, min `3` columns on phone portrait).
        3. **`JUSTIFIED_SMALL`:** Current default justified rows (`180.dp` phone / `240.dp` wide `>= 600.dp`).
        4. **`JUSTIFIED_BIG`:** Tall justified rows (`260.dp` phone / `340.dp` wide `>= 600.dp`).
      On full square rows, spread `leftover` (`0..(columns - 1)` px) by `+1 px` across the last `leftover` tiles so
      rows end flush without stretching one tile; keep `flushToWidth = false` on incomplete final rows.
      `thumbnailHeightFor(heightPx)` automatically steps down to `240`/`360` so small squares don't fetch `720p` AVIFs.
    - Switch `TimelineRow` (`TimelineRows.kt`) from clipping only the outer `Row` to per-tile corner clipping via
      `TileCornerRadii` on `TimelineTile`'s outer `Box`, and flag stepped penultimate rows (`hasSteppedBottomEnd`) in
      `CalculateTimelineLayoutUseCase` whenever the following final section row is narrower so overhanging bottom-right
      corners round cleanly to `24.dp` and match `TimelineTileBoundsRegistry` / `HeroImageOverlay` bounds 1:1.
    - Anchor scroll position on the focal visible media item across `gridScale` switches (capturing the item under the
      pinch centroid or first visible row + viewport offset before switching, and restoring via `scrollToItem` once
      `TimelineLayoutIndex` emits the matching `gridScale` so `LazyColumn` key-anchoring across repackaged rows doesn't
      jump), verify `TimelineTileBoundsRegistry` cleanup on old row disposal, and re-record
      `app/src/main/baseline-prof.txt` + `benchmark/perf/baseline.json` after modifying grid composables.
- [ ] **Shared remote-collection viewer plumbing:**
    - Add a shared `RemoteMediaHydrator` (`List<SimpleTimelineItem>` → `ImmutableList<TimelineMediaProjection>`) using
      chunked `mediaRepository.getAllByCloudIds(...)` lookups (avoiding SQLite bind limits on large remote lists,
      collapsing duplicate `SYNCED` local copies deterministically to match `AlbumDao`, and falling back to
      `"cloud_${item.id}"` `CLOUD_ONLY` projections when absent—such as unowned or `Bin` items) and reacting to
      `MediaRefreshCoordinator` `redirectedMediaIds` / `changedCloudIds`.
    - Add a reusable `RemoteTimelineProjectionSource` (`TimelineProjectionSource` backed by a
      `MutableStateFlow<TimelineProjectionState>`) and let `ViewerHost` / `AppContainer.mediaViewerViewModelFactory`
      accept a screen-owned `projectionSourceOverride` (and `allowJumpToTimeline` flag, disabled for `Bin`) so Phase
      7–11 grids (`Camera`, `Bin`, `Person`, `Search`, `Location`, `Map`, `Explore`) never duplicate API fetches when
      opening `MediaViewerScreen`.
    - Extend `ViewerSource` (`NavRoutes.kt`) and `ViewerStackState.Saver` (`AuthenticatedSession.kt`): persist
      route-reconstructible sources (`Camera`, `Bin`, `Person`, `Location`) across process death (with
      `MediaViewerViewModel` waiting cleanly while `isProjectionLoading`), while dropping ephemeral session-only sources
      (`Search`, `Map`, `Explore`) on process-death restore as planned in Phase 5.5.
    - Extend `MediaSelectionUseCase` with projection-backed sharing (`shareProjections(items:
      List<TimelineMediaProjection>)`) so `SelectionChrome` works on remote collections whose items aren't in Room
      `media_item` (such as `Bin`).
- [ ] **Edit user caption (`MediaInfoPanel.kt`, `PUT /api/photos/{cloudId}/item`):**
    - Add `MediaMutationPolicy.canEditCaption` (owned, `cloudId != null`, online, `details != null`, not mutating) and
      render a tappable caption card in `MediaInfoPanel` (displaying existing `userCaption` or `"Add a caption…"` when
      editable; keeping existing captions read-only when offline or unowned).
    - Open a `CaptionEditDialog` with an inline saving spinner (blocking dismiss via `BackHandler` while `isSaving`,
      matching `DateTimeEditDialog`), sending `UpdateMediaItemRequestDto(userCaption = PatchField.SetNull)` when
      cleared/blank or trimmed `PatchField.Value`, then calling `mediaDetailsRepository.evict(listOf(cloudId))` +
      `mediaRefreshCoordinator.onCloudItemsChanged(listOf(cloudId), emptyList())` so `ViewerMetadataLoader` refreshes
      immediately without touching local files or `cloudId`.
- [ ] **Set as wallpaper (`MediaViewerScreen`, `ViewerTopBar.kt`, `AndroidManifest.xml`):**
    - Add `<queries>` entries in `AndroidManifest.xml` for `android.service.wallpaper.CROP_AND_SET_WALLPAPER` and
      `android.intent.action.ATTACH_DATA` (`image/*`) so `WallpaperManager.getCropAndSetWallpaperIntent` resolves the
      system wallpaper cropper on Android 11+ (`minSdk = 35`).
    - Add **"Set as wallpaper"** (`Icons.Outlined.Wallpaper`) to `MediaViewerScreen`'s overflow menu for still photos
      (hidden on videos and when `missing_since != null` without a readable local copy, with loading/guard state to
      prevent double-taps while downloading/transcoding).
    - Stage via `ShareCache` + `FileProvider` (reusing `DefaultMediaFileSharer.stagedPhoto` so `ContentResolver.getType`
      always resolves `image/*`; for non-`JPEG`/`PNG`/`WebP` stills such as `AVIF`/`HEIC`/`GIF`, decode via
      `ImageDecoder` with `ALLOCATOR_SOFTWARE` and max-dimension downsampling—or Coil `ImageLoader` fallback for
      `TIFF`/`TGA`—to a temporary JPEG in `share_cache`), attach `Intent.FLAG_GRANT_READ_URI_PERMISSION`, and launch
      `WallpaperManager.getCropAndSetWallpaperIntent(uri)` inside `try/catch` (`IllegalArgumentException` /
      `ActivityNotFoundException`), falling back to an `Intent.ACTION_ATTACH_DATA` chooser (`ClipData.newRawUri` +
      `FLAG_GRANT_READ_URI_PERMISSION`).