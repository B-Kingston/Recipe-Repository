#![allow(dead_code, unused_imports, unused_mut)]
use askama::Template;
use serde::{Deserialize, Serialize};
use std::alloc::{GlobalAlloc, Layout, System};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::time::Instant;


// ---------------------------------------------------------------------------
// Coverage counters for the instrumented Askama coverage build
// ---------------------------------------------------------------------------
const COV_MAX: usize = 4096;
static COV_HIT: [AtomicBool; COV_MAX] = [const { AtomicBool::new(false) }; COV_MAX];
static COV_NONE: [AtomicBool; COV_MAX] = [const { AtomicBool::new(false) }; COV_MAX];
static COV_ONE: [AtomicBool; COV_MAX] = [const { AtomicBool::new(false) }; COV_MAX];
static COV_MANY: [AtomicBool; COV_MAX] = [const { AtomicBool::new(false) }; COV_MAX];
#[allow(dead_code)]
pub fn cov(i: usize) -> u8 {
    if i < COV_MAX { COV_HIT[i].store(true, Ordering::Relaxed); }
    0
}
#[allow(dead_code)]
pub fn cov_empty(i: usize) -> u8 {
    if i < COV_MAX { COV_NONE[i].store(true, Ordering::Relaxed); }
    0
}
#[allow(dead_code)]
pub fn cov_last(i: usize, last_index: &usize) -> u8 {
    if i < COV_MAX {
        if *last_index == 0 { COV_ONE[i].store(true, Ordering::Relaxed); }
        else { COV_MANY[i].store(true, Ordering::Relaxed); }
    }
    0
}
fn cov_report() {
    for i in 0..COV_MAX {
        let h = COV_HIT[i].load(Ordering::Relaxed) as u8;
        let n = COV_NONE[i].load(Ordering::Relaxed) as u8;
        let o = COV_ONE[i].load(Ordering::Relaxed) as u8;
        let m = COV_MANY[i].load(Ordering::Relaxed) as u8;
        if h | n | o | m != 0 {
            println!("COV {i} hit={h} none={n} one={o} many={m}");
        }
    }
}

// ---------------------------------------------------------------------------
// Allocation counter (for timing/allocation proof)
// ---------------------------------------------------------------------------
struct Counting;
static ALLOCS: AtomicU64 = AtomicU64::new(0);
static ALLOC_BYTES: AtomicU64 = AtomicU64::new(0);
unsafe impl GlobalAlloc for Counting {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        ALLOCS.fetch_add(1, Ordering::Relaxed);
        ALLOC_BYTES.fetch_add(layout.size() as u64, Ordering::Relaxed);
        unsafe { System.alloc(layout) }
    }
    unsafe fn dealloc(&self, ptr: *mut u8, layout: Layout) {
        unsafe { System.dealloc(ptr, layout) }
    }
    unsafe fn realloc(&self, ptr: *mut u8, layout: Layout, new_size: usize) -> *mut u8 {
        ALLOCS.fetch_add(1, Ordering::Relaxed);
        ALLOC_BYTES.fetch_add(new_size as u64, Ordering::Relaxed);
        unsafe { System.realloc(ptr, layout, new_size) }
    }
}
#[global_allocator]
static GLOBAL: Counting = Counting;

// ---------------------------------------------------------------------------
// Real Askama structs copied from src/ (owned fields for JSON fixtures)
// ---------------------------------------------------------------------------

