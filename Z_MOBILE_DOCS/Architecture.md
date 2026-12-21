PURPOSE OF THE DOC

Purpose is to show a general idea of the breadth of the application. It's not a hard "in stone" written fact that the
things written here should be implemented as such. During implementation I'm sure we'll encounter problems that will
make another solution that what's proposed here a cleaner architecture. Just go with that, don't think these are sacred
texts.

### Part 2: Android App Architecture

Adopt **Clean Architecture + MVI/MVVM** with **Unidirectional Data Flow (UDF)**.

```
┌──────────────────────────────────────────────────────────────┐
│                        UI Layer                              │
│   Compose Screens (Timeline, Viewer, Albums, Settings)       │
│   ViewModels (StateFlow<UiState>, UiEvent channels)          │
└──────────────────────────────┬───────────────────────────────┘
│
┌──────────────────────────────▼───────────────────────────────┐
│                      Domain Layer                            │
│   UseCases (CalculateLayout, SyncTimelineUseCase,            │
│   DeduplicateMediaUseCase, EnqueueBackupUseCase,             │
│   RotateMediaUseCase, EditMediaDateTimeUseCase,              │
│   DeleteMediaUseCase, FreeUpSpaceUseCase)                    │
│   Domain Models (MediaItem, DeviceFolder, SyncStatus, Row)   │
└──────────────────────────────┬───────────────────────────────┘
│
┌──────────────────────────────▼───────────────────────────────┐
│                       Data Layer                             │
│  Repositories (MediaRepository, MediaDetails, Backup, Album) │
│  Local: Room DB, MediaStore DataSource, full_res_cache       │
│  Remote: OkHttp + Persistent CookieJar, Protobuf + JSON API  │
│  Background: WorkManager (UploadWorker, LocalScanWorker)     │
└──────────────────────────────┘
```

#### Key Architecture Principles for this App:

1. **Cookie-Based Session Authentication, Persistent CookieJar & Session Cleanup:**
    * Matches the web client (`web/src/scripts/services/api.ts`) by relying exclusively on HTTP cookies (`access_token`,
      `refresh_token`) set by the backend on `POST /api/auth/login`.
    * OkHttp is configured with a persistent `CookieJar` (backed by SharedPreferences).
    * Every network call—including Retrofit API requests, Coil thumbnail image fetches, full-res downloads, Media3 video
      streaming, and TUS upload initiation—shares this exact `OkHttpClient` instance and automatically includes the
      session cookies.
    * Transparent session refresh: A mutex-guarded OkHttp `Authenticator` triggers `POST /api/auth/refresh` when an
      access cookie expires, updating the cookie store seamlessly without re-prompting the user.
    * **Complete sign-out cleanup:** `SessionManager`'s `onClearSessionData` callback (triggered on explicit logout and
      401 refresh failure) must clear all user-scoped singletons and caches—not just `media_item` and Coil's
      `image_cache`, but also `TimelineProjectionStore`, `MemoryCacheKeyRegistry`, `MediaDetailsRepository`'s
      in-memory LRU cache, `full_res_cache/`, `share_cache/`, `MediaWriteConsent` / `MediaDeleteConsent`,
      `WorkManager` jobs (awaiting `UploadQueueRunner` and `PendingAlbumFlusher` idle before wiping Room), and Phase
      3–5 tables (`upload_queue`, `upload_history`, `album`, `album_media_item`, `pending_album_addition`)—so switching
      accounts never leaks cached media or queues uploads for the wrong user.
2. **Room Database as Single Source of Truth (SSOT) & Refresh Coordination:**
    * Room stores complete `MediaEntity` rows (local-only items, synced items, and cloud-only items), including
      precomputed `yearMonth`, `timezoneOffsetMinutes`, `autoBackupSuppressed`, and local folder metadata (`bucketId`,
      `bucketName`, `relativePath`), alongside `DeviceFolderEntity` for per-folder backup/timeline inclusion rules
      (`backupEnabled` unified in `AppDatabase` v5 via `MIGRATION_4_5`) and album tables (`AlbumEntity`,
      `AlbumMediaItemEntity`, and `PendingAlbumAdditionEntity` in `AppDatabase` v6 via `MIGRATION_5_6`). Preserve user
      data across schema upgrades with explicit Room `Migration`s (`MIGRATION_2_3` for `upload_queue`,
      `MIGRATION_3_4` for `upload_history`, `MIGRATION_4_5` for dropping `is_visible_in_timeline` /
      `show_in_timeline`, and `MIGRATION_5_6` for albums—enabling `exportSchema = true` and matching KSP-generated
      `AppDatabase_Impl` DDL, omitting SQL `DEFAULT` clauses unless `@ColumnInfo(defaultValue = ...)` is present on the
      entity) rather than relying solely on destructive fallbacks. Give `pending_album_addition` `ON DELETE CASCADE` on
      `album(id)` so deleted albums clean up automatically, while keeping `pending_album_addition` free of an
      `ON DELETE CASCADE` foreign key to `media_item(id)` so `PassTwoReconciler` can reassign `media_id` before
      deleting `local_<id>` (pruning deleted local items explicitly via `pruneOrphaned()`).
    * **Surrogate `id` vs. `cloudId`:** Room's primary key (`"local_<mediaStoreId>"` or `"cloud_<cloudId>"`) is strictly
      for local/navigation identity. Every server photo endpoint (`/api/photos/{cloudId}/item`, `/download`, `/video`,
      `/thumbnail`, `/reprocess`, `PUT /api/photos/{cloudId}/item`, `DELETE /api/trash/soft-delete`) must always receive
      `cloudId`, never Room's surrogate `id`.
    * Instead of a manual web-style `refreshStore.counter++`, **Room `Flow` is the UI refresh mechanism**: any local
      mutation in Room (rotation, datetime edit, deletion, album update, sync) propagates automatically to every
      observing screen. Back `AlbumRepository`'s album-media stream with a reactive Room `@Query` `Flow` joining
      `album_media_item` (using a `ROW_NUMBER()` window-function CTE over `media_item` per `cloud_id` so duplicate
      `SYNCED` local copies collapse deterministically to one canonical row) and `pending_album_addition` with
      `media_item` so `media_item`-only updates (`hasThumbnails`, `EditMediaDateTimeUseCase`, Pass-1 linking, local
      deletion) propagate to `AlbumDetailScreen` and `AlbumProjectionSource`, sort `BY_MONTH` (`DateAsc`/`DateDesc`)
      hydrated results by `(yearMonth, sortTimestamp, id)` so cross-timezone items never split month headers, and prune
      albums removed on the server when `GET /api/album` refreshes.
    * **Shared Stage 2 Projection Stream (`TimelineProjectionStore`) & Scoped Viewer Sources:** Mark
      `TimelineMediaProjection` `@Immutable` and share a single hot `StateFlow` (modeled as `Loading` vs.
      `Loaded(ImmutableList<TimelineMediaProjection>)`, never initialized to an empty list so `MediaViewerViewModel`
      never mistakes an uninitialized store for a deleted library) backed by `mediaRepository.getTimelineStage2()`
      across
      `TimelineViewModel` and `MediaViewerViewModel` (instead of having `MediaViewerViewModel` re-open and re-read 50k
      rows from SQLite on every photo tap). Wrap non-main viewer sources—`DeviceFolderProjectionSource`
      (`mediaRepository.getTimelineByBucket(bucketId)`) and `AlbumProjectionSource` (hydrating
      `album_media_item ∪ pending_album_addition` while deduplicating per `cloudId`/`mediaId` and exposing owned vs.
      unowned shared-album item IDs without breaking `MediaDao` projection queries)—in the same
      `TimelineProjectionSource`
      contract scoped with `SharingStarted.WhileSubscribed(5_000)` so `MediaViewerViewModel` handles
      `ViewerSource.Timeline`, `ViewerSource.DeviceFolder`, and `ViewerSource.Album` uniformly. When
      `MediaViewerViewModel` opens on an unowned shared-album item while `AlbumProjectionSource` is still `Loading`,
      `mediaRepository.getById` returns `null`, so guard `isActiveItemMissing` while `isProjectionLoading` is true and
      fall back to `TimelineMediaProjection` metadata (`sortTimestamp`, `durationMs`) in offline `readLocalInfo`. Keep
      `ObserveTimelineUseCase` accepting `MediaRepository` (or a thin shared-flow source) so
      `ObserveTimelineUseCaseTest`
      stays intact. Opening the viewer gets the ordered list in `0 ms`, while explicit viewer mutations
      (`RotateMediaUseCase`, `EditMediaDateTimeUseCase`, `DeleteMediaUseCase`) update both `media_item` and
      `album_media_item` / `album.thumbnailId` / `album.mediaCount` inside the same Room `@Transaction` so
      `TimelineProjectionStore` and `AlbumProjectionSource` stay in lockstep without waiting on
      `ObserveTimelineUseCase`'s 150ms debounce.
    * A lightweight **`MediaRefreshCoordinator`** in `AppContainer` handles side-effect refreshes after async or
      server-side mutations (like `POST /api/photos/{cloudId}/reprocess` or `PUT /api/photos/{cloudId}/item`):
      invalidating the in-memory `/item` details cache (plus Coil caches or `full_res_cache`/`share_cache` when the
      underlying asset or EXIF bytes changed), tracking `mutatingMediaIds`, `pendingRotationIds`, and
      `redirectedMediaIds` (providing `redirectMutation` for active rotation locks vs. `onItemIdRedirected` for
      `PassTwoReconciler` `LOCAL_ONLY` → `CLOUD_ONLY` merges—registered right before transaction commit with rollback
      cleanup so an open viewer stays anchored without racing `TimelineProjectionStore` or locking `mutatingMediaIds`—
      plus `hasPendingOrActiveMutation(mediaId)` for `UploadWorker`), and running `SyncTimelineUseCase`. Pair this with
      a serialized (`Mutex`-guarded) `PendingAlbumFlusher` triggered after `SyncTimelineUseCase`, after
      `UploadQueueRunner` Pass-2 dedup, and on reconnect to attach reconciled `pending_album_addition` items to their
      server albums (deleting flushed rows by `(albumId, cloudId)` cleanly across concurrent `media_id` reassignments,
      dropping stale rows on non-retryable `404`/`403`, isolating transient network/HTTP errors so flusher failures
      never fail `SyncTimelineUseCase` or `UploadQueueRunner`, and evicting affected `cloudId`s from
      `MediaDetailsRepository`). Also hook `SyncTimelineUseCase` to evict any `upserted` or `deleted_ids` `cloudId`s
      from `MediaDetailsRepository`'s in-memory LRU cache so edits made on the web client never leave stale `/item`
      metadata in the Info sheet.
