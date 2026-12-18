## Phase 16: Motion Photos & 3D Panoramas

**Goal:** Play motion photos in the viewer (server-extracted `motion.mp4` for cloud items; bounded copy of the
embedded MP4 byte range for local XMP container/legacy items) and render
the server's tiled panoramas in a native 3D viewer, with the existing flat zoomable photo as the always-available
fallback. No backend changes: `/api/photos/{id}/item` already returns `has_thumbnails`, `use_panorama_viewer`,
`panorama_config`, and `media_features.{is_motion_photo, motion_photo_presentation_timestamp}`, motion videos live at
`/thumbnails/{cloudId}/motion.mp4`, and pano tiles live under `/hosted/pano/{cloudId}`.

---

### 16A: Motion Photos

**Goal:** The viewer knows an item is a motion photo, resolves the video source (cloud `motion.mp4` or local XMP byte
range), and plays it muted on the still photo with the same autoplay-once/stop/lifecycle rules as the web viewer.
Shipped and hardened by the 2026-12 cleanup: motion state lives in the viewer ViewModel/loader, one shared ExoPlayer
serves both source kinds, and the source is resolved exactly once per composition.

- [x] **DTO, domain & mapping (`MediaItemDtos.kt`, `MediaDetails.kt`, `MediaDetailsRepositoryImpl.kt`):**
    - `MediaFeaturesDto` carries `@SerialName("is_motion_photo") val isMotionPhoto: Boolean = false` plus
      `@SerialName("motion_photo_presentation_timestamp") val motionPhotoPresentationTimestamp: Long? = null`
      (microseconds; selected by `MediaItemStore::find_by_id`). `has_thumbnails` is deliberately **not** in
      `FullMediaItemDto`/`MediaDetails`: `TimelineMediaProjection` already carries `hasThumbnails`, and it does not
      guarantee `motion.mp4` exists anyway (`thumbs_exist()` early-returns, so pre-existing items can have
      `has_thumbnails = true` with no motion video, making a 404 normal).
    - `MediaDetails` carries `isMotionPhoto: Boolean = false` and
      `motionPhotoPresentationTimestampUs: Long? = null` (defaults at the end so existing callers and tests compile),
      mapped in `MediaItemWithAlbumsDto.toDomain()`; guarded by `MediaDetailsMappingTest`.
    - No new API endpoints or service methods: `/thumbnails/{cloudId}/motion.mp4` is served publicly from the
      thumbnails root, and `/api/photos/{cloudId}/item` already carries both fields.
    - **Server detection note:** the server does not parse `Container:Directory` XMP; it only detects companion
      sidecars, `MotionPhotoVideo`/`EmbeddedVideoFile`, legacy `MicroVideoOffset`, or raw `ftyp` carving. Because the
      worker extracts motion video only when `is_motion_photo` is true, `is_motion_photo = false` means no
      `motion.mp4` was generated — so local XMP parsing is the only path for Android motion photos the server missed,
      and cloud playback is correctly gated on `is_motion_photo`.
