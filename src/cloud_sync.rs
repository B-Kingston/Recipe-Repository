//! The server as a cloud hub client (SYNC.md "Server as a cloud client",
//! sync/SCHEMA.md): account link flow, E2EE document envelopes, the
//! pull/merge/push loop with one background task per linked account, the
//! Settings Cloud sync block, and the web Delete control.
//!
//! Logging follows the AI rules: doc ids, counts, and revs only. Tokens,
//! library keys, passphrases, bodies, photos, and the email address are never
//! logged or rendered (except the link's own "signed in as" address in the
//! Settings block, where the account owner can see it).

pub(crate) mod crypto;

use crate::auth::AuthUser;
use crate::htmx::{Flash, flash_redirect};
use crate::recipes::begin_write;
use crate::sync::merge::{self, DocState, NoteVersionRef, VersionRef};
use crate::sync::{self, PushDoc, SyncDocRow};
use crate::{AppError, AppState, Result, stamp};
use axum::{
    Form,
    extract::State,
    http::{HeaderMap, StatusCode},
    response::{Html, IntoResponse, Response},
};
use chrono::Utc;
use parking_lot::Mutex;
use reqwest::Method;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sqlx::{FromRow, SqliteConnection, SqlitePool};
use std::{
    collections::{HashMap, HashSet},
    sync::{
        Arc,
        atomic::{AtomicBool, Ordering},
    },
    time::Duration,
};
use tokio::sync::Notify;
use tracing::{info, warn};
use uuid::Uuid;

const PUSH_DOC_LIMIT: usize = 100;
const MAX_BATCH_BYTES: usize = 4 * 1024 * 1024;
const MAX_CONFLICT_ROUNDS: usize = 3;
const POLL_INTERVAL: Duration = Duration::from_secs(5 * 60);
const NOTICE_KEY: &str = "cloud_sync_notice";
pub(crate) const GUARD_MESSAGE: &str =
    "This is the only device that can unlock your cloud recipes. Set a sync passphrase first.";
const DELETE_CLOUD_MESSAGE: &str = "Cloud account deleted. Recipes on this device are kept.";
const DELETE_LOCAL_MESSAGE: &str =
    "Recipes deleted from this device. Your cloud account is untouched.";
const DELETE_ALL_MESSAGE: &str = "Cloud account and this device's recipes deleted.";
const KEY_WARNING: &str = "Without it, losing all your devices loses the cloud copy. Your devices keep their own copy either way.";

// ---------------------------------------------------------------------------
// Runtime: background tasks and pending sign-in flows
// ---------------------------------------------------------------------------

pub(crate) struct CloudSync {
    hub_url: Option<String>,
    client: reqwest::Client,
    runners: Mutex<HashMap<String, Arc<Runner>>>,
    pending: Mutex<HashMap<String, PendingLink>>,
}

struct Runner {
    lock: tokio::sync::Mutex<()>,
    wake: Notify,
    stop: Notify,
    stopped: AtomicBool,
}

impl Runner {
    fn new() -> Self {
        Self {
            lock: tokio::sync::Mutex::new(()),
            wake: Notify::new(),
            stop: Notify::new(),
            stopped: AtomicBool::new(false),
        }
    }
}

#[derive(Clone)]
struct PendingLink {
    email: String,
    token: Option<String>,
    is_new: bool,
    wrapped: Option<crypto::WrappedKey>,
    account: Option<AccountInfo>,
}

impl CloudSync {
    pub(crate) fn new(configured_url: Option<String>) -> Self {
        let hub_url = configured_url
            .map(|url| url.trim().trim_end_matches('/').to_string())
            .filter(|url| !url.is_empty());
        let client = reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .timeout(Duration::from_secs(30))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new());
        Self {
            hub_url,
            client,
            runners: Mutex::new(HashMap::new()),
            pending: Mutex::new(HashMap::new()),
        }
    }

    fn configured(&self) -> bool {
        self.hub_url.is_some()
    }
}

/// Starts a background sync task for every linked account at boot.
pub(crate) fn start(state: Arc<AppState>) {
    if !state.cloud_sync.configured() {
        return;
    }
    tokio::spawn(async move {
        let rows: std::result::Result<Vec<String>, sqlx::Error> =
            sqlx::query_scalar("SELECT user_id FROM cloud_links")
                .fetch_all(&state.db)
                .await;
        match rows {
            Ok(rows) => {
                for user_id in rows {
                    ensure_runner(&state, user_id);
                }
            }
            Err(error) => warn!(%error, "Cloud sync links could not be loaded"),
        }
    });
}

fn ensure_runner(state: &Arc<AppState>, user_id: String) -> Arc<Runner> {
    let mut runners = state.cloud_sync.runners.lock();
    if let Some(runner) = runners.get(&user_id)
        && !runner.stopped.load(Ordering::SeqCst)
    {
        return runner.clone();
    }
    let runner = Arc::new(Runner::new());
    runners.insert(user_id.clone(), runner.clone());
    drop(runners);
    let task_state = state.clone();
    let task_runner = runner.clone();
    tokio::spawn(async move {
        loop {
            if task_runner.stopped.load(Ordering::SeqCst) {
                break;
            }
            let linked = {
                let _guard = task_runner.lock.lock().await;
                if task_runner.stopped.load(Ordering::SeqCst) {
                    break;
                }
                let exists: std::result::Result<bool, sqlx::Error> = sqlx::query_scalar(
                    "SELECT EXISTS(SELECT 1 FROM cloud_links WHERE user_id = ?)",
                )
                .bind(&user_id)
                .fetch_one(&task_state.db)
                .await;
                if !exists.unwrap_or(false) {
                    break;
                }
                match run_link_once(&task_state, &user_id).await {
                    Ok(()) => true,
                    Err(error) => {
                        warn!(user_id = %user_id, error = %error, "Cloud sync run failed");
                        true
                    }
                }
            };
            if !linked {
                break;
            }
            let still_linked: std::result::Result<bool, sqlx::Error> =
                sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM cloud_links WHERE user_id = ?)")
                    .bind(&user_id)
                    .fetch_one(&task_state.db)
                    .await;
            if !still_linked.unwrap_or(false) {
                break;
            }
            tokio::select! {
                _ = task_runner.wake.notified() => {}
                _ = task_runner.stop.notified() => {}
                _ = tokio::time::sleep(POLL_INTERVAL) => {}
            }
        }
        let mut runners = task_state.cloud_sync.runners.lock();
        if runners
            .get(&user_id)
            .is_some_and(|current| Arc::ptr_eq(current, &task_runner))
        {
            runners.remove(&user_id);
        }
    });
    runner
}

async fn stop_runner(state: &Arc<AppState>, user_id: &str) {
    let runner = state.cloud_sync.runners.lock().remove(user_id);
    if let Some(runner) = runner {
        runner.stopped.store(true, Ordering::SeqCst);
        runner.stop.notify_one();
        runner.wake.notify_one();
        let _guard = runner.lock.lock().await;
    }
}

/// Drops the account's in-memory cloud sync state when the account is
/// deleted (account deletion handler).
pub(crate) fn forget_account(state: &AppState, user_id: &str) {
    if let Some(runner) = state.cloud_sync.runners.lock().remove(user_id) {
        runner.stopped.store(true, Ordering::SeqCst);
        runner.stop.notify_one();
        runner.wake.notify_one();
    }
    state.cloud_sync.pending.lock().remove(user_id);
}

/// Best-effort token revocation for account deletion (the cloud account
/// itself stays, because other devices may still use it).
pub(crate) fn revoke_token_best_effort(hub_url: String, token: String) {
    tokio::spawn(async move {
        let Ok(client) = reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .timeout(Duration::from_secs(5))
            .build()
        else {
            return;
        };
        let url = format!("{}/v1/device", hub_url.trim_end_matches('/'));
        let _ = client.delete(url).bearer_auth(token).send().await;
    });
}

// ---------------------------------------------------------------------------
// Settings Cloud sync block and Delete control handlers
// ---------------------------------------------------------------------------

#[derive(Default)]
pub(crate) struct CloudExtras {
    pub(crate) delete_panel: bool,
    pub(crate) show_key: bool,
    pub(crate) error: String,
}

pub(crate) struct CloudKeyView {
    pub(crate) url: String,
    pub(crate) svg_path: String,
    pub(crate) svg_size: usize,
}

pub(crate) struct CloudDeviceView {
    pub(crate) name: String,
    pub(crate) last_seen: String,
    pub(crate) current: bool,
}

pub(crate) struct CloudPanel {
    /// "email", "code", "unlock", "new", "paste", "linked", "delete".
    pub(crate) stage: &'static str,
    pub(crate) notice: String,
    pub(crate) error: String,
    pub(crate) email: String,
    pub(crate) status: String,
    pub(crate) status_error: bool,
    pub(crate) hub_notice: String,
    pub(crate) devices: Vec<CloudDeviceView>,
    pub(crate) devices_available: bool,
    pub(crate) guard_applies: bool,
    pub(crate) guard_message: &'static str,
    pub(crate) key: Option<CloudKeyView>,
    pub(crate) has_passphrase: bool,
    pub(crate) key_warning: &'static str,
}

#[derive(FromRow, Clone)]
struct LinkRow {
    hub_url: String,
    token: String,
    library_key: String,
    email: String,
    last_rev: i64,
    status: String,
    last_error: String,
    synced_at: Option<String>,
    devices: Option<i64>,
    has_passphrase: Option<i64>,
    notice: String,
}

impl LinkRow {
    fn base_url(&self) -> &str {
        self.hub_url.as_str()
    }
}

#[derive(FromRow, Clone)]
struct LinkDocRow {
    hub_rev: i64,
    applied_seq: i64,
}

#[derive(Clone)]
struct AccountInfo {
    devices: i64,
    has_passphrase: bool,
    notice: Option<String>,
}

async fn load_link(db: &SqlitePool, user_id: &str) -> Result<Option<LinkRow>> {
    Ok(sqlx::query_as(
        "SELECT hub_url,token,library_key,email,last_rev,status,last_error,
                synced_at,devices,has_passphrase,notice
         FROM cloud_links WHERE user_id = ?",
    )
    .bind(user_id)
    .fetch_optional(db)
    .await?)
}

async fn load_sync_doc(db: &SqlitePool, user_id: &str, doc_id: &str) -> Result<Option<SyncDocRow>> {
    Ok(sqlx::query_as(
        "SELECT doc_id,kind,seq,deleted FROM sync_docs
         WHERE user_id = ? AND doc_id = ?",
    )
    .bind(user_id)
    .bind(doc_id)
    .fetch_optional(db)
    .await?)
}

