## Phase 16: Motion Photos & 3D Panoramas

**Goal:** Play motion photos in the viewer (server-extracted `motion.mp4` for cloud items; bounded copy of the
embedded MP4 byte range for local XMP container/legacy items) and render
the server's tiled panoramas in a native 3D viewer, with the existing flat zoomable photo as the always-available
fallback. No backend changes: `/api/photos/{id}/item` already returns `has_thumbnails`, `use_panorama_viewer`,
`panorama_config`, and `media_features.{is_motion_photo, motion_photo_presentation_timestamp}`, motion videos live at
`/thumbnails/{cloudId}/motion.mp4`, and pano tiles live under `/hosted/pano/{cloudId}`.

---

### 16A: Motion Photos

**Goal:** Extend the `/item` DTO/domain so the viewer knows an item is a motion photo, resolve the video source
(cloud `motion.mp4` or local XMP byte range), and play it muted on the still photo with the same autoplay-once/stop/
lifecycle rules as the web viewer.

- [ ] **DTO, domain & mapping (`MediaItemDtos.kt`, `MediaDetails.kt`, `MediaDetailsRepositoryImpl.kt`):**
    - Extend `MediaFeaturesDto` with `@SerialName("is_motion_photo") val isMotionPhoto: Boolean = false` plus
      `@SerialName("motion_photo_presentation_timestamp") val motionPhotoPresentationTimestamp: Long? = null`
      (microseconds; already selected by `MediaItemStore::find_by_id`). Do **not** add `has_thumbnails` to
      `FullMediaItemDto`/`MediaDetails`: `TimelineMediaProjection` already carries `hasThumbnails`, and it does not
      guarantee `motion.mp4` exists anyway (`thumbs_exist()` early-returns, so pre-existing items can have
      `has_thumbnails = true` with no motion video, making a 404 normal).
    - Append `isMotionPhoto: Boolean = false`, `motionPhotoPresentationTimestampUs: Long? = null` to `MediaDetails`
      (defaults at the end so existing callers and tests compile) and map them in
      `MediaItemWithAlbumsDto.toDomain()`; update `MediaDetailsMappingTest`.
    - Do not add new API endpoints or service methods: `/thumbnails/{cloudId}/motion.mp4` is served publicly from the
      thumbnails root, and `/api/photos/{cloudId}/item` already carries both fields.
    - **Server detection note:** the server does not parse `Container:Directory` XMP; it only detects companion
      sidecars, `MotionPhotoVideo`/`EmbeddedVideoFile`, legacy `MicroVideoOffset`, or raw `ftyp` carving. Because the
      worker extracts motion video only when `is_motion_photo` is true, `is_motion_photo = false` means no
      `motion.mp4` was generated — so local XMP parsing is the only path for Android motion photos the server missed,
      and cloud playback is correctly gated on `is_motion_photo`.
