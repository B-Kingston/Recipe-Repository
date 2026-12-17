# Library sync: plan

Status: proposal. Nothing here is built yet.

## Goal

An account's own library stays the same on every device it links, with no account
data on the device beyond what it already holds. Two kinds of **hub**, one protocol:

1. **Self-hosted hub.** The Axum server already holds the library. Android links to
   it with a device token. Costs nothing. Reached off the LAN through Cloudflare
   Tunnel.
2. **Cloud hub.** An opt-in central service on Cloudflare (Worker, one SQLite
   Durable Object per account, R2 for photos). Sign-in by an emailed code, **and the
   email address is never stored.** The data is end-to-end encrypted, so the hub
   only ever holds ciphertext. Android and the self-hosted server can both link to
   it.

Each replica (Android, a server account) links to **at most one hub** at a time.
A server account that links to the cloud can still be a hub for its own Android
devices. The changes then pass through Android → server → cloud. That works because
each link is its own replica relationship with its own revisions (see "Bridging").

### Not synced

- AI logins, endpoint and search keys, and every `app_settings` key. They
  never leave a device. Sync is recipe data only.
- Drafts, chat answers still running (`pending`), media runs, thumbnail
  candidates, moments, embeddings, search index. These are temporary or derived,
  and each replica rebuilds them.
- Groups, invites, `shared`, other members' recipes. They exist only on the server.
  A group's shared recipes are a possible later read-only kind.
- Display mode, folder layout preferences.

## Documents

Sync moves **documents**. Each one has a UUID (the existing row ids are already
`Uuid::new_v4()` on the server and `String` UUIDs in Room, so the IDs carry over
unchanged), a `kind`, and a JSON body. The body schema is `sync/v1`. It reuses the
`transfer.rs` field names wherever they already exist, so `RecipeTransfer.kt` and
`transfer.rs` keep one vocabulary.

| kind | Holds | Mutable | Merge rule |
|---|---|---|---|
| `recipe` | title, plateName, description, servings, servingChoices, prep/cook minutes, folder, cuisine, ingredients (with block ids), steps (with block ids and step ingredients), sources, chartJson, photo blob id, createdAt, updatedAt | yes | see "Conflicts" |
| `version` | recipeId, number, label, snapshot, createdAt | no | union by id; renumber clashes |
| `note` | recipeId, version number, body, photo blob id, chatMessageId, createdAt, updatedAt | yes | newest `updatedAt` wins |
| `chat` | recipeId, role, content, status (`done`/`failed`/`needs_settings` only), changeLabel, changeState, proposal, proposalBase, sources, createdAt | only `changeState` | `applied`/`discarded` beat `ready` beat `''` |

Photos (dish photo, note photos) are **blobs**: immutable bytes stored apart from
documents and referenced by id. A document lists the blobs it references in plain
metadata (`blobs: [...]`) so the hub can count references and collect unused ones
without reading the body.

A deleted document is a **tombstone**: same id, `deleted: true`, no body. A recipe
deletion is sent as the recipe's tombstone plus tombstones for its versions,
notes and chat messages, all in one batch.

### Rules every replica follows when it applies a document

- Keep the document's `updatedAt` as `recipes.updated_at`. Do not stamp a new one.
  The chat's stale-proposal check (`proposal_base` vs `updated_at`) and the
  search index then agree across replicas.
- Server: an applied recipe change calls `invalidate_chart` only when the
  document's `chartJson` is empty, calls `moments::spawn_recipe_refresh`, and lets
  the search index pick up the new `updated_at`.
- Version numbers stay monotonic (`recipe_version_counters` / its Room twin are
  raised to the largest number seen).
- A document is checked with the same validators as import (`transfer::checked`,
  `checked_versions`, `checked_notes`, `checked_chat`, and their Kotlin twins). A
  document that fails is left out and reported. It never reaches the tables.

## Change tracking: triggers and a local sequence

Every replica needs to know "what changed since X" without auditing every
handler. Add a per-replica counter and SQLite triggers. Handlers stay untouched,
so the AGENTS.md invariants about mutators don't grow new duties.

