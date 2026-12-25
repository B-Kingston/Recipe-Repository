# Recipe Repository

A deliberately small recipe library for Kindle browsers and ordinary desktop browsers. It is a single Rust/Axum process: Askama renders every page on the server, SQLite holds the data, and htmx swaps pages in place so navigation and saves feel instant without a client-side app. The browser scripts (htmx and `static/app.js`, both ES5 for Kindle browsers) are optional: with JavaScript off, every page is plain HTML.

## Start it

1. Optionally copy `.env.example` to `.env` and change what you need; every value there is a default.
2. Run `docker compose up --build`.
3. Open `http://localhost:3000` (or the machine's LAN address from the Kindle). The first visit asks for a username and password and signs you in; a sign-in lasts 30 days from the last visit. The avatar at the top right opens the account menu: create more accounts (each has its own recipes and AI logins), switch between the accounts this browser is signed in to, or sign out. **Settings** has the password and account deletion pages.
4. In **Settings → AI provider**, connect one of:
   - **Codex (ChatGPT)**: a one-time code for chatgpt.com/codex/device signs in a ChatGPT Plus/Pro account.
   - **Claude (Pro/Max)**: sign in on claude.ai, then paste the code it shows back into the app.
   - An API key for OpenAI, Anthropic, Google Gemini, Mistral, xAI, DeepSeek, OpenRouter, Groq, Together AI, Fireworks, Cerebras, or another OpenAI- or Anthropic-compatible server.

   Credentials and keys are stored in the database (keys are shown masked), reach the worker only on its stdin, and are never logged.

Data lives in the `recipe-data` volume at `/data/recipes.sqlite3`. `docker compose up` also starts the `embeddings` sidecar (llama.cpp with EmbeddingGemma 2; the first start downloads about 870 MB, then it uses about 2.5 GB of RAM on the CPU). It powers library search, video step moments, library folders, and dish-photo ranking, all on the host. Set `EMBEDDING_URL=` (empty) to turn those off; everything else keeps working.

## Using it

- **Add recipe**: write a dish idea, a recipe to recreate, recipe links, or a public Facebook Reel or Instagram post, in any mix. Without a video the AI provider researches the prompt (web search when `PI_SEARCH_ENABLED=true` and the provider has it). With a video, the importer reads it locally: `yt-dlp` fetches the caption and video, `ffmpeg` extracts 1 Hz, 384 px frames, `faster-whisper` transcribes the speech, and lightweight RapidOCR ONNX models read on-screen text. The **video cleaner** (the active provider unless Settings picks another) keeps only recipe facts before the recipe model sees them. Nothing is saved until you confirm the draft preview, which you can alter as often as you like.
- **Video extras**: imports offer dish-photo candidates scored from the video's frames, and match every step to its moment in the video (time and stills on the draft, card, and chart). `THUMBNAILS_ENABLED=false` skips the photos; **Settings → Video step moments** switches the moments off.
- **Recipes**: one ingredient list at the top, with each step's exact amounts under it. Tap any block to edit it; add, remove, or move blocks; scale servings; switch to the cooking-flow chart with timers. Every edit is kept as a version, and notes (text or a photo) can be added to the recipe or one version.
- **Recipe chat**: above the ingredients, it answers questions about a recipe and proposes changes, listed exactly under **Accept** and **Deny**; a recipe changes only when you accept.
- **Search and folders**: search matches by meaning (BM25 word search when the sidecar is missing or chosen under Developer tools), and the library can be filed A to Z, by dish folder, or by cuisine.
- **Groups**: in **Settings → Group**, invite someone by email (the link works once, for 7 days; without `RESEND_API_KEY`, Settings shows the link to send yourself). Members share chosen recipes read-only and can save a copy, and each member can let others generate with their AI logins while those have none of their own.
- **Password recovery**: with `RESEND_API_KEY` and `PUBLIC_BASE_URL` set, **Settings → Account → Recovery email** adds an address (verified by an emailed link, or by the group invite sent to it), and the sign-in page offers **Forgot password?**, which emails that address a one-hour reset link. Without them, only the signed-in password change exists.
- **Display**: **Settings → Display** switches a browser between colour and e-ink; Automatic picks e-ink on a Kindle.

Video import is best-effort: Meta may require a login or block datacenter addresses. `MEDIA_COOKIES_FILE` can point at a locally mounted yt-dlp cookies file (never commit it). Imports analyse at most the first five minutes, download at most 60 MiB, and run one at a time. Whisper uses the `base` model (`MEDIA_WHISPER_MODEL`); `MEDIA_WHISPER_TASK=translate` renders non-English speech as English. Whisper models download once into `/data/media-models`; the OCR models are bundled in the image. **Settings → Media extraction debugger** runs the extractor on up to five URLs and shows every phase, OCR frame, and cleaner verdict.

## Backups and restoring

The app keeps C SQLite online backups in `BACKUP_DIR` (default `/data/backups`): `recipes-<counter>.sqlite` files (mode 0600) with a small JSON manifest beside each. Names sort by their running counter, not by date. A backup is due after 24 hours of uptime when the newest counter has no successor, or at startup when the newest is older than 24 hours or lies in the future; a start also takes a backup before a pending migration. A backup never starts when free space is below three times the database size, and one folder lock allows only one backup at a time; `--backup-now` waits up to 60 seconds for it. Before applying a pending migration the app takes a backup; if that backup fails it refuses to start without touching the database. A fresh, empty database needs no backup.

Rotation is one pure rule over `(counter, date)`: keep the 3 newest by counter always, the newest backup of each of the 14 most recent distinct UTC dates (ordered by counter, not the clock), the first backup of each of the 12 most recent distinct months, and the pinned copy; at most 30 files remain. Everything else is deleted only after the new backup is written, checked and synced to disk. `ok` is reported only if the new backup still exists after rotation.

Each backup manifest records the counter it was compared with. Any comparison not yet recorded is performed at startup and before every rotation, in counter order, and no file is deleted while a comparison is owed.

```sh
# Manual backup of the database into BACKUP_DIR.
docker compose exec recipes /usr/local/bin/kindle-recipes --backup-now /data/recipes.sqlite3
```

Each manifest holds per-recipe content hashes (title, description, blocks, sources, dish photo, servings, times, plate name and folder) with `updated_at`, and ids of versions, notes, chat messages and accounts with hashes for note text/photos, version text and chat text. Legitimate changes that do not bump `updated_at` (photo upload/replace/remove, folder pinning) and legitimate version/chat text updates from known app or sync paths are recorded in the `sync_changes` ledger added by migration 0100; deletions are recorded in `sync_deletions`. If a later sound backup shows an id missing without a deletion row, changed content while `updated_at` is unchanged without a matching `sync_changes` row, or changed version/chat text without one, it is still kept; `/healthz` shows `backup: "warning"`, the log names the counts and ids (never content), and the backup before the first unresolved change is pinned so rotation never removes it. While a pin stands every later warning lists all unresolved findings (old and new). `backup_at` is the date of the last good backup. The warning names `kindle-recipes --backup-accept`. A damaged or non-UTF-8 `.state` file never stops backups or `--backup-accept`: state is rebuilt from the manifests, the oldest backup in doubt stays pinned, and a warning is logged. A previous backup without a manifest has its manifest rebuilt from that backup file itself. An unsound copy is deleted at once and reported as a failed backup.

Backups cannot detect a loss that the app's own code deliberately deletes and records in `sync_deletions` (for example deleting a recipe, version, note, chat message or account through the app), nor a loss followed by an edit of the same recipe before the next backup because the edit changes `updated_at` and vouches for the recipe's new content. A wrong DELETE executed by the app's own SQL is also recorded in `sync_deletions` as intended and is not warned about; the older copies are the protection. In the daily backup, `sync_deletions` and `sync_changes` rows older than 400 days that no kept manifest needs are pruned, and kept manifest counts are adjusted. Existing foreign key orphans are logged with table and count and do not block an upgrade or backup; integrity damage stops a backup, and integrity damage or orphans newly created by a migration stop it and roll back.

To restore a backup from the repository's compose setup (the commands below use the compose project in the current directory; use `-p NAME` if your deployment has a non-default project name):

1. Stop the app: `docker compose stop recipes`.
2. Pick a snapshot (the highest counter is newest) and note its filename:
   ```sh
   docker compose run --rm --no-deps recipes sh -c 'ls -1 /data/backups/recipes-*.sqlite | sort'
   ```
3. Keep the current database in case:
   ```sh
   docker compose run --rm --no-deps recipes sh -c 'cp /data/recipes.sqlite3 /data/recipes.sqlite3.before-restore'
   ```
4. Remove stale write-ahead files and copy the chosen snapshot (use its filename from step 2) into place:
   ```sh
   snap=recipes-000000000042.sqlite
   docker compose run --rm --no-deps -e snap="$snap" recipes sh -c 'rm -f /data/recipes.sqlite3-wal /data/recipes.sqlite3-shm && cp "/data/backups/$snap" /data/recipes.sqlite3 && chmod 600 /data/recipes.sqlite3'
   ```
5. Start the app: `docker compose start recipes`.
6. Compare the restored database with the stored manifest:
   ```sh
   docker compose exec recipes /usr/local/bin/kindle-recipes --backup-now /data/recipes.sqlite3
   ```
   A restored older database warns with the missing ids and pins the backup from before the restore; `/healthz` shows `backup: "warning"`.
7. Check the restored recipes, then accept this as right now:
   ```sh
   docker compose exec recipes /usr/local/bin/kindle-recipes --backup-accept
   ```
   This clears the warning and unpins the old copy; `/healthz` returns to `backup: "ok"` and later backups compare against the restored state. If the restored snapshot was already the newest state there is no warning; `--backup-accept` is still safe.

### Cutover and going back after 0100

Migration `0100_portable_sync_triggers.sql` adds the portable sync triggers, the `sync_deletions` and `sync_changes` ledgers (including photo, filing, step-ingredient, version and chat change rows) and the `sync_photo_index_doc` index this Blood build uses. The planned cutover order is **first Rust with 0100, then Blood**:

1. Take a checked backup and confirm the live database is below 0100 before stopping the old app:
   `docker compose exec recipes python3 -c "import sqlite3; print(sqlite3.connect('/data/recipes.sqlite3').execute('SELECT MAX(version) FROM _sqlx_migrations').fetchone()[0])"`
   (it must answer `34`, not `100`).
2. Stop the old app, start **one** Rust build whose embedded migrations contain the same `0100_portable_sync_triggers.sql` (`VersionMissing(100)` otherwise), let it apply the migration, and stop it.
3. Check the database is at migration 100, then start this Blood build. If Blood refuses a database still at 34, its startup message names this exact order: start a Rust build with 0100 first, then start Blood.

An older Rust build refuses to open a database that has migration 0100 (`VersionMissing(100)`). To go back to the Rust app after Blood has started, take a checked backup first, stop Blood, and run a Rust build whose embedded migrations include the same 0100 (same checksum) and that understands those tables and triggers. If only an older Rust build is available, restore a backup taken before 0100 was applied instead.

## Deployment note

Passwords are stored only as Argon2 hashes, and the database keeps only the hash of each session token. Session cookies are `HttpOnly` but not `Secure`, because the app serves plain HTTP: put a TLS proxy in front of anything beyond a trusted LAN, and set `TRUST_PROXY_HEADERS=true` behind a proxy that sets `X-Forwarded-For`, so the sign-in limits see client addresses. Failed sign-ins are limited per address and per username, and any signed-in user can create accounts (10 an hour per address). Finish setup before exposing the server: `/setup` is open until the first account exists.

The HTTP server accepts at most 32 request header fields (including `Host` and `Connection`) and an 8 KiB request head; a larger request gets `431 Request Header Fields Too Large` (body `Request Header Fields Too Large` and a newline) and the connection closes, both directly and through a proxy. Measured request heads with Chromium, Firefox and WebKit, plus Chromium with a Kindle 3 user agent (no physical Kindle was available), were: direct 419–836 bytes / 7–9 fields; behind Traefik 574–991 bytes / 12–14 fields; behind Cloudflare Tunnel and Traefik 934–1529 bytes / 23–28 fields (HTTPS adds client hints and `Sec-Fetch-*`). Cookies stay small: `recipe_session` is 58 bytes for one account; `recipe_session` plus `recipe_accounts` is 383 bytes with eight accounts in one browser (the app keeps at most seven other accounts). The head is well under 8 KiB, but the largest case is 28 of 32 fields, so a deployment that adds more proxies or headers should drop unused ones in Traefik. This Traefik 3.2 middleware was tested (an empty value removes the header; keep `Cf-Connecting-IP`, `X-Forwarded-For` and `X-Real-Ip`):

```yaml
http:
  middlewares:
    trim-request-headers:
      headers:
        customRequestHeaders:
          Sec-CH-UA: ""
          Sec-CH-UA-Mobile: ""
          Sec-CH-UA-Platform: ""
          Sec-CH-UA-Full-Version-List: ""
          Priority: ""
          Cdn-Loop: ""
          Cf-Ew-Via: ""
          Cf-IPCountry: ""
          Cf-Ray: ""
          Cf-Visitor: ""
          Cf-Warp-Tag-Id: ""
          Cf-Worker: ""
          Accept-Language: ""
          Referer: ""
```

Attach it to the router in front of the app (`middlewares: [trim-request-headers]`); if there is no Cloudflare in front, omit the `Cf-*` entries. With that middleware the Cloudflare+Traefik requests keep at most 17 fields and 1,160 bytes (the 8-account Chrome case goes from 1,510 bytes / 28 fields to 1,141 bytes / 17).

## Third-party notices

Third-party code in this repository and the production Blood image — including the `html_template` template engine (MIT, Copyright (c) 2026 Grier Johnson), `bqr`, Blood and its packages, htmx, fonts and the Python/Debian runtime — is listed with its licences in [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES).

## Verification

Run the tests in throwaway containers so the host needs no toolchain:

```sh
docker run --rm -v "$PWD":/src:ro -e CARGO_TARGET_DIR=/tmp/target rust:1.88-slim sh -c \
  'apt-get update -qq && apt-get install -y -qq ffmpeg >/dev/null && rustup component add rustfmt clippy >/dev/null && cp -r /src /work && cd /work && cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test'
docker run --rm -v "$PWD":/src:ro node:22.23.4-bookworm-slim sh -c \
  'cp -r /src /work && cd /work && npm ci && npm test && npm run typecheck && npm run build:web'
```

Then run the stack, connect a provider, visit `/healthz`, add a recipe, edit and reorder its blocks, and import a public video such as `https://www.instagram.com/p/DZNQT3Pt3Ja/`.
