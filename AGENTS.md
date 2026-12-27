# Repository Guidelines

## Project Overview

Kindle Recipes (Recipe Repository) is a deliberately small recipe library for Kindle and desktop browsers. One server written in Blood 0.0.22 (`pkg/`) renders every page, SQLite holds all data, htmx 1.9 makes navigation feel like an app, and AI providers are reached with API keys. A Python helper (`pi/local-media.py`) transcribes and OCRs social videos locally, and an EmbeddingGemma 2 sidecar (llama.cpp, compose service `embeddings`) powers search, step moments, folders, and dish-photo ranking.

Accounts use a native password sign-in: the first visit goes to `/setup`, which creates the first account; after that every library route needs a session. Each account has its own library, drafts, settings, and AI keys. Accounts can form a **group** (household) through invite links: members share chosen recipes read-only and may let each other generate with their AI keys.

Not built: sending mail, password recovery by mail, cloud sync from the server, and ChatGPT or Claude subscription sign-in. The server it replaced (Rust, with a Node AI worker) is in Git history before the commit that removed `src/`.

`docs/ROUTES.md`, `docs/ENV.md` and `docs/HOOKS.md` cover routes, variables and wiring.

## Layout

| Path | What lives there |
|---|---|
| `pkg/app`, `base`, `server`, `web`, `site`, `proc` | Entry point and the one `provide` chain, config, routing, sign-in gate and htmx layer, `/static` and the health checks, child processes, backups. |
| `pkg/accounts`, `secure`, `groups`, `settings`, `setup` | Accounts and cookie sessions, hashing, groups and AI grants, per-account AI settings and keys, the Settings and onboarding pages. |
| `pkg/library`, `sqlite` | Recipe tables and most SQL; the database layer and migrations. |
| `pkg/recipes`, `home`, `notes`, `chat`, `drafts`, `photos`, `transfer` | Recipe pages and versions, library page and folders, notes, recipe chat, Add recipe and drafts, photos, export and import. |
| `pkg/aiworker`, `aiclient`, `aiwire`, `llm`, `openai`, `claude`, `prompts`, `model_updates` | Generation, chat and cleaner calls, provider formats, prompts, newer-model notices. |
| `pkg/media`, `mediapages`, `mediatext`, `search`, `embed` | Video import, the media debugger, search and folders, the embedding sidecar client. |
| `pkg/syncapi`, `syncstore`, `syncmerge` | The `/v1` sync hub for the Android app (`SYNC.md`, `sync/SCHEMA.md`, fixtures in `sync/fixtures/merge/`). |
| `pkg/views`, `pages` | Page templates (`views/templates/`, more in `setup/templates/`), their typed view models and the render pool. |
| `web/src/` | Browser TypeScript compiled to one ES5 `static/app.js` (order: `files` in `web/tsconfig.json`, `main.ts` last). |
| `static/` | `app.css` (Enamelware look), `eink.css` (e-ink overrides), SVGs, self-hosted fonts. `app.js` and `htmx.js` are build outputs (gitignored). |
| `migrations/` | SQL migrations, `NNNN_name.sql`, embedded into the binary by `pkg/sqlite/gen.py`. |
| `pi/` | Python run by the server: `local-media.py`, `check-db.py`, `backup-db.py`, and the backup tests. |
| `android/`, `cloud/`, `sync/` | The Android app, the cloud hub (Cloudflare Worker with its own `package.json`), the shared sync schema. |
| `bench/ocr/`, `e2e/ask/` | OCR benchmark; a manual end-to-end run of the recipe chat against a deployment. |

Every page is rendered from the templates in `pkg/views/templates/` and `pkg/setup/templates/` (`html_template` syntax). After editing one, run that package's `gen_templates.py` to embed it again.

## Server code (load-bearing)