- [ ] **Motion source resolution (`LocalMotionPhotoReader.kt`, `MotionPhotoXmpParser.kt`,
  `MotionPhotoSourceResolver.kt`, new under `features/viewer/components/`):**
    - Split IO from pure logic so the resolver is actually JVM-testable:
        - `LocalMotionPhotoReader` (not JVM-testable, runs off main thread): opens
          `ExifInterface(contentResolver, uri)` (HEIC + JPEG both supported on `minSdk = 35`), reads
          `ExifInterface.TAG_XMP` and the file size (`openFileDescriptor(...).statSize`), and returns
          `LocalMotionInfo(xmp, fileSize)` or `null`.
        - `MotionPhotoXmpParser` (pure): parses the XMP string plus file size into
          `LocalMotionVideo(startOffset, length, targetMs)`.
        - `MotionPhotoSourceResolver` (pure): takes
          `(details, localContentUri, localMotionInfo: LocalMotionVideo?, cloudId, baseUrl, isOnline,
          timelineHasThumbnails)` and returns `MotionPhotoSource?`
          (`LocalRange(uri, startOffset, length, targetMs)` or `Cloud(url, targetMs)`).
    - **Local first** (for `LOCAL_ONLY` / `SYNCED` with a readable `localContentUri`): use the parser on the XMP
      from `LocalMotionPhotoReader`. Parse:
            1. New container format: `Container:Directory` containing `Item:Semantic="Primary"` and
               `Item:Semantic="MotionPhoto"` with `Item:Length` (bytes) and `Item:Mime="video/mp4"`; video bytes are the
               tail of the file, `startOffset = fileSize - motionPhotoLength`. Timestamp from
               `GCamera:MotionPhotoPresentationTimestampUs` (**microseconds**, `us / 1_000L`).
            2. Legacy format: `GCamera:MicroVideo="1"` / `GCamera:MicroVideoOffset` (bytes from end of file) and
               `GCamera:MicroVideoPresentationTimestampUs` (**microseconds**, `us / 1_000L`),
               `startOffset = fileSize - microVideoOffset`.
            3. **Scope limit:** ignore `MotionPhotoVideo`/`EmbeddedVideoFile` binary tags and companion `.mov`/`.mp4`
               sidecars for local playback. The server extracts them into `motion.mp4` for uploaded items, but a
               `LOCAL_ONLY` item has no server copy, so those formats will show no motion UI until uploaded (Android
               MediaStore also exposes Live Photo companions as separate items). Document this in the verification
               checklist rather than silently failing.
          - Reject invalid ranges (`length <= 0`, `startOffset < 0`, `startOffset + length > fileSize`, huge/overflow)
            and return `null` so the still photo stays untouched.
        - **Cloud fallback** (e.g. `SYNCED` whose local XMP failed, or a local URI that is no longer readable, and
          `CLOUD_ONLY`): only when
          `details.isMotionPhoto && timelineHasThumbnails && !cloudId.isNullOrBlank() && isOnline`, use
          `${baseUrl}/thumbnails/$cloudId/motion.mp4`. `TimelineMediaProjection` already carries `hasThumbnails`, so
          only `isMotionPhoto` and the presentation timestamp need `/item`; do not delay local playback on the fetch. A
          missing/404/empty `motion.mp4` (`generate_motion_thumbs` returns `false` without writing it, or the thumbnail
          bundle pre-dates motion extraction) is a normal no-motion case, not an error.
        - **Target duration:** prefer `details.motionPhotoPresentationTimestampUs` (microseconds → ms via
          `us / 1_000L`), else XMP timestamp, else `null`; the player uses `durationMs / 2` when the target is `null`,
          `<= 0`, or beyond the actual player duration. Mirror web `PhotoViewer.vue`'s
          `presentationTimestampUs / 1e6` / `duration / 2` rule.
    - Gate the motion UI on `details?.isMotionPhoto == true` OR a successful local XMP parse; only probe local XMP
      lazily when the page settles (cached per `uri + size`), never for every timeline tile. If `/item` has not loaded
      yet (offline/local-only), parse local XMP only for the settled page so offline local motion photos still play.
