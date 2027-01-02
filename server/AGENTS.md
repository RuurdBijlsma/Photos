# AGENTS.md — server

Rust backend workspace: axum HTTP API, job queue + workers, ONNX visual analysis. The root `../AGENTS.md` covers the
repo layout and the cross-cutting rules (protobuf sync, the API-endpoint recipe, the mobile-upload contract, Docker &
monitoring). Prerequisites and native-library install steps (exiftool, ffmpeg, libheif, ONNX Runtime, Windows/Linux)
live in `README.md` — this file carries the agent workflow: crates, job queue, SQLx, testing, gotchas.

There is effectively one developer (Ruurd), so a few tracked files deliberately contain this machine's paths: the
`ORT_DYLIB_PATH` and `DATABASE_URL` exports in `justfile` and `scripts/all.ps1`, and the media/app-data folders in
`config/settings.yaml`. Don't portabilize or "clean up" those — if your setup differs, override with env vars
(`ORT_DYLIB_PATH`, `DATABASE_URL`, `RP__INGEST__MEDIA_FOLDER`, `RP__INGEST__APP_DATA_FOLDER`).

## Crates

Workspace members live under `crates/`:

- `crates/apps/photos_app` — the binary used by Docker and the integration tests: runs API + worker scaler in one
  process (toggle with `--no-api`, `--no-scaler`, `--no-scheduler`).
- `crates/apps/api` — axum HTTP API. Routers/handlers in `src/routes/<domain>/`, wiring in `src/routes/mod.rs`.
- `crates/apps/worker` — job executor. Dispatch table: `src/handlers/mod.rs` (`JobType` → handler module).
- `crates/apps/worker_scaler` — spawns/retires worker processes from queued job demand and system memory
  (`config/settings.yaml` → `scaler.profiles`). Profiles are the concurrency and routing control: `max_workers` caps
  each job type (e.g. ffmpeg-heavy thumbnail work), `excluded_jobs` routes demand to the right pool, and `priority`
  picks which profile spawns first. Effective caps can differ from the yaml: `RP__SCALER__*` env overrides win
  (`.env` and `example.env` ship different values). They are not model memory management — models are shared through
  `ModelProvider` and idle-unloaded by the scaler tick.
- `crates/libs/common_services` — business logic (`src/api/<domain>/service.rs` + `interfaces.rs`), DB tables/stores,
  job queue, `AppError`.
- `crates/libs/app_state` — settings/constants loading (`config/settings.yaml`, `RP__*` env overrides).
- `crates/libs/common_types` — shared types and protobuf codegen (`proto/*.proto` compiled by `build.rs` via prost).
- `crates/libs/model_provider`, `crates/libs/ml_analysis` — lazy ONNX model loading and visual analysis (CLIP
  embeddings, faces, objects, colors).
- `crates/libs/generate_thumbnails` — AVIF thumbnails, video transcodes, panoramas.
- `crates/libs/tasks` — scheduled task runner.
- `crates/test_integration` — end-to-end API/ingest suite.

## Supporting crates

The heavy media and ML work lives in separate crates, checked out beside this repo (`../media_analyzer_rs`,
`../open-clip-rs`, `../face_id-rs`, …) and consumed here as published crates.io versions — no supporting crate is a
`path` or `git` dependency (workspace members do use `path` deps among themselves). Fix or extend the behavior there,
bump the version here, and keep the `crates/libs` wrappers thin.

- `media_analyzer` — metadata/EXIF extraction, resolved timestamps and timezones, offline geolocation, historical
  weather and sun times; shells out to the `exiftool` binary. Used by `common_services` (ingest, `media_item` tables),
  `worker` (ingest/takeout handlers), `worker_scaler`, `test_integration`.
- `exiftool` — ExifTool wrapper for writing tags; orientation and datetime are written through it in
  `common_services/src/utils.rs` and `generate_thumbnails/src/motion_photo.rs`.
- `meteostat` — historic weather from weather stations. Not a direct dependency: `media_analyzer` uses it and the
  result lands in the `weather` table.
- `open_clip_inference` — CLIP image/text embeddings on ONNX Runtime; drives search and photo clustering. Used by
  `model_provider` (lazy model loading), `ml_analysis`, `common_services` (search), `api`, `worker`.
- `face_id` — face detection (boxes, landmarks) plus face embeddings. Used by `ml_analysis`, `common_types` (shared
  types), `common_services` (faces table), `worker` (`cluster_faces`).
- `object_detector` — YOLOE-26-seg detection: a tag, pixel mask and box per object, 4000+ object vocabulary. Used by
  `ml_analysis`, `common_types`, `common_services` (objects table).
