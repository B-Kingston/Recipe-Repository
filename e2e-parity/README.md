# e2e-parity — real-browser parity checks (Rust `main` vs Blood `blood-join`)

Run everything with one command (Docker only; own network, ports 3301/3302/3311/3312):

```sh
./e2e-parity/run.sh
```

Useful variants:

```sh
SUITES="behaviour htmx" ./e2e-parity/run.sh   # selected suites
KEEP_IMAGES=1 ./e2e-parity/run.sh             # keep wb-rust:main / wb-blood:join
REBUILD=1 ./e2e-parity/run.sh                 # rebuild both images from source
WB_BUILD_DIR=/path ./e2e-parity/run.sh        # scratch directory for builds/databases/logs
```

What it does:

- Builds `wb-rust:main` from commit `a22df27` (`main`) with `blood/parity/Dockerfile.rust`.
- Builds the Blood branch's `web/src` browser assets with `npm run build:web`, its
  `app.main` binary with the self-contained bookworm builder stage in `Dockerfile.blood`
  and the parity runtime image `wb-blood:join` (`Dockerfile.blood-wb`), so Blood serves
  its own branch's `static/app.js`/`htmx.js`.
- Copies the parity seed fixture for Rust and upgrades Blood's copy with the parity
  rule (Rust migrations 0033/0034 + `migrations/0100_portable_sync_triggers.sql`,
  `prepare-db.mjs`), starts both on the parity stub AI (:8080 embeddings, :8081 OpenAI,
  :8083 cloud; cloud sync enabled only for the `dropped` suite via `CLOUD_SYNC_URL`),
  fixed clock `2026-12-24 12:00:00`, no mail env.
- Runs Playwright in `mcr.microsoft.com/playwright:v1.66.1-noble` (Chromium, Firefox,
  WebKit) against `http://127.0.0.1:3301` (Rust) and `:3302` (Blood):

| Suite | Script | Covers |
|---|---|---|
| `setup` | `setup.mjs` | empty-DB setup + initial onboarding page matrix, validation, sign-in |
| `pages` | `pages.mjs` | every person-openable page × 1280/820/390 px × colour/e-ink × JS on/off: DOM, pixels, console, failed requests, axe; dark-scheme check |
| `behaviour` | `behaviour.mjs` | setup, accounts, add text/link/video, import progress, draft photo choice, edits/moves/deletes, versions, servings, chart, notes+photo, chat proposal/accept/deny/keep/offer/undo, search, folders/pins, share/invite/copy, all Settings forms, devices QR/code, export/import, delete account, sign out all |
| `htmx` | `htmx.mjs` | boosted nav, back/forward/reload, addresses after posts, flash once, 404/400 error pages, focus/scroll after swaps, double click, slow network, connection lost during import |
| `kindle` | `kindle.mjs` | Kindle UA + `fetch`/`EventSource`/`Promise`/`Element.prototype.closest` removed before scripts run |
| `dropped` | `dropped.mjs` | no mail recovery / cloud sync / subscription sign-in offers or links; dropped route statuses; awkward texts |
| `browsers` | `browsers.mjs` | Firefox + WebKit page/DOM/console/screenshot smoke and interactions |

`patch-stub.py` copies `blood/parity/stub.ts` adding one extra fixed chat mode
(`chat: "offer"`) so the offered-change button and Undo can be exercised; every other
stub answer is unchanged. Results go to `e2e-parity/results/<suite>/` (screenshots,
DOM diffs, `results.json`, `SUMMARY.md`); logs go to `$WB_BUILD_DIR/logs/`.
