---
name: release
description: Use when the user asks to release, ship, cut a release, publish a new version, or to "PR to main and release" the current branch.
---

# Release

Drive the current branch through the full release pipeline: local CI checks → PR to `main` → fix until CI green →
merge → semver-tagged GitHub release. Every command below is verified against this repo's workflows and justfiles.

## Preconditions

- `git status` clean — commit (or ask about) any work-in-progress first.
- Current branch is not `main` (pushing happens in step 2).
- `gh auth status` succeeds.

## 1. Local CI checks

Scope by what changed: `git diff --name-only origin/main...HEAD`. Run only the stacks the diff touches — CI is
path-filtered the same way.

| Diff touches | Run (from) | Commands |
|---|---|---|
| `server/**` | `server/` | `just check` (= `just fmt`, `just clippy`, `just test`; needs local Postgres via `just setup`, exiftool, ONNX Runtime; ~1 min) |
| `web/**` | `web/` | `npm run lint:oxlint`, `npm run lint:eslint`, `npm run build`, `npm run prettier:check` |
| `android/**` | `android/` | `just check` (= `./gradlew qualityCheck`) |

Two extra gates beyond the table:

- **SQLx cache** (server): if any `.sql` query or migration changed, run `./scripts/update_sqlx.ps1` and commit
  `.sqlx/` — CI builds with `SQLX_OFFLINE=true` and fails without a cache entry.
- **Web perf gate**: hardware-specific — only run `npm run perf` in `web/` on Ruurd's PC (hostname `RUURDPC`, Ryzen 7
  5800X3D; check `$env:COMPUTERNAME` and `(Get-CimInstance Win32_Processor).Name`) and commit the new
  `web/tests/perf/results/<date>_<branch>_<sha>.json`. The run needs a local backend on `:5272` (Postgres up, e.g.
  `just run api`) plus `npm run build` and `npm run preview` — see `web/tests/perf/README.md`. On any other machine
  or sandbox, or when the user says to skip it, skip the perf run — CI perf is optional and its check doesn't block
  the merge.

Fix anything that fails (use systematic-debugging for real failures), commit, and re-run until all gates pass.

## 2. PR to main

```powershell
git push -u origin <branch>
gh pr create --base main --title "<conventional prefix>: <summary>" --body "<what and why>"
```

Title follows the repo convention (`feat:`, `fix:`, `chore:`, `refactor:`, `docs:`, `perf:`).

## 3. Wait for CI, fix, repeat

```powershell
gh pr checks <number> --watch --interval 30
```

Right after `gh pr create` the workflows need a few seconds to register checks; the first `--watch` can exit
immediately with "no checks reported" — confirm with `gh run list --limit 5` and re-run the watch.

On failure: `gh run view <run-id> --log-failed`, fix the root cause, commit, push, watch again. Never merge with a
red or pending check — the one exception is `perf-check` failing with "No new perf result file found" when the perf
run was intentionally skipped: it is not a required check and does not block `gh pr merge`. Note CI runs no server
tests and builds Linux-only — anything `just check` catches locally is a real finding, not a CI false alarm.

## 4. Merge

```powershell
gh pr merge <number> --merge   # merge commits, matching repo history
git checkout main && git pull
```

## 5. Semver + release

Last tag: `git fetch --tags --force` first, then `git tag --sort=-v:refname | head -1` — local tags go stale when a
release was cut from another clone (tags are bare `X.Y.Z`, **no `v` prefix**). Bump from commits since that tag
(`git log <last-tag>..HEAD --oneline`):

- breaking change (`!:` / `BREAKING CHANGE`) → major — but the repo is `0.x`: default to a **minor** bump and ask
  the user before jumping to `1.0.0`
- any `feat:` → minor
- otherwise (`fix:`, `perf:`, `refactor:`, `chore:`, `docs:`) → patch

```powershell
gh release create <version> --title <version> --generate-notes
```

Publishing the release is the deploy trigger: `docker-publish.yml` builds/pushes the multi-arch images (tagged
`<version>`, `<major>.<minor>`, `latest`) and attaches the compose files; `pages.yml` redeploys the demo. Watch them:
`gh run list --workflow docker-publish.yml --limit 1` and `gh run view --log-failed` on failure.

## 6. Update the laptop server (if reachable)

Once `docker-publish.yml` is green, the new images are live on GHCR. The laptop server runs them from
`~/compose-services` via `just`. SSH access is gated by the `sshaccess` skill — probe first:

```powershell
ssh -o BatchMode=yes -o ConnectTimeout=5 laptop true
```

If reachable, update and verify (commands verified on the server; ghcr pulls need no login):

```bash
ssh laptop 'cd ~/compose-services && git pull --ff-only && just pull photos'
ssh laptop 'docker exec photos_backend curl -sf http://localhost:5272/api/health'  # expect: OK
ssh laptop 'docker ps --filter name=photos'  # backend + database must show (healthy)
```

`just pull photos` = pull → `up -d` → prune; containers are only recreated when the image actually changed, so a
no-op release costs no downtime. The "Found orphan containers" warning from `up -d` is expected — other stacks share
the `main` project; never add `--remove-orphans` here, it would delete them.

If the probe fails, ask the user to run `sshaccess on` (per the sshaccess skill); if they can't, stop and state
plainly that the server was **not** updated.

## Common mistakes

- Merging before CI finishes, or "fixing" a flaky-looking check by re-running instead of reading the log.
- Forgetting the `.sqlx/` refresh — it fails CI only on the PR, long after local checks passed.
- Tagging with a `v` prefix, or tagging the feature branch instead of `main`.
- Calling the release done while the laptop server still runs the old images — if step 6 was skipped or the probe
  failed, say so explicitly instead of implying production is updated.
- Running `just test` piping through `Select-Object -Last N` — capture the full log (`just test *> out.log`).
- `just test` dirties `crates/test_integration/assets/static-cache/tag-vocab/*.bin`; drop it from the diff
  (`git checkout -- <file>`) unless the model actually changed.