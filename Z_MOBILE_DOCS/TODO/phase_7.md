## Phase 7: Collections — Cameras & Bin

https://aistudio.google.com/prompts/1-x9SqGBHyR20eLCTh3h1eQF2sqixFVk9

- [ ] **Backend fixes required for Bin (consistent for Web & Android):**
    - Update `GET /api/photos/{id}/item` (`MediaItemStore::find_by_id` / `get_full_item_handler`) so soft-deleted
      items (`deleted = true`) still return metadata **when `item.user_id == user.id`** (exposing `deleted: bool` on
      `FullMediaItem` and checking `if item.deleted && item.user_id != user.id` explicitly in `get_full_item_handler`,
      plus ensuring `can_view_media_item` in `album/service.rs` filters `mi.deleted = false` so
      `download_full_file_by_id`, `stream_video_handler`, and `AlbumStore::list_for_media_item` cannot expose
      soft-deleted items to non-owner shared-album collaborators), fixing the `/item` `404` bug in Bin for both Android
      and Web (`ViewPhoto.vue`).
      (`cached_store().get_rel_path_and_user_id_for_media_item`, `/download`, and `/video` already omit
      `deleted = false`; note `get_pano_config` on `photos_public_router` also calls `find_by_id`, and keeping deleted
      panorama configs reachable by ID is accepted since they hold no sensitive data.)
    - Populate `sort_timestamp` and `timezone_offset_minutes` in `trash/service.rs::get_trash_items`
      (`SimpleTimelineItem`) so trashed items display accurate local capture timestamps in `ViewerTopBar` /
      `MediaInfoPanel`.
- [ ] **Collections tab updates (`CollectionsTabContent.kt`):**
    - Add **Cameras** and **Bin** navigation entries/cards.
- [ ] **Cameras (`GET /api/camera`, `GET /api/camera/{make}/{model}`):**
    - Move `CameraInfo`, `ListCameraResponse`, `FullCameraPhotosResponse` into `common.proto`.
    - Build `CamerasLibraryScreen` (`CamerasRoute`) displaying make, model, photo count, and cover thumbnail.
    - Build `CameraDetailScreen` (`CameraDetailRoute(make, model)`) using `JustifiedMediaGrid` (`BY_MONTH`) +
      `ViewerSource.Camera`.
    - Make the camera header in `MediaInfoSections.kt` clickable when `cameraMake` / `cameraModel` are valid (mirroring
      `MediaInfoPanel.vue`'s trailing `(...)` normalization) to open `CameraDetailRoute`.
- [ ] **Bin (`GET /api/trash`, `POST /api/trash/restore`, `DELETE /api/trash/hard-delete`):**
    - Build `BinScreen` (`BinRoute`) listing soft-deleted server items with `JustifiedMediaGrid`
      (`TimelineGroupingMode.FLAT`, matching server `sort_timestamp DESC` order), an **"Empty Bin"** header action
      (with confirmation, matching `BinView.vue`), `SelectionChrome` multi-select, and `ViewerSource.Bin` (adding
      viewer capability gating in `MediaViewerScreen` to hide library mutations like `Add to album`, `Rotate`,
      `Reprocess`, `Edit date/time/location/caption`, `Copy`, and `Share` while exposing **Restore** and **Delete
      permanently**).
    - Check `allowFileDeletion` from `GET /api/system/stats` (matching `BinView.vue`) to hide/disable **"Delete
      permanently"** and **"Empty Bin"** when server file deletion is disabled (`403 Forbidden`).
    - Support single and batch **Restore** and **Delete permanently** (with confirmation), evicting `full_res_cache`,
      `share_cache`, and `MediaDetailsRepository` on permanent deletion, and syncing restored/purged items back to Room
      via `MediaRefreshCoordinator` / `SyncTimelineUseCase` so restored items reappear in the timeline immediately (noting
      that a `SYNCED` item previously reverted to `LOCAL_ONLY` with `autoBackupSuppressed = true` and >24h timestamp
      drift should also re-link via `blake3Hash` if present, or otherwise appear as `CLOUD_ONLY` until re-matched).