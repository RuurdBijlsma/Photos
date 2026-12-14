## Phase 15: Account & Unified Settings Page

- [ ] **Replace `AvatarMenuSheet` with one consistent `AccountSettingsRoute` (`MainScreen.kt`,
  `AuthenticatedSession.kt`):**
    - Remove `AvatarMenuSheet.kt`, `MainUiState.isAvatarMenuOpen`, `MainViewModel.setAvatarMenuOpen`, and
      `BackupSettingsRoute` (retiring/folding `BackupSettingsScreen` into this unified hierarchy and removing the route
      from `NavRoutes.kt` / `AuthenticatedSession.kt`); tapping the top-right user avatar navigates directly to
      **`AccountSettingsRoute`**.
    - Keep `AccountSettingsScreen` as the single top-level Account & Settings hub, linking into focused sub-pages
      (`BackupOptionsRoute`, `BackupDeviceFoldersRoute`, `UploadActivityRoute`, `FreeUpSpaceRoute`) without duplicating
      controls between `AccountSettingsScreen` and `BackupSettingsScreen`.
- [ ] **Account & Sync section:**
    - User avatar, name, email, server URL, live connection status (`NetworkMonitor` / `SyncState`), and **Sign Out**.
    - Remove the redundant `"Sync Library Now"` button (pull-to-refresh handles delta sync) and provide **Force full
      resync** (`syncNow(forceFullSnapshot = true)`) for out-of-sync recovery.
- [ ] **Backup & Device Storage section:**
    - Master auto-backup toggle, live upload status summary card linking to `UploadActivityRoute`, `"Back up now"` /
      `"Retry"`, **Backup options & device folders** (`BackupOptionsRoute` / `BackupDeviceFoldersRoute`), **Mobile data /
      While charging** constraints, and **Free up space** (`FreeUpSpaceRoute`).
- [ ] **Server Storage Overview (`GET /api/storage/summary`):**
    - Move `StorageSummaryResponse` into `common.proto`.
    - Display server media folder and app-data disk usage overview (explicitly omitting Large & Blurry review screens,
      which remain web-only; note `media_folder_size_bytes` and `app_data_folder_size_bytes` reflect global server disk
      usage across all users, and `get_storage_summary` also computes `large_*`/`blurry_*` queries on each call—either
      display those user summary numbers too or consider a lightweight query flag if `blurry_task` is slow on large
      libraries).
- [ ] **App Preferences & Local Caches:**
    - Default timeline grid scale (synced with Phase 6 pinch-to-zoom).
    - Default cloud video quality (Wi-Fi vs. metered), playback speed, loop toggle (synced with `VideoPreferencesStore`),
      and Motion Photo autoplay toggle (Phase 16).
    - Daily card notification frequency selector (Phase 14).
    - Local cache size readouts + clear buttons for Coil `image_cache` and `full_res_cache` (without touching
      `share_cache` active transfers or Room sync state).