Server migration `0030_sync.sql` (Room gets the same in schema v3):

```sql
CREATE TABLE sync_counter (id INTEGER PRIMARY KEY CHECK(id = 1), seq INTEGER NOT NULL);
INSERT INTO sync_counter VALUES (1, 0);

-- One row per synced document, kept by triggers.
CREATE TABLE sync_docs (
  doc_id TEXT PRIMARY KEY NOT NULL,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,  -- server only
  kind TEXT NOT NULL CHECK(kind IN ('recipe','version','note','chat')),
  recipe_id TEXT NOT NULL,
  seq INTEGER NOT NULL,          -- local sequence of the last change
  deleted INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX sync_docs_feed ON sync_docs(user_id, seq);
```

Triggers on `recipes`, `recipe_blocks`, `recipe_step_ingredients`,
`recipe_sources`, `recipe_versions`, `recipe_notes`, `recipe_chat_messages` bump
the counter and upsert the owning document's `sync_docs` row (a block change bumps
its recipe). `AFTER DELETE` on `recipes`, `recipe_versions`, `recipe_notes`, and
`recipe_chat_messages` marks the row `deleted = 1` instead of removing it, so the
tombstone survives the cascade. Chat rows with `status = 'pending'` are skipped by
the trigger's `WHEN` clause and picked up when they settle.

Only the counter decides what changed. `updated_at` doesn't, because folder and
cuisine pins deliberately leave `updated_at` alone but still have to sync.

`user_id` has `ON DELETE CASCADE`, so `delete_user` and `OWNED_TABLES` need no
change. A test should still check that `sync_docs` and every other new table is
emptied by account deletion.

Tombstones are pruned after 180 days. A replica asking for changes older than the
oldest kept tombstone gets `reset: true` and does a full pull (see Protocol).

## Protocol (`/v1`, the same on both hubs)

JSON over HTTPS, `Authorization: Bearer <device token>`. No cookies, so the
endpoints sit outside `auth_middleware` and `same_origin_only` (a bearer token
can't be sent by another site's form).

```
GET  /v1/changes?since=<rev>&limit=500
  200 { "docs": [ { "id", "kind", "rev", "deleted", "blobs": [...], "body" } ],
        "next": <rev>, "more": bool, "reset": bool }

POST /v1/push
  { "docs": [ { "id", "kind", "baseRev", "deleted", "blobs": [...], "body" } ] }
  200 { "revs": { "<id>": <rev>, ... }, "next": <rev> }
  409 { "conflicts": [ { "id", "rev", "deleted", "blobs", "body" } ] }
  -- all or nothing: one batch is one transaction (begin_write / one DO call)

HEAD /v1/blobs/{id}      200 or 404
PUT  /v1/blobs/{id}      upload (idempotent; hub checks the id)
GET  /v1/blobs/{id}

GET  /v1/live            WebSocket; the hub sends {"next": rev} after each push
                         (cloud: hibernating socket; self-hosted: SSE is enough)

DELETE /v1/device        revoke this token
```

- `rev` is assigned by the hub: one increasing number per account. On the
  self-hosted hub it's simply the server's `sync_docs.seq`. `baseRev` is the rev
  the replica last saw for that doc, `0` for a new one.
- A push is accepted only if every `baseRev` matches the hub's current rev.
  Otherwise nothing in the batch is written and the hub returns the conflicting
  docs.
- Blobs go up before the push that references them. The hub refuses a push that
  references a missing blob (`422`).
- A new recipe version is always pushed **in the same batch** as the recipe
  change that made it, conditional on the recipe's `baseRev`. A clash between
  version numbers therefore always shows up as a recipe conflict, and the client
  sorts both out together.

### Client loop (Android, and the server as a cloud client)

Per link, the replica keeps `link_state(hub, last_rev)` and per document
`link_docs(doc_id, hub_rev, applied_seq)`:

1. **Pull** `changes?since=last_rev` until `more = false`. Apply each doc in one
   write. Then set `applied_seq` to the local `seq` that the write itself just
   produced. That stops the replica's own triggers from making a pulled doc look
   like a local change (no echo).