async fn load_link_doc(db: &SqlitePool, user_id: &str, doc_id: &str) -> Result<Option<LinkDocRow>> {
    Ok(sqlx::query_as(
        "SELECT hub_rev,applied_seq FROM cloud_link_docs
         WHERE user_id = ? AND doc_id = ?",
    )
    .bind(user_id)
    .bind(doc_id)
    .fetch_optional(db)
    .await?)
}

async fn app_notice(db: &SqlitePool, user_id: &str) -> Result<String> {
    let value: Option<String> =
        sqlx::query_scalar("SELECT value FROM app_settings WHERE user_id = ? AND key = ?")
            .bind(user_id)
            .bind(NOTICE_KEY)
            .fetch_optional(db)
            .await?;
    Ok(value.unwrap_or_default())
}

async fn set_app_notice(
    conn: &mut SqliteConnection,
    user_id: &str,
    message: Option<&str>,
) -> Result<()> {
    match message {
        Some(message) => {
            sqlx::query(
                "INSERT INTO app_settings(user_id,key,value,updated_at) VALUES(?,?,?,?)
                 ON CONFLICT(user_id,key) DO UPDATE SET
                   value=excluded.value, updated_at=excluded.updated_at",
            )
            .bind(user_id)
            .bind(NOTICE_KEY)
            .bind(message)
            .bind(stamp())
            .execute(conn)
            .await?;
        }
        None => {
            sqlx::query("DELETE FROM app_settings WHERE user_id = ? AND key = ?")
                .bind(user_id)
                .bind(NOTICE_KEY)
                .execute(conn)
                .await?;
        }
    }
    Ok(())
}

fn flash_notice(flash: &Flash) -> String {
    match flash.0.as_str() {
        "deleted_cloud" => DELETE_CLOUD_MESSAGE.into(),
        "deleted_local" => DELETE_LOCAL_MESSAGE.into(),
        "deleted_all" => DELETE_ALL_MESSAGE.into(),
        "cloud_linked" => "Cloud sync linked.".into(),
        "cloud_unlinked" => "Unlinked. Recipes on this device are kept.".into(),
        "cloud_synced" => "Synced.".into(),
        "cloud_sync_failed" => String::new(),
        "cloud_passphrase_set" => "Sync passphrase saved.".into(),
        _ => String::new(),
    }
}

fn relative_time(at: &str) -> String {
    let Ok(time) = chrono::DateTime::parse_from_rfc3339(at) else {
        return at.to_string();
    };
    let seconds = (Utc::now() - time.with_timezone(&Utc)).num_seconds().max(0);
    if seconds < 60 {
        "just now".into()
    } else if seconds < 3600 {
        format!("{} min ago", seconds / 60)
    } else if seconds < 86_400 {
        format!("{} h ago", seconds / 3600)
    } else {
        format!("{} days ago", seconds / 86_400)
    }
}

fn status_line(link: &LinkRow) -> (String, bool) {
    if link.status == "syncing" {
        return ("Syncing…".into(), false);
    }
    if !link.last_error.is_empty() {
        let message = if link.status == "offline" || link.last_error == "Offline" {
            "Offline".to_string()
        } else {
            link.last_error.clone()
        };
        return (message, true);
    }
    if let Some(at) = &link.synced_at {
        return (format!("Synced {}", relative_time(at)), false);
    }
    ("Not synced yet".into(), false)
}

/// The Cloud sync block for Settings. Returns None when `CLOUD_SYNC_URL` is
/// unset, so the block is not shown at all.
pub(crate) async fn panel(
    state: &Arc<AppState>,
    user_id: &str,
    flash: &Flash,
    extras: CloudExtras,
) -> Result<Option<CloudPanel>> {
    if !state.cloud_sync.configured() {
        return Ok(None);
    }
    let link = load_link(&state.db, user_id).await?;
    let stored_notice = app_notice(&state.db, user_id).await?;
    let timed_notice = flash_notice(flash);
    let notice = if !timed_notice.is_empty() {
        timed_notice
    } else {
        stored_notice
    };
    let base = |stage: &'static str| CloudPanel {
        stage,
        notice: notice.clone(),
        error: extras.error.clone(),
        email: String::new(),
        status: String::new(),
        status_error: false,
        hub_notice: String::new(),
        devices: Vec::new(),
        devices_available: false,
        guard_applies: false,
        guard_message: GUARD_MESSAGE,
        key: None,
        has_passphrase: false,
        key_warning: KEY_WARNING,
    };
    let Some(link) = link else {
        let pending = state.cloud_sync.pending.lock().get(user_id).cloned();
        let Some(pending) = pending else {
            return Ok(Some(base("email")));
        };
        let mut panel = base(match &pending.token {
            None => "code",
            Some(_) if pending.wrapped.is_some() => "unlock",
            Some(_) if pending.is_new => "new",
            Some(_) => "paste",
        });
        panel.email = pending.email;
        return Ok(Some(panel));
    };
    if extras.delete_panel {
        let mut panel = base("delete");
        let guard = match (link.devices, link.has_passphrase) {
            (Some(devices), Some(has_passphrase)) => devices <= 1 && has_passphrase == 0,
            _ => true,
        };
        panel.guard_applies = guard;
        panel.has_passphrase = link.has_passphrase.unwrap_or(0) != 0;
        panel.email = link.email;
        panel.hub_notice = link.notice;
        return Ok(Some(panel));
    }
    let (status, status_error) = status_line(&link);
    let http = CloudHttp::new(
        &state.cloud_sync.client,
        link.base_url(),
        Some(link.token.clone()),
    );
    let devices = match tokio::time::timeout(Duration::from_secs(3), http.devices()).await {
        Ok(Ok(devices)) => Some(devices),
        _ => None,
    };
    let key = if extras.show_key {
        crypto::decode_library_key(&link.library_key).and_then(|key| {
            let url = crypto::encode_key_qr(&key);
            sync::qr_svg_path(&url)
                .ok()
                .map(|(svg_path, svg_size)| CloudKeyView {
                    url,
                    svg_path,
                    svg_size,
                })
        })
    } else {
        None
    };
    let mut panel = base("linked");
    panel.status = status;
    panel.status_error = status_error;
    panel.hub_notice = link.notice;
    panel.has_passphrase = link.has_passphrase.unwrap_or(0) != 0;
    panel.email = link.email;
    panel.key = key;
    match devices {
        Some(list) => {
            panel.devices_available = true;
            panel.devices = list
                .into_iter()
                .map(|device| CloudDeviceView {
                    name: device.name,
                    last_seen: relative_time(&device.last_seen_at),
                    current: device.current,
                })
                .collect();
        }
        None => {
            panel.devices_available = false;
        }
    }
    Ok(Some(panel))
}

async fn render_settings(
    state: &Arc<AppState>,
    user: &AuthUser,
    flash: &Flash,
    headers: &HeaderMap,
    extras: CloudExtras,
) -> Result<Html<String>> {
    crate::settings_view(
        state,
        user,
        flash,
        crate::groups::GroupExtras::default(),
        crate::sync::DeviceExtras::default(),
        extras,
        headers,
    )
    .await
}

fn error_text(error: &AppError) -> String {
    match error {
        AppError::CloudOffline => "Couldn't reach the cloud. Try again.".into(),
        other => other.user_message(),
    }
}

fn extras_error(message: String) -> CloudExtras {
    CloudExtras {
        error: message,
        ..CloudExtras::default()
    }
}

fn hub_url(state: &AppState) -> Result<String> {
    state.cloud_sync.hub_url.clone().ok_or(AppError::NotFound)
}

#[derive(Deserialize)]
pub(crate) struct EmailForm {
    #[serde(default)]
    pub(crate) email: String,
}

#[derive(Deserialize)]
pub(crate) struct CodeForm {
    #[serde(default)]
    pub(crate) code: String,
}

#[derive(Deserialize)]
pub(crate) struct KeyForm {
    #[serde(default)]
    pub(crate) key: String,
}

#[derive(Deserialize)]
pub(crate) struct PassphraseForm {
    #[serde(default)]
    pub(crate) passphrase: String,
}

#[derive(Deserialize)]
pub(crate) struct DeleteForm {
    #[serde(default)]
    pub(crate) scope: String,
}

pub(crate) async fn start_link(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    headers: HeaderMap,
    flash: Flash,
    Form(form): Form<EmailForm>,
) -> Result<Html<String>> {
    let email = form.email.trim().to_lowercase();
    if email.is_empty() || !email.contains('@') || email.chars().any(char::is_whitespace) {
        let extras = extras_error("Enter your email address.".into());
        return render_settings(&state, &user, &flash, &headers, extras).await;
    }
    let hub = hub_url(&state)?;
    let http = CloudHttp::new(&state.cloud_sync.client, &hub, None);
    match http.auth_start(&email).await {
        Ok(()) => {
            state.cloud_sync.pending.lock().insert(
                user.id.clone(),
                PendingLink {
                    email,
                    token: None,
                    is_new: false,
                    wrapped: None,
                    account: None,
                },
            );
            render_settings(&state, &user, &flash, &headers, CloudExtras::default()).await
        }
        Err(error) => {
            let extras = extras_error(error_text(&error));
            render_settings(&state, &user, &flash, &headers, extras).await
        }
    }
}

pub(crate) async fn verify_code(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    headers: HeaderMap,
    flash: Flash,
    Form(form): Form<CodeForm>,
) -> Result<Html<String>> {
    let pending = state.cloud_sync.pending.lock().get(&user.id).cloned();
    let Some(mut pending) = pending else {
        let extras = extras_error("Enter your email address to start again.".into());
        return render_settings(&state, &user, &flash, &headers, extras).await;
    };
    let code = form.code.trim();
    if code.is_empty() {
        let extras = extras_error("Enter the code from the email.".into());
        return render_settings(&state, &user, &flash, &headers, extras).await;
    }
    let hub = hub_url(&state)?;
    let http = CloudHttp::new(&state.cloud_sync.client, &hub, None);
    let verified = match http
        .auth_verify(&pending.email, code, "Recipe Repository server")
        .await
    {
        Ok(result) => result,
        Err(error) => {
            let extras = extras_error(error_text(&error));
            return render_settings(&state, &user, &flash, &headers, extras).await;
        }
    };
    let auth = CloudHttp::new(&state.cloud_sync.client, &hub, Some(verified.0.clone()));
    let wrapped = match auth.get_key().await {
        Ok(wrapped) => wrapped,
        Err(error) => {
            let extras = extras_error(error_text(&error));
            return render_settings(&state, &user, &flash, &headers, extras).await;
        }
    };
    let account = auth.account().await.ok();
    pending.token = Some(verified.0);
    pending.is_new = verified.1;
    pending.wrapped = wrapped;
    pending.account = account;
    state
        .cloud_sync
        .pending
        .lock()
        .insert(user.id.clone(), pending);
    render_settings(&state, &user, &flash, &headers, CloudExtras::default()).await
}

