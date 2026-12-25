# Recipe page hooks (`recipes.RecipeHooks`)

`RecipeHooks` is the seam between the recipe page (features 20/21) and the
features that own their data. It is a `shareable service` in
`blood/pkg/recipes/hooks.blood`.

## Layers and start-up

| Layer | `ready()` | Purpose |
|---|---|---|
| `RecipeHooks.Unavailable` (default) | `false` | Every method fails with `Internal("RecipeHooks is not provided")`. |
| `RecipeHooks.Library` (wired in `app/main.blood`) | `true` | Real provider backed by `pkg/library`, `home.Search` and `base.Settings`. |
| `RecipeHooks.None` | `false` | Empty answers, tests only. |

`app.main` calls `recipes.RecipeHooks.ready()` after wiring the chain and exits
with status 1 (`recipe hooks are not provided`) before serving when it is false,
so leaving the default `Unavailable` or the test `None` layer in the app fails
start-up. Later packages add a wrapping layer
(`pub layer RecipeHooks.WithX: RecipeHooks needs { RecipeHooks, ... }`) that
delegates or overrides only the hooks it owns; the base provider stays
`RecipeHooks.Library`.

## The 10 hooks

Signatures are the exact service methods. `db_error` maps `sql.Error.NotFound`
to 404 and other SQL errors to `Internal`. SQL stays in `pkg/library`.

| Hook | Signature | Implementation now (`RecipeHooks.Library`) | Rust spec / SQL behind it | Open? |
|---|---|---|---|---|
| `notes` | `fn notes(user_id: str, recipe_id: str) -> Vec<library.RecipeNote> fails { web.Error }` | `library.recipe_notes(user_id, recipe_id)` | `src/recipes.rs:recipe_notes`; `SELECT id,version,body,photo_jpeg IS NOT NULL AS has_photo,chat_message_id,created_at FROM recipe_notes WHERE user_id=? AND recipe_id=? ORDER BY created_at DESC, rowid DESC` | done |
| `filing` | `fn filing(user_id: str, recipe_id: str) -> Option<views.Filing> fails { web.Error }` | `Option.Some(home.filing(user_id, recipe_id))` | `src/folders.rs:filing`, `| folding.rs repository_pin + folder/cuisine prototype classification; pin query `SELECT id,folder,cuisine FROM recipes WHERE user_id=? AND id=?`; automatic labels need `home.Search.prototypes()` | automatic labels open until search/prototypes layer replaces `home.Search.None` |
| `in_group` | `fn in_group(user_id: str) -> bool fails { web.Error }` | `library.in_group(user_id)` | `src/groups.rs:group_of`; `SELECT COUNT(*) FROM group_members WHERE user_id=?` (equivalent to `SELECT group_id FROM group_members WHERE user_id=?` being present) | done |
| `embedder_configured` | `fn embedder_configured() -> bool fails { web.Error }` | `base.Settings.config().embedding_url is .Some(_)` | `src/main.rs` `state.embedder.is_some()`, built from non-blank `EMBEDDING_URL` (`app.embedding_url_of`) | done |
| `moment_pool_present` | `fn moment_pool_present(recipe_id: str) -> bool fails { web.Error }` | `library.recipe_has_moment_pool(recipe_id)` | `src/moments.rs:recipe_has_moment_pool`; `SELECT EXISTS(SELECT 1 FROM recipe_moment_vectors WHERE recipe_id=?)` | done |
| `step_moments` | `fn step_moments(recipe_id: str) -> Vec<StepMomentEntry> fails { web.Error }` | `library.recipe_step_moments(recipe_id)` converted from `Map<str, StepMoment>` and sorted by `step_index` | `src/moments.rs:recipe_step_moments`; `SELECT m.step_id,b.position,m.seconds,m.source FROM recipe_step_moments m JOIN recipe_blocks b ON b.id=m.step_id WHERE b.recipe_id=?`; invalid kind/negative values skipped | done |
| `still_seconds` | `fn still_seconds(recipe_id: str) -> Vec<u64> fails { web.Error }` | `library.recipe_still_seconds(recipe_id)` | `src/moments.rs:recipe_still_seconds`; `SELECT seconds FROM recipe_moment_stills WHERE recipe_id=? ORDER BY seconds` | done |
| `moments_pending` | `fn moments_pending(recipe_id: str) -> bool fails { web.Error }` | returns `false` | Rust `state.moment_jobs` set (`src/recipes.rs:recipe_page`); Blood media layer owns the job key `moments/{recipe_id}` and should wrap this hook with `web.Jobs.busy("moments/$recipe_id")` (see `pkg/mediapages/handlers.blood:start_moment_capture`) | open (media E2) |
| `thumbnail_pending` | `fn thumbnail_pending(recipe_id: str) -> bool fails { web.Error }` | returns `false` | Rust `state.thumbnail_jobs` set; Blood media/photos layer starts the job with key `thumbnails/{recipe_id}` (`web.Jobs.busy("thumbnails/$recipe_id")`) | open (media E2/photos) |
| `refresh_moments` | `fn refresh_moments(user_id: str, recipe_id: str) -> () fails { web.Error }` | no-op | Rust `moments::spawn_recipe_refresh` -> `refresh_recipe` -> `match_recipe`: when embedder configured and `step_moments_enabled(user_id)`, read `library.recipe_moment_vectors`, `library.recipe_step_texts`, match with `media.moments` pure algorithm (requires embedder calls), then `library.replace_recipe_step_moments`; skipped when vectors empty | open (media E2 wrapping layer, runs in background) |

## What wraps next

- **E2 media** owns `moments_pending`, `thumbnail_pending` and
  `refresh_moments`. Its layer should need `RecipeHooks` and `web.Jobs`, delegate
  everything else, check `web.Jobs.busy("moments/$recipe_id")` /
  `web.Jobs.busy("thumbnails/$recipe_id")`, and spawn the background refresh on
  block/restore edits.
- **Search/folders** (`home.Search` real layer) supplies the prototypes that
  fill `views.FilingChoice.automatic`; `home.filing` is already called by the
  base layer so no hook override is needed once prototypes exist.
- **D2 chat** renders the drawer through `chat.panel_for`; `recipes` depends on
  `chat` rather than keeping a second chat panel loader.
