# https

Outgoing HTTP(S) client service over `pkg/http` (`http.Client`, `http.ClientFetch`, `HttpStream`,
`http.tls.Live`), with no proxy or `.netrc` handling and only `http`/`https` URLs.

## API

- `https.Https` — `send(req, cancel: Option<CancelToken>) -> Response fails { Error }`, one hop.
- `https.send(req)` — no redirect following; a 3xx is returned as the response.
- `https.send_with_cancel(req, token)` — explicit cross-thread cancellation.
- `https.send_following(req, max_redirects)` — follows 301/302/303/307/308 with strict defaults.
- `https.send_approved(req, max, approve: RedirectHop -> bool)` — invokes the callback per hop;
  false stops and returns the current 3xx response. `send_approved_cancel` adds cancellation.
  `RedirectHop.previous` is 1 on the first redirect (like reqwest `attempt.previous().len()`).
- `https.Https.Stub(config)` + `https.StubCtrl` — deterministic in-memory test layer.
- `https.Https.Live` — live layer over a caller-supplied `http.Client`.
- `https.Https.StrictLive` — self-contained live layer; owns its strict `http.Client.Reactor`
  so a caller cannot wire an allow-private or stale-pool client by mistake.
- `https.strict_client_config()` — strict `http.ClientReactorConfig`: cleartext permitted,
  private addresses refused, `max_idle_per_host = 0` (works around a Blood pooled-connection
  bug that loses writes on server-closed connections; each request dials fresh).
- `https.check_tls_roots()` — startup check; missing/empty system CA roots fail
  `Error.Tls { kind: TlsFailure.NoRoots }` instead of looking like a bad server.

`Request` fields: `method`, `url`, `headers`, `body`, `connect_timeout_ms` (default 10000),
`total_timeout_ms` (default 60000), `max_response_bytes` (default
`DEFAULT_MAX_RESPONSE_BYTES` = 8 MiB, enforced while reading; set per call with
`with_max_response_bytes`), `allow_private_ips` (default false). `Response` has `status`,
raw-header list `headers`, `body`, and final-hop `url`.

Redirects reject non-http/https targets and https-to-http downgrade, strip
`Authorization`/`Proxy-Authorization`/`x-api-key`/`Cookie` on cross-origin hops, drop `allow_private_ips`
when the origin changes, and turn 301/302 POST and 303 into GET without body/representation
headers. Duplicate `Location` headers stop as an ambiguous response. One wall-clock deadline
covers every redirect hop, DNS lookup, connect and body read. Certificate and hostname
verification are always on (custom roots come only from `std.sys.TlsRoots`). Errors
(`https.Error`) never contain URLs, headers, bodies, keys or passwords.

URLs and `Location` values are parsed with WHATWG rules (`std.url`): spaces, non-ASCII letters,
quotes and dot-segments are normalised/escaped like the Rust `url` crate. `pkg/http`'s strict
RFC 3986 request-target check additionally percent-encodes a few WHATWG-literal bytes such as
`|` (Rust's hyper sends `|` literally); percent-escape sequences already present are kept.

Default `User-Agent` is the neutral `DEFAULT_USER_AGENT` (`Recipe Repository/1.0`) unless the
caller sets a `User-Agent` header. The Rust app sets
`Recipe Repository/1.0 (recipe video importer)` only for the media page-metadata client, so that
client must pass `https.MEDIA_USER_AGENT` explicitly (other callers pass their own, e.g.
`resend-rs/0.19.0` for mail). `pkg/http` always emits a `User-Agent` header (it cannot omit it)
and defaults a body to `application/octet-stream` if no `Content-Type` is given.

## Wiring

Recommended (one layer, strict client owned internally):

```blood
provide {
    std.sys.Host, std.tasks.PoolTasks, http.DnsLookup, https.Https.StrictLive,
} { ... }
```

`Https.Live` remains available for tests/mocks; it needs `http.Client`,
`std.sys.Net`, `Clock`, `Poll`, `Random`, `TlsRoots`, `http.HostLookup`, and
`std.tasks.Tasks`, and should be given `http.Client.Reactor(https.strict_client_config())`
and the same ambient layers. `Https.Live` remembers only successful TLS-root reads per layer (a failed/missing
CA read is retried on the next HTTPS request), and start-up may also call
`https.check_tls_roots()`. Default requests (`allow_private_ips: false`) rely on
`pkg/http`'s post-DNS private-address check for the address actually dialled; `allow_private_ips:
true` uses a one-shot `http.ClientFetch` with private access enabled; cancellation tokens use
`HttpStream` with the token. `TestNet`/`TestLookup`/`SlowTestLookup` in `live_support_tests.blood`
exercise the strict paths against loopback.

## Resolver and limits

`pkg/http` uses synchronous `getaddrinfo`, which Blood cannot cancel or interrupt mid-call.
The compose service environment **must** set `RES_OPTIONS="timeout:1 attempts:1"` (and/or
`options timeout:1 attempts:1` in `/etc/resolv.conf`) so a dead resolver is bounded. Once it
returns after the request deadline, the expired deadline is reported as
`Error.Timeout { phase: Total }` (not `Dns`). The package also has no streaming body API;
bodies are buffered under the cap.

TLS is TLS 1.3 only (`pkg/tls`; TLS 1.2-only servers are refused, unlike Rust). Both IPv4 and
IPv6 addresses are resolved and dialled. HTTP/2 is not used. `testdata/` contains test-only
certificates/keys and a loopback Python server; they are not trusted elsewhere.
