# Translating Askama 0.14 templates to `html_template` (Go-style)

All 36 Askama templates in `templates/` are translated in `blood/pkg/views/`:

- `templates/*.html` — translated templates (one per Askama source file, plus
  the shared partials). `recipe_chat_fragment.html` is a standalone fragment
  answered to htmx and has its own sealed set and fixtures.
- `gen_templates.py` — regenerates `templates_gen.blood` constants from those
  files (`python3 pkg/views/gen_templates.py`). Run it after every template
  edit; `templates_gen.blood` is embedded in the binary.
- `types.blood` — shared view-model structs (`@derive(std.Json)`) used by
  several pages. Each page's root view structs live in the file named after
  the page (`recipe.blood`, `settings.blood`, `home.blood`, `draft.blood`,
  `version.blood`, ...), including page-only nested types. This keeps pages
  parallel-editable.
- `values.blood` — shared `<Struct>.to_value` conversions, `Value` helpers
  (`v_str`, `v_list`, `v_url_trusted`, `v_url_filtered`, `v_href_keep`), the
  exact Rust string/Unicode helpers (`total_time`, `first_dash_part`,
  `lower_full`) and derived fields. `to_value` is the single place to add
  computed fields; it consumes owned view strings (`move`) rather than
  cloning where the engine permits.
- `funcs.blood` — custom template funcs on every sealed set: `add`, `sub`,
  `mul`, `div`, `mod`, `lower`. Arithmetic wraps like Rust release
  (`wrapping_add/sub/mul`); `div`/`mod` return null on zero and guard
  `i64::MIN / -1`; `lower` uses full Unicode lowercase (`lower_full`, including
  U+0130 -> `i` + combining dot).
- `render.blood` — one `Renderer` per worker: seals one `Sealed` set per page
  at startup, owns one `RenderScratch`, sets `strict_vars: true` and explicit
  output/loop/call limits (64 MiB, 10 million loops, depth 64). API: typed
  view in, append bytes to a reusable `std.bytes.Bytes`, one `views.Error`
  failure type. Pooled callers should call `reset_output_buffer(out)` after
  the response is sent: it clears the buffer and replaces it when its capacity
  grew past 256 KiB, so one large page does not stay reserved per worker.
- `blood/parity/templates/run.sh` — one-command proof: builds the Rust Askama
  oracle (and coverage-instrumented build), renders all fixtures, runs the
  Blood exact-byte differential test and `views_tests`, and reports every
  blocked unsafe URL and template branch/loop coverage.

## Engine syntax and translation table