- `material-color-utils` — Material You color: prominent colors from an image and theme palettes generated from a seed
  color. Used by `ml_analysis` (`color_data.rs`), `app_state` (theme `variant` setting), `common_services`/`api`
  (theme routes).
- `panorama-tiler` — turns equirectangular/cylindrical panoramas into multi-resolution cubemap tiles
  (`generate_thumbnails/src/pano.rs`).

## Job queue and ingest stages

The queue's source of truth is `common_services/src/database/tables/jobs.rs` for `JobType`,
`JobScope`, phase, and priority; `worker/src/jobs/management.rs` for claiming and lifecycle
handling; and `job_queue.rs` for enqueue helpers. Dispatch from job type to
handler is in `worker/src/handlers/mod.rs`.

Historical per-job durations from a 2026-11-02 repro are in `../docs/worker-job-durations.md` — a scale reference
from one machine, not limits.

### Reading queue order and status

- A **path-scoped** job has a `relative_path`. Metadata, thumbnail, analysis, and removal jobs are path-scoped.
  Their phases are ordered for the same path, so metadata is eligible before thumbnails, and thumbnails before
  analysis.
- A **global** job has no `relative_path`. It is phase-gated against all active jobs. A global job at phase 45 waits
  while a lower-phase active job exists, even if that job belongs to another user.
- A path job is also gated by the minimum active global phase. A global job can therefore temporarily hold later
  per-file stages while it runs.
- `phase` is an eligibility barrier; lower numbers run first. `priority` breaks ties among eligible jobs; lower
  priority numbers are selected first. Jobs in the same phase can run concurrently.
- For phase limits, the worker considers running jobs and queued jobs whose `scheduled_at` is due. A queued job
  scheduled for a future retry does not hold the phase barrier.
- Queue eligibility is implemented in two places: `worker/src/jobs/management.rs::claim_next_job`
  claims a job, while `worker_scaler/src/demand.rs::get_demand` counts jobs the scaler considers
  available. Both queries duplicate the active-job set and the global/path phase checks. Keep those predicates in sync
  when changing queue eligibility.
- `DependencyReschedule` puts a job back in `queued` with exponential backoff (capped at two hours). It is cancelled
  after 20 dependency attempts. Use it for prerequisites that can eventually finish, not as a permanent wait state.

Job type values are PostgreSQL enum values: add them to `JobType` and add a new migration under `server/migrations`.

### Per-item ingest meaning

`enqueue_full_ingest` and `bulk_enqueue_full_ingest` enqueue metadata, thumbnail, and analysis jobs for each file.
These jobs may all be present in the queue at once; phase and path rules enforce their order. They form the stages
of one file's ingest pipeline.

- **`IngestMetadata` (phase 20)** stores the media row and extracted metadata, and links album IDs from the job
  payload. Once metadata jobs finish across the library, users can browse the timeline and albums, Explore, Map, and
  view, download, and share items. This supports roughly 90% of normal browsing use.
- **`IngestThumbnails` (phase 30)** creates pre-generated thumbnails and related assets, then updates thumbnail
  status. The UI can render a requested thumbnail on demand while its pre-generated version is being prepared.
- **`IngestAnalysis` (phase 40)** stores embeddings and model-derived results. As analysis completes, embeddings
  support semantic search, clustering, and Find Similar; face detections feed `ClusterFaces`; object tags support search
  suggestions and cluster naming.

`IngestMetadata` completion registers the item and makes it available in the UI. Once metadata has completed for a
batch, its items are ready for browsing while thumbnail generation and visual analysis continue in the background.

A terminal `IngestMetadata` failure (a corrupt file) records the path in `failed_ingest` and cancels that file's
thumbnail and analysis jobs; scans skip those paths, and `IngestAnalysis` returns `Cancelled` when no metadata job is
queued or running. A later successful ingest or removal deletes the row.

The Android app's upload-confirmation contract built on `IngestMetadata` is documented in the root `../AGENTS.md`.

## Caching

Content-hash caches under `<app_data>/cache/`, gated by `ingest.enable_cache`; helpers in
`crates/apps/worker/src/handlers/common/cache/`:

- `cache/ingest/<hash>.json` (metadata), `cache/analysis/<hash>.json` (embeddings/faces/objects), and
  `cache/thumbnails/<hash>/` (pre-generated thumbs/pano, hard-linked). Re-ingesting the same content — the
  cross-device dedupe case — skips exiftool, inference, and re-encoding. Each is version-gated: bump the version
  constant when extraction or model output changes, or stale results get served. There is no GC; entries live until
  a version bump or manual deletion.