pub(crate) async fn cancel_link(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    headers: HeaderMap,
    flash: Flash,
) -> Result<Html<String>> {
    state.cloud_sync.pending.lock().remove(&user.id);
    render_settings(&state, &user, &flash, &headers, CloudExtras::default()).await
}

pub(crate) async fn unlock_key(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    headers: HeaderMap,
    flash: Flash,
    Form(form): Form<PassphraseForm>,
) -> Result<Response> {
    let pending = state.cloud_sync.pending.lock().get(&user.id).cloned();
    let Some(pending) = pending else {
        let extras = extras_error("Enter your email address to start again.".into());
        return Ok(render_settings(&state, &user, &flash, &headers, extras)
            .await?
            .into_response());
    };
    let Some(token) = pending.token.clone() else {
        let extras = extras_error("Enter the code from the email first.".into());
        return Ok(render_settings(&state, &user, &flash, &headers, extras)
            .await?
            .into_response());
    };
    let hub = hub_url(&state)?;
    let http = CloudHttp::new(&state.cloud_sync.client, &hub, Some(token.clone()));
    let wrapped = match http.get_key().await {
        Ok(Some(wrapped)) => wrapped,
        Ok(None) => {
            let extras = extras_error("This cloud account has no sync passphrase. Paste your key from another linked device instead.".into());
            return Ok(render_settings(&state, &user, &flash, &headers, extras)
                .await?
                .into_response());
        }
        Err(error) => {
            let extras = extras_error(error_text(&error));
            return Ok(render_settings(&state, &user, &flash, &headers, extras)
                .await?
                .into_response());
        }
    };
    let key = match crypto::unwrap_key(&wrapped, &form.passphrase) {
        Ok(key) => key,
        Err(_) => {
            let extras = extras_error(
                "That passphrase didn't unlock your cloud key. Check it and try again.".into(),
            );
            return Ok(render_settings(&state, &user, &flash, &headers, extras)
                .await?
                .into_response());
        }
    };
    finalize_link(&state, &user.id, &pending, &key, Some(true)).await?;
    Ok(flash_redirect("/settings#cloud", "cloud_linked"))
}

pub(crate) async fn link_with_key(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    headers: HeaderMap,
    flash: Flash,
    Form(form): Form<KeyForm>,
) -> Result<Response> {
    let pending = state.cloud_sync.pending.lock().get(&user.id).cloned();
    let Some(pending) = pending else {
        let extras = extras_error("Enter your email address to start again.".into());
        return Ok(render_settings(&state, &user, &flash, &headers, extras)
            .await?
            .into_response());
    };
    if pending.token.is_none() {
        let extras = extras_error("Enter the code from the email first.".into());
        return Ok(render_settings(&state, &user, &flash, &headers, extras)
            .await?
            .into_response());
    }
    let Some(key) = crypto::parse_key_qr(&form.key) else {
        let extras = extras_error(
            "That key could not be read. Paste the rrkey:1:… text from another linked device."
                .into(),
        );
        return Ok(render_settings(&state, &user, &flash, &headers, extras)
            .await?
            .into_response());
    };
    finalize_link(&state, &user.id, &pending, &key, None).await?;
    Ok(flash_redirect("/settings#cloud", "cloud_linked"))
}

pub(crate) async fn link_new_key(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    headers: HeaderMap,
    flash: Flash,
    Form(form): Form<PassphraseForm>,
) -> Result<Response> {
    let pending = state.cloud_sync.pending.lock().get(&user.id).cloned();
    let Some(pending) = pending else {
        let extras = extras_error("Enter your email address to start again.".into());
        return Ok(render_settings(&state, &user, &flash, &headers, extras)
            .await?
            .into_response());
    };
    let Some(token) = pending.token.clone() else {
        let extras = extras_error("Enter the code from the email first.".into());
        return Ok(render_settings(&state, &user, &flash, &headers, extras)
            .await?
            .into_response());
    };
    let key = crypto::new_library_key();
    let passphrase = form.passphrase;
    let set_passphrase = !passphrase.is_empty();
    if set_passphrase {
        let wrapped = crypto::wrap_key(&key, &passphrase)
            .map_err(|message| AppError::Internal(format!("cloud key wrap: {message}")))?;
        let http = CloudHttp::new(&state.cloud_sync.client, &pending_hub(&state)?, Some(token));
        if let Err(error) = http.put_key(Some(&wrapped)).await {
            let extras = extras_error(error_text(&error));
            return Ok(render_settings(&state, &user, &flash, &headers, extras)
                .await?
                .into_response());
        }
    }
    finalize_link(
        &state,
        &user.id,
        &pending,
        &key,
        Some(
            set_passphrase
                || pending
                    .account
                    .as_ref()
                    .is_some_and(|account| account.has_passphrase),
        ),
    )
    .await?;
    Ok(flash_redirect("/settings#cloud", "cloud_linked"))
}

fn pending_hub(state: &Arc<AppState>) -> Result<String> {
    hub_url(state)
}

async fn finalize_link(
    state: &Arc<AppState>,
    user_id: &str,
    pending: &PendingLink,
    key: &[u8; 32],
    has_passphrase_override: Option<bool>,
) -> Result<()> {
    let hub = hub_url(state)?;
    let token = pending
        .token
        .clone()
        .ok_or_else(|| AppError::BadRequest("Finish signing in with your code first.".into()))?;
    let devices = pending.account.as_ref().map(|account| account.devices);
    let has_passphrase = has_passphrase_override.or_else(|| {
        pending
            .account
            .as_ref()
            .map(|account| account.has_passphrase)
    });
    let notice = pending
        .account
        .as_ref()
        .and_then(|account| account.notice.clone())
        .unwrap_or_default();
    let encoded_key = crypto::encode_library_key(key);
    let mut tx = begin_write(&state.db).await?;
    sqlx::query("DELETE FROM cloud_link_docs WHERE user_id = ?")
        .bind(user_id)
        .execute(&mut *tx)
        .await?;
    sqlx::query(
        "INSERT INTO cloud_links(user_id,hub_url,token,library_key,email,last_rev,status,
                                 last_error,synced_at,devices,has_passphrase,notice)
         VALUES(?,?,?,?,?,0,'idle','',NULL,?,?,?)
         ON CONFLICT(user_id) DO UPDATE SET
           hub_url=excluded.hub_url,
           token=excluded.token,
           library_key=excluded.library_key,
           email=excluded.email,
           last_rev=0,
           status='idle',
           last_error='',
           synced_at=NULL,
           devices=excluded.devices,
           has_passphrase=excluded.has_passphrase,
           notice=excluded.notice",
    )
    .bind(user_id)
    .bind(&hub)
    .bind(&token)
    .bind(&encoded_key)
    .bind(&pending.email)
    .bind(devices)
    .bind(has_passphrase.map(|value| if value { 1i64 } else { 0i64 }))
    .bind(&notice)
    .execute(&mut *tx)
    .await?;
    set_app_notice(&mut tx, user_id, None).await?;
    tx.commit().await?;
    state.cloud_sync.pending.lock().remove(user_id);
    ensure_runner(state, user_id.to_string());
    info!(user_id = %user_id, "Cloud sync linked");
    Ok(())
}

pub(crate) async fn set_passphrase_settings(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    headers: HeaderMap,
    flash: Flash,
    Form(form): Form<PassphraseForm>,
) -> Result<Response> {
    if form.passphrase.is_empty() {
        let extras = extras_error("Enter a sync passphrase.".into());
        return Ok(render_settings(&state, &user, &flash, &headers, extras)
            .await?
            .into_response());
    }
    let Some(link) = load_link(&state.db, &user.id).await? else {
        let extras = extras_error("Cloud sync is not linked.".into());
        return Ok(render_settings(&state, &user, &flash, &headers, extras)
            .await?
            .into_response());
    };
    let key = crypto::decode_library_key(&link.library_key)
        .ok_or_else(|| AppError::Internal("the stored cloud library key is unreadable".into()))?;
    let wrapped = crypto::wrap_key(&key, &form.passphrase)
        .map_err(|message| AppError::Internal(format!("cloud key wrap: {message}")))?;
    let http = CloudHttp::new(
        &state.cloud_sync.client,
        link.base_url(),
        Some(link.token.clone()),
    );
    if let Err(error) = http.put_key(Some(&wrapped)).await {
        let extras = extras_error(error_text(&error));
        return Ok(render_settings(&state, &user, &flash, &headers, extras)
            .await?
            .into_response());
    }
    sqlx::query("UPDATE cloud_links SET has_passphrase = 1 WHERE user_id = ?")
        .bind(&user.id)
        .execute(&state.db)
        .await?;
    Ok(flash_redirect("/settings#cloud", "cloud_passphrase_set"))
}

pub(crate) async fn show_key(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    headers: HeaderMap,
    flash: Flash,
) -> Result<Html<String>> {
    if hub_url(&state).is_err() {
        return Err(AppError::NotFound);
    }
    let requires_link = load_link(&state.db, &user.id).await?.is_none();
    let extras = if requires_link {
        extras_error("Cloud sync is not linked.".into())
    } else {
        CloudExtras {
            show_key: true,
            ..CloudExtras::default()
        }
    };
    render_settings(&state, &user, &flash, &headers, extras).await
}

pub(crate) async fn sync_now_settings(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
) -> Result<Response> {
    if hub_url(&state).is_err() {
        return Err(AppError::NotFound);
    }
    if load_link(&state.db, &user.id).await?.is_none() {
        return Ok(flash_redirect("/settings#cloud", "cloud_sync_failed"));
    }
    let result = run_now(state.clone(), user.id.clone()).await;
    if load_link(&state.db, &user.id).await?.is_none() {
        return Ok(flash_redirect("/settings#cloud", "cloud_unlinked"));
    }
    match result {
        Ok(()) => Ok(flash_redirect("/settings#cloud", "cloud_synced")),
        Err(_) => Ok(flash_redirect("/settings#cloud", "cloud_sync_failed")),
    }
}

pub(crate) async fn unlink_settings(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
) -> Result<Response> {
    if hub_url(&state).is_err() {
        return Err(AppError::NotFound);
    }
    stop_runner(&state, &user.id).await;
    if let Some(link) = load_link(&state.db, &user.id).await? {
        let http = CloudHttp::new(
            &state.cloud_sync.client,
            link.base_url(),
            Some(link.token.clone()),
        );
        let _ = tokio::time::timeout(Duration::from_secs(5), http.delete_device()).await;
    }
    unlink_db(&state, &user.id, None).await?;
    Ok(flash_redirect("/settings#cloud", "cloud_unlinked"))
}

