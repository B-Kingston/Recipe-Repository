# Problems found in Blood

Found while porting this app. Blood 0.0.22 (#22a8a91f), Linux x86-64.
Entries reported upstream link to their issue.

An entry goes under **Bugs** only after its reproduction has been run again by
the lead. Agents write theirs to `/tmp/opencode/blood-bugs/<package>.md`; the lead
checks them and moves them here.

## Bugs

### B1. `bsqlite`: `INSERT OR REPLACE` fails in a trigger fired by a cascading delete

Found 2026-12-24. Reported: https://github.com/anomalyco/blood/issues/3667

Wrong result: a valid statement is refused. `INSERT OR IGNORE` fails the same way.
Cause: `events.blood:575` and `bind.blood:694` give cascaded deletes an explicit ABORT,
which overrides the trigger's own conflict clause.

```sql
PRAGMA foreign_keys=ON;
CREATE TABLE p(id TEXT PRIMARY KEY);
CREATE TABLE ch(id TEXT PRIMARY KEY, p TEXT REFERENCES p(id) ON DELETE CASCADE);
CREATE TABLE d(id TEXT PRIMARY KEY, k TEXT);
CREATE TRIGGER t AFTER DELETE ON ch BEGIN
  INSERT OR REPLACE INTO d VALUES(OLD.id,'new');
END;
INSERT INTO d VALUES('c','old');
INSERT INTO p VALUES('p');
INSERT INTO ch VALUES('c','p');
DELETE FROM p;
SELECT * FROM d;
```

- Expected (C SQLite 3.46.1): `c|new`
- Actual: `bsqlite: constraint failed`
- It works if `d` has no row `c` yet, or if `ch` is deleted from directly.
- Workaround: `DELETE FROM d WHERE id = OLD.id; INSERT INTO d ...`

### B2. HTTP client reuses a pooled connection the server has already closed

Found 2026-12-24. Already reported by others: https://github.com/anomalyco/blood/issues/3228.

Lost requests: a POST, PUT or DELETE fails and the server never sees it. GET and HEAD
are saved by the automatic retry.
Cause: `pool_transport_quiet` (`pkg/http/h1/outbound_reactor_pool.blood:23`) only asks
`Net.readable`, which is still 0 after the server closes. The comment above
`pool_slot_has_ready_event` knows this, but nothing polls while the client is idle.

Reproduce: a server answers one keep-alive request and closes 100 ms later. Send a POST,
wait 0.3 s or 3 s, send another.

- Expected (Rust `reqwest`): 4 of 4 succeed.
- Actual: 2 of 4. The rest fail with `BodyRead` over http and `Tls { Closed }` over https
  when the server sends no `close_notify`.
- Workaround: `.with_max_idle_per_host(0u64)`, at the cost of a new connection per request.

### B3. Reading a `view` field of a struct fails inside the compiler

Found 2026-12-24. Already reported by others: https://github.com/anomalyco/blood/issues/552.

`invalid_bir (rule 33)` comes from lowering. The checker should either accept the struct
or refuse the field.

```blood
pub struct Holder { priv input: view [u8] }
pub fn Holder.len(h: Holder) -> u64 { h.input.len() }
```

- Workaround: pass the slice as a parameter instead of storing it.

### B4. A callback's declared failure is refused once the function needs `Tasks`

Found 2026-12-24. Already reported by others: https://github.com/anomalyco/blood/issues/2425. May be a deliberate limit; if so, the hint is wrong,
because the contract already permits forwarding.

```blood
priv fn seq<R: ?Discard, E>(f: |u64| -> R from { f } fails E) -> R fails E { f(1u64)? }
priv fn tasks<R: ?Discard, E>(f: |u64| -> R from { f } fails E) -> R
    needs { std.tasks.Tasks } fails E { f(1u64)? }
```

- A callback that uses `?` compiles with `seq`. With `tasks` it gives
  `undeclared_failure: this fail raises a type the signature does not name`.
- Workaround: return a `std.Result` from the callback.

### B5. `bsqlite`: `DELETE` and `UPDATE` with a computed key read the whole table

Found 2026-12-24. Reported: https://github.com/anomalyco/blood/issues/4015. The result is right, only the time is wrong.

```sql
CREATE TABLE d(k TEXT PRIMARY KEY, v TEXT);   -- filled with 50,000 rows
DELETE FROM d WHERE k = 'k7';                 -- 0.34 ms
DELETE FROM d WHERE k = 'k'||'5';             -- 333 ms
```

- Also slow (about 280 to 320 ms): `k IN (SELECT 'k'||'17')`, `k >= 'k'||'9' AND k <= 'k'||'9'`,
  `rowid = (SELECT ...)`, and the same forms of `UPDATE`. C SQLite uses the primary key.
- `INSERT ... ON CONFLICT(k) DO UPDATE` with a computed key is fast (0.42 ms).
- Workaround: compute the key first and bind it. In a trigger that is not possible directly.

### B6. Host lookup ignores `connect_ms` and `total_ms`

Found 2026-12-24. Already reported by others: https://github.com/anomalyco/blood/issues/490.

With a DNS server that receives a query and never answers, a request limited to 1 s takes about
10 s (the libc resolver's own timeout). `ClientFetch` and `ClientTimeout` document `connect_ms`
as covering DNS and `total_ms` as a total ceiling; `getaddrinfo` runs synchronously and the
deadline is only checked after it returns. (`HttpStream.open_with_cancel` warns of this in its
doc comment, but the public timeout contract still promises it.)

```blood
provide { std.sys.Host, http.DnsLookup, http.ClientFetch(http.ClientFetchConfig { allow_http: true }) } {
    let req = http.ClientRequest.get("http://hang.test/")
        .with_timeout(http.ClientTimeout { connect_ms: 1_000, headers_ms: 1_000, total_ms: 1_000, idle_ms: 1_000 })
    let _ = http.Client.execute(req)?
}
```

- Expected (Rust `reqwest`): `Timeout` after about 1 s.
- Actual: `Timeout` after 10,017 ms (a `Dns` error on the non-fetch path).
- Workaround: set `options timeout:1 attempts:1` in `resolv.conf`, or resolve the address first.

### B7. `SseHub.publish` from another thread does not wake the server

Found 2026-12-24. Reported: https://github.com/anomalyco/blood/issues/4078.

`SseHub.publish` queues frames and returns, but nothing wakes the reactor. A frame pushed from a
background task waits until the next socket event or timer. The `SseHub` docs say background
workers and forked tasks can publish without touching the reactor thread.

```blood
// a GET /events route subscribes meta.conn_id to "events" and returns
// Outcome.Sse { head: ResponseHead.sse(), config: SseConfig { heartbeat_ms: 15_000, ... }, flight: ... }
// another task, with no ServerHandle.wake():
http.SseHub.publish("events", http.SseFrame.data("tick"))
```

- Expected: the subscriber receives `data: tick` within 250 ms.
- Actual: nothing for 1.5 s while ticks queue; one unrelated `GET /ok` wakes the reactor and
  all six frames arrive at once.
- Workaround: call `ServerHandle.wake()` after publishing.

### B8. A row of a nested `const` array is copied to the stack before a load reads it

Found 2026-12-24. Not reported: the documentation promises this only for "eligible" arrays, so it is a
small missed optimisation rather than a clear bug.

`traps.md` promises that read-only slices and index reads of baked `const` arrays, including
nested slices, load directly from `.rodata` with no `alloca` or stack copy. A row of a nested
array is copied to the stack first, then loaded at an offset from that copy.

```blood
priv const ROWS: [[u8; 40]; 2] = [[1; 40], [2; 40]]

@inline(never)
pub fn row(row: u64, at: u64) -> simd<u8, 32> { std.simd.u8x32.load(ROWS[row], at & 7) }
```

- Expected: one `vmovups` load from the constant (as a flat `[u8; 80]` already does).
- Actual: `vmovups` stores the row at `-0x30(%rbp)` (and its tail at `-0x10(%rbp)`), then loads
  from the stack at `-0x30(%rbp,%rdx)`.
- Workaround: use a flat array and index `row * 40 + at`.

### B9. Withdrawn

Text holding a NUL byte becomes a number in an INTEGER column. SQLite 3.55.0, the version
`bsqlite` follows, gives the same result; only older ones (3.46.1) differ. Compare with 3.55
from now on (`apk add sqlite` in `alpine:edge`).

## Missing features and unclear errors

`bsqlite`'s README says trigger bodies and TEMP objects are restricted, so these
are gaps rather than bugs. C SQLite accepts all of them.

- **G1. Upsert in a trigger body** (`INSERT ... ON CONFLICT(id) DO UPDATE`) is
  reported as `SQL syntax error at byte 19`. The SQL is valid, so "unsupported"
  would be the right error.
- **G2. Scalar subquery in a trigger body**
  (`INSERT INTO d VALUES(NEW.id, (SELECT count(*) FROM p))`): `unsupported SQLite feature`.
- **G3. `CREATE TEMP TABLE` and `CREATE TABLE ... AS SELECT`**: `unsupported SQLite feature`.
- **G4. `LIMIT 'abc'`** gives a syntax error; C SQLite gives `datatype mismatch`.
  Both refuse it, so only the message differs.
- **G5. A constant as an array length** (`[u8; N]`): `expected literal type size`.
- **G6. No server setting for the 32-header, 8 KiB request head limit.** Found 2026-12-24.
  Already reported by others: https://github.com/anomalyco/blood/issues/314. Repro: `GET /healthz` with 33 header fields returns `431`;
  `ServerConfig`/`Config` cannot raise it (`h1/conn.blood:249` hard-codes `8192, 32`, and
  nothing in `server/` calls `Conn.with_limits`). Expected: a server setting, since
  `Conn.with_limits` documents raising limits for large-header edges. Workaround: strip
  headers at the proxy or patch `pkg/http`.
- **G7. A worker reply over `max_response_bytes` closes the connection with no answer or log.**
  Found 2026-12-24. Not reported yet. Repro: `GET` on a `BodyPlan.Worker` route returning
  `Response.text(200, std.text.repeat("x", 17_000_000))` under the default `WorkerConfig`
  (16 MiB) leaves the client with 0 bytes and no log line; the stream closes with
  `StreamCloseReason.Overflow`. Expected: a 500 (or another reply) and/or a logged error.
  Workaround: raise `WorkerConfig.max_response_bytes`, or stream with `Outcome.Pull`.
- **G8. `bsqlite` refuses valid SQL.** Found 2026-12-24. Not reported yet. Repro and actual:
  - `SELECT 1 FROM t WHERE upper(k) BETWEEN ? AND 'z'` with a bound parameter through
    `sql.Db.run`/`sql.query` gives `sql.Error.Usage` (direct `Database.query_params` accepts
    it; `upper(k) >= ? AND upper(k) <= 'z'` works).
  - `SELECT k FROM t WHERE (SELECT count(*) FROM u WHERE EXISTS(SELECT 1 FROM u z WHERE z.k=t.k))=0`
    gives `NotFound`; C SQLite returns the row. General correlated subqueries are documented
    unsupported, but the error should say so.
  - `SELECT 2147483648 FROM t ORDER BY 2147483648` gives `SQL syntax error at byte 34`;
    C SQLite returns `2147483648`.
  - `SELECT count(*) FROM a GROUP BY y ORDER BY 1` (300,000 groups) fails with
    `query exceeds resource limit` (`sql.Error.Internal`); 200,000 groups works, C SQLite
    answers 300,000 rows in 0.44 s. Expected: valid SQL runs (or a documented limit).
  Workaround: rewrite BETWEEN as `>= AND <=`; avoid deep correlated subqueries and large
  constant ORDER BY terms; split/limit large GROUP BY work or use C SQLite.
