# Environment variables

The Blood server reads its environment in the same places as the Rust reference.
User-visible configuration is read once at startup (`app/config.blood:load_config`)
and carried in `base.Settings`; the remaining startup/process values are read at
the point named below. Environment variables are never logged.

| Name | Default | Read by | Meaning |
|---|---|---|---|
| `APP_BIND` | `0.0.0.0:3000` | `app/config.blood:load_config`; `app/main.blood:healthcheck` | Listen address (`host:port`, IPv4 or bracketed IPv6). `--healthcheck` uses its port with loopback. |
| `DATABASE_URL` | `sqlite:recipes.sqlite3` | `app/config.blood:load_config` | SQLite path in sqlx form (`sqlite:path`, `sqlite:///path`); query options are dropped. Missing parent directories do not get created. |
| `PI_MODEL` | `gpt-6-luna` | `app/config.blood:load_config` | Initial Codex model for new accounts (`base.Config.model`). |
| `PI_SEARCH_ENABLED` | `true` | `app/config.blood:load_config` | Bool: allow web search in generation, video imports and recipe chat when the endpoint supports it. `false` forces search off. |
| `TRUST_PROXY_HEADERS` | `false` | `app/config.blood:load_config` | Bool: count sign-in and reset limits and the same-origin check from the left-most `X-Forwarded-For`/forwarded host instead of the peer address. Set only behind a proxy that overwrites the header. |
| `THUMBNAILS_ENABLED` | `true` | `app/config.blood:load_config`; `media/types.blood:MediaEnvValues.from_process` | Bool: extract dish-photo candidates and let the recipe page pick video frames. Both places read the same bool spelling. |
| `EMBEDDING_URL` | unset | `app/config.blood:load_config` | Base URL of the EmbeddingGemma 2 sidecar; trimmed, blank means off. Without it search falls back to BM25, imports skip moments and dish photos keep heuristic order. |
| `RESEND_API_KEY` | unset | `app/config.blood:load_config`; checked in `app/main.blood:run_inner` | This no-mail build **refuses to start** when it is non-blank (`mail_refusal`); unset it to run. The key is never logged. |
| `RESEND_FROM` | unset | `app/config.blood:load_config` | Parsed into `base.Config` for the mail contract; unused while mail is parked. |
| `PUBLIC_BASE_URL` | unset | `app/config.blood:load_config` | Validated http(s) base URL for mailed links when recovery is enabled; no request `Host` header is used for recovery links. Unused while mail is parked. |
| `CLOUD_SYNC_URL` | unset | `app/config.blood:load_config` | Parsed into `base.Config`; cloud sync is a dropped feature in this port and no outbound cloud requests are made. |
| `MODEL_UPDATE_CHECK` | `true` | `app/main.blood:run_wired` | Bool: start the daily model-update check at startup. |
| `RUST_LOG` | `kindle_recipes=info` | `app/main.blood:run_inner` via `log_level_from` | Comma-separated `target=level` or bare level directives; the most verbose recognized level wins, default `info`. |
| `BACKUP_DIR` | `/data/backups` | `app/backup.blood:backup_directory` | Directory for startup/pre-migration/manual backups and the backup health state; also accepts `--backup-now PATH` and `--backup-accept`. |
| `TMPDIR` / `TEMP` / `TMP` | `/tmp` | `app/config.blood` via `std.sys.temp_dir_for`; `proc/temp.blood:system_temp_dir` | Scratch directory for uploads, media work directories and temporary auth files. Startup sweeps stale `kindle-recipes-*` entries. |
| `PARITY_ALLOW_PRIVATE_AI_HOSTS` | `false` | `app/config.blood:load_config` | Internal parity-harness only: permits provider hostnames to resolve to the harness private TLS stub. Unset in production; explicit private endpoint URLs are allowed without it. |
| `MEDIA_COOKIES_FILE` | unset | `media/types.blood:MediaEnvValues.from_process` | Cookie jar passed to `yt-dlp`; a missing file produces a warning, not a failure. |
| `MEDIA_WHISPER_MODEL` | `base` | `media/types.blood:MediaEnvValues.from_process` | faster-whisper model size for local transcription. |
| `MEDIA_WHISPER_TASK` | `transcribe` | `media/types.blood:MediaEnvValues.from_process` | faster-whisper task (`transcribe` or `translate`). |

## Bool spellings

`base.env_bool` accepts case-insensitive `1`, `true`, `yes`, `on` as true and
`0`, `false`, `no`, `off` as false after trimming whitespace; an unset or
unrecognized value keeps the default, matching Rust's `env_bool`.

## Not read by the production Blood image

`MEDIA_MODEL_CACHE`, `HF_HOME` and `XDG_CACHE_HOME` are set in the production
Dockerfile for the Python media helper's model cache; the Blood server itself
does not read them. `NODE_EXTRA_CA_CERTS` belongs only to the parity Node side;
Blood uses its own TLS roots. The dropped mail and cloud features do not read
`RESEND_BASE_URL`, SMTP settings or cloud credentials.
