# Recipe Repository for Android: design spec
Read this before writing a screen. The server in the repository root defines
behaviour and wording; this file defines how it looks and fits together on
Android. The kit is `ui/components`; the theme is `ui/theme`.
## 1. Visual language
### Ground, surfaces, colour
Enamelware is a speckled camp-enamel ground with white trays, cobalt rims, and
enamel-red accents. Material 3 Expressive supplies components and motion.

- Light: `background` is the pale enamel ground (`#E6EAEF`), `surface` a white
  enamel tray (`#FCFDFC`); `surfaceContainerLow` (step cards), `surfaceContainer`
  (inset panels), `surfaceContainerHigh` (menus) are the shallow dishes.
- Dark: blue-black (`#11151C`) ground and surfaces, cobalt-tinted containers. Do
  not invent a second dark palette.
- Cards are flat white trays: 26 dp corners, 1 dp `outlineVariant` rim, no
  elevation. Sheets and dialogs use `surfaceContainerLow` and large shapes.
- `Modifier.speckleBackground()` is the enamel fleck ground: the web's two
  coprime speckle tiles (`static/speckle*.svg`, fleck for fleck), dimmed to half
  strength in light and 30 % in dark. Never put it on a card or a scroll row.
- Edge-to-edge. Content padding: 16 dp compact, 24 dp medium, centred at a
  maximum 1160 dp on expanded screens.

| Role | Use |
|---|---|
| `primary` / `primaryContainer` | cobalt: actions, plate rim, quantities, facts, section accents |
| `onPrimary` | text and icons on cobalt |
| `secondary` / `secondaryContainer` | steel: cuisine tags, quiet chips, secondary controls |
| `tertiary` | enamel red: a deliberate accent, never a second primary |
| `error` / `errorContainer` | destructive actions and failures (same red family) |
| `surface` / `onSurface` | recipe paper and primary text |
| `surfaceContainer*` | trays and dishes, never a whole screen |
| `outline` / `outlineVariant` | card rims and dividers |

The Enamelware schemes are the default. Wallpaper dynamic colour (Android 12+) is
off unless the cook turns it on in Settings → Display, which passes
`RecipeTheme(dynamicColor = true)`. The plate chip (`PlateChip`) and speckle stay
fixed. Screens never read the setting themselves.
### The plate
`PlateGlyph` is the brand mark: a cobalt rim, pale radial well, one dark chip
knocked out of the lower-left rim, and the dish's `plateName` (or the title's
first letter) in Bricolage ExtraBold. It ports `plate_text`/`plate_name_scale`:

- hero: 220 dp wide (170 dp on a phone), rim 11.7% of the diameter;
- library card: 64 dp;
- a dish photo covers the well, cropped to the circle;
- a plate name is one or two words and at most 16 characters; its longest word
  is scaled to about the well. The lettering is fixed to the illustration and
  ignores the user's font scale; the title beside it carries dynamic type.

Curved rim lettering is not reproduced. The title, description, and facts sit
beside or under the plate as normal text and `FactRow` chips: curved text is
unreadable at phone sizes and does not scale.
### Type
Bricolage Grotesque carries display, headline, title, and plate text; Geist
carries body and labels. Display for a recipe title, headline for a screen
title, title for sections and card titles, body for everything read while
cooking, label for buttons, chips, eyebrows, and timers. An eyebrow is
`labelLarge` in `primary` above a `titleLarge` heading. Keep the server's words
("Ready in", "Add", "Serves", "Try again"), not synonyms.
### Shape and motion
`RecipeShapes`: 8/12/18/26/36 dp. Plates, dish thumbnails, and timer chips
are `plateShape()` (MaterialShapes.Circle); the empty-state medallion is
`ticketShape()` (MaterialShapes.Cookie4Sided), the softened serrated ticket.
Bottom sheets use `extraLarge` top corners. Do not mix in arbitrary radii.

Use `MotionScheme.expressive()` (already in `RecipeTheme`); springs, not tweens,
for size and position. `fastSpatialSpec` for press/selection feedback,
`defaultSpatialSpec` for arrivals.

- Library card → recipe hero: share the plate/photo element with key
  `"recipe-plate-<id>"` on `RecipeCard.thumbnailModifier` and
  `RecipeHero.plateModifier`; the card may also share bounds with the hero.
  Screens wrap the destination in `SharedTransitionLayout`.
