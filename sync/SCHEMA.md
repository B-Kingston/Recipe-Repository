# sync/v1: the wire contract

`SYNC.md` explains the design. This file is the exact contract every
implementation (Axum hub, Cloudflare Worker, Android, the server's cloud client)
must follow byte for byte. If something here is wrong, change it here first and
tell the other implementers. Don't diverge silently.

All JSON field names are camelCase. Timestamps are RFC3339 UTC strings, as
`stamp()` writes them. IDs are lowercase UUID v4 strings. Blob ids are 64
lowercase hex characters.

## Document envelope (what the protocol moves)

```json
{
  "id": "uuid",
  "kind": "recipe" | "version" | "note" | "chat",
  "rev": 42,                  // hub-assigned; absent in pushes
  "baseRev": 41,              // pushes only; 0 for a new doc
  "deleted": false,
  "blobs": ["<blob id>", ...],// blob ids the body references; [] when deleted
  "body": { ... } | "<base64>" | null
}
```

- **Self-hosted hub:** `body` is the plain JSON object below, or `null` when
  `deleted`.
- **Cloud hub:** `body` is a string, `base64(nonce(12) || AES-256-GCM ciphertext
  || tag(16))` of the UTF-8 JSON body, with AAD = UTF-8 of `id + "|" + kind`, or
  `null` when `deleted`. The Worker never decodes it.

## Bodies

### recipe

```json
{
  "title": "", "plateName": "", "description": "",
  "servings": 4, "servingChoices": [2, 4, 8],
  "prepMinutes": 10, "cookMinutes": 20,
  "folder": "", "cuisine": "",
  "ingredients": [ { "id": "uuid", "name": "", "quantity": "", "unit": "", "optional": false } ],
  "steps": [ { "id": "uuid", "text": "", "ingredients": ["flour", "salt"] } ],
  "sources": [ { "title": "", "url": "" } ],
  "chartJson": "",            // recipes.chart_json verbatim ("" = none)
  "photo": "<blob id>" | null,
  "createdAt": "...", "updatedAt": "..."
}
```

`ingredients` and `steps` are in position order. Block ids are kept as given.
Step-ingredient and source rows get new ids on apply (they aren't addressed
anywhere). `servings`, `prepMinutes` and `cookMinutes` may be `null`.
`servingChoices` is `[]` when none. The values and limits are the same as
`transfer.rs` `checked()` enforces.

Apply = replace: the recipe row is upserted, and its blocks, step ingredients
and sources are deleted and reinserted from the body. `updated_at` is set to
`updatedAt` from the body, never stamped.

### version

```json
{ "recipeId": "uuid", "number": 3, "label": "", "snapshot": { ... }, "createdAt": "..." }
```

`snapshot` is the `recipe_versions.snapshot` JSON, parsed, not a string.
Immutable after creation. The only change ever pushed is a renumber during
conflict resolution (see Merge) or a tombstone.

### note

```json
{
  "recipeId": "uuid", "version": 3 | null, "body": "",
  "photo": "<blob id>" | null, "chatMessageId": "uuid" | null,
  "createdAt": "...", "updatedAt": "..."
}
```

`body` or `photo` must be non-empty (same CHECK as the table).

### chat

```json
{
  "recipeId": "uuid", "role": "user" | "assistant" | "change",
  "content": "", "status": "done" | "failed" | "needs_settings",
  "changeLabel": "",
  "changeState": "" | "ready" | "applied" | "discarded" | "failed",
  "proposal": { ... } | null,   // proposal_json parsed; null when ""
  "proposalBase": "",
  "sources": [ { "title": "", "url": "" } ],
  "createdAt": "..."
}
```

Messages with `status = 'pending'` and the `drafting` change state are never
synced. Messages are ordered by `createdAt`, then `id`.

## Blobs

- JPEG bytes as stored locally (already normalised by ffmpeg on the server or
  the Android pipeline).
- **Self-hosted hub:** id = `sha256(jpeg)` hex. Body uploaded raw
  (`Content-Type: image/jpeg`). The hub checks the hash on `PUT` and answers 400
  on a mismatch.
- **Cloud hub:** id = `HMAC-SHA256(libraryKey, jpeg)` hex. Body uploaded as
  `nonce(12) || ciphertext || tag(16)` (`application/octet-stream`), AAD =
  UTF-8 of the blob id. The Worker can't check the id and doesn't try.
- A body always carries the blob id **for the hub it's pushed to**. Replicas
  keep photos as bytes and work out the id when building the document.
- Limits: 10 MB per blob.

## Endpoints

Every `/v1` route except pairing and sign-in takes
`Authorization: Bearer <token>`. Errors are JSON:
`{ "code": "<machine code>", "message": "<reader-facing text>" }`.

| Method & path | Hub | Request | Response |
|---|---|---|---|
| `POST /v1/pair` | self | `{ code, deviceName }` | `{ token }` |
| `POST /v1/login` | self | `{ username, password, deviceName }` | `{ token }`; 401 `bad_credentials`, 429 `rate_limited` |
| `POST /v1/auth/start` | cloud | `{ email }` | 202 `{}` always (429 `rate_limited` only for the per-IP limit) |
| `POST /v1/auth/verify` | cloud | `{ email, code, deviceName }` | `{ token, isNew }`; 401 `bad_code` |
| `GET /v1/account` | both | | `{ devices: n, hasPassphrase: bool, notice: string\|null }` (self: `hasPassphrase` always `true`) |
| `DELETE /v1/account` | cloud | | 200 `{}` |
| `GET /v1/key` | cloud | | `{ wrapped: WrappedKey \| null }` |
| `PUT /v1/key` | cloud | `{ wrapped: WrappedKey \| null }` | 200 `{}` |
| `GET /v1/devices` | both | | `{ devices: [ { id, name, createdAt, lastSeenAt, current } ] }` |
| `DELETE /v1/devices/{id}` | both | | 200 `{}` |
| `DELETE /v1/device` | both | | 200 `{}` (revokes the calling token) |
| `GET /v1/changes?since=<rev>&limit=<n≤500>` | both | | `{ docs: [envelope], next, more, reset }` |
| `POST /v1/push` | both | `{ docs: [envelope] }` | 200 `{ revs: { id: rev }, next }`; 409 `{ code: "conflict", conflicts: [envelope] }`; 422 `{ code: "missing_blob", blobs: [...] }` |
| `HEAD/GET/PUT /v1/blobs/{id}` | both | bytes | 200 / 404 |
| `GET /v1/live` | both | WebSocket (cloud) or SSE (self) | messages `{ "next": rev }` |

Tokens:

- Self-hosted: 32 random bytes, base64url without padding.
- Cloud: `base64url(accountId) + "." + base64url(32 random bytes)`.
- Every hub stores only the SHA-256 of the secret part.

Status codes for every authenticated route:

- `401 { code: "unauthorized" }`: token unknown or revoked. The client unlinks
  and keeps local data.
- `410 { code: "account_deleted" }`: cloud account gone. The client unlinks and
  keeps local data.
- `413 { code: "quota" }` and `429 { code: "rate_limited" }`: as the messages
  say.
- `400 { code: "invalid_request" }`: a malformed body, envelope, document
  body, query parameter, or blob id. (One code for all of these on both hubs.)
- `401 { code: "bad_code" }`: a wrong, expired, or used pairing code
  (`/v1/pair`) or sign-in code (`/v1/auth/verify`).
- Cloud only: after deletion the account object no longer exists, so a token for
  a deleted *or never-created* account gets `410`. Clients treat `401` and `410`
  the same way (unlink, keep local data); only the message differs.
- Cloud only: `POST /v1/auth/start` may take an optional `turnstileToken` and
  answer `403 { code: "turnstile_failed" }` when the deployment sets
  `TURNSTILE_SECRET`. `GET /v1/live` without a WebSocket upgrade is `426`.
- Size limits are binary units (4 MiB per doc, 10 MiB per blob, 2 GiB per
  account).

`changes` semantics:

- Returns docs with `rev > since`, ascending, up to `limit`. `next` = the
  largest rev returned (or `since` when none). `more` = more remain.
- `reset: true` when `since` is older than the tombstone horizon (180 days). The
  client then clears its `link_docs`, pulls from `since=0`, and treats every
  local doc not in the pull as unpushed. A response with `reset: true` may still
  carry docs; the client ignores them and restarts from `since=0`.

`push` semantics:

- Up to 100 docs or 4 MB per batch.
- All-or-nothing. Every doc's `baseRev` must equal the hub's current rev for that
  id (0 = must not exist, or exist only as a tombstone).
- On success, every doc in the batch gets a new rev. Self-hosted: the
  `sync_docs.seq` after the transaction. Cloud: one increment per doc.
- Every blob in `blobs` must already be on the hub, otherwise 422.

`WrappedKey`:

```json
{ "alg": "argon2id-aes256gcm", "salt": "<b64 16 bytes>", "m": 65536, "t": 3, "p": 1,
  "nonce": "<b64 12 bytes>", "ct": "<b64 AES-GCM(KEK, libraryKey) incl. tag>" }
```

KEK = Argon2id(passphrase UTF-8, salt, m KiB, t, p, 32 bytes). AAD = `"recipe-repository-key-v1"`.

The library key is 32 random bytes. Key QR (device to device, cloud only):
`rrkey:1:<base64url(libraryKey)>`, shown only after an explicit tap.

Self-hosted pairing: Settings → Devices → *Link a device* shows the server
address, a **4-digit code**, and a QR `rrhub:1:<base URL>#<code>` holding both.
The phone either scans the QR or the user types the address and the code. Rules:

- Digits `0000`–`9999`, uniform random, valid for 10 minutes, single use. Only
  its SHA-256 is stored. A new code for the same account replaces the old one.
- `/v1/pair` takes no username, so the code alone finds the account. A new code
  is never equal to another account's live code (regenerate on clash).
- Guessing limits, because 4 digits are few: per client address, 5 wrong codes
  per 10 minutes, then `429 rate_limited`. Server-wide, after 20 wrong codes
  within the lifetime of the live codes, every live code is invalidated, and the
  Devices block says "Too many wrong codes were tried. Make a new one."
- Wrong, expired, used, or invalidated: `401 bad_code`.

## Merge (clients only)

`base` = the replica's last-synced copy (or absent), `local` = the replica's
current copy, `remote` = the hub's copy from the 409.

- **recipe:** if `local` hasn't changed since `base`, take `remote`. Otherwise,
  if both changed: the newer `updatedAt` wins (ties go to `remote`). The losing
  content becomes a new local version labelled `"From another device"`, numbered
  above every known version. A remote tombstone against a local edit, or the
  reverse, goes to the edit: push the edit with `baseRev` = the tombstone's rev.
- **version:** union by id. A local-only version whose `number` collides with a
  remote version of the same recipe is renumbered to `max(all numbers) + 1`, in
  `createdAt` order, and local notes with that `version` number are updated in
  the same transaction.
- **note:** the newer `updatedAt` wins (ties go to `remote`). An edit beats a
  tombstone.
- **chat:** take `remote`, except `changeState` takes the higher of the two in
  `"" < "failed" < "ready" < "applied" = "discarded"` (on an
  applied/discarded tie, take `remote`).

Test vectors: `sync/fixtures/merge/*.json`. Kotlin and Rust both run every file.
Each file is:

```json
{
  "name": "...", "kind": "recipe" | "version" | "note" | "chat",
  "base": envelope | null, "local": envelope | null, "remote": envelope | null,
  // optional context the merge needs:
  "recipeId": "uuid",          // the recipe an extra version belongs to
  "nextVersion": 5,            // number to give the first extra version
  "maxVersion": 4,             // highest version number known (renumbering)
  "now": "RFC3339",            // createdAt for an extra version
  "localNotes": [ { "id", "version" } ],   // notes to remap on a version clash
  "expected": {
    "winner": envelope-or-body,
    "extraVersions": [version bodies without id],
    "pushLocal": bool,         // the merged local doc must be pushed again
    "noteUpdates": [ { "id", "version" } ]   // optional
  }
}
```

`base`/`local`/`remote` are envelopes (`id`, `kind`, `deleted`, `body`). The
Android suite (`MergeFixtureTest.kt`) is the reference reading of these fields.
