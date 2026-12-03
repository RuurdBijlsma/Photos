# Ruurd Photos backend

This directory contains the Rust workspace for the Ruurd Photos backend. It serves the web API and processes the
background jobs used for media ingestion, thumbnails, and visual analysis.

## Runtime options

For a normal self-hosted installation, run the **`photos_app` binary**. It starts the HTTP API, the scheduled task
runner, and the worker scaler in one process. The scaler starts and stops in-process worker tasks according to queued
work, configured worker profiles, and available system memory.

The workspace also has standalone `api`, `worker_scaler`, and `worker` binaries for deployments that need separate
processes. For example, an external orchestrator such as Kubernetes can run the API with its scaler disabled and
scale one or more standalone worker replicas against the same database and media storage:

```bash
# API and scheduled tasks; let the orchestrator own worker replica count
photos_app --no-scaler

# One queue-consuming worker (run as multiple replicas if needed)
worker
```

The worker binary accepts `--exclude <job_type>` to omit selected job types. For example to exclude machine-learning
type jobs from a worker. Or heavy thumbnail (ffmpeg / ravif) jobs. See `--help` on each binary for its options.

## Requirements

- Rust.
- PostgreSQL 18+ with the `pgvector` extension.
- Media tools and libraries
  - `exiftool`
  - `ffmpeg`
  - `protoc`
  - `nasm`
  - `libheif`
- ONNX Runtime when using the `load-dynamic` feature. Windows runs in this repository use this feature and need
  `ORT_DYLIB_PATH` set to the ONNX Runtime library file. Linux builds can use the default linked runtime.
- Node.js 20.19+ or 22.12+ and npm to run the web client in `../web`.

## Local backend setup

Run backend commands from this directory. The settings file and migrations are found relative to the working
directory.

1. Copy the example environment file and set a private JWT secret:

   ```powershell
   Copy-Item example.env .env
   ```

   The example `DATABASE_URL` matches the local development database script. Set `DATABASE_URL` to your own
   PostgreSQL connection string if needed. The checked-in `config/settings.yaml` contains local media and app-data
   paths; override them for your machine with `RP__INGEST__MEDIA_FOLDER` and `RP__INGEST__APP_DATA_FOLDER` in `.env`.
   The app-data folder stores thumbnails, logs, caches, and downloaded ML models.

2. Start a local PostgreSQL + pgvector database (for example with Podman):

   ```powershell
   ./scripts/start_postgres.ps1
   ```

   The app attempts to apply pending migrations during startup. To run migrations manually, install `sqlx-cli` and
   run `sqlx migrate run` from this directory.

3. Run the backend:

   ```powershell
   # Windows only: set this to the installed onnxruntime.dll path if it differs from justfile's default.
   $env:ORT_DYLIB_PATH = "C:/Apps/onnxruntime/lib/onnxruntime.dll"
   cargo run --profile release --bin photos_app --features load-dynamic
   ```

   On Linux, run `cargo run --release --bin photos_app` unless your environment is configured to use dynamic ONNX
   Runtime loading. The first model use downloads models into `<app_data>/cache/huggingface`. About 2.5 GB.

The API listens on port `5272` by default. Check `http://127.0.0.1:5272/api/health`; API docs are served at
`http://127.0.0.1:5272/docs`.

## Run the web client

The Vue client is in the repository's `web/` directory:

```powershell
cd ../web
npm ci
npm run dev
```

Vite serves the client at `http://localhost:5173`.

## Build and checks

From this directory:

```powershell
cargo build --release --bin photos_app --features load-dynamic
cargo fmt --all -- --check
cargo clippy --all-features
```

For Linux builds that use the default linked ONNX Runtime, omit `--features load-dynamic` from the build command.

The end-to-end integration suite requires local PostgreSQL, media tools, and model downloads. It creates and drops a
database named `test_db`.

```powershell
cargo test -p test_integration -- --nocapture
```

For the full local test run with dynamic ONNX Runtime loading, use `just test` after setting `ORT_DYLIB_PATH`.

## Container build

The repository root's `compose.yml` builds the backend image from this directory. The Docker image runs the
`photos_app` binary as its single backend process; use compose for container-specific development and testing.
