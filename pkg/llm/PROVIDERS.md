# Provider notes (checked 2026-12-24)

Sources (official docs, fetched 2026-12-24):
- Anthropic Messages: https://platform.claude.com/docs/en/api/messages ; structured outputs:
  https://platform.claude.com/docs/en/build-with-claude/structured-outputs ; web search:
  https://platform.claude.com/docs/en/agents-and-tools/tool-use/web-search-tool ; adaptive
  thinking: https://platform.claude.com/docs/en/build-with-claude/adaptive-thinking ; models:
  https://platform.claude.com/docs/en/api/models-list ; rate limits:
  https://platform.claude.com/docs/en/api/rate-limits
- OpenAI Chat: https://platform.openai.com/docs/api-reference/chat
- OpenRouter: https://openrouter.ai/docs/quickstart and the models API reference
  https://openrouter.ai/docs/api/api-reference/models/list-all-models-and-their-properties
- xAI: https://docs.grok.com (API base https://api.grok.com; Chat Completions reference
  https://docs.grok.com/developers/rest-api-reference/inference/chat-completions)
- DeepSeek: https://api-docs.deepseek.com/ and /api/create-chat-completion/
- Groq: https://console.groq.com/docs/api-reference
- Together: https://docs.together.ai/docs/openai-api-compatibility
- Fireworks: https://docs.fireworks.ai/api-reference/chat-completions and
  https://docs.fireworks.ai/api-reference/list-models
- Cerebras: https://inference-docs.cerebras.ai/api-reference/chat-completions
- Google Gemini OpenAI compatibility: https://ai.google.dev/gemini-api/docs/openai
- Mistral: https://docs.mistral.ai/api/endpoint/chat and
  https://docs.mistral.ai/inference/conversations/structured-output/custom

## Current Node worker behaviour to keep

- Requests identify as the HTTP client's default `User-Agent: Recipe Repository/1.0`;
  API requests send JSON, `x-api-key` + `anthropic-version: 2023-06-01` (Anthropic) or
  `Authorization: Bearer` (OpenAI-style). The API key is redacted from every error/log.
- Anthropic endpoint: `POST {base}/v1/messages` (or `{base}/messages` when base ends in
  `/v1`). System prompt sent as one text block with ephemeral cache_control. Thinking:
  adaptive + `output_config.effort` from 4.6 on (xhigh -> max only on 4.6), else enabled
  budget 1024/4096/8192 and max_tokens budget+8192; adaptive max_tokens 21332 (below the documented 21,333 non-streaming bound). Web search
  only when `endpoint_has_web_search` (native base): `web_search_20250305`, generation
  max_uses 5, chat hosted-answer subcall max_uses 4, never forced. `pause_turn` sends the
  paused assistant content back unchanged, at most 5 continuations sharing one 10-minute
  deadline. Stop `max_tokens` and `refusal` map to errors. Search results come from
  `web_search_result` blocks and `web_search_result_location` citations; URLs normalized.
  Models: `GET {base}/v1/models?limit=1000[&after_id=]`, up to 20 pages.
- OpenAI native endpoint: generation uses `POST {base}/responses` with system/user input,
  `tools:[{type:"web_search"}]` + `tool_choice` required (grounded) or auto (gapfill),
  `reasoning:{effort}`, `text:{verbosity:"low"}`. Chat uses Responses with tools and hosted
  web_search medium. Incomplete status, refusal and search flag handled from Responses
  output. Models: `GET {base}/models`, sorted by `created` desc then id, deduped.
- OpenAI-compatible (`openai-compatible`) and other pi-ai specs: Chat Completions;
  custom server may have no key, base URL required, model required; conservative compat
  (no developer role, no reasoning_effort, no store); text-only input in the old worker
  (canSeePhotos false); no hosted search; no strict schema output (prompt-enforced JSON);
  model list `GET {base}/models` with optional Bearer.