pub(crate) async fn delete_settings_page(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    headers: HeaderMap,
    flash: Flash,
) -> Result<Html<String>> {
    if hub_url(&state).is_err() {
        return Err(AppError::NotFound);
    }
    let extras = if load_link(&state.db, &user.id).await?.is_some() {
        CloudExtras {
            delete_panel: true,
            ..CloudExtras::default()
        }
    } else {
        extras_error("Cloud sync is not linked.".into())
    };
    render_settings(&state, &user, &flash, &headers, extras).await
}

pub(crate) async fn delete_settings(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    headers: HeaderMap,
    flash: Flash,
    Form(form): Form<DeleteForm>,
) -> Result<Response> {
    let scope = form.scope.as_str();
    if !matches!(scope, "cloud" | "local" | "all") {
        return Err(AppError::BadRequest(
            "That delete option is not valid.".into(),
        ));
    }
    if hub_url(&state).is_err() {
        return Err(AppError::NotFound);
    }
    let Some(link) = load_link(&state.db, &user.id).await? else {
        let extras = extras_error("Cloud sync is not linked.".into());
        return Ok(render_settings(&state, &user, &flash, &headers, extras)
            .await?
            .into_response());
    };
    // 1. Stop the engine and wait for any running pull or push.
    stop_runner(&state, &user.id).await;
    let http = CloudHttp::new(
        &state.cloud_sync.client,
        link.base_url(),
        Some(link.token.clone()),
    );
    if scope != "local" {
        // 2. Stops 1 and 3: delete the cloud account before touching local data.
        match http.delete_account().await {
            Ok(()) | Err(AppError::SyncGone) => {}
            Err(error) => {
                warn!(user_id = %user.id, %error, "Cloud account delete failed; nothing changed");
                ensure_runner(&state, user.id.clone());
                let extras = CloudExtras {
                    delete_panel: true,
                    error: "Couldn't reach the cloud. Nothing was deleted.".into(),
                    ..CloudExtras::default()
                };
                return Ok(render_settings(&state, &user, &flash, &headers, extras)
                    .await?
                    .into_response());
            }
        }
    } else {
        // 2. Stop 2: fresh guard check, then revoke this device best effort.
        let fresh = match http.account().await {
            Ok(account) => {
                sqlx::query(
                    "UPDATE cloud_links SET devices = ?, has_passphrase = ?, notice = ? WHERE user_id = ?",
                )
                .bind(account.devices)
                .bind(if account.has_passphrase { 1i64 } else { 0i64 })
                .bind(account.notice.clone().unwrap_or_default())
                .bind(&user.id)
                .execute(&state.db)
                .await?;
                Some(account)
            }
            Err(_) => None,
        };
        let devices = fresh
            .as_ref()
            .map(|account| account.devices)
            .or(link.devices);
        let has_passphrase = fresh
            .as_ref()
            .map(|account| account.has_passphrase)
            .or_else(|| link.has_passphrase.map(|value| value != 0));
        let guard = match (devices, has_passphrase) {
            (Some(devices), Some(has_passphrase)) => devices <= 1 && !has_passphrase,
            _ => true,
        };
        if guard {
            ensure_runner(&state, user.id.clone());
            let extras = CloudExtras {
                delete_panel: true,
                error: GUARD_MESSAGE.into(),
                ..CloudExtras::default()
            };
            return Ok(render_settings(&state, &user, &flash, &headers, extras)
                .await?
                .into_response());
        }
        let _ = tokio::time::timeout(Duration::from_secs(5), http.delete_device()).await;
    }
    // 3. Unlink: forget the token, key, link state, and link docs.
    unlink_db(&state, &user.id, None).await?;
    // 4. Stops 2 and 3: wipe the local library in one transaction, then clear
    // sync_docs so no tombstones linger and reach any Android hub client.
    if scope != "cloud" {
        wipe_library(&state.db, &user.id).await?;
    }
    let key = match scope {
        "cloud" => "deleted_cloud",
        "local" => "deleted_local",
        _ => "deleted_all",
    };
    Ok(flash_redirect("/settings#cloud", key))
}

async fn unlink_db(state: &Arc<AppState>, user_id: &str, notice: Option<&str>) -> Result<()> {
    let mut tx = begin_write(&state.db).await?;
    sqlx::query("DELETE FROM cloud_link_docs WHERE user_id = ?")
        .bind(user_id)
        .execute(&mut *tx)
        .await?;
    sqlx::query("DELETE FROM cloud_links WHERE user_id = ?")
        .bind(user_id)
        .execute(&mut *tx)
        .await?;
    set_app_notice(&mut tx, user_id, notice).await?;
    tx.commit().await?;
    state.cloud_sync.pending.lock().remove(user_id);
    Ok(())
}

async fn wipe_library(db: &SqlitePool, user_id: &str) -> Result<()> {
    let mut tx = begin_write(db).await?;
    for statement in [
        "DELETE FROM recipe_thumbnail_candidates
         WHERE recipe_id IN (SELECT id FROM recipes WHERE user_id = ?1)",
        "DELETE FROM draft_thumbnails
         WHERE draft_id IN (SELECT id FROM ai_drafts WHERE user_id = ?1)",
        "DELETE FROM ai_drafts WHERE user_id = ?1",
        "DELETE FROM recipe_notes WHERE user_id = ?1",
        "DELETE FROM recipe_chat_messages WHERE user_id = ?1",
        "DELETE FROM recipes WHERE user_id = ?1",
        "DELETE FROM sync_photo_index WHERE user_id = ?1",
        "DELETE FROM sync_blobs WHERE user_id = ?1",
        "DELETE FROM sync_docs WHERE user_id = ?1",
    ] {
        sqlx::query(statement)
            .bind(user_id)
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await?;
    info!(user_id = %user_id, "Local library wiped by cloud Delete control");
    Ok(())
}

// ---------------------------------------------------------------------------
// Cloud HTTP client (sync/SCHEMA.md /v1)
// ---------------------------------------------------------------------------

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WireDoc {
    id: String,
    kind: String,
    #[serde(default)]
    rev: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    base_rev: Option<i64>,
    #[serde(default)]
    deleted: bool,
    #[serde(default)]
    blobs: Vec<String>,
    #[serde(default)]
    body: Option<String>,
}

struct ChangesPage {
    docs: Vec<WireDoc>,
    next: i64,
    more: bool,
    reset: bool,
}

struct PushResult {
    revs: HashMap<String, i64>,
    next: i64,
}

#[derive(Clone)]
struct HubDevice {
    name: String,
    last_seen_at: String,
    current: bool,
}

#[derive(Clone)]
struct CloudHttp {
    client: reqwest::Client,
    base: String,
    token: Option<String>,
}

impl CloudHttp {
    fn new(client: &reqwest::Client, base: &str, token: Option<String>) -> Self {
        Self {
            client: client.clone(),
            base: base.trim_end_matches('/').to_string(),
            token,
        }
    }

    fn url(&self, path: &str) -> String {
        format!("{}{}", self.base, path)
    }

    fn request(&self, method: Method, path: &str, auth: bool) -> reqwest::RequestBuilder {
        let builder = self.client.request(method, self.url(path));
        if auth {
            if let Some(token) = &self.token {
                builder.bearer_auth(token)
            } else {
                builder
            }
        } else {
            builder
        }
    }

    fn hub_error(status: StatusCode, body: &Value) -> AppError {
        let code = body.get("code").and_then(Value::as_str).unwrap_or("");
        let message = body
            .get("message")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        match status.as_u16() {
            401 if code == "bad_code" => AppError::SyncBadCode(if message.is_empty() {
                "That code is not valid or has expired.".into()
            } else {
                message
            }),
            401 => AppError::SyncUnauthorized,
            410 => AppError::SyncGone,
            409 => AppError::SyncConflict(
                body.get("conflicts")
                    .and_then(Value::as_array)
                    .cloned()
                    .unwrap_or_default(),
            ),
            422 => AppError::SyncMissingBlob(
                body.get("blobs")
                    .and_then(Value::as_array)
                    .map(|items| {
                        items
                            .iter()
                            .filter_map(Value::as_str)
                            .map(String::from)
                            .collect()
                    })
                    .unwrap_or_default(),
            ),
            413 => AppError::SyncTooLarge(if message.is_empty() {
                "Cloud storage is full.".into()
            } else {
                message
            }),
            429 => AppError::SyncRateLimited(if message.is_empty() {
                "Sync paused until tomorrow".into()
            } else {
                message
            }),
            400 => AppError::SyncInvalidRequest(if message.is_empty() {
                "Invalid request.".into()
            } else {
                message
            }),
            other => AppError::Internal(format!("cloud hub answered {other} {code}: {message}")),
        }
    }

    async fn json_reply(&self, response: reqwest::Response) -> Result<Value> {
        let status = StatusCode::from_u16(response.status().as_u16())
            .map_err(|_| AppError::Internal("cloud hub sent an invalid status".into()))?;
        let bytes = response.bytes().await.map_err(|_| AppError::CloudOffline)?;
        let value: Value = if bytes.is_empty() {
            Value::Null
        } else {
            serde_json::from_slice(&bytes).unwrap_or(Value::Null)
        };
        if status.is_success() {
            Ok(value)
        } else {
            Err(Self::hub_error(status, &value))
        }
    }

    async fn send_json(
        &self,
        method: Method,
        path: &str,
        auth: bool,
        body: Option<&Value>,
    ) -> Result<Value> {
        let mut builder = self.request(method, path, auth);
        if let Some(body) = body {
            builder = builder.json(body);
        }
        let response = builder.send().await.map_err(|_| AppError::CloudOffline)?;
        self.json_reply(response).await
    }

    async fn auth_start(&self, email: &str) -> Result<()> {
        self.send_json(
            Method::POST,
            "/v1/auth/start",
            false,
            Some(&json!({ "email": email })),
        )
        .await?;
        Ok(())
    }

    async fn auth_verify(
        &self,
        email: &str,
        code: &str,
        device_name: &str,
    ) -> Result<(String, bool)> {
        let value = self
            .send_json(
                Method::POST,
                "/v1/auth/verify",
                false,
                Some(&json!({
                    "email": email,
                    "code": code,
                    "deviceName": device_name,
                })),
            )
            .await?;
        let token = value
            .get("token")
            .and_then(Value::as_str)
            .ok_or_else(|| AppError::Internal("cloud hub sent no token".into()))?
            .to_string();
        let is_new = value.get("isNew").and_then(Value::as_bool).unwrap_or(false);
        Ok((token, is_new))
    }

    async fn account(&self) -> Result<AccountInfo> {
        let value = self
            .send_json(Method::GET, "/v1/account", true, None)
            .await?;
        Ok(AccountInfo {
            devices: value.get("devices").and_then(Value::as_i64).unwrap_or(0),
            has_passphrase: value
                .get("hasPassphrase")
                .and_then(Value::as_bool)
                .unwrap_or(true),
            notice: value
                .get("notice")
                .and_then(Value::as_str)
                .map(String::from),
        })
    }

    async fn get_key(&self) -> Result<Option<crypto::WrappedKey>> {
        let value = self.send_json(Method::GET, "/v1/key", true, None).await?;
        let wrapped = value.get("wrapped").cloned().unwrap_or(Value::Null);
        crypto::parse_wrapped_key(&wrapped)
            .map_err(|message| AppError::Internal(format!("cloud wrapped key: {message}")))
    }

    async fn put_key(&self, wrapped: Option<&crypto::WrappedKey>) -> Result<()> {
        let body = match wrapped {
            Some(wrapped) => json!({ "wrapped": wrapped }),
            None => json!({ "wrapped": Value::Null }),
        };
        self.send_json(Method::PUT, "/v1/key", true, Some(&body))
            .await?;
        Ok(())
    }

    async fn devices(&self) -> Result<Vec<HubDevice>> {
        let value = self
            .send_json(Method::GET, "/v1/devices", true, None)
            .await?;
        let mut devices = Vec::new();
        for item in value
            .get("devices")
            .and_then(Value::as_array)
            .into_iter()
            .flatten()
        {
            let name = item
                .get("name")
                .and_then(Value::as_str)
                .unwrap_or("Device")
                .to_string();
            let last_seen_at = item
                .get("lastSeenAt")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string();
            let current = item
                .get("current")
                .and_then(Value::as_bool)
                .unwrap_or(false);
            devices.push(HubDevice {
                name,
                last_seen_at,
                current,
            });
        }
        Ok(devices)
    }

    async fn delete_account(&self) -> Result<()> {
        self.send_json(Method::DELETE, "/v1/account", true, None)
            .await?;
        Ok(())
    }

    async fn delete_device(&self) -> Result<()> {
        self.send_json(Method::DELETE, "/v1/device", true, None)
            .await?;
        Ok(())
    }

    async fn changes(&self, since: i64, limit: i64) -> Result<ChangesPage> {
        let value = self
            .send_json(
                Method::GET,
                &format!("/v1/changes?since={since}&limit={limit}"),
                true,
                None,
            )
            .await?;
        let mut docs = Vec::new();
        for item in value
            .get("docs")
            .and_then(Value::as_array)
            .into_iter()
            .flatten()
        {
            let doc: WireDoc = serde_json::from_value(item.clone())
                .map_err(|_| AppError::Internal("cloud hub sent an invalid document".into()))?;
            docs.push(doc);
        }
        Ok(ChangesPage {
            docs,
            next: value.get("next").and_then(Value::as_i64).unwrap_or(since),
            more: value.get("more").and_then(Value::as_bool).unwrap_or(false),
            reset: value.get("reset").and_then(Value::as_bool).unwrap_or(false),
        })
    }

    async fn push(&self, docs: &[WireDoc]) -> Result<PushResult> {
        let value = self
            .send_json(
                Method::POST,
                "/v1/push",
                true,
                Some(&json!({ "docs": docs })),
            )
            .await?;
        let mut revs = HashMap::new();
        if let Some(map) = value.get("revs").and_then(Value::as_object) {
            for (id, rev) in map {
                if let Some(rev) = rev.as_i64() {
                    revs.insert(id.clone(), rev);
                }
            }
        }
        Ok(PushResult {
            revs,
            next: value.get("next").and_then(Value::as_i64).unwrap_or(0),
        })
    }

    async fn head_blob(&self, id: &str) -> Result<bool> {
        let response = self
            .request(Method::HEAD, &format!("/v1/blobs/{id}"), true)
            .send()
            .await
            .map_err(|_| AppError::CloudOffline)?;
        let status = StatusCode::from_u16(response.status().as_u16())
            .map_err(|_| AppError::Internal("cloud hub sent an invalid status".into()))?;
        if status.is_success() {
            return Ok(true);
        }
        if status == StatusCode::NOT_FOUND {
            return Ok(false);
        }
        Err(Self::hub_error(status, &Value::Null))
    }

    async fn get_blob(&self, id: &str) -> Result<Option<Vec<u8>>> {
        let response = self
            .request(Method::GET, &format!("/v1/blobs/{id}"), true)
            .send()
            .await
            .map_err(|_| AppError::CloudOffline)?;
        let status = StatusCode::from_u16(response.status().as_u16())
            .map_err(|_| AppError::Internal("cloud hub sent an invalid status".into()))?;
        if status == StatusCode::NOT_FOUND {
            return Ok(None);
        }
        let bytes = response.bytes().await.map_err(|_| AppError::CloudOffline)?;
        if status.is_success() {
            return Ok(Some(bytes.to_vec()));
        }
        let value: Value = serde_json::from_slice(&bytes).unwrap_or(Value::Null);
        Err(Self::hub_error(status, &value))
    }

    async fn put_blob(&self, id: &str, bytes: Vec<u8>) -> Result<()> {
        let response = self
            .request(Method::PUT, &format!("/v1/blobs/{id}"), true)
            .header(reqwest::header::CONTENT_TYPE, "application/octet-stream")
            .body(bytes)
            .send()
            .await
            .map_err(|_| AppError::CloudOffline)?;
        self.json_reply(response).await?;
        Ok(())
    }
}

// ---------------------------------------------------------------------------
// Sync engine: pull, apply with echo suppression, merge, push
// ---------------------------------------------------------------------------

struct SyncCtx<'a> {
    state: &'a Arc<AppState>,
    user_id: &'a str,
    key: [u8; 32],
    http: CloudHttp,
    last_rev: i64,
}

