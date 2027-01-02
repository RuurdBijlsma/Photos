# AGENTS.md — android

Kotlin / Jetpack Compose client. Repo layout and cross-cutting rules (protobuf sync, the mobile-upload contract) are
in the root `../AGENTS.md`.

## Quality checks & unit tests

Run formatting, Android Lint (including Compose rules), JVM unit tests, and debug/release/benchmark builds:

```powershell
./gradlew qualityCheck

# Individual checks:
./gradlew spotlessApply      # Auto-format Kotlin & Gradle scripts
./gradlew spotlessCheck      # Verify formatting
./gradlew :app:lintDebug     # Android Lint + compose-lint-checks
./gradlew :app:testDebugUnitTest
```

Lint runs with `warningsAsErrors`. Findings that are deliberate for a self-hosted client (plain
http / self-signed certs, dependency-version updates) and the app-level CompositionLocals are
listed with a reason in `app/lint.xml`; fix code instead of adding entries there.

Check for performance regressions in timeline:

Ensure `dev.ruurd.photos` is signed in on the test device, media permissions are granted, the
timeline is non-empty, and the battery is above ~35% (below that the run aborts with
`ERRORS (not suppressed): LOW-BATTERY`, even while charging).

```powershell
./gradlew :benchmark:connectedBenchmarkAndroidTest

# When updating baseline:
./gradlew :benchmark:updatePerfBaseline

# Otherwise (check latest benchmark output against perf/baseline.json):
./gradlew :benchmark:checkPerfRegression

# Or run benchmarks and check in one command:
./gradlew :benchmark:benchmarkAndCheck
```

Two things invalidate numbers recorded earlier: `perf/baseline.json` is only as good as the frame
content it was recorded against (TTID measures Frame 1, so changing what Frame 1 draws changes
TTID), and the scroll/scrub benchmarks are compiled *with* `app/src/main/baseline-prof.txt` via
`CompilationMode.Partial()`. Re-record both after refactoring the hot timeline composables — an
older profile shows up as a scrub `frameDurationCpuMs` regression even when the code is fine.

## Startup profiling

Findings, numbers and rejected ideas live in `../docs/profiling-findings.md`. Read it before
changing anything on the startup path. Practical rules:

- The benchmark variant is the build to profile: minified, not debuggable, closest to release.
  `./gradlew :app:assembleBenchmark`, then
  `adb install -r -t app/build/outputs/apk/benchmark/app-benchmark.apk`. `-r -t` keeps the signed-in
  session; a `connectedBenchmarkAndroidTest` run uninstalls the app instead.
- `app/src/benchmark/AndroidManifest.xml` declares `<profileable android:shell="true" />`. Without
  it Perfetto captures no app-level `atrace` slices (`Choreographer#doFrame`, `Compose:*`) and the
  trace is useless. Do not remove it.
- Startup work runs in `PhotosApplication.onCreate` and `DefaultAppContainer`'s `lazy` fields.
  Keep new work out of `onCreate` unless it is measured to help; anything added there lands in
  `bindApplication` on every cold start.
- `androidx.startup` initializers from transitive dependencies run before `Application.onCreate`.
  Check the merged manifest (`app/build/intermediates/merged_manifest/benchmark/...`) before
  assuming a dependency is not initialized; remove unused ones with `tools:node="remove"` on the
  `androidx.startup.InitializationProvider` meta-data rather than by adding `tools:node="replace"`.
- Call `Activity.reportFullyDrawn()` only when real content is on screen. It is idempotent in the
  framework, so re-reporting is harmless, but reporting on a spinner makes TTFD meaningless.
- `timeToFullDisplayMs` is `null` until something calls `reportFullyDrawn()`. `null` there means
  "not measured", not "fast".
- TTID is Frame 1. Since `warmUp()` + `PhotosAppRoot` (reading `sessionManager.authState`) made the
  session available on Frame 1, that frame is the real timeline, not a `CircularProgressIndicator`,
  so TTID includes its composition and GPU shader compilation. TTID numbers from before that change
  (~200 ms) measured a spinner and are not comparable; TTFD is the content metric.
