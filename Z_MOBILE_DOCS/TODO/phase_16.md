## Phase 16: Motion Photos & 3D Panoramas

- [ ] **Motion Photos (`MediaViewerScreen`, `FullMediaItemDto`):**
    - Extend `FullMediaItemDto` (`MediaFeaturesDto`) to deserialize `is_motion_photo` and
      `motion_photo_presentation_timestamp` (already selected by `MediaItemStore::find_by_id`).
    - Play Motion Photo video in `MediaViewerScreen` when enabled (and via hold/toggle pill on the still frame),
      coordinating `ZoomablePhotoPage` on `settledPage` with the viewer's shared `ExoPlayer` lifecycle (`isVideo == false`
      items still need vertical-drag pause, `ON_STOP` pause, and `stopAndClear()` on swipe away):
        - For `CLOUD_ONLY` items: stream `${BASE_URL}/thumbnails/{cloudId}/motion.mp4` (`mediaItemService.getMotionVideo`)
          only when `item.hasThumbnails == true` (handling HTTP `404` silently since `generate_motion_thumbs` may return
          `false` without producing `motion.mp4`), converting `motion_photo_presentation_timestamp` from **microseconds**
          to **milliseconds** (`ts / 1_000L`, or stopping at `duration / 2` if unset).
        - For `LOCAL_ONLY` / `SYNCED` items: parse Android XMP (`Container:Directory` `Item:Semantic="MotionPhoto"` +
          `Item:Length` as well as legacy `MicroVideoOffset` via `ExifInterface.TAG_XMP`) and feed the embedded MP4 byte
          range to `ExoPlayer` via a custom Media3 `BaseDataSource` (`androidx.media3.datasource.DataSource`, falling
          back to server `motion.mp4` when `SYNCED` and `hasThumbnails == true` if XMP parsing is unavailable).
- [ ] **3D Panoramas (`MediaViewerScreen`, `FullMediaItemDto.panoramaConfig` — Native OpenGL ES / Filament only):**
    - Attempt a native **OpenGL ES / Filament** equirectangular/cubemap panorama renderer using
      `FullMediaItemDto.panoramaConfig` (already included in `/api/photos/{cloudId}/item`, with `/pano-config` as
      fallback if needed; explicitly **no `WebView`**), toggling between flat zoom and 3D mode inside
      `MediaViewerPager`.
    - *Scope fallback:* If native OpenGL ES / Filament panorama rendering proves overly complex or unreliable for
      cubemap/tile configs, drop 3D panorama mode and continue rendering panoramas as standard zoomable photos.