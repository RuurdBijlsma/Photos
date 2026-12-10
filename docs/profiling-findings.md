# Android startup profiling — findings

Target: `android/` app (`dev.ruurd.photos`) on a Pixel 8 Pro (husky, Android API 37), wireless ADB.
Goal: make cold start faster and prove it with measurements.

## How it was measured

| Source                              | What it gives                                                                                                      | Command                                                                                             |
|-------------------------------------|--------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------|
| `adb shell am start -W`             | TTID per launch, cheap loop                                                                                        | `adb shell am force-stop dev.ruurd.photos; adb shell am start -W -n dev.ruurd.photos/.MainActivity` |
| `adb logcat -s ActivityTaskManager` | `Displayed … +Nms` (TTID) and `Fully drawn … +Nms` (TTFD)                                                          | —                                                                                                   |
| `scripts/measure_startup.ps1`       | 1 warmup + `-Samples` (default 10) TTID/TTFD loop; `-Build` runs `:app:assembleBenchmark` + `adb install -r -t -d` | `.\scripts\measure_startup.ps1 [-Samples 10] [-Build]`                                              |
| Macrobenchmark (`:benchmark`)       | `timeToInitialDisplayMs`, `timeToFullDisplayMs`, `frameDurationCpuMs`, `frameOverrunMs`                            | `./gradlew :benchmark:connectedBenchmarkAndroidTest`                                                |
| Perfetto trace + `trace_processor`  | per-slice breakdown, absolute phase timings                                                                        | see "Tracing" below                                                                                 |

Profiling build: the `benchmark` variant (minified, not debuggable, closest to release), installed
over the existing app with `adb install -r -t` so the signed-in state survived.

## Startup anatomy (measured, not estimated)

From an initial Perfetto trace (prior to warming up `SessionManager` / networking), timestamps
relative to the start of `bindApplication` (ms):

|     t | Slice                                               |      dur |
|------:|-----------------------------------------------------|---------:|
|   0.0 | `bindApplication`                                   | **20.1** |
|   3.4 | └ `OpenDexFilesFromOat`                             |      3.2 |
|  11.8 | └ `makeApplication`                                 |      1.1 |
|  13.0 | └ `Startup` (androidx.startup initializers)         |      2.5 |
|  20.3 | `clientTransactionExecuted`                         | **25.6** |
|  20.3 | └ `activityStart` (incl. `performCreate` 3.6)       |      9.5 |
|  30.8 | └ `activityResume` (incl. `performResume` 4.8)      |     15.1 |
|  46.0 | `Choreographer#doFrame` **first frame**             | **66.3** |
| 112.4 | second `Choreographer#doFrame` (rows laid out)      | **29.9** |
| 183.0 | `reportFullyDrawn()` (first real content on screen) |        — |

So a cold start to first frame was ~112 ms of which ~96 ms was two frames of Compose work. Inside
the first frame: `Compose:recompose` 23–33 ms, `measure` 8–16 ms, `draw-VRI` 8 ms,
`Compose:applyChanges` 3 ms, `Compose:initializeView` 3 ms.

Conclusions:

- **The first two Compose frames are the main app-side cost.** Nothing else comes close.
- **`bindApplication` is only ~20 ms**, of which initializers are ~2.5 ms and dex loading ~3 ms.
  Deleting work there is cheap, though the ceiling is low.
- **Class init (`<clinit>`) is microseconds, but lazy object instantiation on Frame 1 mattered.**
  Before change #4 below, `PhotosAppRoot` read `container.authRepository.authState` during Frame 1,
  synchronously constructing `AuthRepositoryImpl`, `Retrofit`, `OkHttpClient`,
  `PersistentCookieJar` (`SharedPreferences`), `LanServerScanner`, and `NetworkMonitor` (three
  `ConnectivityManager` callbacks + Binder IPCs) on the main thread, while only *then* starting the
  async `SessionManager` DataStore load (causing Frame 1 to render `AuthState.Loading` and defer
  `NavHost` + `MainScreen` + `TimelineScreen` to Frame 2+).
