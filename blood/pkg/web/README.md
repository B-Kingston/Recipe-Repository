# web

How a package adds pages to the server. The examples are from `pkg/server_demo`, a working app; a
test compares them with it.

A request goes through the same steps as in Rust, in `web.answer`: htmx headers and flash →
same-origin check → 304 → sign-in → your handler. The access level of the matched route decides
which apply, also when the method is wrong (405). An unknown path is a bare 404.

## Feature and routes

A feature is one layer. It adds its routes, answers them, and hands everything else on.

```blood
priv const NOTES: u32 = 1
priv const N_PAGE: u32 = 1
```
```blood
pub layer Notes: web.Feature needs { web.Feature, web.Jobs, web.Live, NoteStore, std.sys.Clock } {
    fn routes(mut b: http.RouterBuilder) fails { http.RouteConflict } {
        web.route(mut b, .Get, "/notes", web.id(NOTES, N_PAGE))?
// …
        web.Feature.routes(mut b)?
    }

    fn handle(mut call: web.Call) -> server.Reply fails { web.Error } {
        if !call.is_for(NOTES) { return web.Feature.handle(mut call)? }
        match call.route() {
            N_PAGE => notes_page(call),
            N_ADD => add_note(call)?,
```

`is_for` comes first in `handle`, with nothing before it. The server refuses to start, and
`http.call_exchange` answers 500, when two features have one feature number, when a number is used
with two access levels, when one path has two, or when a feature does not pass requests on.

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

`pkg/server_demo/main.blood` binds the server; these are all the layers around `web.serve`:

```blood
            server.PeerNet,
            server.PeerPoll,
            server.Peers.Memory(web.MAX_BUFFERED, if opts.trust_proxy { 0u64 } else { server.MAX_CONNECTIONS_PER_PEER }),
            http.SseHub.MemoryWithKey(hub_key, web.hub_config()),
            web.Live.Hub(handle),
            web.LiveTokens.Memory,
            web.JobHooks.None,
            web.Jobs.Memory,
// …
            web.JobWork.End, ProbeWork, NoteWork,
            web.Feature.End, Probe, Notes,
            DemoGate,
            DemoErrors,
            web.Web.Exchange(opts.trust_proxy),
            web.Web.Worker(opts.trust_proxy),
            http.WorkerLane.FromPool(pool),
            http.Ticker.None,
            http.PipeLane.None,
```

A new feature goes at the end of the `web.Feature` line, its jobs at the end of the `web.JobWork` line.
The server listens on IPv4. With a proxy in front (`trust_proxy`) IPv6 visitors are told apart; an IPv6
peer that connects directly has no address, and all of them share one limit.

## Page, form, flash

```blood
priv fn add_note(call: web.Call) -> server.Reply needs { NoteStore, web.Live } fails { web.Error } {
    let form = call.form()?
    web.Form.validate(form, ["text"], ["text"])?
    let text: str = form.need("text")?.trim()
    if text == "" { fail web.Error.BadRequest("Write something first.") }
```

`need` is a required field of the Rust struct (422 without it), `get` an optional or defaulted one,
`all` a repeated one. Fail with the `web.Error` that Rust's `AppError` names; one page shows them all,
and details of `Internal` go to the log only. `call.param("id")?` is a path parameter,
`call.ctx.query("q")` a query field, `call.ctx.flash()` the notice key. Answer with `server.Reply.html`
for a page or a fragment (`call.ctx.is_htmx()` tells them apart), `server.Reply.redirect`,
`server.flash_redirect("/notes#notes", "added")`, `server.full_page_redirect` to a page with another
shell, or `server.finish_popup`. The `hx-*` response headers are added for you.

## Upload

The last argument of `web.route` is the body limit, 2 MiB when not given:

```blood
        web.route(mut b, .Post, "/notes/photo", web.id(NOTES, N_PHOTO), .Some(8_388_608u64))?
```
```blood
    let parts: multipart.Cursor = multipart.Cursor.new(call.ctx.body(), boundary, multipart.Limits.defaults())
    try {
        while parts.next_part()? is .Some(part) {
            if part.name == .Some("image") { return parts.data()?.len() }
```

A body over 64 KiB is refused unread unless the request has a token in `web.LiveTokens`. The accounts
package calls `LiveTokens.add` for a new session before it answers, `remove` when one ends, and loads
all before the server listens; the sync package does so for devices. All bodies share 512 MiB, then 503.
Public and `/v1` sign-in routes are capped at 64 KiB, and every body has a 15-second pause limit and
size-based 2 KiB/s minimum after 30 seconds' grace, within the 300-second whole-request deadline.

## Stream

```blood
    server.Reply.sse("notes/${call.session.user_id}", .Some("$count"), http.SseConfig { heartbeat_ms: 15_000u64 })
```

The second argument is the first event; `web.Live.publish(topic, text)` sends more, after the change
is in the database. Every stream ends on the last event, also one that was opening just then. A slow
client may miss events in between, so an event says what is so now ("changed", a revision), never a step.
If the event carries a value, publish that topic from one thread only: two threads can deliver an older
value last.

## Job

Work that outlives the request. The lane is `.Answers` when someone waits, `.Imports` for videos (four
are kept), `.Upkeep` for the rest. A `key` keeps a second one from starting.

```blood
    match web.Jobs.start(web.NewJob { id: id.clone(), owner: user, kind: "count", lane: .Answers, key: "count/$user" }) {
```
```blood
pub layer NoteWork: web.JobWork needs { web.JobWork, web.Jobs, NoteStore } {
    fn run(job: web.Job) -> web.JobState {
        if job.kind != "count" { return web.JobWork.run(job) }
```

`Jobs.get` reads it, `Jobs.wait` waits for its result. Every AI call holds `web.Slot.Ai("<user>/<provider>")`
(`""` for an API key), taken before the credential is read; reading a video holds `Slot.Media`, taken
before `Ai`. Long work checks `Jobs.cancelled(job.id)` between steps; a layer in place of
`web.JobHooks.None` kills the child process in `cancelled`. What must survive a restart is in the database.

Tests run a request through the whole chain in memory with `http.call_exchange`, as in `notes_tests.blood`.
