# Routes

The routing contract is the Rust source oracle (`src/main.rs::routes` and
`src/sync.rs::v1_router`). `blood/parity/routes-src.ts` parses those
tables; `blood/parity/routes-table.test.ts` compares this file and the
Blood registrations against them.

The Rust source declares **146** method+path routes:

- **130** Blood registrations cover every **127** non-dropped route:
  `/static/{*rest}` is served as `/static` and `/static/*path`, Axum's
  implicit `HEAD` on `GET /v1/blobs/{id}` is registered explicitly, and the
  Blood-only public backup status route `GET /healthz/backup` is added.
- **19** routes are dropped by design: **12** cloud sync settings routes and
  **7** ChatGPT/Claude subscription auth routes (API-key providers only).

Mail is parked rather than routed away: `/forgot`, `/reset/{token}`,
`/email/verify/{token}` and `/settings/email` are registered by the no-mail
recovery layer and answer 404/expired exactly as Rust does without a Resend
key. Starting with a non-blank `RESEND_API_KEY` is refused (see `ENV.md`).

## Wired routes (130 registrations)

### `accounts`

| Method | Path |
|---|---|
| GET | `/accounts/new` |
| POST | `/accounts/new` |
| POST | `/accounts/switch` |
| GET | `/login` |
| POST | `/login` |
| POST | `/logout` |
| POST | `/logout/all` |
| GET | `/settings/delete-account` |
| POST | `/settings/delete-account` |
| GET | `/settings/password` |
| POST | `/settings/password` |
| GET | `/setup` |
| POST | `/setup` |

### `chat`

| Method | Path |
|---|---|
| GET | `/recipes/{id}/chat` |
| POST | `/recipes/{id}/chat` |
| POST | `/recipes/{id}/chat/clear` |
| POST | `/recipes/{id}/chat/drawer` |
| POST | `/recipes/{id}/chat/{message_id}/accept` |
| POST | `/recipes/{id}/chat/{message_id}/deny` |
| POST | `/recipes/{id}/chat/{message_id}/note` |
| POST | `/recipes/{id}/chat/{message_id}/offer` |
| POST | `/recipes/{id}/chat/{message_id}/undo` |

### `drafts`

| Method | Path |
|---|---|
| GET | `/ai/drafts/{id}` |
| POST | `/ai/drafts/{id}/alter` |
| POST | `/ai/drafts/{id}/apply` |
| POST | `/ai/drafts/{id}/cancel` |
| GET | `/ai/drafts/{id}/stills/{seconds}` |
| GET | `/ai/drafts/{id}/thumb/{idx}` |
| GET | `/ai/generate` |
| POST | `/ai/generate` |

### `groups`

| Method | Path |
|---|---|
| GET | `/email/verify/{token}` |
| POST | `/email/verify/{token}` |
| GET | `/forgot` |
| POST | `/forgot` |
| GET | `/invites/{token}` |
| POST | `/invites/{token}/accept` |
| POST | `/invites/{token}/decline` |
| POST | `/invites/{token}/signup` |
| POST | `/recipes/{id}/share` |
| GET | `/reset/{token}` |
| POST | `/reset/{token}` |
| GET | `/settings/email` |
| POST | `/settings/email` |
| POST | `/settings/group/ai-grants` |
| POST | `/settings/group/ai-source` |
| POST | `/settings/group/invite` |
| POST | `/settings/group/invites/{id}/cancel` |
| POST | `/settings/group/leave` |

### `home`

| Method | Path |
|---|---|
| GET | `/` |
| POST | `/library/sort` |
| POST | `/library/view` |
| POST | `/recipes/{id}/filing` |

### `mediapages`

| Method | Path |
|---|---|
| GET | `/ai/import/{run_id}` |
| GET | `/ai/import/{run_id}/events` |
| GET | `/ai/import/{run_id}/frames/{url_index}/{file}` |
| GET | `/settings/media-debug` |
| POST | `/settings/media-debug` |
| GET | `/settings/media-debug/{run_id}` |
| GET | `/settings/media-debug/{run_id}/frames/{url_index}/{file}` |

### `model_updates`

| Method | Path |
|---|---|
| POST | `/model-updates/dismiss` |

### `notes`

| Method | Path |
|---|---|
| POST | `/recipes/{id}/notes` |
| POST | `/recipes/{id}/notes/{note_id}` |
| POST | `/recipes/{id}/notes/{note_id}/delete` |
| GET | `/recipes/{id}/notes/{note_id}/photo` |

### `photos`

