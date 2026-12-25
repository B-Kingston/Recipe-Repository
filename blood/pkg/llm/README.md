# llm

The provider-neutral model layer: request/reply/error types, retry and deadline
policy, key redaction and source-URL normalization. Provider packages implement
`llm.Model` (`claude.Api`, `openai.Chat`/`openai.Responses`).

```blood
let request: llm.Request = llm.Request {
    model: "gpt-5.6-luna",
    system: "Answer in one short sentence.",
    messages: [llm.Message.user("What can I cook with chickpeas and lemon?")],
    effort: .Low,
}
let reply: llm.Reply = llm.send(request)?
reply.text()
```

Compiled in `pkg/llm/readme_example.blood` and run over a fake `llm.Model` by
`pkg/llm/readme_tests.blood`.

`llm.Request` carries ordered messages, JSON-schema tools, structured output,
reasoning effort, max tokens (0 = provider default), hosted search, one
wall-clock deadline, Anthropic pause continuation and an optional cancel token.
`Reply` exposes text, tool calls, refusal, usage, citations and stop reason.

Policy:
- `Error.kind` is Auth for 401 or auth-error bodies (`authentication_error`,
  `invalid x-api-key`), never a 403 `permission_error`; 408 is Timeout; 429,
  5xx and 529 are retryable; retry waits honor `retry-after` and the deadline.
- `redact` replaces any non-empty key, including short keys. `header_safe_key`
  accepts printable ASCII keys up to 4096 bytes.
- Text limits count UTF-16 code units like JavaScript.
- `normalize_source_url` keeps http(s), userinfo, path, query (without
  fragment) and trims trailing path slashes.
- Cancellation is checked before requests, retries and waits. A blocked
  synchronous resolver can still overrun a deadline; the provider layer then
  reports Timeout and does not retry.
