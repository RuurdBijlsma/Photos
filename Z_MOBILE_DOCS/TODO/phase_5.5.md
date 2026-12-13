## Phase 5.5: Viewer Navigation Stack, Predictive Back & Jump to Timeline

*(Pre-Phase 6 foundation so deep links out of `MediaViewerScreen` behave identically to web without breaking
visible-grid drag-to-dismiss, multi-hop back stacks, or predictive back.)*

---

### 5.5A: Per-Destination Viewer Overlay & Multi-Hop Restoration

**Goal:** Replace the single global viewer slot above `NavHost` in `AuthenticatedSession` and
`SessionViewModelStoreHolder` with a per-`NavBackStackEntry` viewer hosted inside each viewer-capable destination so
navigating out of `MediaViewerScreen` suspends the spawning viewer and predictive-popping back reveals it natively
across multi-hop chains (`Timeline → Viewer → Album → Viewer → ...`).

* **Host Viewer Inside Each Viewer-Capable Destination (`AuthenticatedSession.kt`):**
  * Move `SessionMediaViewer` from the single overlay above `NavHost` into a shared per-destination wrapper (`ViewerHost`
    around `MainScreen`, `DeviceFolderDetailScreen`, `AlbumDetailScreen`, and future Phase 6+ collection screens) inside
    each `composable<...>` destination's `Box`, while keeping `MediaWriteConsent`, `MediaDeleteConsent`, and
    `SnackbarHost` hosted above `NavHost` at the session root.
  * Suppress accessibility and focus (`hideFromAccessibility()` / `focusProperties { canFocus = false }`) on that
    destination's underlying grid container only when **that entry's** viewer is open (never globally).
  * Because the destination's grid stays mounted directly behind its own viewer, shared-bounds open and swipe-down
    dismiss work identically—and `NavHost` push/pop/predictive-pop transitions animate the entire destination
    (**including its active/suspended `SessionMediaViewer`**) as a single layer, so predictive back from
    `AlbumDetailRoute` reveals the suspended viewer underneath in real time with zero grid flash or snap.
* **Per-Entry Viewer `ViewModelStore` Lifecycle (`SessionViewModelStoreHolder.kt`):**
  * Replace the single `viewerStore: ViewModelStore?` field with a map keyed by `NavBackStackEntry.id`
    (`viewerStores: MutableMap<String, ViewModelStore>`):
    * `viewerStoreForEntry(userId: Int, entryId: String): ViewModelStore`
    * `clearViewerStore(entryId: String)`
    * `clearAllViewerStores()`
    * `pruneViewerStores(activeEntryIds: Set<String>)` (called as `navController.currentBackStack` updates so popped
      entries release their `MediaViewerViewModel`s without clearing suspended ancestor viewers).
  * Clear all `viewerStores` on `activeUserId` changes, `clearStore()`, and `onCleared()`.
  * Key `SessionMediaViewer`'s `viewModel(...)` call by `"${userKey}_viewer_$entryId"` against
    `viewerStoreForEntry(userId, entryId)` so each entry in a multi-hop chain preserves its own `MediaViewerViewModel`
    (`activeMediaId`, `initialIndex`, cached `/item` details, `fullResFiles`, etc.).
* **Per-Entry Viewer State & Saveable Restoration (`AuthenticatedSession.kt`):**
  * Replace the single `viewerLaunch`, single `hiddenMediaId`, `pendingFolderScrollMediaId`, and
    `pendingAlbumScrollMediaId` fields with per-entry state keyed by `NavBackStackEntry.id`:
    * `viewerStack: Map<String, ViewerLaunchRequest>` (persisted across configuration changes and process death via a
      custom `Saver`, saving `entryId`, `mediaId`, and encoded `ViewerSource` while stripping transient `sourceRect` and
      `sourceCorners`, setting `animateOnAppear = false` on restore so configuration changes and process death never
      replay `fallbackFadeIn`, and dropping any restored entry whose `ViewerSource` in Phase 6+ is an unrecoverable
      ephemeral remote query that cannot be reconstructed from route parameters).
    * `hiddenMediaByEntry: Map<String, String>` and `pendingScrollByEntry: Map<String, String>` (keyed by `entryId`, so
      `onPreSyncScroll` only scrolls the spawning destination's grid even when two `AlbumDetailRoute` or
      `DeviceFolderDetailRoute` entries exist on the back stack).
  * Prune `viewerStack`, `hiddenMediaByEntry`, and `pendingScrollByEntry` alongside
    `sessionHolder.pruneViewerStores(activeEntryIds)` as `navController.currentBackStack` changes.
  * Update `openViewer` to check `entryId !in viewerStack` (instead of `viewerLaunch == null`) so opening a viewer from a
    pushed `AlbumDetailRoute` works while `MainRoute`'s viewer is suspended.
  * Scope `isViewerOpen`, `hiddenMediaId`, and `pendingScrollMediaId` passed into each destination (`MainScreen`,
    `DeviceFolderDetailScreen`, `AlbumDetailScreen`) strictly to that `NavBackStackEntry`.
  * In `DeviceFolderDetailScreen` and `AlbumDetailScreen`, invoke `onPendingScrollHandled()` once `!uiState.isLoading`
    even if `scrollToMediaIfNeeded(...)` returns `false` (e.g., item deleted/removed), so stale pending-scroll
    entries never linger.
