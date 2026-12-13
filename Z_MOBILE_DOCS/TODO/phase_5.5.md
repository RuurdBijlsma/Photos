## Phase 5.5: Viewer Navigation Stack, Predictive Back & Jump to Timeline

*(Pre-Phase 6 foundation so deep links out of `MediaViewerScreen` behave identically to web without breaking
visible-grid drag-to-dismiss, multi-hop back stacks, or predictive back.)*

---

### 5.5A: Stackable Per-Entry Viewer Overlay & Multi-Hop Restoration

**Goal:** Replace the single global viewer slot in `AuthenticatedSession` and `SessionViewModelStoreHolder` with a
per-`NavBackStackEntry` viewer stack so navigating out of `MediaViewerScreen` suspends the spawning viewer and popping
back restores it cleanly across multi-hop chains (`Timeline → Viewer → Album → Viewer → ...`).

* **Per-Entry Viewer `ViewModelStore` Lifecycle (`SessionViewModelStoreHolder.kt`):**
  * Replace the single `viewerStore: ViewModelStore?` field with a map keyed by `NavBackStackEntry.id`
    (`viewerStores: MutableMap<String, ViewModelStore>`):
    * `viewerStoreForEntry(userId: Int, entryId: String): ViewModelStore`
    * `clearViewerStore(entryId: String)`
    * `pruneViewerStores(activeEntryIds: Set<String>)` (called as `navController.currentBackStack` updates so popped
      entries release their `MediaViewerViewModel`s without clearing suspended ancestor viewers).
  * Clear all `viewerStores` on `activeUserId` changes, `clearStore()`, and `onCleared()`.
  * Key `SessionMediaViewer`'s `viewModel(...)` call by `"${userKey}_viewer_$entryId"` against
    `viewerStoreForEntry(userId, entryId)` so each entry in a multi-hop chain preserves its own `MediaViewerViewModel`
    (`activeMediaId`, `initialIndex`, cached `/item` details, `fullResFiles`, etc.).
