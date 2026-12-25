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

- Rust stable with Rust 2024 edition support.
- `sqlx-cli` for local development. SQLx checks query macros against your database schema at compile time, so run
  migrations before building the backend.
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

### Windows (PowerShell)

Install Rust, NASM, FFmpeg, Protobuf, and `sqlx-cli`:

```powershell
winget install -e --id Rustlang.Rustup
winget install -e --id NASM.NASM
winget install -e --id Gyan.FFmpeg.Shared
winget install protobuf
cargo install sqlx-cli
```

Install Visual Studio Build Tools with the **Desktop development with C++** workload for the MSVC compiler and
linker. Download the 64-bit Windows executable from [ExifTool's installation page](https://exiftool.org/install.html),
extract it, rename `exiftool(-k).exe` to `exiftool.exe`, and put both `exiftool.exe` and its `exiftool_files` folder
in a directory on `PATH`.

Install `libheif` through vcpkg:

```powershell
New-Item -ItemType Directory -Force C:\src | Out-Null
Set-Location C:\src
git clone https://github.com/microsoft/vcpkg.git
Set-Location C:\src\vcpkg
.\bootstrap-vcpkg.bat
[Environment]::SetEnvironmentVariable('VCPKG_ROOT', 'C:\src\vcpkg', 'User')
$env:VCPKG_ROOT = 'C:\src\vcpkg'
& "$env:VCPKG_ROOT\vcpkg.exe" install libheif:x64-windows-static
```

Use the `x64-windows-static` triplet, not `x64-windows-static-md`: the checked-in `.cargo/config.toml` enables
`+crt-static`, so the `vcpkg` crate looks for libraries built with the static CRT.

Download the Windows x64 ONNX Runtime package from the [ONNX Runtime releases](https://github.com/microsoft/onnxruntime/releases),
extract it, and set its DLL path (adjust the folder if you installed it elsewhere):

```powershell
$env:ORT_DYLIB_PATH = 'C:/Apps/onnxruntime/lib/onnxruntime.dll'
[Environment]::SetEnvironmentVariable('ORT_DYLIB_PATH', $env:ORT_DYLIB_PATH, 'User')
```

### Linux (Ubuntu/Debian)

Install the compiler tools and runtime utilities, then Rust and SQLx CLI:

```bash
sudo apt-get update
sudo apt-get install -y build-essential pkg-config cmake clang libssl-dev libfontconfig1-dev curl \
  protobuf-compiler nasm ffmpeg libimage-exiftool-perl libde265-dev libx265-dev libaom-dev libwebp-dev
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh
source "$HOME/.cargo/env"
rustup default stable
cargo install sqlx-cli
```

The system `libheif` package can be older than this project needs. Build the same `libheif` version used by the
Dockerfile (1.23.1) from source:

```bash
curl -fL https://github.com/strukturag/libheif/releases/download/v1.23.1/libheif-1.23.1.tar.gz | tar xz
cd libheif-1.23.1
mkdir build && cd build
cmake .. -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_LIBDIR=lib -DWITH_EXAMPLES=OFF \
  -DWITH_RAV1E=OFF -DWITH_SVT_AV1=OFF
cmake --build . --parallel
sudo cmake --install .
sudo ldconfig
cd ../..
```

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

2. Start a local PostgreSQL + pgvector database. On Windows, the helper script uses Podman:

   ```powershell
   ./scripts/start_postgres.ps1
   ```

   On Linux, start the same development database with Docker or Podman:

   ```bash
   docker run -d --name photos-db-dev \
     -e POSTGRES_DB=photos -e POSTGRES_USER=photos_user -e POSTGRES_PASSWORD=dev-password \
     -p 5432:5432 -v photos_pgdata_dev:/var/lib/postgresql \
     docker.io/pgvector/pgvector:pg18
   ```

3. Before compiling, apply the migrations from this directory. The SQLx query macros need the migrated schema at
   compile time.

   ```bash
   sqlx migrate run
   ```

4. Run the backend:

   ```powershell
   # Windows only: set this to the installed onnxruntime.dll path if it differs from justfile's default.
   $env:ORT_DYLIB_PATH = "C:/Apps/onnxruntime/lib/onnxruntime.dll"
   cargo run --profile release --bin photos_app --features load-dynamic
   ```

   On Linux, run `cargo run --release --bin photos_app` unless your environment is configured to use dynamic ONNX
   Runtime loading. The first model use downloads models into `<app_data>/cache/huggingface`. About 2.5 GB.

The API listens on port `5272` by default. Check `http://127.0.0.1:5272/api/health`.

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