struct LocalCloudDoc {
    id: String,
    kind: String,
    seq: i64,
    deleted: bool,
    body: Option<Value>,
    blobs: Vec<String>,
    blob_bytes: HashMap<String, Vec<u8>>,
    base_rev: i64,
}

/// Runs one sync pass now (the Settings "Sync now" button and tests).
pub(crate) async fn run_now(state: Arc<AppState>, user_id: String) -> Result<()> {
    let runner = ensure_runner(&state, user_id.clone());
    let _guard = runner.lock.lock().await;
    run_link_once(&state, &user_id).await
}

async fn run_link_once(state: &Arc<AppState>, user_id: &str) -> Result<()> {
    let Some(link) = load_link(&state.db, user_id).await? else {
        return Ok(());
    };
    let Some(key) = crypto::decode_library_key(&link.library_key) else {
        update_link_error(
            &state.db,
            user_id,
            "error",
            "The cloud library key is missing.",
        )
        .await?;
        return Err(AppError::Internal(
            "the stored cloud library key is unreadable".into(),
        ));
    };
    sqlx::query("UPDATE cloud_links SET status = 'syncing', last_error = '' WHERE user_id = ?")
        .bind(user_id)
        .execute(&state.db)
        .await?;
    let http = CloudHttp::new(
        &state.cloud_sync.client,
        link.base_url(),
        Some(link.token.clone()),
    );
    let mut ctx = SyncCtx {
        state,
        user_id,
        key,
        http,
        last_rev: link.last_rev,
    };
    match run_loop(&mut ctx).await {
        Ok(rejected) => {
            let account = match ctx.http.account().await {
                Ok(account) => Some(account),
                Err(AppError::SyncUnauthorized) => {
                    unlink_db(
                        state,
                        user_id,
                        Some("Sync was signed out. Recipes on this device are kept."),
                    )
                    .await?;
                    info!(user_id = %user_id, "Cloud sync unlinked after 401");
                    return Ok(());
                }
                Err(AppError::SyncGone) => {
                    unlink_db(
                        state,
                        user_id,
                        Some("Your cloud account was deleted. Recipes on this device are kept."),
                    )
                    .await?;
                    info!(user_id = %user_id, "Cloud sync unlinked after 410");
                    return Ok(());
                }
                Err(_) => None,
            };
            let now = stamp();
            if let Some(account) = account {
                sqlx::query(
                    "UPDATE cloud_links
                     SET status = 'idle', last_error = '', synced_at = ?,
                         devices = ?, has_passphrase = ?, notice = ?
                     WHERE user_id = ?",
                )
                .bind(&now)
                .bind(account.devices)
                .bind(if account.has_passphrase { 1i64 } else { 0i64 })
                .bind(account.notice.unwrap_or_default())
                .bind(user_id)
                .execute(&state.db)
                .await?;
            } else {
                sqlx::query(
                    "UPDATE cloud_links
                     SET status = 'idle', last_error = '', synced_at = ?
                     WHERE user_id = ?",
                )
                .bind(&now)
                .bind(user_id)
                .execute(&state.db)
                .await?;
            }
            if rejected > 0 {
                warn!(user_id = %user_id, rejected, "Cloud sync left out invalid documents");
            }
            Ok(())
        }
        Err(AppError::SyncUnauthorized) => {
            unlink_db(
                state,
                user_id,
                Some("Sync was signed out. Recipes on this device are kept."),
            )
            .await?;
            info!(user_id = %user_id, "Cloud sync unlinked after 401");
            Ok(())
        }
        Err(AppError::SyncGone) => {
            unlink_db(
                state,
                user_id,
                Some("Your cloud account was deleted. Recipes on this device are kept."),
            )
            .await?;
            info!(user_id = %user_id, "Cloud sync unlinked after 410");
            Ok(())
        }
        Err(error) => {
            let (status, message) = status_error_line(&error);
            update_link_error(&state.db, user_id, status, &message).await?;
            Err(error)
        }
    }
}

fn status_error_line(error: &AppError) -> (&'static str, String) {
    match error {
        AppError::CloudOffline => ("offline", "Offline".into()),
        AppError::SyncRateLimited(_) => ("error", "Sync paused until tomorrow".into()),
        AppError::SyncTooLarge(_) => ("error", "Cloud storage is full".into()),
        AppError::BadRequest(message) if message == "Sync is busy, will retry" => {
            ("error", message.clone())
        }
        AppError::Internal(_) => ("error", "Sync failed. Try again.".into()),
        other => ("error", other.user_message()),
    }
}

async fn update_link_error(
    db: &SqlitePool,
    user_id: &str,
    status: &str,
    message: &str,
) -> Result<()> {
    sqlx::query("UPDATE cloud_links SET status = ?, last_error = ? WHERE user_id = ?")
        .bind(status)
        .bind(message)
        .bind(user_id)
        .execute(db)
        .await?;
    Ok(())
}

async fn run_loop(ctx: &mut SyncCtx<'_>) -> Result<usize> {
    let empty = HashSet::new();
    let mut rejected = pull_all(ctx, &empty).await?;
    push_all(ctx).await?;
    rejected += pull_all(ctx, &empty).await?;
    Ok(rejected)
}

