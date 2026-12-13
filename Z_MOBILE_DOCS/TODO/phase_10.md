## Phase 10: Map, Viewer Mini-Map & GPS Location Editing

*(Map & mini-map browse uploaded geotagged items; GPS location editing updates server + local files.)*

- [ ] **MapLibre Android SDK setup:**
    - Integrate **MapLibre Android SDK** (keeping self-hosting 100% free with zero API keys).
    - Configure map styles matching the working styles in `web/src/vues/components/map/BaseMap.vue`: OpenFreeMap
      `LIBERTY` for light mode, VersaTiles Eclipse (`DARK_COLORFUL`) for dark mode, and Google raster `SATELLITE`
      (`mt0-3.google.com/vt/lyrs=s`, omitting Stadia Maps styles such as `TERRAIN`/`WATERCOLOR`/`DARK` that require a
      paid API key off-localhost and omitting MapLibre GL JS `terrain` DEM config).
- [ ] **Map entry points:**
    - Add a **Places** section in `CollectionsTabContent` with **Map** as the first entry card (`MapRoute`).
    - Also add a **Map** entry card/link inside the **Explore** tab (`MainDestination.EXPLORE`).
- [ ] **Full Map screen (`MapRoute`, `GET /api/photos/geo?includeTimestamps=true`):**
    - Move `MapPhotoItem` and `MapPhotosResponse` into `common.proto` (`includeTimestamps=true` is already implemented
      in `media_item_store.rs`).
    - Render GeoJSON marker clustering, dot layer, and heatmap toggle using native MapLibre layers.
    - Add a date range filter control (reusing Phase 9's date range picker component).
    - Add an expandable bottom sheet listing items in the current map viewport or tapped cluster using
      `JustifiedMediaGrid` (`BY_MONTH`, sorting `(yearMonth, sortTimestamp, id) DESC` client-side since
      `find_all_geo_by_user_id` orders by `sort_timestamp DESC`), `SelectionChrome`, and `ViewerSource.Map`.
- [ ] **Media Info Panel mini-map (`MediaInfoSections.kt`):**
    - Embed a compact MapLibre mini-map card inside `MediaLocationSection` when `latitude`/`longitude` are present,
      keeping `"Open in Maps"` (`geo:` intent) and tapping the mini-map card to navigate into `MapRoute(lat, lon)`
      centered on that photo (pushing cleanly onto the Phase 5.5 navigation stack). Do not keep live MapLibre GL
      contexts mounted on offscreen `HorizontalPager` neighbors (`beyondViewportPageCount = 1`) or let map gestures
      fight `viewerVerticalGestures` (e.g., render a static/snapshot preview or attach a non-interactive `MapView` with
      gestures disabled and a click-only overlay only when `settledPage == pageIndex && transition.isInfoPanelActive`).
- [ ] **GPS location editing (`EditMediaLocationUseCase`, `MediaInfoSections.kt`):**
    - Render `MediaLocationSection` with an **"Add location"** action when no coordinates exist (currently hidden when
      GPS is null) alongside **"Edit"** / **"Remove location"** for owned items (gated on `missing_since == null`,
      `isOwned`, and not actively uploading in `upload_queue`, matching `EditMediaDateTimeUseCase` guards; also guard
      `LOCAL_ONLY` GPS UI/editing when `ACCESS_MEDIA_LOCATION` is missing so OS-stripped EXIF does not falsely look
      locationless).
    - Interactive MapLibre pin-picker dialog/sheet (search/pan/tap to place pin, or clear location):
        - **`CLOUD_ONLY` & `SYNCED`:** For `SYNCED` photos (`!isVideo`), obtain `MediaStore.createWriteRequest` **before**
          calling `PUT /api/photos/{cloudId}/item` (matching `RotateMediaUseCase` and `EditMediaDateTimeUseCase`), then
          call `PUT` with `UpdateMediaItemRequestDto(gps = PatchField.Value(GpsEditDto(...))` or `PatchField.SetNull)`
          (note `cloudId` does not change, thumbnails are preserved, and `exiftool` rewrites GPS on disk). Overwrite the
          `SYNCED` local photo copy via `LocalFileOverwriteHelper` so `size_bytes` and BLAKE3 stay identical to the
          server (skipping file overwrite for `SYNCED` videos); evict `full_res_cache`, `share_cache`, and
          `MediaDetailsRepository`, then trigger `MediaRefreshCoordinator` delta sync.
        - **`LOCAL_ONLY`:** Restricted to `ExifInterface`-writable photo MIME types (`JPEG`, `PNG`, `WebP` — disabled
          for `LOCAL_ONLY` videos & `HEIC`/`AVIF`/`GIF` until backed up). Obtain `MediaStore.createWriteRequest`, write
          GPS tags via `ExifInterface.setLatLong` (or on remove, explicitly clear `TAG_GPS_LATITUDE`,
          `TAG_GPS_LATITUDE_REF`, `TAG_GPS_LONGITUDE`, `TAG_GPS_LONGITUDE_REF`, `TAG_GPS_ALTITUDE`,
          `TAG_GPS_ALTITUDE_REF`, `TAG_GPS_DATESTAMP`, `TAG_GPS_TIMESTAMP`, `TAG_GPS_PROCESSING_METHOD`,
          `TAG_GPS_AREA_INFORMATION`, and `TAG_GPS_DOP` to `null`) + `saveAttributes()`, await
          `MediaScannerConnection.scanFile`, update `sizeBytes`, and reset `blake3Hash = null` in Room.