- [ ] **Motion player (`MotionPhotoController.kt`, `MotionPhotoCache.kt`, new under `features/viewer/components/`):**
    - Use a **dedicated lazily-created `ExoPlayer`** for motion photos rather than extending
      `ViewerVideoController`: that controller owns the full video chrome/quality/caching/loop/speed state machine, and
      motion photos are still photos (`isVideo == false`) with no player UI. Only one is alive at a time because a page
      is either video or photo; create on first play and `release()` on page change/close/`ON_STOP`/`!isTopEntry`
      (mirror `RememberViewerVideoController`'s lifecycle observer).
    - **Local source (v1): bounded copy-to-cache only.** Copy the XMP byte range into
      `cacheDir/motion_cache/{cloudId or file hash}.mp4` on `dispatchers.io` (cleared on sign-out with the other
      caches), then play the file. Motion clips are small, this works for every `ContentProvider` (no seekable-fd
      assumption), and it avoids a custom `DataSource`/scheme map. A ranged `BaseDataSource` is a later optimization,
      not part of v1. Use `DefaultDataSource.Factory(context)` for the file URI and `OkHttpDataSource.Factory(okHttpClient)`
      for the cloud URI — one factory per source, since `DefaultDataSource.Factory` has no per-scheme map.
    - **Cloud source:** plain `MediaItem.fromUri(url)` with MIME `video/mp4`, loaded through
      `OkHttpDataSource.Factory(okHttpClient)` (the same pattern `ViewerVideoController` uses) rather than the
      player's default HTTP stack — consistent cookies, redirects, `DynamicBaseUrlInterceptor`, and user-CA trust. In
      `onPlayerError(PlaybackException)` match `ERROR_CODE_IO_BAD_HTTP_STATUS` (or the cause chain's
      `InvalidResponseCodeException`) so 404/prepare/network failures stop silently and hide the overlay.
    - Player config: `volume = 0f` (muted, like web), `repeatMode = REPEAT_MODE_OFF`, `playWhenReady = true`, seek to
      `0`; on `STATE_READY` read `duration`; each composition frame / short poll (reuse the existing 30 Hz viewer
      cadence in `RememberViewerVideoController`) compares `currentPosition` with `targetMs` and calls `stop()` as
      soon as it is reached; `STATE_ENDED` also stops. Any error stops and hides the overlay, leaving the still
      photo intact (never show the video player's error UI or a snackbar).
    - **Overlay rendering:** use Media3's Compose `PlayerSurface` (texture mode) — a programmatic `PlayerView`
      defaults to `SurfaceView`, and `surface_type="texture_view"` is XML-only — or a plain `TextureView` with
      `player.setVideoTextureView(...)`, aspect-matched to the still photo and placed above `ZoomablePhotoPage` in
      `MediaViewerPageContent`'s `Box`, below viewer chrome. Hide the overlay immediately when stopped/ended/error. It
      sits outside the zoom/hero transform, so it must be hidden (not scaled) on zoom start, info-panel open, and hero
      travel.
- [ ] **Viewer integration, autoplay & preferences (`MediaViewerScreen.kt`, `MediaViewerPager.kt`,
  `ZoomablePhotoPage.kt`, `ViewerTopBar.kt`, `ViewerEffects.kt`, new `MotionPhotoPreferencesStore.kt`):**
    - Add a small `MotionPhotoUiState` in `MediaViewerUiState` (or viewer-local state): `playingMediaId`,
      `autoplayedIds: Set<String>`, `failedMotionIds: Set<String>`, resolved source; playback starts only when the
      active page is settled (`pagerState.settledPage == page`), `isTopEntry`, not opening/dragging/closing, not zoomed
      (`!isZoomed`), and the details/source are ready. Autoplay **once per page per viewer session** when
      `motionPhotoPreferences.autoplayEnabled` is true (web resets `hasAutoplayedMotion` only when the media item id
      changes); mark `mediaId` in `autoplayedIds` before starting so backing out of a failed/404 motion photo never
      retries on every recomposition. On any prepare/404/error, add `mediaId` to `failedMotionIds` so the pill/overflow
      entry hides after the first failure (a legacy `is_motion_photo = true` item without `motion.mp4` must not
      re-request on every tap).
    - Preference: `MotionPhotoPreferencesStore` + `MotionPhotoPreferencesSource` (default `autoplayEnabled = true`,
      DataStore key `motion_photo_autoplay`, in-memory source for JVM tests, wired through `StorageModule` /
      `AppContainer` exactly like `VideoPreferencesStore`), so Phase 15 Settings can expose a toggle later.
    - Manual replay/toggle: a compact **"Motion"** pill (play icon, bottom-center above viewer chrome) that stays
      visible for replay and switches to **"Stop"** while playing, plus a **"Play motion photo"** entry in
      `ViewerTopBar`'s overflow menu shown only for the active motion-photo item;
      both call `playMotion(mediaId)` / `stopMotion()`. Hide both for videos, missing items without a playable source,
      and non-motion photos.
    - Stop/hide on every transition that already stops video: page change or swipe (`ViewerTransitionEffects` /
      `ViewerPagerBindingEffects`), closing/predictive back, **zoom start (`isZoomed` becoming true)**, **info-panel
      open (`transition.isInfoPanelActive`) and its vertical drag**, rotation/edit mutation, opening hero/hero travel,
      **`!isTopEntry` (another route covers the viewer)**, app background (`LifecycleEventObserver` `ON_STOP`), and
      `onVerticalDragStart` in `MediaViewerScreen` (currently only `videoController::pause`). Pause and release on
      `ON_STOP`; do not auto-resume on `ON_START`.
    - Keep `isVideo` untouched so the still photo's zoom, info, actions, and hero transition continue working while
      motion plays (the overlay sits on top of the photo). Disable motion playback while the pano 3D mode (16B) is
      active.
    - Mirror web's `playMotionPhotos` default-on behavior; audio is always muted.
- [ ] **Verification (16A):**
    - JVM unit tests:
      `MotionPhotoXmpParserTest` (container `Container:Directory` with MotionPhoto length, legacy
      `MicroVideoOffset`, malformed/empty XMP, zero/out-of-range length, timestamp tag precedence);
      `MotionPhotoSourceResolverTest` (local vs cloud priority, cloud URL only when `isMotionPhoto` and
      `timelineHasThumbnails`, offline/404 silent `null`, microsecond→millisecond conversion incl. zero/negative
      fallback); `MotionPhotoTargetTest` for the pure stop-at-target helper (`timestamp` preferred, `duration / 2`
      fallback for `null`/`<= 0`/beyond-duration, clamp to duration); `MotionPhotoCacheTest` for the bounded copy
      helper against a temp file (offset/length clamping, EOF, overflow, truncated source);
      `MediaDetailsMappingTest` for the new fields; `MotionPhotoPreferencesStoreTest` if using the in-memory source.
    - On device: Pixel/Samsung/Android motion JPEG (container and legacy MicroVideoOffset), iPhone Live Photo synced
      through the server (`has_thumbnails` + `motion.mp4`), `CLOUD_ONLY` item with `has_thumbnails = false` (no motion,
      no error), **legacy `is_motion_photo = true` item whose `motion.mp4` 404s (pill hides after first failure)**,
      local item offline, **a `LOCAL_ONLY` file using `MotionPhotoVideo`/`EmbeddedVideoFile` or a companion sidecar
      (no motion UI — expected scope limit)**, stop-at-target/timeout, two-finger zoom stops motion, vertical
      drag/back/close stops immediately, **pushing another route above the viewer (`!isTopEntry`) stops motion**,
      screen lock (`ON_STOP`) stops, autoplay happens once only, manual pill/overflow replays, and disabled preference
      does not autoplay.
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
      `.${extension}`. Example config produces `/1/f0_0.webp` style paths under the item's hosted folder.
    - Derive level size: `levelSize(level) = cubeResolution / 2^(maxLevel - level)` (the tiler's pyramid levels, with
      level `maxLevel` = full `cubeResolution`); tiles per side = `ceil(levelSize / tileResolution)`; edge tiles may be
      smaller than `tileResolution`. `path` may contain any subset/order of placeholders — substitute all four, then
      append `.extension` after the path (matching Pannellum's rule; `fallbackPath` is not needed for the first
      version — see scope fallback).
    - Treat missing tiles (`404`) as transparent/background, **including at the preview level and for whole faces** —
      the tiler skips empty tiles for partial panoramas (`is_partial`/`is_region_empty`), so a cylindrical/frontal
      pano legitimately 404s every tile of an unused face. Never interpret a 404 tile as a preview failure or exit
      pano mode for it. Do not implement Pannellum's `missingTiles` string grammar beyond skipping tiles that fail to
      load (partial panoramas get `minYaw`/`maxYaw`/`minPitch`/`maxPitch` clamping). `backgroundColor` (normalized
      floats) is used to clear the GL viewport; default black.
    - Level selection: start at a low level (`min(1, maxLevel)` or the smallest level whose tile grid is ≤ 2×2) for
      an immediate preview, then load the level whose face resolution is closest to the viewport's largest dimension
      (clamp to `maxLevel`) and refine when zooming in. Do not fetch all levels/faces at once; fetch visible/current
      level tiles lazily. Cache decoded textures **in memory only** — `NetworkModule.okHttpClient` has no disk
      `Cache`, so offline panos stay flat (accepted) rather than adding a cache to the shared client.
- [ ] **Native OpenGL ES renderer (`PanoramaTextureView.kt`, `PanoramaRenderer.kt`, `PanoramaCamera.kt`,
  `PanoramaTextureCache.kt`, new under `features/viewer/components/pano/`):**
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
      GL thread (`GLES20.glTexImage2D` with `GL_LINEAR` filtering + wrap clamp; mipmaps only if cheap), posting upload
      work to the render thread loop and waking it to redraw after each upload. Recycle bitmaps, delete textures on
      unload, and keep the in-memory texture cache bounded (evict least-recently-used tiles); reuse the existing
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
      templates); `PanoramaCameraTest` (yaw wrap/clamp to `minYaw`/`maxYaw`, pitch clamp to `minPitch`/`maxPitch`/±85°,
      FOV pinch clamps, drag delta scaling).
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