- **Roughly half of TTID is not app frame work**: process start, `bindApplication`,
  `clientTransactionExecuted` (window/surface setup) and the system splash.

## Baseline numbers

Macrobenchmark, `coldStartupAndScroll`, 5 iterations, before any change:

| Metric                   |   min |    median |   max |    CV |
|--------------------------|------:|----------:|------:|------:|
| `timeToInitialDisplayMs` | 235.0 | **253.3** | 365.6 | 0.215 |
| `frameCount`             |   172 |       177 |   181 | 0.022 |

The committed `perf/baseline.json` (re-recorded with `:benchmark:updatePerfBaseline`) says TTID
median 291.1 (min 270.5, max 304.9), TTFD median 393.8, frame CPU p50 3.07 / p99 24.68. An earlier
baseline said TTID median 200.1 (min 194.7, max 285.9), but that run measured a `Loading` spinner:
before change #4 below, `PhotosAppRoot` had no session on Frame 1. Frame 1 now renders the real
timeline, which costs ~20 GPU shader compiles (~90 ms of
`CreateGraphicsPipeline-CompileAfterCacheMiss` on a fresh install) plus composition of actual
content. TTID is therefore no longer comparable with the spinner-era number, and TTFD is the metric
that tracks content. **Run-to-run spread on this device is ~50 ms.** Do not chase deltas smaller
than that with the macrobenchmark; use many `am start -W` samples instead
(`scripts/measure_startup.ps1`).

`timeToFullDisplayMs` was `null` everywhere before change #1 because the app never called
`reportFullyDrawn()`.

## The `:benchmark:checkPerfRegression` gate: one real bug, one measurement artefact

On 2026-12-08, ~60 commits after the previous baseline, the gate failed on three metrics:
`coldStartupAndScroll` TTID 200.1 → 304.8 ms, `scrubTimeline` frame CPU p50 4.46 → 9.22 ms, and
`scrubTimeline` frame overrun P95 4.82 → 6.02 ms (budget 4.0 ms). Two re-runs reproduced it, so it
was not noise. One failure was real, one was a measurement artefact.

### The stale baseline profile was a real regression

`app/src/main/baseline-prof.txt` was recorded 2026-11-17. `JustifiedMediaGrid.kt`,
`TimelineTile.kt` and `TimelineRows.kt` were created 2026-12-04, and the profile had **zero**
entries for them (while still carrying 104 for the old `TimelineScreenKt` monolith).

That only bites the scroll/scrub benchmarks, because they run with `CompilationMode.Partial()`,
which AOT-compiles via `speed-profile` **using the embedded baseline profile**. Anything outside the
profile runs interpreted/JIT during the measured iterations:

| metric                                         | stale profile | re-recorded | old baseline |
|------------------------------------------------|--------------:|------------:|-------------:|
| `scrubTimeline` frame CPU p50                  |       9.22 ms | **4.63 ms** |      4.46 ms |
| `scrubTimeline` frame overrun P95 (budget 4.0) |       6.02 ms | **3.24 ms** |      3.81 ms |
| `scrollTimelineContinuous` frame CPU p50       |       3.72 ms | **3.66 ms** |      5.03 ms |

So **re-record the profile whenever the hot timeline composables are refactored** — it is the build
input those two benchmarks measure, not bookkeeping. The symptom is a distribution whose *body*
moves while p90/p95/p99 stay put (scrub p90 14.08 → 14.84 ms), i.e. every ordinary frame got slower
but the existing spikes did not.

### The cold-start TTID "regression" is frame 1 rendering real content

TTID went 200.1 → 291.1 ms with **no overlap** between runs (old max 285.9 < new min 270.5). But the
app did not get slower, it got faster and more honest:

| `coldStartupAndScroll` | old baseline |          now |
|------------------------|-------------:|-------------:|
| frame CPU p50          |      5.04 ms |  **3.07 ms** |
| frame CPU p99          |     53.28 ms | **24.68 ms** |
| TTID median            |     200.1 ms |     291.1 ms |
| TTFD median            |       `null` |     393.8 ms |

