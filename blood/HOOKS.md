# Wiring hooks

`app/main.blood` builds the whole server in one `provide` chain. A **hook** is a
`shareable service` whose default layer is unavailable and whose production layer
is supplied by a package that owns the data or side effect. Hooks are how the
features stay independent of `app` and of each other.

## Start-up refusal

`app.missing_hooks()` (`pkg/app/state.blood`) asks every required hook for
`ready()` and returns one combined list of names:

- `accounts.GroupLeave`, `accounts.GroupInfo`, `accounts.OnboardingCheck`,
  `accounts.DeviceSessions`, `accounts.AccountCleanup`
- `groups.SettingsPage`
- `setup.EndpointModels`, `setup.DevicesPanel`
- `search.SearchRuntime`
- `photos.PhotoJobs`
- `recipes.RecipeHooks`

`app.main` (`app.run(false)`) logs the list and exits with status 1 **before
serving** while any name is missing or not ready. There is no environment switch
to skip this check. `app_preview.main` calls `app.run(true)` for partial-join
parity builds only: it prints a loud warning on stderr and continues, and its
package is never copied into the production image.

## Required hooks and their production layers

Every layer below has `ready() == true`; the default/missing/test layers return
`false`.

| Hook (`service` file) | Purpose | Production layer in `app/main.blood` | Implementing package |
|---|---|---|---|
| `accounts.GroupLeave` (`accounts/hooks.blood`) | Remove a deleted account's group membership/grants inside the delete transaction | `groups.GroupLeaveHook` | `groups/hooks.blood` |
| `accounts.GroupInfo` (`accounts/hooks.blood`) | List group members who borrow the account's AI logins (delete warning) | `groups.GroupInfoHook` | `groups/hooks.blood` |
| `accounts.OnboardingCheck` (`accounts/hooks.blood`) | Decide whether sign-in lands on `/onboarding` | `setup.OnboardingCheck.ApiKey` | `setup/onboarding.blood` |
| `accounts.DeviceSessions` (`accounts/hooks.blood`) | Revoke device tokens and pairing codes on password/account changes | `accounts.DeviceSessions.Database` | `accounts/hooks.blood` |
| `accounts.AccountCleanup` (`accounts/hooks.blood`) | Drop deleted-account state from in-memory services; chains in provide order | `AiAccountCleanup` → `MediaAccountCleanup` → `AccountCleanup.Live` | `app/media_hooks.blood` + `web.Jobs.forget_owner`, `mediapages.forget_account_runs`, `setup.ModelStore.forget`, `aiworker.Worker.forget_models` |
| `groups.SettingsPage` (`groups/feature.blood`) | Render the Settings page with the group block and extras | `setup.SettingsPageHandler` | `setup/settings.blood` |
| `setup.EndpointModels` (`setup/service.blood`) | List models from a configured endpoint/provider and forget a removed endpoint's catalogue | `aiworker.EndpointModels.Live` | `aiworker/live.blood` |
| `setup.DevicesPanel` (`setup/service.blood`) | Settings → Devices data and pairing form | `syncapi.DevicesPanel` | `syncapi/devices.blood` |
| `search.SearchRuntime` (`search/runtime.blood`) | Search, sorting and folder/cuisine prototypes over `embed` + index store | `search.Library.Live` | `search/runtime.blood` |
| `photos.PhotoJobs` (`photos/jobs.blood`) | Start recipe thumbnail/moment jobs and advertise capabilities | `MediaPhotoJobs` | `app/media_hooks.blood` + `mediapages` |
| `recipes.RecipeHooks` (`recipes/hooks.blood`) | Recipe-page data seam: notes/filing/moments/thumbnail state and refresh; chat is built only by `chat.panel_for` | `MediaRecipeHooks` → `recipes.RecipeHooks.Library` | `mediapages/work.blood` wrapping `recipes/hooks.blood` |

## Other production seams (feature interfaces, not readiness-checked)

These are `shareable service` or `web.Feature` layers in the same chain that
have no `ready()` requirement and are checked by tests/parity instead:

- **Transport/session:** `web.Feature.End`, `site.Site`, `accounts.Accounts`,
  `accounts.CookieGate`, `web.Web.Exchange`, `web.Web.Worker`,
  `web.LiveTokens.Hub(handle)`, `web.Live.Hub(handle)`, `http.SseHub`, `server.Peer*`.
- **Jobs/runtime:** `web.Jobs.Memory`, `web.JobWork.End`,
  `model_updates.UpdateWork`, `drafts.DraftWork`, `chat.ChatWork`,
  `search.SearchWork`, `mediapages.MediaWork`, `http.WorkerLane.FromPool`,
  `http.Ticker.None`, `http.PipeLane.None`. Background jobs are short work on
  the job lanes, never sleeping: `prune_loop`, `sync_live_loop`,
  `model_updates_scheduler`, `search_backfill_scheduler` and the backup loop
  each run on their own dedicated thread; the backup loop sits outside the
  wiring with its own `Stop.Memory`.
- **AI/media adapters:** `aiworker.Worker.Live(aiworker.Timeouts {})`,
  `media.MediaEnv.Fixed`, `media.Workers.Live`, `MediaCleaner`, `MediaRanker`,
  `MediaDraftCreator`, `MediaVideoImport`, `MediaMomentMatcher`,
  `MediaRecipeRefresh`, `MediaPhotoJobs`, `LogObserver`.
- **Storage/settings:** `sql.Db` (opened in `main`), `pages.Pages.Pool(8)` +
  `pages.Pages.ErrorPage` (`TemplateCache` API; upstream `Sealed` cannot be
  shared across workers, so it seals the page template per request, never a
  `Renderer.new`), `base.Settings.Fixed`, `accounts.Passwords.Secure`,
  `secure.Crypto.Live`, `https.Https.StrictLive`, `proc.KeyedLimiters.Live`,
  `embed.Embeddings.Https`, `search.IndexStore.Library`,
  `search.IndexSlots.Memory`, `search.SearchBackground.Jobs`,
  `search.PrototypeCache.Live`, `syncstore.Library.Real`, `syncapi.Qr.Svg`,
  `syncapi.SyncRoutes`, `mediapages.RunStore.Memory`,
  `mediapages.MediaDebugEvents`, `mediapages.MediaRecipeHooks`.
- **Prune loop:** `PruneHooks.None` chained upward through `AccountsPrune`,
  `GroupsPrune` and `PruneDrafts`; `Stop.Memory` wakes the hourly loop.

## Rules for adding a hook

1. Put the `shareable service` and its failing/default layer in the package that
   owns the interface; give every layer an explicit `ready()` when `app.main`
   must refuse to start without it.
2. Add the service to `missing_hooks()` in its package and include that package's
   helper in `app.missing_hooks()`.
3. Wire the production layer once in `app/main.blood`; a wrapping layer declares
   `needs { TheHook, ... }` and delegates with `..` or calls through, so provide
   order from base to wrapper matters.
4. Tests provide recording/in-memory layers; production code must not ship a
   `Ready`/no-op substitute for a required hook.