pub mod auth {
    use super::AccountMenu;
    use std::cell::RefCell;
    std::thread_local! {
        static MENU: RefCell<Option<AccountMenu>> = const { RefCell::new(None) };
    }
    pub fn set_account_menu(menu: Option<AccountMenu>) {
        MENU.with(|m| *m.borrow_mut() = menu);
    }
    pub fn account_menu() -> Option<AccountMenu> {
        MENU.with(|m| m.borrow().clone())
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MenuAccount {
    pub id: String,
    pub username: String,
    pub initial: String,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AccountMenu {
    pub username: String,
    pub initial: String,
    pub others: Vec<MenuAccount>,
    pub several_signed_in: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Recipe {
    pub id: String,
    pub title: String,
    pub description: String,
    pub servings: Option<i64>,
    pub serving_choices_json: String,
    pub prep_minutes: Option<i64>,
    pub cook_minutes: Option<i64>,
    pub chart_json: String,
    pub updated_at: String,
    pub plate_name: String,
    pub has_photo: bool,
    pub shared: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Source {
    pub title: String,
    pub url: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ViewBlock {
    pub id: String,
    pub position: i64,
    pub text: String,
    pub quantity: String,
    pub unit: String,
    pub optional: bool,
    pub editing: bool,
    pub shown_quantity: String,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ViewStep {
    pub block: ViewBlock,
    pub ingredients: Vec<String>,
    pub ingredients_text: String,
    pub moment: Option<MomentView>,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MomentView {
    pub label: String,
    pub source: String,
    pub stills: Vec<String>,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChartCell {
    pub step: usize,
    pub label: String,
    pub row: usize,
    pub span: usize,
    pub active: bool,
    pub dimmed: bool,
    pub href: String,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChartLeaf {
    pub label: String,
    pub row: usize,
    pub active: bool,
    pub dimmed: bool,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChartDetail {
    pub step: usize,
    pub text: String,
    pub additions: Vec<String>,
    pub timer_seconds: i64,
    pub previous_href: String,
    pub next_href: String,
    pub has_previous: bool,
    pub has_next: bool,
    pub moment: Option<MomentView>,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChartView {
    pub cells: Vec<ChartCell>,
    pub leaves: Vec<ChartLeaf>,
    pub unlinked: Vec<String>,
    pub detail: Option<ChartDetail>,
    pub step_count: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VersionListRow {
    pub version: i64,
    pub label: String,
    pub created_at: String,
    pub created_display: String,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DraftThumbView {
    pub index: usize,
    pub seconds: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ServesLink {
    pub serves: i64,
    pub active: bool,
    pub as_written: bool,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Scale {
    pub original: Option<i64>,
    pub serves: Option<i64>,
    pub factor: f64,
    pub query: String,
    pub options: Vec<i64>,
}
impl Scale {
    pub fn is_scaled(&self) -> bool { self.original != self.serves }
    pub fn page_query(&self) -> String {
        match self.query.strip_prefix('&') {
            Some(query) => format!("?{query}"),
            None => String::new(),
        }
    }
    pub fn choices(&self) -> Vec<i64> {
        let mut choices = self.options.clone();
        for extra in [self.original, self.serves].into_iter().flatten() {
            if !choices.contains(&extra) { choices.push(extra); }
        }
        choices.sort_unstable();
        choices
    }
    pub fn links(&self) -> Vec<ServesLink> {
        self.choices().into_iter().map(|serves| ServesLink {
            serves,
            active: self.serves == Some(serves),
            as_written: self.original == Some(serves),
        }).collect()
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FilingOption { pub slug: String, pub name: String }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FilingChoice { pub pinned: String, pub automatic: String, pub options: Vec<FilingOption> }
impl FilingChoice {
    pub fn shown(&self) -> String {
        self.options.iter().find(|o| o.slug == self.pinned)
            .map(|o| o.name.clone()).unwrap_or_else(|| self.automatic.clone())
    }
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Filing { pub folder: FilingChoice, pub cuisine: FilingChoice }
impl Filing {
    pub fn summary(&self) -> String {
        [self.folder.shown(), self.cuisine.shown()].into_iter()
            .filter(|name| !name.is_empty() && name != "Other")
            .collect::<Vec<_>>().join(" · ")
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProposalView {
    pub details: Vec<DetailChange>,
    pub ingredients: Vec<ItemChange>,
    pub steps: Vec<ItemChange>,
    pub summary: String,
    pub stale: bool,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DetailChange { pub name: String, pub before: String, pub after: String }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ItemChange {
    pub kind: String,
    pub place: String,
    pub words: Vec<Segment>,
    pub uses: Vec<Segment>,
    pub moved_from: String,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Segment { pub kind: String, pub text: String }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChatView {
    pub id: String,
    pub role: String,
    pub content: String,
    pub status: String,
    pub change_state: String,
    pub change_label: String,
    pub proposal: Option<ProposalView>,
    pub sources: Vec<Source>,
    #[serde(default)]
    pub offer: String,
    #[serde(default)]
    pub offer_state: String,
    pub time: String,
    pub kept: bool,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChatPanel {
    pub open: bool,
    pub messages: Vec<ChatView>,
    pub poll_state: String,
    pub notice: String,
    pub back: String,
    pub poll_url: String,
    pub max_question: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VersionChoice { pub value: String, pub label: String, pub selected: bool }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct NoteView {
    pub id: String,
    pub body: String,
    pub has_photo: bool,
    pub time: String,
    pub about: String,
    pub version_link: Option<i64>,
    pub from_chat: bool,
    pub choices: Vec<VersionChoice>,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct NotesPanel {
    pub recipe_id: String,
    pub notes: Vec<NoteView>,
    pub choices: Vec<VersionChoice>,
    pub fixed_version: Option<i64>,
    pub back: String,
    pub notice: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Member { pub id: String, pub username: String }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PendingInvite { pub id: String, pub email: String, pub expires: String }
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct GroupExtras { pub invite_link: String, pub invite_to: String, pub error: String }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GrantChoice { pub id: String, pub username: String, pub checked: bool }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GroupPanel {
    pub members: Vec<Member>,
    pub user_id: String,
    pub invites: Vec<PendingInvite>,
    pub mail_enabled: bool,
    pub notice: String,
    pub extras: GroupExtras,
    pub can_grant: bool,
    pub grants: Vec<GrantChoice>,
    pub received: Vec<GrantChoice>,
    pub uses_own_ai: bool,
}
impl GroupPanel {
    pub fn in_group(&self) -> bool { !self.members.is_empty() }
    pub fn shows_grant_form(&self) -> bool {
        !self.grants.is_empty() && (self.can_grant || self.grants.iter().any(|g| g.checked))
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairingView {
    pub code: String,
    pub url: String,
    pub base_url: String,
    pub svg_path: String,
    pub svg_size: usize,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DeviceView { pub id: String, pub name: String, pub created: String, pub last_sync: String }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DevicesPanel {
    pub devices: Vec<DeviceView>,
    pub pairing: Option<PairingView>,
    pub notice: String,
    pub error: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CloudKeyView { pub url: String, pub svg_path: String, pub svg_size: usize }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CloudDeviceView { pub name: String, pub last_seen: String, pub current: bool }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CloudPanel {
    pub stage: String,
    pub notice: String,
    pub error: String,
    pub email: String,
    pub status: String,
    pub status_error: bool,
    pub hub_notice: String,
    pub devices: Vec<CloudDeviceView>,
    pub devices_available: bool,
    pub guard_applies: bool,
    pub guard_message: String,
    pub key: Option<CloudKeyView>,
    pub has_passphrase: bool,
    pub key_warning: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EmailStatus { pub verified: String, pub pending: String }

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SelectOption { pub value: String, pub selected: bool }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EndpointRow {
    pub id: String,
    pub name: String,
    pub key_masked: String,
    pub web_search: bool,
    pub model: String,
    pub default_model: String,
    pub model_options: Vec<String>,
    pub selected: bool,
    pub auth_failed: bool,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProviderPreset {
    pub key: String,
    pub label: String,
    pub spec: String,
    pub base_url: String,
    pub default_model: String,
    pub custom: bool,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProviderPair { pub key: String, pub label: String }

fn serialize_pairs<S>(v: &Vec<(String, String)>, s: S) -> Result<S::Ok, S::Error>
where S: serde::Serializer {
    let wire: Vec<ProviderPair> = v.iter().map(|(k, l)| ProviderPair { key: k.clone(), label: l.clone() }).collect();
    serde::Serialize::serialize(&wire, s)
}
fn deserialize_pairs<'de, D>(d: D) -> Result<Vec<(String, String)>, D::Error>
where D: serde::Deserializer<'de> {
    let wire = <Vec<ProviderPair> as serde::Deserialize>::deserialize(d)?;
    Ok(wire.into_iter().map(|p| (p.key, p.label)).collect())
}

// ---------------------------------------------------------------------------
// Template structs
// ---------------------------------------------------------------------------
const RIM_TITLE_MAX: usize = 26;

#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "recipe.html")]
pub struct RecipeTemplate {
    pub recipe: Recipe,
    pub ingredients: Vec<ViewBlock>,
    pub steps: Vec<ViewStep>,
    pub sources: Vec<Source>,
    pub chart: ChartView,
    pub chart_view: bool,
    pub edit_meta: bool,
    pub has_photo: bool,
    pub thumb_state: String,
    pub can_pick_video_frames: bool,
    pub moments_pending: bool,
    pub can_find_moments: bool,
    pub thumb_options: Vec<DraftThumbView>,
    pub versions: Vec<VersionListRow>,
    pub active_version: i64,
    pub servings_value: String,
    pub prep_value: String,
    pub cook_value: String,
    pub chat: Option<ChatPanel>,
    pub notes: Option<NotesPanel>,
    pub scale: Scale,
    pub filing: Option<Filing>,
    pub shared_by: String,
    pub share: Option<bool>,
}

impl RecipeTemplate {
    fn read_only(&self) -> bool { !self.shared_by.is_empty() }
    fn plate_text(&self) -> String {
        if self.recipe.plate_name.is_empty() { plate_initial(&self.recipe.title) }
        else { self.recipe.plate_name.clone() }
    }
    fn plate_text_scale(&self) -> String {
        format!("{:.2}", plate_name_scale(&self.plate_text()))
    }
    fn rim_title(&self) -> String {
        let title = self.recipe.title.trim();
        if title.chars().count() > RIM_TITLE_MAX { return String::new(); }
        title.to_uppercase()
    }
    fn rim_facts(&self) -> String {
        let mut facts = Vec::new();
        if let Some(servings) = self.scale.serves { facts.push(format!("SERVES {servings}")); }
        let time = total_time(self.recipe.prep_minutes, self.recipe.cook_minutes);
        if !time.is_empty() { facts.push(time.to_uppercase()); }
        facts.join("  \u{2605}  ")
    }
}

fn total_time(prep_minutes: Option<i64>, cook_minutes: Option<i64>) -> String {
    let minutes = prep_minutes.unwrap_or(0).max(0) + cook_minutes.unwrap_or(0).max(0);
    match (minutes / 60, minutes % 60) {
        (0, 0) => String::new(),
        (0, rest) => format!("{rest} min"),
        (hours, 0) => format!("{hours} h"),
        (hours, rest) => format!("{hours} h {rest} min"),
    }
}
fn plate_initial(title: &str) -> String {
    title.chars().find(|c| c.is_alphanumeric()).map(|c| c.to_uppercase().collect()).unwrap_or_default()
}
fn plate_name_scale(name: &str) -> f32 {
    let longest = name.split_whitespace().map(|word| word.chars().count()).max().unwrap_or(0);
    if longest <= 1 { return 1.0; }
    (1.65 / (0.68 * longest as f32)).clamp(0.24, 0.62)
}

#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "settings.html")]
pub struct SettingsTemplate {
    pub shared_ai_owner: String,
    pub owns_shared_ai: bool,
    pub uses_shared_ai: bool,
    pub shared_ai_summary: String,
    pub ai_ready: bool,
    pub model_options: Vec<SelectOption>,
    pub claude_model_options: Vec<SelectOption>,
    pub effort_options: Vec<SelectOption>,
    pub codex_authorised: bool,
    pub codex_selected: bool,
    pub claude_authorised: bool,
    pub claude_selected: bool,
    pub endpoints: Vec<EndpointRow>,
    pub presets: Vec<ProviderPreset>,
    pub cleaner_configured: bool,
    pub cleaner_provider: String,
    pub ai_provider: String,
    pub cleaner_model: String,
    pub cleaner_model_options: Vec<SelectOption>,
    pub ai_notice: String,
    pub ai_error: String,
    pub cleaner_notice: String,
    pub moments_notice: String,
    pub chat_notice: String,
    pub web_search_notice: String,
    pub search_notice: String,
    pub account_notice: String,
    pub recovery_email: Option<EmailStatus>,
    #[serde(serialize_with = "serialize_pairs", deserialize_with = "deserialize_pairs")]
    pub web_search_providers: Vec<(String, String)>,
    pub web_search_label: String,
    pub web_search_key_masked: String,
    pub shared_web_search: String,
    pub step_moments: bool,
    pub measurement: String,
    pub units_notice: String,
    pub recipe_chat: bool,
    pub embeddings_configured: bool,
    pub search_choice: String,
    pub shared_search_bm25: bool,
    pub codex_refused: bool,
    pub claude_refused: bool,
    pub active_login_refused: bool,
    pub onboarding_skipped: bool,
    pub group: GroupPanel,
    pub devices: DevicesPanel,
    pub cloud: Option<CloudPanel>,
}

#[derive(Serialize, Deserialize, Clone)]
pub struct RecipeFixture {
    pub account_menu: Option<AccountMenu>,
    #[serde(flatten)]
    pub view: RecipeTemplate,
}
#[derive(Serialize, Deserialize, Clone)]
pub struct SettingsFixture {
    pub account_menu: Option<AccountMenu>,
    #[serde(flatten)]
    pub view: SettingsTemplate,
}

fn render_recipe_text(fx: &RecipeFixture) -> Result<String, String> {
    auth::set_account_menu(fx.account_menu.clone());
    fx.view.render().map_err(|e| e.to_string())
}
fn render_settings_text(fx: &SettingsFixture) -> Result<String, String> {
    auth::set_account_menu(fx.account_menu.clone());
    fx.view.render().map_err(|e| e.to_string())
}


// ---------------------------------------------------------------------------
// Remaining page structs (S5 full translation)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Block {
    pub id: String,
    pub section: String,
    pub position: i64,
    pub text: String,
    pub quantity: String,
    pub unit: String,
    pub optional: i64,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LibraryCard {
    pub id: String,
    pub title: String,
    pub description: String,
    pub servings: Option<i64>,
    pub prep_minutes: Option<i64>,
    pub cook_minutes: Option<i64>,
    pub has_thumbnail: bool,
    pub created_at: String,
    pub owner: String,
    pub ingredients: Vec<Block>,
    pub added: String,
}
impl LibraryCard {
    fn packed(&self) -> bool { self.ingredients.len() > 8 }
    fn phone_hidden(&self) -> usize { self.ingredients.len().saturating_sub(6) }
    fn serves(&self) -> String {
        match self.servings {
            Some(servings) if servings > 0 => format!("Serves {servings}"),
            _ => String::new(),
        }
    }
    fn total_time(&self) -> String {
        total_time(self.prep_minutes, self.cook_minutes)
    }
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Stack { pub slug: String, pub name: String, pub count: usize, pub titles: Vec<String>, pub more: usize }
impl Stack {
    fn layers(&self) -> usize { self.count.saturating_sub(1).min(2) }
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OpenFolder { pub shelf: String, pub name: String, pub slug: String }

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ModelUpdate { pub current: String, pub newer: String, pub rebuild: bool }

#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "home.html")]
pub struct HomeTemplate {
    pub recipes: Vec<LibraryCard>,
    pub query: String,
    pub results: bool,
    pub notice: String,
    pub view: String,
    pub in_group: bool,
    pub total: usize,
    pub stacks: Vec<Stack>,
    pub can_sort: bool,
    pub open_folder: Option<OpenFolder>,
    pub update: Option<ModelUpdate>,
}
#[derive(Serialize, Deserialize, Clone)]
pub struct HomeFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: HomeTemplate }

#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "setup.html")]
pub struct SetupTemplate { pub error: String, pub username: String }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "login.html")]
pub struct LoginTemplate {
    pub error: String, pub username: String, pub next: String, pub adding: bool, pub forgot: bool, pub notice: String,
}
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "account_new.html")]
pub struct NewAccountTemplate { pub error: String, pub username: String }
#[derive(Serialize, Deserialize, Clone)]
pub struct AccountNewFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: NewAccountTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "password_reset.html")]
pub struct ResetPasswordTemplate { pub error: String }
#[derive(Serialize, Deserialize, Clone)]
pub struct PasswordResetFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: ResetPasswordTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "account_delete.html")]
pub struct DeleteAccountTemplate { pub username: String, pub sharing: Vec<String> }
#[derive(Serialize, Deserialize, Clone)]
pub struct AccountDeleteFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: DeleteAccountTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "invite.html")]
pub struct InviteTemplate {
    pub token: String, pub inviter: String, pub state: String, pub viewer: String, pub error: String,
    pub username: String, pub recovery: bool, pub email: String,
}
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "recovery.html")]
pub struct RecoveryTemplate { pub state: String, pub token: String, pub error: String }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "email.html")]
pub struct EmailTemplate { pub status: EmailStatus, pub email: String, pub error: String }
#[derive(Serialize, Deserialize, Clone)]
pub struct EmailFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: EmailTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "display.html")]
pub struct DisplayTemplate { pub mode: String, pub kindle: bool, pub saved: bool }
#[derive(Serialize, Deserialize, Clone)]
pub struct DisplayFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: DisplayTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "library_data.html")]
pub struct LibraryDataTemplate { pub total: usize, pub notice: String, pub errors: Vec<String> }
#[derive(Serialize, Deserialize, Clone)]
pub struct LibraryDataFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: LibraryDataTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "error.html")]
pub struct ErrorTemplate { pub heading: String, pub message: String, pub settings_link: bool }
#[derive(Serialize, Deserialize, Clone)]
pub struct ErrorFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: ErrorTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "draft_expired.html")]
pub struct DraftExpiredTemplate {}
#[derive(Serialize, Deserialize, Clone)]
pub struct DraftExpiredFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: DraftExpiredTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "delete.html")]
pub struct DeleteTemplate { pub recipe: Recipe }
#[derive(Serialize, Deserialize, Clone)]
pub struct DeleteFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: DeleteTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "add_recipe.html")]
pub struct AddRecipeTemplate {
    pub error: String, pub guidance: String, pub search_grounding: bool, pub prompt: String,
    pub use_description: bool, pub use_audio: bool, pub use_ocr: bool, pub cleaner_configured: bool,
}
#[derive(Serialize, Deserialize, Clone)]
pub struct AddRecipeFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: AddRecipeTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "codex_authorise.html")]
pub struct CodexAuthoriseTemplate {
    pub flow_id: String, pub user_code: String, pub verification_uri: String, pub interval_seconds: u64,
    pub expires_seconds: i64, pub onboarding: bool, pub failed: bool, pub message: String, pub notice: String,
}
#[derive(Serialize, Deserialize, Clone)]
pub struct CodexAuthoriseFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: CodexAuthoriseTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "claude_authorise.html")]
pub struct ClaudeAuthoriseTemplate {
    pub flow_id: String, pub url: String, pub expires_minutes: u64, pub error: String, pub onboarding: bool,
}
#[derive(Serialize, Deserialize, Clone)]
pub struct ClaudeAuthoriseFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: ClaudeAuthoriseTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "onboarding.html")]
pub struct OnboardingTemplate {
    pub view: String, pub success_kind: String, pub active_summary: String, pub active_provider: String,
    pub ai_ready: bool, pub codex_authorised: bool, pub codex_refused: bool, pub claude_authorised: bool,
    pub claude_refused: bool, pub api_key_active: bool, pub endpoint_count: usize, pub shared_ai_owner: String,
    pub presets: Vec<ProviderPreset>, pub selected_preset: String, pub custom_base_url: String,
    pub custom_model: String, pub notice: String, pub error: String,
}
#[derive(Serialize, Deserialize, Clone)]
pub struct OnboardingFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: OnboardingTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "media_debug.html")]
pub struct MediaDebugTemplate { pub error: String, pub urls_value: String, pub runs: Vec<MediaDebugRunRow> }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MediaDebugRunRow { pub id: String, pub url_count: usize, pub finished: bool, pub age_minutes: i64 }
#[derive(Serialize, Deserialize, Clone)]
pub struct MediaDebugFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: MediaDebugTemplate }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MediaDebugCaptureView {
    pub seconds: u64, pub image_url: Option<String>, pub raw: String, pub cleaned: Option<String>, pub card: Option<usize>,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MediaDebugCardView { pub seconds: u64, pub text: String, pub kept: bool }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DebugUrlView {
    pub source_url: String, pub status: String, pub title: String, pub description: String,
    pub duration_seconds: Option<u64>, pub transcript: String, pub cleaned_recipe_text: String,
    pub warnings: Vec<String>, pub error_message: String, pub error_settings: bool,
    pub captures: Vec<MediaDebugCaptureView>, pub cards: Vec<MediaDebugCardView>,
}
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "media_debug_run.html")]
pub struct MediaDebugRunTemplate { pub run_id: String, pub finished: bool, pub urls: Vec<DebugUrlView> }
#[derive(Serialize, Deserialize, Clone)]
pub struct MediaDebugRunFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: MediaDebugRunTemplate }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ImportSourceView { pub key: String, pub label: String, pub state: String, pub detail: String }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "media_import_run.html")]
pub struct MediaImportRunTemplate {
    pub run_id: String, pub finished: bool, pub draft_url: Option<String>, pub use_description: bool,
    pub use_audio: bool, pub use_ocr: bool, pub evidence: DebugUrlView, pub sources: Vec<ImportSourceView>,
    pub retry_url: String,
}
#[derive(Serialize, Deserialize, Clone)]
pub struct MediaImportRunFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: MediaImportRunTemplate }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Ingredient { pub name: String, pub quantity: String, pub unit: String, pub optional: bool }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct IngredientUse { pub ingredient: usize, pub amount: String }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GeneratedStep {
    pub text: String, pub chart_label: String,
    pub timer_seconds: i64,
    pub ingredient_uses: Vec<IngredientUse>,
    pub input_steps: Vec<usize>,
    pub ingredients: Vec<String>,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GeneratedRecipe {
    pub title: String, pub plate_name: String, pub description: String,
    pub prep_minutes: i64, pub cook_minutes: i64,
    pub servings: i64, pub serving_choices: Vec<i64>,
    pub ingredients: Vec<Ingredient>, pub steps: Vec<GeneratedStep>,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TranscriptSegment { pub start_seconds: f64, pub end_seconds: f64, pub text: String }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OcrSnippet { pub timestamp_seconds: u64, pub text: String }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MediaEvidence {
    pub source_url: String, pub title: String, pub description: String, pub duration_seconds: Option<u64>,
    pub audio_transcript: String, pub audio_segments: Vec<TranscriptSegment>, pub ocr: Vec<OcrSnippet>,
    pub warnings: Vec<String>, pub cleaned_recipe_text: String,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SnapshotIngredient { pub name: String, pub quantity: String, pub unit: String, pub optional: bool }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SnapshotStep { pub text: String, pub ingredients: Vec<String> }
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RecipeSnapshot {
    pub schema_version: u8, pub title: String,
    pub plate_name: Option<String>, pub description: String, pub servings: Option<i64>,
    pub prep_minutes: Option<i64>, pub cook_minutes: Option<i64>,
    pub ingredients: Vec<SnapshotIngredient>, pub steps: Vec<SnapshotStep>,
}
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "draft.html")]
pub struct DraftTemplate {
    pub id: String, pub recipe: GeneratedRecipe, pub sources: Vec<Source>,
    pub evidence: Option<MediaEvidence>, pub thumbs: Vec<DraftThumbView>,
    pub step_moments: Vec<Option<MomentView>>, pub error: String, pub prompt: String,
}
#[derive(Serialize, Deserialize, Clone)]
pub struct DraftFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: DraftTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "version.html")]
pub struct VersionTemplate {
    pub recipe: Recipe, pub version: i64, pub label: String, pub created_at: String,
    pub created_display: String, pub snapshot: RecipeSnapshot, pub servings_value: String,
    pub prep_value: String, pub cook_value: String, pub versions: Vec<VersionListRow>,
    pub active_version: i64, pub notes: NotesPanel,
}
impl VersionTemplate {
    fn is_newest(&self) -> bool {
        self.versions.first().is_some_and(|row| row.version == self.version)
    }
}
#[derive(Serialize, Deserialize, Clone)]
pub struct VersionFixture { pub account_menu: Option<AccountMenu>, #[serde(flatten)] pub page: VersionTemplate }
#[derive(Template, Serialize, Deserialize, Clone)]
#[template(path = "recipe_chat_fragment.html")]
pub struct RecipeChatFragmentTemplate { pub recipe: Recipe, pub chat: ChatPanel }

// ---------------------------------------------------------------------------
// Fixture generation
// ---------------------------------------------------------------------------
fn source(title: &str, url: &str) -> Source {
    Source { title: title.into(), url: url.into() }
}
fn choice(value: &str, label: &str, selected: bool) -> VersionChoice {
    VersionChoice { value: value.into(), label: label.into(), selected }
}
fn block(id: &str, position: i64, text: &str) -> ViewBlock {
    ViewBlock {
        id: id.into(),
        position,
        text: text.into(),
        quantity: "200".into(),
        unit: "g".into(),
        optional: false,
        editing: false,
        shown_quantity: "200 g".into(),
    }
}
fn moment(label: &str) -> MomentView {
    MomentView {
        label: label.into(),
        source: "spoken".into(),
        stills: vec!["/recipes/r1/still/12".into(), "/recipes/r1/still/13".into()],
    }
}
fn select_option(value: &str, selected: bool) -> SelectOption {
    SelectOption { value: value.into(), selected }
}
fn base_recipe() -> RecipeFixture {
    RecipeFixture {
        account_menu: Some(AccountMenu {
            username: "alice".into(),
            initial: "A".into(),
            others: vec![
                MenuAccount { id: "u2".into(), username: "bob".into(), initial: "B".into() },
            ],
            several_signed_in: true,
        }),
        view: RecipeTemplate {
            recipe: Recipe {
                id: "r1".into(),
                title: "Lemon Pancakes".into(),
                description: "Fluffy <pancakes> & maple \"syrup\"".into(),
                servings: Some(4),
                serving_choices_json: "[]".into(),
                prep_minutes: Some(10),
                cook_minutes: Some(25),
                chart_json: "{}".into(),
                updated_at: "2026-01-01T00:00:00Z".into(),
                plate_name: "Pancakes".into(),
                has_photo: true,
                shared: false,
            },
            ingredients: vec![block("b1", 0, "plain flour"), block("b2", 1, "milk")],
            steps: vec![
                ViewStep {
                    block: block("s1", 0, "Whisk the eggs."),
                    ingredients: vec!["2 eggs".into()],
                    ingredients_text: "2 eggs".into(),
                    moment: Some(moment("0:12")),
                },
                ViewStep {
                    block: block("s2", 1, "Cook until golden."),
                    ingredients: vec![],
                    ingredients_text: "".into(),
                    moment: None,
                },
            ],
            sources: vec![source("Original recipe", "https://example.com/recipe?a=1&b=2")],
            chart: ChartView {
                cells: vec![
                    ChartCell { step: 0, label: "Whisk".into(), row: 0, span: 2, active: true, dimmed: false, href: "/recipes/r1?view=chart&step=1".into() },
                    ChartCell { step: 1, label: "Cook".into(), row: 1, span: 1, active: false, dimmed: true, href: "/recipes/r1?view=chart&step=2".into() },
                ],
                leaves: vec![
                    ChartLeaf { label: "Eggs".into(), row: 0, active: true, dimmed: false },
                    ChartLeaf { label: "Flour".into(), row: 1, active: false, dimmed: true },
                ],
                unlinked: vec!["salt".into()],
                detail: Some(ChartDetail {
                    step: 1,
                    text: "Whisk the eggs into the flour.".into(),
                    additions: vec!["2 eggs".into(), "200 g flour".into()],
                    timer_seconds: 125,
                    previous_href: "/recipes/r1?view=chart&step=1".into(),
                    next_href: "/recipes/r1?view=chart&step=2".into(),
                    has_previous: true,
                    has_next: false,
                    moment: Some(moment("0:12")),
                }),
                step_count: 2,
            },
            chart_view: false,
            edit_meta: false,
            has_photo: true,
            thumb_state: "idle".into(),
            can_pick_video_frames: true,
            moments_pending: false,
            can_find_moments: true,
            thumb_options: vec![
                DraftThumbView { index: 0, seconds: 3 },
                DraftThumbView { index: 1, seconds: 7 },
            ],
            versions: vec![
                VersionListRow { version: 2, label: "Less salt".into(), created_at: "2026-01-01T00:00:00Z".into(), created_display: "1 Jan 2026, 00:00".into() },
                VersionListRow { version: 1, label: "First try".into(), created_at: "2025-12-31T00:00:00Z".into(), created_display: "31 Dec 2025, 00:00".into() },
            ],
            active_version: 0,
            servings_value: "4".into(),
            prep_value: "10".into(),
            cook_value: "25".into(),
            chat: Some(ChatPanel {
                open: true,
                messages: vec![
                    ChatView { id: "m1".into(), role: "user".into(), content: "Can I use oat milk?".into(), status: "done".into(), change_state: "".into(), change_label: "".into(), proposal: None, sources: vec![], offer: "".into(), offer_state: "".into(), time: "1 Jan".into(), kept: false },
                    ChatView { id: "m2".into(), role: "change".into(), content: "Saved: less salt".into(), status: "done".into(), change_state: "".into(), change_label: "".into(), proposal: None, sources: vec![], offer: "".into(), offer_state: "".into(), time: "1 Jan".into(), kept: false },
                    ChatView { id: "m3".into(), role: "assistant".into(), content: "Yes, use oat milk.".into(), status: "done".into(), change_state: "ready".into(), change_label: "Reduce sugar".into(), proposal: Some(ProposalView {
                        details: vec![DetailChange { name: "Servings".into(), before: "4".into(), after: "6".into() }],
                        ingredients: vec![ItemChange { kind: "changed".into(), place: "".into(), words: vec![Segment { kind: "same".into(), text: "Use".into() }, Segment { kind: "del".into(), text: "sugar".into() }, Segment { kind: "ins".into(), text: "honey".into() }], uses: vec![Segment { kind: "ins".into(), text: "1 tbsp honey".into() }], moved_from: "".into() }],
                        steps: vec![ItemChange { kind: "moved".into(), place: "Step 2".into(), words: vec![Segment { kind: "same".into(), text: "Cook".into() }], uses: vec![], moved_from: "was step 3".into() }],
                        summary: "1 ingredient · 1 step".into(),
                        stale: false,
                    }), sources: vec![source("Milk guide", "https://example.org/milk")], offer: "".into(), offer_state: "".into(), time: "1 Jan".into(), kept: false },
                ],
                poll_state: "m3".into(),
                notice: "Kept in this recipe's notes.".into(),
                back: "/recipes/r1".into(),
                poll_url: "/recipes/r1/chat?back=%2Frecipes%2Fr1".into(),
                max_question: 500,
            }),
            notes: Some(NotesPanel {
                recipe_id: "r1".into(),
                notes: vec![NoteView {
                    id: "n1".into(), body: "Too salty".into(), has_photo: true, time: "1 Jan 2026, 00:00".into(),
                    about: "About v1 · First try".into(), version_link: Some(1), from_chat: true,
                    choices: vec![choice("", "The whole recipe", false), choice("current", "This version", true)],
                }],
                choices: vec![choice("", "The whole recipe", true), choice("current", "This version", false)],
                fixed_version: None,
                back: "/recipes/r1".into(),
                notice: "".into(),
            }),
            scale: Scale { original: Some(4), serves: Some(6), factor: 1.5, query: "&serves=6".into(), options: vec![2, 3, 4, 5, 6] },
            filing: Some(Filing {
                folder: FilingChoice { pinned: "dinner".into(), automatic: "Desserts".into(), options: vec![
                    FilingOption { slug: "dinner".into(), name: "Dinner".into() },
                    FilingOption { slug: "dessert".into(), name: "Dessert".into() },
                ] },
                cuisine: FilingChoice { pinned: "".into(), automatic: "Other".into(), options: vec![
                    FilingOption { slug: "french".into(), name: "French".into() },
                    FilingOption { slug: "other".into(), name: "Other".into() },
                ] },
            }),
            shared_by: "".into(),
            share: Some(false),
        },
    }
}

fn base_settings() -> SettingsFixture {
    SettingsFixture {
        account_menu: Some(AccountMenu {
            username: "alice".into(),
            initial: "A".into(),
            others: vec![MenuAccount { id: "u2".into(), username: "bob".into(), initial: "B".into() }],
            several_signed_in: true,
        }),
        view: SettingsTemplate {
            shared_ai_owner: "".into(),
            owns_shared_ai: false,
            uses_shared_ai: false,
            shared_ai_summary: "Claude (Pro/Max) · claude-sonnet-5-5".into(),
            ai_ready: true,
            model_options: vec![select_option("gpt-6-sol", false), select_option("gpt-6.1-sol", true)],
            claude_model_options: vec![select_option("claude-sonnet-5-5", true), select_option("claude-opus-5-5", false)],
            effort_options: vec![select_option("low", true), select_option("medium", false), select_option("high", false)],
            codex_authorised: true,
            codex_selected: true,
            claude_authorised: true,
            claude_selected: false,
            endpoints: vec![EndpointRow {
                id: "ep1".into(), name: "Local ollama".into(), key_masked: "sk-…1234".into(), web_search: false,
                model: "llama3".into(), default_model: "llama3.3".into(), model_options: vec!["llama3".into(), "qwen".into()],
                selected: false, auth_failed: false,
            }],
            presets: vec![
                ProviderPreset { key: "openai".into(), label: "OpenAI".into(), spec: "openai".into(), base_url: "".into(), default_model: "gpt-5.6".into(), custom: false },
                ProviderPreset { key: "openai-compatible".into(), label: "Other server".into(), spec: "openai-compatible".into(), base_url: "".into(), default_model: "".into(), custom: true },
            ],
            cleaner_configured: true,
            cleaner_provider: "".into(),
            ai_provider: "pi".into(),
            cleaner_model: "".into(),
            cleaner_model_options: vec![select_option("gpt-6-sol", false)],
            ai_notice: "Saved.".into(),
            ai_error: "".into(),
            cleaner_notice: "".into(),
            moments_notice: "".into(),
            chat_notice: "".into(),
            web_search_notice: "".into(),
            search_notice: "".into(),
            account_notice: "".into(),
            recovery_email: Some(EmailStatus { verified: "a@example.com".into(), pending: "b@example.com".into() }),
            web_search_providers: vec![("brave".into(), "Brave Search".into()), ("exa".into(), "Exa".into())],
            web_search_label: "Brave Search".into(),
            web_search_key_masked: "BSA…9999".into(),
            shared_web_search: "".into(),
            step_moments: true,
            measurement: "metric".into(),
            units_notice: "".into(),
            recipe_chat: true,
            embeddings_configured: true,
            search_choice: "embeddings".into(),
            shared_search_bm25: false,
            codex_refused: false,
            claude_refused: true,
            active_login_refused: false,
            onboarding_skipped: false,
            group: GroupPanel {
                members: vec![Member { id: "u1".into(), username: "alice".into() }, Member { id: "u2".into(), username: "bob".into() }],
                user_id: "u1".into(),
                invites: vec![PendingInvite { id: "i1".into(), email: "c@example.com".into(), expires: "8 Jan 2026".into() }],
                mail_enabled: true,
                notice: "Invite sent.".into(),
                extras: GroupExtras { invite_link: "".into(), invite_to: "".into(), error: "".into() },
                can_grant: true,
                grants: vec![GrantChoice { id: "u2".into(), username: "bob".into(), checked: true }],
                received: vec![GrantChoice { id: "u2".into(), username: "bob".into(), checked: true }],
                uses_own_ai: true,
            },
            devices: DevicesPanel {
                devices: vec![DeviceView { id: "d1".into(), name: "Pixel".into(), created: "1 Jan 2026".into(), last_sync: "2 Jan 2026".into() }],
                pairing: Some(PairingView { code: "0421".into(), url: "rrhub:1:https://hub.example#0421".into(), base_url: "https://hub.example".into(), svg_path: "M0 0h10v10z".into(), svg_size: 240 }),
                notice: "".into(),
                error: "".into(),
            },
            cloud: Some(CloudPanel {
                stage: "linked".into(),
                notice: "Synced.".into(),
                error: "".into(),
                email: "a@example.com".into(),
                status: "Up to date".into(),
                status_error: false,
                hub_notice: "".into(),
                devices: vec![CloudDeviceView { name: "Laptop".into(), last_seen: "today".into(), current: true }],
                devices_available: true,
                guard_applies: false,
                guard_message: "Set a passphrase.".into(),
                key: Some(CloudKeyView { url: "rrhub:1:key#abc".into(), svg_path: "M0 0h5v5z".into(), svg_size: 120 }),
                has_passphrase: true,
                key_warning: "Keep the key safe.".into(),
            }),
        },
    }
}

fn hostile(s: &str) -> String { s.to_string() }
fn hostile_values() -> Vec<String> {
    vec![
        "plain".into(),
        "a\"b'c<d>e&f".into(),
        "line1\nline2\r\nline3".into(),
        "emoji 🍳🥞 and asc".into(),
        "bidi \u{202E}evil\u{202C} end".into(),
        "javascript:alert(1)".into(),
        " javascript:alert(2)".into(),
        "JaVaScRiPt:alert(3)".into(),
        "data:text/html,<script>alert(1)</script>".into(),
        "/ok/path?a=1&b=2#frag".into(),
        "https://example.com/a b?q=x y&z=%22".into(),
        "100% done".into(),
        "nul\u{0000}byte".into(),
        "   ".into(),
        "".into(),
        "&amp; &#38; &quot;".into(),
        "\u{2028}\u{2029}".into(),
    ]
}

fn make_recipe_fixtures() -> Vec<RecipeFixture> {
    let mut out = Vec::new();
    // Systematic branch matrix: combine important flags.
    for read_only in [false, true] {
        for has_photo in [false, true] {
            for chart_view in [false, true] {
                for edit_meta in [false, true] {
                    for shared in [false, true] {
                        let mut fx = base_recipe();
                        if read_only { fx.view.shared_by = "bob".into(); }
                        fx.view.has_photo = has_photo;
                        fx.view.recipe.has_photo = has_photo;
                        fx.view.chart_view = chart_view;
                        fx.view.edit_meta = edit_meta;
                        fx.view.share = if shared { Some(true) } else { None };
                        out.push(fx);
                    }
                }
            }
        }
    }
    // 32 fixtures above already. More branch-specific fixtures:
    let mut variants: Vec<Box<dyn Fn(&mut RecipeFixture)>> = Vec::new();
    variants.push(Box::new(|f| { f.view.thumb_state = "pending".into(); }));
    variants.push(Box::new(|f| { f.view.thumb_state = "choosing".into(); }));
    variants.push(Box::new(|f| { f.view.thumb_options.clear(); }));
    variants.push(Box::new(|f| { f.view.can_pick_video_frames = false; }));
    variants.push(Box::new(|f| { f.view.moments_pending = true; }));
    variants.push(Box::new(|f| { f.view.moments_pending = false; f.view.can_find_moments = false; }));
    variants.push(Box::new(|f| { f.view.chat = None; }));
    variants.push(Box::new(|f| { f.view.chat.as_mut().unwrap().open = false; }));
    variants.push(Box::new(|f| { f.view.chat.as_mut().unwrap().messages.clear(); }));
    variants.push(Box::new(|f| { f.view.chat.as_mut().unwrap().poll_state.clear(); }));
    variants.push(Box::new(|f| { f.view.chat.as_mut().unwrap().messages.clear(); f.view.chat.as_mut().unwrap().open = true; }));
    variants.push(Box::new(|f| {
        let chat = f.view.chat.as_mut().unwrap();
        let base = chat.messages[2].clone();
        let mut offered = base.clone(); offered.offer = "Make it vegan".into(); offered.offer_state = "offer".into();
        let mut undo = offered.clone(); undo.offer_state = "undo".into();
        let mut working = offered.clone(); working.offer_state = "working".into();
        let mut changed = offered.clone(); changed.offer_state = "changed".into();
        let mut other = offered.clone(); other.offer = "Scale to 6".into(); other.offer_state = "offer".into();
        chat.messages = vec![offered, undo, working, changed, other, base];
        chat.poll_state.clear();
    }));
    variants.push(Box::new(|f| { f.view.notes = None; }));
    variants.push(Box::new(|f| { f.view.filing = None; }));
    variants.push(Box::new(|f| { f.view.scale.original = None; f.view.scale.serves = None; f.view.scale.query.clear(); }));
    variants.push(Box::new(|f| { f.view.scale.serves = f.view.scale.original; f.view.scale.query.clear(); }));
    variants.push(Box::new(|f| { f.view.versions.clear(); }));
    variants.push(Box::new(|f| { f.view.active_version = 2; }));
    variants.push(Box::new(|f| { f.view.recipe.plate_name.clear(); f.view.recipe.title = "  ".into(); }));
    variants.push(Box::new(|f| { f.view.recipe.title = "A very long recipe title that exceeds the rim limit".into(); }));
    variants.push(Box::new(|f| { f.view.recipe.description.clear(); f.view.view_empty(); }));
    variants.push(Box::new(|f| { f.view.ingredients.clear(); f.view.steps.clear(); }));
    variants.push(Box::new(|f| { f.view.chart.leaves.clear(); f.view.chart.unlinked.clear(); f.view.chart.cells.clear(); }));
    variants.push(Box::new(|f| {
        f.view.chart.detail = None;
        f.view.chart.step_count = 0;
        f.view.scale.original = None;
        f.view.scale.serves = None;
        f.view.recipe.prep_minutes = None;
        f.view.recipe.cook_minutes = None;
        f.view.prep_value.clear();
        f.view.cook_value.clear();
        f.view.recipe.servings = None;
    }));
    variants.push(Box::new(|f| {
        let d = f.view.chart.detail.as_mut().unwrap();
        d.timer_seconds = 5;
        d.additions.clear();
        d.moment = None;
        d.has_previous = false;
        d.has_next = true;
    }));
    variants.push(Box::new(|f| { f.view.chart.detail.as_mut().unwrap().timer_seconds = 0; }));
    variants.push(Box::new(|f| { f.view.moments_pending = true; f.view.chat = None; f.view.notes = None; }));
    variants.push(Box::new(|f| { f.view.steps[0].moment = None; f.view.steps[0].ingredients.clear(); }));
    variants.push(Box::new(|f| { f.view.sources.clear(); }));
    variants.push(Box::new(|f| { f.account_menu = None; }));
    variants.push(Box::new(|f| { f.account_menu.as_mut().unwrap().others.clear(); f.account_menu.as_mut().unwrap().several_signed_in = false; }));
    variants.push(Box::new(|f| {
        // All chat change states
        let chat = f.view.chat.as_mut().unwrap();
        let mut base = chat.messages[2].clone();
        base.change_state = "applied".into(); base.proposal = None;
        let mut second = base.clone(); second.change_state = "discarded".into();
        let mut third = base.clone(); third.change_state = "failed".into();
        let mut fourth = base.clone(); fourth.change_state = "ready".into(); fourth.proposal = None;
        let mut fifth = base.clone(); fifth.change_state = "ready".into(); fifth.proposal = Some(ProposalView { details: vec![], ingredients: vec![], steps: vec![], summary: "x".into(), stale: true });
        let mut sixth = base.clone(); sixth.change_state = "ready".into(); sixth.proposal = Some(ProposalView { details: vec![], ingredients: vec![], steps: vec![], summary: "y".into(), stale: false });
        chat.messages = vec![base, second, third, fourth, fifth, sixth];
        chat.poll_state.clear();
    }));
    variants.push(Box::new(|f| {
        let chat = f.view.chat.as_mut().unwrap();
        let mut pending = chat.messages[2].clone();
        pending.status = "pending".into(); pending.change_state = "".into(); pending.proposal = None;
        let mut failed = pending.clone(); failed.status = "failed".into(); failed.content = "boom".into();
        let mut needs = failed.clone(); needs.status = "needs_settings".into();
        let mut kept = chat.messages[2].clone(); kept.kept = true; kept.change_state = "".into(); kept.proposal = None; kept.sources.clear();
        chat.messages = vec![pending, failed, needs, kept];
        chat.poll_state = "pending".into();
    }));
    variants.push(Box::new(|f| { f.view.chat.as_mut().unwrap().messages.clear(); f.view.chat.as_mut().unwrap().open = true; f.view.chat.as_mut().unwrap().poll_state = "x".into(); }));
    variants.push(Box::new(|f| { f.view.notes.as_mut().unwrap().fixed_version = Some(2); f.view.notes.as_mut().unwrap().notes.clear(); }));
    variants.push(Box::new(|f| { f.view.notes.as_mut().unwrap().notes[0].has_photo = false; f.view.notes.as_mut().unwrap().notes[0].version_link = None; f.view.notes.as_mut().unwrap().notes[0].body.clear(); }));
    variants.push(Box::new(|f| { f.view.filing.as_mut().unwrap().folder.automatic.clear(); f.view.filing.as_mut().unwrap().cuisine.pinned = "french".into(); f.view.filing.as_mut().unwrap().cuisine.automatic = "".into(); }));
    variants.push(Box::new(|f| { f.view.scale.original = Some(4); f.view.scale.serves = Some(6); f.view.scale.options = vec![4, 6]; }));
    // Additional branch-coverage fixtures.
    variants.push(Box::new(|f| {
        f.view.recipe.title = "A title longer than twenty-six characters".into();
        f.view.scale.original = None; f.view.scale.serves = None; f.view.scale.query.clear();
        f.view.recipe.prep_minutes = None; f.view.recipe.cook_minutes = None;
        f.view.recipe.servings = None; f.view.prep_value.clear(); f.view.cook_value.clear();
    }));
    variants.push(Box::new(|f| { f.view.chart_view = true; f.view.chart.detail = None; f.view.chart.step_count = 2; }));
    variants.push(Box::new(|f| { f.view.prep_value.clear(); }));
    variants.push(Box::new(|f| { f.view.cook_value.clear(); }));
    variants.push(Box::new(|f| {
        f.view.filing.as_mut().unwrap().folder.pinned.clear();
        f.view.filing.as_mut().unwrap().folder.automatic.clear();
        f.view.filing.as_mut().unwrap().folder.options.clear();
        f.view.filing.as_mut().unwrap().cuisine.pinned.clear();
        f.view.filing.as_mut().unwrap().cuisine.automatic.clear();
        f.view.filing.as_mut().unwrap().cuisine.options.clear();
    }));
    variants.push(Box::new(|f| {
        f.view.ingredients[0].optional = true;
        f.view.ingredients[0].editing = true;
        f.view.steps[0].block.editing = true;
    }));
    variants.push(Box::new(|f| {
        f.view.sources.push(source("Second", "https://example.net/two"));
    }));
    variants.push(Box::new(|f| { f.view.sources[0].title.clear(); }));
    variants.push(Box::new(|f| {
        let chat = f.view.chat.as_mut().unwrap();
        let extra_src = chat.messages[2].sources[0].clone();
        chat.messages[2].sources.push(extra_src);
        chat.messages[2].change_state = "ready".into();
        chat.messages[2].proposal = Some(ProposalView {
            details: vec![],
            ingredients: vec![
                ItemChange { kind: "added".into(), place: "".into(), words: vec![Segment { kind: "ins".into(), text: "new".into() }], uses: vec![], moved_from: "".into() },
                ItemChange { kind: "removed".into(), place: "".into(), words: vec![Segment { kind: "del".into(), text: "old".into() }], uses: vec![Segment { kind: "del".into(), text: "1 egg".into() }], moved_from: "".into() },
                ItemChange { kind: "changed".into(), place: "".into(), words: vec![Segment { kind: "same".into(), text: "a".into() }, Segment { kind: "del".into(), text: "b".into() }, Segment { kind: "ins".into(), text: "c".into() }], uses: vec![Segment { kind: "same".into(), text: "1 cup".into() }, Segment { kind: "ins".into(), text: "2 tbsp".into() }], moved_from: "".into() },
            ],
            steps: vec![ItemChange { kind: "moved".into(), place: "Step 2".into(), words: vec![Segment { kind: "same".into(), text: "Cook".into() }], uses: vec![Segment { kind: "del".into(), text: "salt".into() }], moved_from: "".into() }],
            summary: "3 ingredients · 1 step".into(),
            stale: false,
        });
    }));
    variants.push(Box::new(|f| { f.view.notes.as_mut().unwrap().notes[0].from_chat = false; }));
    variants.push(Box::new(|f| { f.view.steps[0].moment.as_mut().unwrap().stills.clear(); }));
    variants.push(Box::new(|f| { f.view.chart.detail.as_mut().unwrap().timer_seconds = 190; }));
    for v in variants {
        let mut fx = base_recipe();
        v(&mut fx);
        out.push(fx);
    }
    // Random-ish hostile text across many dynamic fields, deterministic.
    let vals = hostile_values();
    for i in 0..32 {
        let mut fx = base_recipe();
        let a = &vals[i % vals.len()];
        let b = &vals[(i * 3 + 1) % vals.len()];
        let c = &vals[(i * 5 + 2) % vals.len()];
        fx.view.recipe.title = hostile(a);
        fx.view.recipe.description = hostile(b);
        fx.view.recipe.plate_name = hostile(c);
        fx.view.recipe.id = if i % 4 == 0 { "r1".into() } else { format!("r-{}-{}", i, c) };
        fx.view.shared_by = if i % 5 == 0 { hostile(a) } else { "".into() };
        fx.view.recipe.serving_choices_json = hostile(a);
        fx.view.recipe.chart_json = hostile(b);
        fx.view.recipe.updated_at = hostile(c);
        fx.view.servings_value = hostile(a);
        fx.view.prep_value = hostile(b);
        fx.view.cook_value = hostile(c);
        fx.view.chat.as_mut().unwrap().notice = hostile(a);
        fx.view.chat.as_mut().unwrap().back = if i % 3 == 0 { hostile(b) } else { "/recipes/r1".into() };
        fx.view.chat.as_mut().unwrap().poll_url = if i % 2 == 0 { hostile(c) } else { "/recipes/r1/chat".into() };
        for (j, m) in fx.view.chat.as_mut().unwrap().messages.iter_mut().enumerate() {
            m.content = hostile(&vals[(i + j) % vals.len()]);
            m.change_label = hostile(&vals[(i + j + 1) % vals.len()]);
        }
        for (j, n) in fx.view.notes.as_mut().unwrap().notes.iter_mut().enumerate() {
            n.body = hostile(&vals[(i + j + 2) % vals.len()]);
            n.about = hostile(&vals[(i + j + 3) % vals.len()]);
            n.time = hostile(&vals[(i + j + 4) % vals.len()]);
        }
        for (j, s) in fx.view.sources.iter_mut().enumerate() {
            s.title = hostile(&vals[(i + j) % vals.len()]);
            s.url = hostile(&vals[(i * 7 + j + 2) % vals.len()]);
        }
        for (j, st) in fx.view.steps.iter_mut().enumerate() {
            st.block.text = hostile(&vals[(i + j) % vals.len()]);
            st.block.id = hostile(&vals[(i + j + 1) % vals.len()]);
            st.block.quantity = hostile(&vals[(i + j + 2) % vals.len()]);
            st.block.unit = hostile(&vals[(i + j + 3) % vals.len()]);
            st.block.shown_quantity = hostile(&vals[(i + j + 4) % vals.len()]);
            st.ingredients_text = hostile(&vals[(i + j + 5) % vals.len()]);
        }
        for (j, ing) in fx.view.ingredients.iter_mut().enumerate() {
            ing.text = hostile(&vals[(i + j) % vals.len()]);
            ing.id = hostile(&vals[(i + j + 1) % vals.len()]);
            ing.shown_quantity = hostile(&vals[(i + j + 2) % vals.len()]);
        }
        for (j, cell) in fx.view.chart.cells.iter_mut().enumerate() {
            cell.label = hostile(&vals[(i + j) % vals.len()]);
            cell.href = hostile(&vals[(i * 3 + j + 1) % vals.len()]);
        }
        for (j, leaf) in fx.view.chart.leaves.iter_mut().enumerate() {
            leaf.label = hostile(&vals[(i + j) % vals.len()]);
        }
        for (j, u) in fx.view.chart.unlinked.iter_mut().enumerate() {
            *u = hostile(&vals[(i + j) % vals.len()]);
        }
        if let Some(d) = fx.view.chart.detail.as_mut() {
            d.text = hostile(&vals[(i + 1) % vals.len()]);
            d.previous_href = hostile(&vals[(i * 11 + 3) % vals.len()]);
            d.next_href = hostile(&vals[(i * 13 + 4) % vals.len()]);
            for (j, a2) in d.additions.iter_mut().enumerate() {
                *a2 = hostile(&vals[(i + j) % vals.len()]);
            }
        }
        for (j, opt) in fx.view.thumb_options.iter_mut().enumerate() {
            opt.seconds = (i as u64) + j as u64;
        }
        fx.view.filing.as_mut().unwrap().folder.automatic = hostile(a);
        fx.view.filing.as_mut().unwrap().cuisine.automatic = hostile(b);
        fx.view.filing.as_mut().unwrap().folder.options[0].name = hostile(c);
        fx.view.filing.as_mut().unwrap().cuisine.options[0].name = hostile(a);
        fx.view.scale.query = if i % 2 == 0 { format!("&serves={}", 2 + i) } else { "".into() };
        out.push(fx);
    }
    out
}

impl RecipeTemplate {
    fn view_empty(&mut self) {}
}

fn make_settings_fixtures() -> Vec<SettingsFixture> {
    let mut out = Vec::new();
    // Systematic matrix for core settings flags.
    for uses_shared in [false, true] {
        for codex_auth in [false, true] {
            for claude_auth in [false, true] {
                for cloud in [false, true] {
                    let mut fx = base_settings();
                    fx.view.codex_authorised = codex_auth;
                    fx.view.codex_selected = codex_auth;
                    fx.view.claude_authorised = claude_auth;
                    fx.view.claude_selected = claude_auth && !codex_auth;
                    fx.view.uses_shared_ai = uses_shared;
                    if uses_shared {
                        fx.view.shared_ai_owner = "bob".into();
                        fx.view.shared_ai_summary = "Codex · gpt".into();
                        fx.view.shared_web_search = "Brave".into();
                        fx.view.owns_shared_ai = false;
                    }
                    if !cloud { fx.view.cloud = None; }
                    out.push(fx);
                }
            }
        }
    } // 16
    let mut variants: Vec<Box<dyn Fn(&mut SettingsFixture)>> = Vec::new();
    variants.push(Box::new(|f| { f.view.uses_shared_ai = true; f.view.shared_ai_owner = "bob".into(); f.view.shared_web_search = "".into(); f.view.active_login_refused = true; f.view.ai_ready = false; }));
    variants.push(Box::new(|f| { f.view.owns_shared_ai = true; f.view.onboarding_skipped = true; f.view.ai_ready = false; }));
    variants.push(Box::new(|f| { f.view.active_login_refused = true; f.view.ai_error = "".into(); f.view.uses_shared_ai = false; }));
    variants.push(Box::new(|f| { f.view.codex_refused = true; f.view.claude_refused = false; f.view.ai_error = "bad".into(); }));
    variants.push(Box::new(|f| { f.view.codex_authorised = false; f.view.claude_authorised = false; f.view.codex_selected = false; f.view.claude_selected = false; f.view.endpoints.clear(); }));
    variants.push(Box::new(|f| { f.view.endpoints[0].selected = true; f.view.endpoints[0].auth_failed = true; f.view.endpoints[0].model.clear(); f.view.endpoints[0].web_search = true; f.view.endpoints[0].model_options.clear(); }));
    variants.push(Box::new(|f| { f.view.cleaner_configured = false; f.view.cleaner_provider = "claude".into(); f.view.cleaner_model = "claude-x".into(); f.view.cleaner_model_options.clear(); f.view.cleaner_notice = "Saved.".into(); }));
    variants.push(Box::new(|f| { f.view.cleaner_provider = "pi".into(); f.view.cleaner_model = "".into(); }));
    variants.push(Box::new(|f| { f.view.cleaner_provider = "ep1".into(); }));
    variants.push(Box::new(|f| { f.view.web_search_label = "".into(); f.view.web_search_key_masked = "".into(); f.view.web_search_notice = "Removed.".into(); }));
    variants.push(Box::new(|f| { f.view.recovery_email = None; }));
    variants.push(Box::new(|f| { f.view.recovery_email = Some(EmailStatus { verified: "".into(), pending: "".into() }); }));
    variants.push(Box::new(|f| { f.view.group.members.clear(); f.view.group.invites.clear(); f.view.group.grants.clear(); f.view.group.received.clear(); f.view.group.can_grant = false; f.view.group.uses_own_ai = false; }));
    variants.push(Box::new(|f| { f.view.group.extras.error = "Bad email".into(); f.view.group.extras.invite_link = "https://x/invites/t".into(); f.view.group.extras.invite_to = "c@example.com".into(); f.view.group.mail_enabled = false; }));
    variants.push(Box::new(|f| { f.view.group.invites.clear(); f.view.group.extras.invite_to = "c@example.com".into(); f.view.group.extras.invite_link = "".into(); }));
    variants.push(Box::new(|f| { f.view.group.notice = "".into(); f.view.group.can_grant = false; f.view.group.grants.clear(); f.view.group.received.clear(); f.view.group.invites.clear(); f.view.group.extras.invite_link = "".into(); f.view.group.extras.invite_to = "".into(); }));
    variants.push(Box::new(|f| { f.view.group.can_grant = false; f.view.group.grants = vec![GrantChoice { id: "u2".into(), username: "bob".into(), checked: true }]; }));
    variants.push(Box::new(|f| { f.view.group.grants = vec![GrantChoice { id: "u2".into(), username: "bob".into(), checked: false }]; f.view.group.can_grant = false; }));
    variants.push(Box::new(|f| { f.view.group.received = vec![GrantChoice { id: "u2".into(), username: "bob".into(), checked: true }, GrantChoice { id: "u3".into(), username: "carol".into(), checked: false }]; f.view.group.uses_own_ai = false; }));
    variants.push(Box::new(|f| { let mut second = GrantChoice { id: "u3".into(), username: "carol".into(), checked: false }; f.view.group.received.push(second); }));
    variants.push(Box::new(|f| { f.view.measurement = "imperial".into(); f.view.units_notice = "Saved.".into(); }));
    variants.push(Box::new(|f| { f.view.measurement = "source".into(); }));
    variants.push(Box::new(|f| { f.view.step_moments = false; f.view.embeddings_configured = false; f.view.moments_notice = "Off.".into(); }));
    variants.push(Box::new(|f| { f.view.recipe_chat = false; f.view.chat_notice = "Off.".into(); }));
    variants.push(Box::new(|f| { f.view.devices.devices.clear(); f.view.devices.pairing = None; f.view.devices.notice = "Removed.".into(); f.view.devices.error = "Bad code".into(); }));
    variants.push(Box::new(|f| { f.view.devices.pairing = None; f.view.devices.devices.clear(); f.view.devices.error = "".into(); }));
    variants.push(Box::new(|f| { f.view.devices.devices[0].created.clear(); }));
    variants.push(Box::new(|f| { f.view.cloud.as_mut().unwrap().stage = "email".into(); f.view.cloud.as_mut().unwrap().email = "".into(); }));
    variants.push(Box::new(|f| { f.view.cloud.as_mut().unwrap().stage = "code".into(); }));
    variants.push(Box::new(|f| { f.view.cloud.as_mut().unwrap().stage = "unlock".into(); }));
    variants.push(Box::new(|f| { f.view.cloud.as_mut().unwrap().stage = "paste".into(); }));
    variants.push(Box::new(|f| { f.view.cloud.as_mut().unwrap().stage = "new".into(); }));
    variants.push(Box::new(|f| { f.view.cloud.as_mut().unwrap().stage = "delete".into(); f.view.cloud.as_mut().unwrap().guard_applies = true; }));
    variants.push(Box::new(|f| { f.view.cloud.as_mut().unwrap().stage = "delete".into(); f.view.cloud.as_mut().unwrap().guard_applies = false; }));
    variants.push(Box::new(|f| { let c = f.view.cloud.as_mut().unwrap(); c.devices.clear(); c.devices_available = true; c.key = None; c.has_passphrase = false; c.notice = "".into(); c.error = "Err".into(); c.status_error = true; c.hub_notice = "Hub".into(); c.email = "".into(); }));
    variants.push(Box::new(|f| { let c = f.view.cloud.as_mut().unwrap(); c.devices_available = false; c.devices.clear(); c.stage = "linked".into(); }));
    variants.push(Box::new(|f| { let c = f.view.cloud.as_mut().unwrap(); c.stage = "linked".into(); c.devices = vec![CloudDeviceView { name: "Phone".into(), last_seen: "now".into(), current: false }]; c.key = Some(CloudKeyView { url: "rrhub:1:x".into(), svg_path: "M0".into(), svg_size: 10 }); }));
    variants.push(Box::new(|f| { f.view.ai_notice = "".into(); f.view.search_notice = "N".into(); f.view.account_notice = "A".into(); }));
    variants.push(Box::new(|f| { f.view.uses_shared_ai = true; f.view.shared_ai_owner = "bob".into(); f.view.shared_web_search = "Brave".into(); f.view.search_choice = "shared".into(); f.view.shared_search_bm25 = true; f.view.web_search_label = "".into(); f.view.web_search_key_masked = "".into(); f.view.owns_shared_ai = false; }));
    variants.push(Box::new(|f| { f.view.uses_shared_ai = true; f.view.shared_ai_owner = "bob".into(); f.view.shared_web_search = "Brave".into(); f.view.search_choice = "bm25".into(); f.view.shared_search_bm25 = false; f.view.embeddings_configured = false; }));
    variants.push(Box::new(|f| { f.view.uses_shared_ai = true; f.view.shared_ai_owner = "bob".into(); f.view.web_search_label = "".into(); f.view.cloud = None; }));
    variants.push(Box::new(|f| { f.view.presets.clear(); f.view.web_search_providers.clear(); }));
    variants.push(Box::new(|f| { f.account_menu = None; }));
    variants.push(Box::new(|f| { f.account_menu.as_mut().unwrap().others.clear(); f.account_menu.as_mut().unwrap().several_signed_in = false; }));
    variants.push(Box::new(|f| { f.view.group.members = vec![Member { id: "u1".into(), username: "alice".into() }]; f.view.group.in_group(); f.view.group.received.clear(); f.view.group.grants.clear(); f.view.group.invites.clear(); f.view.group.extras.invite_link = "".into(); f.view.group.extras.invite_to = "".into(); }));
    variants.push(Box::new(|f| { f.view.endpoints.clear(); f.view.model_options.clear(); f.view.claude_model_options.clear(); f.view.effort_options.clear(); }));
    variants.push(Box::new(|f| { f.view.codex_authorised = false; f.view.codex_refused = true; }));
    variants.push(Box::new(|f| { f.view.claude_authorised = false; f.view.claude_refused = false; }));
    variants.push(Box::new(|f| { let e = &mut f.view.endpoints[0]; e.selected = true; e.auth_failed = true; e.web_search = true; e.model.clear(); e.default_model.clear(); e.model_options.clear(); }));
    variants.push(Box::new(|f| { f.view.cleaner_model_options[0].selected = true; }));
    variants.push(Box::new(|f| { f.view.step_moments = true; f.view.embeddings_configured = false; }));
    variants.push(Box::new(|f| { f.view.step_moments = false; f.view.embeddings_configured = true; }));
    variants.push(Box::new(|f| { f.view.recovery_email = Some(EmailStatus { verified: "".into(), pending: "p@example.com".into() }); }));
    variants.push(Box::new(|f| { f.view.recovery_email = Some(EmailStatus { verified: "v@example.com".into(), pending: "".into() }); }));
    variants.push(Box::new(|f| {
        f.view.ai_notice = "N".into(); f.view.ai_error = "E".into(); f.view.cleaner_notice = "C".into();
        f.view.moments_notice = "M".into(); f.view.chat_notice = "H".into(); f.view.web_search_notice = "W".into();
        f.view.search_notice = "S".into(); f.view.account_notice = "A".into(); f.view.units_notice = "U".into();
        f.view.group.notice = "G".into(); f.view.devices.notice = "D".into();
    }));
    variants.push(Box::new(|f| {
        f.view.ai_notice = "".into(); f.view.ai_error = "".into(); f.view.cleaner_notice = "".into();
        f.view.moments_notice = "".into(); f.view.chat_notice = "".into(); f.view.web_search_notice = "".into();
        f.view.search_notice = "".into(); f.view.account_notice = "".into(); f.view.units_notice = "".into();
        f.view.group.notice = "".into(); f.view.devices.notice = "".into(); f.view.devices.error = "".into();
        f.view.cloud = None;
    }));
    for v in variants {
        let mut fx = base_settings();
        v(&mut fx);
        out.push(fx);
    }
    let vals = hostile_values();
    for i in 0..32 {
        let mut fx = base_settings();
        let a = &vals[i % vals.len()];
        let b = &vals[(i * 3 + 1) % vals.len()];
        let c = &vals[(i * 5 + 2) % vals.len()];
        fx.view.shared_ai_owner = hostile(a);
        fx.view.shared_ai_summary = hostile(b);
        fx.view.shared_web_search = hostile(c);
        fx.view.ai_notice = hostile(a);
        fx.view.ai_error = hostile(b);
        fx.view.cleaner_notice = hostile(c);
        fx.view.moments_notice = hostile(a);
        fx.view.chat_notice = hostile(b);
        fx.view.web_search_notice = hostile(c);
        fx.view.search_notice = hostile(a);
        fx.view.account_notice = hostile(b);
        fx.view.units_notice = hostile(c);
        fx.view.web_search_label = hostile(a);
        fx.view.web_search_key_masked = hostile(b);
        fx.view.cleaner_model = hostile(c);
        fx.view.cleaner_provider = if i % 2 == 0 { hostile(a) } else { "pi".into() };
        fx.view.ai_provider = hostile(b);
        fx.view.search_choice = if i % 3 == 0 { "embeddings".into() } else { hostile(c) };
        fx.view.measurement = if i % 2 == 0 { "imperial".into() } else { "source".into() };
        if let Some(email) = fx.view.recovery_email.as_mut() { email.verified = hostile(a); email.pending = hostile(b); }
        for (j, e) in fx.view.endpoints.iter_mut().enumerate() {
            e.id = hostile(&vals[(i + j) % vals.len()]);
            e.name = hostile(&vals[(i + j + 1) % vals.len()]);
            e.key_masked = hostile(&vals[(i + j + 2) % vals.len()]);
            e.model = hostile(&vals[(i + j + 3) % vals.len()]);
            e.default_model = hostile(&vals[(i + j + 4) % vals.len()]);
            for m in e.model_options.iter_mut() { *m = hostile(a); }
        }
        for (j, p) in fx.view.presets.iter_mut().enumerate() {
            p.key = hostile(&vals[(i + j) % vals.len()]);
            p.label = hostile(&vals[(i + j + 1) % vals.len()]);
        }
        for (j, p) in fx.view.web_search_providers.iter_mut().enumerate() {
            p.0 = hostile(&vals[(i + j) % vals.len()]);
            p.1 = hostile(&vals[(i + j + 1) % vals.len()]);
        }
        for (j, m) in fx.view.model_options.iter_mut().enumerate() { m.value = hostile(&vals[(i + j) % vals.len()]); }
        for (j, m) in fx.view.claude_model_options.iter_mut().enumerate() { m.value = hostile(&vals[(i + j + 1) % vals.len()]); }
        for (j, m) in fx.view.effort_options.iter_mut().enumerate() { m.value = hostile(&vals[(i + j + 2) % vals.len()]); }
        fx.view.group.user_id = hostile(a);
        fx.view.group.notice = hostile(b);
        fx.view.group.extras.invite_link = if i % 2 == 0 { hostile(c) } else { "".into() };
        fx.view.group.extras.invite_to = hostile(a);
        fx.view.group.extras.error = hostile(b);
        for (j, m) in fx.view.group.members.iter_mut().enumerate() { m.id = hostile(a); m.username = hostile(&vals[(i + j) % vals.len()]); }
        for (j, inv) in fx.view.group.invites.iter_mut().enumerate() { inv.id = hostile(&vals[(i + j) % vals.len()]); inv.email = hostile(&vals[(i + j + 1) % vals.len()]); inv.expires = hostile(&vals[(i + j + 2) % vals.len()]); }
        for (j, g) in fx.view.group.grants.iter_mut().enumerate() { g.id = hostile(&vals[(i + j) % vals.len()]); g.username = hostile(&vals[(i + j + 1) % vals.len()]); }
        for (j, g) in fx.view.group.received.iter_mut().enumerate() { g.id = hostile(&vals[(i + j) % vals.len()]); g.username = hostile(&vals[(i + j + 1) % vals.len()]); }
        fx.view.devices.notice = hostile(a);
        fx.view.devices.error = hostile(b);
        for (j, d) in fx.view.devices.devices.iter_mut().enumerate() { d.id = hostile(&vals[(i + j) % vals.len()]); d.name = hostile(&vals[(i + j + 1) % vals.len()]); d.created = hostile(&vals[(i + j + 2) % vals.len()]); d.last_sync = hostile(&vals[(i + j + 3) % vals.len()]); }
        if let Some(p) = fx.view.devices.pairing.as_mut() { p.code = hostile(a); p.url = hostile(b); p.base_url = hostile(c); p.svg_path = hostile(a); }
        if let Some(cp) = fx.view.cloud.as_mut() {
            cp.notice = hostile(a); cp.error = hostile(b); cp.email = hostile(c); cp.status = hostile(a); cp.hub_notice = hostile(b); cp.guard_message = hostile(c); cp.key_warning = hostile(a);
            for (j, d) in cp.devices.iter_mut().enumerate() { d.name = hostile(&vals[(i + j) % vals.len()]); d.last_seen = hostile(&vals[(i + j + 1) % vals.len()]); }
            if let Some(k) = cp.key.as_mut() { k.url = hostile(b); k.svg_path = hostile(c); }
        }
        out.push(fx);
    }
    out
}

fn write_fixtures(dir: &str, recipe: &[RecipeFixture], settings: &[SettingsFixture]) {
    std::fs::create_dir_all(format!("{dir}/recipe")).unwrap();
    std::fs::create_dir_all(format!("{dir}/settings")).unwrap();
    std::fs::create_dir_all(format!("{dir}/recipe_expected")).unwrap();
    std::fs::create_dir_all(format!("{dir}/settings_expected")).unwrap();
    for (i, fx) in recipe.iter().enumerate() {
        let name = format!("{i:04}");
        std::fs::write(format!("{dir}/recipe/{name}.json"), serde_json::to_string_pretty(fx).unwrap()).unwrap();
        let html = render_recipe_text(fx).unwrap();
        std::fs::write(format!("{dir}/recipe_expected/{name}.html"), html).unwrap();
    }
    for (i, fx) in settings.iter().enumerate() {
        let name = format!("{i:04}");
        std::fs::write(format!("{dir}/settings/{name}.json"), serde_json::to_string_pretty(fx).unwrap()).unwrap();
        let html = render_settings_text(fx).unwrap();
        std::fs::write(format!("{dir}/settings_expected/{name}.html"), html).unwrap();
    }
}


// ---------------------------------------------------------------------------
// Page render dispatch (all 26 root templates)
// ---------------------------------------------------------------------------
fn render_home_text(fx: &HomeFixture) -> Result<String, String> {
    auth::set_account_menu(fx.account_menu.clone());
    fx.page.render().map_err(|e| e.to_string())
}
macro_rules! fixture_render_base {
    ($name:ident, $fixture:ty) => {
        fn $name(fx: &$fixture) -> Result<String, String> {
            auth::set_account_menu(fx.account_menu.clone());
            fx.page.render().map_err(|e| e.to_string())
        }
    };
}
fixture_render_base!(render_new_account_text, AccountNewFixture);
fixture_render_base!(render_password_reset_text, PasswordResetFixture);
fixture_render_base!(render_account_delete_text, AccountDeleteFixture);
fixture_render_base!(render_email_text, EmailFixture);
fixture_render_base!(render_display_text, DisplayFixture);
fixture_render_base!(render_library_data_text, LibraryDataFixture);
fixture_render_base!(render_error_text, ErrorFixture);
fixture_render_base!(render_draft_expired_text, DraftExpiredFixture);
fixture_render_base!(render_delete_text, DeleteFixture);
fixture_render_base!(render_add_recipe_text, AddRecipeFixture);
fixture_render_base!(render_codex_authorise_text, CodexAuthoriseFixture);
fixture_render_base!(render_claude_authorise_text, ClaudeAuthoriseFixture);
fixture_render_base!(render_onboarding_text, OnboardingFixture);
fixture_render_base!(render_media_debug_text, MediaDebugFixture);
fixture_render_base!(render_media_debug_run_text, MediaDebugRunFixture);
fixture_render_base!(render_media_import_run_text, MediaImportRunFixture);
fixture_render_base!(render_draft_text, DraftFixture);
fixture_render_base!(render_version_text, VersionFixture);

fn render_page(page: &str, json: &str) -> Result<String, String> {
    match page {
        "recipe" => {
            let fx: RecipeFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_recipe_text(&fx)
        }
        "settings" => {
            let fx: SettingsFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_settings_text(&fx)
        }
        "recipe_chat_fragment" => {
            let fx: RecipeChatFragmentTemplate = serde_json::from_str(json).map_err(|e| e.to_string())?;
            fx.render().map_err(|e| e.to_string())
        }
        "home" => {
            let fx: HomeFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_home_text(&fx)
        }
        "draft" => {
            let fx: DraftFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_draft_text(&fx)
        }
        "version" => {
            let fx: VersionFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_version_text(&fx)
        }
        "media_debug" => {
            let fx: MediaDebugFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_media_debug_text(&fx)
        }
        "media_debug_run" => {
            let fx: MediaDebugRunFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_media_debug_run_text(&fx)
        }
        "media_import_run" => {
            let fx: MediaImportRunFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_media_import_run_text(&fx)
        }
        "onboarding" => {
            let fx: OnboardingFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_onboarding_text(&fx)
        }
        "account_delete" => {
            let fx: AccountDeleteFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_account_delete_text(&fx)
        }
        "account_new" => {
            let fx: AccountNewFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_new_account_text(&fx)
        }
        "add_recipe" => {
            let fx: AddRecipeFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_add_recipe_text(&fx)
        }
        "claude_authorise" => {
            let fx: ClaudeAuthoriseFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_claude_authorise_text(&fx)
        }
        "codex_authorise" => {
            let fx: CodexAuthoriseFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_codex_authorise_text(&fx)
        }
        "delete" => {
            let fx: DeleteFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_delete_text(&fx)
        }
        "display" => {
            let fx: DisplayFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_display_text(&fx)
        }
        "draft_expired" => {
            let fx: DraftExpiredFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_draft_expired_text(&fx)
        }
        "email" => {
            let fx: EmailFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_email_text(&fx)
        }
        "error" => {
            let fx: ErrorFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_error_text(&fx)
        }
        "invite" => {
            let fx: InviteTemplate = serde_json::from_str(json).map_err(|e| e.to_string())?;
            fx.render().map_err(|e| e.to_string())
        }
        "library_data" => {
            let fx: LibraryDataFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_library_data_text(&fx)
        }
        "login" => {
            let fx: LoginTemplate = serde_json::from_str(json).map_err(|e| e.to_string())?;
            fx.render().map_err(|e| e.to_string())
        }
        "password_reset" => {
            let fx: PasswordResetFixture = serde_json::from_str(json).map_err(|e| e.to_string())?;
            render_password_reset_text(&fx)
        }
        "recovery" => {
            let fx: RecoveryTemplate = serde_json::from_str(json).map_err(|e| e.to_string())?;
            fx.render().map_err(|e| e.to_string())
        }
        "setup" => {
            let fx: SetupTemplate = serde_json::from_str(json).map_err(|e| e.to_string())?;
            fx.render().map_err(|e| e.to_string())
        }
        _ => Err(format!("unknown page {page}")),
    }
}
pub const PAGES: &[&str] = &[
    "recipe", "settings", "recipe_chat_fragment", "home", "draft", "version",
    "media_debug", "media_debug_run", "media_import_run", "onboarding",
    "account_delete", "account_new", "add_recipe", "claude_authorise",
    "codex_authorise", "delete", "display", "draft_expired", "email", "error",
    "invite", "library_data", "login", "password_reset", "recovery", "setup",
];

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let cmd = args.get(1).map(|s| s.as_str()).unwrap_or("");
    match cmd {
        "render-all" => {
            let dir = args.get(2).map(|s| s.as_str()).unwrap_or("fixtures");
            let out = args.get(3).map(|s| s.as_str()).unwrap_or("expected");
            let mut total = 0usize;
            for page in PAGES {
                let in_dir = format!("{dir}/{page}");
                if !std::path::Path::new(&in_dir).exists() { continue; }
                std::fs::create_dir_all(format!("{out}/{page}")).unwrap();
                let mut entries: Vec<_> = std::fs::read_dir(&in_dir).unwrap()
                    .map(|e| e.unwrap().path())
                    .filter(|p| p.extension().and_then(|e| e.to_str()) == Some("json"))
                    .collect();
                entries.sort();
                for p in entries {
                    let json = std::fs::read_to_string(&p).unwrap();
                    let name = p.file_name().unwrap().to_string_lossy().replace(".json", ".html");
                    let html = render_page(page, &json).unwrap_or_else(|e| panic!("{page} {name}: {e}"));
                    std::fs::write(format!("{out}/{page}/{name}"), html).unwrap();
                    total += 1;
                }
            }
            println!("rendered {total} fixtures to {out}");
            if args.get(4).map(|s| s.as_str()) == Some("--cov") {
                cov_report();
            }
        }
        "render-page" => {
            let page = args.get(2).map(|s| s.as_str()).unwrap_or("");
            let path = args.get(3).cloned();
            let json = if let Some(p) = path { std::fs::read_to_string(p).unwrap() } else {
                use std::io::Read; let mut s = String::new(); std::io::stdin().read_to_string(&mut s).unwrap(); s
            };
            print!("{}", render_page(page, &json).unwrap());
        }
        "bench" => {
            let dir = args.get(2).map(|s| s.as_str()).unwrap_or("fixtures");
            let iters: u64 = args.get(3).and_then(|s| s.parse().ok()).unwrap_or(2000);
            let rfx: RecipeFixture = serde_json::from_str(&std::fs::read_to_string(format!("{dir}/recipe/0000.json")).unwrap()).unwrap();
            let sfx: SettingsFixture = serde_json::from_str(&std::fs::read_to_string(format!("{dir}/settings/0000.json")).unwrap()).unwrap();
            for (name, is_recipe) in [("recipe", true), ("settings", false)] {
                auth::set_account_menu(if is_recipe { rfx.account_menu.clone() } else { sfx.account_menu.clone() });
                for _ in 0..50 {
                    let _ = if is_recipe { rfx.view.render().unwrap() } else { sfx.view.render().unwrap() };
                }
                let a0 = ALLOCS.load(Ordering::Relaxed);
                let b0 = ALLOC_BYTES.load(Ordering::Relaxed);
                let t0 = Instant::now();
                let mut len = 0usize;
                for _ in 0..iters {
                    let s = if is_recipe { rfx.view.render().unwrap() } else { sfx.view.render().unwrap() };
                    len = s.len();
                    std::hint::black_box(&s);
                }
                let elapsed = t0.elapsed().as_nanos() as f64 / iters as f64;
                let a1 = ALLOCS.load(Ordering::Relaxed);
                let b1 = ALLOC_BYTES.load(Ordering::Relaxed);
                println!("rust askama {name}: iters={iters} median_ns={elapsed:.1} allocs_per_render={:.2} alloc_bytes_per_render={:.1} bytes={len}",
                    (a1 - a0) as f64 / iters as f64, (b1 - b0) as f64 / iters as f64);
                let mut buf = String::with_capacity(len);
                let a0 = ALLOCS.load(Ordering::Relaxed);
                let t0 = Instant::now();
                for _ in 0..iters {
                    buf.clear();
                    let _ = if is_recipe { rfx.view.render_into(&mut buf) } else { sfx.view.render_into(&mut buf) };
                    std::hint::black_box(&buf);
                }
                let elapsed = t0.elapsed().as_nanos() as f64 / iters as f64;
                let a1 = ALLOCS.load(Ordering::Relaxed);
                println!("rust askama {name} render_into: median_ns={elapsed:.1} allocs_per_render={:.2} bytes={}", (a1 - a0) as f64 / iters as f64, buf.len());
            }
        }
        _ => {
            eprintln!("usage: s5-oracle render-all FIXTURES EXPECTED | render-page PAGE [JSON] | bench FIXTURES [ITERS]");
            std::process::exit(2);
        }
    }
}
