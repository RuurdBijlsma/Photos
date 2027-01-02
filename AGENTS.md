# AGENTS.md

Self-hosted Google Photos alternative ("Ruurd Photos"): a Rust backend (axum, sqlx/Postgres + pgvector, ONNX models),
a Vue 3 + Vuetify web client, and a native Android app (Kotlin, Jetpack Compose). This file covers the repo layout
and the rules that span multiple stacks; stack-specific guidance lives in the per-directory AGENTS.md files below.

## Per-directory agent guides

Nested AGENTS.md files load automatically when working in that directory; read the relevant one before changing code
there:

- [server/AGENTS.md](server/AGENTS.md) — Rust workspace: crates, job queue and ingest pipeline, SQLx workflow,
  testing, backend gotchas. Install/native-library steps live in `server/README.md`.
- [web/AGENTS.md](web/AGENTS.md) — Vue SPA: setup, lint, perf gate, browser testing, store conventions.
- [android/AGENTS.md](android/AGENTS.md) — Android app: Gradle quality checks, startup profiling, baseline profile,
  adb workflows.

## Repository layout

| Path                        | Contents                                                             |
|-----------------------------|----------------------------------------------------------------------|
| `server/`                   | Rust workspace (12 crates), migrations, settings, SQLx offline cache |
| `web/`                      | Vue 3 + TypeScript SPA (Vite, Pinia, Vuetify)                        |
| `android/`                  | Native Android app (Kotlin, Jetpack Compose)                         |
| `compose.yml`               | Podman/Docker stack for testing container-specific changes           |
| `cloud-compose/compose.yml` | Compose file attached to GitHub releases, used in production         |
| `cloud-compose/monitoring/` | Optional observability stack: Loki, Alloy config, Grafana dashboards |
| `.github/workflows/`        | Rust CI, Web CI, frontend perf gate, release images, GitHub Pages    |
| `scripts/`                  | Windows helpers (start Postgres, copy app data into a Podman volume) |

## Cross-cutting rules

### Protobuf schemas are copied between stacks — keep them in sync

