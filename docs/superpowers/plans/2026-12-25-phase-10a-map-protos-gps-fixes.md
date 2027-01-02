# Phase 10A — Shared Map Protos & Backend GPS Write Fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Move the Map protobuf messages into `common.proto` for Android/web sharing and make server-side GPS edits non-blocking with up-front validation, batched ExifTool writes, and complete core GPS tag cleanup.

**Architecture:** Proto definitions only move between existing files (same package and field numbers); no SQL, router, or `build.rs` changes. The server GPS write path moves from synchronous `exiftool` calls inside the async handler to `tokio::task::spawn_blocking`, validates coordinates before stage 1 can mutate the file/ID, and batches each file's GPS tag operations into one ExifTool invocation. Web regenerates TypeScript protos and updates imports; a fresh perf result is committed for the web perf gate.

**Tech Stack:** Protobuf/prost (server), ts-proto (web), Rust/axum/sqlx (server), `exiftool` crate, Vue 3/TypeScript/Vite (web), Playwright perf runner.

**Spec:** `Z_MOBILE_DOCS/TODO/phase_10.md` §10A (lines 15–55).

## Global Constraints

- Run server commands from `server/`; run web commands from `web/`.
- No schema, migration, router, or `server/crates/libs/common_types/build.rs` changes. Do not run `./scripts/update_sqlx.ps1`.
- Preserve proto package `api`, message field names, and field numbers exactly. Keep `server/crates/libs/common_types/proto/common.proto`, `web/src/proto/common.proto`, and `android/app/src/main/proto/common.proto` byte-for-byte in sync. Keep the two `web.proto` copies in sync; leave Phase 11 messages untouched.
- Preserve `-P -n -overwrite_original` on GPS writes and `-P -overwrite_original` on removals so file `mtime` stays preserved.
- `exiftool` work must run in `tokio::task::spawn_blocking`, never directly in an `async fn` (root `AGENTS.md` Tokio rule).
- Commit messages use conventional prefixes (`fix:`, `refactor:`, etc.).
- Any `web/**` change requires a fresh committed `web/tests/perf/results/*.json`.

## Review Focus

- Invalid GPS coordinates (`NaN`, `±inf`, latitude outside `-90..=90`, longitude outside `-180..=180`) sent together with `orientation` must return `400` before orientation rewrites the file, wipes thumbnails, or changes `media_item_id` → `validate_gps` unit tests and `test_update_gps_rejects_before_orientation` (Task 2).
- Removing GPS from a server photo must clear the 11 core GPS/auxiliary tags (matching Android 10F), not just latitude/longitude, while preserving `mtime` → extended `remove_media_gps_clears_photo_and_video` / `metadata_writes_preserve_file_modify_date` (Task 2).
- Video GPS write/remove must avoid the `MIMEType` ExifTool probe by using the DB's `is_video` flag → utils tests and Task 2 call path.
- Every web import of `MapPhotoItem`/`MapPhotosResponse` must move to `generated/common.ts` after regeneration so type-check/build stay green → Task 3 import list and verification.
- Web perf gate requires a new result file in the same change → Task 4.

---

### Task 1: Move Map messages into `common.proto`

**Files:**
- Modify: `server/crates/libs/common_types/proto/common.proto`
- Modify: `server/crates/libs/common_types/proto/web.proto`
- Modify: `web/src/proto/common.proto`
- Modify: `web/src/proto/web.proto`
- Modify: `android/app/src/main/proto/common.proto`

**Interfaces:**
- Consumes: existing `SimpleTimelineItem` in `common.proto`.
- Produces: `api.MapPhotoItem` and `api.MapPhotosResponse` available from `common.proto` with unchanged fields; `web.proto` still imports `common.proto`.

- [ ] **Step 1: Add the Map messages to `server/crates/libs/common_types/proto/common.proto`** (after `SimpleTimelineItem`):

```proto
// --- Map ---
message MapPhotoItem {
  double latitude = 1;
  double longitude = 2;
  SimpleTimelineItem item = 3;
}

message MapPhotosResponse {
  repeated MapPhotoItem items = 1;
}
```

- [ ] **Step 2: Remove the same two messages from `server/crates/libs/common_types/proto/web.proto`** (the `// --- Map specific ---` block, lines 36–45). Keep `import "common.proto";`.