- Provider presets for google/mistral/xai/deepseek/openrouter/groq/together/fireworks/
  cerebras store `base_url: ""` in the Rust app and the worker resolves them through
  pi-ai's catalogue. In Blood the `pkg/openai` layer must supply the documented default
  base URL per spec (table below). Cached web search stays only for openai/anthropic at
  their native base (endpoint_has_web_search).

## Per-provider differences (for pkg/claude and pkg/openai)

| Spec | Default base URL | Models list | Tools | Structured output | Images | Token limit field | Errors/notes |
|---|---|---|---|---|---|---|---|
| anthropic | https://api.anthropic.com | GET /v1/models, limit=1000, after_id | yes (client + server web_search) | output_config.format json_schema | base64 jpeg/png/gif/webp | max_tokens | 429/500/529 retry-after; error.type categories; 401 auth |
| openai | https://api.openai.com/v1 | GET /models | Chat Completions / Responses function tools; Responses web_search | Chat response_format json_schema; Responses text.format json_schema | image_url data URL | Chat max_completion_tokens (max_tokens deprecated); Responses max_output_tokens | 429/5xx; OpenAI error envelope; 401 auth |
| openrouter | https://openrouter.ai/api/v1 | GET /models (large; paginate/filters) | function tools; server tools per model | response_format supported per model | per model (image input modality) | max_tokens (alias max_completion_tokens per supported_parameters) | optional HTTP-Referer/app headers not needed; 429/5xx |
| xai | https://api.grok.com/v1 | GET /v1/models (docs list Models endpoint) | function tools; Responses has web search (not used today) | response_format (schema) | image input | max_completion_tokens (max_tokens deprecated) | 429/5xx; OpenAI-ish errors; Chat Completions deprecated |
| deepseek | https://api.deepseek.com | GET /models | function tools; provider web tools not used | response_format json_object only in Chat Completions (no json_schema) | no image input documented | max_tokens (default 8K non-thinking, 64K thinking) | 429/5xx; thinking via thinking/reasoning_effort; 401 auth |
| groq | https://api.groq.com/openai/v1 | GET /openai/v1/models | function tools | response_format json_schema on supported models, else json_object | image_url parts on vision models | max_completion_tokens (max_tokens deprecated) | OpenAI-shaped errors; 429/5xx; reasoning_effort |
| together | https://api.together.ai/v1 (old api.together.xyz/v1) | GET /v1/models | function tools | response_format json_schema | image_url data URIs | max_tokens | OpenAI-shaped errors, match HTTP status; usage shapes differ (top-level or *_details cached_tokens; reasoning_content) |
| fireworks | https://api.fireworks.ai/inference/v1 | account API GET /v1/accounts/{account_id}/models (paginated); OpenAI SDK /inference/v1/models | function tools | response_format json_schema/json_object | image_url data URI | max_tokens or max_completion_tokens (alias, not both) | 422 validation object; Bearer; context_length_exceeded_behavior default truncate |
| cerebras | https://api.cerebras.ai/v1 | GET /v1/models | function tools | response_format json_schema (strict flag) | image_url data URI (model-dependent, no external URLs) | max_completion_tokens | OpenAI-shaped; reasoning_effort; 429/5xx |
| google | https://generativelanguage.googleapis.com/v1beta/openai/ | GET /models | function tools | response_format json_schema | image_url data URI | max_completion_tokens (verify against current compat docs; max_tokens may be accepted) | Bearer; reasoning_effort maps to thinking; compat layer beta; Google Search grounding not used |
| mistral | https://api.mistral.ai/v1 | GET /v1/models | function tools | response_format json_schema/json_object | image_url data URI | max_tokens | OpenAI-like errors; 429/5xx; 422 validation detail list |
| openai-compatible | configured by user | GET {base}/models (key optional) | function tools | not required; prompt JSON (Node piAiModel compat) | none (text-only per old worker) | max_tokens | keyless for local servers; no developer role/reasoning/store |