async fn pull_all(ctx: &mut SyncCtx<'_>, skip_ids: &HashSet<String>) -> Result<usize> {
    let mut rejected = 0usize;
    let mut reset_done = false;
    loop {
        let page = ctx.http.changes(ctx.last_rev, 500).await?;
        if page.reset {
            if reset_done {
                return Err(AppError::BadRequest("Sync is busy, will retry".into()));
            }
            reset_done = true;
            let mut tx = begin_write(&ctx.state.db).await?;
            sqlx::query("DELETE FROM cloud_link_docs WHERE user_id = ?")
                .bind(ctx.user_id)
                .execute(&mut *tx)
                .await?;
            sqlx::query("UPDATE cloud_links SET last_rev = 0 WHERE user_id = ?")
                .bind(ctx.user_id)
                .execute(&mut *tx)
                .await?;
            tx.commit().await?;
            ctx.last_rev = 0;
            continue;
        }
        for doc in &page.docs {
            if skip_ids.contains(&doc.id) {
                continue;
            }
            match process_change(ctx, doc).await {
                Ok(()) => {}
                Err(error) if is_bad_document(&error) => {
                    warn!(user_id = %ctx.user_id, doc_id = %doc.id, "Skipped cloud sync document");
                    rejected += 1;
                }
                Err(error) => return Err(error),
            }
        }
        let next = ctx.last_rev.max(page.next);
        if next != ctx.last_rev {
            sqlx::query("UPDATE cloud_links SET last_rev = ? WHERE user_id = ?")
                .bind(next)
                .bind(ctx.user_id)
                .execute(&ctx.state.db)
                .await?;
            ctx.last_rev = next;
        }
        if !page.more {
            break;
        }
        if page.docs.is_empty() && page.next <= ctx.last_rev {
            break;
        }
    }
    Ok(rejected)
}

fn is_bad_document(error: &AppError) -> bool {
    matches!(
        error,
        AppError::SyncInvalidRequest(_) | AppError::SyncMissingBlob(_)
    )
}

fn bad_document(message: impl Into<String>) -> AppError {
    AppError::SyncInvalidRequest(message.into())
}

async fn process_change(ctx: &SyncCtx<'_>, doc: &WireDoc) -> Result<()> {
    let local_row = load_sync_doc(&ctx.state.db, ctx.user_id, &doc.id).await?;
    let link_doc = load_link_doc(&ctx.state.db, ctx.user_id, &doc.id).await?;
    let applied_seq = link_doc.as_ref().map_or(0, |link| link.applied_seq);
    let dirty = local_row.as_ref().is_some_and(|row| row.seq > applied_seq);
    if dirty {
        // A local change is still unpushed: let the push conflict and merge
        // handle both copies instead of overwriting the local one here.
        return Ok(());
    }
    if let Some(link_doc) = &link_doc
        && link_doc.hub_rev >= doc.rev
    {
        return Ok(());
    }
    let kind = valid_kind(&doc.kind)?;
    if doc.deleted {
        return apply_cloud_tombstone(ctx, &doc.id, kind, doc.rev).await;
    }
    let encoded = doc
        .body
        .as_deref()
        .ok_or_else(|| bad_document(format!("Document {} has no body", doc.id)))?;
    let plain = crypto::open_document_body(&ctx.key, &doc.id, kind, encoded)
        .map_err(|message| bad_document(format!("Document {}: {message}", doc.id)))?;
    let cloud_body: Value = serde_json::from_slice(&plain)
        .map_err(|_| bad_document(format!("Document {} body is not JSON", doc.id)))?;
    if !cloud_body.is_object() {
        return Err(bad_document(format!(
            "Document {} body is not an object",
            doc.id
        )));
    }
    apply_live_cloud_doc(
        ctx,
        &doc.id,
        kind,
        doc.rev,
        &cloud_body,
        &doc.blobs,
        None,
        false,
    )
    .await
}

fn valid_kind(kind: &str) -> Result<&str> {
    match kind {
        "recipe" | "version" | "note" | "chat" => Ok(kind),
        other => Err(bad_document(format!("Unknown document kind {other}"))),
    }
}

async fn apply_cloud_tombstone(
    ctx: &SyncCtx<'_>,
    doc_id: &str,
    kind: &str,
    rev: i64,
) -> Result<()> {
    let push = PushDoc {
        id: doc_id.to_string(),
        kind: kind.to_string(),
        base_rev: 0,
        deleted: true,
        blobs: Vec::new(),
        body: None,
    };
    let prepared = sync::prepare_push_docs(vec![push])?;
    let mut tx = begin_write(&ctx.state.db).await?;
    let before_seq: i64 =
        sqlx::query_scalar("SELECT COALESCE(MAX(seq), 0) FROM sync_docs WHERE user_id = ?")
            .bind(ctx.user_id)
            .fetch_one(&mut *tx)
            .await?;
    let outcome = sync::apply_prepared_in_tx(&mut tx, ctx.user_id, prepared).await?;
    let seq = outcome.revs.get(doc_id).copied().unwrap_or(0);
    // A recipe tombstone cascades to its child tombstones; suppress those
    // local trigger echoes too, as Android's applyBodyInTx does.
    let changed: Vec<(String, i64)> = sqlx::query_as(
        "SELECT doc_id,seq FROM sync_docs
         WHERE user_id = ? AND seq > ? AND doc_id <> ?",
    )
    .bind(ctx.user_id)
    .bind(before_seq)
    .bind(doc_id)
    .fetch_all(&mut *tx)
    .await?;
    for (changed_id, changed_seq) in changed {
        set_link_doc_applied_seq(&mut tx, ctx.user_id, &changed_id, changed_seq).await?;
    }
    upsert_link_doc(&mut tx, ctx.user_id, doc_id, rev, seq, true, None).await?;
    tx.commit().await?;
    for recipe_id in outcome.refresh_recipes {
        crate::moments::spawn_recipe_refresh(ctx.state, ctx.user_id, &recipe_id);
    }
    info!(user_id = %ctx.user_id, doc_id = %doc_id, kind, rev, "Applied cloud tombstone");
    Ok(())
}

#[allow(clippy::too_many_arguments)]
async fn apply_live_cloud_doc(
    ctx: &SyncCtx<'_>,
    doc_id: &str,
    kind: &str,
    rev: i64,
    cloud_body: &Value,
    blob_ids: &[String],
    extra_version: Option<&Value>,
    keep_dirty: bool,
) -> Result<()> {
    let mut referenced: Vec<String> = blob_ids.to_vec();
    if let Some(photo) = cloud_body.get("photo").and_then(Value::as_str)
        && !photo.is_empty()
        && !referenced.iter().any(|id| id == photo)
    {
        referenced.push(photo.to_string());
    }
    let mut downloaded: HashMap<String, (String, Vec<u8>)> = HashMap::new();
    for blob_id in &referenced {
        if downloaded.contains_key(blob_id) {
            continue;
        }
        if !sync::is_blob_id(blob_id) {
            return Err(bad_document(format!(
                "Document {doc_id} references an invalid blob id"
            )));
        }
        let Some(encrypted) = ctx.http.get_blob(blob_id).await? else {
            return Err(bad_document(format!(
                "Document {doc_id} references a missing blob"
            )));
        };
        let jpeg = crypto::open_blob(&ctx.key, blob_id, &encrypted).map_err(|_| {
            bad_document(format!("Document {doc_id}: a photo could not be decrypted"))
        })?;
        let local_id = crypto::sha256_hex(&jpeg);
        downloaded.insert(blob_id.clone(), (local_id, jpeg));
    }
    let mut local_body = cloud_body.clone();
    if let (Some(Value::String(photo)), Value::Object(map)) =
        (local_body.get("photo").cloned(), &mut local_body)
        && let Some((local_id, _)) = downloaded.get(&photo)
    {
        map.insert("photo".into(), Value::String(local_id.clone()));
    }
    let push = PushDoc {
        id: doc_id.to_string(),
        kind: kind.to_string(),
        base_rev: 0,
        deleted: false,
        blobs: Vec::new(),
        body: Some(local_body),
    };
    let prepared = sync::prepare_push_docs(vec![push])?;
    let base_body = serde_json::to_string(cloud_body)
        .map_err(|error| AppError::Internal(format!("cloud base body: {error}")))?;
    let mut tx = begin_write(&ctx.state.db).await?;
    let now = stamp();
    for (local_id, jpeg) in downloaded.values() {
        sqlx::query("INSERT OR IGNORE INTO sync_blobs(user_id,id,jpeg,created_at) VALUES(?,?,?,?)")
            .bind(ctx.user_id)
            .bind(local_id)
            .bind(jpeg)
            .bind(&now)
            .execute(&mut *tx)
            .await?;
    }
    let before_seq: i64 =
        sqlx::query_scalar("SELECT COALESCE(MAX(seq), 0) FROM sync_docs WHERE user_id = ?")
            .bind(ctx.user_id)
            .fetch_one(&mut *tx)
            .await?;
    let mut keep_dirty_ids = HashSet::new();
    if kind == "version" {
        keep_dirty_ids = renumber_version_clash_in_tx(ctx, &mut tx, doc_id, cloud_body).await?;
    }
    let outcome = sync::apply_prepared_in_tx(&mut tx, ctx.user_id, prepared).await?;
    let seq = outcome
        .revs
        .get(doc_id)
        .copied()
        .ok_or_else(|| AppError::Internal("applied cloud document had no local seq".into()))?;
    let changed: Vec<(String, i64)> = sqlx::query_as(
        "SELECT doc_id,seq FROM sync_docs
         WHERE user_id = ? AND seq > ? AND doc_id <> ?",
    )
    .bind(ctx.user_id)
    .bind(before_seq)
    .bind(doc_id)
    .fetch_all(&mut *tx)
    .await?;
    for (changed_id, changed_seq) in changed {
        if keep_dirty_ids.contains(&changed_id) {
            continue;
        }
        set_link_doc_applied_seq(&mut tx, ctx.user_id, &changed_id, changed_seq).await?;
    }
    if keep_dirty {
        set_link_doc_dirty(&mut tx, ctx.user_id, doc_id, rev, false, Some(&base_body)).await?;
    } else {
        upsert_link_doc(
            &mut tx,
            ctx.user_id,
            doc_id,
            rev,
            seq,
            false,
            Some(&base_body),
        )
        .await?;
    }
    let mut refresh = outcome.refresh_recipes;
    if let Some(extra) = extra_version {
        let version_id = insert_extra_version_in_tx(ctx, &mut tx, doc_id, extra).await?;
        upsert_link_doc(&mut tx, ctx.user_id, &version_id, 0, 0, false, None).await?;
        refresh.push(doc_id.to_string());
    }
    tx.commit().await?;
    for recipe_id in refresh {
        crate::moments::spawn_recipe_refresh(ctx.state, ctx.user_id, &recipe_id);
    }
    info!(user_id = %ctx.user_id, doc_id = %doc_id, kind, rev, "Applied cloud document");
    Ok(())
}