- [ ] **Step 3: Sync the copies.** Apply the identical additions/removals to `web/src/proto/common.proto` and `web/src/proto/web.proto`, and copy the server `common.proto` to `android/app/src/main/proto/common.proto` so all three `common.proto` files are byte-identical.

- [ ] **Step 4: Verify sync and Rust proto compile**

Run from repo root:
```powershell
git diff --no-index -- web/src/proto/common.proto server/crates/libs/common_types/proto/common.proto
git diff --no-index -- android/app/src/main/proto/common.proto server/crates/libs/common_types/proto/common.proto
git diff --no-index -- web/src/proto/web.proto server/crates/libs/common_types/proto/web.proto
```
Expected: no output for all three.

Run from `server/`:
```powershell
cargo check -p common_types
```
Expected: succeeds.

- [ ] **Step 5: Commit**

```powershell
git add server/crates/libs/common_types/proto/common.proto server/crates/libs/common_types/proto/web.proto web/src/proto/common.proto web/src/proto/web.proto android/app/src/main/proto/common.proto
git commit -m "refactor: move map protos into common.proto"
```

---

### Task 2: Backend GPS write path — spawn_blocking, up-front validation, batched ExifTool

**Files:**
- Modify: `server/crates/libs/common_services/src/utils.rs`
- Modify: `server/crates/libs/common_services/src/api/photos/service.rs`
- Test: `server/crates/libs/common_services/src/utils.rs` (`#[cfg(test)] mod tests`)
- Test: `server/crates/libs/common_services/src/api/photos/service.rs` (new `#[cfg(test)] mod tests`)
- Test: `server/crates/test_integration/src/tests/test_photos.rs`
- Modify: `server/crates/test_integration/src/lib.rs` (register the new integration test)

**Interfaces:**
- Consumes: `exiftool::ExifTool::execute_raw(&[&str])`, `tokio::task::spawn_blocking`, `UpdateField<GpsEdit>`, `existing_item.is_video` from `MediaItemStore::find_by_id`.
- Produces:
  - `pub fn write_media_gps(file_path: &Path, latitude: f64, longitude: f64, is_video: bool) -> color_eyre::Result<()>`
  - `pub fn remove_media_gps(file_path: &Path, is_video: bool) -> color_eyre::Result<()>`
  - `fn validate_gps(gps: &UpdateField<GpsEdit>) -> Result<(), AppError>`
  - `async fn apply_gps_write(file_path: &Path, gps: &UpdateField<GpsEdit>, is_video: bool) -> Result<(), AppError>`

- [ ] **Step 1: Update `utils.rs` GPS helpers**

`write_media_gps`: remove `read_tag("MIMEType")`; branch on `is_video`; build one `Vec<&str>` starting `["-P", "-n", "-overwrite_original"]`, push the tag arguments, push the path, and call `et.execute_raw(&args)?` once:
- video: `-Keys:GPSCoordinates={latitude:+.6}{longitude:+.6}/`
- photo: `-all:GPSLatitude={latitude}`, `-all:GPSLatitudeRef={N|S}`, `-all:GPSLongitude={longitude}`, `-all:GPSLongitudeRef={E|W}`

`remove_media_gps`: remove the `MIMEType` probe; branch on `is_video`; build one `Vec<&str>` starting `["-P", "-overwrite_original"]`, push clearing args, push the path, call `et.execute_raw(&args)?`:
- video: `-all:GPSCoordinates=`
- photo: `-all:GPSLatitude=`, `-all:GPSLatitudeRef=`, `-all:GPSLongitude=`, `-all:GPSLongitudeRef=`, `-all:GPSAltitude=`, `-all:GPSAltitudeRef=`, `-all:GPSDateStamp=`, `-all:GPSTimeStamp=`, `-all:GPSProcessingMethod=`, `-all:GPSAreaInformation=`, `-all:GPSDOP=`

- [ ] **Step 2: Update existing `utils.rs` tests**

Pass `is_video` explicitly (`name.ends_with(".mp4")` or pairs) in `write_media_gps_updates_photo_and_video`, `remove_media_gps_clears_photo_and_video`, and `metadata_writes_preserve_file_modify_date`. In `remove_media_gps_clears_photo_and_video`, before `remove_media_gps` write representative auxiliary tags (`all:GPSAltitude` and `all:GPSDateStamp` via `et.write_tag(..., &["-P", "-n", "-overwrite_original"])`) and assert they are unreadable after removal.

- [ ] **Step 3: Update `service.rs`**

