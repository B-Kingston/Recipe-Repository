# Recipe page hooks (`recipes.RecipeHooks`)

The seam between the recipe page (features 20/21) and the features that own its
data. Signatures are in `hooks.blood`.

| Layer | `ready()` | Purpose |
|---|---|---|
| `RecipeHooks.Unavailable` (default) | `false` | Every method fails. |
| `RecipeHooks.Library` | `true` | Backed by `pkg/library`, `home.Search` and `base.Settings`. |
| `RecipeHooks.None` | `false` | Empty answers, tests only. |

`app.main` exits before serving when `ready()` is false.

`Library` answers `moments_pending` and `thumbnail_pending` with `false` and does
nothing in `refresh_moments`; `mediapages.MediaRecipeHooks` wraps it with the
real job state and refresh.
