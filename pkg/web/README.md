# web

How a package adds pages to the server. `pkg/site/site.blood` is a small real feature to copy from.

A request goes through these steps in `web.answer`: htmx headers and flash → same-origin check →
304 → sign-in → your handler. The access level of the matched route decides which apply, also when
the method is wrong (405). An unknown path is a bare 404.

## Feature and routes

A feature is one layer (`pub layer Name: web.Feature needs { web.Feature, ... }`). It adds its
routes with `web.route(mut b, method, pattern, web.id(FEATURE, ROUTE))`, answers them, and hands
everything else on to `web.Feature`.

`call.is_for(FEATURE)` comes first in `handle`, with nothing before it. The server refuses to
start, and `http.call_exchange` answers 500, when two features have one feature number, when a
number is used with two access levels, when one path has two, or when a feature does not pass
requests on.

**Access** is the third argument of `web.id`:

| | |
|---|---|
| *(nothing)* | Signed in. `call.session.user_id` and `call.session.menu` are set. |
| `.Public` | Anyone. The session is empty, also for someone signed in. Bodies up to 64 KiB, never more. |
| `.Raw` | `/v1` only: no web layers. The feature checks the bearer token itself. |

Handlers run on a worker thread and may block on the database. Work of more than a few seconds is a
job: at a stop, a handler has 8 seconds before the process ends. `web.fast_get` answers on the
server's own thread and must never wait.

## Main

The `provide` chain in `pkg/app/main.blood` binds the server. A new feature goes at the end of the
`web.Feature` line, its jobs at the end of the `web.JobWork` line. The server listens on IPv4 or
IPv6. With a proxy in front (`trust_proxy`) the left-most `X-Forwarded-For` address counts.

## Page, form, flash

`call.form()?` reads a posted form; `web.Form.validate` refuses duplicate and missing fields, `need`
is a required field (422 without it), `get` an optional one. Fail with a
`web.Error`; one page shows them all, and details of `Internal` go to the log only.
`call.param("id")?` is a path parameter, `call.ctx.query("q")` a query field, `call.ctx.flash()` the
notice key. Answer with `server.Reply.html` for a page or a fragment (`call.ctx.is_htmx()` tells
them apart), `server.Reply.redirect`, `server.flash_redirect("/path#part", "key")` or
`server.full_page_redirect` to a page with another shell. The `hx-*` response headers are added for
you.

## Upload

The last argument of `web.route` is the body limit, 2 MiB when not given. Read a multipart body with
`multipart.Cursor` (see `pkg/photos`).

A body over 64 KiB is refused unread unless the request has a token in `web.LiveTokens`. The accounts
package adds a new session before it answers, removes it when one ends, and loads all before the
server listens; the sync package does so for devices. All bodies in memory share
`web.MAX_BUFFERED`, then 503. Public and `/v1` sign-in routes are capped at 64 KiB, and every body
has a 15-second pause limit and a size-based 2 KiB/s minimum after 30 seconds' grace, within the
300-second whole-request deadline.

## Stream

`server.Reply.sse(topic, first_event, config)` opens a live stream (see `pkg/syncapi`).
`web.Live.publish(topic, text)` sends more, after the change is in the database. Every stream ends
on the last event, also one that was opening just then. A slow client may miss events in between, so
an event says what is so now ("changed", a revision), never a step. If the event carries a value,
publish that topic from one thread only: two threads can deliver an older value last.

## Job

Work that outlives the request: `web.Jobs.start(web.NewJob { .. })` and a `web.JobWork` layer (see
`pkg/model_updates`). The lane is `.Answers` when someone waits, `.Imports` for videos (four are
kept), `.Upkeep` for the rest. A `key` keeps a second one from starting.

`Jobs.get` reads it, `Jobs.wait` waits for its result. Every AI call holds
`web.Slot.Ai("<user>/<provider>")` (`""` for an API key), taken before the credential is read;
reading a video holds `Slot.Media`, taken before `Ai`. Long work checks `Jobs.cancelled(job.id)`
between steps; a layer in place of `web.JobHooks.None` kills the child process in `cancelled`. What
must survive a restart is in the database.

Tests run a request through the whole chain in memory with `http.call_exchange`, as in
`web_tests.blood`.
