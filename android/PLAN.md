# Recipe Repository for Android: port plan

This is the contract every work package (WP) follows. The server app in the repo root
(`src/`, `templates/`, `pi/`, `web/`, `migrations/`) is the **reference implementation**.
Read it, port its behaviour to Kotlin, and do not change it.

## Goal

A fully self-contained native Android app: no server. All data stays on the device; the
only network calls go to the AI provider the user configures, a web search API, and the
social video host during a link import. Material 3 Expressive UI in Jetpack Compose.

## Scope compared with the server

| Server feature | Android v1 |
|---|---|
| Accounts, sessions, groups, invites, recovery email, rate limits | **Dropped.** One local user. No `user_id` columns. |
| Recipes, blocks, step ingredients, sources, versions, notes, chat, drafts | Ported 1:1 (Room). |
| Servings scaling (`scale.rs`), cooking-flow chart (`chart.rs`) | Ported 1:1, including their tests. |
| AI: Codex (ChatGPT) and Claude subscription sign-in, OpenAI / Anthropic / OpenAI-compatible API keys, web search keys | Ported. The Node worker (`pi/`) is replaced by Kotlin HTTP clients called in-process. |
| Video import (yt-dlp, ffmpeg, Whisper, OCR) | Ported on-device: `youtubedl-android` download, `MediaExtractor`/`MediaCodec` decode, **sherpa-onnx** STT (Moonshine base int8 by default; Whisper small int8 or Parakeet TDT 0.6B v3 int8 as options; downloaded on first use), ML Kit on-device text recognition for OCR. |
| Video import pack | Opt-in, deletable in-app download (Settings → Video import): the python zip + yt-dlp, ONNX Runtime + sherpa-onnx native libraries, the chosen STT model and Silero VAD, each from its official upstream release pinned by SHA-256. The APK keeps only tiny launchers. No ffmpeg anywhere. Without the pack everything else works and a video link offers the download. |
| EmbeddingGemma sidecar (search, folders, moments, photo ranking) | **Dropped.** Search is the server's keyword path (`search.rs` `keyword_rank`: its tokenizer, stemmer and BM25) ported to Kotlin and run in memory over the library. Folders: pinned folders and cuisines only. Folders: pinned folders and cuisines only. Moments: none. Dish photos: the heuristic order. |
| Media debugger, e-ink display mode, Kindle/htmx front end | **Dropped.** |

## Open decisions

- **Native code in the video pack.** Android forbids `exec()` of files in writable storage
  (targetSdk >= 29), so the Python launcher must stay in the APK's `jniLibs`; only its data
  zip and yt-dlp can be downloaded. Loading downloaded `.so` files (ONNX Runtime, sherpa-onnx)
  works on Android but breaks Google Play policy; fine for sideloading / a private F-Droid
  repo. Until the pack WP, the sherpa-onnx libraries stay in the APK.
- **yt-dlp launcher licence.** youtubedl-android is GPL-3.0; linking it makes a distributed
  app GPL-3.0 (and strictly conflicts with closed-source ML Kit). Undecided. Until then it is
  used only inside the one `YtDlpRunner` implementation; nothing else may import it.

## Build (all in Docker, never on the host)

```sh
android/build.sh assembleDebug          # or: test, lint, ktlintCheck, ...
```

`android/build.sh` builds `android/docker/Dockerfile` (JDK 21 + Android SDK) once, then runs
`./gradlew "$@"` in the container with the project mounted and a named volume
`kr-android-gradle` as `GRADLE_USER_HOME`. Gradle JVM heap is capped
(`org.gradle.jvmargs=-Xmx2g`) because several builds can run at once.

A WP is **done** only when `android/build.sh assembleDebug testDebugUnitTest` passes.

## Project layout

Single Gradle module `:app`, package `com.reciperepository.app`, minSdk 29, target/compile
the newest stable SDK. Kotlin, Compose, kotlinx.serialization, coroutines, Room (KSP),
OkHttp, Navigation Compose (type-safe routes), DataStore, WorkManager, Coil 3,
AndroidX Security / Tink for secrets, AndroidX Browser (Custom Tabs) for OAuth.
Manual dependency injection: one `AppContainer` created in `RecipeApp : Application`
(no Hilt).