- Predictive back: sheets, dialogs, and the expanded detail pane animate back
  with the system gesture; on expanded widths, back clears the detail pane.
- Content states cross-fade with the expressive spatial spec. Only
  `LoadingState`'s `LoadingIndicator` may loop forever.
- Respect `LocalMotionDurationScale`; use no animation when it is zero.
## 2. Navigation and adaptive layout
- **Compact (<600 dp)**: one pane. Library is the root; Library, Add, and
  Settings are tabs in the floating nav pill. Recipe, Edit, Versions, Notes,
  Chat, Draft, and Import are full routes pushed on top.
- **Medium (600–839 dp)**: one pane, wider margins; library cards in two columns;
  recipe content capped at 720 dp and centred.
- **Expanded (≥840 dp)**: list-detail. Library list (360–420 dp) beside the
  selected recipe; selecting a card updates the detail pane without a route
  push. Edit, Versions, and Notes open in the detail pane.
- **Large (≥1200 dp)**: recipe chat is a side pane; below that it is a modal
  bottom sheet. Add and Settings stay full routes.
- The nav pill (`NavPill`, wired in `ui/nav/TabPill.kt`) floats centred above the
  navigation bar on Library, Add, and Settings and slides away on deeper screens.
  It is frosted glass: on Android 12+ the content under it is blurred and
  saturated through a `RenderEffect`, under a translucent tint, a top sheen, and
  a white hairline rim; earlier versions get a denser tint. The selected tab sits
  on a cobalt indicator whose edges spring to the new tab (fast spatial spec
  leading, default trailing); a press squeezes the tab. Tabs pop to the library
  and save/restore their stacks, so Back from Add or Settings returns there.
  Tab screens let content scroll under the pill and pad their end with
  `navPillContentBottom()`. Back is predictive everywhere; shared text opens Add
  prefilled.
## 3. The kit
Every composable is stateless and previewed in light and dark. Screens own state
and effects; previews use real domain types.

| Composable | Use |
|---|---|
| `PlateGlyph(title, modifier, plateName, photo, size, onClick, contentDescription)` | dish plate/photo, everywhere; optional tap target |
| `RecipeCard(title, onClick, modifier, photo, plateName, totalTime, cuisine, thumbnailModifier)` | one library ticket |
| `RecipeHero(title, description, modifier, plateName, photo, servings, prepMinutes, cookMinutes, plateModifier, onPlateClick)` | recipe opening; tapping the plate opens the dish-photo prompt |
| `SectionHeader(title, modifier, eyebrow, action)` | Ingredients, Method, Settings groups |
| `ServingsSelector(choices, onSelect, modifier)` | connected `ButtonGroup` of `ServesLink`s |
| `IngredientRow(text, quantity, modifier, unit, optional, onClick)` | ingredient line; pass scaled amount |
| `StepCard(number, text, modifier, ingredients, timerSeconds, onClick)` | numbered method step |
| `TimerChip(seconds, modifier)` | server-format `m:ss timer` |
| `SourceChips(sources, onOpen, modifier)` | web sources; open a Custom Tab |
| `EmptyState(title, message, modifier, action)` | no recipes, no matches, empty folder |
| `ErrorState(message, onRetry, modifier)` | failed request, server message, retry |
| `LoadingState(modifier, label)` | indeterminate work |
| `ConfirmDialog(title, message, confirmLabel, onConfirm, onDismissRequest, modifier, dismissLabel, destructive)` | every destructive confirmation |
| `NavPill(items, selectedIndex, onSelect, modifier, backdrop)` | Library / Add / Settings tabs over `Modifier.glassSource` |
| `Modifier.speckleBackground(enabled, color)` | enamel ground |
| `AppTopBar(title, modifier, subtitle, scrollBehavior, navigationIcon, actions)` | large flexible screen bar |
## 4. Screens
Every screen puts loading, empty, and error states in its content area; errors
use `ErrorState` with the mapped `AppError.userMessage()` text. Keep the
server's wording, including "… more" only where content is actually clipped.
### Library
Find or add a recipe. Compact: `AppTopBar("Recipes")`, live search, a
`ButtonGroup` for A–Z / Folders / Cuisines, then `RecipeCard`s (one column;
two from 600 dp); Add and Settings are in the nav pill.
Expanded: the list is the left pane of list-detail, selected recipe right.
A–Z sections by `fileLetter`; Folders and Cuisines group cards under
`SectionHeader`s (pinned only; no embeddings). Search matches title,
description, ingredients, and method with the server's keyword ranking and shows "Results for
“…”" with a clear action. Empty states: "No recipes yet." with Add, "No dishes
match." with the query, "Nothing in this folder." Cards keep the added-date
stamp; the server ticket's ingredient preview moves into the detail pane. No group view.
### Recipe
Cook from the recipe. Compact: `AppTopBar` with back, `RecipeHero` with the
facts and the `ServingsSelector` inline in place of a separate Serves pill,
then "Start cooking" (primary) and "Ask" (secondary), with `ViewToggle` and a
quiet sources count menu below, overflow Edit/Delete. Body: Ingredients
(`IngredientRow` list in a `surfaceContainer` dish) and Method (`StepCard`s).
Tapping the hero plate opens the "Add dish photo"/"Change dish photo" sheet offering
"Upload image" and "Take photo". Below: Notes preview + "All notes", Dish photo
manage (upload/remove; candidate frames after an import), and folder/cuisine filing.
Chat is a bottom sheet.
Expanded: hero and facts across the top; two-column body with a 360 dp
ingredient column; chat side pane at ≥1200 dp.