- Add `validate_gps(gps: &UpdateField<GpsEdit>) -> Result<(), AppError>`: for `UpdateField::Value`, reject latitude outside `(-90.0..=90.0)` or longitude outside `(-180.0..=180.0)` with the existing `"Invalid coordinates: {}, {}"` `AppError::BadRequest`; accept `Ignore`/`SetNull`. Range checks reject `NaN` and `±inf`.
- Call `validate_gps(gps)?;` in `update_media_item` after parsing `taken_at_local` and before the stage-1 orientation block (`if let Some(new_orientation) = orientation`). Remove the now-duplicated coordinate check from `apply_gps_write`.
- Make `apply_gps_write` `async` and move `write_media_gps`/`remove_media_gps` into `task::spawn_blocking`:
  - extract optional `(latitude, longitude)` from `gps` (`Ignore` returns `Ok(())`), clone `file_path`, pass `is_video`;
  - map join errors with `AppError::Internal(eyre!("Failed to spawn blocking task: {e}"))` and write errors with `AppError::Internal(eyre!("Failed to write GPS tags: {e}"))`, matching `apply_datetime_write`.
- At the stage-2 call site use `apply_gps_write(&file_path, gps, existing_item.is_video).await?;`.

- [ ] **Step 4: Add unit tests**

In `service.rs` tests:
- `validate_gps_accepts_ignore_set_null_and_bounds`: accepts `Ignore`, `SetNull`, and boundary values `(±90, ±180)` / `(0, 0)`.
- `validate_gps_rejects_out_of_range_and_non_finite`: rejects `(90.1, 0)`, `(0, 180.1)`, `(f64::NAN, 0)`, `(0, f64::INFINITY)` with `AppError::BadRequest`.

In `test_photos.rs`, add `test_update_gps_rejects_before_orientation` and register it in `lib.rs` (import + `execute_suite!` after `test_update_video_datetime_edits_exif`):
- login; find fixture `PXL_20250916_155329360.jpg` (skip if absent);
- snapshot `std::fs::read` of `media_root.join(relative_path)` and the current `item.id`;
- `PUT /api/photos/{id}/item` with `{"orientation": 6, "gps": {"latitude": 91.0, "longitude": 0.0}}`;
- assert `400`, `GET /api/photos/{id}/item` still `200` (ID unchanged), and file bytes unchanged.

- [ ] **Step 5: Run targeted tests**

From `server/` (export `ORT_DYLIB_PATH` as in `server/justfile`; `just` recipes do this automatically):
```powershell
cargo test -p common_services --lib --features load-dynamic utils::tests
cargo test -p common_services --lib --features load-dynamic api::photos::service::tests
```
Expected: PASS.

- [ ] **Step 6: Commit**

```powershell
git add server/crates/libs/common_services/src/utils.rs server/crates/libs/common_services/src/api/photos/service.rs server/crates/test_integration/src/tests/test_photos.rs server/crates/test_integration/src/lib.rs
git commit -m "fix: move GPS exiftool writes off Tokio workers and validate up front"
```

---

### Task 3: Regenerate web TypeScript protos and update Map imports

**Files:**
- Regenerate: `web/src/scripts/types/generated/common.ts`, `web/src/scripts/types/generated/web.ts`
- Modify: `web/src/scripts/services/mediaItemService.ts`
- Modify: `web/src/scripts/mapUtils/mapUtils.ts`
- Modify: `web/src/vues/views/main/MapView.vue`
- Modify: `web/src/vues/components/map/map-view/MapContainer.vue`
- Modify: `web/src/vues/components/map/map-view/MapDotsLayer.vue`
- Modify: `web/src/vues/components/map/map-view/MapHeatmapLayer.vue`
- Modify: `web/src/vues/components/map/map-view/MapMarkersLayer.vue`

**Interfaces:**
- Consumes: `server`/`web` proto files from Task 1.
- Produces: `MapPhotoItem` and `MapPhotosResponse` generated in `@/scripts/types/generated/common.ts`; removed from `generated/web.ts`.

- [ ] **Step 1: Regenerate**

From `web/`:
```powershell
npm run proto:gen
```
Expected: `common.ts` gains `MapPhotoItem`/`MapPhotosResponse`; `web.ts` no longer declares them.

- [ ] **Step 2: Update imports**