- Two consecutive benchmark runs differ by ~50 ms on this device for identical code. Judge a change
  against several runs, not one, and do not chase sub-50 ms deltas.
- `am start -W` is the quick loop (`adb shell am force-stop dev.ruurd.photos; adb shell am start -W
  -n dev.ruurd.photos/.MainActivity`); for TTID and TTFD together read `adb logcat -s
  ActivityTaskManager` and look for `Displayed … +Nms` / `Fully drawn … +Nms`. 10 samples is the
  minimum useful count. `scripts/measure_startup.ps1 [-Samples N] [-Build]` scripts exactly that.
- Perfetto callstack sampling does not pick up an app launched after the trace starts. Either use
  atrace slices, or start the trace with a `target_cmdline` filter and launch afterwards.
- `:benchmark:checkPerfRegression` compares the newest result against `perf/baseline.json` and can
  fail on the scroll/scrub benchmarks because the timeline content changed (a wiped database
  repopulated from MediaStore scrolls different images), not because of a code change. Check that
  the failing metric is one you touched before believing it.

## Networking & media data

- Retrofit converter order is `Scalars` → `Proto` → `kotlinx-serialization` (`photosApiConverterFactories()` in
  `di/NetworkModule.kt`). kotlinx-serialization claims every type and throws for protobuf responses, and Retrofit 3
  resolves converters lazily on the first call, so a wrong order fails at runtime (sync notification), not at
  `create()`. `di/PhotosApiConvertersTest.kt` guards it.
- Photo endpoints key on the server's `cloudId`, never Room's surrogate `id`.
  `GET /api/photos/{cloudId}/download` answers `Content-Disposition: inline; filename="…"` and 404s when the file is
  gone.
- `DynamicBaseUrlInterceptor` rewrites scheme/host/port, so absolute URLs built from `sessionManager.getServerUrl()`
  work like relative ones.
- Full-res and share staging live in `full_res_cache/` / `share_cache/` under `cacheDir` and are cleared on sign-out
  via the `onClearSessionData` callback (`AppContainer.clearSessionData`). `MediaFilePolicy` decides CLOUD_ONLY vs
  LOCAL_ONLY per item.
- The mobile proto schemas (`app/src/main/proto/common.proto`, `mobile.proto`) are copies of
  `server/crates/libs/common_types/proto/` — when a schema changes, keep the copies content-identical (root
  `../AGENTS.md` has the full protobuf rule). The protobuf Gradle plugin generates the code at build time; nothing
  generated is committed.

## Compose lazy list/grid gotchas

- **Scroll anchoring fights live reordering.** `LazyGridState`/`LazyListState` pin the *first
  visible item's key* across item list changes: if the list order changes while a drag moves that
  item, the viewport scrolls to keep it first. With a drag that reorders on every pointer event,
  the scrolled row slides a new item under a stationary finger and the drag cascades (one album
  reorder sweep jumped ~35 rows from a two-pixel move). Fix: after each move, re-request the
  pre-move position with `gridState.requestScrollToItem(index, offset)` — it applies on the next
  measure and clears the anchor key. Any drag-reorder that mutates the list while dragging needs
  this. Diagnose with `adb logcat -s <tag>` logging `layoutInfo.visibleItemsInfo` ranges plus the
  swap indices; a `first visible index` that follows the dragged index means anchoring.
- Driving a long-press drag from the shell: `adb shell input motionevent DOWN x y`, sleep >500 ms,
  then `motionevent MOVE`/`UP`. `input swipe` starts moving immediately, so the long press never
  fires and the drag never starts.

## Permissions & first-start wizard

