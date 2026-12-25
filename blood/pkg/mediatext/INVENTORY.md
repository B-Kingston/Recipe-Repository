# Inventory of `src/media.rs` and `src/ai.rs` pure functions

Owner: agent **a4-mediatext**. Packages: `blood/pkg/mediatext` and `blood/pkg/prompts`.

Labels: **pure, ported**; **pure, left to X because ...**; **not pure**.
Every production function/method in both Rust files is listed below so nothing falls between agents.

Extra pure entry points added here (not standalone Rust functions): `clean_ocr_envelope` implements the `--clean-ocr` envelope of `src/main.rs`; `parse_probe_json` is the pure parse body of `probe_video`; `plan_ocr_indices`/`ocr_job_seconds` are the pure planning arithmetic of `plan_ocr_jobs`; `json_f64`/`serde_json_number_f64` reproduce serde_json 1.0.151 float parsing and share one number scanner; `serde_json_syntax_error` exposes the serde error formatter; Unicode helpers now delegate to `pkg/scale` (`scale.unicode.blood` / `unicode_tables.blood`), which is the single source of tables; IDNA/Bidi/ContextJ checks match Rust url 2.5.8 / idna 1.1.0.

## `src/media.rs` (lines 1-3855; inline test module starts at 3856)

| Line | Function | Status |
|---:|---|---|
| 108 | `fn default() -> Self {` | pure, ported — ported as `MediaChannels.default` |
| 120 | `pub(crate) fn any(self) -> bool {` | pure, ported — ported as `MediaChannels.any` |
| 172 | `pub(crate) fn is_finished(&self) -> bool {` | not pure (task handle state) |
| 178 | `pub(crate) async fn finish(mut self) -> X {` | not pure (async task) |
| 187 | `fn drop(&mut self) {` | not pure (drop) |
| 199 | `fn spawn_staged_job<E, X>(` | not pure (spawns blocking job) |
| 253 | `async fn run_staged_job<E, X>(` | not pure (async job) |
| 285 | `pub(crate) fn new(` | not pure (Instant/clock and callback) |
| 298 | `fn event(&self, kind: &str, payload: Value) {` | not pure (clock/callback emitter) |
| 316 | `fn retain_frames(&self, jobs: &[OcrFrame], warnings: &mut Vec<String>) -> Vec<String> {` | not pure (copies frame files) |
| 339 | `fn flush_new_warnings(warnings: &[String], seen: &mut usize, debug: &MediaDebug) {` | not pure (debug callback) |
| 347 | `pub(crate) fn source(&self) -> Source {` | pure, ported — ported as `MediaEvidence.source_title` (shared `Source` type stays in app) |
| 373 | `pub(crate) fn canonical_social_url(raw: &str) -> Result<String> {` | pure, ported — ported as `mediatext.canonical_social_url` with IDNA checks |
| 449 | `pub(crate) async fn extract_social_evidence_debug(` | not pure (network/process pipeline) |
| 495 | `pub(crate) async fn extract_fresh_thumbnail_candidates(` | not pure (download/process pipeline) |
| 528 | `pub(crate) async fn extract_fresh_moment_pool(` | not pure (download/process pipeline) |
| 559 | `async fn with_fresh_download<T: Send + 'static>(` | not pure (download/process pipeline) |
| 587 | `async fn acquire_media_slot() -> Result<SemaphorePermit<'static>> {` | not pure (async semaphore) |
| 599 | `fn drop(&mut self) {` | not pure (removes directory) |
| 612 | `fn with_media_workdir<T>(work: impl FnOnce(&Path) -> Result<T>) -> Result<T> {` | not pure (temp dir/fs) |
| 624 | `pub(crate) fn create_private_dir(path: &Path) -> std::io::Result<()> {` | not pure (filesystem) |
| 634 | `pub(crate) fn cleaner_prompt(evidence: &MediaEvidence) -> String {` | pure, ported — ported as `prompts.cleaner_prompt` |
| 669 | `fn timed_transcript(segments: &[TranscriptSegment]) -> Option<String> {` | pure, ported — ported as priv `timed_transcript` in prompts |
| 682 | `fn or_none(value: &str) -> &str {` | pure, ported — ported as priv `or_none` in prompts |
| 697 | `pub(crate) fn recipe_prompt(evidence: &MediaEvidence, notes: &str) -> String {` | pure, ported — ported as `prompts.recipe_prompt` |
| 728 | `fn social_host(url: &Url) -> Option<String> {` | pure, ported — ported as priv `social_host_of` |
| 744 | `fn is_safe_social_url(url: &Url) -> bool {` | pure, ported — ported as `mediatext.is_safe_social_url` |
| 752 | `async fn fetch_page_metadata(url: &str) -> PageMetadata {` | not pure (HTTP fetch) |
| 820 | `fn account_title(title: &str, description: &str) -> String {` | pure, ported — ported as `mediatext.account_title` |
| 855 | `fn cleanup_stale_workdirs() {` | not pure (filesystem cleanup) |
| 915 | `fn run_audio_lane(` | not pure (threads/process) |
| 951 | `fn run_ocr_lane(` | not pure (threads/process) |
| 984 | `fn lane_crashed<T: Default>(` | pure, left to process/pipeline owner because it adapts `std::thread::Result` from the audio/OCR lane joins |
| 995 | `fn extract_in_directory(` | not pure (full extraction pipeline) |
| 1236 | `fn capture_video_extras(job: ExtrasJob, workdir: &Path, cancel: &AtomicBool) -> VideoExtrasOutput {` | not pure (thumbnail/moment jobs) |
| 1291 | `fn whole_seconds(seconds: f64) -> Option<u64> {` | pure, ported — ported as `mediatext.whole_seconds` |
| 1295 | `fn metadata_duration(metadata: &Value) -> Option<u64> {` | pure, ported — ported as `mediatext.metadata_duration` |
| 1304 | `fn resolve_duration(from_metadata: Option<u64>, probed: Option<f64>) -> Option<u64> {` | pure, ported — ported as `mediatext.resolve_duration` |
| 1319 | `fn fetch_video_and_metadata(` | not pure (yt-dlp process) |
| 1343 | `fn fetch_metadata(` | not pure (yt-dlp process) |
| 1388 | `fn run_download_tool(` | not pure (yt-dlp process) |
| 1447 | `fn download_video(` | not pure (yt-dlp process) |
| 1463 | `fn find_downloaded_video(workdir: &Path, warnings: &mut Vec<String>) -> Option<PathBuf> {` | not pure (filesystem listing and size) |
| 1504 | `fn extract_audio(` | not pure (ffmpeg process) |
| 1544 | `fn ocr_extract_stride(duration_seconds: Option<f64>) -> usize {` | pure, ported — ported as `mediatext.ocr_extract_stride` |
| 1554 | `fn extract_frames(` | not pure (ffmpeg/filesystem) |
| 1633 | `fn parse_transcript_segments(value: &Value) -> Vec<TranscriptSegment> {` | pure, ported — ported as `mediatext.parse_transcript_segments` |
| 1672 | `fn transcribe_audio(` | not pure (env/worker process) |
| 1713 | `pub(crate) fn clean_ocr_batch(value: &Value, default_step_seconds: f64) -> Vec<OcrSnippet> {` | pure, ported — ported as `mediatext.clean_ocr_batch` |
| 1739 | `fn read_video_text(` | not pure (worker/debug pipeline) |
| 1807 | `fn list_ocr_frames(frames_dir: &Path, warnings: &mut Vec<String>) -> Vec<PathBuf> {` | not pure (filesystem listing) |
| 1826 | `fn plan_ocr_jobs(` | not pure (reads the frame directory); its pure index/second math is ported as `plan_ocr_indices` and `ocr_job_seconds` |
| 1904 | `fn plain(&self) -> String {` | pure, ported — ported as `OcrReading.plain` |
| 1913 | `fn display(&self) -> String {` | pure, ported — ported as `OcrReading.display` |
| 1934 | `fn frame_rows(frame: &Value) -> Vec<OcrRow> {` | pure, ported — ported as `mediatext.frame_rows` |
| 1969 | `fn frame_capture(frame: &Value) -> Option<SlotCapture> {` | pure, ported — ported as `mediatext.frame_capture` |
| 1992 | `fn read_frames(` | not pure (RapidOCR worker request) |
| 2039 | `fn collapse_ocr_readings(` | pure, ported — ported as `mediatext.collapse_ocr_readings` |
| 2108 | `fn text_key(text: &str) -> Vec<char> {` | pure, ported — ported as priv `text_key` |
| 2115 | `fn reading_key(reading: &OcrReading) -> Vec<char> {` | pure, ported — ported as priv `reading_key` |
| 2124 | `fn edit_distance(left: &[char], right: &[char]) -> usize {` | pure, ported — ported as priv `edit_distance` |
| 2141 | `fn key_similarity(left: &[char], right: &[char]) -> f64 {` | pure, ported — ported as priv `key_similarity` |
| 2151 | `fn best_substring_distance(needle: &[char], haystack: &[char]) -> usize {` | pure, ported — ported as priv `best_substring_distance` |
| 2171 | `fn word_edit_budget(length: usize) -> usize {` | pure, ported — ported as priv `word_edit_budget` |
| 2177 | `fn word_key(word: &str) -> String {` | pure, ported — ported as priv `word_key` |
| 2188 | `fn words_close(left: &str, right: &str) -> bool {` | pure, ported — ported as priv `words_close` |
| 2206 | `fn token_supported(tokens: &[&str], index: usize, other: &OcrRow) -> bool {` | pure, ported — ported as priv `token_supported` |
| 2258 | `fn push(&mut self, variant: RowVariant) {` | pure, ported — ported as priv `RowCluster.push` |
| 2270 | `fn match_score(&self, key: &[char]) -> Option<f64> {` | pure, ported — ported as priv `RowCluster.match_score` |
| 2288 | `fn medoid(&self) -> &RowVariant {` | pure, ported — ported as RowCluster medoid index helper |
| 2302 | `fn medoid_index(keys: &[&[char]], scores: &[f64]) -> usize {` | pure, ported — ported as priv `medoid_index` |
| 2363 | `fn new(seconds: u64) -> Self {` | pure, ported — ported as priv `CaptionChain.new` |
| 2372 | `fn position_of(&self, id: usize) -> Option<usize> {` | pure, ported — ported as priv `CaptionChain.position_of` |
| 2384 | `fn join_plan(&self, reading: &OcrReading) -> Option<Vec<Option<usize>>> {` | pure, ported — ported as priv `CaptionChain.join_plan` |
| 2433 | `fn absorb(&mut self, reading: OcrReading, plan: &[Option<usize>]) {` | pure, ported — ported as priv `CaptionChain.absorb` |
| 2477 | `fn representative(&self) -> &OcrReading {` | pure, ported — ported as priv `CaptionChain.representative_index` |
| 2495 | `fn consolidated_rows(&self) -> Option<Vec<String>> {` | pure, ported — ported as priv `CaptionChain.consolidated_rows` |
| 2529 | `fn standalone_rows(reading: &OcrReading) -> Option<Vec<String>> {` | pure, ported — ported as priv `standalone_rows` |
| 2543 | `fn without_repeated_rows(rows: Vec<String>) -> Vec<String> {` | pure, ported — ported as priv `without_repeated_rows` |
| 2564 | `fn settle_card(` | pure, ported — ported into `collapse_ocr_readings` settling |
| 2583 | `fn emit_card(` | pure, ported — ported as priv `emit_card` |
| 2608 | `pub(crate) fn remaining_timeout(deadline: Instant, maximum: Duration) -> Option<Duration> {` | not pure (Instant::now) |
| 2615 | `fn within_budget(dir: &Path, limit: u64, what: &str, warnings: &mut Vec<String>) -> bool {` | not pure (filesystem size) |
| 2633 | `fn directory_size(path: &Path) -> std::io::Result<u64> {` | not pure (filesystem) |
| 2651 | `pub(crate) fn run_ffmpeg(` | not pure (runs ffmpeg) |
| 2663 | `pub(crate) fn run_tool(` | not pure (spawns process) |
| 2707 | `pub(crate) fn run_process(` | not pure (spawns process) |
| 2766 | `fn has_exited(child: &Child) -> std::io::Result<bool> {` | not pure (waitid syscall) |
| 2786 | `pub(crate) fn kill_process_group(child: &mut Child) {` | not pure (kill syscall) |
| 2797 | `fn drain_output<R: Read>(mut reader: R, max_output_bytes: usize) -> Vec<u8> {` | not pure (reads pipe) |
| 2831 | `pub(crate) fn probe_video(video_path: &Path) -> std::result::Result<VideoProbe, String> {` | not pure (runs ffprobe); its pure JSON parser is ported as `parse_probe_json` |
| 2891 | `fn oriented_dimensions(width: u32, height: u32, rotation: i64) -> (u32, u32) {` | pure, ported — ported as `mediatext.oriented_dimensions` |
| 2901 | `fn parse_frame_rate(value: &str) -> Option<f64> {` | pure, ported — ported as `mediatext.parse_frame_rate` |
| 2916 | `fn append_cookie_args(args: &mut Vec<String>, warnings: &mut Vec<String>) {` | not pure (env/filesystem) |
| 2933 | `fn parse_json_output(bytes: &[u8]) -> std::result::Result<Value, String> {` | pure, ported — ported as `mediatext.parse_json_output` (exact serde_json errors + number parsing) |
| 2949 | `fn string_field(value: &Value, field: &str) -> Option<String> {` | pure, ported — ported as `mediatext.string_field` |
| 2959 | `fn bounded_text(value: &str, max: usize) -> String {` | pure, ported — ported as `mediatext.bounded_text` |
| 2967 | `fn alphanumeric_count(value: &str) -> usize {` | pure, ported — ported as priv `alnum_count` |
| 2974 | `fn alphabetic_count(value: &str) -> usize {` | pure, ported — ported as priv `alpha_count` |
| 2983 | `fn is_invisible_mark(character: char) -> bool {` | pure, ported — ported as priv `is_invisible_mark` |
| 2987 | `fn is_ocr_separator(character: char) -> bool {` | pure, ported — ported as `is_ocr_separator` |
| 2994 | `fn is_ocr_edge_punctuation(character: char) -> bool {` | pure, ported — ported as priv `is_ocr_edge_punctuation` |
| 3079 | `fn is_ocr_unit(value: &str) -> bool {` | pure, ported — ported as priv `is_ocr_unit` |
| 3083 | `fn is_short_ocr_word(value: &str) -> bool {` | pure, ported — ported as priv `is_short_ocr_word` |
| 3114 | `fn is_ocr_digit(character: char) -> bool {` | pure, ported — ported as priv `is_ocr_digit` |
| 3118 | `fn ocr_digit_count(value: &str) -> usize {` | pure, ported — ported as priv `ocr_digit_count` |
| 3125 | `fn numeric_shape(value: &str) -> bool {` | pure, ported — ported as priv `numeric_shape` |
| 3132 | `fn valid_numeric_token(value: &str) -> bool {` | pure, ported — ported as priv `valid_numeric_token` |
| 3150 | `fn valid_attached_quantity(value: &str) -> bool {` | pure, ported — ported as priv `valid_attached_quantity` |
| 3163 | `fn split_raw_ocr_token(raw: &str) -> Vec<String> {` | pure, ported — ported as priv `split_raw_ocr_token` |
| 3196 | `fn normalize_ocr_token(value: &str) -> Option<String> {` | pure, ported — ported as priv `normalize_ocr_token` |
| 3256 | `fn is_numeric_ocr_token(value: &str) -> bool {` | pure, ported — ported as priv `is_numeric_ocr_token` |
| 3262 | `fn is_quantity_context_word(value: &str) -> bool {` | pure, ported — ported as priv `is_quantity_context_word` |
| 3324 | `fn is_quantity_connector(value: &str) -> bool {` | pure, ported — ported as priv `is_quantity_connector` |
| 3346 | `fn numeric_token_has_context(tokens: &[String], index: usize) -> bool {` | pure, ported — ported as priv `numeric_token_has_context` |
| 3394 | `fn repair_joined_token(token: &str) -> Option<&'static str> {` | pure, ported — ported as priv `repair_joined_token` |
| 3403 | `fn repair_ocr_spacing(text: &str) -> String {` | pure, ported — ported as priv `repair_ocr_spacing` |
| 3459 | `fn scrub_ocr_rows(rows: &[&str]) -> (Vec<String>, usize) {` | pure, ported — ported as priv `scrub_ocr_rows` |
| 3492 | `fn has_severe_ocr_noise(raw: &str) -> bool {` | pure, ported — ported as priv `has_severe_ocr_noise` |
| 3518 | `fn has_readability_anchor(text: &str) -> bool {` | pure, ported — ported as priv `has_readability_anchor` |
| 3622 | `fn reading_is_useful(text: &str) -> bool {` | pure, ported — ported as priv `reading_is_useful` |
| 3648 | `fn has_real_words(text: &str) -> bool {` | pure, ported — ported as priv `has_real_words` |
| 3662 | `fn clean_ocr_rows(rows: &[OcrRow]) -> Option<OcrReading> {` | pure, ported — ported as `clean_ocr_rows` |
| 3704 | `fn standalone_reading_is_strong(text: &str) -> bool {` | pure, ported — ported as `standalone_reading_is_strong` |
| 3728 | `fn new(html: &'a str) -> Self {` | pure, ported — ported as `page_title`/`page_meta` (lowercased once per call) |
| 3736 | `fn title(&self) -> Option<String> {` | pure, ported — ported as `page_title` |
| 3747 | `fn meta(&self, wanted: &str) -> Option<String> {` | pure, ported — ported as `page_meta` |
| 3768 | `fn html_attribute(tag: &str, wanted: &str) -> Option<String> {` | pure, ported — ported as `html_attribute` |
| 3789 | `fn strip_tags(value: &str) -> String {` | pure, ported — ported as `strip_tags` |
| 3806 | `fn decode_entities(value: &str) -> String {` | pure, ported — ported as `decode_entities` |
| 3834 | `fn decode_reference(name: &str) -> Option<char> {` | pure, ported — ported as priv `decode_reference` |