- `mediaItemService.ts`: value import `MapPhotosResponse` from `@/scripts/types/generated/common.ts` (needed for `.decode`).
- `MapView.vue`, `MapContainer.vue`, `MapDotsLayer.vue`, `MapHeatmapLayer.vue`, `MapMarkersLayer.vue`: change `MapPhotosResponse` type import to `common.ts`.
- `mapUtils.ts`: `MapPhotoItem` and `MapPhotosResponse` via `import type ... from '@/scripts/types/generated/common.ts'` (merge with existing `SimpleTimelineItem` import if convenient).

- [ ] **Step 3: Verify no stale imports and type-check**

From repo root:
```powershell
rg "types/generated/web\.ts" web/src -g "*.ts" -g "*.vue"
```
Expected: no remaining `MapPhotoItem`/`MapPhotosResponse` imports from `generated/web.ts`.

From `web/`:
```powershell
npm run lint:type-check
```
Expected: succeeds.

- [ ] **Step 4: Commit**

```powershell
git add web/src/proto web/src/scripts/types/generated web/src/scripts/services/mediaItemService.ts web/src/scripts/mapUtils/mapUtils.ts web/src/vues/views/main/MapView.vue web/src/vues/components/map/map-view/MapContainer.vue web/src/vues/components/map/map-view/MapDotsLayer.vue web/src/vues/components/map/map-view/MapHeatmapLayer.vue web/src/vues/components/map/map-view/MapMarkersLayer.vue
git commit -m "refactor: import map protos from generated common.ts"
```

---

### Task 4: Record fresh web perf result (required by perf gate)

**Files:**
- Create: `web/tests/perf/results/YYYY-MM-DD_mobile-app_<HEAD-short-sha>.json`

**Interfaces:**
- Consumes: built web app; local backend at `http://127.0.0.1:5272` with dev login (`ruurd@example.com` / `kibbeling`).
- Produces: committed perf result JSON matching the repo filename/schema expected by `web/tests/perf/check-perf-regression.mjs`.

- [ ] **Step 1: Start prerequisites**

From `server/`, ensure Postgres is running and start the backend if not already running:
```powershell
cargo run --release -p photos_app
```
From `web/`, build and serve preview:
```powershell
npm run build-only
npm run preview
```

- [ ] **Step 2: Run the perf suite**

From `web/` in another terminal:
```powershell
npm run perf
```
Expected: new `web/tests/perf/results/<date>_mobile-app_<sha>.json` written; script exits successfully. (Headed Chrome is the documented default; do not use `PERF_HEADLESS=1` for the committed baseline.)

- [ ] **Step 3: Stop servers** (backend `photos_app`, preview). Confirm no `photos_app` process remains, since it locks `target/release/photos_app.exe`.

- [ ] **Step 4: Verify and commit**

From repo root:
```powershell
git status --short web/tests/perf/results
```
Expected: exactly one new result JSON.

```powershell
git add web/tests/perf/results/<new-file>.json
git commit -m "chore: record web perf result for map proto move"
```

---

### Task 5: Full verification gates

**Files:**
- None expected; fix only failures uncovered.

- [ ] **Step 1: Server gates**

From `server/`:
```powershell
cargo fmt --all -- --check
cargo clippy --all-features
just test
```
Expected: all pass. If `just test` rewrites tracked `crates/test_integration/assets/static-cache/tag-vocab/*.bin`, restore only those files (`git checkout -- crates/test_integration/assets/static-cache/tag-vocab/`) unless the model actually changed.

- [ ] **Step 2: Web gates**

From `web/`:
```powershell
npm run lint
npm run build
git status --short
```
Expected: both succeed; only intended files changed.

- [ ] **Step 3: Verify `/api/photos/geo` compression once (no middleware change)**

With backend running on `127.0.0.1:5272`:
```powershell
curl -c cookies.txt -H "Content-Type: application/json" -d '{"email":"ruurd@example.com","password":"kibbeling"}' http://127.0.0.1:5272/api/auth/login
curl -b cookies.txt -H "Accept-Encoding: gzip" -s -D - -o /dev/null http://127.0.0.1:5272/api/photos/geo
```
Expected: response headers include `content-encoding: gzip` (or equivalent compression) when payload is large enough; no code change required. Remove `cookies.txt` and stop the backend afterward.

- [ ] **Step 4: Final diff check**

`git status` / `git diff --stat` shows only 10A changes (proto copies, web generated/imports/perf result, server GPS path/tests).
