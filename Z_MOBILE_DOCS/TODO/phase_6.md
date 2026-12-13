## Phase 6: Timeline Pinch-to-Zoom, Shared Collection Plumbing & Viewer Quick Actions

- [ ] **Pinch-to-zoom timeline grid scale (`JustifiedMediaGrid`, `CalculateTimelineLayoutUseCase`):**
    - Support two-finger pinch gestures on `JustifiedMediaGrid` (starting with `TimelineScreen`, disabled during active
      `isSelectionMode` or `isScrubbing`, detecting 2-pointer span on `PointerEventPass.Initial` and disabling
      `LazyColumn` `userScrollEnabled` while pinching so vertical scroll doesn't steal the gesture, while
      `dragSelectModifier` stays single-pointer so pinch never triggers selection) to step smoothly between 4 scale
      modes:
        1. **Small squares** (compact uniform square grid, higher column count)
        2. **Normal squares** (larger uniform square grid)
        3. **Justified small** (dense justified rows — current default)
        4. **Justified big** (tall justified rows)
    - Extend `CalculateTimelineLayoutUseCase` / `TimelineLayoutParams` with a square-grid partitioning mode alongside
      justified rows (keeping `TimelineListItem` / `TimelineRowUiItem` structure, `2.dp` gaps, and equal column widths
      with `flushToWidth = false` on incomplete final rows; switch `TimelineRow` in `TimelineRows.kt` from clipping only
      the outer `Row` to per-tile corner clipping via `TileCornerRadii` so overhanging penultimate-row tiles on stepped
      final rows don't leave sharp corners), match `thumbnailTargetHeightPx` to actual square tile size so small squares
      don't over-fetch `720p` thumbnails, and invalidate stale `TimelineTileBoundsRegistry` bounds across mode switches.
    - Persist the chosen grid scale in DataStore and anchor scroll position on the focal visible media item across mode
      transitions.
- [ ] **Shared remote-collection viewer plumbing:**
    - Add a shared `SimpleTimelineItem` → `TimelineMediaProjection` Room-hydration mapper and reusable remote
      `TimelineProjectionSource` + `ViewerSource` variants (`Camera`, `Bin`, `Person`, `Search`, `Location`, `Map`,
      `Explore`) so every collection grid supports `MediaViewerScreen` transitions and `SelectionChrome` multi-select.
- [ ] **Edit user caption (`MediaInfoPanel.kt`, `PUT /api/photos/{cloudId}/item`):**
    - Add an editable caption row/dialog in `MediaInfoPanel` for owned server-backed items (tapping existing caption or
      `"Add a caption…"` when empty), reusing `UpdateMediaItemRequestDto.userCaption: PatchField<String>` (`SetNull`
      when cleared or blank) and invalidating `MediaDetailsRepository` (`userCaption` is DB-only on the server, so
      `cloudId` and local file bytes remain untouched).
- [ ] **Set as wallpaper / lock screen (`MediaViewerScreen`, `ViewerTopBar.kt`):**
    - Add **"Use as"** / **"Set as wallpaper"** to `MediaViewerScreen`'s overflow menu for still photos (hidden for
      videos and `missing_since != null`), staging via `share_cache` + `FileProvider` (with
      `FLAG_GRANT_READ_URI_PERMISSION`; transcode non-`JPEG`/`PNG`/`WebP` stills such as `AVIF`/`HEIC` to a temporary
      JPEG in `share_cache` since system wallpaper croppers commonly reject them) and launching
      `WallpaperManager.getCropAndSetWallpaperIntent(uri)` inside a `try/catch` (with `Intent.ACTION_ATTACH_DATA`
      chooser fallback).