## `src/ai.rs`

| Line | Function | Status |
|---:|---|---|
| 47 | `pub(crate) async fn generate_page() -> Redirect {` | not pure (HTTP redirect handler) |
| 56 | `fn check_prompt_length(prompt: &str) -> Result<()> {` | pure, left to app form handlers because it validates the Add recipe prompt length (not in this brief) |
| 67 | `pub(crate) async fn generate_recipe(` | not pure (axum handler) |
| 125 | `pub(crate) fn route_prompt(prompt: &str) -> PromptRoute {` | pure, ported — ported as `prompts.route_prompt` |
| 155 | `fn prompt_link(word: &str) -> Option<&str> {` | pure, ported — ported as `prompts.prompt_link` |
| 163 | `pub(crate) async fn add_recipe_page(` | not pure (renders template/awaits state) |
| 184 | `async fn add_page_error(` | not pure (renders template) |
| 200 | `fn shown_error(error: &AppError) -> String {` | pure, left to app handlers because it renders `AppError` into the card message |
| 208 | `async fn start_import(` | not pure (starts background import) |
| 264 | `async fn run_media_import(` | not pure (background import, DB/files) |
| 389 | `fn error_needs_settings(error: &AppError) -> bool {` | pure, left to app import handler because it classifies `AppError` variants for Settings links |
| 398 | `async fn ensure_ai_configured(state: &AppState, user: &AuthUser) -> Result<()> {` | not pure (database setup check) |
| 406 | `pub(crate) async fn ai_configured(state: &AppState, user: &AuthUser) -> bool {` | not pure (database setup check) |
| 412 | `fn configured(check: Result<()>) -> bool {` | pure, left to app setup check because it maps a `Result<()>` into a boolean |
| 425 | `async fn ensure_provider_configured(state: &AppState, user_id: &str, provider: &str) -> Result<()> {` | not pure (database setup check) |
| 460 | `async fn acquire_ai_worker() -> Result<OwnedSemaphorePermit> {` | not pure (global async permit) |
| 474 | `pub(crate) async fn acquire_subscription_worker(` | not pure (shared asynchronous lock map) |
| 490 | `fn keyed<T>(` | not pure (shared lock map state) |
| 503 | `async fn retry_backoff(attempt: usize) {` | not pure (async sleep) |
| 510 | `async fn media_cleaner_provider(state: &AppState, user_id: &str) -> Result<String> {` | not pure (database) |
| 519 | `async fn media_cleaner_setup(state: &AppState, user_id: &str) -> Result<(String, String)> {` | not pure (database) |
| 531 | `async fn ensure_media_cleaner_configured(state: &AppState, user_id: &str) -> Result<()> {` | not pure (database) |
| 536 | `pub(crate) async fn media_cleaner_configured(state: &AppState, user_id: &str) -> bool {` | not pure (database) |
| 544 | `async fn clean_media_evidence(` | not pure (worker call/retry) |
| 614 | `async fn run_with_retry<T>(` | not pure (worker retry loop) |
| 675 | `pub(crate) async fn draft_page(` | not pure (database/template) |
| 684 | `async fn draft_page_or_expired(` | not pure (database/template) |
| 699 | `fn draft_expired_response() -> Result<Response> {` | not pure (template response) |
| 706 | `pub(crate) async fn alter_draft(` | not pure (database handler) |
| 750 | `fn alteration_prompt(request: &str, recipe_json: &str) -> String {` | pure, ported — ported as `prompts.alteration_prompt` |
| 799 | `pub(crate) async fn chat_reply(` | not pure (worker/DB handler) |
| 872 | `pub(crate) fn chat_web_search(` | pure, left to chat/app package because it builds the SearchMode and web-search key JSON from shared settings |
| 888 | `pub(crate) fn chat_library_log(library: &Value) -> Value {` | pure, left to chat/app package because it redacts the recipe-chat library JSON for logs |
| 919 | `fn parse_evidence(evidence_json: &str) -> Result<Option<MediaEvidence>> {` | pure, left to app/draft store because it decodes stored `MediaEvidence` JSON with serde (types live in mediatext) |
| 928 | `async fn render_draft_page(` | not pure (database/template) |
| 966 | `async fn draft_moment_views(` | not pure (database/embedding queries) |
| 995 | `async fn match_new_draft(state: &AppState, user: &AuthUser, draft_id: &str) {` | not pure (database/embedding match) |
| 1012 | `pub(crate) async fn apply_draft(` | not pure (DB transaction handler) |
| 1117 | `pub(crate) async fn draft_thumbnail(` | not pure (DB/image response) |
| 1130 | `pub(crate) async fn draft_still(` | not pure (DB/image response) |
| 1141 | `pub(crate) async fn cancel_draft(` | not pure (DB handler) |
| 1173 | `pub(crate) fn as_str(self) -> &'static str {` | pure, ported — ported as `SearchMode.as_str` in prompts |
| 1184 | `pub(crate) fn requires_sources(self) -> bool {` | pure, ported — ported as `SearchMode.requires_sources` in prompts |
| 1192 | `pub(crate) fn generation_search_mode(search_enabled: bool, evidence: bool) -> SearchMode {` | pure, ported — ported as `generation_search_mode` in prompts |
| 1292 | `pub(crate) fn system_recipe_prompt(evidence: bool, search_mode: SearchMode) -> &'static str {` | pure, ported — ported as `system_recipe_prompt` in prompts (byte-equal constants) |
| 1302 | `pub(crate) fn retry_guidance(evidence: bool, search_mode: SearchMode) -> &'static str {` | pure, ported — ported as `retry_guidance` in prompts |
| 1327 | `async fn create_draft(` | not pure (database insert) |
| 1379 | `fn label(&self) -> &str {` | pure, left to app/AI backend wiring because it labels `RecipeBackend` (Endpoint/credential types) |
| 1388 | `fn has_web_search(&self) -> bool {` | pure, left to app/AI provider settings because it calls `endpoint_has_web_search` |
| 1397 | `async fn run(` | not pure (spawns worker) |
| 1430 | `async fn pi_recipe(` | not pure (AI worker call/DB) |
| 1497 | `async fn resolve_backend<'a>(` | not pure (database settings) |
| 1532 | `fn backend_search_mode(backend: &RecipeBackend<'_>, search_mode: SearchMode) -> SearchMode {` | pure, left to app/AI backend wiring because it maps a `RecipeBackend` to its search mode |
| 1541 | `pub(crate) fn endpoint_search_mode(` | pure, left to app/provider settings because it depends on `endpoint_has_web_search` |
| 1558 | `pub(crate) fn run_node(` | not pure (spawns node) |
| 1585 | `fn log_stderr(label: &str, stderr: &[u8]) {` | not pure (logging) |
| 1598 | `fn run_pi_worker(` | not pure (spawns node worker) |
| 1613 | `async fn run_worker(` | not pure (spawns node worker) |
| 1646 | `fn create(pi_provider: &str, credential: &Value) -> io::Result<Self> {` | not pure (creates private temp credential file) |
| 1662 | `fn refreshed(&self, pi_provider: &str) -> Option<Value> {` | pure, left to app/AI credential temp-file owner because it is a method over the private temp credential file state |
| 1672 | `fn drop(&mut self) {` | not pure (removes temp file on drop) |
| 1683 | `pub(crate) fn remove_leftover_temp_files(dir: &FsPath) {` | not pure (filesystem cleanup) |
| 1716 | `async fn run_subscription_worker(` | not pure (async worker over credential) |
| 1737 | `async fn subscription_run(` | not pure (spawns node worker) |
| 1793 | `pub(crate) fn subscription_name(pi_provider: &str) -> &'static str {` | pure, left to app/AI provider catalogue because it names Pi providers |
| 1802 | `pub(crate) fn login_refused_message(login: crate::Login<'_>, name: &str) -> String {` | pure, left to app/login UI because it words a refused login from the shared `Login` type |
| 1818 | `pub(crate) async fn track_login(` | not pure (database/login tracking) |
| 1859 | `pub(crate) async fn check_subscription_login(` | not pure (spawns process/database) |
| 1873 | `pub(crate) async fn check_endpoint_login(` | not pure (HTTP/database) |
| 1892 | `fn login_check_result(login: &str, output: &std::process::Output) -> LoginCheck {` | pure, left to app/login wiring because it parses a child process `Output` into `LoginCheck` |
| 1920 | `pub(crate) fn key(&self) -> &str {` | pure, left to app/model catalogue wiring because it extracts the cache key from `ModelSource` |
| 1932 | `async fn fetch_models(state: &AppState, source: &ModelSource<'_>) -> Result<Vec<String>> {` | not pure (HTTP model discovery) |
| 1984 | `pub(crate) fn cached_model_catalogue(state: &AppState, key: &str) -> Vec<String> {` | not pure (reads shared cache state) |
| 1994 | `pub(crate) fn forget_model_catalogue(state: &AppState, key: &str) {` | not pure (mutates shared cache) |
| 1998 | `fn fresh_cached_models(state: &AppState, key: &str) -> Option<Vec<String>> {` | not pure (clock/cache state) |
| 2010 | `fn discovery_lock(key: &str) -> Arc<tokio::sync::Mutex<()>> {` | not pure (global lock map) |
| 2020 | `pub(crate) async fn discover_models(state: &AppState, source: &ModelSource<'_>) -> Vec<String> {` | not pure (async model discovery) |
| 2036 | `pub(crate) async fn rediscover_models(state: &AppState, source: &ModelSource<'_>) -> Vec<String> {` | not pure (async rediscovery) |
| 2055 | `pub(crate) fn parse_pi_response(` | pure, left to f6-types because it deserializes `GeneratedRecipe` and runs its normalization/validation |
| 2078 | `pub(crate) fn recipe_schema() -> Value {` | pure, left to f6-types because it is the JSON schema for `GeneratedRecipe` beside `validate_generated` |
| 2082 | `pub(crate) fn normalize_generated(recipe: &mut GeneratedRecipe) -> Result<()> {` | pure, left to f6-types because it normalizes `GeneratedRecipe` and calls `validate_generated` |
| 2109 | `pub(crate) fn strip_markdown_links(text: &str) -> String {` | pure, left to f6-types because it cleans `GeneratedRecipe` text fields (used by `normalize_generated`) |
| 2150 | `pub(crate) fn validate_generated(recipe: &GeneratedRecipe) -> Result<()> {` | pure, left to f6-types (explicitly assigned `validate_generated`) |
| 2233 | `pub(crate) fn dedupe_sources(sources: Vec<Source>) -> Vec<Source> {` | pure, left to app/Sources owner because citation filtering uses the shared `Source` type |
| 2332 | `fn new(` | not pure (Instant/Arc run construction) |
| 2362 | `fn record_event(&self, event: Value) {` | not pure (mutates shared run state) |
| 2372 | `fn finished(&self) -> bool {` | not pure (atomic state read) |
| 2377 | `pub(crate) fn valid_run_id(run_id: &str) -> bool {` | pure, left to app/debugger because it validates ephemeral debug-run ids |
| 2387 | `pub(crate) fn valid_frame_file(file: &str) -> bool {` | pure, left to app/debugger because it validates retained OCR thumbnail names |
| 2395 | `pub(crate) fn find_run(runs: &DebugRunMap, run_id: &str) -> Result<MediaDebugRun> {` | not pure (locks shared run map) |
| 2404 | `fn find_owned_run(` | not pure (locks shared run map) |
| 2419 | `fn insert_run(runs: &DebugRunMap, run_id: &str, run: &MediaDebugRun) -> bool {` | not pure (locks/inserts shared state) |
| 2431 | `pub(crate) fn forget_media_runs(runs: &DebugRunMap, user_id: &str) {` | not pure (locks state and removes run directories) |
| 2443 | `pub(crate) fn parse_debug_urls(raw: &str) -> (Vec<String>, Vec<String>) {` | pure, left to app/debugger because it formats per-line errors for the debugger textarea (can call mediatext.canonical_social_url) |
| 2467 | `pub(crate) fn absorb_event(urls: &[Arc<Mutex<DebugUrlState>>], event: &Value) {` | not pure (mutates locked debug URL state) |
| 2595 | `pub(crate) fn prune_debug_runs(runs: &DebugRunMap) {` | not pure (locks state and removes run directories) |
| 2623 | `pub(crate) async fn media_debug_page(` | not pure (axum handler/template) |
| 2632 | `fn debug_page_response(` | not pure (renders template) |
| 2663 | `pub(crate) async fn media_debug_start(` | not pure (spawns background debug runs) |
| 2791 | `fn debug_url_view(state: &DebugUrlState, frames_base: &str, url_index: usize) -> DebugUrlView {` | pure, left to app/debugger because it builds the shared `DebugUrlView` template structs from state |
| 2830 | `pub(crate) async fn import_run_page(` | not pure (axum handler/template) |
| 2867 | `fn retry_url(source_url: &str) -> String {` | pure, left to app/web routes because it builds the retry link with reqwest::Url |
| 2876 | `pub(crate) fn import_sources(` | pure, left to app/import page because it builds `ImportSourceView`/plural wording from debug state |
| 2956 | `pub(crate) async fn media_debug_run_page(` | not pure (axum handler/template) |
| 2988 | `fn run_events(run: MediaDebugRun, since: usize) -> Json<Value> {` | not pure (locks event history) |
| 3001 | `pub(crate) async fn import_events(` | not pure (axum handler) |
| 3016 | `async fn run_frame(run: &MediaDebugRun, url_index: usize, file: &str) -> Result<Response> {` | not pure (reads frame files) |
| 3038 | `pub(crate) async fn import_frame(` | not pure (axum handler) |
| 3052 | `pub(crate) async fn media_debug_frame(` | not pure (axum handler) |