| Askama | `html_template` | Notes |
|---|---|---|
| `{{ x }}` | `{{$.x}}` or `{{.x}}` | Root `$` is the template call argument; inside a loop `.` is the element, `$` is still the template argument. Use `$` for all outer fields: `$.recipe.id`, `$.scale.query`. |
| `{% extends "base.html" %}` + `{% block content %}` | Page source: `{{template "base" .}}{{define "title"}}...{{end}}{{define "content"}}...{{end}}` | Base source is added as named template `"base"` with `{{block "title" .}}default{{end}}` for every block. One `Templates`/`Sealed` per page: page `define`s override base blocks for that page only. `block` defaults are registered when base is parsed; later page `define`s replace them. **Nothing may appear between `define`s**: Askama drops text outside blocks in a child page; Blood prints it after `</html>`. |
| `{% include "x.html" %}` | `{{template "x" ARG}}` | `ARG` defaults to `.` (root/full view). A partial receives **one** value and `$` inside it is that value. If the partial needs a sub-object use it as `ARG` (e.g. `{{template "recipe_notes" $.notes}}`, `{{template "step_moment" .moment}}`, `{{template "step_ingredients" .}}` where dot is the step). If it needs two locals (item + loop index), precompute a composite/field in `to_value` (steps carry `step_number`) or inline the partial. |
| `{% if cond %}` / `{% else if cond %}` / `{% else %}` / `{% endif %}` | `{{if (COND)}}` / `{{else if (COND)}}` / `{{else}}` / `{{end}}` | Conditions are prefix expressions; parentheses are required around nested calls. |
| `{% if let Some(x) = expr %}` | `{{if (ne PATH nil)}}` | Option values are `None -> nil`, `Some(v) -> v`; use `(eq PATH nil)` for None. The bound `x` is the same PATH path; no Go variable is needed (`open_folder` uses `$.open_folder`). |
| `!x` / `a && b` / `a \|\| b` | `(not X)` / `(and A B)` / `(or A B)` | `and`/`or` short-circuit and return the deciding argument like Go templates; in a condition use truthiness. |
| `a == b`, `a != b`, `a > b`, `a >= b`, `a < b`, `a <= b` | `(eq A B)`, `(ne A B)`, `(gt A B)`, `(ge A B)`, `(lt A B)`, `(le A B)` | Numbers and strings compare naturally; bool exports as `true`/`false`. **Comparing a `SafeUrl` fails silently**: `(ne $u "")` is true for an empty `SafeUrl`, `(eq $u "/a")` is false for `/a`, and `len` gives 0; `(not $u)` works. Keep fields compared with strings as `str`; use a separate URL field for href use. |
| `x.is_empty()` | `(not X)` | Empty string/list/map are falsey. For `Option<T>` use `(ne X nil)`, never bare truthiness (`Some(false)` is false). |
| `x.len()` | `(len X)` or `{{len X}}` | Works on strings (byte length), lists and maps; `{{len $.versions}}`. |
| `x.is_some()` / `match x when Some` | `(ne X nil)` | Option values are encoded `None -> null`, `Some(v) -> v` in `to_value`. Use `(eq X nil)` for `None`. `null` is not a keyword in this engine: write `nil`. |
| `x.unwrap()` | guarded `X` | Inside `{{if (ne X nil)}}`, output `{{X}}` directly; for a match binding use the bound path. `duration_seconds` is guarded the same way. |
| `{% match expr %}{% when Some with (v) %}...{% when None %}...{% endmatch %}` | `{{if (ne PATH nil)}}...{{else}}...{{end}}` | If `when None` is first, emit `{{if (eq PATH nil)}}` first and `{{else}}` for the Some arm. Subsequent `when` branches become `{{else}}`. Bind `v` as an alias for the translated path (`PATH`) while inside the Some arm; `_` binds nothing. **Whitespace quirk:** Askama swallows the whitespace between `{% match ... %}` and its first `{% when ... %}`; drop that text node when translating or output gains a newline. **Match arms:** text before the next `when` belongs to the arm above it. |
| `{% for x in xs %}` / `{% endfor %}` | `{{range XS}}` / `{{end}}` | Dot becomes each element; use `$.outer` for root. With an index use `{{range $i, $x := XS}}` (key is 0-based). Map iteration `{{range $k, $v := MAP}}`. |
| `loop.first` | `(eq $i 0)` | Use indexed range. |
| `loop.index` | `(add $i 1)` | `add` is registered (wrapping); or precompute. |
| `loop.index0` | `$i` | |
| `loop.last` | `(eq (add $i 1) (len XS))` | Needs indexed range and the translated iterable expression `XS`; for separators prefer emitting the separator before each item after the first: `{{range $i, $w := .words}}{{if $i}} {{end}}{{...}}{{end}}` (avoids `len` and works for any iterable). |
| `{% let x = expr %}` | `{{$x := EXPR}}` | Same template only; Go template calls cannot see caller variables. If an include needs the local (draft/version `step_number = loop.index`), precompute a view field. Unused generated variables can be dropped. |
| `x.field` | `.field` inside loop/bound value, `$.x.field` for root | Field names are exact and case-sensitive; all keys in `to_value` use the Askama field names (`snake_case`). |
| `x + y`, `-`, `*`, `/`, `%` | `(add X Y)`, `(sub X Y)`, `(mul X Y)`, `(div X Y)`, `(mod X Y)` | No infix arithmetic in the engine. `{{ step.block.position + 1 }}` -> `{{(add .block.position 1)}}` (or precompute; recipe's `step_number` is `block.position + 1` wrapping, draft/version use loop index). Arithmetic funcs wrap like Rust release and never trap. |
| `xs[i]` | `(index XS I)` | E.g. `{% match step_moments[loop.index0] %}` -> `{{if (ne (index $.step_moments $i) nil)}}...{{template "step_moment" (index $.step_moments $i)}}...{{end}}`. |
| `{{ x\|lower }}` | `{{(lower X)}}` | `lower` is registered with full Unicode lowercase. No other Askama filter is built in. `join` is not registered: precompute the joined string in `to_value` (e.g. `sharing_text`) or add a custom func. |
| `{{ x\|safe }}` | No filter | Never bypass escaping with a filter. If a fragment is built by our code and must be raw HTML, put it in a `SafeHtml` value (e.g. a computed field) in `to_value`; ordinary data stays `Value.str`. Same for `SafeAttr/SafeCss/SafeJs/SafeUrl/SafeSrcset`. |

### Strict mode and types

- `strict_vars: true` only checks branches that actually run. A misspelt field
  in an untaken branch renders without error, so **every branch needs a
  fixture** (the parity proof asserts all branches/loops are reached).
- Wrong types pass silently in several places: `(add "x" 1)` gives `1`,
  ranging over a string produces nothing, and `(index xs 99)` gives an empty
  string. Never rely on strict mode for type errors; keep fixtures/unit tests
  covering each field.
- `Value.str` data is always escaped; never use `SafeHtml` for user data (chat
  and note text in particular are asserted to stay `Value.str`).

### Method calls and computed fields

The engine has no method dispatch. Translate `obj.method()` to a computed field
added by `to_value` (fixtures keep only the Rust fields; `to_value` computes
the rest):

| Rust template call | Field | Where computed |
|---|---|---|
| `read_only()` | `.read_only` | `RecipeView.to_value` |
| `plate_text()`, `plate_text_scale()`, `rim_title()`, `rim_facts()` | `.plate_text`, `.plate_text_scale`, `.rim_title`, `.rim_facts` | `RecipeView.to_value` |
| `scale.links()` | `.scale.links` (list of `{serves, active, as_written}`) | `Scale.to_value` |
| `scale.is_scaled()`, `scale.page_query()` | `.scale.is_scaled`, `.scale.page_query` | `Scale.to_value` |
| `filing.summary()` | `.filing.summary` | `Filing.to_value` |
| `group.in_group()`, `group.shows_grant_form()` | `.group.in_group`, `.group.shows_grant_form` | `GroupPanel.to_value` |
| `recipe.packed()`, `phone_hidden()`, `serves()`, `total_time()` | `.packed`, `.phone_hidden`, `.serves`, `.total_time` | `LibraryCard.to_value` |
| `stack.layers()` | `.layers` | `Stack.to_value` |
| `version.is_newest()` | `.is_newest` | `VersionView.to_value` |
| `sharing.join(", ")` | `.sharing_text` | `AccountDeleteView.to_value` |
| `run.id.split("-").next().unwrap_or("")` | `.short_id` | `MediaDebugRunRow.to_value` |
| `run_id.split("-").next().unwrap_or("")` | `.short_run_id` | `MediaDebugRunView.to_value` |
| step number for `step_ingredients` | `.step_number` | `ViewStep` (`block.position + 1`), draft/version step views (1-based loop index) |

String/Unicode gotchas in `values.blood`/`recipe.blood`: Blood
`std.text.trim` and `std.text.split_whitespace` are ASCII-only (documented in
std), while Rust `str::trim`/`split_whitespace` use Unicode whitespace;
`rust_trim` and the manual scalar loop in `plate_name_scale` match Rust.
Blood `std.text.upper`/`lower` are simple mappings; `upper_full` adds the 102
Unicode multi-scalar uppercase expansions (e.g. `ß -> SS`) and `lower_full`
adds U+0130 -> `i` + combining dot, matching Rust `to_uppercase`/
`to_lowercase`. `plate_initial` can differ only for code points Blood's newer
Unicode tables accept as alphanumeric that Rust 1.88 refuses (logged in
`/tmp/opencode/blood-bugs/s5-templates.md`).

## URLs, attributes and escaping

- Prefer quoted attributes (`href="..."`, `value="..."`). Unquoted values have
  the engine's empty-string sentinel and entity-encode spaces/`=`; Askama
  does not.
- The upstream engine filters URL schemes and normalises URLs placed in a
  query/path fragment; its `SafeUrl` bypasses only the scheme filter at the
  start of a URL attribute. Our templates build every dynamic address as one
  trusted value with the `link` helper (registered in `funcs.blood`) or with
  whole-URL fields, and never leave a `SafeUrl` in a query/path fragment:
  - `to_value` has `v_url_trusted` (validated app IDs/server-built whole URLs),
    `v_url_filtered` (if `html_template.is_safe_url` then raw `SafeUrl`, else
    `#ZbloodZ`), and `v_href_keep` (same filter when the raw string is also
    displayed; clones only that safe string case).
  - Use `{{link "/prefix/" $.field "/suffix"}}` for app-built path/query
    addresses. `link` concatenates its arguments and returns a `Value.Url`,
    so the whole attribute is at the URL start: the engine HTML-escapes quotes
    and `&` but does not re-normalise or query-encode it. `link` must only be
    called with fixed paths and trusted IDs/fragments.
  - `v_url_filtered`/`v_href_keep` wrap whole-URL fields (`Cell.href`,
    `ChartDetail.previous_href/next_href`, `MomentView.stills`,
    `DebugUrlView.source_url_href`, `draft_url`, `retry_url`, evidence image
    URLs, OAuth URLs). A field used as both link target and visible text
    (`Source.url`, `ChatPanel.back`, `DebugUrlView.source_url`) keeps the raw
    `str` and adds a computed `url_href`/`back_href` field.
  - Do not wrap fields compared with strings (`member.id == group.user_id`,
    `cleaner_provider == endpoint.id`) as `SafeUrl`; for endpoint URLs add a
    separate `id_url` field and use it only in `action` paths.
- Avoid dynamic `srcset` (the engine percent-encodes commas, collapsing
    candidates); use a prebuilt `SafeSrcset` or keep the list static.
- Text/quoted-attribute escaping uses the upstream engine's named entities
  (`&amp; &lt; &gt; &quot; &#39;`) and U+FFFD for NUL; Askama emits decimal
  entities (`&#38; ...`) and raw NUL. Browsers treat them the same, so the
  comparison harness and tests normalise entity spellings/NUL. All other byte
  differences in the proof are unsafe URL attributes blocked to `#ZbloodZ`,
  listed one by one by `compare.py`. HTML comments are stripped by the engine;
  avoid literal `<!-- ... -->` in translated templates. Unclosed HTML comments
  are accepted silently by the engine (audit finding).

## Whitespace and file details

- Askama removes all `{# ... #}` comments without removing surrounding
  whitespace; the engine uses `{{/* ... */}}` (or remove them). We strip Askama
  comments when translating, preserving surrounding whitespace.
- Askama's parser drops one trailing newline at the end of each template file
  (verified against Askama 0.14 output). Our translated files therefore have
  exactly one final newline removed; `gen_templates.py` embeds them verbatim.
- No template uses `{%-`/`-%}`; if a later one does, map left/right trimming to
  Go `{{-` / `-}}` (the engine requires whitespace after `{{-` and before `-}}`)
  and remove the same whitespace from the literal text.
- Include expansion: because includes cannot share locals in Go templates,
  choose the argument and partial body deliberately; `recipe_chat.html`,
  `recipe_sources.html` get the full view, while `step_moment`,
  `step_ingredients`, `ingredient_row`, `recipe_notes`, and
  `recipe_chat_change` get their sub-object. `step_ingredients` reads
  `.ingredients` and `.step_number` from the step element.
- Escaping `$` in Blood source: embedded templates use raw strings
  (`r##"..."##`), where `$` is literal. In ordinary Blood strings write `$$`
  for a literal `$` in a template.

## Overflow and arithmetic rule

- Never use trapping `+ - * / %` on template-derived or user-derived numbers.
  Rust release wraps; use `wrapping_add/sub/mul`, guard division by zero and
  `i64::MIN / -1` (`funcs.blood`), and clamp/saturate lengths as the Rust
  method does (`saturating_sub`, explicit guard before subtract). `total_time`
  uses `wrapping_add`; extreme recipe/settings fixtures assert byte equality
  with Askama's release output and no traps.
- Page limits are 64 MiB output, 10 million loop iterations and depth 64; these
  exceed the meaningful worst cases of the Rust app while still bounding a
  hostile template/data pair.

## Adding a translated page

1. Translate into `pkg/views/templates/<name>.html`, run `gen_templates.py`.
2. Add the page root view struct and nested page-only types in
   `pkg/views/<page>.blood` (shared support types stay in `types.blood`), with
   a consuming `to_value` that computes derived fields; add helpers to
   `values.blood` if shared.
3. Add `seal_<name>()` in `render.blood`: new `Templates`, `add_funcs`, add
   `base`, `brand_mark`, any includes, then `"main"` page source; `.seal()?`.
   Add a `Renderer.render_<name>` method using the shared scratch/options.
4. Add JSON fixtures and Askama expected output under
   `blood/parity/templates/` (hostile fixtures plus every branch/loop case);
   run `blood/parity/templates/run.sh` and re-check `tools/gate`.
