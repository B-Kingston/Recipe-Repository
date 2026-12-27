# Wiring hooks

`app/main.blood` builds the whole server in one `provide` chain. A **hook** is a
`shareable service` whose production layer is supplied by the package that owns
the data or side effect. Hooks are how the features stay independent of `app` and
of each other.

A required hook has **no default layer**, so a build that forgets to provide one
does not compile. Nothing is checked at start-up.

## Required hooks and their production layers

| Hook (`service` file) | Purpose | Production layer in `app/main.blood` | Implementing package |
|---|---|---|---|
| `accounts.GroupLeave` (`accounts/hooks.blood`) | Remove a deleted account's group membership/grants inside the delete transaction | `groups.GroupLeaveHook` | `groups/hooks.blood` |
| `accounts.GroupInfo` (`accounts/hooks.blood`) | List group members who borrow the account's AI logins (delete warning) | `groups.GroupInfoHook` | `groups/hooks.blood` |
| `accounts.OnboardingCheck` (`accounts/hooks.blood`) | Decide whether sign-in lands on `/onboarding` | `setup.OnboardingCheck.ApiKey` | `setup/onboarding.blood` |
| `accounts.DeviceSessions` (`accounts/hooks.blood`) | Revoke device tokens and pairing codes on password/account changes | `accounts.DeviceSessions.Database` | `accounts/hooks.blood` |
| `accounts.AccountCleanup` (`accounts/hooks.blood`) | Drop deleted-account state from in-memory services; chains in provide order | `AiAccountCleanup` → `MediaAccountCleanup` → `AccountCleanup.Live` | `app/media_hooks.blood` + `web.Jobs.forget_owner`, `mediapages.forget_owner`, `setup.ModelStore.forget` |
| `groups.SettingsPage` (`groups/feature.blood`) | Render the Settings page with the group block and extras | `setup.SettingsPageHandler` | `setup/settings.blood` |
| `setup.EndpointModels` (`setup/service.blood`) | List the models of a configured endpoint and check its key | `aiworker.EndpointModels.Live` | `aiworker/live.blood` |
| `setup.DevicesPanel` (`setup/service.blood`) | Settings → Devices data and pairing form | `syncapi.DevicesPanel` | `syncapi/devices.blood` |
| `home.Search`, `home.Sorter` (`home/search.blood`, `home/sorter.blood`) | Search, sorting and folder/cuisine prototypes over `embed` + index store | `search.Library.Live` | `search/runtime.blood` |
| `photos.PhotoJobs` (`photos/jobs.blood`) | Start recipe thumbnail/moment jobs and advertise capabilities | `MediaPhotoJobs` | `app/media_hooks.blood` + `mediapages` |
| `recipes.RecipeHooks` (`recipes/hooks.blood`) | Recipe-page data seam: notes/filing/moments/thumbnail state and refresh; chat is built only by `chat.load_panel` | `MediaRecipeHooks` → `recipes.RecipeHooks.Library` | `mediapages/work.blood` wrapping `recipes/hooks.blood` |

## Other production seams

The other `shareable service` and `web.Feature` layers in the same chain:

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
- **Storage/settings:** `sql.Db` (opened in `main`), `pages.Pages.Pool` +
  `pages.Pages.ErrorPage` (`Sealed` cannot be shared across workers, so each
  render worker builds its own `views.Renderer`), `base.Settings.Fixed`, `accounts.Passwords.Secure`,
  `secure.Crypto.Live`, `https.Https.StrictLive`,
  `embed.Embeddings.Https`, `search.IndexStore.Library`,
  `search.IndexSlots.Memory`, `search.SearchBackground.Jobs`,
  `search.PrototypeCache.Live`, `syncstore.Library.Real`, `syncapi.Qr.Svg`,
  `syncapi.SyncRoutes`, `mediapages.RunStore.Memory`,
  `mediapages.MediaDebugEvents`, `mediapages.MediaRecipeHooks`.
- **Prune loop:** `PruneHooks.None` chained upward through `AccountsPrune`,
  `GroupsPrune`, `SyncPrune` and `PruneDrafts`; `Stop.Memory` wakes the hourly loop.

## Rules for adding a hook

1. Put the `shareable service` in the package that owns the interface. Give it no
   `default` layer when the server cannot work without it.
2. Wire the production layer once in `app/main.blood`; a wrapping layer declares
   `needs { TheHook, ... }` and delegates with `..` or calls through, so provide
   order from base to wrapper matters.
3. Tests provide recording, empty or failing layers; `app/main.blood` must never
   wire one of those.