- Packages live in `pkg/<name>/`, one `package.blood` each, with the smallest `caps`; `workspace.blood` and `package.lock` sit at the root.
- Load the `blood` skill before writing Blood. Look signatures up; do not guess them.
- A runtime trap ends the whole server. On anything a request, a file, a child process or the database can influence, use the forms that fail: `get_view`, `checked_*`, `?`.
- Failures are typed and carry enough to log. Secrets never reach a log, an error or argv.
- Crypto and TLS are Blood's own (`std.crypto`, `pkg/tls`, `pkg/http`); SQLite is Blood's `bsqlite`.
- Native code goes through one small FFI package with a Blood `service` in front of it.
- Never touch the live database, the live containers or `~/recipe-backups`.
- Log problems in Blood itself in `docs/blood-bugs.md`, with a minimal reproduction.
- Never weaken, skip or delete a test to get a pass. Never report a stub as done.

## Front end (load-bearing)

- Every page is a whole server-rendered document. The base template loads `/static/htmx.js` and `/static/app.js` (`defer`) and puts `hx-boost="true"` on `<body>`. Without JavaScript every page works as plain HTML; when htmx fails to load, `app.js` still wires the page.
- htmx config (`htmx-config` meta): `historyCacheSize: 0` (another account may use the browser), `allowEval` and `allowScriptTags` off. No inline scripts anywhere; behaviour lives in `web/src`.
- `hx-boost="false"` where a whole page must load: account menu, sign-out, account creation and deletion, the display form, multipart uploads (photo, add-note), edit-block links and their Cancel links, still links.
- Status notices never go in the query string: mutators redirect with a one-time flash key and the page maps the key to text. The invite form is the exception: it answers with the Settings page itself so the link shows once.
- Background work is polled with hidden `hx-trigger="every 3s"` elements; `data-poll-unless-editing` skips a tick while an edit form is open, and `data-swap-when-gone="<selector>"` holds the swap until the marker leaves the response.
- Chat forms and the pending-answer poll (`GET /recipes/{id}/chat`) answer htmx requests with just the `#recipe-chat` fragment; without `HX-Request` they keep the usual redirect.
- Errors (4xx/5xx) swap into `.app-shell`; a non-GET htmx request answered with a page gets `HX-Push-Url: false`.
- Browser code is ES5 for old Kindle browsers: only the ES5 lib is visible to the type checker, so use the `dom.ts` helpers (`closest`, `each`, …). A feature registers with `onPage(root => …)` and must find its elements inside `root`. htmx is pinned at 1.9.12.
- `web/src/add-recipe.ts` sorts links the same way as `pkg/prompts` and `pkg/mediatext` do; keep them in step.

## Accounts and auth (load-bearing)

- Every library route sits behind the cookie gate. Outside it: `/setup`, `/login`, `/logout`, `/logout/all`, `/healthz`, `/healthz/backup`, `/display.css`, `/static`, the invite routes under `/invites/{token}`, and the `/v1` sync routes, which use bearer device tokens. No session and no users → `/setup`; otherwise → `/login` (GETs carry `?next=`, accepted only as a local path).
- Passwords are Argon2 hashes only; an unknown username costs the same dummy check. A password change verifies the current password first, ends every session of the user, and issues a new one. Never log or return password material.
- Sessions: the cookie holds 32 random bytes (base64url); the `sessions` table keeps only their SHA-256. A session ends 30 days after last use, extended at most daily. Cookies are `Path=/; HttpOnly; SameSite=Lax`, no `Secure` (plain HTTP on the LAN).
- Multi-account: `recipe_session` holds the active token and `recipe_accounts` up to 7 others. The account menu lists only this browser's accounts, never the server's other users.
- Requests that change anything from another origin (`Sec-Fetch-Site`, else `Origin` vs `Host`) are refused.
- Brute-force limits (in memory, sliding windows): sign-in per client address (30/15 min) and per username (10/15 min, case-folded, known or not); wrong current passwords per user (10/15 min); new accounts per address (10/hour). The client address is the peer address, or with `TRUST_PROXY_HEADERS` the left-most `X-Forwarded-For`; IPv6 counts per /64.
- Account deletion (`accounts/store.blood`, `delete_user`) is one transaction: leave the group first, then every per-account table, then `users`; cascades take the rest. **A new per-user table without `ON DELETE CASCADE` on `users(id)` MUST be added to `delete_user` and to `OWNED_TABLES` / `seed_account` in `accounts_tests.blood`.** The account's in-memory state is dropped too.