"Flow chart" is the second view in a `ButtonGroup` beside the card: a scrollable
grid of ingredient rows and step cells built from `ChartRecipe`; a selected cell
focuses the step detail with `TimerChip`, "Add:" ingredients, Back/Next/Exit.
Steps without chart data fall back to the card. Moments are not ported. No group
share/copy pills, e-ink, print, or curved plate rim.
### Edit recipe
Change details and blocks without AI. One column capped at 720 dp. Details:
title, plate name (one or two words, max 16 characters), description, servings,
prep and cook minutes, with save/cancel and the server's limits. Ingredients:
`IngredientRow` with edit, move up/down, delete; an "Add ingredient" panel
(name, quantity, unit, optional). Method: `StepCard` with edit, move up/down,
delete; an "Add step" panel with step text and "Ingredients used (one exact
amount per line)". Dish photo: upload/replace/remove. Every delete uses
`ConfirmDialog`. Saving returns to the recipe; a block edit invalidates the chart.
### Versions
See and restore history. A horizontally scrolling row of version tabs (Current,
v1…vn with labels) above the snapshot. Show recorded date, servings/prep/cook,
ingredients, method, and the version's notes. The newest version cannot be
deleted. "Make this the current recipe" is primary and asks first; "Delete
version" is destructive and only for older versions. Restoring keeps the
replaced recipe in history.
### Notes
Remember how it went. Notes newest first, each with date, "about" the whole
recipe or a version, an optional photo (tap opens the still viewer), and a
"From the chat" tag. Edit (body + about) and delete in place; delete asks and
mentions the photo. "Add note" opens an inline/sheet form with a 4000 character
body, optional photo picker, and about picker. On a version page the note is
fixed to that version and the picker is hidden. Empty: "No notes yet."
### Chat
Ask about the recipe and accept AI edits. Compact: modal bottom sheet
(extraLarge top corners, drag handle) opened by "Ask"; the recipe stays visible
above it. Expanded ≥1200 dp: side pane beside the recipe, at most 420 dp wide.
Questions right in `primary` bubbles, answers left on surface, "Thinking…"
pending, failed answers in `errorContainer` with a Settings link when needed.
Sources under an answer are `SourceChips`. "Keep as note" turns an answer into a
note and shows "Kept in notes". A proposal shows the diff: details before →
after; ingredients and steps with `+`/`−` markers and coloured insert/delete
spans (never colour alone). Accept (primary) applies it and adds a "Recipe
changed here" divider; Deny/Dismiss discards; a stale proposal explains the
recipe changed and can only be dismissed. "Clear conversation" asks first. The
ask field is disabled while a reply is pending; the polling footer uses
`LoadingState`.
### Add recipe
One card starts research. A centred card (max 780 dp) on the enamel ground:
eyebrow "Cookbook / Add recipe", title "What are we cooking?", guidance deck,
then a large ruled field (4000 characters) with the prompt, or shared text
prefilled. Detected links become chips above the actions ("a reel", "a page");
remove one before generating. "Video options" discloses Caption / Speech /
On-screen text (at least one; caption is quickest, speech slowest) and warns
that private or region-blocked posts may not download. Without a cleaner
provider, show the server's error with a Settings link. Actions: Cancel (quiet)
and "Research & generate" (primary); the button becomes "Import recipe" when a
social link is the prompt, starting the video import. Empty prompt disables the
action.
### Draft review
Review before saving. Header: eyebrow "Draft for review · not saved yet", title,
description, facts, sources. Candidate frames (if any) are circular plate
thumbnails with timestamps; choose one, then Save recipe. Save applies in one
transaction and creates a new recipe; Discard asks first. Body: ingredients,
steps, and step ingredient chips. The evidence panel (collapsible) holds the
original post link, cleaned recipe-only text, raw caption/transcript/OCR with
warnings; label raw inputs "cleaner input only". "Alter this draft" at the foot
takes a prompt (4000) and replaces the draft for review. Expired drafts show the
server's message and a way back to Add.
### Import run
Show a video import while it runs and let the cook retry or review. Header:
"Importing the recipe" / "Your recipe is ready" / "Import stopped", with the
source URL. A three-segment progress track (Watch the video, Pick out the recipe,
Write the draft): solid cobalt for done, pale cobalt for active; show the status
text. Below, "What the video gave" for caption, speech, and on-screen text
(found/skipped/waiting). Failure: the server's message, Try again (primary),
Open Settings when it is a settings error, Import another video. Success:
Review recipe (primary). Technical details expands to the raw stages (caption,
audio, OCR captures with frames and raw engine text, cleaner output, draft) and
warnings. Progress survives leaving; return through the active run banner.
### Settings
Configure AI and preferences. One scrolling column (max 720 dp) of cards with
`SectionHeader`s and a status chip per card: connected with a check on
`secondaryContainer`, missing with an explanation on `errorContainer`.
- AI provider: radio rows for Codex (ChatGPT), Claude (Pro/Max), and each added
  API endpoint; model picker, reasoning effort, connect/reconnect/test/remove.
  API keys are masked, never shown.