Three schemas, copied into every stack that uses them. Keep the copies content-identical; line endings may differ
(`web/.gitattributes` forces LF under `web/`, the server/android copies are CRLF — don't churn the EOL diff):

- `common.proto` — shared types; copies in `server/crates/libs/common_types/proto/`, `web/src/proto/`, and
  `android/app/src/main/proto/`.
- `web.proto` — web API messages; copies in `server/crates/libs/common_types/proto/` and `web/src/proto/`.
- `mobile.proto` — mobile API messages; copies in `server/crates/libs/common_types/proto/` and
  `android/app/src/main/proto/`.

The server compiles all of them via `common_types`' `build.rs` (protox + prost → `common_types::pb`). The web client
runs `npm run proto:gen` (ts-proto) and commits `web/src/scripts/types/generated/{common,web}.ts`. Android's protobuf
Gradle plugin generates at build time — nothing to commit there. When a schema changes, update every copy so they stay
identical, and never hand-edit generated code.

### Adding an API endpoint (spans server + web)

Router + handler in `server/crates/apps/api/src/routes/<domain>/`, logic in
`common_services/src/api/<domain>/`, a service function in `web/src/scripts/services/`, and a type in
`web/src/scripts/types/api/`. If the endpoint is hot (timeline, search, albums, people, camera, explore, storage),
consider the protobuf path (`Protobuf<T>` responses decoded with ts-proto in `web/src/scripts/services`).

### Mobile uploads are invisible until `IngestMetadata` commits

The Android app (`android/`) can only confirm an upload by calling `POST /api/upload/check-hashes`, which matches on
`media_item.hash`. That column is written by `IngestMetadata` (`hash_file` over the file in the media folder), so a
finished TUS upload is not visible to that endpoint yet: `HandleWebUpload` first moves the file in and enqueues that
file's ingest jobs, so metadata runs a few seconds later. There is no push channel and the client has
no periodic sync — it delta-syncs on launch, network regain, pull-to-refresh, status-pill tap, and after an upload
batch. Any "has the server got it yet" check therefore has to retry with backoff (see `UploadQueueRunner`'s ~30s
post-upload poll); a single sync right after the upload always misses. The same hash is the cross-device dedupe key, so
it also gates `PassTwoReconciler` merging a `LOCAL_ONLY` row into the server item.

## Docker, compose & monitoring

- Production deployment is not built here: the `compose-services` repo (`stacks/photos/compose.yml`) runs the published
  `ghcr.io/ruurdbijlsma/photos-server` and `photos-web` images and joins the external `proxy-net`. The root `compose.yml`
  builds from source and is used to test Podman/Docker-specific behavior; typical development runs the backend and web
  directly on the host.
- `docker compose up -d` needs `MEDIA_LOCATION` and `JWT_SECRET` in the root `.env`; the UI is on port 9475.
  Development can also use `podman` instead of docker.
- To run the optional observability stack alongside it: `docker compose --profile monitoring up -d` (Grafana is on port
  9476; default login `admin` / `admin` — set your own `GRAFANA_ADMIN_PASSWORD` before exposing it). The monitoring
  config is baked into dedicated images (`photos-loki`,
  `photos-alloy`, `photos-grafana`), so no extra files are needed beside `compose.yml`.
- Compose files are duplicated: the root `compose.yml` bind-mounts `./cloud-compose/monitoring/...` for local testing,
  while `cloud-compose/compose.yml` uses the published `photos-loki`/`photos-alloy`/`photos-grafana` images with config
  baked in. Keep services and env variables in sync across both and list defaults in `example.env`.
- In the optional monitoring stack (`--profile monitoring`), Grafana connects to the compose database service
  (`database:5432`), not the standalone host dev Postgres. Grafana's datasource provisioning expands `$__env{...}`
  without escape syntax, so avoid `$` in `POSTGRES_PASSWORD`.
- Backend logs are written as daily rolling JSON files to `<app_data>/logs/photos.YYYY-MM-DD.log` (settings:
  `logging.file.*`). Alloy tails them read-only and pushes to Loki, where Grafana queries them with
  `{job="photos-backend"} | json`.
- `tower_http::trace::DefaultOnResponse` logs request latency formatted as `"X ms"` with a space. Loki's Go duration
  parser (`duration_seconds()`) fails on spaces with `SampleExtractionErr`. In LogQL, unwrap it using regex:
  `| regexp `"latency":\s*"(?P<latency_ms>\d+)\s*ms"` | unwrap latency_ms | __error__=""`.
- When aggregating access logs by `span.uri` with `sum by (uri)`, filter with `| uri != ""` first so log entries without
  an active span do not group into an untitled series named `"Value"`.
- **Dashboard / Grafana panel / Alerting**: the dashboard model is in
  `cloud-compose/monitoring/grafana/dashboards/photos-logs.json`
  and is provisioned read-only (`allowUiUpdates: false`, polling every 30s) — edit the JSON file directly. Adding new
  panels directly to the main part of the dashboard without a group is fine; if adding panels after a grouped section,
  Grafana's flat JSON puts all subsequent panels inside that group unless separated by an explicit `row` panel. In
  general, Grafana's default `No data` state is expected when a query returns zero rows; only special exceptions
  synthesize zero data points or fallback rows. When displaying table rows in a Pie Chart, set
  `options.reduceOptions.values: true` so each row becomes a slice rather than reducing columns. Alert rules and contact
  points live under `cloud-compose/monitoring/grafana/provisioning/alerting/`; threshold conditions in rule files
  require
  `evaluator:` (e.g. `evaluator: { type: gt, params: [0] }`), not `eval:`.

## CI and PRs

- `Rust CI` (`.github/workflows/server-quality.yml`): `cargo fmt --check`, `cargo clippy --no-deps` with `-D
  clippy::all -D clippy::pedantic -D clippy::nursery`, and `cargo build` with `SQLX_OFFLINE=true`. It runs no tests, so
  a failing test passes CI; and it builds for Linux, where `load-dynamic` isn't needed — every build on this Windows
  machine requires it, so breakage that only appears under `--features load-dynamic` passes CI too. `just test` + `just
  clippy` locally are the real gate.
- `Web CI` (`web-quality.yml`): `npm ci`, `lint:oxlint`, `lint:eslint`, `build`, `prettier:check`.
- `Frontend Performance Regression` (`perf-gate.yml`): PRs touching `web/**` should add a perf result file — but the
  gate is hardware-specific (only meaningful on Ruurd's PC, see `web/AGENTS.md`) and optional in CI, so skip it on
  other hardware.
- Releases publish multi-arch Docker images (server, web, and three monitoring images: loki, alloy, grafana) and attach
  `cloud-compose/compose.yml` + `example.env`; `pages.yml` deploys the web client as a demo (built with
  `GITHUB_PAGES=true`).
- Branch from `develop`; PRs target `main`. History uses conventional prefixes (`feat:`, `fix:`, `chore:`,
  `refactor:`, `docs:`, `perf:`) - follow that. Keep committed artifacts in sync (`.sqlx/`, generated proto, perf
  result) in the same PR as the change that caused them.

# Keeping AGENTS.md in sync

If you change anything described in an AGENTS.md file (this root file or a per-directory one), update the relevant
file(s) to keep them in sync.