async fn renumber_version_clash_in_tx(
    ctx: &SyncCtx<'_>,
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
    incoming_id: &str,
    incoming_body: &Value,
) -> Result<HashSet<String>> {
    let mut keep_dirty = HashSet::new();
    let Some(number) = incoming_body.get("number").and_then(Value::as_i64) else {
        return Ok(keep_dirty);
    };
    let Some(recipe_id) = incoming_body.get("recipeId").and_then(Value::as_str) else {
        return Ok(keep_dirty);
    };
    let rows: Vec<(String, i64, String)> = sqlx::query_as(
        "SELECT v.id,v.version,v.created_at FROM recipe_versions v
         JOIN recipes r ON r.id = v.recipe_id
         WHERE v.recipe_id = ? AND r.user_id = ? AND v.id <> ?
         ORDER BY v.version, v.created_at, v.id",
    )
    .bind(recipe_id)
    .bind(ctx.user_id)
    .bind(incoming_id)
    .fetch_all(&mut **tx)
    .await?;
    let colliding: Vec<VersionRef> = rows
        .into_iter()
        .filter(|(_, version, _)| *version == number)
        .map(|(id, version, created_at)| VersionRef {
            id,
            number: version,
            created_at,
            body: Value::Null,
        })
        .collect();
    if colliding.is_empty() {
        return Ok(keep_dirty);
    }
    let max_local: Option<i64> =
        sqlx::query_scalar("SELECT MAX(version) FROM recipe_versions WHERE recipe_id = ?")
            .bind(recipe_id)
            .fetch_one(&mut **tx)
            .await?;
    let max_counter: Option<i64> =
        sqlx::query_scalar("SELECT last_version FROM recipe_version_counters WHERE recipe_id = ?")
            .bind(recipe_id)
            .fetch_optional(&mut **tx)
            .await?;
    let max_number = max_local
        .unwrap_or(0)
        .max(max_counter.unwrap_or(0))
        .max(number);
    let note_rows: Vec<(String, Option<i64>)> =
        sqlx::query_as("SELECT id,version FROM recipe_notes WHERE recipe_id = ? AND user_id = ?")
            .bind(recipe_id)
            .bind(ctx.user_id)
            .fetch_all(&mut **tx)
            .await?;
    let notes: Vec<NoteVersionRef> = note_rows
        .into_iter()
        .map(|(id, version)| NoteVersionRef { id, version })
        .collect();
    let plan = merge::plan_version_clash(&colliding, &HashSet::from([number]), max_number, &notes);
    let now = stamp();
    for renumber in plan.renumbered {
        sqlx::query("UPDATE recipe_versions SET version = ? WHERE id = ? AND recipe_id = ?")
            .bind(renumber.new_number)
            .bind(&renumber.id)
            .bind(recipe_id)
            .execute(&mut **tx)
            .await?;
        sqlx::query(
            "INSERT INTO recipe_version_counters(recipe_id,last_version) VALUES(?,?)
             ON CONFLICT(recipe_id) DO UPDATE SET
               last_version = MAX(last_version, excluded.last_version)",
        )
        .bind(recipe_id)
        .bind(renumber.new_number)
        .execute(&mut **tx)
        .await?;
        keep_dirty.insert(renumber.id);
    }
    for update in plan.note_updates {
        sqlx::query(
            "UPDATE recipe_notes SET version = ?, updated_at = ?
             WHERE id = ? AND user_id = ?",
        )
        .bind(update.version)
        .bind(&now)
        .bind(&update.id)
        .bind(ctx.user_id)
        .execute(&mut **tx)
        .await?;
        keep_dirty.insert(update.id);
    }
    Ok(keep_dirty)
}

async fn insert_extra_version_in_tx(
    ctx: &SyncCtx<'_>,
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
    _recipe_id: &str,
    body: &Value,
) -> Result<String> {
    let version_id = Uuid::new_v4().to_string();
    let push = PushDoc {
        id: version_id.clone(),
        kind: "version".into(),
        base_rev: 0,
        deleted: false,
        blobs: Vec::new(),
        body: Some(body.clone()),
    };
    let prepared = sync::prepare_push_docs(vec![push])?;
    let _outcome = sync::apply_prepared_in_tx(tx, ctx.user_id, prepared).await?;
    Ok(version_id)
}

async fn push_all(ctx: &mut SyncCtx<'_>) -> Result<()> {
    let mut conflict_rounds = 0usize;
    loop {
        let pending: Vec<(String, String, i64, i64, i64)> = sqlx::query_as(
            "SELECT d.doc_id, d.kind, d.seq, d.deleted, COALESCE(l.hub_rev, 0)
             FROM sync_docs d
             LEFT JOIN cloud_link_docs l
               ON l.user_id = d.user_id AND l.doc_id = d.doc_id
             WHERE d.user_id = ? AND d.seq > COALESCE(l.applied_seq, 0)
             ORDER BY d.seq",
        )
        .bind(ctx.user_id)
        .fetch_all(&ctx.state.db)
        .await?;
        if pending.is_empty() {
            return Ok(());
        }
        let mut batch: Vec<LocalCloudDoc> = Vec::new();
        let mut estimate_total = 0usize;
        for (doc_id, kind, seq, deleted, base_rev) in pending {
            let row = SyncDocRow {
                doc_id,
                kind,
                seq,
                deleted,
            };
            let built = build_local_cloud_doc(ctx, &row, base_rev).await?;
            let estimate = built
                .body
                .as_ref()
                .map(|body| serde_json::to_vec(body).map(|b| b.len()).unwrap_or(0))
                .unwrap_or(0)
                * 2
                + 2048;
            if !batch.is_empty()
                && (batch.len() >= PUSH_DOC_LIMIT || estimate_total + estimate > MAX_BATCH_BYTES)
            {
                break;
            }
            estimate_total += estimate;
            batch.push(built);
            if batch.len() >= PUSH_DOC_LIMIT {
                break;
            }
        }
        if batch.is_empty() {
            return Ok(());
        }
        upload_blobs(ctx, &batch).await?;
        let mut wire_docs = Vec::with_capacity(batch.len());
        for doc in &batch {
            let body = match &doc.body {
                Some(body) => {
                    let bytes = serde_json::to_vec(body)
                        .map_err(|error| AppError::Internal(format!("cloud body: {error}")))?;
                    Some(
                        crypto::seal_document_body(&ctx.key, &doc.id, &doc.kind, &bytes).map_err(
                            |message| AppError::Internal(format!("cloud encrypt: {message}")),
                        )?,
                    )
                }
                None => None,
            };
            wire_docs.push(WireDoc {
                id: doc.id.clone(),
                kind: doc.kind.clone(),
                rev: 0,
                base_rev: Some(doc.base_rev),
                deleted: doc.deleted,
                blobs: doc.blobs.clone(),
                body,
            });
        }
        match ctx.http.push(&wire_docs).await {
            Ok(result) => {
                let mut tx = begin_write(&ctx.state.db).await?;
                for doc in &batch {
                    let rev = result.revs.get(&doc.id).copied().ok_or_else(|| {
                        AppError::Internal("cloud hub omitted a pushed document rev".into())
                    })?;
                    let base_body = match &doc.body {
                        Some(body) => Some(serde_json::to_string(body).map_err(|error| {
                            AppError::Internal(format!("cloud base body: {error}"))
                        })?),
                        None => None,
                    };
                    upsert_link_doc(
                        &mut tx,
                        ctx.user_id,
                        &doc.id,
                        rev,
                        doc.seq,
                        doc.deleted,
                        base_body.as_deref(),
                    )
                    .await?;
                }
                tx.commit().await?;
                info!(
                    user_id = %ctx.user_id,
                    docs = batch.len(),
                    next = result.next,
                    "Pushed cloud documents"
                );
            }
            Err(AppError::SyncConflict(conflicts)) => {
                conflict_rounds += 1;
                if conflict_rounds > MAX_CONFLICT_ROUNDS {
                    return Err(AppError::BadRequest("Sync is busy, will retry".into()));
                }
                let mut remote_conflicts = Vec::with_capacity(conflicts.len());
                for value in conflicts {
                    let doc: WireDoc = serde_json::from_value(value).map_err(|_| {
                        AppError::Internal("cloud hub sent an invalid conflict".into())
                    })?;
                    remote_conflicts.push(doc);
                }
                let skip: HashSet<String> =
                    remote_conflicts.iter().map(|doc| doc.id.clone()).collect();
                pull_all(ctx, &skip).await?;
                for remote in remote_conflicts {
                    merge_one(ctx, &remote).await?;
                }
            }
            Err(error) => return Err(error),
        }
    }
}

async fn upload_blobs(ctx: &SyncCtx<'_>, batch: &[LocalCloudDoc]) -> Result<()> {
    for doc in batch {
        for blob_id in &doc.blobs {
            let Some(bytes) = doc.blob_bytes.get(blob_id) else {
                continue;
            };
            if ctx.http.head_blob(blob_id).await? {
                continue;
            }
            let encrypted = crypto::seal_blob(&ctx.key, blob_id, bytes)
                .map_err(|message| AppError::Internal(format!("cloud blob encrypt: {message}")))?;
            ctx.http.put_blob(blob_id, encrypted).await?;
        }
    }
    Ok(())
}

async fn build_local_cloud_doc(
    ctx: &SyncCtx<'_>,
    row: &SyncDocRow,
    base_rev: i64,
) -> Result<LocalCloudDoc> {
    let mut conn = ctx.state.db.acquire().await?;
    let envelope = sync::build_envelope(&mut conn, row, ctx.user_id).await?;
    if envelope.deleted || envelope.body.is_null() {
        return Ok(LocalCloudDoc {
            id: envelope.id,
            kind: envelope.kind,
            seq: row.seq,
            deleted: true,
            body: None,
            blobs: Vec::new(),
            blob_bytes: HashMap::new(),
            base_rev,
        });
    }
    let mut body = envelope.body;
    let mut blobs = Vec::new();
    let mut blob_bytes = HashMap::new();
    if matches!(envelope.kind.as_str(), "recipe" | "note") {
        let local_id = body.get("photo").and_then(Value::as_str).map(String::from);
        if let Some(local_id) = local_id
            && !local_id.is_empty()
        {
            let jpeg = sync::find_blob(&mut conn, ctx.user_id, &local_id)
                .await?
                .ok_or_else(|| {
                    AppError::Internal(format!("photo blob missing for document {}", envelope.id))
                })?;
            let cloud_id = crypto::blob_id(&ctx.key, &jpeg);
            if let Value::Object(map) = &mut body {
                map.insert("photo".into(), Value::String(cloud_id.clone()));
            }
            blobs.push(cloud_id.clone());
            blob_bytes.insert(cloud_id, jpeg);
        }
    }
    Ok(LocalCloudDoc {
        id: envelope.id,
        kind: envelope.kind,
        seq: row.seq,
        deleted: false,
        body: Some(body),
        blobs,
        blob_bytes,
        base_rev,
    })
}