- `cache/on-demand-thumbnails/` — thumbnails rendered on request before the pre-generated one exists; no eviction.
- The Hugging Face model cache and the tracked tag-vocab cache are covered in Gotchas; neither expires on its own.

In memory: `common_services/src/database/stores/cached_store.rs` (rel-path/user-folder/album-access lookups — call
its `invalidate_*` helpers when mutations change those rows), two-tier search-embedding caches backed by the
`text_embedding_cache` / `vision_embedding_cache` DB tables, and `ModelSlot` model residency (idle-unloaded from the
scaler tick). Album JSON backups under `cache_root/albums/` are durable storage that happens to live in the cache
folder, not a cache.

## Build and run

Run all backend commands from `server/` — `config/settings.yaml` and `migrations/` are resolved from the CWD.
First-time setup (`.env`, Postgres, migrations) is in `README.md`. Override any setting with `RP__SECTION__KEY` env
vars (`__` = nesting), e.g. `RP__SCALER__PROFILES__LIGHT__MAX_WORKERS=5`; Docker uses this to point media/app data at
`/media` and `/app_data`.

GENERALLY when running, use release profile, otherwise crates like `image` slow down and tests/running takes minutes
instead of seconds. Also using release profile will take advantage of incremental compilation, since I do all
runs/builds with release.

Always stop a server as soon as it is no longer needed. One started from OpenCode cannot be stopped from the UI, and a
running `photos_app` locks `target/release/photos_app.exe`, so cargo cannot relink it.

```powershell
cargo run -p photos_app                       # full stack in one process
cargo run -p api -- --no-scheduler            # API only
cargo run -p worker -- --exclude <job_type>   # worker only
cargo build --release -p photos_app           # release binary
just setup | just run api | just check        # justfile shortcuts (see justfile)
```

## Testing

Only tests that really matter are the integration tests.

```powershell
# Fast loop, no database or models needed:
cargo fmt --all -- --check
cargo clippy --all-features

# End-to-end suite: creates and drops database "test_db", starts photos_app in-process,
# copies crates/test_integration/assets/media_dir, needs local Postgres, exiftool and model downloads.
cargo test -p test_integration -- --nocapture

# Local full run (release profile + dynamically loaded ONNX Runtime; CI runs no tests at all)
# Takes about 1 minute to complete (runtime). ML models are cached so no re-download required.
just test    # = cargo test --profile release --features load-dynamic -- --nocapture

# Benchmarks (need a populated local DB)
cargo bench --bench system_bench --features load-dynamic
cargo bench --bench timeline_benchmark --features load-dynamic
```

Don't pipe `just test` through `Select-Object -Last N` to inspect a failure: the failing assertion is truncated
away and the pipeline's exit code can mask the test's. Capture the whole run (`just test *> test-output.log`) and
search the file.

Without `DATABASE_URL`, `cargo build`/`clippy` resolve SQL through the committed `.sqlx` cache, so SQL that has no
cache entry fails to compile until you point `DATABASE_URL` at a migrated dev DB.

## Linting and formatting

Run linting whenever you want. Never revert auto formatting changes.

```powershell
just fmt     # cargo fmt --all
just clippy  # --all-features --tests --benches, clippy::pedantic + nursery denied
```

`./scripts/all.ps1` is not a plain lint: it ends with `cargo sqlx prepare` (see the SQLx rule below) and also runs
`cargo doc`. Only run it when you want those side effects.

## Code style

- **Rust**: `rustfmt` with `max_width = 100` (`.rustfmt.toml`). Clippy `pedantic` + `nursery` are errors. Every
  production crate has `#![deny(clippy::unwrap_used)]` — return `Result`/`Option` and use `?`; each crate's `lib.rs`
  lists deliberate allow-lists (e.g. `large_futures`, lossy casts), but only for lints that are reasonable to ignore
  crate-wide. Avoid panics, but in tests, or some exception cases, we can use `expect("..")`. Never `unwrap()`.
- **API layering**: keep `crates/apps/api/src/routes/**` handlers thin; put logic and request/response DTOs in
  `common_services/src/api/<domain>/`, and SQL in `common_services/src/database/{tables,stores}`. HTTP failures go
  through `AppError`.
- **SQLx**: queries are compile-time checked. Before creating a merge request, regenerate the offline cache against a
  live DB (`./scripts/update_sqlx.ps1`, i.e. `cargo sqlx prepare --workspace`) and commit `.sqlx/`; CI builds
  with `SQLX_OFFLINE=true`. Otherwise the CI can't pass. It's not needed to `update_sqlx` more often than that, it'll
  just waste time to run it for every change/commit. As an AI, generally, you never run this, unless explicitly asked,
  or when asked to prepare for a MR.