* **Suspend & Restore Coordination (`AuthenticatedSession.kt`, `ViewerHeroTransition.kt`,
  `MediaViewerTransitionState.kt`, `VideoPlayerPage.kt`, `ViewerSystemBars.kt`):**
  * **Suspending on outward navigation:** When navigating out of `MediaViewerScreen` (e.g. tapping an `AlbumRef` row in
    `MediaInfoPanel`, tapping `"View"` on the album-added snackbar, or opening Phase 7+ `Person`/`Camera`/`Location`/
    `Map`/`Search` destinations), **keep** the current `NavBackStackEntry`'s `ViewerLaunchRequest` in `viewerStack`
    (updating `mediaId` to the latest `activeMediaId`, clearing `sourceRect`/`sourceCorners`, and setting
    `animateOnAppear = false` for future restoration) instead of clearing `viewerLaunch` and `sessionHolder`, then call
    `navController.navigate(...)`. Keep the existing same-route guard when tapping the exact `AlbumDetailRoute(albumId)`
    currently underneath the viewer (dismissing and clearing only that `entryId` from `viewerStack` / `viewerStores`
    instead of pushing a duplicate route).
  * Keep `viewerStack[entryId].mediaId` in sync with `mediaRefreshCoordinator.redirectedMediaIds` (or flush redirects on
    restore) so if a rotation flush (`RotateMediaUseCase` on `appScope`) or `PassTwoReconciler` redirects
    `cloud_oldId -> cloud_newId` while suspended, process-death restoration still points to the new ID.
  * **Resource teardown & top-entry transition gating:** Once a pushed destination finishes entering, `NavHost` unmounts
    the spawning entry from composition (`DisposableEffect` flushes pending rotation, `RememberViewerVideoController`
    releases `ExoPlayer`, and `ViewerSystemBarsEffect` restores system bars). However, during `NavHost` push and
    predictive-pop transitions, both the entering and exiting entries are composed simultaneously. Pass
    `isTopEntry = (entry.id == currentBackStackEntry?.id)` into `SessionMediaViewer`:
    * Gate `VideoPlayerPage` attachment/auto-play on `isTopEntry` so a suspended video does not start playing audio at
      5% of a predictive-back swipe before commit.
    * Gate `ViewerSystemBarsEffect` updates (`onViewerShown` / `onChromeVisibilityChanged` /
      `onInfoPanelAppearanceChanged`) on `isTopEntry` so system bar icons only switch to viewer mode once the pop
      commits and `currentBackStackEntry` becomes the restored entry (and ensure `AlbumDetailScreen`'s
      `DisposableEffect` `onDispose` doesn't overwrite dark viewer bars after commit).
  * **Restoring without hero fly-in replay:**
    * Add `val animateOnAppear: Boolean = true` to `ViewerLaunchRequest`, `MediaViewerTransitionState`, and
      `ViewerHeroTransition`, and key `SessionMediaViewer` / `rememberMediaViewerTransitionState` cleanly on
      `entryId` and `animateOnAppear`.
    * When `animateOnAppear == false` (restored from suspension, rotation, or process death where `sourceRect == null`),
      initialize `ViewerHeroTransition` with `hasFinishedOpening = true`, `openProgress = 1f`, and `fallbackFadeIn = 1f`
      and early-return in `ViewerHeroTransition.playOpening()` so neither `playOpening()` nor `fallbackFadeIn` runs.
    * Verify `MediaViewerViewModel` restores at `uiState.initialIndex` for its retained `activeMediaId` (including after
      process death when `DeviceFolderProjectionSource` or `AlbumProjectionSource` transitions from `Loading` to
      `Loaded`) without flashing page `0`, and verify `MediaViewerTransitionState.startClosing()` checks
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
    routes), sliding the exiting destination away to reveal the spawning entry (and its suspended viewer, if any)
    underneath.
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
       * **Predictive-back state on `ViewerDragState` / `MediaViewerTransitionState`:** `ViewerDragState` currently
         derives `scale`, `backdropAlpha`, and `chromeAlpha` purely from `distanceY` (`offset.y.coerceAtLeast(0f)`),
         which stays near `0` during a horizontal edge swipe. Add explicit predictive-back fields (`predictiveProgress`,
         `predictiveOffset`, `predictiveScale`, `predictiveBackdropAlpha`) driven directly by `BackEventCompat.progress`,
         `swipeEdge`, and vertical touch movement so the viewer shrinks, shifts, and fades proportionally over the live
         underlying grid.
       * Pause video playback (`videoController.pause()`) as the predictive back gesture begins (`progress` collection
         starts), hide the target tile (`onHiddenTimelineMediaChanged(activeItem.id)`) only when `boundsRegistry` has
         attached bounds, and keep system bars in viewer mode until the gesture commits.
       * **On completion (commit):** Transition directly from the current predictive-back `(releaseOffset, releaseScale,
         releaseBackdropAlpha)` into `transition.startClosing(releaseOffset, releaseScale, releaseBackdropAlpha)`,
         restoring `systemBars.restoreForTimeline()`, flushing pending rotation, and completing the spring flight to the
         origin tile (or scale-to-center fade-out + `onPreSyncScroll`).
       * **On `CancellationException` (gesture aborted):** Smoothly settle predictive-back state back to resting scale
         `1f`, `Offset.Zero`, and `backdropAlpha = 1f`, and clear `onHiddenTimelineMediaChanged(null)` without dismissing
         the viewer.
  * Verify `PredictiveBackHandler` does not conflict with `viewerVerticalGestures` (`PointerEventPass.Main`),
    `HorizontalPager`, or `TimelineScrubber`'s `systemGestureExclusion()`.