* **Per-Entry Viewer State Stack & Saveable Restoration (`AuthenticatedSession.kt`):**
  * Replace the single `viewerLaunch`, single `hiddenMediaId`, `pendingFolderScrollMediaId`, and
    `pendingAlbumScrollMediaId` fields with per-entry state keyed by `NavBackStackEntry.id`:
    * `viewerStack: Map<String, ViewerLaunchRequest>` (persisted across configuration changes and process death via a
      custom `Saver`, saving `entryId`, `mediaId`, and encoded `ViewerSource` while stripping transient `sourceRect` and
      `sourceCorners`—and dropping any restored entry whose `ViewerSource` in Phase 6+ is an unrecoverable ephemeral
      remote query that cannot be reconstructed from route parameters).
    * `hiddenMediaByEntry: Map<String, String>` and `pendingScrollByEntry: Map<String, String>` (keyed by `entryId`,
      or paired with `MainRoute` / `DeviceFolderDetailRoute` / `AlbumDetailRoute` so `onPreSyncScroll` only scrolls the
      spawning destination's grid).
  * Derive the currently active overlay strictly from the current navigation state:
    * Check `navController.currentBackStackEntry` and `navController.visibleEntries`: a viewer is **active** only when
      its `entryId == currentBackStackEntry?.id` and the previous pushed destination has finished popping
      (`visibleEntries.size <= 1` or the pop transition out of the pushed route has settled—see coordination below).
  * Scope `isViewerOpen` and `hiddenMediaId` passed into each destination (`MainScreen`, `DeviceFolderDetailScreen`,
    `AlbumDetailScreen`) strictly to whether **that `NavBackStackEntry`** is the active viewer entry (never globally
    whenever any suspended viewer exists in `viewerStack`), so pushed routes keep normal status-bar contrast, visible
    tiles, and accessibility/focus (`hideFromAccessibility()` / `canFocus = false` on the `NavHost` wrapper only applies
    when the top entry's viewer is actively displayed).
* **Suspend & Restore Coordination (`AuthenticatedSession.kt`, `ViewerHeroTransition.kt`,
  `MediaViewerTransitionState.kt`):**
  * **Suspending on outward navigation:** When navigating out of `MediaViewerScreen` (e.g. tapping an `AlbumRef` row in
    `MediaInfoPanel`, tapping `"View"` on the album-added snackbar, or opening Phase 7+ `Person`/`Camera`/`Location`/
    `Map`/`Search` destinations), **keep** the current `NavBackStackEntry`'s `ViewerLaunchRequest` in `viewerStack`
    (updating `mediaId` to the latest `activeMediaId`, clearing `sourceRect`/`sourceCorners`, and setting
    `animateOnAppear = false` for future restoration) instead of clearing `viewerLaunch` and `sessionHolder`, then call
    `navController.navigate(...)`. Keep the existing same-route guard when tapping the exact `AlbumDetailRoute(albumId)`
    currently underneath the viewer (dismissing and clearing that entry's viewer instead of pushing a duplicate route).
  * **Clean resource teardown while suspended:** Because `SessionMediaViewer` leaves composition while another
    destination is on top of `navController`:
    * `MediaViewerScreen`'s `DisposableEffect(viewModel)` flushes any pending rotation.
    * `ViewerSystemBarsEffect`'s `DisposableEffect` automatically restores timeline/app system bar appearance and
      default HDR color mode for the pushed screen.
    * `RememberViewerVideoController`'s `DisposableEffect` stops and releases `ExoPlayer` instead of holding hardware
      video decoders/surfaces while suspended (and re-creates cleanly when restored).
  * **Restoring without hero fly-in replay or mid-pop snapping:**
    * Add `val animateOnAppear: Boolean = true` to `ViewerLaunchRequest`, `MediaViewerTransitionState`, and
      `ViewerHeroTransition`.
    * When `animateOnAppear == false` (restored from suspension or process death where `sourceRect == null`), initialize
      `ViewerHeroTransition` with `hasFinishedOpening = true`, `openProgress = 1f`, and `fallbackFadeIn = 1f` (and skip
      `playOpening()` fade-in) because `fallbackFadeIn` otherwise starts at `0f` when `sourceRect == null` and would
      briefly flash/fade over the restored screen.
    * Coordinate overlay mounting with `NavHost`'s `visibleEntries` (via `navController.visibleEntries.collectAsState()`
      plus `currentBackStackEntryAsState()`): keep the suspended viewer unmounted while a pushed destination is still
      animating out (`visibleEntries.size > 1`), then mount `SessionMediaViewer` with `animateOnAppear = false` once the
      spawning `NavBackStackEntry` is the sole visible entry so the fullscreen viewer neither replays the opening flight
      nor snaps abruptly over an exiting `AlbumDetailScreen` mid-predictive-back.
    * Verify `MediaViewerViewModel` restores at `uiState.initialIndex` for its retained `activeMediaId` (even when
      `DeviceFolderProjectionSource` or `AlbumProjectionSource` re-subscribes after `SharingStarted.WhileSubscribed(5_000)`
      expires) without flashing page `0`, and verify `MediaViewerTransitionState.startClosing()` checks
      `boundsRegistry.boundsInRoot(activeItem.id)` dynamically on dismiss so closing after a multi-hop return still flies
      back to the tile if visible or falls back to scale-to-center + fade + `onPreSyncScroll` if the grid scrolled or
      lost bounds.

---

### 5.5B: End-to-End Predictive Back (`NavHost` + `MediaViewerScreen`)

**Goal:** Keep Android predictive back seamless both when popping pushed routes back into a suspended viewer and when
gesturing back inside `MediaViewerScreen` itself.

* **`NavHost` Predictive Pop Transitions (`AuthenticatedSession.kt`):**
  * Keep `NavHost`'s `predictivePopEnterTransition` and `predictivePopExitTransition` active for all pushed routes
    (`DeviceFoldersRoute`, `DeviceFolderDetailRoute`, `AlbumsRoute`, `AlbumDetailRoute`, backup routes, and Phase 6+
    routes).
  * Ensure the spawning `NavBackStackEntry`'s underlying grid stays rendered during the predictive pop gesture (with its
    viewer waiting on `visibleEntries` settlement, or verify `ViewerSystemBarsEffect` re-applies dark viewer bars cleanly
    once the restored viewer mounts).
* **Interactive Predictive Back in `MediaViewerScreen` (`MediaViewerScreen.kt`, `MediaViewerTransitionState.kt`,
  `ViewerDragState.kt`):**
  * Layer back handling inside `MediaViewerScreen` with strict precedence:
    1. **`DateTimeEditDialog`:** Dismiss dialog when `uiState.dateTimeEditState != null` (`BackHandler(enabled =
       uiState.dateTimeEditState != null)`).
    2. **Inline Info Panel:** Keep `BackHandler(enabled = transition.isInfoPanelActive && uiState.dateTimeEditState ==
       null && !transition.isClosing)` to animate the inline `MediaInfoPanel` closed (`transition.requestCloseInfoPanel()`)
       without closing the viewer.
    3. **Viewer Dismiss (`PredictiveBackHandler`):** Guard with `PredictiveBackHandler(enabled =
       !transition.isInfoPanelActive && uiState.dateTimeEditState == null && !transition.isClosing)`:
       * Pause video playback (`videoController.pause()`) as the predictive back gesture begins (`progress` collection
         starts).
       * Drive interactive shrink, slight edge-aware horizontal/vertical translation (`backEvent.swipeEdge` / `progress`),
         and proportional backdrop alpha fade via `MediaViewerTransitionState` / `ViewerDragState` so the live underlying
         grid (`TimelineScreen`, `DeviceFolderDetailScreen`, `AlbumDetailScreen`) is visible behind the shrinking
         viewer—hiding the target tile (`onHiddenTimelineMediaChanged(activeItem.id)`) only when `boundsRegistry` has
         attached bounds, and leaving system bars in viewer mode until the gesture commits.
       * **On completion (commit):** Transition smoothly from the current predictive-back `offset`, `scale`, and
         `backdropAlpha` directly into `transition.startClosing(releaseOffset, releaseScale, releaseBackdropAlpha)`,
         restoring `systemBars.restoreForTimeline()`, flushing pending rotation, and completing the spring flight to the
         origin tile (or scale-to-center fade-out + `onPreSyncScroll`).
       * **On `CancellationException` (gesture aborted):** Smoothly settle the drag state back to resting scale `1f`,
         `Offset.Zero`, and `backdropAlpha = 1f`, and clear `onHiddenTimelineMediaChanged(null)` without dismissing the
         viewer.
  * Verify `PredictiveBackHandler` does not conflict with `viewerVerticalGestures` (`PointerEventPass.Main`),
    `HorizontalPager`, or `TimelineScrubber`'s `systemGestureExclusion()`.

---

### 5.5C: Jump to Timeline from `ViewerTopBar` & Verification

**Goal:** Let users jump straight from any non-Timeline viewer (`DeviceFolder`, `Album`, and future collection sources)
to that exact item in the main Photos timeline, clearing the navigation and viewer stacks cleanly.

* **Eligibility (`MediaViewerViewModel.kt`, `MediaViewerUiState.kt`):**
  * Expose `canJumpToTimeline: Boolean` in `MediaViewerUiState` (or compute from `source` + main `TimelineProjectionStore`
    observation):
    * Must be `false` whenever `source == ViewerSource.Timeline`.
    * When `source != ViewerSource.Timeline`, observe the main `TimelineProjectionStore` (passed alongside the active
      `timelineProjectionStore` or checked via an optional `mainTimelineProjectionSource: TimelineProjectionSource?`) and
      mark `canJumpToTimeline = true` only when the active item's ID (or resolved redirect) is present in the main
      timeline—naturally excluding unowned shared-album items, unbacked-up `LOCAL_ONLY` folder items, and soft-deleted
      Bin items.
* **Tappable Date/Time Pill (`ViewerTopBar.kt`, `ViewerChromeOverlay.kt`):**
  * Pass `canJumpToTimeline: Boolean` and `onJumpToTimeline: () -> Unit` into `ViewerChromeOverlay` → `ViewerTopBar`.
  * When `canJumpToTimeline` is true:
    * Render a subtle affordance cue on the top-center date/time pill (e.g. a compact trailing `KeyboardArrowDown` /
      `OpenInNew` icon or subtle indicator alongside `topTitle`, keeping fixed structure without `animateContentSize()`
      so pager swipes never cause spring relayouts) and attach `.clickable` with ripple calling `onJumpToTimeline()`.
  * When `canJumpToTimeline` is false:
    * Retain the existing no-op `.clickable(indication = null, onClick = {})` absorber so taps on the pill never fall
      through to `ZoomableAsyncImage`'s chrome toggle.
* **Root Pop, Tab Switch & Deferred Scroll Sync (`AuthenticatedSession.kt`, `MainScreen.kt`, `TimelineScreen.kt`,
  `MainViewModel.kt`):**
  * Implement `jumpToTimeline(mediaId: String)` in `AuthenticatedSession`:
    1. Flush any pending rotation / release viewer resources via unmounting, restore system bars, clear the entire
       `viewerStack`, clear `hiddenMediaByEntry` / `pendingScrollByEntry`, and clear all viewer `ViewModelStore`s in
       `SessionViewModelStoreHolder`.
    2. Clear any active multi-selection mode on `timelineViewModel.clearSelection()` and close `mainViewModel.setAvatarMenuOpen(false)` if open.
    3. Pop `navController` back to root `MainRoute` (`navController.popBackStack<MainRoute>(inclusive = false)`).
    4. Switch `MainViewModel` to `MainDestination.PHOTOS` (`mainViewModel.onTabSelected(MainNavTab.PHOTOS)`).
    5. Set `pendingTimelineScrollMediaId = mediaId` passed down to `MainScreen` / `TimelineScreen`.
  * Consume `pendingTimelineScrollMediaId` inside `MainScreen` / `TimelineScreen` (not synchronously at click time,
    because `timelineListState` is unattached whenever `MainDestination != PHOTOS`):
    * Wait via `LaunchedEffect(pendingTimelineScrollMediaId, layout, uiState.isLoading)` until `!uiState.isLoading` and
      `layout.findRowIndexForMedia(mediaId) != null`, reveal the top bar (`topBarVisibility.reveal()`), call
      `timelineListState.scrollToMediaIfNeeded(mediaId, layout)`, and invoke `onPendingTimelineScrollHandled()`.
    * Clear `pendingTimelineScrollMediaId` gracefully if the main `TimelineProjectionStore` finishes loading and no
      longer contains `mediaId`.

* **Verification (5.5):**
  * **JVM unit tests:**
    * `SessionViewModelStoreHolderTest`: per-entry `ViewModelStore` isolation, `pruneViewerStores` preserving suspended
      ancestor stores while clearing popped entries, and full cleanup on user change / `clearStore()`.
    * `ViewerHeroTransitionTest`: `animateOnAppear = false` initializes `hasFinishedOpening = true`, `openFraction = 1f`,
      and `fallbackFadeInFraction = 1f` without an invisible frame-1 flash.
    * `MediaViewerViewModelTest`: `canJumpToTimeline` returns `false` on `ViewerSource.Timeline`, `false` for unowned
      shared-album items and unbacked-up `LOCAL_ONLY` folder items, and `true` for owned timeline items viewed from
      `DeviceFolder` or `Album` (including after ID redirects).
  * **Quality gate:** `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests,
    debug/release/benchmark builds).
  * **On-device check:**
    * Multi-hop stack: `Timeline → Viewer → tap Album in Info → AlbumDetail → Viewer → Back` (pops to Album Viewer at
      exact `activeMediaId` with no hero replay) `→ Back` (to `AlbumDetail`) `→ Back` (pops to Timeline Viewer at exact
      `activeMediaId`) `→ swipe down` (flies cleanly back to the timeline tile).
    * Predictive back: edge-swipe `AlbumDetail` back into a suspended viewer; edge-swipe inside `MediaViewerScreen` with
      Info panel open (closes panel only) vs. closed (interactively shrinks/fades viewer over live grid, and cancels
      smoothly when dragged back); verify rotation / process-death survival with a suspended viewer.
    * Jump to Timeline: open a backed-up item from `AlbumDetail` or `DeviceFolderDetail`, tap the top pill, and verify
      the app pops straight to `MainDestination.PHOTOS` scrolled to that item (including when originating from the
      `Collections` tab); verify unowned shared-album items and unbacked-up `LOCAL_ONLY` folder items keep the pill
      non-interactive.