The old baseline's frame 1 was a `CircularProgressIndicator`: `MainActivity` collected
`authRepository.authState`, which starts as `AuthState.Loading`. Since change #4, `PhotosAppRoot`
reads `sessionManager.authState`, which `warmUp()` has already loaded, so frame 1 composes the whole
timeline. That frame now needs ~20 GPU shaders it never used to
(`CreateGraphicsPipeline-CompileAfterCacheMiss`, 89–98 ms per iteration and present in *every*
iteration even though the app is installed only once — the shader disk cache is never reused across
the benchmark's process kills), on top of 26 ms recompose / 16 ms measure / 11 ms draw.

On an app that has been launched at least once, the same APK measures **150 ms TTID / 171 ms TTFD**
(10 × `am start -W` after `cmd package compile -m speed-profile`), with frame 1 at 58 ms and every
pipeline lookup hitting the disk cache. So TTID now measures content and is not comparable with the
spinner-era number; TTFD is the metric that tracks content. `perf/baseline.json` was re-recorded
with `:benchmark:updatePerfBaseline`.

Note `CompilationMode.None()` never AOT-compiles: despite `pm.dexopt.install=speed-profile`, the
benchmark's install lands at `status=verify [reason=install]`. Forcing
`cmd package compile -m speed-profile` is only worth ~18 ms TTID / 57 ms TTFD here, so the cold-start
metric cannot be improved by a better profile.

## Changes made, and what each one measured

### 1. `reportFullyDrawn()` on first real timeline content

`features/timeline/TimelineScreen.kt`. Fires via `LaunchedEffect(hasContent)` + `withFrameNanos { }`
after the first frame that actually contains rows (`!uiState.isLoading && layout.rows.isNotEmpty()`),
not the spinner, so TTFD is now a real number (419 ms median in the macrobenchmark, ~231 ms via
logcat before change #4). This is measurement infrastructure, not a speedup. `reportFullyDrawn()` is
idempotent in the framework, so repeated calls are harmless.

### 2. Removed the `androidx.emoji2` startup initializer

`app/src/main/AndroidManifest.xml`. Nothing uses `EmojiCompat` (on `minSdk = 35` Compose falls back
cleanly to platform emoji support); it came in transitively and its initializer ran inside
`bindApplication` on every cold start. Measured directly from traces:

|        | `EmojiCompatInitializer` |
|--------|-------------------------:|
| before |   2.575, 0.832, 0.980 ms |
| after  |              not present |

~1 ms per cold start (median 0.98). Small, but it is free.

### 3. Open the Room database at process start, off the main thread

`di/AppContainer.kt` (`warmUp()`), called from `PhotosApplication.onCreate`. The first timeline
paint needs a Room open + stage-1 query, which previously could only start after the DataStore
session load that gates the UI. Warming it up overlaps the two.

Measured A/B, 8 cold starts per variant, tracing identical, same data on device. Metric = time
from `bindApplication` start to the `reportFullyDrawn()` slice (time to content):

|                  | samples (ms)                                           |    median |   max |
|------------------|--------------------------------------------------------|----------:|------:|
| without `warmUp` | 199.7, 202.8, 180.1, 222.2, 179.0, 230.2, 192.0, 182.4 | **195.8** | 230.2 |
| with `warmUp`    | 183.0, 196.7, 181.1, 184.2, 188.1, 178.2, 186.4, 188.3 | **185.3** | 196.7 |

~10 ms faster to content, and the slow tail is much tighter. TTID was unaffected in that test — 10
clean `am start -W` samples per variant gave median 173 ms with `warmUp` and 177 ms without (within
noise).

### 4. Warm session/networking off the main thread, pre-seed timeline viewport, and delay startup sync

Changes across `di/AppContainer.kt`, `data/repository/AuthRepositoryImpl.kt`,
`features/main/PhotosAppRoot.kt`, `features/timeline/TimelineViewModel.kt`, and
`features/main/LibrarySyncCoordinator.kt`:

- **`PhotosAppRoot` reads `container.sessionManager.authState` directly** instead of
  `container.authRepository.authState`, and `AuthRepositoryImpl` takes `Lazy<LanServerScanner>` so
  the LAN probe `OkHttpClient` is never constructed on signed-in launches.
- **`AppContainer.warmUp()` starts `sessionManager` (DataStore + `PersistentCookieJar`),
  `networkMonitor`, `okHttpClient`, `photosApiService`, and `imageLoader` on `Dispatchers.IO`**
  in parallel with opening Room, moving DataStore I/O, `ConnectivityManager` Binder IPCs, and
  OkHttp/Retrofit/Coil setup off Frame 1's main thread.
- **`TimelineViewModel` pre-seeds `viewport`** from `context.resources.displayMetrics` and uses
  `SharingStarted.Eagerly` so Room Stage 1 + `CalculateTimelineLayoutUseCase` start immediately
  instead of waiting for `TimelineScreen`'s `onSizeChanged` pass (`onViewportChanged` still
  corrects the width if the measured container differs).
- **`LibrarySyncCoordinator.start()` delays the initial background delta sync + `/api/auth/me` by
  `150 ms`** (`STARTUP_SYNC_DELAY_MS` via `collectLatest`) on already-bootstrapped launches so
  network sync doesn't contend with the first timeline frame and visible thumbnail decodes.

Measured A/B on device with `scripts/measure_startup.ps1` (1 warmup + 10 measured cold starts per
variant, `benchmark` build via `adb install -r -t`, same session and data on device):

| Metric                                  | Before (changes #1–3 only) |        After (+ change #4) |                Delta |
|-----------------------------------------|---------------------------:|---------------------------:|---------------------:|
| `Displayed` / TTID (median)             |                 `165.5 ms` |             **`154.5 ms`** | **-11.0 ms** (-6.6%) |
| `Displayed` / TTID (min / mean / max)   |     `152 / 166.0 / 180 ms` | **`144 / 155.5 / 168 ms`** |       max **-12 ms** |
| `Fully drawn` / TTFD (median)           |                 `231.0 ms` |             **`215.5 ms`** | **-15.5 ms** (-6.7%) |
| `Fully drawn` / TTFD (min / mean / max) |     `217 / 231.7 / 261 ms` | **`205 / 214.8 / 224 ms`** |       max **-37 ms** |

Individual measured runs (ms):

- **Before (`Displayed` / `Fully drawn`):** `(164/233)`, `(158/217)`, `(152/221)`, `(180/261)`,
  `(166/223)`, `(175/236)`, `(165/229)`, `(173/237)`, `(155/227)`, `(172/233)`
- **After (`Displayed` / `Fully drawn`):** `(154/219)`, `(155/210)`, `(151/205)`, `(154/215)`,
  `(161/219)`, `(159/219)`, `(168/224)`, `(155/214)`, `(144/207)`, `(154/216)`

The worst TTFD after change #4 (`224 ms`) is faster than 8 of 10 runs before (`227–261 ms`).

## Things considered and rejected

- **Deferring the first-frame list composition** — the first frame *is* where the wall time is;
  deferring it keeps the splash up longer.
- **Removing the `NavHost`** — 23–33 ms of recompose is spread over theme, nav, main screen and
  timeline; nav is a small slice of it and removing it is a large refactor.
- **`LazyLayoutCacheWindow` tuning** — affects scrolling, not startup.
- **Deferring `TimelineProjectionStore` stage 2** — already debounced 150 ms and off the critical
  path.

## What would actually be worth doing next

At ~155 ms TTID / ~215 ms TTFD, the remaining gap between Frame 1 (`Displayed`) and `Fully drawn`
is ~61 ms:

- **Eliminating the async `AuthState.Loading` gate on cold start** if DataStore hasn't finished
  before Frame 1 (e.g., persisting a lightweight auth snapshot in `SharedPreferences` or reading
  synchronously during `warmUp` so Frame 1 never renders a `CircularProgressIndicator`).
- **Reducing what the first authenticated composition has to build** (`RuurdPhotosTheme` +
  `NavHost` + `MainScreen` + `TimelineScreen` + 1 extra `withFrameNanos` wait inside
  `reportFullyDrawn()`). Getting a substantially bigger drop from ~215 ms means a splash-compatible
  lightweight first screen instead of the full app shell — a refactor rather than a tweak.

## Tracing

`adb shell perfetto --txt -c <config> -o /data/misc/perfetto-traces/<name>`, start it, then
`am force-stop` + `am start` the app while it records. Analyze with the `perfetto` Python package:

```python
from perfetto.trace_processor import TraceProcessor

tp = TraceProcessor(trace="x.perfetto-trace")
for r in tp.query("""
  select s.name, s.dur/1e6 as ms, s.depth
  from slice s join thread_track tt on s.track_id=tt.id
  join thread th on tt.utid=th.utid join process p on th.upid=p.upid
  where p.name='dev.ruurd.photos' and th.is_main_thread=1 and s.dur > 0
  order by s.ts limit 60"""):
    print(r.ms, r.name)
```

`slice.dur` is **nanoseconds** — divide by 1e6 for ms.

## Gotchas that cost time

- The app must be `profileable` for Perfetto to capture app-level `atrace` slices. `debuggable`
  alone is not enough, and the benchmark build is not debuggable. `app/src/benchmark/AndroidManifest.xml`
  declares `<profileable android:shell="true" />`; without it the app process shows no
  `Choreographer#doFrame` / `Compose:*` slices at all.
- `adb install -r -t` keeps app data (and the signed-in session). A `connectedBenchmarkAndroidTest`
  run **uninstalls the app**, so the session and the Room database are gone afterwards — and a
  freshly installed app starts with an empty database, which makes its first-start timings
  incomparable to a warm one. Sign in / grant permissions again before measuring.
- Right after install the app is dexopt `verify` (`reason=install`): no AOT compilation, baseline
  profile only. Numbers taken immediately after installing are pessimistic.
- `perfetto --txt -c … --background-wait` with a shell `&` produced a 0-byte trace. Run the
  recorder in the foreground of a background job instead.
- Perfetto callstack sampling (`linux.perf` / `traced_perf`) did not pick up an app launched
  *after* the trace started: `target_cmdline` yielded ~0 samples, and `scope: SCOPE_APP` is not a
  valid config field. Use atrace slices, or start the trace with a `target_cmdline` filter and
  launch afterwards.
- `:benchmark:checkPerfRegression` compares the newest result against `perf/baseline.json`. It can
  fail on the scroll/scrub benchmarks purely because the device's timeline content changed (a
  wiped database repopulated from MediaStore scrolls different images). Check whether the failing
  metric is one you touched before believing it.
- **Macrobenchmark refuses to run below ~35% battery** (`java.lang.AssertionError: ERRORS (not
  suppressed): LOW-BATTERY`), and it does not care that the device is plugged in. Each aborted
  attempt still uninstalls the app, so it costs a fresh sign-in.
- `:benchmark:connectedBenchmarkAndroidTest` also runs `BaselineProfileGenerator` as a test — that
  is ~5.5 min of the wall time and leaves a profile you did not ask for. To run only the
  measurements: `-Pandroid.testInstrumentationRunnerArguments.class=dev.ruurd.photos.benchmark.TimelineScrollBenchmark`.
- Its install then `uninstall`s the app, so `awaitTimelineList()` failing with *"timeline_list not
  found"* usually means "sign in again", not a UI bug.
- Perfetto cannot read a config from `/data/local/tmp` (`errno: 13, Permission denied`); push it to
  `/data/misc/perfetto-configs/` instead.
- A freshly installed app has an empty Skia/Graphite shader disk cache. In a trace that looks like
  `initShaderDiskCache` + `FileBlobCache` present but followed by
  `CreateGraphicsPipeline-CompileAfterCacheMiss` (tens of ms each), whereas a warm launch shows
  `ShaderCache::load` hits and `GraphitePipelineUse` with no misses. That difference is ~100 ms of
  first-frame time and has nothing to do with app code.
