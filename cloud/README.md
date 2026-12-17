# Recipe Repository cloud hub

The Cloudflare Worker in this directory implements Part 2 of `SYNC.md`: the
opt-in cloud hub for end-to-end encrypted library sync. It serves the wire
contract in `sync/SCHEMA.md`.

- `src/worker.ts`: routing, `/v1/auth/start` and `/v1/auth/verify`, bearer token
  parsing, error JSON.
- `src/account.ts`: the `Account` Durable Object (one per account): documents,
  devices, blob refcounts, wrapped key, live WebSockets, quotas, deletion,
  24-hour blob GC, tombstone pruning and one-year inactivity cleanup.
- `src/identity.ts`: the `Identity` Durable Object (one per email HMAC): code
  hashes, expiry, 5 tries, per-address send limit and identity → account id.
- `src/limiter.ts`: the `Limiter` Durable Object (one per client address or
  IPv6 /64): 20 sign-in starts per hour.
- `test/`: Workers Vitest integration tests (Resend is mocked at the `fetch`
  level; no request reaches Resend or Turnstile).

## Local checks (Docker only)

From the repository root:

```sh
docker run --rm -v "$PWD/cloud":/app -w /app node:22.23.4-bookworm-slim \
  sh -c 'npm ci && npm test && npx tsc --noEmit'
```

`npm test` sets `SSL_CERT_FILE` to the small `test/ca.pem` fixture when the
container has no CA bundle (the slim image has none, and workerd refuses to
start without at least one root certificate). All outbound HTTP in tests is
intercepted, so this fixture is never used to validate a real connection. If
you run on an image with `ca-certificates`, set `SSL_CERT_FILE` to the system
bundle or leave the script's default.

The tests use `@cloudflare/vitest-plugin` (the current name of the package
formerly called `@cloudflare/vitest-pool-workers`) and Vitest 4.

## Cloudflare setup

`wrangler.jsonc` declares:

- SQLite-backed Durable Objects `Identity`, `Account` and `Limiter`, with
  migration tag `v1` (`new_sqlite_classes`);
- R2 bucket binding `BLOBS` → bucket `recipe-repository-blobs`;
- compatibility date `2026-12-16`;
- no committed secrets or non-secret vars.

Create the R2 bucket once (from the repository root):

```sh
docker run --rm -v "$PWD/cloud":/app -w /app \
  -e CLOUDFLARE_API_TOKEN -e CLOUDFLARE_ACCOUNT_ID \
  node:22.23.4-bookworm-slim \
  sh -c 'npm ci >/dev/null && npx wrangler r2 bucket create recipe-repository-blobs'
```

If you use another bucket name, update `r2_buckets[0].bucket_name` in
`wrangler.jsonc` before deploying.

### Secrets

All secrets are set with `wrangler secret put`; none belong in
`wrangler.jsonc`, `.dev.vars` in git, or the repository.

| Secret | Required | Purpose |
|---|---|---|
| `EMAIL_PEPPER` | yes | Fixed HMAC key for email → identity key. Set once and never rotate; see below. |
| `RESEND_API_KEY` | yes | Resend API token for the sign-in code email. |
| `RESEND_FROM` | yes | Verified sender, e.g. `Recipe Repository <codes@your.domain>`. |
| `TURNSTILE_SECRET` | no | If set, `/v1/auth/start` verifies `turnstileToken` with Cloudflare Siteverify and rejects with 403 `turnstile_failed` when it fails. Off by default. |

Set each secret interactively (repeat for each name):

```sh
docker run --rm -it -v "$PWD/cloud":/app -w /app \
  -e CLOUDFLARE_API_TOKEN -e CLOUDFLARE_ACCOUNT_ID \
  node:22.23.4-bookworm-slim \
  sh -c 'npm ci >/dev/null && npx wrangler secret put EMAIL_PEPPER'
```

For non-interactive provisioning, pipe the value into `wrangler secret put`
(`printf '%s' "$VALUE" | docker run --rm -i ...`). Never put secrets on a
command line that is logged.

`EMAIL_PEPPER` is deliberately unversioned: there is one fixed secret and no
rotation scheme. If it ever leaks or changes, every existing Identity stops
matching its email. Linked devices keep syncing because they use device tokens,
not email; a user re-attaches their email from a linked device through the
normal sign-in/change-address flow. An account with no linked device left is
unreachable and is cleaned up after a year without activity.