2. **Push** every doc whose local `seq > applied_seq`, upload missing blobs first,
   in batches of up to 100 docs or 4 MB.
3. On **409**: merge each conflict (below), apply the result locally, push again.
   Give up after 3 rounds and show "Sync is busy, will retry".
4. Trigger points: app start/resume, 5 s after a local change (debounced), a
   `/v1/live` message, and a periodic WorkManager job (15 min) on Android. The
   server runs one background task per linked account.

### Conflicts

The client merges, never the hub. The cloud hub can't read the documents, and this
keeps the two hubs the same.

- **recipe, both sides changed:** the side with the newer `updatedAt` becomes the
  live recipe. The other side's content is kept as a new **version** labelled
  "From another device". Nothing is lost silently, and it uses version history the
  app already shows.
- **recipe edited on one side, deleted on the other:** the edit wins and the
  recipe comes back. Losing an edit is worse than having to delete twice.
- **version number clash** (two devices both made v4): versions that exist only
  on the losing replica get numbers above the hub's highest. The replica's own
  notes that pointed at the old numbers are updated to match. Version numbers on
  the hub never change, so a number never comes to mean different data (the rule
  from `0013_recipe_versions.sql` holds).
- **note:** the newer `updatedAt` wins. An edit beats a delete.
- **chat:** union by id. `changeState` goes by the precedence in the Documents
  table. A proposal accepted on one device shows as accepted everywhere. Accepting
  on a second device is refused by the existing stale check because
  `updated_at` now agrees.

The merge rules live in Kotlin (`domain/sync/Merge.kt`) and Rust
(`src/sync/merge.rs`). Both test suites run the same **fixtures** in
`sync/fixtures/*.json`: base, local, remote, expected. They're pure functions with
no I/O.

### Bridging

Android ⇄ server (hub) ⇄ cloud (hub). The server's tables are the meeting point. A
doc pulled from the cloud bumps the server's `seq`, so it shows up in the server's
own `/v1/changes` for Android. A doc pushed by Android bumps `seq` too, so the
server's cloud client pushes it on. Each hop keeps its own `link_docs`, so revs
from different hubs never get mixed up. Conflicts are settled at whichever hop
meets them.

## Part 1: the self-hosted hub (Axum)

### Linking a device

Two ways in, both producing a **device token** (32 random bytes, base64url; only
its SHA-256 is stored, like `sessions`):

- **Address and 4-digit code (preferred).** Settings → "Devices" → *Link a
  device* shows the server address, a 4-digit code valid for 10 minutes, and a
  QR code holding both (`rrhub:1:<base URL>#<code>`). On the phone, either scan
  the QR (ML Kit barcode scanning) or type the address and the code.
  `POST /v1/pair {code, deviceName}` returns the token. No password is typed on
  the phone. The guessing limits for such a short code are in
  `sync/SCHEMA.md`.
- **Server address + password.** `POST /v1/login {username, password,
  deviceName}`, under the existing `RateLimits` sign-in limits.

Migration additions:

```sql
CREATE TABLE sync_devices (
  id TEXT PRIMARY KEY NOT NULL,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  token_hash TEXT NOT NULL UNIQUE,
  name TEXT NOT NULL,
  created_at TEXT NOT NULL,
  last_seen_at TEXT NOT NULL
);
CREATE TABLE sync_pair_codes (
  code_hash TEXT PRIMARY KEY NOT NULL,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  expires_at TEXT NOT NULL
);
```

Settings lists devices with their last sync and a Remove button. `reset_password`
and "sign out everywhere" also revoke device tokens. A password change is how
someone cuts off a lost phone.

### Code layout

- `src/sync.rs`: `/v1` routes, the bearer middleware, building documents from
  tables and applying them, pairing, the devices section of Settings. Its queries
  live here because it owns `sync_*`. Recipe-table writes go through accessors in
  `recipes.rs`.
- `src/sync/merge.rs`: pure merge functions, used only by the cloud client.
- `AppError` gains `SyncConflict(Vec<…>)` (409 JSON), `SyncUnauthorized` (401),
  `SyncReset`. There is still one enum and one `IntoResponse`. `/v1` errors are
  JSON, not the HTML error page.
- Templates: one Settings block, `#devices`, flashes via `flash_redirect`.

### Reaching it away from home

- **Cloudflare Tunnel** (`cloudflared` as a compose service, free): HTTPS at a
  hostname with no open ports. Put Cloudflare Access only on the browser paths, or
  not at all. Access in front of `/v1` would turn away the app.
- On the LAN over plain HTTP, the token can be sniffed, just like today's session
  cookie. Android's network config allows cleartext only to the exact host the
  user entered, and shows "This connection isn't encrypted" for `http://`.

## Part 2: the cloud hub (Cloudflare)

### Pieces

| Piece | Role | Free plan |
|---|---|---|
| Worker | `/v1` API, sign-in, routing | 100k requests/day, 10 ms CPU per request |
| Durable Object `Identity` (one per email HMAC) | sign-in codes, attempt limits, points at an account | SQLite DOs are on the free plan |
| Durable Object `Account` (one per account) | `docs`, `devices`, `blobs` refcounts, rev counter, live sockets | 5 GB SQLite total |
| R2 bucket | encrypted blobs under `acct/<accountId>/<blobId>` | 10 GB, 1M writes, 10M reads/month, free egress |
| Resend | sends the sign-in code | 3,000/month, 100/day |
| Turnstile (optional) | bot check on `/v1/auth/start` | free |

The free plan works for testing. Free limits are **daily, and stop working when
hit** (until the 00:00 UTC reset), so anything other people depend on should be
on the $5 Workers Paid plan. On that plan this workload is well inside the
included usage until thousands of active users. Photos dominate storage: at about
150 KB each, 1,000 accounts × 200 recipes ≈ 30 GB of R2, about $0.40/month
over the free 10 GB at the 2027 price.

CPU stays under 10 ms because the Worker does no cryptography beyond one
HMAC-SHA256 and one SHA-256 per request. Encryption is all on the clients, and
Resend and R2 calls wait on the network, not the CPU.

### Sign-in without storing the email address

```
POST /v1/auth/start   { "email" }                -> 202 always
POST /v1/auth/verify  { "email", "code", "deviceName" } -> { "token", "isNew" }
```

1. The Worker normalises the address (trim, lowercase; dots and `+tags` kept) and
   computes `idKey = HMAC-SHA256(EMAIL_PEPPER, address)`. `EMAIL_PEPPER` is one
   fixed Worker secret, set once and never rotated.
2. `Identity` DO `idFromName(idKey)` stores `SHA-256(code)` for an 8-digit code
   with a 10-minute expiry and 5 tries. It also applies the per-address limit (5
   codes/hour). A per-client-address limit (20/hour) lives in a small `Limiter` DO
   keyed by IP (/64 for IPv6).
3. The Worker sends the code through Resend, **then drops the address.** It
   answers 202 whether or not an account exists, and logs nothing about the
   address or the code. Workers Logs and `console.log` never see either.
4. `verify` recomputes `idKey`, checks the code in the `Identity` DO, and creates
   or finds the `accountId` (random UUID) the identity points to. It issues a
   device token `base64url(accountId) "." base64url(32 random bytes)`. The
   `Account` DO stores only the SHA-256 of the secret part. The first part lets
   the Worker route straight to the right DO with no global lookup table.

The level of indirection, identity → random `accountId`, is what makes the rest
possible without the address:

- **Changing email:** signed in, verify a code for the new address. A new
  `Identity` points at the same account, and the old one is deleted.
- **No pepper rotation.** There is one pepper and no versioning. If it ever has
  to change (it leaked), every identity stops matching. Linked devices keep
  syncing, because they authenticate by token, not by address. A user re-attaches
  their address from any linked device with the same flow as changing email. An
  account with no linked device left can't be reached again; it is deleted after
  a year without any sync.
- **Recovery:** there's no password, so signing in again is recovery.

#### What "not stored" does and doesn't cover

- **We store none.** The DOs hold a keyed hash. Without the pepper, a copy of
  the database doesn't reveal or confirm any address. With the pepper (a stolen
  Worker secret too), an attacker could test a list of guessed addresses. Under
  GDPR that keyed hash still counts as pseudonymous personal data, so account
  deletion must remove it.
- **Resend keeps every sent email**, recipient, subject and body, for **30
  days** on all non-Enterprise plans, and there's no API to delete one early.
  Addresses that bounce or complain stay on Resend's suppression list
  indefinitely. The privacy note should say so plainly. Keep the email minimal:
  subject "Your Recipe Repository code", body the code and "If you didn't ask,
  ignore this". No account details.
- **Consequences:** we never email users, and there is deliberately no opt-in
  to be contacted either. That rules out shutdown notices,
  breach notices, and "your account is unused". Instead, `GET /v1/account` carries a
  `notice` field that clients show. Devices remember the address they signed in
  with, locally only, so Settings can show "Signed in as …".

### End-to-end encryption

- The first device makes a random 256-bit **library key**. Every document body is
  encrypted with AES-256-GCM (random 96-bit nonce, AAD = `docId | kind`, so a body
  can't be moved to another document). Blobs are encrypted the same way. Their id
  is `HMAC-SHA256(libraryKey, plaintext)`, so identical photos are stored once per
  account and are invisible across accounts.
- The hub sees: doc ids, kinds, revs, sizes, deleted flags, blob ids, and
  timestamps of requests. It never sees titles, ingredients, notes, chat, or
  photos.
- **Getting the key onto a new device**, two ways:
  - *From a linked device* (preferred): it shows a QR code with the key, wrapped
    under a one-time code. Nothing to remember.
  - *Sync passphrase*: the key is also stored on the hub wrapped with
    Argon2id(passphrase) (Rust `argon2`, Android a pure-Kotlin or BouncyCastle
    Argon2; the Worker only stores the blob). This is optional. Setup asks for it
    with "Without it, losing all your devices loses the cloud copy. Your devices
    keep their own copy either way."
- AES-GCM is available on every client: Android `javax.crypto`, Rust `aes-gcm`
  (or `ring`), and WebCrypto if a web client is ever wanted.
- The self-hosted server, as a cloud client, keeps the library key in its own
  database (`cloud_links.library_key`). That's no worse than how it already holds
  AI credentials.

### Account DO schema

```sql
CREATE TABLE docs (id TEXT PRIMARY KEY, kind TEXT, rev INTEGER, deleted INTEGER,
                   blobs TEXT, body BLOB, updated_at TEXT);
CREATE INDEX docs_rev ON docs(rev);
CREATE TABLE blobs (id TEXT PRIMARY KEY, size INTEGER, refs INTEGER, created_at TEXT);
CREATE TABLE devices (id TEXT PRIMARY KEY, token_hash TEXT UNIQUE, name TEXT,
                      created_at TEXT, last_seen_at TEXT);
CREATE TABLE identities (id_key TEXT PRIMARY KEY);     -- email HMACs, for account deletion
CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT);  -- rev counter, wrapped key, quota
```

Pushes are one `transactionSync` call. The DO handles one request at a time, so
there are no races between devices. Blobs whose `refs` reach 0 are deleted from R2
by a DO alarm after 24 hours, which leaves room for a push that's mid-flight.

Quotas per account (to keep the service bounded): 20,000 docs, 2 GB of blobs,
4 MB per document, 10 MB per blob, 2,000 pushes/day. Clients show the hub's 413
or 429 as "Cloud storage is full" or "Sync paused until tomorrow".

### Deleting the cloud account

Any linked device can delete the whole cloud account through the Delete control
(see "Delete control" below). There's no emailed code, no passphrase, and no
waiting period: holding a linked device's token is enough, just as it's enough to
read or overwrite every recipe.

`DELETE /v1/account` (device token):

1. In one `transactionSync`, the `Account` DO marks itself deleted and drops its
   `docs`, `devices` and `meta`, including the wrapped library key. From then on
   every token gets `410 Gone { "code": "account_deleted" }`.
2. It deletes every `Identity` that points to it. The `Account` DO keeps the
   `idKey`s of its identities in a small `identities` table for this. They're
   hashes, never addresses. Signing in with that email afterwards starts a new,
   empty account.
3. An alarm deletes the `acct/<accountId>/` prefix in R2 in batches, retrying
   until the prefix is empty, then calls `deleteAll()` so the object stops
   existing.
4. It answers `200` as soon as step 1 commits. The cloud copy can't be read from
   that moment on, even while R2 is still being emptied.

Clients:

- Every *other* linked device, on its next request (`410`), **unlinks and keeps
  its local library.** It shows "Your cloud account was deleted. Recipes on this
  device are kept." A deletion never wipes another device; only the device where
  the control was used may delete its own library, and only when asked to.
- Deleting a self-hosted server account (`delete_user`) does **not** delete the
  cloud account, because other devices may still use it. It only revokes that
  server's token (`DELETE /v1/device`), best effort, and the `cloud_links` rows go
  with the cascade. The cloud account delete button is on the Cloud sync block, a
  separate thing.

What's left afterwards: nothing in Cloudflare. Resend's 30-day log of the sign-in
emails stays (see above), and the privacy note says so.

### Repo layout and tooling

`cloud/`: TypeScript Worker (`wrangler.jsonc`, `src/worker.ts`,
`src/account.ts`, `src/identity.ts`, `src/limiter.ts`), tests with
`@cloudflare/vitest-pool-workers`. It runs in the pinned `node:22.23.4` image, so
the rules for `pi/` apply (erasable syntax, pinned versions). Deployed with
`wrangler deploy` from Docker, with secrets (`EMAIL_PEPPER`, `RESEND_API_KEY`,
`TURNSTILE_SECRET`) set by `wrangler secret put`. It has its own `fdka`-style
deploy script, gitignored like `deploy.sh`.

## Delete control (cloud only; Android and the web, the same design)

Deleting synced data only ever applies to the **cloud** hub. A *My server* link
has no delete control: Android shows just *Sync now* and *Unlink*, and deleting
the server account stays on the server's own Settings. Unlink (stop syncing,
delete nothing) stays its own button for both kinds of link.

When linked to the cloud, the bottom of the sync settings has a **Delete…**
button (error colour). It opens a panel with:

1. A **three-stop slider pill**, full width, with a thumb that sits on one of
   three labelled stops:
   - **Stop 1 (left, the default): "Unlink and delete cloud"** deletes the cloud
     account for all devices and unlinks. Everything on this device is kept.
   - **Stop 2 (middle): "Wipe this device only"** unlinks and wipes this
     device's library. The cloud account and every other device are untouched,
     so the user can sign in again here or anywhere else and pull everything
     back. The thumb and its label turn the error colour.
   - **Stop 3 (right): "Wipe this device and cloud"** deletes the cloud account,
     unlinks, and wipes this device's library too. Error colour, filled.
   The stops run from least to most destructive, left to right.
   The pill itself shows short labels, **Delete cloud**, **Wipe device** (web:
   **Wipe server**), and **Wipe both**, on one line; the full names above are
   what screen readers announce.
   Drag the thumb or tap a stop to move it. It always rests on a stop, never
   between them.
2. A **confirm pill centred beneath it** whose label follows the slider:
   "Delete cloud" at stop 1, "Wipe this device" at stop 2, "Wipe everything" at
   stop 3 (error filled). A quiet *Cancel* text button closes the panel.

That's two clicks for stop 1 (Delete…, confirm) and three for the others
(Delete…, slide or tap, confirm). The default is the stop that keeps local data.
A line under the pill says what happens to each side:

| Stop | This device | Cloud | Line under the pill |
|---|---|---|---|
| 1 | kept | deleted | "Recipes on this device are kept. The cloud copy is deleted for all your devices." |
| 2 | wiped | kept | "Recipes on this device will be deleted. Your cloud account stays, so you can sign in again any time." |
| 3 | wiped | deleted | "Recipes on this device and in the cloud will be deleted." |

