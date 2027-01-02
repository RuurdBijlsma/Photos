# MOBILE APP:

Support for Android 15 and up (API level 35).

## CORE FEATURES (done ✅)

* auth (login, stay logged in)
* connectivity / sync indicator (on mobile bad internet is much more common; don't error on no internet, show subtle
  indicators like Connecting..., Syncing..., Offline)
* auto upload when a new photo/video is taken
* view timeline (including offline photos, in case no internet connection)
    * includes local vs cloud deduplication
    * show badge on timeline for cloud / local / uploading
    * scrub through timeline with scrubber on the right edge with floating date pill (similar to web frontend)
    * long-press and drag-to-select on timeline grid for multi-selection
* view photo & video, pinch/double tap to zoom, share, copy to clipboard, rotate, edit date/time, reprocess, add to
  album. generally native gallery gestures & interactions
* smooth UI feel, quick app start
* browse/view albums
* manually upload (TUS resumable upload, backend is already there)
* folder selection for what to backup. Default to `DCIM/*` (excluding Screenshots/Screen recordings), optionally let
  user add more folders
* cache timeline / other responses so opening app can be instant
* view timeline items offline
    * bounded LRU disk cache for cloud thumbs (1 GB in Coil `image_cache`) + dedicated LRU cache (`full_res_cache`, ~
      500 MB) for full-res viewer/share/copy files
    * for photos physically on the phone, load directly from Android's local thumbs instead of querying the server
* delete action: "Delete from Device", "Delete from Server" (soft delete / trash), and "Delete Everywhere"
* "Free up space" on phone button: deletes local copies of items already backed up (`SYNCED`) on the server
* in media-viewer
    * swipe up for info/gps/date pane (also reachable via "About" in top-right menu; edit date/time & timezone from the
      info pane)
    * swipe down to return back to timeline (timeline stays visible underneath during drag; syncs timeline scroll
      position to viewed item cleanly without frame-1 hitches)
    * bottom pill actions: "Share" (always shares actual file), "Add to" (album), "Bin"
    * top-right menu: About, Copy (photos only), Rotate clockwise, Reprocess, video Playback speed & video loop toggle
* initially, theming based on dynamic color (built into Android): `dynamicLightColorScheme` / `dynamicDarkColorScheme`
  plus `LocalSemanticColors` for sync/status badges

## LATER ON

### DONE

* User-friendly upload status UI

### TODO

* "cast" button (note: API 37 requires `ACCESS_LOCAL_NETWORK` permission for local discovery)
* ~~generic duplicate photo removal tool across all images in a user's library~~ *(excluded per `TODO/phases.md`)*
* semantic search (backend is already there), wouldn't need offline items to be searchable
* map view (and embedded mini-map in media info sheet)
* edit media GPS location (`PUT /api/photos/{id}/item`) *(web done; Android planned in Phase 10F)*
* daily cards on front page (similar to cards in Google Photos), with notifications. Things like "On this day (1 year
  ago)", or "Cuddles and purrs" (cat pics).
* people page, where clustered faces are shown and can be labeled, and face clusters can be joined together.
* bin/trash, place where deleted items are, where they can be permanently deleted or restored to library.
* settings page - mostly app settings. On web frontend this is theme settings, UI settings, concurrent uploads limit,
  album backup management, and missing media list (items that exist on DB but not on disk, can be mass deleted from DB
  there). This is not all required for mobile. Mobile is more user focused rather than server management focused.
  Settings can include only sync on Wi-Fi, only while charging, not when roaming.
* set as wallpaper/lock screen option
* share photo to Ruurd Photos app to upload it (receive share intent)
* pinch to change grid density in timeline
* motion photo viewer
* explore page (backend endpoints are there already, just about showing the data. Some tables, histograms in nice UI,
  top visited places), includes location page where all photos/videos taken in that location are shown.

  
## Not in phases yet - TODO:

* share app with a prefilled server URL: HTTPS App Link (e.g. `https://photos.ruurd.dev/connect?server=…`, needs a
  hosted landing page + `assetlinks.json`, including Play App Signing's SHA-256 once on Play Store) with
  custom-scheme fallback, and a "Share app" entry using the current server URL. Play's install referrer could carry
  the server URL through a store install.
* mobile-friendly invite registration page: invite links like `https://photos.ruurd.dev/register?token=…` open in the
  browser; make that registration page and flow nicer on phones.
* In wizard: separate notification toggles. Backup status and daily cards notifications.

## BONUS, NOT REQUIRED

* search offline items as well (may need design considerations early on, depends on added complexity / drawbacks)
  * probably skipping this, too complicated. 
* 3d panorama viewer
* ~~biometric lock for app? optionally of course~~ *(excluded per `TODO/phases.md`)*

## ADMIN STUFF

even lower prio, don't want this in the app

* activity view, where user can see how the backend is progressing during ingest
* admin page - see background job queue, manage user accounts on server
* manage storage - see how full the server disk is, and get possibility to clear up storage by deleting large items