3. **Local vs Cloud Identity, Permissions & Two-Pass Deduplication:**
    * Media items in Room contain:
        * `localContentUri`: `content://media/external/images/media/1234` (nullable, `UNIQUE`)
        * `cloudId`: Backend 10-char alphanumeric string `a1B2c3D4e5` (nullable, non-unique index)
        * `bucketId`: `MediaStore` bucket ID for local items (nullable, indexed)
        * `bucketName`: Display folder name, e.g., `"Camera"`, `"Screenshots"` (nullable)
        * `relativePath`: Relative storage path, e.g., `"DCIM/Camera/"`, `"Pictures/Screenshots/"` (nullable)
        * `autoBackupSuppressed`: Boolean (default `false`; set to `true` if a `SYNCED` item is deleted from the server
          so auto-backup does not immediately re-upload it)
        * `sizeBytes`: File size in bytes (indexed, from `CompactTimelineItem` or `MediaStore`)
        * `ratio`: Orientation-corrected aspect ratio `width / height`
        * `sortTimestamp`: UTC epoch millis
        * `timezoneOffsetMinutes`: Offset of local capture time from `sortTimestamp`
        * `yearMonth`: Precomputed `YYYYMM` integer for contiguous local-month grouping
        * `blake3Hash`: File BLAKE3 hash (lowercase hex) matching backend `media_item.hash` (nullable, computed lazily)
        * `syncStatus`: `LOCAL_ONLY`, `SYNCED`, `CLOUD_ONLY` (transient `QUEUED` / `HASHING` / `UPLOADING` /
          `UPLOADED_PENDING_SYNC` / `FAILED` lives in `upload_queue`)
    * **Timeline Visibility & Duplicate Local Copies:** Main timeline queries join `media_item` against
      `device_folder.backup_enabled` (`bucket_id IS NULL OR f.backup_enabled = 1 OR sync_status = 'SYNCED'`), so
      cloud-only items, backed-up items, and local items in backed-up folders appear in the main timeline while
      unbacked-up local folders (`Screenshots`, `Download`, etc.) stay in `DeviceFoldersScreen` until opted in.
      **Intentional duplicate behavior:** If a user has duplicate local files across two backed-up folders (so both
      rows link as `SYNCED` to the same `cloud_id`), showing both in the timeline is intentional. A generic,
      library-wide duplicate photo removal tool is planned for the future rather than hiding secondary local copies in
      Room.
    * **Permissions:** Request `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, and `ACCESS_MEDIA_LOCATION`, and handle Android
      14+ partial access (`READ_MEDIA_VISUAL_USER_SELECTED`) cleanly so granting partial access does not break or loop
      permission prompts; track full vs. partial access per media type so cursor-omission deletion only runs when full
      access is granted. For users upgrading from Phase 1 who already granted media permissions without
      `ACCESS_MEDIA_LOCATION`, prompt once on launch when missing (persisting the prompted flag so declined prompts
      don't loop) and keep the silent `try/catch` fallback around `MediaStore.setRequireOriginal(uri)` so offline
      `ExifInterface` reads, BLAKE3 hashing, and TUS uploads retain GPS EXIF when granted without failing when
      unavailable.
    * **Matching Pipeline:**
        * *Fast Pass:* On startup/scan, query `CLOUD_ONLY` rows by `size_bytes` and match in Kotlin on `ratio` + exact
          or 15-minute timezone-aligned timestamp (`±2s` within `±24h`). Matched items flip to `SYNCED` with zero disk
          hashing.
        * *Lazy Crypto Verification:* For unmatched local items staged for upload (including duplicate local copies and
          rare `size_bytes` collisions with >24h timestamp drift), compute BLAKE3 lazily and verify against the backend
          prior to streaming bytes.
4. **Coil 3 Thumbnail Strategy & Separate Viewer Full-Res Cache:**
    * **Target & Min SDK:** Targeting Android 15 and up (`minSdk = 35`, `targetSdk = 37`) provides native
      hardware-accelerated AVIF decoding via `ImageDecoder` (plus an in-process `LibavifDecoder` via `libavif` + `dav1d`
      to bypass Binder IPC overhead; tune `threads = 2` / `maxParallelism = 3` or benchmark hero `1440p` viewer decodes
      so single-image decode latency stays snappy) and modern adaptive windowing (note API 37 ignores fixed
      orientation / non-resizable restrictions on large screens).
    * **Custom `MediaStoreThumbnailFetcher` (Scoped to Grid & Viewer Previews):** For `LOCAL_ONLY` and `SYNCED` items,
      wrap the URI in `@Immutable data class MediaStoreThumbnail(...)` and register `MediaStoreThumbnailFetcher.Factory`
        + `ThumbnailKeyer` on Coil instead of matching raw `content://` `Uri`s globally. Grid cells—and unsettled /
          swiping viewer pages—pass `MediaStoreThumbnail(localContentUri)` so Coil calls
          `ContentResolver.loadThumbnail(uri, Size(widthPx, heightPx), signal)`, while the **settled**
          `MediaViewerScreen`
          page upgrades to the raw `Uri` so Coil's `ContentUriFetcher` and Telephoto serve full-resolution subsampled
          tiles
          (falling back to cloud `1440p` for photos—or `<= 720p` for videos—on `SecurityException` or
          `FileNotFoundException`):
            * Wire `CancellationSignal` to the coroutine's `Job` (`invokeOnCompletion { signal.cancel() }`) so fast
              scrolling and swiping immediately abort pending IPC thumbnail loads.
            * On `loadThumbnail` failure, fall back to subsampled `ImageDecoder` for **images** and
              `MediaMetadataRetriever` for **videos**.
    * **Cloud Thumbnails (`image_cache`, 1 GB LRU):**
        * `hasThumbnails == true`: `"${BASE_URL}/thumbnails/${cloudId}/${targetHeightPx}p.avif"` (no auth required;
          `1440p` for photos and `<= 720p` for videos in the viewer, matching `video_options.height: 720` in
          `settings.yaml`)
        * `hasThumbnails == false`: `"${BASE_URL}/api/photos/${cloudId}/thumbnail?size=${targetHeightPx}"` (served via
          `photos_public_router`, routed through the shared `OkHttpClient`; `1440` for photos and `720` for video
          shutters)
    * **Two-Tier Viewer Loading, Debounced Prefetch & Full-Res File Cache (`cacheDir/full_res_cache/`, ~500 MB LRU):**
        * Coil 3 does not support multiple disk-cache budgets inside one `ImageLoader`. Keeping `PhotosImageLoader`'s 1
          GB `image_cache` strictly for thumbnails prevents large 20–50 MB `/api/photos/{cloudId}/download` originals
          from evicting timeline thumbnails.
        * **Never decode/subsample full-res images on adjacent `beyondViewportPageCount = 1` neighbors or during rapid
          swiping** (preventing `BitmapRegionDecoder` I/O hitches, `LibavifDecoder` permit starvation on full-res AVIFs,
          and OOMs like `saket/telephoto#165`):
            * Render lightweight previews (`MediaStoreThumbnail` at ~`1440px` for local/synced photos or grid tier for
              videos; `1440p` for cloud-only photos; `<= 720p` matching the cached grid thumbnail tier for cloud-only
              videos) immediately on frame 1 and on `N ± 1` offscreen pages.
            * Upgrade to the full-res source (raw `content://` `Uri` for local/synced; `/api/photos/{cloudId}/download`
              into `full_res_cache` for `CLOUD_ONLY` photos when `missing_since == null` and MIME is natively decodable:
              JPEG, PNG, WebP, GIF, AVIF, HEIC/HEIF — skipping TIFF/TGA and videos) **only after
              `pagerState.settledPage == pageIndex` stays settled for ~150–250ms** (or immediately as soon as zoom
              begins), cancelling pending upgrades/downloads as soon as the user swipes away.
        * **Debounced & cancellable neighbor prefetch (`collectLatest`):** Trigger `±1` neighbor preview thumbnail
          (`1440p` for photos, `<= 720p` for videos) and `GET /api/photos/{cloudId}/item` prefetches inside
          `snapshotFlow { pagerState.settledPage }.collectLatest` after a ~120–150ms settle delay (while loading
          `currentPage`'s `/item` immediately), cancelling superseded prefetches at the OkHttp socket so rapid swiping
          never saturates `maxRequestsPerHost = 16` or starves the photo the user lands on.
        * Pass the cached `file://` URI (with `diskCachePolicy(CachePolicy.DISABLED)`) to `ZoomableAsyncImage` (rather
          than bare `SubSamplingImageSource.file(...)`) so Telephoto subsamples JPEG/PNG/WebP with Ultra HDR gainmaps
          and automatically falls back to Coil (`LibavifDecoder` / `ImageDecoder`) for full-res AVIF/HEIC originals.
          Also verify `1440p.avif` Coil disk-cache snapshot closure with `telephoto:0.19.0` + `coil3:3.6.3` during
          testing (`saket/telephoto#181`); if `#181` reproduces, render non-subsamplable AVIF/GIF previews with
          `AsyncImage` + `Modifier.zoomable(...)` (from `me.saket.telephoto:zoomable`) and hand off to
          `ZoomableAsyncImage` once the local `content://` or `full_res_cache` `file://` URI is ready. Key the
          surrounding page (`HorizontalPager(key = ...)` / `key(mediaId)`) since `rememberZoomableState()` does not
          take a `key` parameter directly, and use `ZoomableAsyncImage`'s `onClick` / `onLongClick` parameters rather
          than `Modifier.clickable` / `combinedClickable` (which Telephoto consumes for double-tap zoom).
        * **O(1) `MemoryCache.Key` lookup (`MemoryCacheKeyRegistry`):** Because Coil 3 encodes `coil#size` into
          `MemoryCache.Key.extras` when `isSampled = true`, capture `result.memoryCacheKey` inside `onSuccess` in a
          small `LruCache<String, MemoryCache.Key>` (keyed by media/tier) on `TimelineTile` and `ZoomableAsyncImage`
          rather than scanning `imageLoader.memoryCache?.keys` under lock on every swipe—ensuring zero-flicker
          grid → preview → full-res handoffs with zero main-thread lock contention.
        * **Share** and **Copy** reuse the exact same `full_res_cache` file without downloading twice (staging into
          `share_cache/{id}/{filename}` + `FileProvider` with `FLAG_GRANT_READ_URI_PERMISSION` / `ClipData.newUri` so
          receiving apps get the real filename and extension, falling back to `Content-Disposition` or
          `"photo_$cloudId.jpg"`/`"video_$cloudId.mp4"` if `/item` isn't loaded, and pruning stale `share_cache` files
          periodically; multi-item batch sharing builds `Intent.ACTION_SEND_MULTIPLE` with `ClipData` containing every
          URI). For **Copy** (`ClipData.newUri`), stage local/synced photos via `share_cache` + `FileProvider`
          as well (rather than passing a raw `MediaStore` URI directly) so target apps without `READ_MEDIA_IMAGES` (or
          under partial access) can always read pasted clipboard data. Unlike automatic viewer prefetch, manual
          **Share** still downloads `TIFF`/`TGA` originals on demand when `missing_since == null`. When sharing a
          `CLOUD_ONLY` video (or large file exceeding cache thresholds), stream directly to `share_cache` so it doesn't
          evict the 500 MB photo `full_res_cache`. Disable or hide **Share**, **Copy**, **Rotate**, **Reprocess**, and
          **Date/Time editing** when `missing_since != null` (or surface a clear message that the source file is
          missing from server disk).
    * **Grid ImageLoader tuning:**
        * Always pass exact pixel `.size(widthPx, heightPx)` on `ImageRequest`.
        * Keep hardware bitmaps enabled (`allowHardware(true)`).
        * **Disable `crossfade` in the timeline grid** to avoid simultaneous alpha-layer overdraw across 15+ cells.
        * Configure `MemoryCache` (~35% of heap), `DiskCache` (1 GB LRU), and wire the shared `OkHttpClient` (with
          `maxRequestsPerHost = 16`) into `OkHttpNetworkFetcherFactory`.
5. **Video Playback Strategy (`Media3` / `ExoPlayer`):**
    * **Shared `OkHttpClient` DataSource:** Media3's `DefaultHttpDataSource` does **not** use OkHttp or your
      `CookieJar`. Configure `ExoPlayer` with `media3-datasource-okhttp` (`OkHttpDataSource.Factory(okHttpClient)`) so
      authenticated remote video streams automatically carry session cookies and trigger transparent 401 token refresh.
      Tune `DefaultLoadControl` (e.g., `bufferForPlaybackMs = 1_000`, `minBufferMs = 15_000`, `maxBufferMs = 30_000`)
      so remote clips start faster on settle, and configure `AudioAttributes` (`USAGE_MEDIA`, `CONTENT_TYPE_MOVIE`) with
      `handleAudioFocus = true` and `setHandleAudioBecomingNoisy(true)`.
    * **Surface ownership in `HorizontalPager`:** Because `HorizontalPager` composes adjacent offscreen pages, attach
      the single shared `ExoPlayer`'s `ContentFrame` only to the **currently settled page**
      (`pagerState.settledPage == pageIndex`) using `SURFACE_TYPE_TEXTURE_VIEW` (because `SurfaceView` ignores Compose
      `graphicsLayer` transforms during swipe-down dismiss and pager drags), and keep `ContentFrame` stable without
      mid-playback `key(...)` recreation. Pass `keepContentOnReset = isQualitySwitch` (or reset an explicit shutter
      flag on `mediaId` change until `Player.Listener.onRenderedFirstFrame` fires) with
      `rememberPresentationState(player, keepContentOnReset = ...)` and `ContentFrame`'s `shutter` slot—using the
      grid-tier thumbnail (`<= 720p.avif` / on-demand `720` for `CLOUD_ONLY` videos, or `MediaStoreThumbnail` for
      local/synced)—so quality switches on the same item don't flash black while switching Video A → Video B always
      shows Video B's thumbnail shutter instead of Video A's last frame. When leaving a video page or changing
      `activeMediaId`, call `exoPlayer.stop()` and `exoPlayer.clearMediaItems()` synchronously. Pause on `ON_STOP`.
    * **Isolated playback progress updates:** Pass current playback position to the seekbar and `tnum` time display via
      a state-read lambda (`() -> Long`) or isolated child composable so 10–60Hz position polling never recomposes
      `HorizontalPager` or `ContentFrame`.
    * **Source selection & transient fallback in `MediaViewerScreen`:**
        * **Local / Synced (`localContentUri != null`):** Play directly from `localContentUri` (instant, zero
          bandwidth, full quality), falling back to cloud playback if `ExoPlayer` encounters `SecurityException` or
          `FileNotFoundException`.
        * **Cloud-only (`CLOUD_ONLY`):**
            * **`hasThumbnails == false`:** Thumbnails and WebM transcodes have not been generated yet, so **only** the
              on-demand original-quality endpoint (`/api/photos/{cloudId}/video`, HTTP `Range`-enabled, requires auth)
              can be used. If `Original` fails here, show a clear unsupported/processing/missing-source error state.
            * **`hasThumbnails == true`:** If `/item` is already cached (e.g., prefetched for `currentPage ± 1`) and
              `missing_since != null`, start directly on `480p.webm` and disable `Original` in the quality picker.
              Otherwise, **do not block playback on `/item`**: default to **Original** (`/api/photos/{cloudId}/video`)
              when on unmetered Wi-Fi without Data Saver (`ConnectivityManager.isActiveNetworkMetered` +
              `restrictBackgroundStatus`), and default to **`480p.webm`** otherwise. Offer a quality picker
              (`Original`, `480p`, `144p` using `sourceHeight = min(width, height)` from `/item`, and disabling
              `Original` if `missing_since != null`), preserving `currentPosition` and `playWhenReady` across switches.
            * **Transient fallback rule:** When `hasThumbnails == true` and not already on `480p.webm`, fall back
              transiently (without overwriting the saved preference) to `480p.webm` if `Original` fails with either:
                1. A codec/container/extractor `PlaybackException` (`ERROR_CODE_PARSING_*`, `ERROR_CODE_DECODER_*`,
                   `ERROR_CODE_DECODING_*`, `ERROR_CODE_AUDIO_TRACK_*`), **or**
                2. `ERROR_CODE_IO_BAD_HTTP_STATUS` where the server rejected the original stream with HTTP `404`, `415`,
                   or `500` (`cause as? HttpDataSource.InvalidResponseCodeException`—which happens when
                   `stream_video_file` cannot open a missing source file on disk while `480p.webm` is still served from
                   `/thumbnails`). Never fall back on offline/network/timeout errors
                   (`ERROR_CODE_IO_NETWORK_CONNECTION_*`, etc.) or `401`/`403` auth errors. Note `/thumbnails/...`
                   does **not** require authentication.
    * **Video menu preferences:** Persist **Loop video** (`REPEAT_MODE_ONE` vs `REPEAT_MODE_OFF`) and **Playback speed**
      (`0.25x`–`3.0x`) in DataStore, controlled from the viewer's top-right overflow menu.
6. **Rotation, Datetime Editing, Reprocess & Unified Deletion Architecture:**
    * **Shared `PUT /api/photos/{cloudId}/item` DTO (`PatchField<T>`):** The backend deserializes
      `UpdateMediaItemRequest` using `UpdateField<T>` where omitting a key means `Ignore`, sending `null` means
      `SetNull` (clearing `userCaption`, `gps`, or `timezoneOffsetSeconds`), and sending a value means `Value`. Model
      this in Kotlin with a reusable `PatchField<T>` (`Ignore` / `SetNull` / `Value`) serializer so neither rotation nor
      datetime/timezone edits ever accidentally wipe unrelated fields. Format `takenAtLocal` strictly as
      `"yyyy-MM-dd'T'HH:mm:ss"` (naive wall-clock time without zone/offset, matching `NaiveDateTime` on the server;
      `LocalDateTime.toString()` omits `:ss` when seconds are `0` and fails validation). Note `PUT` returns
      `camelCase` `mediaItemId` unlike `GET /item` (`snake_case`).
    * **Bidirectional Upload Guard & Local File Overwrite Helper:** Block/disable **Rotate**, **Date/Time editing**,
      and **Deletion** while an item is actively transferring or awaiting sync (`HASHING`, `UPLOADING`,
      `UPLOADED_PENDING_SYNC`) in `upload_queue`—checking both at UI/dialog open **and** at commit/save time—(allowing
      offline/queued edits while `QUEUED` or `FAILED`, with `UploadWorker` revalidating
      `media.blake3Hash != null && entry.blake3Hash == media.blake3Hash` and verifying the on-disk stream length
      against `entry.totalBytes` before resuming), and conversely have `UploadWorker` skip (and retry) any `mediaId`
      where `mediaRefreshCoordinator.hasPendingOrActiveMutation(mediaId)` is true (covering both `mutatingMediaIds` and
      active viewer rotation debounces so `size_bytes`, file bytes, and `blake3_hash` cannot change mid-transfer or
      mid-edit). Also skip auto items in `UploadWorker` if the user disabled per-folder `backupEnabled` (plus clear
      non-manual `QUEUED` rows on toggle-off), and use targeted `MediaDao` column updates (`updateBlake3Hash`,
      `clearAutoBackupSuppressed`) instead of full-row `upsert` so `UploadWorker` never clobbers concurrent scan/sync
      fields. Guard mutations when `missing_since != null` and track owned vs. unowned shared-album items (via
      `MediaMutationPolicy` `isOwned`, `SelectionSummary.hasOwnedCloud`, and `MediaViewerScreen` `deleteSummary`) so
      `Rotate`, `EditDateTime`, `Reprocess`, and server `Bin` are hidden/disabled on unowned shared-album items while
      keeping `Share`, `Copy`, `About`, `Add to`, and `Remove from album` (for `Owner`/`Contributor`) working. Share a
      `LocalFileOverwriteHelper` for `SYNCED` photo mutations: obtain `MediaStore.createWriteRequest` consent (hosted at
      the session root above the viewer overlay, consuming launched requests so configuration changes never re-launch
      the OS dialog), download `GET /api/photos/{cloudId}/download` into `full_res_cache`, verify the downloaded file
      is non-empty *before* truncating `localContentUri` via `ContentResolver.openFileDescriptor(uri, "wt")`, and
      trigger and **await** `MediaScannerConnection.scanFile` on its `MediaStore.MediaColumns.DATA` path (if available)
      so the phone's file stays byte-for-byte identical to the server without setting `autoBackupSuppressed` and
      without `ContentObserver` rescanning stale `MediaStore` columns. If the server `PUT` succeeded but
      `LocalFileOverwriteHelper` fails (e.g., network drop during `/download` or `"wt"` write error), surface a clear
      retry/error state and avoid displaying stale unrotated local file bytes inside rotated `ratio` bounds.
    * **Batch OS Delete Consent (`MediaDeleteConsent`):** Hosted alongside `MediaWriteConsent` at the
      `AuthenticatedSession` root, `MediaDeleteConsent` serializes multi-URI `MediaStore.createDeleteRequest` flows
      with a `Mutex` (pre-checking URI existence—reconciling missing `FileNotFoundException` rows directly while leaving
      `SecurityException` partial-access grants untouched, and using bulk `LocalMediaStore` URI checks when full access
      is held in `FreeUpSpaceUseCase`—chunking large batches to avoid `TransactionTooLargeException`, and committing
      Room per succeeded chunk) for `DeleteMediaUseCase` and `FreeUpSpaceUseCase`. Inside `DeleteMediaUseCase`'s
      server-delete transaction, also delete binned `cloudId`s from `album_media_item` (clearing matching
      `album.thumbnailId` and updating `album.mediaCount`) so `AlbumProjectionSource` stays consistent, refresh
      affected/cached albums on `DeleteMediaUseCase.undo()`, and prune/reassign `pending_album_addition` alongside
      `upload_queue` on local deletions in `DeleteMediaUseCase` and `ScanLocalMediaUseCase`.
    * **Rotation (`RotateMediaUseCase`):**
        * **Eligibility:** Only allow rotation for still, non-panorama, non-missing owned photos (
          `!isVideo && !usePanoramaViewer && missingSince == null`) with Android-decodable MIME types
          (`jpeg/jpg/png/webp` on both server-backed and `LOCAL_ONLY` items—excluding `tiff` on mobile since
          `full_res_cache` skips `TIFF` in 2B), require network connectivity for `SYNCED`/`CLOUD_ONLY` items, and wait
          until `orientation` is loaded from `/item` for cloud/synced items.
        * **Server side effects (`PUT /api/photos/{oldCloudId}/item`):** `apply_orientation_update` rewrites the file
          with `exiftool`, wipes thumbnails (`has_thumbnails = false`), and calls
          `MediaItemStore::change_media_item_id`, generating a brand-new `newCloudId` (which inserts `newCloudId` and
          deletes `oldCloudId`, emitting a `deleted_media_item` tombstone for `oldCloudId`).
        * **Optimistic UI, debounce, scope & `createWriteRequest`:** Rotating taps increment visual rotation immediately
          (`0° → 90° → 180° → 270°`, using the same 8-entry EXIF orientation lookup table as web) with a 2.5s debounce
          before committing; if the user swipes to another item or exits the viewer before the timer fires, flush the
          pending rotation immediately (skipping if net rotation is `0°`). Only swap `ratio` when
          `(netDegrees % 180) != 0`. Execute the commit in `applicationScope` (inside `MediaRefreshCoordinator` /
          `RotateMediaUseCase`) and track `pendingRotationIds` so exiting the viewer doesn't cancel an in-flight server
          mutation and quickly re-opening or re-tapping Rotate on the same item cannot fire a duplicate `PUT` against a
          dying `oldCloudId`. For `SYNCED`/`LOCAL_ONLY`, request `MediaStore.createWriteRequest` on the **first Rotate
          tap** (hosted above the viewer overlay) and gate the commit on *both* the debounce finishing and write consent
          succeeding (never committing while the OS confirmation dialog is open, and reverting visual rotation if
          denied).
        * **`CLOUD_ONLY`:** Call `PUT /api/photos/{oldCloudId}/item` → once `PUT` succeeds, always atomically swap
          `"cloud_$oldCloudId"` → `"cloud_$newCloudId"` in `media_item` **and** update `album_media_item` (`cloudId`,
          `ratio`, `hasThumbnails = false`) + matching `album.thumbnailId` inside the same Room `@Transaction` (so
          `AlbumProjectionSource` stays anchored when viewing inside `ViewerSource.Album`) and immediately replace
          `"cloud_$oldCloudId"` → `"cloud_$newCloudId"` in `MediaViewerViewModel`'s in-memory pager list alongside
          updating `activeMediaId` + `redirectedIds` (so `HorizontalPager` neither jumps nor triggers the deleted-item
          guard, and `TimelineScreen` / `AlbumDetailScreen` scroll-syncs to `"cloud_$newCloudId"` on idle/dismiss), and
          evict `oldCloudId` from `MediaDetailsRepository`. Eagerly fetch `GET /api/photos/{newCloudId}/download` into
          `full_res_cache` *before* clearing visual rotation when online (because `try_extract_exif_thumbnail` returns
          raw `IFD1` bytes while `IngestThumbnails` is pending), still commit the Room ID swap even if that eager
          `/download` warm-up fails so Room never stays pinned to a deleted `oldCloudId`.
        * **`SYNCED`:** After obtaining `MediaStore.createWriteRequest` consent, call
          `PUT /api/photos/{oldCloudId}/item` → in one Room `@Transaction`, immediately update that Room row
          (`cloudId = newCloudId`, adjusted `ratio`, `hasThumbnails = false`, `autoBackupSuppressed = false`; keeping
          its existing surrogate `id`, whether `"cloud_$oldCloudId"` or `"local_<mediaStoreId>"`, and leaving any
          un-rotated sibling copies on `oldCloudId` to detach on next sync), update `album_media_item` (`oldCloudId` →
          `newCloudId`) + matching `album.thumbnailId`, **and** `deleteById("cloud_$newCloudId")` (defense-in-depth in
          case a concurrent `SyncTimelineUseCase` raced right after `PUT` committed and created a duplicate `CLOUD_ONLY`
          row for `newCloudId`). Then run `LocalFileOverwriteHelper` (`GET /api/photos/{newCloudId}/download` →
          `full_res_cache` → overwrite `localContentUri` → await `MediaScannerConnection.scanFile`), keeping local
          bytes, `size_bytes`, and BLAKE3 identical to the server without setting `autoBackupSuppressed`.
        * **`LOCAL_ONLY` (JPEG, PNG, WebP):** After obtaining `MediaStore.createWriteRequest`, open
          `ContentResolver.openFileDescriptor(uri, "rw")` (keeping the descriptor open across
          `ExifInterface(pfd.fileDescriptor).saveAttributes()`), query `MediaStore.MediaColumns.DATA` and trigger/await
          `MediaScannerConnection.scanFile` on that path so `MediaStore`'s `ORIENTATION` updates promptly
          (preventing `ScanLocalMediaUseCase` from overwriting `ratio` back to the stale orientation), and update
          `ratio` & `sizeBytes` in Room. Note that `openFileDescriptor(..., "rw")` bumps `MediaStore` generation and
          triggers `ContentObserver` before `scanFile` completes (unlike `SYNCED`, `LOCAL_ONLY` rows take metadata from
          `MediaStore`); verify on device that `MediaProvider` extracts `ORIENTATION` from PNG `eXIf` / WebP chunks.
        * **Coil cache eviction:** Clear matching entries in `MemoryCacheKeyRegistry` / `imageLoader.memoryCache` and
          call `imageLoader.diskCache?.remove(uri)` after rotating a local/synced file so the grid updates immediately
          (note: explicit mutation-time key pruning is rare, unlike per-swipe rendering).
    * **Datetime & Timezone Editing (`EditMediaDateTimeUseCase`):**
        * **Eligibility & UX:** Triggered from tapping the capture date/time or timezone row inside
          `MediaInfoBottomSheet` (mirroring web's `EditDateTimeCard.vue`), with explicit Save + loading state rather
          than optimistic debounce. Preserve the item's existing `:ss` seconds component when picking hours/minutes in
          Material 3 `TimePicker` (so consecutive/burst photos keep their exact relative ordering), and track date/time
          vs. `±HH:MM` timezone-offset dirtiness separately so editing only one sends `PatchField.Ignore` for the
          other (and no-op saves skip the request). `CLOUD_ONLY` and `SYNCED` require network connectivity
          (server-first) and apply to both photos and videos (`missingSince == null`, owned by the caller). Note that
          server `exiftool` `write_media_datetime` expects QuickTime tags for videos and may reject non-QuickTime
          containers (`.mkv`, `.avi`, `.webm`), so surface HTTP errors cleanly without altering Room on failure.
          `LOCAL_ONLY` is limited to `ExifInterface`-writable photo MIME types (`jpeg`, `png`, `webp`—disabled/hidden
          for `LOCAL_ONLY` videos and HEIC/AVIF/GIF until backed up).
        * **Server side effects (`PUT /api/photos/{cloudId}/item`):** Unlike rotation, `cloudId` does **not** change and
          thumbnails are **not** wiped (`ReprocessScope::MetadataOnly`), but `exiftool` rewrites the source file on disk
          (changing `size_bytes` and BLAKE3 `hash`) and updates `taken_at_local`, `taken_at_utc`, `sort_timestamp`,
          `timezone_offset_seconds`, `weather`, and `updated_at` synchronously before returning `200 OK`.
        * **`CLOUD_ONLY`:** Call `PUT /api/photos/{cloudId}/item` → evict `full_res_cache` and `share_cache` for
          `cloudId` (because `cloudId` stays unchanged while the file's EXIF bytes change) and invalidate
          `MediaDetailsRepository` → trigger `MediaRefreshCoordinator` delta sync so Room updates `sortTimestamp`,
          `timezoneOffsetMinutes`, `yearMonth`, and `sizeBytes`. Coil thumbnail caches do not need eviction.
        * **`SYNCED`:**
            * *Photos (`!isVideo`):* Obtain `MediaStore.createWriteRequest` consent before calling
              `PUT /api/photos/{cloudId}/item` (or gate local overwrite on consent), evict `full_res_cache` /
              `share_cache` and `MediaDetailsRepository`, run `LocalFileOverwriteHelper` (`GET /download` →
              `full_res_cache` → overwrite `localContentUri` → await `MediaScannerConnection.scanFile`) so phone
              `size_bytes` and BLAKE3 match the server, and run `MediaRefreshCoordinator` delta sync.
            * *Videos (`isVideo`):* Call `PUT /api/photos/{cloudId}/item` and run `MediaRefreshCoordinator` delta sync +
              evict `share_cache` and `MediaDetailsRepository`, **skipping local file overwrite** to avoid
              re-downloading multi-GB videos over mobile connections. Because `ScanLocalMediaUseCase` preserves server
              `sortTimestamp`, `yearMonth`, and `sizeBytes` on rows where `cloudId != null`, Room stays consistent (with
              the accepted trade-off that a future fresh-app reinstall would not deduplicate that unmodified local video
              copy against the edited cloud hash).
        * **`LOCAL_ONLY` (JPEG, PNG, WebP):** Restrict edits to wall-clock date/time in the device's current timezone
          (disable/hide timezone-offset editing for `LOCAL_ONLY` until backed up, because `MediaStore` does not expose
          EXIF `OffsetTimeOriginal` in its cursor and `LocalMediaMapper` derives `yearMonth` / `timezoneOffsetMinutes`
          from `ZoneId.systemDefault()` on subsequent incremental scans). Obtain `MediaStore.createWriteRequest` →
          open `ContentResolver.openFileDescriptor(uri, "rw")` → write `TAG_DATETIME_ORIGINAL`,
          `TAG_DATETIME_DIGITIZED`, `TAG_DATETIME` (`"yyyy:MM:dd HH:mm:ss"`) **plus** `TAG_OFFSET_TIME_ORIGINAL`,
          `TAG_OFFSET_TIME`, and `TAG_OFFSET_TIME_DIGITIZED` (`±HH:MM` for `ZoneId.systemDefault()` at that instant,
          normalizing `"Z"` to `"+00:00"`, so any existing travel offset in EXIF doesn't shift `MediaStore.DATE_TAKEN`)
          via `ExifInterface.saveAttributes()` → query `DATA` and await `MediaScannerConnection.scanFile` → update
          `sortTimestamp`, `timezoneOffsetMinutes`, `yearMonth`, `sizeBytes`, and reset `blake3Hash = null` in Room.
          Because `openFileDescriptor(..., "rw")` fires `ContentObserver` before `scanFile` completes, verify on device
          that `MediaProvider` extracts `DATE_TAKEN` from PNG `eXIf` / WebP chunks (otherwise
          `MediaStoreDataSource` falls back to `DATE_MODIFIED * 1000L`, which becomes `now()` after saving).
        * **Live timeline reordering & pager anchoring:** Unlike rotation, changing a photo/video's date moves it to a
          new position (often across months) in Room. Keep `MediaViewerViewModel` fed by the shared Stage 2 stream from
          `TimelineProjectionStore` (bypassing `ObserveTimelineUseCase`'s Stage 1 + 150ms debounce, and already warm in
          memory so opening an older item never flashes page `0` or triggers a false deletion guard), anchored by
          `activeMediaId`. When Room emits the reordered list, `HorizontalPager` snaps (`scrollToPage(newIndex)`) to
          the item's new index without triggering the deleted-item guard, and `TimelineScreen` syncs to
          `findRowIndexForMedia(activeMediaId)`'s new location.
    * **Reprocess (`POST /api/photos/{cloudId}/reprocess`):** Enqueues full worker reprocessing (
      `thumbnails_status = 'pending'`, `updated_at = now()`) without changing `id` (endpoint returns an empty `200 OK`
      body and `404` if the file is missing on server disk, so disable/hide when `missing_since != null` or unowned).
      Invalidate `MediaDetailsRepository` cache and trigger `MediaRefreshCoordinator` delta sync. Because reprocess
      isn't meant to change visual appearance, leaving Coil's `immutable` cached thumbnails intact is intentional.
7. **Resumable Uploads via WorkManager:**
    * `UploadWorker` executes TUS resumable uploads in 5 MB chunks. The JWT upload ticket (`upload_token_expiry_minutes:
      5`) is only verified at upload creation (`pre_create_handler` in `upload/handlers.rs`), after which TUS uses a
      persistent upload UUID for `HEAD`/`PATCH` chunks. Only `LOCAL_ONLY` items where `auto_backup_suppressed = false`
      and `device_folder.backup_enabled = 1` are auto-enqueued.
    * **Timeout, ticket, stream-length, retry & base-path recovery:** Derive a dedicated upload `OkHttpClient` (via
      `okHttpClient.newBuilder()`, sharing `CookieJar`, `AuthAuthenticator`, and `DynamicBaseUrlInterceptor`) with
      `readTimeout = 600s` and `writeTimeout = 120s` (leaving `callTimeout` unset) so `fileloft` TUS part concatenation
      on finalize (configured up to `600s` in `web/nginx.conf`) doesn't time out. Open bytes via
      `MediaStore.setRequireOriginal(uri)` (with plain-URI fallback) and use the opened stream's exact byte length for
      `Upload-Length` (updating `upload_queue.totalBytes` if it differs from `MediaStore.SIZE`, and rejecting `<= 0`
      bytes). Open the `ParcelFileDescriptor` and seek inside `RequestBody.writeTo` (with `isOneShot() = true` only on
      unseekable `InputStream` fallback) so OkHttp retries or `AuthAuthenticator` 401 refreshes can replay chunks
      safely. Format `Upload-Metadata` with `Base64.NO_WRAP`, omit `filetype` if null/blank, ensure `filename` has an
      extension (never `.bin`), and never set `isTakeout`. If resuming via `HEAD` or streaming `PATCH` returns
      `404`/`410` (expired/cleaned-up server upload after 72h) or `HEAD` returns `offset > totalBytes`, clear
      `tusUploadUrl`, reset `bytesUploaded = 0`, and restart from upload creation; on `409`/`412`, resync via `HEAD`;
      if `HEAD` returns `offset == totalBytes` (e.g., after a client `PATCH` timeout while `fileloft` completed
      finalization), mark the upload complete (`UPLOADED_PENDING_SYNC`). If `POST` TUS creation fails with `400`, `401`,
      `403`, or `422` (`pre_create_handler` returns `TusError::InvalidMetadata` on expired upload JWTs rather than
      `401`), invalidate any cached ticket (≤ 150s TTL) and retry once with a fresh `GET /api/upload/jwt` (which must
      decode via `ResponseBody` + `kotlinx-serialization` rather than `ScalarsConverterFactory`). When `POST` returns a
      relative `Location` header starting with `/`, prefix `sessionManager.getServerUrl().trimEnd('/')` directly (rather
      than `HttpUrl.resolve("/...")`, which strips reverse-proxy base paths before `DynamicBaseUrlInterceptor` runs),
      and also support bare relative path segments.
    * **Background vs. Foreground Execution (Android 15–17 limits):** Because `dataSync` Foreground Services enforce a
      **6-hour cumulative cap per 24 hours** and block background starts (`ForegroundServiceStartNotAllowedException`),
      let routine background auto-backups run as **normal constrained `WorkManager` batches**—persisting the TUS upload
      URL and byte offset in Room (`upload_queue`) after every chunk means OS stops after ~10 minutes resume seamlessly
      on the next run without losing progress. Reserve `setForeground(createForegroundInfo())` (with notification
      channel created up front, `ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC`, `FOREGROUND_SERVICE` /
      `FOREGROUND_SERVICE_DATA_SYNC` / `POST_NOTIFICATIONS` permissions and `SystemForegroundService` merged in
      `AndroidManifest.xml`, and guarded with `try/catch (ForegroundServiceStartNotAllowedException)`) or Android's
      User-Initiated Data Transfer (`UIDT`) API for explicit user-triggered "Back up now" / manual upload sessions
      started in the foreground (and verify `work-runtime-ktx:2.12.0` against `targetSdk = 37` for
      `InvalidForegroundServiceTypeException`). For `enqueueManual` / `retryFailed`, inspect `WorkInfo.State.RUNNING` so
      an active `UploadWorker` keeps running (`KEEP`) while `ENQUEUED` constraint-blocked work is replaced (`REPLACE`).
      Remove `androidx.work.WorkManagerInitializer` from `InitializationProvider` and configure `WorkManager` lazily on
      `PhotosApplication` so cold-start TTID is unaffected. When `LocalScanWorker` (`TriggerContentUri`) reschedules its
      next trigger from inside `doWork()`, use `ExistingWorkPolicy.REPLACE` (with `KEEP` from `LibrarySyncCoordinator`)
      so a `RUNNING` worker doesn't drop its own follow-up request.
    * **Async ingest reconciliation (`UPLOADED_PENDING_SYNC`):** Because `HandleWebUpload` + `IngestMetadata` run
      asynchronously on the server worker after upload completion, mark the item in `upload_queue` as
      `UPLOADED_PENDING_SYNC` until `SyncTimelineUseCase` queries `POST /api/upload/check-hashes` (chunked, running
      **after** `GET /api/timeline/sync` even when `TimelineSyncResponse` returns an empty delta, excluding newly
      reconciled `cloudId`s from full-snapshot `staleCloudIds`, isolating transient `check-hashes` errors so the delta
      still commits without aging pending items, deleting `reconciledMediaIds` and orphaned/non-`LOCAL_ONLY` queue rows
      from `upload_queue`, and calling `mediaRefreshCoordinator.onItemIdRedirected` right before commit if merged into
      an existing `CLOUD_ONLY` row)—or marks it `FAILED` once **both** a minimum age (e.g. `>= 60 min`, or `24h` max
      age) **and** `>= 5` successful sync passes (with successful `check-hashes`) have elapsed without matching.

---
---

### Part 4: Screens & Views Breakdown

| Screen                                   | Core UI Components                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   | Key Gestures & Interactions                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
|:-----------------------------------------|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`TimelineScreen`**                     | • `JustifiedMediaGrid` (`LazyColumn` of typed headers + justified rows via `rememberTimelineLazyListState`, cloud items + visible camera folders)<br>• Right-edge `TimelineScrubber` (with `systemGestureExclusion`)<br>• Floating `DateOverlay`<br>• Subtle connectivity/sync indicator<br>• Selection mode: hides top bar for floating count/`×` pill + date pill + `⋮` button, and opens peekable selection bottom sheet (horizontally scrollable actions + `Add to album` placeholder carousel)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  | • Fast vertical dragging on scrubber via `requestScrollToItem` (with `isScrubbing` image-load + shared-element gating)<br>• Long-press + drag-to-select (with edge auto-scroll) to multi-select items<br>• Tap item → open `MediaViewerScreen` overlay (or toggle selection when selecting)<br>• Silently pre-sync scroll position via `scrollToMediaIfNeeded` while viewer settles so dismiss has zero frame-1 hitch                                                                                                                                                                                |
| **`MediaViewerScreen`**                  | • Hosted in a translucent overlay above `NavHost` (`MainScreen` stays mounted with accessibility/focus hidden underneath) using `TimelineTileBoundsRegistry` so `TimelineScreen` stays visible underneath during drag-to-dismiss<br>• `HorizontalPager(beyondViewportPageCount = 1)` anchored by `mediaId` (`userScrollEnabled` checks active page `zoomFraction` only)<br>• `Telephoto` `ZoomableAsyncImage` (fast preview while swiping, `settledPage`/zoom-gated full-res upgrade)<br>• Reused single `ExoPlayer` (`OkHttpDataSource` + `PlayerSurface`) on `settledPage`<br>• Floating bottom pill (`Share`, `Add to`, `Bin`)<br>• Top-right `⋮` menu (`About`, `Copy` for photos, `Rotate`, `Reprocess`, `Back up`; video `Playback speed` + `Loop`)                                                                                                                                                                                                                                                            | • Double-tap / pinch to zoom (`Telephoto`)<br>• Tap to toggle chrome (`ZoomableAsyncImage` `onClick`)<br>• Single-pointer swipe down (unzoomed, `\|dy\| > \|dx\|`) interactively drags/shrinks over the visible timeline to dismiss (restoring light system bar icons on commit)<br>• Single-pointer swipe up (unzoomed) to reveal inline **Media Info Panel** (with tappable date/time & timezone rows to edit, clickable `AlbumRef` rows that dismiss viewer and open `AlbumDetailRoute`, plus resolved location + coordinates + "Open in Maps")                                                   |
| **`AlbumsScreen` & `AlbumDetailScreen`** | • Shared `CollectionOverviewComponents` (`Style_and_Layout.md §6.8`): frameless `16.dp` 2-column grid / `12.dp` `64.dp` list toggle, inline search, sort/direction dropdown, and filter pills for album list + `"Albums"` carousel on Collections tab<br>• `JustifiedMediaGrid` with `AlbumDetailHeader` `leadingContent` (`TimelineGroupingMode.BY_MONTH` for `DateAsc`/`DateDesc`—merging all hydrated & optimistic `PendingAlbumAdditionEntity` items in `(yearMonth, sortTimestamp, id)` order—vs. `TimelineGroupingMode.FLAT` with thumb-only scrubber for `AddedAsc`/`AddedDesc`/`None`), overlay top bar, and multi-select sheet (hiding `Bin` on unowned items, exposing `Remove from album` for `Owner`/`Contributor`)<br>• Dedicated uniform reorder mode/grid (square tiles, excluding un-uploaded pending additions from server payload) when editing manual `AlbumSort.None` order<br>• `CollaboratorSheet` for same-server sharing (`GET /api/user`, `POST`/`DELETE /api/album/{id}/collaborators`; cross-server invites deferred)<br>• Shared generic `AlbumPickerBottomSheet` (search, filter chips, `New album`, editable album list) | • Tap album card → open `AlbumDetailScreen`<br>• Owner-only controls: edit title/description, change cover (`thumbnailId`), toggle `isPublic` + copy share link, add/change-role/remove same-server collaborators, delete album<br>• Owner & Contributor controls: add/remove items (`PendingAlbumAdditionEntity` + `enqueueManual` + `PendingAlbumFlusher` for `LOCAL_ONLY`), switch sort mode, manual reorder<br>• Non-owner collaborators: `"Leave album"` via `DELETE /collaborators/{collaboratorId}`<br>• Add photos to albums via multi-select `Add to album` / `View all` or viewer `Add to` |
| **`DeviceFoldersScreen`**                | • Shared `CollectionOverviewComponents` (`Style_and_Layout.md §6.8`): "On this device" frameless 2-column grid / list toggle, inline search, and sort/direction dropdown (`Screenshots`, `Download`, 3rd-party cameras, etc.)<br>• Per-folder **Back up** toggle (which also controls main-timeline visibility for `LOCAL_ONLY` items)<br>• `JustifiedMediaGrid` with `FolderControlsCard` `leadingContent` (using `statusBarsIgnoringVisibility` and an overlay top bar with fixed top `contentPadding`, wired to `hiddenMediaId`, `rememberTimelineLazyListState`, `scrollToMediaIfNeeded`, `TimelineScrubber`, `FloatingDatePillOverlay`, and Phase 4B multi-select)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        | • Browse non-camera folders without cluttering main timeline<br>• Toggle backup on for a folder (auto-enables main-timeline visibility for `LOCAL_ONLY` rows; toggling off clears queued non-manual uploads for that folder) or manually upload individual / multi-selected items                                                                                                                                                                                                                                                                                                                    |
| **`BackupSettingsScreen`**               | • Discovered device folder checklist (`BackupOptionsScreen` / `BackupDeviceFoldersScreen`, defaulting to `DCIM/*` excluding Screenshots)<br>• Constraint switches (Wi-Fi only, while charging, pause while roaming)<br>• Live upload queue progress bar & `UploadActivityScreen`<br>• **Free up space** entry (`FreeUpSpaceRoute`) alongside `AvatarMenuSheet`                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       | • Toggle auto-backup globally or per folder<br>• "Back up now" / "Retry failed" manual triggers<br>• Review reclaimable storage and remove backed-up local copies via "Free up space"                                                                                                                                                                                                                                                                                                                                                                                                                |
| **`AuthScreen`**                         | • Server URL input + LAN discovery scanner<br>• Email & password inputs                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              | • Validates connection via `GET /api/health`<br>• Stores session cookies in persistent `CookieJar` across app launches                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |