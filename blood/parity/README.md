# Parity harness

Starts two servers on copies of one synthetic database, sends both the same
requests and fails unless everything that can be seen from outside is the same:
the answer byte by byte, the whole database, every request the servers make,
what they leave on disk and what they must not write to the log.

Side A is the Rust server, side B the Blood one. It is the gate for every
ported feature, so a difference is never explained away here: fix the port, or
change a rule below in its own commit with the reason.

## Run it

Everything runs in Docker, from the repository root:

```sh
docker build -f blood/parity/Dockerfile.rust -t rr-parity-rust .          # side A
docker build -f blood/parity/Dockerfile.blood --build-arg BINARY=... -t rr-parity-blood .  # side B

parity() {
  docker run --rm --log-driver none --user 1000:1000 --name "rr-parity-run-$$" \
    --group-add "$(stat -c %g /var/run/docker.sock)" -v "$PWD:$PWD" \
    -v /var/run/docker.sock:/var/run/docker.sock -w "$PWD" \
    node:22.23.4-bookworm-slim node --disable-warning=ExperimentalWarning "$@"
}
parity blood/parity/run.ts --a rr-parity-rust --b rr-parity-blood                       # the gate
parity blood/parity/run.ts --a rr-parity-rust --b rr-parity-blood --only recipes-read   # one scenario or group
parity blood/parity/run.ts --a rr-parity-rust --b rr-parity-blood --routes routes.txt   # a partial port
parity blood/parity/run.ts --a rr-parity-rust --b rr-parity-blood --no-mail --routes routes.txt
parity blood/parity/run.ts --list          # scenarios; --list-routes: route names
parity blood/parity/prove-plants.ts        # proof that planted differences are found
parity --test blood/parity/selftest.ts     # the harness's own parts
parity blood/parity/seed.ts                # rebuild fixtures/ (changes every id)
```

Exit code 0 is a pass, 1 a difference or an uncovered route, 2 a wrong command.

### A partial port

`--routes` takes route names (`GET /recipes/{id}`), comma separated or one per
line in a file. Every other step runs on side A only. Before a compared step
both servers start again on A's database, with A's cookies, tokens and stub
state, so B needs none of the other routes: not `/healthz`, not sign-in. A
route name for `GET` covers `HEAD` too.

A partial run does not compare startup, shutdown, logs, embeddings requests or
`recipe_embeddings`; `--ignore-tables` adds tables the port does not write yet.
Routes that need something the same process did before (`GET
/settings/authorise-claude` before its `POST`) are compared only when both are
listed; the output names what was skipped. A partial run is never the gate.

### Reading a failure

The output names the step, what differs and both values, and for rows the
column. `<recipes.id#1>` is the first recipe id in the database, on either
side. Whole answers, databases, outgoing requests and logs of both sides are in
`results/failures/<scenario>/` (`a.body`, `b.body`, `a.log`, …). A scenario
stops at its first difference, because later ones usually follow from it.

## What the Blood image must provide

- `kindle-recipes` in `PATH` as the start command, the app at `/app` (`pi/`,
  `static/`), and `ffmpeg`, `ffprobe` and `node` as in `rr-parity-rust`. Build
  it `FROM rr-parity-rust` (`Dockerfile.blood`) and that holds.
- It runs as user 1000, reads the usual environment (`DATABASE_URL`,
  `APP_BIND`, …) and keeps data in `/data`.
- Build the production binary from `app.main` (`blood/tools/bd blood build app.main -o kr.bin`):
  it refuses to start when a required hook is missing. A partial port for the
  parity harness may build the separate `app_preview.main` entry
  (`blood/tools/bd blood build app_preview.main -o kr-preview.bin`): it shares
  `app.run` with the production entry, accepts missing hooks, and prints a
  loud warning on stderr. `app_preview` is never copied into the production
  image.
- **The clock:** the image's libfaketime reads the time from a file, so
  scenarios can move it. It works on a Blood program because `std.time.wall_ns`
  calls libc's `clock_gettime`: tried with `blood-dev:0.0.22`, the wall clock
  was frozen, the monotonic clock ran on and child processes followed. The
  binary must stay dynamically linked to glibc and pass `LD_PRELOAD` and
  `FAKETIME*` on to the programs it starts.

## What is compared

After every step, until both sides agree and are quiet (5 s at most; a slow
agreement is printed as a note):