For local `wrangler dev`, create `cloud/.dev.vars` (gitignored) with the same
names, or let `wrangler dev` prompt/read them from your environment. Do not
commit it.

### Deploy

`wrangler deploy` applies the `v1` Durable Object migration and uploads the
Worker. The repository root ignores `cloud/deploy.sh` like `deploy.sh`; if
present it runs the same Docker command:

```sh
./cloud/deploy.sh
```

or directly:

```sh
docker run --rm -v "$PWD/cloud":/app -w /app \
  -e CLOUDFLARE_API_TOKEN -e CLOUDFLARE_ACCOUNT_ID \
  node:22.23.4-bookworm-slim \
  sh -c 'npm ci && npx wrangler deploy'
```

Deploy does not create R2 buckets or set secrets; do those once first. The
Worker is reachable on its `workers.dev` URL or a custom route/domain you attach
in Cloudflare. Check `GET /healthz` → `ok`.

## Behaviour and choices where the spec was open

### Sign-in

- `POST /v1/auth/start`: per-IP limit (20/hour) is checked first and is the only
  non-202 response (`429 { code: "rate_limited" }`). Email is trimmed and
  lowercased (dots and `+tags` kept), validated loosely, HMAC-SHA256'd with
  `EMAIL_PEPPER`, and used as `idFromName(idKey)` for the Identity DO. The
  Identity DO enforces 5 codes/hour per address silently (still `202 {}`, no
  email sent). A new code replaces the pending one; codes are 8 digits
  (`00000000`–`99999999`), stored only as SHA-256 hex, valid 10 minutes, 5 tries.
  Resend receives `from`, `to: [address]`, subject `Your Recipe Repository code`
  and a text body of the code plus `If you didn't ask, ignore this.`. The Worker
  drops the address and logs neither address nor code. Resend failures are
  swallowed (only the HTTP status is logged) so `start` still answers 202.
- `POST /v1/auth/verify`: recomputes the same idKey, hashes the submitted code
  and asks the Identity DO inside one `transactionSync`. A successful code is
  consumed, an existing identity returns its account, or a random UUID v4
  account id is assigned. The token is
  `base64url(accountId) "." base64url(32 random bytes)`; the Account DO stores
  only `hex(SHA-256(secret bytes))` in `devices.token_hash`. `isNew` means the
  identity was newly assigned an account.
- `TURNSTILE_SECRET` is optional. When set, the start JSON also accepts
  `turnstileToken`; Siteverify is called at
  `https://challenges.cloudflare.com/turnstile/v0/siteverify` with the remote
  IP.

### Protocol details

- Accepted document kinds are exactly `recipe`, `version`, `note`, `chat`.
  Document ids must be lowercase UUID v4; blob ids are 64 lowercase hex.
  `body` is stored and returned as the opaque string it arrives as; the Worker
  never base64-decodes it.
- `changes` returns each document's current row where `rev > since` (a document
  replaced by a newer revision appears only at its latest rev), ascending,
  `limit` capped at 500, `next` = largest returned rev or `since` when empty.
  Tombstones older than 180 days are pruned on `changes`; the highest pruned rev
  is remembered and `reset: true` is returned for `0 < since < prunedBefore`.
  `since=0` never asks for a reset.
- `push` is all-or-nothing in one `transactionSync`: envelope validation,
  missing-blob check (`422 { code: "missing_blob", blobs }`), baseRev conflict
  check (`409 { code: "conflict", conflicts }`), quotas, then writes. A `baseRev`
  of 0 is accepted for an absent doc or an existing tombstone; a nonzero
  `baseRev` must equal the current rev. Each doc in a successful batch gets one
  new global rev (`next` is the final rev); every doc in the batch counts as one
  push for the daily limit.
- Quotas (binary units): 20,000 live docs (tombstones are not counted), 2 GiB
  total blob bytes, 4 MiB per document body, 10 MiB per blob, 100 docs or 4 MiB
  per push batch, 2,000 accepted pushes per UTC day. All quota failures are
  `413 { code: "quota" }`; daily push limit is `429 { code: "rate_limited" }`.