Other devices always keep their recipes, and the panel says so.

"This device's library" means recipes, versions, notes, chat and photos. AI
logins, keys and other settings are kept.

**Stop 2 guard: don't strand the cloud copy.** The cloud data is end-to-end
encrypted, so it's readable only with the library key. If this is the account's
**only linked device and no sync passphrase is set**, wiping here would leave the
cloud copy unreadable forever. The hub reports both facts (`GET /v1/account` →
`{ devices, hasPassphrase }`). In that case stop 2's confirm pill is disabled and
the line reads "This is the only device that can unlock your cloud recipes. Set
a sync passphrase first." with a link to the passphrase setting. Offline, the
last known values are used; if they were never fetched, the guard applies.

Order matters, so a local wipe can never sync out as deletions:

1. **Stop the sync engine** for this link and wait for a running pull or push to
   finish (the engine's `Mutex` / the server task's lock).
2. **Stops 1 and 3: delete the cloud account** with `DELETE /v1/account`. If it
   fails (offline, 5xx), stop here, change nothing locally, and show "Couldn't
   reach the cloud. Nothing was deleted." `410` counts as success.
   **Stop 2: revoke this device** with `DELETE /v1/device`, best effort. Offline
   is fine; the token is forgotten locally anyway and can be removed later from
   another device's device list.
3. **Unlink:** forget the token and library key, and clear `link_state` /
   `link_docs` (server: `cloud_links`, `cloud_link_docs`).
4. **Stops 2 and 3:** delete the library in one transaction, then clear
   `sync_docs` so no tombstones linger. Android also deletes the photo files.
5. Show what happened: "Cloud account deleted. Recipes on this device are kept.",
   "Recipes deleted from this device. Your cloud account is untouched.", or
   "Cloud account and this device's recipes deleted."

Because the link is gone before step 4 runs, the triggers' tombstones from the
wipe have nowhere to go, and step 4 clears them anyway. That's what makes stop 2
safe: the wipe can't reach the cloud as deletions.

## Android

