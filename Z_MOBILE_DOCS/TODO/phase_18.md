## Phase 18: Default Gallery App, Lock-Screen Camera & Share-to-Upload

- [ ] **Default gallery & external media viewing (`AndroidManifest.xml`, `MainActivity.kt`):**
    - Register `<intent-filter>`s for `android.intent.action.VIEW`, `com.android.camera.action.REVIEW`, and
      `android.provider.MediaStore.ACTION_REVIEW` (`image/*`, `video/*`) so Ruurd Photos can act as a default gallery
      handler for external `content://` / `file://` URIs.
    - Render external review/view intents in a dedicated standalone viewer flow (supporting zoom, video playback, share,
      and optional delete/edit where URI permissions permit).
- [ ] **Lock-screen secure camera mode (`MediaStore.ACTION_REVIEW_SECURE` & `KeyguardManager`):**
    - Register `MediaStore.ACTION_REVIEW_SECURE` on a dedicated `SecureReviewActivity` (or isolated `Activity` with
      `taskAffinity=""`) rather than `MainActivity`, calling `setShowWhenLocked(true)` dynamically only when locked (never
      unconditionally in `AndroidManifest.xml`) so an already-running `MainActivity` task/session can never surface
      behind the lock screen.
    - When locked, **strictly isolate** the viewer to only the explicit `Uri`(s) passed by the camera intent (supporting
      multi-capture `ClipData` / `ArrayList` extras if provided): do not query Room's library, do not open
      `MainScreen` / timeline / albums / settings, and require unlocking via
      `KeyguardManager.requestDismissKeyguard()` before any transition into the full app.
- [ ] **Receive Share-to-Upload (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`):**
    - Register share-target `<intent-filter>`s for `image/*` and `video/*` so users can share media from other apps to
      Ruurd Photos to back it up via `UploadWorker` / TUS upload.
    - Copy incoming shared URIs immediately into **private app staging** (`filesDir/shared_uploads/`) before the
      caller's temporary read grant expires (avoiding duplicate gallery copies in `MediaStore`), exempt staged-share
      queue rows from `UploadQueueDao.pruneOrphaned`, support staged `file://` reads in `Blake3Hasher` /
      `TusUploadClient`, handle `media == null` (via a staged-share flag/branch) in `UploadQueueRunner`,
      `UploadQueueDao.observeQueueDetails()`, and `SyncTimelineUseCase` (`check-hashes` reconciliation without
      `PassTwoReconciler` requiring a `media_item` row), delete the staged file + queue row on `check-hashes` ingest
      confirmation as well as on individual cancel, "clear failed", and `clearSessionData()` sign-out, and handle
      incoming share-to-upload intents cleanly when signed out (routing to sign-in or notifying the user instead of
      queuing into an unauthenticated Room session).