- **Answer:** status line (HTTP version and status code; reason phrase wording is
  not compared), headers (name case and order are not compared; repeated headers
  keep their relative order), the body, and the framing: `Content-Length` against
  the real body, broken chunks, bytes after the end, a connection left open. Raw
  wire steps compare each response's status code, lower-cased sorted headers
  (without `Connection`) and body, plus whether the connection closed; the
  accepted departures below list the exceptions.
- **Database:** every table, row, rowid and column with its type (`1`, `1.0`,
  `'1'` and NULL differ), the SQL of every table, index and trigger, and
  `user_version`, `encoding`, `journal_mode` and others. Read from a copy of
  the main file and WAL; the live file is never opened. After both servers
  stopped it is compared again with `integrity_check` and `foreign_key_check`.
- **Outgoing requests** to the stubs, in order for each stub.
- **At the end:** files left in the data directory and `/tmp`, crashes, and
  secrets in B's log that A's does not have.

### Migration 0100

Blood's SQLite needs the 21 sync triggers without upserts. Pass
`--migration migrations/0100_portable_sync_triggers.sql` (or `--migration-0100`);
B gets it applied to its copy after the Rust migrations it lacks. The file may
add `sync_docs.job_doc_id`, the two job queue triggers, the photo-index lookup,
the deletion and change ledgers and their triggers, and must replace the 21
triggers of 0030. A must still have the triggers of 0030, B exactly those of
the file, and one `_sqlx_migrations` row 100 with its checksum plus the
`sync_photo_index_doc` index, `sync_deletions` and `sync_changes` ledgers. Anything else is a difference. Without the
option 0100 is a difference as well.

### Values that are labelled or checked

| Rule | Instead of comparing | What it can still hide |
|---|---|---|
| `id.db` | a primary key becomes `<table.id#n>`, by first appearance | nothing but the randomness of a UUID v4; another version is named |
| `secret.db_hash`, `secret.known` | a token becomes the label of the row holding its hash | a token with too little randomness |
| `secret.short` | the pairing code | as above |
| `uuid.unbound`, `token.unbound` | an unknown value becomes its own hash, so it always differs unless equal | nothing |
| `password_hash.*` | the hash is recomputed: parameters, salt and hash length, and which password it fits | nothing but the salt's quality; a reused salt is reported |
| `claude.code_verifier` | must belong to the challenge on the page | – |
| `cloud.*` | the wrapped key, documents and photos are opened with the passphrase or key | nothing but the nonce's quality; a reused nonce is reported |
| `qr.decoded` | the code is read, parity words included, and its text compared | another mask or version is reported, not hidden |
| `media.progress` | events compared per lane, `elapsedMs` must rise | order between lanes that run side by side |
| `migration.execution_time` | any whole number, only for rows not in the fixture | – |

Not reported either: the order in which different stubs were asked, and the
order and case of header names in outgoing requests.

## Isolation

The Docker socket is root on this machine and the machine runs live services,
so `docker-api.ts` checks each call before sending it: only containers and
networks named `rr-parity-*` that this run created, user 1000, no capabilities,
no published ports, binds only below this folder, internal networks.
`selftest.ts` holds the refused cases. Everything is removed at the end, also
on SIGINT and SIGTERM; what a killed run left is swept after two hours.

## Scenarios

`scenarios.ts` must request every route of `src/main.rs` and `src/sync.rs`, or
the full run fails. `fake-bin/` stands in for yt-dlp and python3 (speech and
text recognition); ffmpeg, ffprobe and node are real. `stub.ts` answers for the
embeddings, AI, mail and cloud services; scenarios can hold its answers
(`hold`), make it fail (`stubSet`), move the clock (`clock`) and restart both
servers (`restart`).

Not covered: generating through a ChatGPT or Claude subscription (only their
sign-in), the pi-ai providers (Gemini, Mistral, …), quality of real speech and
text recognition, the browser script, and behaviour under parallel load.

## Accepted differences

These known differences from the Rust app are accepted for now and are not
worked on:

- **JSON arrays in place of objects:** Rust's serde derives deserialize a JSON
  sequence positionally into a struct; the Blood import accepts objects only
  for recipe, ingredient, step, source, version, chat and note entries.
- **`-0` and number display in messages:** Blood treats `-0` as integer zero
  where serde_json reads a float, and numeric values in the import's error
  messages are shown as the source text rather than serde_json's `f64`/ryu
  rendering. Acceptance/refusal differs only for those numeric spellings.
- **JSON syntax error wording:** Blood answers syntax errors with one clear
  sentence carrying the line and column known to `std.json`, not serde_json's
  exact error categories and wording.