- Room v3 migration: `sync_counter`, `sync_docs`, triggers (the same SQL as the
  server's, minus `user_id`), `link_state`, `link_docs`.
- `sync/`: `SyncClient` (OkHttp, the protocol), `SyncEngine` (pull/push/merge loop,
  one `Mutex`), `Crypto` (AES-GCM, key wrap), `SyncWorker` (WorkManager periodic
  and one-shot), `domain/sync/Merge.kt` (pure, JVM-tested against the shared
  fixtures).
- Settings → **Sync**: *Off* / *My server* (scan QR or enter address and sign in)
  / *Cloud* (email → code → passphrase or scan key from another device). It shows
  the status line "Synced 2 min ago", "Offline", or a conflict count, plus
  *Sync now* and *Unlink*. Unlinking keeps the local library.
- **Delete…** (cloud links only) opens the Delete control (above) in a modal
  bottom sheet. The slider pill is a small custom composable: a rounded track
  with three labels, and a thumb that animates between them with the theme's
  spatial spring. It responds to drag and tap, snaps to the nearest stop on
  release, and fires a haptic tick on each stop. Semantics: a radio group of three
  options, so TalkBack reads "Unlink and delete cloud, selected, 1 of 3". The
  confirm pill is a centred `Button` (filled; `errorContainer` at stop 2, `error` at
  stop 3; disabled when the stop 2 guard applies). Each
  open resets to stop 1.
- The first link with a non-empty library on both sides doesn't wipe anything.
  Both libraries are merged by id. Recipes are never matched by title, because
  they have different ids, so a recipe imported into both shows up twice and the
  user can delete one.
- Device token and library key go in the existing `SecretStore` (Tink).

## Server as a cloud client

- Settings → **Cloud sync** block (per account): email → code → passphrase or key
  QR. `cloud_links(user_id PK REFERENCES users ON DELETE CASCADE, token,
  library_key, last_rev, status, last_error, synced_at)` plus
  `cloud_link_docs(user_id, doc_id, hub_rev, applied_seq)`, both cascading.
- One background task per linked account, started at boot and on linking, driven
  by `/v1/live`, with a 5-minute fallback poll. It's held to one run at a time per
  account (like the AI job sets) and dropped with the account's in-memory state on
  deletion.
- Logging follows the AI rules: log doc ids, counts and revs, never bodies,
  tokens, keys or the address.
- The Settings block's status and errors use the flash keys pattern.
- **Delete…**, the Delete control without JavaScript (Kindle): the button
  `GET /settings/cloud/delete` (`hx-boost="false"`) renders Settings with the
  panel in the Cloud sync block. The slider pill is **three radio inputs** (`scope=
  cloud` checked by default, `scope=local`, `scope=all`, in slider order) styled as one pill: the labels are the
  stops, and the "thumb" is the checked label's background, moved by
  `input:checked + label` CSS with a short transition. `eink.css` drops the
  transition and draws the thumb as a solid black fill with white text. Tapping a
  stop moves it with no script. The confirm pill is the form's submit
  (`POST /settings/cloud/delete`), centred beneath, with a *Cancel* link back to
  `/settings#cloud`. Without JS its label can't follow the slider, so it reads
  "Confirm" and the line under the pill (one per stop, shown by the same
  `:checked` CSS) says what will happen. `web/src` adds dragging and swaps the
  confirm label as a nicety. When the stop 2 guard applies, the page is
  rendered with the `local` radio disabled and the guard's message, and the
  handler checks the guard again with a fresh `GET /v1/account` (refusing with
  the same message). The handler accepts only `cloud`, `local` or `all`
  (anything else is 400), runs the steps, and answers
  `flash_redirect("/settings#cloud", "deleted_cloud" | "deleted_local" |
  "deleted_all")`. On the web, "this device's library" means
  this account's recipes on this server: the server account, its settings and AI
  logins stay. Deleting the server account itself remains the existing account
  deletion.
- At stops 2 and 3 the local wipe deletes `recipes` for the user in one `begin_write` (blocks,
  versions, notes, chat and photos go with the cascades, drafts by `user_id`),
  then that user's `sync_docs` rows. It also clears the group Share state with
  them, so other members simply stop seeing those recipes. Android devices linked
  to this server as their hub are left alone, the same as other cloud devices.
  Because `sync_docs` is cleared, no deletions reach them and they keep their
  copies.

## Phases

1. **Format and tracking.** `sync/v1` schema doc and fixtures. Server migration
   `0030_sync.sql` and Room v3 with triggers. Document build/apply on both sides,
   round-trip tested. Merge functions plus fixtures in Rust and Kotlin.
2. **Self-hosted hub.** `/v1` routes, devices, pairing, Settings block. Android
   Sync screen (My server), `SyncEngine`. End-to-end on the emulator against
   `minibuntu:3000`. Cloudflare Tunnel notes in README.
3. **Cloud hub.** `cloud/` Worker, Identity/Account/Limiter DOs, R2, Resend codes,
   quotas, account deletion. Tests in the Workers pool.
4. **Cloud clients.** E2EE in Android and Rust, key QR and passphrase, Android
   *Cloud* option, server Cloud sync block and background task.
5. **Polish.** `/v1/live` sockets, notices, tombstone pruning and `reset`,
   per-device revoke from either side, privacy note (including Resend's 30 days).

## Open decisions

- **Passphrase:** require it, or offer it as an option? Recommendation: optional,
  with the warning above.
- **Code or magic link** in the email: a code works the same on Android and
  servers and needs no App Links setup. Recommendation: code only.
- **Turnstile on `/v1/auth/start`:** needs a WebView step on Android. Leave it
  out until abuse shows up; the per-address and per-IP limits come first.
- **Shared group recipes** as a read-only kind for Android: later, self-hosted
  hub only.
- **Paid plan from day one** for the cloud hub, or start on free while testing.
