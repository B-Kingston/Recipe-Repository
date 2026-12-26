# openai
OpenAI-style clients for `llm.Model`: `openai.Chat(options)` (Chat Completions at
any OpenAI-style base URL) and `openai.Responses(options)` (Responses + hosted
`web_search`, native `https://api.openai.com/v1` only).
```blood
let options: openai.Options = openai.Options { spec: "openrouter", api_key: api_key }
let request: llm.Request = llm.Request {
    model: "tencent/hy4.1-flash",
    system: "Answer in one short sentence.",
    messages: [llm.Message.user("What can I cook with chickpeas and lemon?")],
}
let reply: llm.Reply = llm.send(request)?
```
```blood
let options: openai.Options = openai.Options { spec: "openai", api_key: api_key }
let request: llm.Request = llm.Request {
    model: "gpt-5.6-luna",
    messages: [llm.Message.user("What can I cook with chickpeas and lemon?")],
    search: llm.Search.hosted(),
    effort: .Low,
}
let reply: llm.Reply = llm.send(request)?
```
Both blocks compile in `pkg/openai/readme_example.blood` and run over stubs by
`pkg/openai/readme_tests.blood` (OpenRouter `/chat/completions`, OpenAI `/responses`).
Add deps `openai`, `llm`, `http`, `https` (caps `.Clock .Fs .Net .Process .Random .Scheduler`)
and provide `std.sys.Host`, `std.tasks.PoolTasks`, `http.DnsLookup`, `https.Https.StrictLive`.
## Options and provider table
`openai.Options`: `spec` (default `"openai"`), `base_url` (empty = documented; required
for `openai-compatible`), `api_key` (never shown), `compat`, `store`, `verbosity`,
`model_list`, `fireworks_account` (empty = public `fireworks`), `retry`,
`max_response_bytes` (default **1 MiB** replies; model lists up to 4 MiB). `PROVIDERS`
holds base URL, docs, token default/source, structured level, tools/images, reasoning
style and model-list fallback. Only `openai-compatible` changes base URL; HTTPS is
required except private/loopback (not public IPv6 or mapped). Query/fragment URLs are
refused; redirects are never followed (3xx is an error); no provider SDK headers send.
### Output token limit
Unset requests send the table value unless the provider documents a large omitted default.
| Provider | Field | Unset | Source / reason |
|---|---|---|---|
| OpenRouter | `max_completion_tokens` | 65,536 | https://openrouter.ai/docs/cookbook/evaluate-and-optimize/model-migrations/gemini-4 — omitted forwards upstream; default budget 65,536 sent explicitly |
| OpenAI | `max_completion_tokens` / `max_output_tokens` | 65,536 | https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create — no default documented |
| xAI | `max_completion_tokens` | omitted | https://docs.grok.com/developers/rest-api-reference/inference/chat-completions — defaults to 128,000 |
| DeepSeek | `max_tokens` | 65,536 | https://api-docs.deepseek.com/api/create-chat-completion/ — default 8K non-thinking, 64K thinking |
| Groq | `max_completion_tokens` | 32,768 | https://console.groq.com/docs/reasoning — default 1,024 too low |
| Together | `max_tokens` | omitted | https://docs.together.ai/docs/inference/chat/parameters — typical default unset until context limit |
| Fireworks | `max_completion_tokens` | 65,536 | https://docs.fireworks.ai/faq/models/inference/limitations-controls — default 2K; clamped to context |
| Cerebras | `max_completion_tokens` | 32,768 | https://inference-docs.cerebras.ai/api-reference/chat-completions — default about 16K |
| Google | `max_completion_tokens` | 32,768 | https://docs.cloud.google.com/gemini/platform/models/start/openai — alias documented, no default |
| Mistral | `max_tokens` | 32,768 | https://docs.mistral.ai/api/endpoint/chat/ — no default documented |
| OpenAI-compatible | `max_completion_tokens` | 16,384 | No provider docs; matches Node pi-ai 1.3.0 custom model |

## Behaviour
Chat: roles, images, tools, `tool_choice`, schema fallback, per-provider reasoning
(Together effort per model as Node pi-ai 1.3.0), Node usage precedence, finish reasons
(unknown is an error), errors in 200 bodies, guardrail 404/200 messages, short-key-safe
redaction, Fireworks account paginated model lists with Set dedupe and 5,000-name cap.
Responses adds hosted search/citations, `reasoning.encrypted_content` + `summary: "auto"`,
verbatim item replay, `failed`/`server_error` retryability. Both share retries, deadline,
cancel, a 131,072-token JSON structure cap for replies (model lists 524,288), and no secret in errors or logs.
