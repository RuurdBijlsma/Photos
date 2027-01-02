# AGENTS.md — web

Vue 3 + Vuetify SPA. The root `../AGENTS.md` covers the repo layout and the cross-cutting rules (protobuf sync across
server/web/android, the API-endpoint recipe). Basic setup and `proto:gen` usage live in `README.md`.

## Setup and build

Node 20.19+ or 22.12+ with npm (lockfile: `package-lock.json`).

```powershell
npm ci
npm run dev          # Vite dev server on http://localhost:5173; proxies /api, /thumbnails, /hosted to 127.0.0.1:5272
npm run build        # type-check + build (run-p lint:type-check build-only)
npm run build-only   # build without type-check
npm run preview      # serve dist/ on :4173, proxies /api to :5272
```

The API binds `0.0.0.0` (IPv4) while Vite binds `localhost` (IPv6): the backend answers on `http://127.0.0.1:5272` and
the web client on `http://localhost:5173`. The other pairing hangs or is refused, which looks like a dead server.

## Testing

The web app has no unit-test suite. Frontend performance is guarded by `tests/perf` (Playwright); details and
tolerances are in `tests/perf/README.md`:

```powershell
npm run build-only
npm run preview   # terminal A, proxies /api to a running backend on :5272
npm run perf      # terminal B: 5 measured runs, writes tests/perf/results/<date>_<branch>_<sha>.json
```

Commit that JSON file - CI's perf gate rejects PRs touching `web/**` without a new result file and compares it to the
newest result on `main`.

Only run `npm run perf` on Ruurd's main PC — the baseline numbers are hardware-specific. That machine is hostname
`RUURDPC` with an AMD Ryzen 7 5800X3D and 32 GB RAM; check `$env:COMPUTERNAME` and
`(Get-CimInstance Win32_Processor).Name` before running. On any other machine or agent sandbox, skip the perf run and
tell Ruurd the perf-gate result file still needs to be recorded on his main PC.

### Browser testing

If you want to to check a UI change in the actual browser: make sure the backend & vite dev server are running,
then open `http://localhost:5173`.

- Log in through the form. A `fetch('/api/auth/login')` from the page sets cookies but not the SPA's session, and every
  navigation bounces back to `/login`. The endpoint also rate-limits (429 after a few tries), so log in once and keep
  the tab.
- Vuetify inputs ignore `input.value = ...`: write through the native setter and dispatch
  `new Event('input', { bubbles: true })`, otherwise the model never updates. The email field is `type="text"` with
  `autocomplete="email"`, so `input[type=email]` finds nothing.
- `click` takes a `ref` from a snapshot, so for elements you found by class or aria-label, click them from `evaluate`:
  `[...document.querySelectorAll('.edit-button')].forEach((b) => b.click())`.
- Screenshots fail unless the tab is focused and its window is visible; call `tabs.focus` first.
- Deep-link the viewer with `/view/<mediaItemId>`.
- A freshly started Vite server can re-optimises dependencies and reload once or twice, which drops in-memory auth and
  logs you out. Load a page, let it settle, then start clicking.
- There are no `data-testid` attributes: selectors are CSS classes and visible text (`Extra info`, `Remove location`),
  so re-read the DOM before asserting on it.

## Linting and formatting

Run linting whenever you want. Never revert auto formatting changes.

```powershell
npm run lint
```

## Code style

Prettier — no semicolons, single quotes, 100 columns, 2-space indent. Use the `@/` alias for `src/`. API
access lives in `src/scripts/services/*` (shared axios client with refresh queue), state in Pinia stores
(`src/scripts/stores`), hand-written DTOs in `src/scripts/types/api`, components/views in `src/vues`.

## Frontend

When adding an alert, confirm, prompt style UI feature, use the `dialogStore`. For snackbars, use the `snackbarStore`.
If something requires a refresh of whatever data is visible on screen, use the `refreshStore`, for example, trashing a
media item. This requires whatever UI the user is viewing to update incase the media item is there. So you do
refreshStore.counter++. When implementing a browseable UI element that would benefit from the refresh function, make
sure to use the `useRefreshFunction.ts`.