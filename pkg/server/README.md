# server

The mechanisms under `pkg/web`, on the released `pkg/http` package (`http`, v0.0.22). Write pages
against `pkg/web`; its README is the guide. This package never decides who may do what.

| File | What it holds |
|---|---|
| `ctx.blood` | `Ctx`: method, path, parameters, query, headers, cookies, body, `client_address`, flash. |
| `address.blood` | `forwarded_for` and `address_bucket` of `src/auth.rs`, on a port of Rust's address parser. |
| `fields.blood` | Form and query fields, decoded as Rust's `form_urlencoded`. |
| `reply.blood` | `Reply` (a response or an event stream), cookies, flash and htmx redirects, `not_modified`, `image_response`. |
| `middleware.blood` | The htmx response rules and the same-origin rule. `web.answer` applies them in order. |
| `peers.blood` | Client addresses, which `pkg/http` does not pass on, the per-peer connection cap, the claim on shared body memory and the body-arrival rate budget. |
| `static.blood` | Files under `/static`. |
| `events.blood` | `publish_event`: publishing alone does not wake the server. |

Facts worth knowing:

- A handler for `client_address` always gets a key. Rust skips a per-address limit when it has no
  address; here such clients share the key `unknown`.
- `Peers` learns an address by calling `getpeername` on accept and following the poll token, which
  equals `ConnId.raw()`. IPv6 peers are not known (`pkg/http` listens on IPv4 only).
- Open connections are capped at `MAX_CONNECTIONS_PER_PEER` (64) per address, evicting that
  address's oldest connection first, and at `MAX_CONNECTIONS` (4096) in total. `PeerNet` also
  refuses a request body below 2 KiB/s after a 30-second grace (capped by the 300-second request
  deadline) with `408`.
- `pkg/http` refuses `|`, `{`, `}`, `^`, backquote and backslash in a query with 400; Rust reads them.
- Workers have 8 MiB stacks. `http.WorkerPool.max_workers()` was 190 in a 3-CPU container.
- A stream's reply has `Connection: close` and no chunked encoding. Its heartbeat is `: keepalive`.