- [x] **Motion source resolution (`LocalMotionPhotoReader.kt`, `MotionPhotoXmpParser.kt`,
  `MotionPhotoSourceResolver.kt`, under `features/viewer/components/`):**
    - IO is split from pure logic so everything but the reader is JVM-testable:
        - `LocalMotionPhotoReader` implements `LocalMotionPhotoReaderSource`
          (`suspend fun read(uriString): LocalMotionVideo?`), built with `(appContext, dispatchers)` and run on
          `dispatchers.io`. XMP and file size come from the **same** `openFileDescriptor`
          (`ExifInterface(pfd.fileDescriptor)` + `pfd.statSize`; HEIC + JPEG both supported on `minSdk = 35`);
          `MediaStore.setRequireOriginal` is tried only when `MediaPermissions.hasLocationAccess` allows it (matches
          `LocalMediaInfoReader.openExif`), falling back to the plain URI. No JVM test — Android IO only, house
          precedent; the pure parser and resolver carry the tests.
        - `MotionPhotoXmpParser` (pure): walks the XMP packet as W3C DOM (`DocumentBuilderFactory` with secure
          processing, keeping `isNamespaceAware = false` so unprefixed/sloppy OEM tags parse cleanly) instead of
          regexes, so attribute-style **and** child-element-style declarations both
          parse. Per element it builds a `localName → text` map from attributes plus direct child elements' text; an
          element whose map has `Semantic == "MotionPhoto"` with `Mime` (case-insensitive) `video/mp4` and `Length`
          in `1..fileSize` is the container item (`startOffset = fileSize - length`); otherwise an element with
          `MicroVideo == "1"` and `MicroVideoOffset` in `1..fileSize` is the legacy format
          (`startOffset = fileSize - microVideoOffset`). Timestamp: first
          `MotionPhotoPresentationTimestampUs`, else `MicroVideoPresentationTimestampUs` (**microseconds**,
          `us / 1_000L`). Malformed XML → `null`.
        - `MotionPhotoSourceResolver` (pure): takes
          `(details, localContentUri, localMotionVideo: LocalMotionVideo?, cloudId, baseUrl, isOnline,
          timelineHasThumbnails)` and returns `MotionPhotoSource?`
          (`LocalRange(uri, startOffset, length, targetMs)` or `Cloud(url, targetMs)`).
    - **Local first:** local XMP playback wins whenever the embedded range parsed — it never waits on the `/item`
      fetch. Reject invalid ranges (`length <= 0`, `startOffset < 0`, `startOffset + length > fileSize`,
      huge/overflow) and return `null` so the still photo stays untouched.
    - **Cloud fallback** (e.g. `SYNCED` whose local XMP failed, or a local URI that is no longer readable, and
      `CLOUD_ONLY`): only when
      `details.isMotionPhoto && timelineHasThumbnails && !cloudId.isNullOrBlank() && isOnline`, use
      `${baseUrl}/thumbnails/$cloudId/motion.mp4`. `TimelineMediaProjection` already carries `hasThumbnails`, so
      only `isMotionPhoto` and the presentation timestamp need `/item`; do not delay local playback on the fetch. A
      missing/404/empty `motion.mp4` (`generate_motion_thumbs` returns `false` without writing it, or the thumbnail
      bundle pre-dates motion extraction) is a normal no-motion case, not an error.
    - **Scope limit:** ignore `MotionPhotoVideo`/`EmbeddedVideoFile` binary tags and companion `.mov`/`.mp4`
      sidecars for local playback. The server extracts them into `motion.mp4` for uploaded items, but a
      `LOCAL_ONLY` item has no server copy, so those formats show no motion UI until uploaded (Android
      MediaStore also exposes Live Photo companions as separate items). Documented in the verification
      checklist rather than silently failing.
    - **Probe ownership:** the XMP probe lives in `ViewerMetadataLoader`, not in a Compose effect: when a page
      settles it probes the local file keyed by `uri#imageRevision`, so an in-place overwrite (which bumps
      `imageRevisionById`) re-probes instead of replaying stale offsets. The result publishes into
      `MediaViewerUiState.motionVideosById` (a `null` value means probed without motion) and is trimmed together
      with details/local info to the same ±2 window (`infoKeep`). Offline/local-only items still play because only
      the settled page is ever probed.
    - **Target duration:** prefer `details.motionPhotoPresentationTimestampUs` (microseconds → ms via
      `us / 1_000L`), else XMP timestamp, else `null`; `MotionPhotoTarget.resolveTargetMs` uses `durationMs / 2`
      when the target is `null`, `<= 0`, or beyond the actual player duration. Mirror web `PhotoViewer.vue`'s
      `presentationTimestampUs / 1e6` / `duration / 2` rule.
