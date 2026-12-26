# claude

Anthropic Messages client over `https.Https`: text, images, tools, structured
output, adaptive/legacy thinking, hosted web search, retries, model listing and
login checks. Keys stay inside `claude.ApiOptions` and never appear in errors,
logs or `Show`.

```blood
let options: claude.ApiOptions = claude.ApiOptions.new(api_key)
let request: llm.Request = llm.Request {
    model: "claude-sonnet-5-5",
    system: "Answer in one short sentence.",
    messages: [llm.Message.user("What can I cook with chickpeas and lemon?")],
    effort: .Low,
}
provide { claude.Api(options) } {
    let reply: llm.Reply = llm.send(request)?
    reply.text()
}
```

Compiled in `pkg/claude/readme_example.blood` and run over an HTTPS stub by
`pkg/claude/readme_tests.blood`. Add `claude`, `llm` and `https` dependencies;
provide `std.sys.Host`, `std.tasks.PoolTasks`, `http.DnsLookup` and
`https.Https.StrictLive` at the program root.

Options: `ApiOptions.new(api_key)`, `.at(base_url)` (empty means the public API),
`.attempts(n)` (0 clamps to 1), `.max_bytes(n)` (default 4 MiB), `.backoff(base_ms, max_ms)` and
`.allow_private()` for an account-entered LAN/home endpoint. Redirects are never
followed; private addresses stay blocked unless opted in.

Behaviour:
- Thinking: adaptive from 4.6 with `output_config.effort`; earlier models use
  effort-scaled budgets. Non-streaming requests stay at `max_tokens: 21332`,
  below the documented 21,333 bound so a full recipe and thinking finish within
  the 10-minute non-streaming limit.
- `pause_turn` replays raw blocks up to five times within one deadline.
- Retries cover 408/409/425/429/5xx (including 529), retry-after, transport
  failures and cancellation during waits; auth refusals are never retried.
- Model lists page `?limit=1000&after_id=` up to 20 pages, encode tokens, drop
  blank ids and honor cancellation.
- `Https` uses a synchronous resolver for DNS; a stuck lookup can overrun the
  deadline. `claude` reports `Timeout` once the deadline has expired and does
  not retry past it.