## Adding features

- **API endpoint**: the end-to-end recipe (server routes + web service/type) is in the root `../AGENTS.md`.
- **Job type**: add the variant to `common_services/src/database/tables/jobs.rs`, assign its scope, phase, and
  priority, add a handler module under `crates/apps/worker/src/handlers/`, and wire it in `handlers/mod.rs`. `JobType`
  is a PostgreSQL enum, so add a new migration under `migrations` with `ALTER TYPE job_type ADD VALUE ...`.
- **Setting**: add the field to `app_state` (`raw_settings.rs` + `settings.rs`) and to `config/settings.yaml`; expose
  it through the frontend settings/admin API if users should change it at runtime.

## Gotchas

- **Tokio runtime responsiveness**: `photos_app` runs the API, worker scaler, and worker tasks together.
  Synchronous CPU or blocking work called from an `async fn` still occupies a Tokio worker and can delay unrelated
  API requests; this includes synchronous methods in dependency crates. Move substantial work such as HDBSCAN,
  ONNX inference, and image decoding/processing to `tokio::task::spawn_blocking` or a dedicated bounded pool. Keep
  async database and network operations outside the blocking closure, audit every call site (including scheduled
  jobs), and bound concurrent CPU work when needed to avoid oversubscribing the machine.
- The dev DB backs `just`'s exported `DATABASE_URL`; after a migration or a new query, a stale schema means the crate
  won't compile (see **SQLx** under Code style). There is never data worth keeping in the
  dev DB; recreate it freely: `./scripts/recreate_db.ps1` drops it, migrates and re-seeds the dev user.
  `./scripts/disconnect_postgres.ps1` clears blocking connections.
- The integration suite is destructive to the `test_db` database and slow on first run (model downloads).
- `--features load-dynamic` requires `ORT_DYLIB_PATH` pointing at `onnxruntime`; the default build links it statically.
- On Windows, `load-dynamic` is required. Default bundled onnxruntime is not recent enough.
- A dependency that links ONNX Runtime must have `load-dynamic` forwarded through its wrapper crate and every app that
  pulls it in (`ml_analysis`, `model_provider`, `common_types`, `common_services`, `tasks`, `api`, `worker`,
  `photos_app`); `just check` runs clippy with `--all-features`, so a missing forward fails linting, not only tests.
- In Docker the backend runs only `photos_app`; do not start `api`/`worker` as separate containers.
- There is no file watcher: files added or deleted on disk outside the app are picked up by the daily `Scan` job or a
  manual scan, not immediately.
- Thumbnails and the Hugging Face cache live under `app_data/` (gitignored). The API serves them at `/thumbnails` and
  `/hosted` when `api.serve_static_assets` is true; nginx does it in compose.
- ML models download into `<app_data>/cache/huggingface` on first use. When running the backend manually, point
  `RP__INGEST__APP_DATA_FOLDER` at the existing app-data folder (or copy its Hugging Face cache) rather than a fresh
  temp folder, otherwise startup blocks for minutes downloading multi-GB models.
- Manual API poking: Bruno collection in `bruno/ruurd_photos`. The first `POST /api/auth/register` on an empty
  DB needs no invite and creates the admin user; every later registration needs an invite token. After
  `recreate_db.ps1` a dev user already exists (`common_types::dev_constants` — `ruurd@example.com` / `kibbeling`), so
  `POST /api/auth/login` is the quick path; it sets the auth cookies. `/api/health` is public.
- Supporting crates are pulled from crates.io by version. To try an unpublished change, publish and bump the version
  here (each version is repeated across several `apps/*` and `libs/*` manifests, so update all of them), or add a
  temporary `[patch.crates-io]` entry in `Cargo.toml` — remove it (and the `Cargo.lock` churn) before the MR.
- Location/orientation edits are file writes, not DB writes: they go through `common_services/src/utils.rs`
  (`write_media_gps`, `remove_media_gps`, `write_exif_orientation`) and exiftool, then `reprocess_media_item`.
- If there's a backend process running that you didn't start, feel free to end it if you need to try changes. The
  host has no `psql`; query the dev database with `podman exec photos-db-dev psql -U photos_user -d photos -c "…"`.
- `just test` rewrites the tracked model cache `crates/test_integration/assets/static-cache/tag-vocab/*.bin`, so it
  shows up as a modified binary after every suite run. Drop it from the diff (`git checkout -- <file>`) unless the
  model actually changed.