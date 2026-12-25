# Blood port: the plan

Branch `blood`, off clean `main` (8e763cf). The main checkout's uncommitted
changes are not carried over.

**Goal.** Replace the whole Rust backend with Blood, and replace `fast_qr` with
our own Blood QR library in its own Git repository.

**How it is run.** Implementation agents are DeepSeek V4.1 Flash `high`. Every
finished package is reviewed by a fresh DeepSeek V4.1 Flash `max` agent. A Claude
agent (Sonnet `high`, or Opus `medium` for security and data) checks the result and
merges. The lead only orchestrates. See
[Working method](#working-method).

The earlier brief covered four spikes and left the full port out of scope. The
full port is now in scope. Those four pieces are still the first things built.

## Status

Updated 2026-12-24, 11:30 UTC. Work is combined on branch `blood-int`.

| Part | State |
|---|---|
| QR library | All parts done and reviewed; release `bqr` 0.1.0 being assembled |
| S1 SQLite | Checked by Opus, `bsqlite` stays (D16); with full damage check and daily backup, being merged |
| S2 server and `web` | Done, reviewed twice, merged |
| S3 crypto, HTTPS | Done, reviewed twice, merged |
| S4 processes | Done, merged |
| S5, F5 templates | Done, reviewed twice, merged |
| S6 uploads | Done and merged |
| S7 comparison harness | Done, reworked by review, merged |
| Group A logic | Built and reviewed; fixes being made. Media text still in review |
| Groups, home, notes, photos, transfer | Built, reviewed, fixed; final check or merged into `blood-preview` |
| Accounts, recipe pages, library, search, settings, video import | Built and reviewed; fixes being made |
| Drafts and chat, sync and devices, OpenAI-style client | Built; in review |
| Claude client | Built and reviewed; fixes being made; then replaces the Node worker |
| Mail, recovery, cloud sync | After the cutover |
| Joining everything, full comparison, load, browser and Android tests | Next |

Found in the Rust app, to fix after the cutover, together with Android:

- When two devices change one recipe before they sync, the losing side's folder,
  cuisine and photo are dropped, and the kept version does not store them.
- The older of two edits to the same note is dropped without a copy (`SYNC.md` says so).
- A sync push that marks another account's document id as deleted takes over that id's
  `sync_docs` row (`src/sync.rs`, `ON CONFLICT(doc_id)` sets `user_id`). The recipe itself is
  untouched, but it stops syncing for its owner until the next edit. It needs a signed-in device
  and the id, which group members can see for shared recipes. The port refuses such a push.
- Very long ingredient text of the form `1g/1g/...` (about 20,000 parts) overflows the
  stack in `scale_text`, which ends the process.

## Decisions

| # | Decision | Why |
|---|---|---|
| D1 | Pin Blood 0.0.22 everywhere, in `workspace.blood` and the images | Pre-alpha: every release can break code |
| D2 | The Rust app stays in the tree, unchanged, until cutover | It is the oracle for every parity test, and the way back |
| D3 | Same URLs, HTML, cookies, JSON, SQLite schema and `/v1` wire format | Kindles, the Android app and the cloud hub must not notice |
| D4 | Handlers never see a driver. They declare `needs { sql.Db }`, `needs { Https }` and so on | A spike can swap an implementation without touching features |
| D5 | Password hashing, AEAD, HMAC, HKDF and outgoing TLS use Blood's own `std.crypto`, `pkg/tls` and `pkg/http` | Owner's decision, 2026-12-24, knowing Blood calls them unaudited and not for production |
| D6 | Builds, tests and benchmarks run in Docker (`tools/bd`), never on the host | House rule |
| D7 | SQLite is Blood's own `bsqlite`; the sync triggers are rewritten in a new migration | Owner's wish, 2026-12-24. C `libsqlite3` stays the control in tests. See [SQLite](#s1-sqlite) |
| D9 | A runtime trap may stop the server; Docker restarts it | Owner accepts this, 2026-12-24. No crash containment is built |
| D8 | Templates use `grierj/blood-html-template`, vendored at a pinned revision | Owner's decision, 2026-12-24, knowing it has no licence |
| D10 | Cloud sync comes after the cutover; `CLOUD_SYNC_URL` stays unset until then, which hides its settings block. Its tables stay untouched. Sync between phones and this server (`/v1`) is still required | Owner's decision, 2026-12-24. The TLS 1.3 check against the hub waits with it |
| D11 | The QR library is called `bqr` and is published, when finished, as the public repository `B-Kingston/bqr`. See [Publishing](#publishing-bqr) | Owner's request, 2026-12-24 |
| D12 | Sending mail and account recovery by email come after the cutover (written so far: branch `blood-parked-mail`). Group invites work with a shown link. The live app has no Resend key, so nothing is lost | Owner's wish, 2026-12-24 |
| D13 | AI is reached with API keys only, over plain HTTPS from Blood: OpenAI-style services at any address (OpenRouter first) and Anthropic's Messages API. No Claude or ChatGPT subscription logins. The aim is to ship without Node and Pi; the Node worker stays as the fallback until the Blood client gives equal results. Before the cutover the owner needs an API key set in Settings, because the live app uses a Claude subscription | Owner's wish, 2026-12-24 |
| D14 | The live app is newer than the port's base (`8e763cf`): offers in the recipe chat, model update notices and the Sort now button, migrations 0033 and 0034. Committed on `main`; the port adopts them (chat: D2; Sort now and model notices: C3), and `rr-parity-rust` is rebuilt from it. The port must include them before the cutover, and our trigger migration becomes `0100_portable_sync_triggers.sql`, leaving room for more. Compare `main` with the port's base again before every parity run | Found 2026-12-24 |
| D15 | The live app may be changed, stopped or migrated freely, but the current recipes must never be lost. Before anything touches it: an online backup to `~/recipe-backups`, checked with `integrity_check` and row counts. After it: every recipe, version, note, chat and photo is compared with the backup, and a difference means going back | Owner, 2026-12-24 |
| D16 | `bsqlite` stays: Opus found no lost commit in 33,752 through 300 forced stops, on a copy of the real data. Conditions: the damage check also uses C SQLite; a checked daily backup made by C SQLite; before the cutover the live app is deployed as Rust with migration 0100, and that image is kept, because no older build can open the database afterwards | Opus review `review-s1b`, 2026-12-24 |
| D17 | Other people's packages are imported unchanged at a pinned version, never copied and changed. This replaces the copy in D8 and the changed `http` and `sql`; what our code cannot do around them is asked for upstream | Owner's wish, 2026-12-24: a changed copy must be kept up to date by us, and the template engine had no licence (MIT since 2026-12-25) |
| D18 | No second rehearsal of the switch. The scripts in `blood/cutover` were rehearsed on 2026-12-24 (both directions, about 40 injected faults, no recipe lost). The real switch keeps its checked backup, comparison and automatic return | Owner's wish, 2026-12-25 |

## Stage 0: the QR library

Repository: `~/programming/blood-qr` (local Git; not published anywhere until the
owner says so).

### What "100% compatible" means

The compatibility target is `fast_qr` 0.15.0, the version this app uses.

| Surface | Requirement |
|---|---|
| Matrix | Every module byte equal (value **and** type), plus size, version, ECL, mask and mode |
| Errors | The same three errors, for the same inputs, with the same text |
| `QRBuilder` | Every option and every combination, including a forced mask |
| Terminal text | Byte-equal, Unicode and ASCII |
| `SvgBuilder` | Byte-equal for every shape, colour, margin and embedded-image option |
| `ImageBuilder` | Same dimensions; pixels compared with the Rust output. Any difference is measured and listed, not hidden |
| WebAssembly / C | The same two entry points, `qr` and `qr_svg`, with the same bytes |

Rust-only mechanics (`Deref` on `Shape`, `From` conversions) become Blood
functions with the same results.

Proof is a differential run against the real crate, not only golden files:

1. every version × ECL × mode × (8 masks + automatic), at the shortest, longest
   and one-too-long input;
2. at least 1,000,000 random inputs, with the seed recorded;
3. this app's own payloads: `rrhub:1:<base>#<code>` and `rrkey:1:<key>`;
4. `fast_qr`'s own test suite, ported;
5. an independent decoder reads back a sample of every version and ECL.

### What "better in every metric" means

The rival is whichever Rust library the survey shows is fastest, and always
`fast_qr` too. Both sides use the same machine, inputs and CPU target
(`x86-64-v3`, `opt-level=3`, LTO), in interleaved pairs, on an idle machine.

| Metric | Cases |
|---|---|
| Encode time | V1, V3, V10, V25, V40; automatic and forced mask; short and full data; three modes |
| SVG and terminal time | V3, V10, V40 |
| Image time | V3 and V40 |
| Heap allocations and bytes | per encode, per SVG |
| Peak stack and size of the result | V40 |
| Stripped binary size | a minimal program that prints one code |

A metric that is not better is reported as not better. No metric is dropped, and
no case is chosen because it flatters us.

### Design

`fast_qr` keeps a byte per module and visits all of them for each of eight masks.
Ours works on bits:

- **Rows as words.** 177 modules fit in three `u64`, for the matrix and its
  transpose.
- **Masks are XOR.** Mask patterns repeat every 12 modules, so they are
  constants, ANDed with the version's data area.
- **Transpose once.** The base matrix is transposed once. Transposed masks are
  constants too, so columns score exactly like rows.
- **Scoring by popcount.** Runs, 2×2 blocks, finder lookalikes and the dark count
  all reduce to shifts, ANDs and `popcount`. A run of length L ≥ 5 scores L − 2,
  which is (windows of five) + 2 × (runs).
- **Reed–Solomon by table.** One 32-byte row per leading byte, XORed as four
  `u64`.
- **Function patterns are constants**, built at compile time per version.
- **Compatibility at the edge.** Module bytes with types are produced on demand,
  so callers who only draw never pay for them.

### Work packages

| ID | Package | Depends on |
|---|---|---|
| Q0 | Contracts: shared types and signatures, gates, repository | lead |
| Q1 | Rust oracle, golden corpus, survey and benchmark of Rust libraries | Q0 |
| Q2 | Tables, mode choice, bit stream, Reed–Solomon, interleaving | Q0 |
| Q3 | Function patterns, placement, masks, scoring | Q0 |
| Q4 | `Module`, `QRCode`, `QRBuilder`, errors, terminal text | Q0 |
| Q5 | `SvgBuilder`, shapes, colours, embedded image | Q0 |
| Q6 | `ImageBuilder` and PNG | Q5 |
| Q7 | C and WebAssembly exports | Q4, Q5 |
| Q8 | Integration and the differential run | Q1–Q5 |
| Q9 | Speed: profile, tune, benchmark report | Q8 |
| Q10 | README, API docs, examples, `v0.1.0` | Q9 |

Q2–Q5 are written in parallel against the Q0 signatures.

## Stage 1: spikes

Each spike ends in a runnable proof, numbers, and a recommendation with its
evidence. Spike code is not merged as product code unless it passes review.

### Publishing `bqr`

After PNG and logos are merged:

1. Rename `qr` to `bqr`, `qr.image` to `bqr.image`, `qr.io` to `bqr.io`. The core package moves to
   the top of the repository, so that this works without `--path`:

   ```sh
   blood pkg add github:B-Kingston/bqr@v0.1.0
   blood pkg add github:B-Kingston/bqr@v0.1.0 --path image   # PNG
   ```
2. A DeepSeek max reviewer checks the whole library and runs
   [crip](https://github.com/drj613/crip) v0.5.0 (fault injection) on it. crip attacks services, so it
   applies to `bqr.io` (files, terminal); the core has none. It stays out of the published packages.
   crip installs and compiles with Blood 0.0.22.
   CI runs check, lint, all tests, the comparison with `fast_qr` and
   [bandage](https://github.com/anveld-dev/bandage) (dead code, duplication, dependencies). A tag
   `v*` makes a GitHub release after the same checks. Every test of `fast_qr` is ported or has a
   written reason why not.
3. Final benchmark on a quiet machine, with memory and binary size.
4. Little prose: a short README for people, `AGENTS.md` with the full API, limits, errors, layout and
   checks for agents. Every example is compiled by a test. MIT, with `fast_qr`'s notice.
   The logo is the owner's `static/bqr-qr.svg` (copy in `~/.cache/blood-port/bqr-logo/`), a QR
   code of the repository's address: `docs/logo.svg`, shown at the top of the README, and as
   GitHub's social preview.
5. Check every commit for private names, paths and secrets, then push and tag `v0.1.0`.
6. Install all three packages from the public address into an empty project and run the README example.

### S1. SQLite

The riskiest choice. Two candidates, both behind `sql.Db`:

- **A. `libsqlite3` through FFI**, as a `sql.Db` layer of our own.
- **B. `sql.sqlite` on `bsqlite`**, SQLite rewritten in Blood.

B documents gaps that matter here: no general correlated subqueries, no
`json_group_array`, no custom collations, and triggers have restrictions. The
schema has 21 triggers feeding `sync_docs`.

Both must pass: all 32 migrations from empty and from a copy of a real database,
with sqlx's `_sqlx_migrations` rows accepted as they are; every query in `src/`;
the sync triggers giving the same `sync_docs` as Rust after the same writes;
`BEGIN IMMEDIATE` under contention; WAL readers beside a writer; `kill -9` during
writes, then `integrity_check`.

**Result (2026-12-24): B, with rewritten sync triggers.** Applied migrations are
never edited: their checksums are recorded in live databases.

- Migration 0033 drops and recreates the 21 sync triggers without upserts or
  scalar subqueries, using delete-then-insert. In a scripted run it gives the
  same `sync_docs` and `sync_counter` as the originals, on both engines.
- `bsqlite` cannot run 0025 and 0030, so a new install loads a baseline schema
  that records migrations 1 to 33 as applied. A database older than 0033 is
  upgraded by the Rust app first.
- 374 query strings from `src/` run on both engines: 321 gave the same result,
  52 failed on both (placeholder values, or Rust format strings), and 1 differed
  only in the order of tied rows.
- `INSERT OR REPLACE` over an existing row, in a trigger fired by a cascading
  delete, wrongly fails in `bsqlite`. Do not use it there.
- 25 `kill -9` runs left no corruption. 3,000 single inserts took 3.7 s against 1.8 s for C.
- Still open: acknowledged commits after a crash, threads, the format-string
  queries, and a bound `LIMIT ?`.

If an open point fails and has no workaround, A is the fallback.
Never point B at a file C SQLite has open.

### S2. HTTP server

`pkg/http` on a worker pool. Prove: a slow handler does not hold up others;
server-sent events for the import page and `/v1` sync; 8 MB bodies; peer address
in a handler; graceful stop on SIGTERM; background loops beside the server; what
one runtime trap does.

A trap (index out of range, integer overflow) ends the whole process. That is
accepted (D9): Docker restarts it. Code that touches input still uses the forms
that fail instead of trap, because a trap on ordinary input is a plain bug.

### S3. Crypto and HTTPS

On `std.crypto` and `pkg/http`. Existing Argon2id hashes must verify, and values
sealed by `cloud_sync/crypto.rs` must open, in both directions. HTTPS needs
timeouts, a redirect policy and size caps. Known limits to check against the
services we call: TLS 1.3 only, and IPv4 only.

### S4. Processes

Node workers, the long-lived Python worker, `yt-dlp`, `ffmpeg`: JSON on stdin and
stdout, deadlines, output caps, process-group kill, `0600` temporary login files,
and at most two AI workers at once.

### S5. Templates

Vendor `grierj/blood-html-template` at 16375de and translate the 36 Askama files
to its Go-style syntax. Sealed at startup, strict variables, output limits;
`Safe*` wrappers only for fragments we build ourselves. HTML must equal Askama's
byte for byte, or differ only by a listed escaping rule that browsers read the
same way. Pilot on `recipe.html` and `settings.html` first.

### S6. Multipart

Our own parser for the three upload flows (dish photo, note photo, transfer
import): limits on body, parts, part size, header size and field count; file name
clean-up; malformed input fails and never traps. Tested on bodies captured from
real browsers and by fuzzing.

### S7. Parity harness

Starts the Rust app and the Blood app on copies of one database with a fixed
clock, sends both the same requests, and compares status, headers, cookies, body
bytes and the rows written. Only values that must differ (tokens, ids) are
masked, each by a named rule. This is the gate for every stage 3 package, so it
is built and proved Rust against Rust first.

## Stage 2: foundations

Lead sets the package layout from the spike results, then:

| ID | Package | Rust source |
|---|---|---|
| F1 | Errors, forms, time, ids, config, logging | `main.rs` |
| F2 | Database layer and migrations runner | `main.rs`, `migrations/` |
| F3 | Server, routing, static files, ETag, cookies, htmx, same-origin | `main.rs`, `htmx.rs` |
| F4 | Sessions, `AuthUser`, rate limits, passwords | `auth.rs` |
| F5 | Remaining templates and base page | `templates/` |
| F6 | Shared recipe types and JSON | `main.rs` |

## Stage 3: feature modules

One package per row, each with its Rust tests ported (466 in total) and its
routes passing the parity harness. Rows in a group can run side by side.

| Group | Packages |
|---|---|
| A. Pure logic | scale; chart; chat diff; sync merge rules; recipe validation; media text and evidence |
| B. Accounts | sign-in, setup, switching; delete account; recovery and mail; groups and invites; onboarding |
| C. Recipes | recipe page and blocks; versions; home and folders; notes; photos; transfer |
| D. AI | worker runner; settings, endpoints, sign-in flows; drafts and generation; recipe chat |
| E. Media | download and probe; Python worker; pipeline; dish photos; step moments; embeddings and search |
| F. Sync | change tracking and documents; `/v1` API and pairing; after the cutover (D10): cloud client, cloud crypto and settings |

`recipes.rs`, `media.rs`, `ai.rs`, `main.rs`, `cloud_sync.rs` and `sync.rs` are
2,000–4,700 lines each and are split among several agents.

## Stage 4: the whole app

- Full parity run over every route, signed in and out, and as another account.
- `e2e/ask`, the web pages in a real browser, the Android app's sync against the
  Blood server.
- Load and a long soak: memory, open files, latency beside Rust.
- Security review: owner scoping, sessions, CSRF, uploads, SQL, secrets in logs.
- Docker image, health check, `--healthcheck` and `--clean-ocr`.

## Stage 5: cutover

Only with the owner's go-ahead, because it touches live data. Back up the
database, rehearse on a copy, switch, watch, and keep the Rust image ready. The
schema stays the same, so going back is starting the old image.

## Working method

1. **Brief.** The lead writes each brief: goal, files owned, signatures, traps to
   avoid, and the exact commands that must pass.
2. **Build.** One agent, one Git worktree, one branch. It touches only its files.
3. **Gate.** `tools/gate` passes: check, lint, tests, and the package's own
   differential test. Output is pasted, not described.
4. **Review.** A new `max` agent that has not seen the builder's reasoning tries
   to break the change. It reports findings with a failing input for each.
5. **Verify.** A Claude agent, not the lead, reproduces the findings, reruns the
   gate, reads the risky parts and tries an attack of its own: Sonnet `high`, or
   Opus `medium` for sign-in, uploads, the database and sync. Real findings go back
   to the builder; the review repeats after large fixes.
6. **Merge.** The integrator (Sonnet `high`) merges verified branches into `blood-int`
   and reports. The lead starts agents, decides, and keeps this file up to date.

Not accepted: tests weakened to pass, stubs described as done, results without
output, trap-prone code on request paths, or a missing language feature worked
around without saying so.

Limits: this machine also runs live services, so builds go through a shared slot
lock with CPU and memory caps, and benchmarks run alone.

## Risks

| Risk | Answer |
|---|---|
| Blood is pre-alpha: compiler bugs, breaking releases | Pinned version; reduced test cases; Rust kept as the way back |
| One trap stops the server | Accepted (D9); review focus, fuzzing, restart |
| Damage to recipe data | FFI SQLite by default, copies only, backup, crash tests |
| Unaudited crypto and TLS | Accepted (D5); known answers and checks against Rust |
| Agents produce plausible but wrong ports | Byte-level parity with Rust, not opinion |
| Features changing on `main` during the port | Port against 8e763cf, then port later commits one by one |

## Android app: faults found with the real app (2026-12-24)

They happen with the Rust server too, so they do not hold up the cutover. No phone should be linked until 1 to 3 are fixed.

1. High: a recipe edited offline on the phone and deleted on the web comes back without its history, notes and chat.
2. High: the reverse (deleted on the phone, edited on the web) loses the same, and the phone never gets the web's version.
3. Medium-high: pulled documents count as local edits, so a sync cancels itself; catching up took 85 s to 2.5 min.
4. Medium: the app does not read `ignored`, so recipes of another account look synced.
5. Low: linking again adds duplicate "From another device" versions.
6. Low: saving an edit form that was open overwrites a newer web edit (it stays in the history).
7. Low: 2 of 12 instrumented tests fail in their own helper (`sync_docs.seq`). Cosmetic: the HTTPS switch stays on for `http://`.

Not tested: scanning the QR code with a camera.
