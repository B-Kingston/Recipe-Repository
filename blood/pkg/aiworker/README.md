# aiworker

The real AI worker service replacing the Node recipe worker. It resolves an
account's API-key endpoint, builds the provider layer (`claude.Api` or
`openai.Chat`/`openai.Responses`), calls `pkg/aiclient`, and owns retries,
deadlines, cancellation, logging and login health. ChatGPT/Claude
subscription sign-in is gone; endpoints with API keys are the only providers.

`Worker.Live(timeouts)` provides `aiworker.Worker`:
- `generate(GenerateInput) -> GenerateReply`: recipes through `aiclient.generate`,
  with one host retry and retry guidance when output validation fails.
- `chat(ChatInput) -> aiwire.ChatReply`: recipe chat including offers.
- `clean(CleanInput) -> str`: video-evidence cleaning for the cleaner provider.
- `list_models`, `discover_models`, `rediscover_models`, `cached_models`,
  `forget_models`, `check_endpoint`, `check_subscription` for Settings.

`EndpointModels.Live` implements `setup.EndpointModels`: it lists an endpoint's
models through the same provider layer, maps auth refusals to `Refused`, other
failures to `Failed`, and leaves login-row stamping to `setup`.

Wiring in the app provide chain needs `std.sys.Host`, `std.tasks.PoolTasks`,
`http.DnsLookup`, `https.Https.StrictLive`, database/settings/log/Jobs services,
then `aiworker.EndpointModels.Live` and `aiworker.Worker.Live(aiworker.Timeouts {})`.

Behaviour and safety:
- Private/LAN endpoint base URLs work for user-entered endpoints
  (`.allow_private()`); redirects are never followed.
- API keys stay in endpoint options and request headers, are redacted from
  errors and response logs, and never appear in request logs.
- Auth refusals stamp `ai_endpoints.auth_failed_at` and return
  `web.Error.AiLoginRefused` with the endpoint's Settings message; successful
  calls clear it; config failures map to `AiNotConfigured` or
  `MediaCleanerNotConfigured`.
- Job cancellation cancels in-flight provider calls and retry waits through a
  cancel token checked at each attempt and during backoff.