Global permissions that affect app-wide behavior (gallery/media access, notifications) belong in the
first-start onboarding wizard, asked in context with a short explanation. Contextual permissions
(e.g. location for the map's "my location" button) are entirely skippable and must only be asked
when the user uses that feature — never at first startup.

- Onboarding runs after the first successful login, once per install (`onboarding_completed` in
  `session_prefs`). Existing installs with saved session keys migrate to completed; fresh installs
  persist `false` before login so the wizard appears after `AuthState.Authenticated`.
- The wizard has 2–3 steps: a combined welcome + gallery-access step, the backup settings, and —
  only when auto backup is on — notifications. There is no done page: passing the notifications
  step (or the backup step when notifications are hidden) completes onboarding and goes straight
  to the timeline.
- The notification step only appears when auto backup is on in the wizard; it explains the
  background-upload notification and offers Allow / Not now — both finish onboarding.
- Granting a permission advances or finishes automatically — don't make the user press the step's
  button a second time. Skip is not a permission bypass: it still asks for gallery access (the
  app is unusable without it) and only then completes onboarding.
- Persist completion in `SessionManager.completeOnboarding()` before flipping the in-memory
  `onboardingCompleted` flag. Flipping first swaps `PhotosAppRoot` to `AuthenticatedSession` and
  cancels the onboarding composable's coroutine scope before DataStore finishes writing, so the
  wizard reappears on every cold start.

## UI automation over adb

- `uiautomator dump` waits for the accessibility event stream to go idle. Compose infinite
  animations (such as the onboarding hero pulse) never settle, so dump fails with
  `ERROR: could not get idle state` and `/sdcard/window.xml` still holds the previous stale dump.
  Disable animations for the session, dump, then restore them:
  `adb shell settings put global animator_duration_scale 0` (also `transition_animation_scale`,
  `window_animation_scale`) → dump → put `1` back. Clear or ignore a pre-existing window.xml so a
  failed dump is not mistaken for the current UI.
- Parse dumps with PowerShell XML (`$x = [xml](adb shell cat /sdcard/window.xml)`), then read
  `text` and `bounds` to tap via `adb shell input tap x y`.
- Never toggle airplane mode on a wireless-adb device — it drops the adb transport.
- Don't capture binary `adb exec-out` output with PowerShell `>` (it rewrites the stream as UTF-16
  text). Use `cmd /c "adb exec-out ... > file"` if a binary pull is really needed; `pm clear`
  deletes the signed-in session and cannot be undone without signing in again.

## Logging

Use `Timber` (`Timber.w(error, "message")`), never `android.util.Log`. `DebugTree` is planted in
debug builds only and walks the stack per call (avoid it in hot loops; explicit `Timber.tag`); with
no tree planted logs are silent.

## Baseline profile (`app/src/main/baseline-prof.txt`)

Recorded from the timeline with `BaselineProfileGenerator`. Sign in and grant media permissions
first: the connected test uninstalls the app, so its data is gone afterwards.

It goes stale silently, and that is not bookkeeping: the scroll/scrub benchmarks compile *with* it
(`CompilationMode.Partial()`), so a profile older than a refactor of the hot timeline composables
reads as a scrub regression. On 2026-12-08 a profile recorded before the
`JustifiedMediaGrid`/`TimelineTile`/`TimelineRows` split gave scrub `frameDurationCpuMs` p50 9.22 ms
and `frameOverrunMs` P95 6.02 ms (budget 4.0); re-recording it gave 4.63 ms / 3.24 ms with no code
change. Re-record whenever those composables are refactored or renamed.

R8 rewrites the committed original class names for minified variants, so the profile must be
recorded with `-PbaselineProfileRecording` (turns R8 off for the `benchmark` variant only; perf
benchmarks keep the minified build). Then copy the generated profile over the committed one:

```powershell
./gradlew :benchmark:connectedBenchmarkAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=dev.ruurd.photos.benchmark.BaselineProfileGenerator" -PbaselineProfileRecording
# -> benchmark/build/outputs/connected_android_test_additional_output/benchmark/connected/<device>/*-baseline-prof.txt
```