async fn merge_one(ctx: &SyncCtx<'_>, remote: &WireDoc) -> Result<()> {
    let kind = valid_kind(&remote.kind)?;
    let remote_body_cloud =
        if remote.deleted {
            None
        } else {
            let encoded = remote.body.as_deref().ok_or_else(|| {
                bad_document(format!("Conflict document {} has no body", remote.id))
            })?;
            let plain = crypto::open_document_body(&ctx.key, &remote.id, kind, encoded).map_err(
                |message| bad_document(format!("Conflict document {}: {message}", remote.id)),
            )?;
            let body: Value = serde_json::from_slice(&plain).map_err(|_| {
                bad_document(format!("Conflict document {} body is not JSON", remote.id))
            })?;
            Some(body)
        };
    let remote_state = match &remote_body_cloud {
        Some(body) => DocState::Live(body.clone()),
        None => DocState::Tombstone,
    };
    let local_row = load_sync_doc(&ctx.state.db, ctx.user_id, &remote.id).await?;
    let link_doc = load_link_doc(&ctx.state.db, ctx.user_id, &remote.id).await?;
    let applied_seq = link_doc.as_ref().map_or(0, |link| link.applied_seq);
    let local_changed = local_row.as_ref().is_some_and(|row| row.seq > applied_seq);
    let local_state = match &local_row {
        None => None,
        Some(row) => {
            let built = build_local_cloud_doc(ctx, row, 0).await?;
            if built.deleted {
                Some(DocState::Tombstone)
            } else {
                built.body.map(DocState::Live)
            }
        }
    };
    let remote_base_deleted = remote.deleted;
    let remote_base_body = remote_body_cloud
        .as_ref()
        .map(serde_json::to_string)
        .transpose()
        .map_err(|error| AppError::Internal(format!("cloud conflict base body: {error}")))?;
    match kind {
        "recipe" => {
            let next_version =
                max_version_for_recipe(&ctx.state.db, ctx.user_id, &remote.id).await? + 1;
            let now = stamp();
            let result = merge::merge_recipe(
                local_state.as_ref(),
                &remote_state,
                local_changed,
                &remote.id,
                next_version,
                &now,
            );
            if result.push_local {
                let mut tx = begin_write(&ctx.state.db).await?;
                if let Some(extra) = &result.extra_version {
                    let version_id =
                        insert_extra_version_in_tx(ctx, &mut tx, &remote.id, extra).await?;
                    upsert_link_doc(&mut tx, ctx.user_id, &version_id, 0, 0, false, None).await?;
                }
                set_link_doc_hub_rev(
                    &mut tx,
                    ctx.user_id,
                    &remote.id,
                    remote.rev,
                    remote_base_deleted,
                    remote_base_body.as_deref(),
                )
                .await?;
                tx.commit().await?;
                info!(user_id = %ctx.user_id, doc_id = %remote.id, rev = remote.rev, "Recipe merge kept local copy");
            } else {
                apply_remote_winner(
                    ctx,
                    remote,
                    &result.winner,
                    remote_body_cloud.as_ref(),
                    result.extra_version.as_ref(),
                )
                .await?;
            }
        }
        "note" => {
            let result = merge::merge_note(local_state.as_ref(), &remote_state, local_changed);
            if result.push_local {
                let mut tx = begin_write(&ctx.state.db).await?;
                set_link_doc_hub_rev(
                    &mut tx,
                    ctx.user_id,
                    &remote.id,
                    remote.rev,
                    remote_base_deleted,
                    remote_base_body.as_deref(),
                )
                .await?;
                tx.commit().await?;
            } else {
                apply_remote_winner(
                    ctx,
                    remote,
                    &result.winner,
                    remote_body_cloud.as_ref(),
                    None,
                )
                .await?;
            }
        }
        "chat" => {
            let result = merge::merge_chat(local_state.as_ref(), &remote_state, local_changed);
            if result.push_local {
                match result.winner.body() {
                    Some(body) if !result.winner.is_deleted() => {
                        apply_live_cloud_doc(
                            ctx,
                            &remote.id,
                            "chat",
                            remote.rev,
                            body,
                            &remote.blobs,
                            None,
                            true,
                        )
                        .await?;
                    }
                    _ => {
                        let mut tx = begin_write(&ctx.state.db).await?;
                        set_link_doc_hub_rev(
                            &mut tx,
                            ctx.user_id,
                            &remote.id,
                            remote.rev,
                            remote_base_deleted,
                            remote_base_body.as_deref(),
                        )
                        .await?;
                        tx.commit().await?;
                    }
                }
            } else {
                apply_remote_winner(
                    ctx,
                    remote,
                    &result.winner,
                    remote_body_cloud.as_ref(),
                    None,
                )
                .await?;
            }
        }
        "version" => {
            let result = merge::merge_version(local_state.as_ref(), &remote_state, local_changed);
            if result.push_local {
                let mut tx = begin_write(&ctx.state.db).await?;
                set_link_doc_hub_rev(
                    &mut tx,
                    ctx.user_id,
                    &remote.id,
                    remote.rev,
                    remote_base_deleted,
                    remote_base_body.as_deref(),
                )
                .await?;
                tx.commit().await?;
            } else {
                apply_remote_winner(
                    ctx,
                    remote,
                    &result.winner,
                    remote_body_cloud.as_ref(),
                    None,
                )
                .await?;
            }
        }
        _ => unreachable!(),
    }
    Ok(())
}

async fn apply_remote_winner(
    ctx: &SyncCtx<'_>,
    remote: &WireDoc,
    winner: &DocState,
    remote_body_cloud: Option<&Value>,
    extra_version: Option<&Value>,
) -> Result<()> {
    let kind = valid_kind(&remote.kind)?;
    if winner.is_deleted() {
        return apply_cloud_tombstone(ctx, &remote.id, kind, remote.rev).await;
    }
    let Some(body) = winner.body() else {
        return Err(bad_document(format!(
            "Merged document {} has no body",
            remote.id
        )));
    };
    let base = remote_body_cloud.unwrap_or(body);
    apply_live_cloud_doc(
        ctx,
        &remote.id,
        kind,
        remote.rev,
        body,
        &remote.blobs,
        extra_version,
        false,
    )
    .await?;
    // Keep the hub's copy (not the merged body, if different) as the base when
    // the winner was remote; for local-originated merges push success replaces
    // it. `apply_live_cloud_doc` stored `body`; overwriting here is only a
    // concern for chat merges that keep local state (handled keep_dirty).
    let _ = base;
    Ok(())
}

async fn max_version_for_recipe(db: &SqlitePool, user_id: &str, recipe_id: &str) -> Result<i64> {
    let max_versions: Option<i64> = sqlx::query_scalar(
        "SELECT MAX(v.version) FROM recipe_versions v
         JOIN recipes r ON r.id = v.recipe_id
         WHERE v.recipe_id = ? AND r.user_id = ?",
    )
    .bind(recipe_id)
    .bind(user_id)
    .fetch_one(db)
    .await?;
    let counter: Option<i64> =
        sqlx::query_scalar("SELECT last_version FROM recipe_version_counters WHERE recipe_id = ?")
            .bind(recipe_id)
            .fetch_optional(db)
            .await?;
    Ok(max_versions.unwrap_or(0).max(counter.unwrap_or(0)))
}

// ---------------------------------------------------------------------------
// cloud_link_docs helpers
// ---------------------------------------------------------------------------

async fn upsert_link_doc(
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
    user_id: &str,
    doc_id: &str,
    hub_rev: i64,
    applied_seq: i64,
    base_deleted: bool,
    base_body: Option<&str>,
) -> Result<()> {
    sqlx::query(
        "INSERT INTO cloud_link_docs(user_id,doc_id,hub_rev,applied_seq,base_deleted,base_body)
         VALUES(?,?,?,?,?,?)
         ON CONFLICT(user_id,doc_id) DO UPDATE SET
           hub_rev=excluded.hub_rev,
           applied_seq=excluded.applied_seq,
           base_deleted=excluded.base_deleted,
           base_body=excluded.base_body",
    )
    .bind(user_id)
    .bind(doc_id)
    .bind(hub_rev)
    .bind(applied_seq)
    .bind(if base_deleted { 1i64 } else { 0i64 })
    .bind(base_body)
    .execute(&mut **tx)
    .await?;
    Ok(())
}

async fn set_link_doc_applied_seq(
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
    user_id: &str,
    doc_id: &str,
    applied_seq: i64,
) -> Result<()> {
    sqlx::query(
        "INSERT INTO cloud_link_docs(user_id,doc_id,hub_rev,applied_seq,base_deleted,base_body)
         VALUES(?,?,0,?,0,NULL)
         ON CONFLICT(user_id,doc_id) DO UPDATE SET applied_seq=excluded.applied_seq",
    )
    .bind(user_id)
    .bind(doc_id)
    .bind(applied_seq)
    .execute(&mut **tx)
    .await?;
    Ok(())
}

async fn set_link_doc_hub_rev(
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
    user_id: &str,
    doc_id: &str,
    hub_rev: i64,
    base_deleted: bool,
    base_body: Option<&str>,
) -> Result<()> {
    sqlx::query(
        "INSERT INTO cloud_link_docs(user_id,doc_id,hub_rev,applied_seq,base_deleted,base_body)
         VALUES(?,?,?,0,?,?)
         ON CONFLICT(user_id,doc_id) DO UPDATE SET hub_rev=excluded.hub_rev",
    )
    .bind(user_id)
    .bind(doc_id)
    .bind(hub_rev)
    .bind(if base_deleted { 1i64 } else { 0i64 })
    .bind(base_body)
    .execute(&mut **tx)
    .await?;
    Ok(())
}

async fn set_link_doc_dirty(
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
    user_id: &str,
    doc_id: &str,
    hub_rev: i64,
    base_deleted: bool,
    base_body: Option<&str>,
) -> Result<()> {
    sqlx::query(
        "INSERT INTO cloud_link_docs(user_id,doc_id,hub_rev,applied_seq,base_deleted,base_body)
         VALUES(?,?,?,0,?,?)
         ON CONFLICT(user_id,doc_id) DO UPDATE SET
           hub_rev=excluded.hub_rev,
           base_deleted=excluded.base_deleted,
           base_body=excluded.base_body",
    )
    .bind(user_id)
    .bind(doc_id)
    .bind(hub_rev)
    .bind(if base_deleted { 1i64 } else { 0i64 })
    .bind(base_body)
    .execute(&mut **tx)
    .await?;
    Ok(())
}