- Blobs live in R2 at `acct/<accountId>/<blobId>`. A blob row starts at
  `refs = 0`; push updates refcounts from the envelope's `blobs` list without
  reading bodies. The `blobs.created_at` column records upload time and is reset
  to now whenever `refs` reaches 0; the DO alarm deletes due unreferenced objects
  from R2 in batches and then removes their rows and frees their bytes. The
  alarm also handles account deletion cleanup and one-year inactivity cleanup.
  A per-DO in-memory serial queue keeps fetch and alarm mutations from
  interleaving across R2 awaits.
- `GET /v1/account` reads `devices`, `hasPassphrase` (whether a wrapped key is
  stored) and `meta.notice`; `PUT/GET /v1/key` stores/returns the wrapped key
  object and validates the `WrappedKey` shape (algorithm, base64 lengths for
  salt/nonce and ciphertext size). `DELETE /v1/devices/{id}` and
  `DELETE /v1/device` remove device rows; live sockets for a revoked device are
  closed. Unknown device ids are idempotent `200 {}`.
- `GET /v1/live` uses the WebSocket Hibernation API (`ctx.acceptWebSocket`), tags
  each socket with its device id via `serializeAttachment`, and broadcasts
  `{"next": rev}` after every successful push. No initial message is sent on
  connect. Revoking a device or deleting the account closes its sockets.
- `DELETE /v1/account`: one `transactionSync` clears docs, blobs, devices and
  meta while retaining only `meta.account_id` and `meta.deleted = "1"` so the
  object can still answer `410 { code: "account_deleted" }` while cleanup is
  pending. It schedules an immediate alarm, deletes every Identity named in
  `identities`, and returns `200 {}`; the alarm retries identity deletion and
  deletes the `acct/<id>/` R2 prefix in 1,000-key batches, then calls
  `deleteAll()`. An empty Account DO (no `account_id`) also answers 410 for
  tokens, so an old token still sees `410 account_deleted` after `deleteAll()`
  has removed the object instead of racing into a 401.
- An account whose `last_active_at` (updated at most once a day on
  authenticated requests and at sign-in) is more than 365 days old is removed
  by the same alarm path: identities deleted, R2 prefix deleted, `deleteAll()`.
- `meta.notice` is exposed on `GET /v1/account`; there is no setter endpoint
  (SYNC mentions a notice field on `/v1/changes`, while SCHEMA only defines it
  on `/v1/account`, so this implements the SCHEMA form).

### Indexes and schema

Account DO tables match `SYNC.md`: `docs`, `blobs`, `devices`, `identities`,
`meta` (plus `docs_rev`). The Identity DO uses `state` and `sends`; the Limiter
DO uses `hits`. Timestamps are RFC3339 UTC strings (`new Date().toISOString()`).

## Privacy notes

What the hub stores, and nothing else:

- **No email address.** The raw address exists only in the Worker request and
  the Resend request. Both Identity and Account DOs store only the hex
  HMAC-SHA256 keyed by `EMAIL_PEPPER` (the Identity DO id/state, and the
  Account DO `identities` row for deletion).
- **No sign-in code.** Only `SHA-256(code)` is stored, with a 10-minute expiry
  and a 5-try counter; it is cleared on use, expiry, 5 failures, or a new code.
- **No plaintext content.** Document bodies are opaque base64 AES-256-GCM
  ciphertext strings; blobs are opaque AES-GCM bytes in R2. The hub stores ids,
  kinds, revs, deleted flags, blob reference lists, sizes, timestamps and a
  wrapped library key blob if the user set a passphrase. Device rows hold a
  device name, timestamps and the SHA-256 of the token's secret part; tokens
  themselves are never stored.
- **No logs of addresses or codes.** The Worker logs neither on the normal path.
  Cloudflare's own request logs exist independently of this code.

**Resend retention:** on all non-Enterprise Resend plans, Resend keeps every
sent email — recipient, subject and body — for **30 days**, with no API to
delete an individual message early. Addresses that bounce or complain remain on
Resend's suppression list indefinitely. The email is deliberately minimal (the
code and `If you didn't ask, ignore this.`, no account details), and the hub
never sends anything else. Account deletion (`DELETE /v1/account`), the one-year
inactivity cleanup, or the user's request cannot erase Resend's 30-day log;
that retention should be stated plainly in the user-facing privacy note.

Account deletion removes the account's Durable Object data after the alarm
finishes (documents, devices, wrapped key, meta), every Identity mapping and
R2 object under its prefix; after `deleteAll()` the old token gets 410 and the
same email can sign in to a new empty account. Resend's 30-day log of the
sign-in emails is the only thing that remains afterwards.