| Method | Path |
|---|---|
| GET | `/recipes/{id}/candidate/{idx}` |
| POST | `/recipes/{id}/moments/capture` |
| GET | `/recipes/{id}/stills/{seconds}` |
| GET | `/recipes/{id}/thumbnail` |
| POST | `/recipes/{id}/thumbnail/choose` |
| POST | `/recipes/{id}/thumbnail/discard` |
| POST | `/recipes/{id}/thumbnail/recompute` |
| POST | `/recipes/{id}/thumbnail/remove` |
| POST | `/recipes/{id}/thumbnail/upload` |

### `recipes`

| Method | Path |
|---|---|
| GET | `/recipes/new` |
| GET | `/recipes/{id}` |
| POST | `/recipes/{id}` |
| POST | `/recipes/{id}/blocks` |
| POST | `/recipes/{id}/blocks/{block_id}` |
| POST | `/recipes/{id}/blocks/{block_id}/delete` |
| POST | `/recipes/{id}/blocks/{block_id}/move/{direction}` |
| POST | `/recipes/{id}/copy` |
| GET | `/recipes/{id}/delete` |
| POST | `/recipes/{id}/delete` |
| GET | `/recipes/{id}/versions/{version}` |
| POST | `/recipes/{id}/versions/{version}/delete` |
| POST | `/recipes/{id}/versions/{version}/restore` |

### `setup`

| Method | Path |
|---|---|
| GET | `/onboarding` |
| GET | `/onboarding/api-key` |
| POST | `/onboarding/complete` |
| POST | `/onboarding/endpoint` |
| POST | `/onboarding/skip` |
| GET | `/settings` |
| POST | `/settings` |
| POST | `/settings/endpoints` |
| POST | `/settings/endpoints/{id}/check` |
| POST | `/settings/endpoints/{id}/delete` |
| POST | `/settings/measurements` |
| POST | `/settings/media-cleaner` |
| GET | `/settings/models` |
| POST | `/settings/onboarding/restart` |
| POST | `/settings/recipe-chat` |
| POST | `/settings/search-engine` |
| POST | `/settings/step-moments` |
| POST | `/settings/web-search` |
| POST | `/settings/web-search/delete` |

### `site`

| Method | Path |
|---|---|
| GET | `/display.css` |
| GET | `/healthz` |
| GET | `/healthz/backup` |
| GET | `/settings/display` |
| POST | `/settings/display` |
| GET | `/static` |
| GET | `/static/*path` |

### `syncapi`

| Method | Path |
|---|---|
| POST | `/settings/devices/pair` |
| POST | `/settings/devices/{id}/remove` |
| GET | `/v1/account` |
| GET | `/v1/blobs/{id}` |
| HEAD | `/v1/blobs/{id}` |
| PUT | `/v1/blobs/{id}` |
| GET | `/v1/changes` |
| DELETE | `/v1/device` |
| GET | `/v1/devices` |
| DELETE | `/v1/devices/{id}` |
| GET | `/v1/live` |
| POST | `/v1/login` |
| POST | `/v1/pair` |
| POST | `/v1/push` |

### `transfer`

| Method | Path |
|---|---|
| GET | `/recipes/{id}/export` |
| GET | `/settings/library-data` |
| POST | `/settings/library-data` |
| GET | `/settings/library-data/export` |

## Dropped by design

### Cloud sync settings (12)

| Method | Path | Reason |
|---|---|---|
| POST | `/settings/cloud/start` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |
| POST | `/settings/cloud/verify` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |
| POST | `/settings/cloud/cancel` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |
| POST | `/settings/cloud/unlock` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |
| POST | `/settings/cloud/key` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |
| POST | `/settings/cloud/new-key` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |
| GET | `/settings/cloud/show-key` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |
| POST | `/settings/cloud/sync` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |
| POST | `/settings/cloud/unlink` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |
| POST | `/settings/cloud/passphrase` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |
| GET | `/settings/cloud/delete` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |
| POST | `/settings/cloud/delete` | Cloud hub client is not part of this port (`CLOUD_SYNC_URL` is inert). |

### Subscription auth (7)

| Method | Path | Reason |
|---|---|---|
| POST | `/settings/check/{provider}` | ChatGPT/Claude subscription sign-in is removed; API-key endpoints only. |
| POST | `/settings/disconnect/{provider}` | ChatGPT/Claude subscription sign-in is removed; API-key endpoints only. |
| GET | `/settings/authorise-codex` | ChatGPT/Claude subscription sign-in is removed; API-key endpoints only. |
| GET | `/settings/authorise-codex/status/{flow_id}` | ChatGPT/Claude subscription sign-in is removed; API-key endpoints only. |
| POST | `/settings/authorise-codex/check/{flow_id}` | ChatGPT/Claude subscription sign-in is removed; API-key endpoints only. |
| GET | `/settings/authorise-claude` | ChatGPT/Claude subscription sign-in is removed; API-key endpoints only. |
| POST | `/settings/authorise-claude` | ChatGPT/Claude subscription sign-in is removed; API-key endpoints only. |

