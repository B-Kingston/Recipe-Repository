# aiclient integration notes

`pkg/aiclient` owns the recipe work over the shared `llm.Model` service:

- `generate(GenerateInput)` -> `aiwire.GeneratedReply`
- `clean(CleanInput)` -> `str`
- `chat(ChatInput)` -> `ChatOutcome` (reply, label, offer, tool calls, search,
  proposal, sources)
- `hosted_search_answer(model, query)` -> `Result<str, SearchError>`
- `web_search(WebSearchConfig, query)` and `web_search_config` -> search APIs
- pure helpers: `edit_tools`, `run_edit_tool`, `recipe_draft`, `chat_tools`,
  `run_chat_tool`, `chat_reply`, `extract_json`, `verified_sources`,
  `format_recipe_evidence`, `chat_sources`, `search_result_pages`.

`GenerateInput`, `ChatInput` and `CleanInput` accept `deadline_ms` and an
optional `cancel: Option<std.tasks.CancelToken>`; `llm` applies them to the
request, retry waits and Anthropic pause continuations.

## Wiring to the host worker

`pkg/aiworker` resolves the account's API-key endpoint (API keys only; the
ChatGPT/Claude subscription sign-in and Node worker are gone), builds the
provider layer from the endpoint spec, calls `aiclient`, and maps failures:

- `llm.ErrorKind.Auth` -> mark the endpoint login refused and return
  `web.Error.AiLoginRefused` with the Settings reader message.
- `llm.ErrorKind.Config` -> `AiNotConfigured` (or `MediaCleanerNotConfigured`
  for the cleaner).
- retryable `llm.Error` or output validation failures -> one host retry with
  backoff and generation `retry_guidance`; auth/config failures are never
  retried.
- success clears the endpoint's `auth_failed_at`.

For an Anthropic endpoint spec use `claude.Api`; call `.allow_private()` because
the account owner entered the base URL. Redirects are never followed.

```blood
let options = claude.ApiOptions.new(ep.api_key).at(ep.base_url).allow_private()
provide { claude.Api(options) } {
    aiclient.generate(aiclient.GenerateInput {
        model: model,
        prompt: prompt,
        system_prompt: system_prompt,
        effort: effort,
        search_mode: search_mode,
        label: "Anthropic",
    })?
}
```

The OpenAI way is `openai_plug.blood`: `openai_options(endpoint)` builds the
layer options from a stored endpoint (including a Fireworks account id when
the model path names one), and `openai_uses_responses(endpoint)` is true only
for spec `openai` at `https://api.openai.com/v1`. The host adds the branch next
to the `claude.Api` provide (Responses + hosted web search at native OpenAI,
Chat Completions for every other OpenAI-style endpoint). The same layers serve
model listing for `aiworker.EndpointModels.Live` (the `setup.EndpointModels`
service) and `Worker` model checks.

`aiworker.Worker.Live` takes the host database/settings/log/Jobs/HTTPS
services; `aiworker.EndpointModels.Live` needs `https.Https`, `Clock` and
`Tasks`. Wire them in the app provide chain next to `https.Https.StrictLive`
and `http.DnsLookup`.
