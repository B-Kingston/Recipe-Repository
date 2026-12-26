# llm: two HTTP formats behind one narrow interface (API keys only)

`pkg/llm` is pure (`caps: []`) and knows no recipes. It holds shared types and policy; provider layers implement `llm.Model` and keep provider-only options in their own constructors.

## Shared design

- `llm.Request`: model, system, ordered `messages`, `tools` (JSON Schema), `tool_choice`, `output` (Text | Json{schema,name}), `effort`, `max_tokens` (0 = layer default), `search` (hosted on/force/max_uses), `deadline_ms` (one wall-clock deadline for continuations and retries), `follow_pause` (true continues Anthropic pause_turn inside the layer), `cancel` (optional `std.tasks.CancelToken`).
- `Message{role, content}`; `Content` = Text, Image{media_type, data base64}, ToolUse{id, name, input}, ToolResult{tool_use_id, is_error, content}, Refusal, Thinking{text, signature}, Provider{kind, json} (provider-only blocks verbatim for replay). Anthropic `pause_turn`/thinking blocks and Responses reasoning items round-trip without loss.
- `Reply{content, stop, usage, model, served_search, citations, raw_stop}`; `Stop` = EndTurn, ToolUse, MaxTokens, StopSequence, Refusal, Pause, ContextLimit, Incomplete{reason}, Other{raw}; helpers `Reply.text/tool_calls/has_tool_use/is_refusal`, `Message.user/assistant/with_tool_results`, `Content.*`.
- `Error{kind, message (redacted), retryable, retry_after_ms, status}`; kinds Auth, Config, Input, Output, RateLimited, Server, Network, Timeout, Cancelled, Refused, BadReply, Unsupported, Rejected. `http_error` maps 401 or auth-error bodies (`authentication_error`, invalid key) -> Auth (never a 403 `permission_error`), 429 -> RateLimited, 5xx -> Server, 408 -> Timeout. Shared pure helpers: `redact`, `header_safe_key`, `status_retryable`, `parse_retry_after`, `plan_retry`, `RetryPolicy`, `Deadline`, `normalize_source_url`, `parse_effort`.
- Service: `shareable service Model { send(Request) -> Reply fails Error; list_models(Option<CancelToken>) -> Vec<str> fails Error; check(Option<CancelToken>) fails Error; }`, plus `llm.send/list_models/check` and cancellable wrappers.
- Provider-only options stay in the layer: `claude.ApiOptions` (base URL, key, anthropic-version, thinking budgets, cache control, search tool version); `openai.Options` (base URL, key, Chat Completions vs Responses, compat flags, store/verbosity, model-list style).

## Packages and the third way

- `pkg/llm`: these types, policy and service (this branch). `pkg/claude`: Anthropic Messages layer `claude.Api(opts)`, API key only, `pkg/https`, custom base URLs, hosted web search, adaptive/legacy thinking, structured output, images, tools, pause_turn, retries, list models, check (this branch).
- `pkg/openai` (another agent): OpenAI-style layer(s): Chat Completions at any base URL/key; Responses + hosted `web_search` at native `https://api.openai.com/v1`. This is the ONE plug-in point for the third way.
- `pkg/aiclient`: recipe work (generate, chat+edit tools, cleaner, models, check, web-search APIs) over `llm.Model`, same prompts/aiwire types/validation as Node, building the layer from the resolved backend (`openai` here). No general provider framework.

## Providers: every preset and provider id accepted today (docs fetched 2026-12-24)

| Preset key / id | Spec (default model) | Way | Notes |
|---|---|---|---|
| `pi` (`openai-codex`) | Codex subscription | none | API keys only; subscription dropped |
| `claude` (`anthropic`) | Claude subscription | none | API keys only; subscription dropped |
| `openai` | `openai` (gpt-5.6-luna) at https://api.openai.com/v1 | `pkg/openai` | Chat Completions; native base = Responses + web_search |
| `anthropic` | `anthropic` (claude-sonnet-5-5) at https://api.anthropic.com | `pkg/claude` | Messages + web_search_20250305 |
| `custom-anthropic` | `anthropic`, any base | `pkg/claude` | hosted search only at native base |
| `custom-openai` | `openai-compatible`, any base, key optional | `pkg/openai` | conservative Chat Completions (Node compat flags) |
| `google` | `google` (gemini-3.8-flash) | `pkg/openai` | documented OpenAI-compat URL https://generativelanguage.googleapis.com/v1beta/openai/ ; no Gemini-native grounding |
| `mistral` | `mistral` (mistral-large-latest) | `pkg/openai` | https://api.mistral.ai/v1 ; schema output, vision, max_tokens |
| `xai` | `xai` (grok-4.7) | `pkg/openai` | current host https://api.grok.com/v1 ; Chat Completions deprecated but live |
| `deepseek` | `deepseek` (deepseek-v4-pro) | `pkg/openai` | https://api.deepseek.com ; json_object only, no schema, thinking fields |
| `openrouter` | `openrouter` (anthropic/claude-sonnet-5.5) | `pkg/openai` | https://openrouter.ai/api/v1 ; per-model tools/schema/images |
| `groq` | `groq` (openai/gpt-oss-120b) | `pkg/openai` | https://api.groq.com/openai/v1 ; max_completion_tokens |
| `together` | `together` (deepseek-ai/DeepSeek-V4-Pro-0813) | `pkg/openai` | https://api.together.ai/v1 (docs; old .xyz) |
| `fireworks` | `fireworks` (accounts/fireworks/models/kimi-k3) | `pkg/openai` | https://api.fireworks.ai/inference/v1 ; model list account path |
| `cerebras` | `cerebras` (gpt-oss-120b) | `pkg/openai` | https://api.cerebras.ai/v1 ; max_completion_tokens, model-dependent images |

Every `PROVIDER_PRESETS` entry is covered. Presets without a native base store `""` today, so layers default the base URL per spec. `endpoint_has_web_search` stays as in Rust: only `openai`/`anthropic` at their native base. Details, doc URLs and the Node-worker behaviour kept per provider are in `pkg/llm/PROVIDERS.md`.

## Runtime wiring (Blood, no Node AI worker)

- `aiworker.Worker.Live` resolves the account's API-key endpoint, selects
  `claude.Api` or `pkg/openai` by spec, and runs `pkg/aiclient` generation, chat
  and media cleaning with the host's retries, deadlines, cancellation and login
  health.
- `aiworker.EndpointModels.Live` implements `setup.EndpointModels` for Settings
  model probes through the same provider layers.
- The old `pi/recipe-worker.ts` and its helpers stay in the tree only as the
  Node reference/oracle used by parity fixtures; the app no longer runs them.
  Subscription sign-in helpers and the Node runtime packages are not wired into
  the AI worker; models are API-key endpoints.
- `pi/local-media.py` remains the Python media helper; `cloud/` is the
  Cloudflare Worker hub.