- [x] **Motion player (`MotionPhotoController.kt`, `MotionPhotoCache.kt`, under `features/viewer/components/`):**
    - **One dedicated, lazily-built `ExoPlayer`** for motion photos rather than extending `ViewerVideoController`:
      that controller owns the full video chrome/quality/caching/loop/speed state machine, and motion photos are
      still photos (`isVideo == false`) with no player UI. Built on first play and **never rebuilt when the source
      kind flips**: one unified `DefaultDataSource.Factory(appContext, OkHttpDataSource.Factory(okHttpClient))`
      serves local `file://` and cloud `https://` alike (the same pattern `ViewerVideoController` uses — consistent
      cookies, redirects, `DynamicBaseUrlInterceptor`, and user-CA trust — and no per-scheme factory map needed).
      Tuned `DefaultLoadControl` (5 s min / 15 s max / 1 s for playback / 2 s after rebuffer — smaller than the
      shared video player's 15 s/30 s because motion clips are short and should start instantly). `AudioAttributes`
      builder (`USAGE_MEDIA` / `AUDIO_CONTENT_TYPE_MOVIE`) with `handleAudioBecomingNoisy = false`; `volume = 0f`
      always; `repeatMode = REPEAT_MODE_OFF`. The player is exposed as Compose state
      (`var player: ExoPlayer? by mutableStateOf`) so the overlay can attach a surface to it.
    - **Local source: bounded copy-to-cache only.** `MotionPhotoCache` — behind a `MotionPhotoCacheStore` interface
      so JVM tests and the DI graph can fake/swap it — copies the XMP byte range into
      `cacheDir/motion_cache/{sanitizedUri}_{start}_{length}.mp4` on `dispatchers.io`, then plays the file.
      `SingleFlightGroup` dedupes concurrent copies of the same range; a 100 MB LRU trimmed under a lock by
      `lastModified` bounds the directory; the copy fast-paths through a seekable fd
      (`channel.position(startOffset)`) and falls back to `openInputStream` + skip when the channel is not seekable.
      `evict(uri)` / `clear()` are the invalidation hooks — the viewer evicts an item's bytes on `imageRevision`
      bump, and an `evictedAt` epoch map discards in-flight copies that were evicted mid-copy (publish compares the
      copy's start against the eviction time). Cleared on sign-out with the other caches. A ranged `BaseDataSource`
      remains a later optimization, not part of v1.
    - **Cloud source:** plain `MediaItem.fromUri(url)` with MIME `video/mp4` through the same OkHttp-backed factory.
      Any `onPlayerError(PlaybackException)` — including a 404 from a legacy `is_motion_photo = true` item without
      `motion.mp4` — stops silently, hides the overlay, and marks the item failed (`onMotionFailed`); motion
      playback never shows error UI, never logs, and leaves the still photo intact (never a snackbar either).
    - Player config: `playWhenReady = true`, seek to `0`; on `STATE_READY` read `duration`; a 33 ms poll (the video
      controller's cadence) compares `currentPosition` with `MotionPhotoTarget.resolveTargetMs(...)` and calls
      `stop()` as soon as it is reached; `STATE_ENDED` also stops. No auto-resume on `ON_START`.
    - **Lifecycle:** `stop()` (clears the media items, keeps the player instance) on page change, swipe start,
      zoom, hero travel, info-panel open, drag, and target reached; `stopAndRelease()` only on `ON_STOP`,
      `!isTopEntry`, closing (`closingState`), and dispose. `stop()` clears `activeMediaId` first so listener
      callbacks never observe a stale id mid-teardown.
    - **Overlay rendering:** Media3's Compose `PlayerSurface` (texture mode — a programmatic `PlayerView` defaults
      to `SurfaceView`, which mismatches `MediaViewerPager`'s `graphicsLayer`), sized by
      `rememberPresentationState(player)`'s `videoSizeDp` with the item's aspect ratio as fallback, and revealed by
      a ~120 ms alpha crossfade gated on `hasRenderedFirstFrame && videoSizeDp != null && canPlay`: the still photo
      shows through until the first frame renders (no black flash, no shutter). The surface is composed as soon as
      playback starts (ExoPlayer drops frames and never fires `onRenderedFirstFrame` with no surface attached), and
      is hidden — not scaled — whenever motion must not play (zoom start, info-panel open, hero travel, drag,
      closing, failed), because it sits outside the zoom/hero transform.
- [x] **Viewer integration, autoplay & preferences (`MediaViewerScreen.kt`, `MediaViewerPager.kt`,
  `MediaViewerUiState.kt`, `MediaViewerViewModel.kt`, `ViewerMetadataLoader.kt`, `ViewerEffects.kt`,
  `ViewerBottomBar.kt`, `ViewerChromeOverlay.kt`, `MotionPhotoPreferencesStore.kt`):**
    - **State ownership:** `MediaViewerUiState` carries `motionVideosById` (probe results) and `failedMotionIds`;
      the autoplayed set is ViewModel-private (`hasAutoplayedMotion` / `markMotionAutoplayed`) — session-scoped
      bookkeeping the UI never reads, so it stays out of `UiState`. On any prepare/404/error, `markMotionFailed`
      adds the id to `failedMotionIds` so the pill/overflow entry hides after the first failure (a legacy
      `is_motion_photo = true` item without `motion.mp4` must not re-request on every tap).
    - **One resolution per composition:** `MediaViewerScreen` computes a single
      `remember(activeItem, activeDetails, activeLocalMotionVideo, baseUrl, isOnline)` via
      `MotionPhotoSourceResolver.resolve` (`activeLocalMotionVideo = uiState.motionVideosById[activeItem.id]`); the
      pager passes `activeMotionSource` (null for non-settled pages) to `MotionPhotoOverlay`, and the chrome reads
      the same source for the pill/overflow entry. The old Compose `MotionPhotoSession` and the Screen-side probe
      effect are gone.
    - **Autoplay:** `MotionPhotoOverlay` composes for every settled current page of a non-video item with a nullable
      source; a `LaunchedEffect` keyed on `(item.id, source != null, autoplayEnabled, canPlay)` reads the latest
      source via `rememberUpdatedState` and marks the item autoplayed **before** starting the byte-range copy, so a
      `/item` response arriving mid-copy can neither cancel nor double-fire the autoplay. Playback starts only when
      the page is settled, `isTopEntry`, not opening/dragging/closing, not zoomed (`!isZoomed`), info panel closed,
      not failed, and `motionPhotoPreferences.autoplayEnabled` is true (web resets `hasAutoplayedMotion` only when
      the media item id changes; here the set lives for the viewer session).
    - Preference: `MotionPhotoPreferencesStore` + `MotionPhotoPreferencesSource` (default `autoplayEnabled = true`,
      DataStore key `motion_photo_autoplay`, in-memory source for JVM tests, wired through `StorageModule` /
      `AppContainer` exactly like `VideoPreferencesStore`), so Phase 15 Settings can expose a toggle later.
    - **Manual replay/toggle:** a **"Motion"**/"Stop" pill rendered inside `ViewerBottomBar` (circle `Surface` with
      the house `ViewerPillColor`/`ViewerPillBorder`, `PlayArrow`/`Stop` icon, white `labelLarge`) above the action
      pill — so it never overlaps it and fades with `chromeAlpha` — plus a **"Play motion photo"** entry in
      `ViewerTopBar`'s overflow menu shown only for the active motion-photo item. Both go through the shared
      `playMotionSource(...)` helper (copy-then-play for local ranges). Hide both for videos, non-motion photos,
      failed items, and while the pano 3D mode (16B) is active.
    - Stop/hide on every transition that already stops video: page change or swipe (`ViewerTransitionEffects` /
      `ViewerPagerBindingEffects` — the pager also stops motion the moment `isScrollInProgress` turns true),
      closing/predictive back, **zoom start (`isZoomed` becoming true)**, **info-panel open
      (`transition.isInfoPanelActive`) and its vertical drag**, rotation/edit mutation, opening hero/hero travel,
      **`!isTopEntry` (another route covers the viewer)**, app background (`LifecycleEventObserver` `ON_STOP`), and
      `onVerticalDragStart` in `MediaViewerScreen`. Stop and release on `ON_STOP`; do not auto-resume on
      `ON_START`.
    - Keep `isVideo` untouched so the still photo's zoom, info, actions, and hero transition continue working while
      motion plays (the overlay sits on top of the photo). Mirror web's `playMotionPhotos` default-on behavior;
      audio is always muted.
- [ ] **Verification (16A):**
    - JVM unit tests (shipped, green):
      `MotionPhotoXmpParserTest` (container `Container:Directory` with MotionPhoto length, legacy
      `MicroVideoOffset`, attribute-style **and** child-element-style packets, uppercase MIME, padding/gain-map
      items, malformed/empty XMP, zero/out-of-range length, timestamp tag precedence);
      `MotionPhotoSourceResolverTest` (local vs cloud priority, cloud URL only when `isMotionPhoto` and
      `timelineHasThumbnails`, offline/404 silent `null`, microsecond→millisecond conversion incl. zero/negative
      fallback); `MotionPhotoTargetTest` for the pure stop-at-target helper (`timestamp` preferred, `duration / 2`
      fallback for `null`/`<= 0`/beyond-duration, clamp to duration); `MotionPhotoCacheTest` (offset/length
      clamping, EOF, overflow, truncated source, single-flight dedupe, LRU trim, evict re-copies);
      `MediaDetailsMappingTest` for the new fields; `MotionPhotoPreferencesStoreTest`; and
      `MediaViewerViewModelTest` motion cases (settled-page probe, `imageRevision` bump evicts cached bytes and
      re-probes the settled page, failure marking).
    - On device (re-run against the refactored build): Pixel/Samsung/Android motion JPEG (container and legacy
      MicroVideoOffset), iPhone Live Photo synced through the server (`has_thumbnails` + `motion.mp4`), `CLOUD_ONLY`
      item with `has_thumbnails = false` (no motion, no error), **legacy `is_motion_photo = true` item whose
      `motion.mp4` 404s (pill hides after first failure)**, local item offline, **a `LOCAL_ONLY` file using
      `MotionPhotoVideo`/`EmbeddedVideoFile` or a companion sidecar (no motion UI — expected scope limit)**,
      stop-at-target/timeout, two-finger zoom stops motion, vertical drag/back/close stops immediately, **pushing
      another route above the viewer (`!isTopEntry`) stops motion**, screen lock (`ON_STOP`) stops, autoplay happens
      once only, manual pill/overflow replays, and disabled preference does not autoplay. Refactor-specific:
      swiping across two motion photos shows no player-rebuild hitch (no black flash), the pill never overlaps the
      action pill and fades with the chrome, rotating an item mid-view then reopening re-probes, and
      `adb shell du -sk /data/data/dev.ruurd.photos/cache/motion_cache` stays bounded after many plays.
    - Run `./gradlew qualityCheck` and `./gradlew :app:testDebugUnitTest`.

---

### 16B: 3D Panoramas

**Goal:** When the server flags an item with `use_panorama_viewer` and supplies a Pannellum `multires` config, render
its tiled cube faces natively with `TextureView` + EGL/GLES (no `WebView`, no Filament dependency, no `GLSurfaceView`
surface-layer issues) with touch pan/pinch FOV and a toggle back to the flat zoomable photo; unavailable/unsupported
configs fall back to the flat photo.

- [ ] **DTO, domain & config parsing (`MediaItemDtos.kt`, `MediaDetails.kt`, `PanoramaConfig.kt`,
  `MediaDetailsRepositoryImpl.kt`):**
    - Add `@SerialName("panorama_config") val panoramaConfig: JsonObject? = null` to `FullMediaItemDto` (keep
      `kotlinx.serialization.json` types out of the domain by parsing in the mapper), and
      `panoramaConfig: PanoramaConfig? = null` to `MediaDetails`.
    - Add `PanoramaConfig` (immutable, in `domain/model/`): `type` (only `"multires"` supported), `multiRes`
      (`missingTiles: String?`, `path: String = "/%l/%s%y_%x"`, `fallbackPath: String?`,
      `extension: String = "webp"`, `tileResolution: Int`, `maxLevel: Int`, `cubeResolution: Int`), and optional
      `haov`, `minYaw`, `maxYaw`, `vaov`, `vOffset`, `minPitch`, `maxPitch`, `backgroundColor: List<Float>` (floats
      0..1), `northOffset`. The server writes this straight from `panorama-tiler`'s `PannellumConfig` (camelCase:
      `multiRes`, `missingTiles`, `fallbackPath`, `tileResolution`, `maxLevel`, `cubeResolution`, `haov`, `minYaw`,
      `maxYaw`, `vaov`, `vOffset`, `minPitch`, `maxPitch`, `backgroundColor`, `northOffset`, `type: "multires"`).
    - Parse strictly but tolerantly: unknown/missing fields → `null`; require `type == "multires"`, non-null
      `multiRes` with positive `tileResolution`/`cubeResolution`, **`maxLevel >= 1`** (the tiler always emits
      `levels >= 1` and writes `maxLevel: levels`, so `0` yields an empty level range/`levelSize` at
      `maxLevel - level`), non-blank `extension`; default
      `path` when null/blank; normalize `extension` (strip a leading `.`) and strip a trailing `/` from `path`. Do not
      use the `/api/photos/{id}/pano-config` endpoint — `/item` already delivers the config (the endpoint remains a
      web fallback only).
    - Gate 3D UI on `details.usePanoramaViewer && details.panoramaConfig != null && detail is a still photo`; if
      `usePanoramaViewer` is true but config is null/invalid, keep the flat photo with no toggle.
- [ ] **Tile URL/layout math (`PanoramaTiles.kt`, new under `features/viewer/components/pano/`):**
    - Build tile URLs from `${baseUrl}/hosted/pano/${cloudId}` + `path` with `%l` (level), `%s` (face letter from
      `['f','b','u','d','l','r']`, matching the tiler's Hugin face order), `%y` (row), `%x` (column), plus
      `.${extension}`. Example config produces `/1/f0_0.webp` style paths under the item's hosted folder. Document
      the face-axis convention against the renderer: `%y` counts rows **top-to-bottom** in each tile image while GL
      texture `V` is measured bottom-up — inset tile-edge sampling by half a texel (or share the border pixels
      between adjacent tiles) so `GL_CLAMP_TO_EDGE` linear filtering never bleeds a neighbor tile's color at a seam.
    - Derive level size: `levelSize(level) = cubeResolution / 2^(maxLevel - level)` (the tiler's pyramid levels, with
      level `maxLevel` = full `cubeResolution`); tiles per side = `ceil(levelSize / tileResolution)`; edge tiles may be
      smaller than `tileResolution`. `path` may contain any subset/order of placeholders — substitute all four, then
      append `.extension` after the path (matching Pannellum's rule; `fallbackPath` is not needed for the first
      version — see scope fallback).
    - Treat missing tiles (`404`) as transparent/background, **including at the preview level and for whole faces** —
      the tiler skips empty tiles for partial panoramas (`is_partial`/`is_region_empty`), so a cylindrical/frontal
      pano legitimately 404s every tile of an unused face. Never interpret a 404 tile as a preview failure or exit
      pano mode for it. Do not implement Pannellum's `missingTiles` string grammar beyond skipping tiles that fail to
      load (partial panoramas get `minYaw`/`maxYaw`/`minPitch`/`maxPitch` clamping). Partial FOV inputs are already
      projected by the tiler onto a standard 6-face cube — the config's `minYaw`/`maxYaw`/`minPitch`/`maxPitch`
      carry the used bounds, so the renderer always draws six faces and only clamps the camera. `backgroundColor`
      (normalized floats) is used to clear the GL viewport; default black.
    - Level selection: start at a low level (`min(1, maxLevel)` or the smallest level whose tile grid is ≤ 2×2) for
      an immediate preview, then load the level whose face resolution is closest to the viewport's largest dimension
      (clamp to `maxLevel`) and refine when zooming in. Do not fetch all levels/faces at once; fetch visible/current
      level tiles lazily. Keep this tile culling and level selection in `PanoramaTiles` (pure Kotlin, JVM-testable):
      visible-face selection for yaw 0/90/180/270, pitch ±85°, partial bounds, and zoom FOV all have unit tests.
      Cache decoded textures **in memory only** — `NetworkModule.okHttpClient` has no disk
      `Cache`, so offline panos stay flat (accepted) rather than adding a cache to the shared client.
- [ ] **Native OpenGL ES renderer (`PanoramaTextureView.kt`, `PanoramaRenderer.kt`, `PanoramaCamera.kt`,
  `PanoramaTextureCache.kt`, new under `features/viewer/components/pano/`):**
    - Split state from GL work like the video path does: `rememberPanoramaController` (controller object + Compose
      lifecycle, mirroring `RememberViewerVideoController`) owns camera state, pano mode, and tile-load
      orchestration, while `PanoramaRenderer` owns the EGL/render-thread work.
    - Use a `TextureView` with a dedicated render thread + EGL14 context (EGL config `RGB_565` optional / `RGBA_8888`,
      GLES 2.0 compatible shaders, ES 3.0 available on `minSdk = 35`) rather than `GLSurfaceView`: it is a normal
      view, so Compose alpha/transforms and chrome layering work, and there is no separate SurfaceView surface to
      mismatch `MediaViewerPager`'s `graphicsLayer` or draw over chrome. Render on demand (wake the render thread on
      camera/texture changes) or continuously while touching/animating; draw a skybox cube using a vertex shader that
      rotates by yaw/pitch and projects with a perspective matrix (FOV/hfov).
    - **Texture budget:** use one texture per **tile** (not one giant texture per face — a 4096² RGBA face is 64 MB and
      six faces ~384 MB) and cap the loaded level so a face is at most ~2048 px on the long edge (or ~64 MB total
      texture budget across cached tiles/faces, whichever is smaller), refining only visible faces. Decode tile images
      off the GL thread (`OkHttp` shared client → `BitmapFactory` → WebP supported natively) and upload textures on the
      GL thread (`GLUtils.texImage2D` with ARGB_8888, `GL_LINEAR` filtering + wrap clamp; mipmaps only if cheap),
      posting upload work to the render thread loop and waking it to redraw after each upload. Recycle each bitmap
      immediately after upload; queue GL texture deletions through a pending-deletion list consumed by the render
      thread, so `release()`/`onSurfaceTextureDestroyed` called from any thread never deletes a texture off the GL
      thread. Keep the in-memory texture cache bounded (evict least-recently-used tiles); reuse the existing
      OkHttp client rather than adding an image library.
    - Camera model (`PanoramaCamera` pure Kotlin so it is JVM-testable): yaw (degrees, wrap 0..360, optionally clamped
      to `minYaw..maxYaw` when present), pitch (clamped to `minPitch..maxPitch` when present, else ±85°), horizontal
      FOV (default ~75°, pinch clamped ~25°..110°), drag sensitivity scaled by FOV/viewport so panning feels
      consistent across screen sizes; map initial orientation from `haov`/`vaov`/`vOffset` (center view at yaw 0,
      pitch 0; apply `northOffset` only if trivial — north-up alignment is not required for v1).
    - Touch input on the `TextureView` (or Compose pointer input around it): one-finger drag pans yaw/pitch; pinch
      scales FOV; **consume drags/pinches** while 3D mode is active and disable the viewer's `HorizontalPager` swipe,
      vertical drag-to-close, and info-panel drag so panning never changes page or closes the viewer
      (`MediaViewerScreen` / `MediaViewerPager` `isPagerScrollEnabled` and `viewerVerticalGestures` guards). A
      single tap (no drag/pinch) calls the viewer's existing `onTapPage` so tap-to-toggle-chrome still works in pano
      mode. While in pano mode, back exits pano mode first: add a
      `BackHandler(enabled = isTopEntry && panoActiveMediaId != null && !transition.isClosing &&
      !transition.isOpeningHero) { exitPano() }` **after** the existing `PredictiveBackHandler` (and disable that
      predictive handler while pano is active) but **before** the opening-hero/closing handlers, so the closing
      handler still wins during the close animation and the pano handler never swallows a closing back press.
- [ ] **Viewer toggle & lifecycle (`MediaViewerScreen.kt`, `MediaViewerPager.kt`, `MediaViewerUiState.kt`,
  `ViewerTopBar.kt`):**
    - Add `panoActiveMediaId` (or per-page `isPanoMode`) to viewer state; reset to `null` on page change, close,
      deletion, entering info panel/rotation, **`!isTopEntry` (route pushed above viewer)**, and app background if
      desired. `MediaViewerScreen` already stops video when `isTopEntry` turns false; wire pano reset there too. Keep
      the flat `ZoomablePhotoPage` composed beneath the pano `TextureView` only as an instant return — **do not
      promise preserving zoom state**, since the toggle is offered only when unzoomed (see below).
    - Show the web-matching pill **"Enter 3D Panorama"** / **"View as Photo"** (panorama icon/image icon) over the
      active panorama page, positioned bottom-center above the chrome, visible only when the page is settled/top-entry
      and not zoomed, hidden while the info panel is expanded or a transition is running. The toggle is hidden when
      zoomed, so there is no zoom-reset path to build; entering pano is only possible from the unzoomed flat photo, and
      "View as Photo" returns to that flat photo (not a zoomed state). Toggling off removes the `TextureView`. Also
      hide the motion-photo pill/playback (16A) while pano is active.
    - Lifecycle/offscreen: stop/pause the EGL render thread and cancel in-flight tile loads via `TextureView`
      `SurfaceTextureListener`/attachment plus Compose ON_STOP-ON_START, and release textures/EGL surface when the page
      leaves composition (`DisposableEffect`), when swiping away, closing, `!isTopEntry`, app background, or toggling
      off. Orientation/config changes recreate the view while preserving yaw/pitch/FOV in `rememberSaveable` state.
    - **Fallback:** snap to the pano view on its first drawn frame (no alpha fade — `TextureView` still snaps rather
      than animating opacity for v1) and ensure the pano view is removed before any pager/hero transform or closing
      animation runs. Exit pano mode and keep the flat photo only when `TextureView`/EGL setup fails, the config is
      unsupported, or **no tile for the current view loads at all** (e.g. offline); individual 404 tiles (including a
      partial pano's empty faces/preview tiles) are background, not failure. No crash, no persistent error UI (one
      snackbar at most if the user explicitly tapped the toggle). Offline cloud panoramas stay flat.
- [ ] **Verification (16B):**
    - JVM unit tests: `PanoramaConfigParsingTest` (full multires config, partial config with `haov`/`vaov`/bounds/
      `backgroundColor`/`northOffset`, missing/invalid `multiRes`, `maxLevel = 0` rejected, unknown `type`, null
      config, path/extension normalization); `PanoramaTilesTest` (URL construction for all 6 faces/levels/x/y with
      `%l/%s%y_%x` and extension, leading/trailing slash handling, level sizes/tile grids edge cases, custom path
      templates, **visible-face culling for yaw 0/90/180/270, pitch ±85°, partial bounds, zoom FOV**);
      `PanoramaCameraTest` (yaw wrap/clamp to `minYaw`/`maxYaw`, pitch clamp to `minPitch`/`maxPitch`/±85°,
      FOV pinch clamps, drag delta scaling); `PanoramaTextureCacheTest` (LRU eviction order, GL texture deletion
      queueing).
    - On device: full-sphere equirectangular pano from the server (`use_panorama_viewer = true`), **partial/
      cylindrical pano (empty faces 404 without exiting pano or falling back)**, preview-then-sharp tile upgrade, no
      seam at yaw 0/360, panning never swipes page or closes viewer, single tap still toggles chrome in pano mode,
      pinch FOV works with chrome, back exits pano before closing, "View as Photo" returns to the flat (unzoomed)
      photo, toggle is hidden while zoomed, rotation/app background/route-push (`!isTopEntry`) stops the render thread
      and doesn't leak GL resources, texture memory stays bounded on a full-resolution pano (no OOM after
      panning/zooming), tile uploads trigger a redraw, **fully offline (no tile loads at all) falls back to flat**,
      and an item with `use_panorama_viewer = false` shows no toggle.
    - Run `./gradlew qualityCheck` and `./gradlew :app:testDebugUnitTest`.

### Out of scope / scope fallback

- No server, database, exiftool, tiler, or thumbnail-generation changes; this phase consumes what ingest already
  produces.
- No motion-photo audio, scrubbing, sharing, editing, or exporting; no custom Android camera capture.
- Local motion playback supports XMP `Container:Directory` + legacy `MicroVideoOffset` only; local-only
  `MotionPhotoVideo`/`EmbeddedVideoFile` binary tags and companion `.mov`/`.mp4` sidecars are not extracted on-device
  (server handles uploaded items). No ranged Media3 `DataSource` in v1 — bounded copy-to-cache only.
- No offline pano tile caching: textures are memory-only and the shared OkHttp client has no disk cache, so offline
  panoramas stay flat; no `WebView`; no new rendering/pano library dependency.
- **Ship 16A in its own MR first**, then land 16B separately behind the pano toggle: 16B's custom EGL/GLES renderer,
  tile math, texture cache, camera, and touch are the bulk of the work, while web already renders panoramas. If native
  tile rendering proves unreliable in practice, keep the toggle hidden (or remove 16B's UI entry) and render panoramas
  as flat zoomable photos — the "hide the toggle" fallback is real.
- No `fallbackPath` single-face fallback rendering in v1; missing tiles render as background and level-1 preview tiles
  provide the early image (partial panoramas' empty faces simply stay background).
