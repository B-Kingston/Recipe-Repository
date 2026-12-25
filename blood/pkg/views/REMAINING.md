# Template translation status

All 36 Askama templates in `templates/` are translated:

- Pilot pages and shared partials: `base`, `recipe`, `settings`, `brand_mark`,
  `version_tabs`, `recipe_sources`, `recipe_chat`, `recipe_chat_change`,
  `step_ingredients`, `step_moment`, `recipe_notes`.
- Remaining pages and fragments: `ingredient_row`, `account_delete`,
  `account_new`, `add_recipe`, `claude_authorise`, `codex_authorise`, `delete`,
  `display`, `draft`, `draft_expired`, `email`, `error`, `home`, `invite`,
  `library_data`, `login`, `media_debug`, `media_debug_run`,
  `media_import_run`, `onboarding`, `password_reset`, `recipe_chat_fragment`,
  `recovery`, `setup`, `version`.

Each page's root view types live in `pkg/views/<page>.blood`; shared support
types/conversions are in `types.blood`/`values.blood`. The proof harness is in
`blood/parity/templates/` (`run.sh`, Askama oracle source, fixtures,
`compare.py`, `cover.py`). The proof currently covers:

- all 26 root pages/fragments compared with Askama after entity-spelling/NUL
  normalisation (1,202 identical; 55 fixtures differing only at 78 explicitly
  listed blocked unsafe-URL attributes);
- every if/else-if/else and match arm (1,052 branch arms) and every loop site
  (69 loops) with none/one/many fixtures where reachable (36 guarded/derived
  cases are listed as unreachable);
- >=20 hostile-text fixtures per page (recipe/settings carry 32+; every page
  has at least 24 hostile fixtures plus branch variants);
- computed-field unit tests in `views_tests.blood` against the Rust logic
  (plate initial/scale, rim title/facts, totals/counts, joins, split ids,
  scale links, filing summary, newest version, step numbers, group flags,
  URL filtering and text-vs-Safe escaping) and extreme arithmetic tests.

## Remaining engine limits (not needed by translated pages)

1. **Include with multiple locals.** Go template calls take one argument; the
   steps carry a precomputed `step_number` field and `step_ingredients` takes
   the step. No engine change needed for the current templates.
2. **Dynamic `srcset`** cannot preserve Askama's candidate list because the
   engine percent-encodes commas; use a precomputed `SafeSrcset` or keep the
   list static.
3. **HTML comments** are stripped by the engine and an unclosed comment is
   silently accepted; avoid literal `<!-- -->` in translated templates (or
   patch the engine to reject unclosed comments).
4. **Over-blocking / Unicode table differences** are logged in
   `/tmp/opencode/blood-bugs/s5-templates.md` (SafeUrl `is_safe_url` treats
   `javascript&colon;...` as unsafe; Blood's Unicode alphanumeric tables are
   newer than Rust 1.88 for `plate_initial`).