- **Empty 404 bodies for hostile paths:** unknown or malformed path forms
  (for example empty path segments or `%20` path parameters) may get an empty
  404 body from the Blood router where Rust renders its HTML "Not found" page
  or redirects to sign-in.
- **No-mail recovery links.** The no-mail build parks account recovery, and the live
  database has no `email_tokens` rows from mail. It answers `/reset/{token}` and
  `/email/verify/{token}` with the expired page without reading `email_tokens`. Rust without
  a Resend key still honors a pre-existing live reset/verify token row (it would show the
  form and allow reset/verification). This is accepted until mail and recovery return after
  the cutover.

- **AI provider client request shape:** the Node pi-ai worker streams requests (`stream: true`, `stream_options`, SDK headers), while Blood's `aiclient` sends one non-streaming request with its own User-Agent/Connection. The harness compares the canonical JSON without stream hints plus the authorization, content-type and host headers; prompts, messages, tools and model must match.
- **Anthropic `max_tokens`:** Blood caps non-streaming Anthropic requests at `max_tokens: 21,332`, while Rust sends `32,000`. This is accepted; the harness normalizes only those two values when comparing provider requests.
- **Blood-only backup health and Settings line:** Blood keeps `/healthz` at exactly `ok` and exposes the backup state and last good date only at public `GET /healthz/backup`; Settings → Library data shows `Last backup: <date>` or the failed/unexplained-change notices. Rust keeps the backup fields on `/healthz` and has no Settings line. Steps covering those pages carry `departure: "body"`.
- **Hostile ids:** an id with an invalid percent escape, NUL, dot segment, trailing `.`/space or `%2F` sub-segment is answered by Blood's router with an empty 404/400 (or 404 without `Allow`) instead of Axum's HTML 404 or typed-parameter 400/405 error. The valid routes and their permission checks are byte-identical.
- **Raw `<` in the request target:** Rust answers 400 with an empty body and `content-length: 0`; Blood answers 400 `text/plain` with the 12-byte body `Bad Request\n`. The raw wire comparison normalises an empty 400 and a `Bad Request\n` 400 to the same empty body.
- **Unusual targets, methods and parser errors (wire-only A):** upstream `pkg/http` uses a strict RFC 3986 parser and its own method rules: unusual target bytes (`|`, `{}`, `\`, `^`, backtick, non-ASCII, `%zz`, raw `<`, `/login%2f`, `/login%zz`) are 400; unknown or lowercase methods (`get`, `PROPFIND`) are 501; `CONNECT` or `TRACE` with a body is 400; plain `TRACE` follows route checks (405 with `Allow` on a public route, sign-in redirect on a protected one). Rust accepted or normalised some of these (for example pasted unencoded links reached the page, unknown methods were 405/303).
- **Wire representation and framing (wire-only A):** reason phrase wording and header name case/order are not compared. The raw wire comparison ignores the HTTP minor version and `Connection` header (whether the socket closed is compared): Rust echoes HTTP/1.0, Blood answers HTTP/1.1 with `Connection: close`. Rust's interim `100 Continue` response to `Expect: 100-continue` is ignored. A request with both `Content-Length` and `Transfer-Encoding: chunked` lets chunked override the length in Rust and reaches the form check (415 here); Blood rejects both headers with an empty 400 and closes; the `both length headers` raw step asserts exactly those two statuses and both closed.
- **Request body limit wording:** a body over the limit is 413 on both; Rust's body is `Failed to buffer the request body: length limit exceeded` with `content-type: text/plain; charset=utf-8`, Blood's is `Content Too Large\n` with `content-type: text/plain`. Only those two bodies are treated as equal.
- **Event stream headers:** on `text/event-stream`, Rust sends `Transfer-Encoding: chunked` where Blood sends no transfer encoding and adds `X-Accel-Buffering: no`; both close the connection and deliver the same events. Those two headers are not compared on event streams; all other headers are.
- **Header limits:** upstream `pkg/http` limits a request head to 8 KiB and 32 header fields (including `Host` and `Connection`); a larger request gets 431 with body `Request Header Fields Too Large\n` and the connection closes. The removed vendor patch had raised these to 32 KiB and 100 fields; the owner accepted upstream's limit. (See the Deployment note in the root README for measured real browser/proxy sizes.)

The automatic folder/cuisine labels in the “Filed in” disclosure also wait on the real `home.Search` prototypes provider; with the default `home.Search.None` the form shows the same options without those labels (see `pkg/recipes/HOOKS.md`).
`--no-mail` starts both servers without `RESEND_API_KEY`, `RESEND_FROM`, `RESEND_BASE_URL`
and `PUBLIC_BASE_URL`.

## Intended departures

Two security-review findings are fixed in Blood ahead of the Rust reference.
The harness does not send requests in parallel, so neither can be compared:

- **Sign-in against a concurrent password change (finding 4).** Blood inserts a
  session only while the password hash the sign-in checked is still current,
  so a password change, reset or account deletion that wins the race leaves no
  old-password session. Rust can still leave one working.
- **New-account limit under parallel requests (finding 5).** Blood records the
  attempt before hashing and forgives invalid forms, so one address cannot
  create more than ten accounts an hour. Rust records after hashing and can
  create more when requests arrive together.

The media port keeps Rust's `f32` row/column centre weights and metric
arithmetic (`pkg/media/thumbs.blood`, checked bit-for-bit for saturation and
colourfulness in `pkg/media/thumbs_tests.blood`).  Rust's `exp()` and Blood's
`f32.exp()` (and the order of adding f32 terms) can still differ in the last
bit for individual weights.  On the differential thumbnail corpus, 67 of 260
`analyze_frame` metric rows differ by one ULP (47 saturation, 47 texture and 1
colorfulness fields), and 4 rank/select score fields differ by one ULP (for
example line 6 `3cf9e2ce` vs `3cf9e2cd`, line 727 `3f7b7f34` vs `3f7b7f35`).
The chosen photo and selection order never differ over that corpus; this is
the only accepted floating-point difference in the media packages.

### Settings and onboarding port

- **API-key-only settings and onboarding pages (accepted).** ChatGPT/Claude
  subscription tiles, cards, auth blocks and forms are gone; a plain API-key
  notice with a link to `/onboarding/api-key` appears where a subscription is
  stored or AI is needed (Settings, Add recipe, recipe chat); onboarding wording
  changes and offers OpenRouter first. Steps whose HTML body differs carry

The reviewer's 3,000-request random differential campaign is an opt-in proof:
`python3 blood/parity/fuzz.py 3000 20261224` (it starts `rr-parity-rust` and
`rr-parity-blood` on ports 4311/4312, or `RR_PARITY_RUST`/`RR_PARITY_BLOOD`, and
writes its logs under `blood/parity/results/fuzz/`; it ignores the accepted HTML
bodies, counts the accepted F6 empty/encoded-slash cases separately, and logs
any duplicate-form difference in `fuzz-duplicates.txt`).

## Accepted search and embedding differences

Listed here rather than worked on (review-e1 F5–F8, accepted by the lead):

- **Last-bit differences of `ln` and `exp` (F5, F6):** Blood's `std.f32.ln`
  and `std.f32.exp` can differ from Rust's `logf`/`expf` by one or two ulps.
  BM25 keyword scores and thumbnail frame saturation/texture bits can differ
  without changing any rank in the differential corpora.
- **NaN payloads:** which NaN payload/sign wins when two NaNs meet, and the
  native/VM NaN difference for `sqrt(-1)`, are accepted; search ranks, ids and
  non-NaN score bits match.
- **Header order/set of outgoing requests:** header names and order on requests
  to the embedding sidecar are compared case-insensitively/in any order; the
  Blood client also adds `Connection: close` and `User-Agent: Recipe
  Repository/1.0`, which reqwest does not send (ignored for the embeddings
  stub).
- **Redirects of the embedding server:** the Blood client sends one hop
  (`https.send`) rather than following up to 10 redirects; a 3xx embedding
  reply is reported as an error instead of followed.
- **Serde's exact error texts:** invalid JSON is refused with the serde-style
  message from `pkg/mediatext` where possible, but invalid UTF-8 bytes report
  `invalid unicode code point` without serde's original column. Ok/error
  classification, vector filtering/order and `number out of range` rejection
  match.

## Accepted floating-point differences in media thumbnails

The media port keeps Rust's `f32` row/column centre weights and metric
arithmetic (`pkg/media/thumbs.blood`, checked bit-for-bit for saturation and
colourfulness in `pkg/media/thumbs_tests.blood`).  Rust's `exp()` and Blood's
`f32.exp()` can still differ in the last bit for individual weights, so a
frame's `texture` metric and a candidate's rank score may differ by at most one
ULP; candidate ordering and the selected JPEGs match Rust on the differential
corpus.  This is the only accepted floating-point difference in the media
packages.