- Video cleaner: provider (same as AI or chosen) and model.
- Web search: provider key, masked, replace/remove. Units: Metric / Imperial / As written.
- Recipe chat: on/off. Video import pack: the card below.
- Display: dynamic colour switch (Android 12+), light/dark/system. About: everything is stored and processed on this device.
Account, groups, invites, recovery email, and the media debugger are not ported.
Settings saves confirm in place with a notice, as on the server.
### Video import pack card
Opt in to the on-device video tools. A distinct card under Settings → Video
import: explain that the pack downloads the Python/yt-dlp runtime, ONNX Runtime
and sherpa-onnx, the chosen STT model, and Silero VAD; without it everything
except video import works. Show installed state and size, the STT model choice
(Moonshine base int8 default, Whisper small int8, Parakeet TDT 0.6B v3 int8), a
Wi-Fi-only switch, Download/Update, and Delete pack with confirmation. While
downloading show determinate progress (`LinearProgressIndicator`) and the current
artifact; failure shows the server's message and Retry. A video link entered
without the pack offers this card instead of starting an import.
## 5. Accessibility
- Every interactive element is at least 48×48 dp; never shrink a Material
  control below its minimum touch target.
- TalkBack: plates hide decorative lettering and announce "Dish photo" only;
  icon buttons need descriptions ("Back", "Settings", "More actions"); the plate
  name and title are the accessible name; timers read the text.
- Dynamic type: body and labels use `sp`; the plate's lettering is the only
  non-scaling text and it is decorative. Cards and rows grow instead of
  clipping; long titles wrap to two lines and ellipsize.
- Contrast: use theme roles only; check both schemes, including the speckle
  ground and disabled states. Never signal a change with colour alone; the chat
  diff keeps its +/− markers.
- Focus order follows reading order. Sheets and dialogs trap focus, restore it
  on close, and are dismissible with predictive back.