## AI flow (load-bearing)

- Add recipe is one card. One Facebook/Instagram video link starts a video import (the rest of the text becomes notes); no video → a draft is generated. Drafts live 24 h; applying one always creates a new recipe and deletes the draft in the same transaction. Drafts never change a saved recipe; only the recipe chat's Accept does.
- An account uses its own AI setup when configured, else that of a group member who granted it theirs. Grants count only while both accounts are members of the grant's group.
- Generation retries once for a retryable failure or a reply the app refuses; a refused key is never retried. Generated recipes must pass validation (`pkg/recipe`) before any draft is saved.
- Endpoint and search keys live only in the database, reach templates only masked, and must be safe as header values. Never log a key.
- Recipe chat: the edit tools change a copy; the reply's proposal is stored and shown as a diff; Accept applies it in one transaction, refusing a stale proposal (`updated_at` moved). Answers left pending by a restart are failed at startup.

## Key invariants

- Owner scoping: every recipe query is `user_id`-scoped, except the read-only shared view (`READABLE_BY_VIEWER` in `pkg/library`: the recipe, its dish photo and stills, the Group view, copying). Notes, chat threads, photos, stills, and media runs are served only to their owner (another account gets 404).
- Every change to a recipe's title, description, or blocks MUST bump `recipes.updated_at` (chat staleness and the search index compare it). Any manual block edit MUST also invalidate the chart (`chart_json` is AI-derived only) and refresh step moments. Toggling `shared` or a folder pin keeps `updated_at` and records no version.
- The newest version cannot be deleted, so it always matches the live recipe.
- Dish photos and note photos come only from the local ffmpeg pipeline or an ffmpeg-normalised upload, never a cloud service, and are never logged. Draft and recipe thumbnail candidates die when consumed or expired.
- Groups: an account is in at most one group; a group exists only with two or more members. Invite tokens are stored only as SHA-256, addresses only masked and hashed, and only ever logged masked. Leaving a group deletes the leaver's grants both ways and unshares its recipes.
- Embedding features degrade without the sidecar: search falls back to BM25, imports skip moments, dish photos keep the heuristic order, folders hold only pinned recipes.
- Media: never feed the caption to Whisper as `initial_prompt` or `hotwords` (measured: the transcript collapses). The work directory is removed before the media permit is released; the 300 s length cap covers every channel.
- A new schema change is a new numbered file in `migrations/`, then `gen.py`. NEVER edit an existing migration (their checksums are stored in every database).

## Commands

All builds, tests, and installs run in Docker, never on the host.

```sh
# Server. BD_IMAGE names the toolchain image (default blood-dev:0.0.22).
tools/bd blood check
tools/bd blood test
# Browser code.
docker run --rm -v "$PWD":/app -w /app node:22.23.4-bookworm-slim \
  sh -c 'npm ci && npm run typecheck && npm run build:web'
docker build .
```

`tools/gate` runs check, lint and tests, but lint currently reports warnings and stops it before the tests, so run `check` and `test` yourself.

Do not start the stack by hand. Deploy with `./deploy.sh [target]` (gitignored, host-specific: builds, backs up the live database, `docker compose up -d`, waits for `/healthz`). `AGENTS.local.md`, when present, has this machine's rules.

The binary also accepts `--healthcheck` (compose healthcheck), `--clean-ocr` (reads an OCR envelope on stdin and prints the cleaned snippets; `bench/ocr/benchmark.py` uses it), `--check-db PATH`, `--backup-now PATH` and `--backup-accept` (see `README.md`).

## Testing

- Tests sit beside the code as `*_tests.blood` in each package.
- Pages are tested through the routes that serve them: a feature package's tests request the page and assert on what it must show. A new page or template branch gets such a test. `templates_tests.blood` in `views` and `setup` fails when an edited template was not embedded again.
- Touching `web/src` or htmx attributes in templates: typecheck, build, and check the pages in a browser. Touching validation or SQL: run the tests.