---

### 5.5C: Jump to Timeline from `ViewerTopBar` & Verification

**Goal:** Let users jump straight from any non-Timeline viewer (`DeviceFolder`, `Album`, and future collection sources)
to that exact item in the main Photos timeline, clearing the navigation and viewer stacks cleanly.

* **Eligibility (`MediaViewerViewModel.kt`, `MediaViewerUiState.kt`):**
  * Expose `canJumpToTimeline: Boolean` in `MediaViewerUiState`:
    * Must be `false` whenever `source == ViewerSource.Timeline`.
    * When `source != ViewerSource.Timeline`, pass `mainTimelineProjectionSource: TimelineProjectionSource?` (omitted /
      `null` for `Timeline` viewers) and map its `TimelineProjectionState.Loaded.items` on `dispatchers.default` into a
      `Set<String>` of IDs (avoiding O(N) main-thread scans across 50k+ items on page swipes). Mark
      `canJumpToTimeline = true` only when the active item's ID (or resolved redirect) is present in that set—naturally
      excluding unowned shared-album items, unbacked-up `LOCAL_ONLY` folder items, and soft-deleted Bin items.
* **Tappable Date/Time Pill (`ViewerTopBar.kt`, `ViewerChromeOverlay.kt`):**
  * Pass `canJumpToTimeline: Boolean` and `onJumpToTimeline: () -> Unit` into `ViewerChromeOverlay` → `ViewerTopBar`.
  * When `canJumpToTimeline` is true:
    * Render a compact trailing cue icon (e.g. `KeyboardArrowDown` / `OpenInNew`) beside `topTitle` inside a `Row` with
      `Modifier.weight(1f, fill = false)` on `topTitle` so long titles ellipsize cleanly without clipping the icon or
      using `animateContentSize()`, and attach ripple-clipped `.clickable` inside the `CircleShape` `Surface` calling
      `onJumpToTimeline()`.
  * When `canJumpToTimeline` is false:
    * Retain the existing no-op `.clickable(indication = null, onClick = {})` absorber so taps on the pill never fall
      through to `ZoomableAsyncImage`'s chrome toggle.