## Tests ported

- All pure inline tests in `src/media.rs` (URL shapes, credential/port refusal, HTML title/meta, entities, yt-dlp text fields, OCR planner math, frame rows/captures, all OCR collapse/token/repair/fixture tests, prompt tests) — ported or split between `pkg/mediatext/*_tests.blood` and `pkg/prompts/*_tests.blood`.
- `src/tests/media_pipeline.rs` pure tests (account_title family, resolve_duration/metadata_duration, cleaner_prompt family, evidence JSON round-trip/default, parse_transcript_segments) — ported to `caption_tests`, `jsonout_tests`, `builders_tests`, `helpers_tests`. I/O tests there (staged jobs, fake yt-dlp, probe ffmpeg, run_tool) are not pure and belong to the process/pipeline package.
- `src/tests/media.rs`: pure helpers `parse_debug_urls`, `valid_frame_file`, `valid_run_id`, `absorb_event` are left to the app/debugger package (can call `mediatext.canonical_social_url`); handler/db/tempdir tests are not pure.
- `src/tests/ai.rs`: pure tests for `route_prompt`, `prompt_link`, `system_recipe_prompt`, `retry_guidance`, `generation_search_mode`, `SearchMode`, prompt rules, `alteration_prompt` ports are in `pkg/prompts/*_tests.blood`; media prompt tests from media.rs are there too. `validate_generated`/`normalize_generated`/`parse_pi_response`/`strip_markdown_links` tests belong to f6-types; debugger and DB handler tests belong to the app.