```
app/src/main/java/com/reciperepository/app/
  RecipeApp.kt, AppContainer.kt, MainActivity.kt
  domain/        pure Kotlin, no Android imports: models, scale, chart, validation,
                 route prompt, prompts, snapshot/diff  (unit tested on the JVM)
  data/db/       Room entities, DAOs, AppDatabase
  data/repo/     repositories: RecipeRepository, DraftRepository, ChatRepository,
                 NoteRepository, SettingsRepository, SecretStore
  ai/            provider clients (openai, anthropic, compatible), oauth (codex, claude),
                 websearch, generation pipeline, chat pipeline, model catalogue
  media/         link import: download, audio decode, stt (sherpa-onnx), frames,
                 ocr (ML Kit), ocr cleaning, dish photo candidates
  search/        keyword ranking (BM25), folders and cuisines
  ui/theme/      M3 Expressive theme, typography (Bricolage Grotesque + Geist), shapes, motion
  ui/nav/        routes and NavHost
  ui/<screen>/   one package per screen: library, recipe, edit, add, draft, chat, notes,
                 versions, settings, importrun
```

## Conventions

- Domain types live in `domain/` and are `@Serializable` data classes. JSON field names
  match the server's serde names (e.g. `plateName`, `prepMinutes`) so prompts and
  schemas port unchanged.
- IDs: `UUID.randomUUID().toString()`. Timestamps: RFC 3339 strings (`Instant.now().toString()`).
- Every change to a recipe's title, description, or blocks bumps `updated_at`, records a
  version where the server does, and invalidates `chart_json` on a manual block edit.
  The newest version cannot be deleted.
- Multi-step writes go through `db.withTransaction { }`.
- Shared vocabulary has one home: `domain/Models.kt` (recipe types, `AppJson`),
  `domain/Shared.kt` (`ReasoningEffort`, `SearchMode`, `ToolDefinition`,
  `NATIVE_SEARCH_BASE_URLS`), `media/evidence/MediaTypes.kt` (media types and limits).
  Never define a second copy; ask the orchestrator to extend these.
- Text: Rust `trim()`/`chars()` are Unicode-aware (scalar values, Unicode whitespace); use
  the domain text helpers (code points, Unicode whitespace), never `String.length` or
  Kotlin `trim()` where the server counts chars or bytes.
- Images are files under `filesDir/images`; Room stores the bare file name, never a path.
- Secrets (API keys, OAuth tokens) go only in `SecretStore` (encrypted with an Android
  Keystore key via Tink). They are never logged, never shown unmasked, never in Room.
- Generated recipes must pass `validateGenerated` before a draft is saved (port of
  `ai::validate_generated`).
- No `!!` in production code. Errors: packages may throw their own narrow failure
  (`DataError` in data/, `AiFailure` in ai/); the orchestration layer maps them into the one
  sealed `domain/AppError` (the server's `user_message()` texts) that the UI shows.
- Long work (generation, chat answers, imports) runs in WorkManager or an app-scoped
  coroutine and survives the screen leaving; state is in Room so the UI observes `Flow`s.
- UI: Material 3 Expressive (`MaterialExpressiveTheme`, `MotionScheme.expressive()`,
  expressive components such as `ButtonGroup`, `FloatingToolbar`, `LoadingIndicator`,
  `MaterialShapes`). The Enamelware scheme (the web app's cobalt `#1E3FA6` and enamel red
  `#C93A2F`) by default; wallpaper dynamic colour on Android 12+ is an opt-in Settings switch. Edge-to-edge, light and dark, adaptive
  layouts (list-detail on wide screens).
- Code quality comes first: idiomatic, minimal Kotlin, no dead code or speculative
  abstraction, comments only for *why*.
- Tests are few and high-value: end-to-end scenarios through a package's public API
  (real in-memory Room under Robolectric, real HTTP against MockWebServer, the real fixture
  files from `bench/` — copied into `app/src/test/resources/`, because only `android/` is
  mounted into the build container), property/fuzz tests with kotest-property for every parser and text
  transformer, and golden tests where the server encodes tuned behaviour. No one-by-one
  ports of the Rust unit tests and no trivial tests; the Rust tests are a source of edge
  cases only.
- Each WP touches only the files and packages it owns (listed in its brief). If it needs a
  change elsewhere, it says so in its final report and does not make the change.