* **Root Pop, Tab Switch & Deferred Scroll Sync (`AuthenticatedSession.kt`, `MainScreen.kt`, `MainViewModel.kt`):**
  * Implement `jumpToTimeline(mediaId: String)` in `AuthenticatedSession`:
    1. Clear the entire `viewerStack`, `hiddenMediaByEntry`, `pendingScrollByEntry`, and all viewer `ViewModelStore`s in
       `SessionViewModelStoreHolder` (`clearAllViewerStores()`), letting unmounted viewers flush pending rotation and
       restore system bars cleanly.
    2. Clear any active multi-selection mode on `timelineViewModel.clearSelection()` and close
       `mainViewModel.setAvatarMenuOpen(false)` if open.
    3. Pop `navController` back to root `MainRoute` (`navController.popBackStack<MainRoute>(inclusive = false)`).
    4. Switch `MainViewModel` to `MainDestination.PHOTOS` (`mainViewModel.onTabSelected(MainNavTab.PHOTOS)`).
    5. Set `pendingTimelineScrollMediaId = mediaId` passed down to `MainScreen`.
  * Consume `pendingTimelineScrollMediaId` directly inside `MainScreen` when `uiState.destination ==
    MainDestination.PHOTOS` (where `timelineListState`, `timelineUiState`, and `topBarVisibility` all live;
    `timelineListState` is unattached whenever `MainDestination != PHOTOS`):
    * Wait via `LaunchedEffect(pendingTimelineScrollMediaId, timelineUiState.layout, timelineUiState.isLoading,
      mainProjectionState)` until `!timelineUiState.isLoading`:
      * Call `topBarVisibility.reveal()` and `timelineListState.scrollToMediaIfNeeded(mediaId, timelineUiState.layout)`;
        if it returns `true`, invoke `onPendingTimelineScrollHandled()`.
      * **Stage 1 vs. Stage 2 guard:** Because `ObserveTimelineUseCase` emits Stage 1 (top 2 months, already setting
        `isLoading = false`) before Stage 2 (~150ms debounce), do **not** clear `pendingTimelineScrollMediaId` solely
        because `scrollToMediaIfNeeded` returned `false`. Only clear it as missing if `mainTimelineProjectionStore.state`
        is `TimelineProjectionState.Loaded` and does **not** contain `mediaId`; if it *does* contain `mediaId`, keep
        waiting for Stage 2's `layout` emission.

* **Verification (5.5):**
  * **JVM unit tests:**
    * `SessionViewModelStoreHolderTest`: per-entry `ViewModelStore` isolation, `pruneViewerStores` preserving suspended
      ancestor stores while clearing popped entries, and full cleanup on user change / `clearStore()`.
    * `ViewerHeroTransitionTest`: `animateOnAppear = false` initializes `hasFinishedOpening = true`, `openFraction = 1f`,
      `fallbackFadeInFraction = 1f`, and keeps `playOpening()` a no-op without an invisible frame-1 flash.
    * `MediaViewerViewModelTest`: `canJumpToTimeline` returns `false` on `ViewerSource.Timeline`, `false` for unowned
      shared-album items and unbacked-up `LOCAL_ONLY` folder items, and `true` for owned timeline items viewed from
      `DeviceFolder` or `Album` (including after ID redirects), using O(1) ID-set lookup.
    * Stage 1 vs. Stage 2 `pendingTimelineScrollMediaId` retention check (verifying Stage 1 emission does not drop a
      jump to an older item before Stage 2 layout arrives).
  * **Quality gate:** `./gradlew qualityCheck` (Spotless, Android Lint + `compose-lint-checks`, JVM unit tests,
    debug/release/benchmark builds).
  * **On-device check:**
    * Multi-hop stack: `Timeline → Viewer → tap Album in Info → AlbumDetail → Viewer → Back` (pops to Album Viewer at
      exact `activeMediaId` with no hero replay) `→ Back` (to `AlbumDetail`) `→ Back` (predictive pop smoothly reveals
      suspended Timeline Viewer at exact `activeMediaId`) `→ swipe down` (flies cleanly back to the timeline tile).
    * Status bars & video gating: verify `AlbumDetailScreen`'s `onDispose` does not leave light status bar icons over a
      restored dark viewer, and verify a suspended video doesn't start playing mid-predictive-back before commit.
    * Predictive back in viewer: edge-swipe inside `MediaViewerScreen` with Info panel open (closes panel only) vs.
      closed (interactively shrinks/fades viewer over live grid, and cancels smoothly when dragged back); rotate while on
      `AlbumDetail` with a suspended viewer (and test process-death survival) to verify `entryId` matching and
      `animateOnAppear = false`.
    * Jump to Timeline: open a backed-up item older than 2 months from `Collections → AlbumDetail` or
      `DeviceFolderDetail`, tap the top pill, and verify the app pops straight to `MainDestination.PHOTOS` with the top
      bar revealed and scrolled to that item; verify unowned shared-album items and unbacked-up `LOCAL_ONLY` folder
      items keep the pill non-interactive.
