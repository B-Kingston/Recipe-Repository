//! The self-hosted sync hub (SYNC.md, sync/SCHEMA.md): bearer-authenticated
//! `/v1` endpoints over the account's recipes, versions, notes, and chat,
//! photo blobs keyed by SHA-256, device pairing, and the Settings Devices
//! block.
//!
//! Recipe changes are tracked by the triggers in migration `0030_sync.sql`,
//! so the handlers here never bump a revision themselves. A push is one
//! `BEGIN IMMEDIATE` transaction: base-revision conflicts and missing blobs
//! are checked before anything is written, and a failed push writes nothing.

use crate::auth::{self, ClientAddress, Limit, check_password};
use crate::htmx::{Flash, flash_redirect};
use crate::recipes::{
    self, RecipeData, SyncedChat, SyncedNote, SyncedRecipe, begin_write, delete_synced_chat,
    delete_synced_note, delete_synced_recipe, delete_synced_version,
};
use crate::transfer::{
    self, TransferIngredient, TransferRecipe, TransferSource, TransferStep, TransferVersion,
};
use crate::{AppError, AppState, AuthUser, Result, Source, display_timestamp, stamp};
use axum::{
    Json, Router,
    body::Bytes,
    extract::{DefaultBodyLimit, Path, Query, Request, State},
    http::{HeaderMap, header},
    middleware::{self, Next},
    response::{
        Html, IntoResponse, Response, Sse,
        sse::{Event, KeepAlive},
    },
    routing::{get, post},
};
use chrono::{Duration, Utc};
use fast_qr::qr::QRBuilder;
use rand_core::{OsRng, RngCore};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};
use sha2::{Digest, Sha256};
use sqlx::{FromRow, SqliteConnection, SqlitePool};
use std::{
    collections::{HashMap, HashSet},
    convert::Infallible,
    fmt::Write as _,
    sync::Arc,
    time::Duration as StdDuration,
};
use tokio_stream::wrappers::ReceiverStream;
use tracing::{info, warn};
use uuid::Uuid;

pub(crate) mod merge;

const PAIR_MINUTES: i64 = 10;
const PAIR_WRONG_ADDRESS_MESSAGE: &str = "Too many wrong pairing codes.";
const PAIR_INVALIDATED_MESSAGE: &str = "Too many wrong codes were tried. Make a new one.";
const MAX_DEVICE_NAME_CHARS: usize = 80;
const MAX_BLOB_BYTES: usize = 10 * 1024 * 1024;
const PUSH_DOC_LIMIT: usize = 100;
const TOMBSTONE_DAYS: i64 = 180;
const LIVE_POLL: StdDuration = StdDuration::from_secs(3);

// ---------------------------------------------------------------------------
// Settings: linked devices and pairing
// ---------------------------------------------------------------------------

/// Extra state the Settings Devices block shows once (a just-created pairing
/// QR) or reports after a refused form.
#[derive(Default)]
pub(crate) struct DeviceExtras {
    pub(crate) pairing: Option<PairingView>,
    pub(crate) error: String,
}

pub(crate) struct PairingView {
    pub(crate) code: String,
    /// `rrhub:1:<base URL>#<code>`, the string the QR encodes.
    pub(crate) url: String,
    pub(crate) base_url: String,
    pub(crate) svg_path: String,
    pub(crate) svg_size: usize,
}

pub(crate) struct DeviceView {
    pub(crate) id: String,
    pub(crate) name: String,
    pub(crate) created: String,
    pub(crate) last_sync: String,
}

pub(crate) struct DevicesPanel {
    pub(crate) devices: Vec<DeviceView>,
    pub(crate) pairing: Option<PairingView>,
    pub(crate) notice: &'static str,
    pub(crate) error: String,
}

/// Builds the Devices block for Settings. `base_url` is used for the next
/// pairing link, not for listing devices.
pub(crate) async fn devices_panel(
    db: &SqlitePool,
    user_id: &str,
    _base_url: &str,
    flash: &Flash,
    extras: DeviceExtras,
) -> Result<DevicesPanel> {
    let rows: Vec<(String, String, String, String)> = sqlx::query_as(
        "SELECT id,name,created_at,last_seen_at FROM sync_devices
         WHERE user_id=? ORDER BY created_at, id",
    )
    .bind(user_id)
    .fetch_all(db)
    .await?;
    let devices = rows
        .into_iter()
        .map(|(id, name, created_at, last_seen_at)| DeviceView {
            created: display_timestamp(&created_at),
            last_sync: display_timestamp(&last_seen_at),
            id,
            name,
        })
        .collect();
    let notice = if flash.is("device_removed") {
        "Device removed."
    } else {
        ""
    };
    let invalidated: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT 1 FROM sync_pair_invalidations WHERE user_id = ?)",
    )
    .bind(user_id)
    .fetch_one(db)
    .await?;
    let error = if !extras.error.is_empty() {
        extras.error
    } else if invalidated {
        PAIR_INVALIDATED_MESSAGE.into()
    } else {
        String::new()
    };
    Ok(DevicesPanel {
        devices,
        pairing: extras.pairing,
        notice,
        error,
    })
}

/// A random 4-digit pairing code, `0000`–`9999`, uniform over all 10,000
/// values. Rejection sampling over the 2^32 range avoids modulo bias.
pub(crate) fn new_pair_code() -> String {
    const UNIFORM_LIMIT: u32 = (u32::MAX / 10_000) * 10_000;
    loop {
        let value = OsRng.next_u32();
        if value < UNIFORM_LIMIT {
            return format!("{:04}", value % 10_000);
        }
    }
}

/// Picks the first candidate code whose hash is not already in `taken` (the
/// live hashes of other accounts), regenerating on a clash.
pub(crate) fn choose_pair_code(
    taken: &HashSet<String>,
    mut candidate: impl FnMut() -> String,
) -> String {
    loop {
        let code = candidate();
        if !taken.contains(&auth::token_hash(&code)) {
            return code;
        }
    }
}

fn is_pair_code(code: &str) -> bool {
    code.len() == 4 && code.bytes().all(|byte| byte.is_ascii_digit())
}

/// Builds the SVG path and viewBox size of a QR code for `content`, with the
/// usual four-module quiet zone. The template draws a white rect and this path.
pub(crate) fn qr_svg_path(content: &str) -> Result<(String, usize)> {
    let qr = QRBuilder::new(content)
        .build()
        .map_err(|error| AppError::Internal(format!("QR code could not be made: {error}")))?;
    let quiet = 4usize;
    let size = qr.size + quiet * 2;
    let mut path = String::new();
    for y in 0..qr.size {
        for x in 0..qr.size {
            if qr[y][x].value() {
                let _ = write!(path, "M{} {}h1v1h-1z", x + quiet, y + quiet);
            }
        }
    }
    Ok((path, size))
}

/// The SVG path and viewBox size of a QR code for `content`.
fn pairing_qr(content: &str) -> Result<(String, usize)> {
    qr_svg_path(content)
}

/// `POST /settings/devices/pair`: makes a fresh one-time code for this
/// account, then shows the Settings page with its QR and text code. Only the
/// code's hash is stored; it expires after ten minutes and works once.
pub(crate) async fn pair_settings(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    headers: HeaderMap,
    flash: Flash,
) -> Result<Html<String>> {
    let now = Utc::now();
    let now_text = now.to_rfc3339();
    let mut tx = begin_write(&state.db).await?;
    // Replace this account's old code and clear the invalidation notice, and
    // drop expired codes so they cannot occupy a hash or count as live.
    sqlx::query("DELETE FROM sync_pair_codes WHERE user_id = ?")
        .bind(&user.id)
        .execute(&mut *tx)
        .await?;
    sqlx::query("DELETE FROM sync_pair_codes WHERE expires_at <= ?")
        .bind(&now_text)
        .execute(&mut *tx)
        .await?;
    sqlx::query("DELETE FROM sync_pair_invalidations WHERE user_id = ?")
        .bind(&user.id)
        .execute(&mut *tx)
        .await?;
    let taken: HashSet<String> = sqlx::query_scalar("SELECT code_hash FROM sync_pair_codes")
        .fetch_all(&mut *tx)
        .await?
        .into_iter()
        .collect();
    if taken.is_empty() {
        state.rate_limits.clear(&(Limit::PairGlobal, String::new()));
    }
    let code = choose_pair_code(&taken, new_pair_code);
    sqlx::query("INSERT INTO sync_pair_codes(code_hash,user_id,expires_at) VALUES(?,?,?)")
        .bind(auth::token_hash(&code))
        .bind(&user.id)
        .bind((now + Duration::minutes(PAIR_MINUTES)).to_rfc3339())
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    let base_url = crate::mail::link_base(&state.mail, &headers);
    let url = format!("rrhub:1:{base_url}#{code}");
    let (svg_path, svg_size) = pairing_qr(&url)?;
    let extras = DeviceExtras {
        pairing: Some(PairingView {
            code,
            url,
            base_url,
            svg_path,
            svg_size,
        }),
        error: String::new(),
    };
    crate::settings_view(
        &state,
        &user,
        &flash,
        crate::groups::GroupExtras::default(),
        extras,
        crate::cloud_sync::CloudExtras::default(),
        &headers,
    )
    .await
}

/// `POST /settings/devices/{id}/remove`: unlinks one of this account's
/// devices from Settings.
pub(crate) async fn remove_device_settings(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    Path(id): Path<String>,
) -> Result<Response> {
    let removed = sqlx::query("DELETE FROM sync_devices WHERE id = ? AND user_id = ?")
        .bind(&id)
        .bind(&user.id)
        .execute(&state.db)
        .await?
        .rows_affected();
    if removed == 0 {
        return Err(AppError::NotFound);
    }
    Ok(flash_redirect("/settings#devices", "device_removed"))
}

// ---------------------------------------------------------------------------
// Device tokens and bearer auth
// ---------------------------------------------------------------------------

/// The authenticated device for a `/v1` request.
#[derive(Clone)]
pub(crate) struct SyncDevice {
    pub(crate) id: String,
    pub(crate) user_id: String,
}

impl<S: Send + Sync> axum::extract::FromRequestParts<S> for SyncDevice {
    type Rejection = AppError;

    async fn from_request_parts(
        parts: &mut axum::http::request::Parts,
        _state: &S,
    ) -> Result<Self> {
        parts
            .extensions
            .get::<Self>()
            .cloned()
            .ok_or(AppError::SyncUnauthorized)
    }
}

async fn bearer_auth(
    State(state): State<Arc<AppState>>,
    mut req: Request,
    next: Next,
) -> Result<Response> {
    let header_value = req
        .headers()
        .get(header::AUTHORIZATION)
        .and_then(|value| value.to_str().ok())
        .unwrap_or_default();
    let token = header_value
        .split_once(' ')
        .filter(|(scheme, _)| scheme.eq_ignore_ascii_case("bearer"))
        .map(|(_, token)| token.trim())
        .filter(|token| !token.is_empty())
        .ok_or(AppError::SyncUnauthorized)?;
    let hash = auth::token_hash(token);
    let row: Option<(String, String)> =
        sqlx::query_as("SELECT id, user_id FROM sync_devices WHERE token_hash = ?")
            .bind(&hash)
            .fetch_optional(&state.db)
            .await?;
    let Some((id, user_id)) = row else {
        return Err(AppError::SyncUnauthorized);
    };
    let updated = sqlx::query("UPDATE sync_devices SET last_seen_at = ? WHERE id = ?")
        .bind(stamp())
        .bind(&id)
        .execute(&state.db)
        .await?
        .rows_affected();
    if updated == 0 {
        return Err(AppError::SyncUnauthorized);
    }
    req.extensions_mut().insert(SyncDevice { id, user_id });
    Ok(next.run(req).await)
}

async fn insert_device(
    conn: &mut SqliteConnection,
    user_id: &str,
    name: &str,
) -> Result<(String, String)> {
    let token = auth::new_token();
    let id = Uuid::new_v4().to_string();
    let now = stamp();
    sqlx::query(
        "INSERT INTO sync_devices(id,user_id,token_hash,name,created_at,last_seen_at)
         VALUES(?,?,?,?,?,?)",
    )
    .bind(&id)
    .bind(user_id)
    .bind(auth::token_hash(&token))
    .bind(name)
    .bind(&now)
    .bind(&now)
    .execute(conn)
    .await?;
    Ok((id, token))
}

fn device_name(raw: &str) -> std::result::Result<String, String> {
    let name = raw.trim();
    if name.is_empty() {
        return Err("Enter a name for this device.".into());
    }
    if name.chars().any(char::is_control) {
        return Err("The device name must be on one line.".into());
    }
    if name.chars().count() > MAX_DEVICE_NAME_CHARS {
        return Err(format!(
            "Keep the device name under {MAX_DEVICE_NAME_CHARS} characters."
        ));
    }
    Ok(name.into())
}

/// Revokes all of an account's linked device tokens and pending pairing codes
/// inside the caller's transaction (password resets).
pub(crate) async fn revoke_devices_in(
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
    user_id: &str,
) -> Result<()> {
    sqlx::query("DELETE FROM sync_devices WHERE user_id = ?")
        .bind(user_id)
        .execute(&mut **tx)
        .await?;
    sqlx::query("DELETE FROM sync_pair_codes WHERE user_id = ?")
        .bind(user_id)
        .execute(&mut **tx)
        .await?;
    sqlx::query("DELETE FROM sync_pair_invalidations WHERE user_id = ?")
        .bind(user_id)
        .execute(&mut **tx)
        .await?;
    Ok(())
}

/// Revokes all of an account's linked device tokens and pending pairing codes
/// on the pool (sign out everywhere).
pub(crate) async fn revoke_devices(db: &SqlitePool, user_id: &str) -> Result<()> {
    let mut tx = begin_write(db).await?;
    revoke_devices_in(&mut tx, user_id).await?;
    tx.commit().await?;
    Ok(())
}

// ---------------------------------------------------------------------------
// /v1 pairing and sign-in
// ---------------------------------------------------------------------------

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairRequest {
    code: String,
    #[serde(default)]
    device_name: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LoginRequest {
    username: String,
    password: String,
    #[serde(default)]
    device_name: String,
}

async fn pair(
    State(state): State<Arc<AppState>>,
    ClientAddress(address): ClientAddress,
    Json(request): Json<PairRequest>,
) -> Result<Json<Value>> {
    let name = device_name(&request.device_name).map_err(AppError::SyncInvalidRequest)?;
    let address_key = address.map(|address| (Limit::PairAddress, address));
    if let Some(key) = &address_key
        && let Some(wait) = state.rate_limits.blocked(key)
    {
        warn!(address = %key.1, "Sync pairing attempts limited");
        return Err(AppError::SyncRateLimited(format!(
            "{} {}",
            PAIR_WRONG_ADDRESS_MESSAGE,
            auth::try_again(wait)
        )));
    }
    let code = request.code.trim();
    let now = stamp();
    let mut tx = begin_write(&state.db).await?;
    let matched: Option<String> = if is_pair_code(code) {
        let code_hash = auth::token_hash(code);
        sqlx::query_scalar(
            "SELECT user_id FROM sync_pair_codes WHERE code_hash = ? AND expires_at > ?",
        )
        .bind(&code_hash)
        .bind(&now)
        .fetch_optional(&mut *tx)
        .await?
    } else {
        None
    };
    if let Some(user_id) = matched {
        // One use only: the delete and the device insert share this transaction.
        sqlx::query("DELETE FROM sync_pair_codes WHERE code_hash = ?")
            .bind(auth::token_hash(code))
            .execute(&mut *tx)
            .await?;
        let (device_id, token) = insert_device(&mut tx, &user_id, &name).await?;
        tx.commit().await?;
        info!(user_id = %user_id, device_id = %device_id, "Sync device paired");
        return Ok(Json(json!({ "token": token })));
    }
    // Any failed code (wrong, expired, used, invalidated, or malformed) counts
    // against the client address and, while live codes exist, server-wide.
    if let Some(key) = &address_key {
        state.rate_limits.record(key.clone());
    }
    let live_exists: bool =
        sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM sync_pair_codes WHERE expires_at > ?)")
            .bind(&now)
            .fetch_one(&mut *tx)
            .await?;
    let global_key = (Limit::PairGlobal, String::new());
    if live_exists {
        let wrong_count = state.rate_limits.record_and_count(global_key.clone());
        if wrong_count >= Limit::PairGlobal.allowance() {
            let users: Vec<String> =
                sqlx::query_scalar("SELECT user_id FROM sync_pair_codes WHERE expires_at > ?")
                    .bind(&now)
                    .fetch_all(&mut *tx)
                    .await?;
            for user_id in users {
                sqlx::query(
                    "INSERT INTO sync_pair_invalidations(user_id,invalidated_at) VALUES(?,?)
                     ON CONFLICT(user_id) DO UPDATE SET invalidated_at = excluded.invalidated_at",
                )
                .bind(&user_id)
                .bind(&now)
                .execute(&mut *tx)
                .await?;
            }
            sqlx::query("DELETE FROM sync_pair_codes WHERE expires_at > ?")
                .bind(&now)
                .execute(&mut *tx)
                .await?;
            state.rate_limits.clear(&global_key);
            warn!("Sync pairing codes invalidated after too many wrong attempts");
        }
    } else {
        state.rate_limits.clear(&global_key);
    }
    tx.commit().await?;
    Err(AppError::SyncBadCode(
        "That pairing code is invalid or has expired.".into(),
    ))
}

async fn login(
    State(state): State<Arc<AppState>>,
    ClientAddress(address): ClientAddress,
    Json(request): Json<LoginRequest>,
) -> Result<Json<Value>> {
    let name = device_name(&request.device_name).map_err(AppError::SyncInvalidRequest)?;
    let username = request.username.trim();
    let username_key = auth::username_key(username);
    let address_key = address.map(|address| (Limit::LoginAddress, address));
    let keys: Vec<_> = address_key
        .iter()
        .cloned()
        .chain([username_key.clone()])
        .collect();
    if let Err(wait) = state.rate_limits.attempt(&keys) {
        warn!(address = ?address_key.as_ref().map(|key| key.1.as_str()), "Sync sign-in attempts limited");
        return Err(AppError::SyncRateLimited(format!(
            "Too many sign-in attempts. {}",
            auth::try_again(wait)
        )));
    }
    let row: Option<(String, String)> =
        sqlx::query_as("SELECT id, password_hash FROM users WHERE username = ? COLLATE NOCASE")
            .bind(username)
            .fetch_optional(&state.db)
            .await?;
    let (user_id, stored_hash) = row.unzip();
    let verified = check_password(request.password, stored_hash).await;
    let Some(user_id) = user_id.filter(|_| verified) else {
        return Err(AppError::SyncBadCredentials);
    };
    state.rate_limits.clear(&username_key);
    if let Some(address_key) = &address_key {
        state.rate_limits.forgive(address_key);
    }
    let mut tx = begin_write(&state.db).await?;
    let (device_id, token) = insert_device(&mut tx, &user_id, &name).await?;
    tx.commit().await?;
    info!(user_id = %user_id, device_id = %device_id, "Sync device signed in");
    Ok(Json(json!({ "token": token })))
}

// ---------------------------------------------------------------------------
// /v1 account and devices
// ---------------------------------------------------------------------------

async fn account(State(state): State<Arc<AppState>>, device: SyncDevice) -> Result<Json<Value>> {
    let count: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM sync_devices WHERE user_id = ?")
        .bind(&device.user_id)
        .fetch_one(&state.db)
        .await?;
    Ok(Json(json!({
        "devices": count,
        "hasPassphrase": true,
        "notice": Value::Null,
    })))
}

async fn devices(State(state): State<Arc<AppState>>, device: SyncDevice) -> Result<Json<Value>> {
    let rows: Vec<(String, String, String, String)> = sqlx::query_as(
        "SELECT id,name,created_at,last_seen_at FROM sync_devices
         WHERE user_id = ? ORDER BY created_at, id",
    )
    .bind(&device.user_id)
    .fetch_all(&state.db)
    .await?;
    let list: Vec<Value> = rows
        .into_iter()
        .map(|(id, name, created_at, last_seen_at)| {
            json!({
                "id": id,
                "name": name,
                "createdAt": created_at,
                "lastSeenAt": last_seen_at,
                "current": id == device.id,
            })
        })
        .collect();
    Ok(Json(json!({ "devices": list })))
}

async fn delete_device(
    State(state): State<Arc<AppState>>,
    device: SyncDevice,
    Path(id): Path<String>,
) -> Result<Json<Value>> {
    sqlx::query("DELETE FROM sync_devices WHERE id = ? AND user_id = ?")
        .bind(&id)
        .bind(&device.user_id)
        .execute(&state.db)
        .await?;
    Ok(Json(json!({})))
}

async fn revoke_self(
    State(state): State<Arc<AppState>>,
    device: SyncDevice,
) -> Result<Json<Value>> {
    sqlx::query("DELETE FROM sync_devices WHERE id = ? AND user_id = ?")
        .bind(&device.id)
        .bind(&device.user_id)
        .execute(&state.db)
        .await?;
    Ok(Json(json!({})))
}

// ---------------------------------------------------------------------------
// Wire documents
// ---------------------------------------------------------------------------

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Envelope {
    pub(crate) id: String,
    pub(crate) kind: String,
    pub(crate) rev: i64,
    pub(crate) deleted: bool,
    pub(crate) blobs: Vec<String>,
    pub(crate) body: Value,
}

#[derive(Clone, FromRow)]
pub(crate) struct SyncDocRow {
    pub(crate) doc_id: String,
    pub(crate) kind: String,
    pub(crate) seq: i64,
    pub(crate) deleted: i64,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct RecipeBody {
    title: String,
    plate_name: String,
    description: String,
    servings: Option<i64>,
    serving_choices: Vec<i64>,
    prep_minutes: Option<i64>,
    cook_minutes: Option<i64>,
    folder: String,
    cuisine: String,
    ingredients: Vec<RecipeIngredient>,
    steps: Vec<RecipeStep>,
    sources: Vec<TransferSource>,
    chart_json: String,
    photo: Option<String>,
    created_at: String,
    updated_at: String,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct RecipeIngredient {
    id: String,
    name: String,
    quantity: String,
    unit: String,
    optional: bool,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct RecipeStep {
    id: String,
    text: String,
    ingredients: Vec<String>,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct VersionBody {
    recipe_id: String,
    number: i64,
    label: String,
    snapshot: Value,
    created_at: String,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct NoteBody {
    recipe_id: String,
    version: Option<i64>,
    body: String,
    photo: Option<String>,
    chat_message_id: Option<String>,
    created_at: String,
    updated_at: String,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct ChatBody {
    recipe_id: String,
    role: String,
    content: String,
    status: String,
    change_label: String,
    change_state: String,
    proposal: Option<Value>,
    proposal_base: String,
    sources: Vec<TransferSource>,
    created_at: String,
}

pub(crate) fn jpeg_blob_id(jpeg: &[u8]) -> String {
    format!("{:x}", Sha256::digest(jpeg))
}

pub(crate) fn is_blob_id(id: &str) -> bool {
    id.len() == 64
        && id
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn validate_blob_id(id: &str) -> std::result::Result<(), String> {
    if is_blob_id(id) {
        Ok(())
    } else {
        Err(format!("blob id {id:?} is not 64 lowercase hex characters"))
    }
}

fn sql_now() -> String {
    Utc::now().format("%Y-%m-%dT%H:%M:%S+00:00").to_string()
}

async fn insert_photo_index(
    conn: &mut SqliteConnection,
    user_id: &str,
    blob_id: &str,
    kind: &str,
    doc_id: &str,
) -> Result<()> {
    sqlx::query(
        "INSERT OR IGNORE INTO sync_photo_index(user_id,blob_id,kind,doc_id)
         VALUES(?,?,?,?)",
    )
    .bind(user_id)
    .bind(blob_id)
    .bind(kind)
    .bind(doc_id)
    .execute(&mut *conn)
    .await?;
    Ok(())
}

/// Replaces the photo-index entries for one recipe or note document with its
/// current blob id (or none), without touching the photo bytes.
async fn set_photo_index(
    conn: &mut SqliteConnection,
    user_id: &str,
    kind: &str,
    doc_id: &str,
    blob_id: Option<&str>,
) -> Result<()> {
    sqlx::query("DELETE FROM sync_photo_index WHERE user_id=? AND kind=? AND doc_id=?")
        .bind(user_id)
        .bind(kind)
        .bind(doc_id)
        .execute(&mut *conn)
        .await?;
    if let Some(blob_id) = blob_id {
        insert_photo_index(conn, user_id, blob_id, kind, doc_id).await?;
    }
    Ok(())
}

/// Reads a blob from client uploads (`sync_blobs`), then from the bytes-free
/// `sync_photo_index`, falling back to scanning the account's recipe and note
/// photos only if the index has no live entry. A stale index row whose photo
/// is gone or no longer hashes to the requested id is removed.
pub(crate) async fn find_blob(
    conn: &mut SqliteConnection,
    user_id: &str,
    id: &str,
) -> Result<Option<Vec<u8>>> {
    let stored: Option<Vec<u8>> =
        sqlx::query_scalar("SELECT jpeg FROM sync_blobs WHERE user_id=? AND id=?")
            .bind(user_id)
            .bind(id)
            .fetch_optional(&mut *conn)
            .await?;
    if stored.is_some() {
        return Ok(stored);
    }
    let indexed: Vec<(String, String)> = sqlx::query_as(
        "SELECT kind,doc_id FROM sync_photo_index
         WHERE user_id=? AND blob_id=? ORDER BY kind,doc_id",
    )
    .bind(user_id)
    .bind(id)
    .fetch_all(&mut *conn)
    .await?;
    for (kind, doc_id) in indexed {
        let bytes: Option<Vec<u8>> = match kind.as_str() {
            "recipe" => {
                sqlx::query_scalar(
                    "SELECT thumbnail_jpeg FROM recipes
                     WHERE id=? AND user_id=? AND thumbnail_jpeg IS NOT NULL",
                )
                .bind(&doc_id)
                .bind(user_id)
                .fetch_optional(&mut *conn)
                .await?
            }
            "note" => {
                sqlx::query_scalar(
                    "SELECT photo_jpeg FROM recipe_notes
                     WHERE id=? AND user_id=? AND photo_jpeg IS NOT NULL",
                )
                .bind(&doc_id)
                .bind(user_id)
                .fetch_optional(&mut *conn)
                .await?
            }
            _ => None,
        };
        if let Some(bytes) = bytes
            && jpeg_blob_id(&bytes) == id
        {
            return Ok(Some(bytes));
        }
        sqlx::query(
            "DELETE FROM sync_photo_index
             WHERE user_id=? AND blob_id=? AND kind=? AND doc_id=?",
        )
        .bind(user_id)
        .bind(id)
        .bind(&kind)
        .bind(&doc_id)
        .execute(&mut *conn)
        .await?;
    }
    let recipe_photos: Vec<(String, Vec<u8>)> = sqlx::query_as(
        "SELECT id,thumbnail_jpeg FROM recipes
         WHERE user_id=? AND thumbnail_jpeg IS NOT NULL",
    )
    .bind(user_id)
    .fetch_all(&mut *conn)
    .await?;
    for (doc_id, jpeg) in recipe_photos {
        if jpeg_blob_id(&jpeg) == id {
            insert_photo_index(conn, user_id, id, "recipe", &doc_id).await?;
            return Ok(Some(jpeg));
        }
    }
    let note_photos: Vec<(String, Vec<u8>)> = sqlx::query_as(
        "SELECT id,photo_jpeg FROM recipe_notes
         WHERE user_id=? AND photo_jpeg IS NOT NULL",
    )
    .bind(user_id)
    .fetch_all(&mut *conn)
    .await?;
    for (doc_id, jpeg) in note_photos {
        if jpeg_blob_id(&jpeg) == id {
            insert_photo_index(conn, user_id, id, "note", &doc_id).await?;
            return Ok(Some(jpeg));
        }
    }
    Ok(None)
}

#[derive(FromRow)]
struct RecipeDocRow {
    title: String,
    plate_name: String,
    description: String,
    servings: Option<i64>,
    serving_choices_json: String,
    prep_minutes: Option<i64>,
    cook_minutes: Option<i64>,
    folder: String,
    cuisine: String,
    chart_json: String,
    thumbnail_jpeg: Option<Vec<u8>>,
    created_at: String,
    updated_at: String,
}

#[derive(FromRow)]
struct NoteDocRow {
    recipe_id: String,
    version: Option<i64>,
    body: String,
    photo_jpeg: Option<Vec<u8>>,
    chat_message_id: Option<String>,
    created_at: String,
    updated_at: String,
}

#[derive(FromRow)]
struct ChatDocRow {
    recipe_id: String,
    role: String,
    content: String,
    status: String,
    change_label: String,
    change_state: String,
    proposal_json: String,
    proposal_base: String,
    sources_json: String,
    created_at: String,
}

fn tombstone_envelope(id: &str, kind: &str, rev: i64) -> Envelope {
    Envelope {
        id: id.into(),
        kind: kind.into(),
        rev,
        deleted: true,
        blobs: Vec::new(),
        body: Value::Null,
    }
}

/// Builds the current wire document for one `sync_docs` row from the tables.
/// `conn` also refreshes the bytes-free photo index for any recipe or note
/// photo, so the client's following `GET /v1/blobs/{id}` finds the owning row
/// without scanning every photo.
pub(crate) async fn build_envelope(
    conn: &mut SqliteConnection,
    row: &SyncDocRow,
    user_id: &str,
) -> Result<Envelope> {
    if row.deleted != 0 {
        return Ok(tombstone_envelope(&row.doc_id, &row.kind, row.seq));
    }
    match row.kind.as_str() {
        "recipe" => {
            let recipe: Option<RecipeDocRow> = sqlx::query_as(
                "SELECT title,plate_name,description,servings,serving_choices_json,
                        prep_minutes,cook_minutes,folder,cuisine,chart_json,thumbnail_jpeg,
                        created_at,updated_at
                 FROM recipes WHERE id=? AND user_id=?",
            )
            .bind(&row.doc_id)
            .bind(user_id)
            .fetch_optional(&mut *conn)
            .await?;
            let Some(recipe) = recipe else {
                return Ok(tombstone_envelope(&row.doc_id, &row.kind, row.seq));
            };
            let ingredient_rows: Vec<(String, String, String, String, i64)> = sqlx::query_as(
                "SELECT id,text,quantity,unit,optional FROM recipe_blocks
                 WHERE recipe_id=? AND section='ingredient' ORDER BY position",
            )
            .bind(&row.doc_id)
            .fetch_all(&mut *conn)
            .await?;
            let ingredients = ingredient_rows
                .into_iter()
                .map(|(id, text, quantity, unit, optional)| RecipeIngredient {
                    id,
                    name: text,
                    quantity,
                    unit,
                    optional: optional != 0,
                })
                .collect();
            let step_rows: Vec<(String, String)> = sqlx::query_as(
                "SELECT id,text FROM recipe_blocks
                 WHERE recipe_id=? AND section='step' ORDER BY position",
            )
            .bind(&row.doc_id)
            .fetch_all(&mut *conn)
            .await?;
            let use_rows: Vec<(String, String)> = sqlx::query_as(
                "SELECT b.id,s.text FROM recipe_step_ingredients s
                 JOIN recipe_blocks b ON b.id=s.step_id
                 WHERE b.recipe_id=? AND b.section='step'
                 ORDER BY b.position,s.position",
            )
            .bind(&row.doc_id)
            .fetch_all(&mut *conn)
            .await?;
            let mut uses: HashMap<String, Vec<String>> = HashMap::new();
            for (step_id, text) in use_rows {
                uses.entry(step_id).or_default().push(text);
            }
            let steps = step_rows
                .into_iter()
                .map(|(id, text)| RecipeStep {
                    ingredients: uses.remove(&id).unwrap_or_default(),
                    id,
                    text,
                })
                .collect();
            let source_rows: Vec<(String, String)> = sqlx::query_as(
                "SELECT title,url FROM recipe_sources WHERE recipe_id=? ORDER BY position",
            )
            .bind(&row.doc_id)
            .fetch_all(&mut *conn)
            .await?;
            let sources = source_rows
                .into_iter()
                .map(|(title, url)| TransferSource { title, url })
                .collect();
            let photo = recipe
                .thumbnail_jpeg
                .filter(|jpeg| !jpeg.is_empty())
                .map(|jpeg| jpeg_blob_id(&jpeg));
            set_photo_index(conn, user_id, "recipe", &row.doc_id, photo.as_deref()).await?;
            let blobs: Vec<String> = photo.iter().cloned().collect();
            let proposed = crate::scale::parse_choices(&recipe.serving_choices_json);
            let serving_choices = crate::scale::serving_choices(recipe.servings, &proposed);
            let body = RecipeBody {
                title: recipe.title,
                plate_name: recipe.plate_name,
                description: recipe.description,
                servings: recipe.servings,
                serving_choices,
                prep_minutes: recipe.prep_minutes,
                cook_minutes: recipe.cook_minutes,
                folder: recipe.folder,
                cuisine: recipe.cuisine,
                ingredients,
                steps,
                sources,
                chart_json: recipe.chart_json,
                photo,
                created_at: recipe.created_at,
                updated_at: recipe.updated_at,
            };
            Ok(Envelope {
                id: row.doc_id.clone(),
                kind: row.kind.clone(),
                rev: row.seq,
                deleted: false,
                blobs,
                body: serde_json::to_value(body)
                    .map_err(|error| AppError::Internal(format!("sync body: {error}")))?,
            })
        }
        "version" => {
            let version: Option<(String, i64, String, String, String)> = sqlx::query_as(
                "SELECT recipe_id,version,label,snapshot,created_at FROM recipe_versions
                 WHERE id=? AND recipe_id IN (SELECT id FROM recipes WHERE user_id=?)",
            )
            .bind(&row.doc_id)
            .bind(user_id)
            .fetch_optional(&mut *conn)
            .await?;
            let Some((recipe_id, number, label, snapshot, created_at)) = version else {
                return Ok(tombstone_envelope(&row.doc_id, &row.kind, row.seq));
            };
            let snapshot: Value = serde_json::from_str(&snapshot)
                .map_err(|error| AppError::Internal(format!("stored version snapshot: {error}")))?;
            let body = VersionBody {
                recipe_id,
                number,
                label,
                snapshot,
                created_at,
            };
            Ok(Envelope {
                id: row.doc_id.clone(),
                kind: row.kind.clone(),
                rev: row.seq,
                deleted: false,
                blobs: Vec::new(),
                body: serde_json::to_value(body)
                    .map_err(|error| AppError::Internal(format!("sync body: {error}")))?,
            })
        }
        "note" => {
            let note: Option<NoteDocRow> = sqlx::query_as(
                "SELECT recipe_id,version,body,photo_jpeg,chat_message_id,created_at,updated_at
                 FROM recipe_notes WHERE id=? AND user_id=?",
            )
            .bind(&row.doc_id)
            .bind(user_id)
            .fetch_optional(&mut *conn)
            .await?;
            let Some(note) = note else {
                return Ok(tombstone_envelope(&row.doc_id, &row.kind, row.seq));
            };
            let photo = note
                .photo_jpeg
                .filter(|jpeg| !jpeg.is_empty())
                .map(|jpeg| jpeg_blob_id(&jpeg));
            set_photo_index(conn, user_id, "note", &row.doc_id, photo.as_deref()).await?;
            let blobs: Vec<String> = photo.iter().cloned().collect();
            let body = NoteBody {
                recipe_id: note.recipe_id,
                version: note.version,
                body: note.body,
                photo,
                chat_message_id: note.chat_message_id,
                created_at: note.created_at,
                updated_at: note.updated_at,
            };
            Ok(Envelope {
                id: row.doc_id.clone(),
                kind: row.kind.clone(),
                rev: row.seq,
                deleted: false,
                blobs,
                body: serde_json::to_value(body)
                    .map_err(|error| AppError::Internal(format!("sync body: {error}")))?,
            })
        }
        "chat" => {
            let message: Option<ChatDocRow> = sqlx::query_as(
                "SELECT recipe_id,role,content,status,change_label,change_state,
                        proposal_json,proposal_base,sources_json,created_at
                 FROM recipe_chat_messages WHERE id=? AND user_id=?",
            )
            .bind(&row.doc_id)
            .bind(user_id)
            .fetch_optional(&mut *conn)
            .await?;
            let Some(message) = message else {
                return Ok(tombstone_envelope(&row.doc_id, &row.kind, row.seq));
            };
            let proposal = if message.proposal_json.trim().is_empty() {
                None
            } else {
                Some(
                    serde_json::from_str::<Value>(&message.proposal_json).map_err(|error| {
                        AppError::Internal(format!("stored chat proposal: {error}"))
                    })?,
                )
            };
            let sources: Vec<TransferSource> = if message.sources_json.trim().is_empty() {
                Vec::new()
            } else {
                serde_json::from_str(&message.sources_json).unwrap_or_default()
            };
            let body = ChatBody {
                recipe_id: message.recipe_id,
                role: message.role,
                content: message.content,
                status: message.status,
                change_label: message.change_label,
                change_state: message.change_state,
                proposal,
                proposal_base: message.proposal_base,
                sources,
                created_at: message.created_at,
            };
            Ok(Envelope {
                id: row.doc_id.clone(),
                kind: row.kind.clone(),
                rev: row.seq,
                deleted: false,
                blobs: Vec::new(),
                body: serde_json::to_value(body)
                    .map_err(|error| AppError::Internal(format!("sync body: {error}")))?,
            })
        }
        other => Err(AppError::Internal(format!(
            "unknown sync document kind {other}"
        ))),
    }
}

// ---------------------------------------------------------------------------
// /v1/changes
// ---------------------------------------------------------------------------

fn query_number(params: &HashMap<String, String>, name: &str, default: i64) -> Result<i64> {
    match params.get(name).map(|value| value.trim()) {
        None | Some("") => Ok(default),
        Some(text) => text
            .parse::<i64>()
            .ok()
            .filter(|value| *value >= 0)
            .ok_or_else(|| AppError::SyncInvalidRequest(format!("{name} must be a whole number."))),
    }
}

async fn changes(
    State(state): State<Arc<AppState>>,
    device: SyncDevice,
    Query(params): Query<HashMap<String, String>>,
) -> Result<Json<Value>> {
    let since = query_number(&params, "since", 0)?;
    let limit = query_number(&params, "limit", 500)?.clamp(1, 500);
    let horizon: i64 =
        sqlx::query_scalar("SELECT seq FROM sync_tombstone_horizon WHERE user_id = ?")
            .bind(&device.user_id)
            .fetch_optional(&state.db)
            .await?
            .unwrap_or(0);
    let reset = since < horizon;
    let mut conn = state.db.acquire().await?;
    let rows: Vec<SyncDocRow> = sqlx::query_as(
        "SELECT doc_id,kind,seq,deleted FROM sync_docs
         WHERE user_id = ? AND seq > ? ORDER BY seq LIMIT ?",
    )
    .bind(&device.user_id)
    .bind(since)
    .bind(limit + 1)
    .fetch_all(&mut *conn)
    .await?;
    let more = rows.len() as i64 > limit;
    let mut docs = Vec::new();
    for row in rows.iter().take(limit as usize) {
        docs.push(build_envelope(&mut conn, row, &device.user_id).await?);
    }
    let next = docs.last().map_or(since, |doc: &Envelope| doc.rev);
    Ok(Json(json!({
        "docs": docs,
        "next": next,
        "more": more,
        "reset": reset,
    })))
}

// ---------------------------------------------------------------------------
// /v1/push
// ---------------------------------------------------------------------------

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PushRequest {
    #[serde(default)]
    docs: Vec<PushDoc>,
}

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct PushDoc {
    #[serde(default)]
    pub(crate) id: String,
    #[serde(default)]
    pub(crate) kind: String,
    #[serde(default)]
    pub(crate) base_rev: i64,
    #[serde(default)]
    pub(crate) deleted: bool,
    #[serde(default)]
    pub(crate) blobs: Vec<String>,
    #[serde(default)]
    pub(crate) body: Option<Value>,
}

enum PreparedKind {
    Recipe {
        content: Box<RecipeData>,
        ingredient_ids: Vec<String>,
        step_ids: Vec<String>,
        chart_json: String,
        photo: Option<String>,
        created_at: String,
        updated_at: String,
    },
    Version {
        recipe_id: String,
        number: i64,
        label: String,
        snapshot_json: String,
        created_at: String,
    },
    Note {
        recipe_id: String,
        version: Option<i64>,
        body: String,
        photo: Option<String>,
        chat_message_id: Option<String>,
        created_at: String,
        updated_at: String,
    },
    Chat {
        recipe_id: String,
        role: String,
        content: String,
        status: String,
        change_label: String,
        change_state: String,
        proposal_json: String,
        proposal_base: String,
        sources: Vec<Source>,
        created_at: String,
    },
}

pub(crate) struct PreparedDoc {
    pub(crate) id: String,
    pub(crate) kind: &'static str,
    pub(crate) base_rev: i64,
    pub(crate) deleted: bool,
    pub(crate) blobs: Vec<String>,
    pub(crate) recipe_id: String,
    prepared: Option<PreparedKind>,
}

impl PreparedDoc {
    fn photo_id(&self) -> Option<&str> {
        match &self.prepared {
            Some(PreparedKind::Recipe { photo, .. }) => photo.as_deref(),
            Some(PreparedKind::Note { photo, .. }) => photo.as_deref(),
            _ => None,
        }
    }
}

fn invalid(id: &str, message: impl AsRef<str>) -> AppError {
    AppError::SyncInvalidRequest(format!("Document {id}: {}", message.as_ref()))
}

fn parse_body<T: serde::de::DeserializeOwned>(
    id: &str,
    kind: &str,
    body: Option<Value>,
) -> std::result::Result<T, AppError> {
    let value = body.ok_or_else(|| invalid(id, "a live document needs a body"))?;
    if !value.is_object() {
        return Err(invalid(id, "the document body must be a JSON object"));
    }
    serde_json::from_value(value)
        .map_err(|_| invalid(id, format!("the {kind} body could not be read")))
}

fn check_blob_list(id: &str, blobs: &[String]) -> std::result::Result<(), AppError> {
    for blob in blobs {
        validate_blob_id(blob).map_err(|message| invalid(id, message))?;
    }
    Ok(())
}

fn check_optional_blob(id: &str, blob: &Option<String>) -> std::result::Result<(), AppError> {
    if let Some(blob) = blob {
        validate_blob_id(blob).map_err(|message| invalid(id, message))?;
    }
    Ok(())
}

fn clamped_timestamp(text: &str) -> Option<String> {
    let stamped = transfer::timestamp(text)?;
    let parsed = chrono::DateTime::parse_from_rfc3339(&stamped).ok()?;
    let now = Utc::now();
    let limit = now + chrono::Duration::seconds(86_400);
    if parsed.with_timezone(&Utc) > limit {
        Some(now.to_rfc3339())
    } else {
        Some(stamped)
    }
}

fn prepare_doc(doc: PushDoc) -> std::result::Result<PreparedDoc, AppError> {
    let id = doc.id.trim().to_string();
    if id.is_empty() {
        return Err(AppError::SyncInvalidRequest("A document has no id.".into()));
    }
    if doc.base_rev < 0 {
        return Err(invalid(&id, "baseRev cannot be negative"));
    }
    let kind = match doc.kind.as_str() {
        "recipe" => "recipe",
        "version" => "version",
        "note" => "note",
        "chat" => "chat",
        other => return Err(invalid(&id, format!("unknown kind {other}"))),
    };
    if doc.deleted {
        if doc.body.as_ref().is_some_and(|body| !body.is_null()) {
            return Err(invalid(&id, "a deleted document has no body"));
        }
        if !doc.blobs.is_empty() {
            return Err(invalid(&id, "a deleted document has no blobs"));
        }
        return Ok(PreparedDoc {
            recipe_id: if kind == "recipe" {
                id.clone()
            } else {
                String::new()
            },
            id,
            kind,
            base_rev: doc.base_rev,
            deleted: true,
            blobs: Vec::new(),
            prepared: None,
        });
    }
    check_blob_list(&id, &doc.blobs)?;
    let prepared = match kind {
        "recipe" => {
            let body: RecipeBody = parse_body(&id, kind, doc.body)?;
            check_optional_blob(&id, &body.photo)?;
            let mut ids = HashSet::new();
            for ingredient in &body.ingredients {
                if ingredient.id.trim().is_empty() || !ids.insert(ingredient.id.clone()) {
                    return Err(invalid(&id, "every ingredient needs its own block id"));
                }
            }
            for step in &body.steps {
                if step.id.trim().is_empty() || !ids.insert(step.id.clone()) {
                    return Err(invalid(&id, "every step needs its own block id"));
                }
            }
            let transfer_recipe = TransferRecipe {
                title: body.title,
                plate_name: body.plate_name,
                description: body.description,
                servings: body.servings,
                serving_choices: body.serving_choices,
                prep_minutes: body.prep_minutes,
                cook_minutes: body.cook_minutes,
                folder: body.folder,
                cuisine: body.cuisine,
                ingredients: body
                    .ingredients
                    .iter()
                    .map(|ingredient| TransferIngredient {
                        name: ingredient.name.clone(),
                        quantity: ingredient.quantity.clone(),
                        unit: ingredient.unit.clone(),
                        optional: ingredient.optional,
                    })
                    .collect(),
                steps: body
                    .steps
                    .iter()
                    .map(|step| TransferStep {
                        text: step.text.clone(),
                        ingredients: step.ingredients.clone(),
                    })
                    .collect(),
                sources: body.sources,
                photo: None,
                versions: Vec::new(),
                chat: Vec::new(),
                notes: Vec::new(),
            };
            let content =
                transfer::checked(1, transfer_recipe).map_err(|message| invalid(&id, message))?;
            let created_at = clamped_timestamp(&body.created_at)
                .ok_or_else(|| invalid(&id, "the recipe has no valid createdAt"))?;
            let updated_at = clamped_timestamp(&body.updated_at)
                .ok_or_else(|| invalid(&id, "the recipe has no valid updatedAt"))?;
            PreparedKind::Recipe {
                content: Box::new(content),
                ingredient_ids: body.ingredients.into_iter().map(|item| item.id).collect(),
                step_ids: body.steps.into_iter().map(|step| step.id).collect(),
                chart_json: body.chart_json,
                photo: body.photo,
                created_at,
                updated_at,
            }
        }
        "version" => {
            let body: VersionBody = parse_body(&id, kind, doc.body)?;
            if body.recipe_id.trim().is_empty() {
                return Err(invalid(&id, "a version needs a recipeId"));
            }
            let checked = transfer::checked_versions(
                1,
                vec![TransferVersion {
                    version: body.number,
                    label: body.label,
                    created_at: body.created_at,
                    snapshot: body.snapshot,
                }],
            )
            .map_err(|message| invalid(&id, message))?;
            let version = checked
                .into_iter()
                .next()
                .ok_or_else(|| invalid(&id, "the version could not be read"))?;
            let snapshot_json = serde_json::to_string(&version.snapshot)
                .map_err(|error| AppError::Internal(format!("sync snapshot: {error}")))?;
            PreparedKind::Version {
                recipe_id: body.recipe_id,
                number: version.version,
                label: version.label,
                snapshot_json,
                created_at: clamped_timestamp(&version.created_at).unwrap_or(version.created_at),
            }
        }
        "note" => {
            let body: NoteBody = parse_body(&id, kind, doc.body)?;
            if body.recipe_id.trim().is_empty() {
                return Err(invalid(&id, "a note needs a recipeId"));
            }
            check_optional_blob(&id, &body.photo)?;
            if let Some(chat_id) = &body.chat_message_id
                && chat_id.trim().is_empty()
            {
                return Err(invalid(&id, "chatMessageId cannot be blank"));
            }
            if let Some(version) = body.version
                && version < 1
            {
                return Err(invalid(&id, "a note's version must be 1 or more"));
            }
            let text = transfer::checked_note_body(1, 1, &body.body, body.photo.is_some())
                .map_err(|message| invalid(&id, message))?;
            let (created_at, updated_at) =
                transfer::checked_note_dates(1, 1, &body.created_at, &body.updated_at)
                    .map_err(|message| invalid(&id, message))?;
            let created_at = clamped_timestamp(&created_at).unwrap_or(created_at);
            let updated_at = clamped_timestamp(&updated_at).unwrap_or(updated_at);
            PreparedKind::Note {
                recipe_id: body.recipe_id,
                version: body.version,
                body: text,
                photo: body.photo,
                chat_message_id: body.chat_message_id,
                created_at,
                updated_at,
            }
        }
        "chat" => {
            let body: ChatBody = parse_body(&id, kind, doc.body)?;
            if body.recipe_id.trim().is_empty() {
                return Err(invalid(&id, "a chat message needs a recipeId"));
            }
            let message = transfer::checked_chat_message(
                1,
                1,
                &body.role,
                body.content,
                &body.status,
                &body.change_label,
                &body.change_state,
                body.sources,
                &body.created_at,
                true,
            )
            .map_err(|message| invalid(&id, message))?;
            let proposal_json = match body.proposal {
                None | Some(Value::Null) => String::new(),
                Some(value @ Value::Object(_)) => serde_json::to_string(&value)
                    .map_err(|error| AppError::Internal(format!("sync proposal: {error}")))?,
                Some(_) => {
                    return Err(invalid(&id, "a chat proposal must be an object or null"));
                }
            };
            if !body.proposal_base.trim().is_empty()
                && transfer::timestamp(&body.proposal_base).is_none()
            {
                return Err(invalid(&id, "proposalBase is not a valid date"));
            }
            PreparedKind::Chat {
                recipe_id: body.recipe_id,
                role: message.role,
                content: message.content,
                status: message.status,
                change_label: message.change_label,
                change_state: message.change_state,
                proposal_json,
                proposal_base: body.proposal_base,
                sources: message.sources,
                created_at: clamped_timestamp(&message.created_at).unwrap_or(message.created_at),
            }
        }
        _ => unreachable!(),
    };
    let recipe_id = match &prepared {
        PreparedKind::Recipe { .. } => id.clone(),
        PreparedKind::Version { recipe_id, .. }
        | PreparedKind::Note { recipe_id, .. }
        | PreparedKind::Chat { recipe_id, .. } => recipe_id.clone(),
    };
    let blobs = if doc.blobs.is_empty() {
        match prepared_photo(&prepared) {
            Some(photo) => vec![photo],
            None => Vec::new(),
        }
    } else {
        doc.blobs
    };
    Ok(PreparedDoc {
        id,
        kind,
        base_rev: doc.base_rev,
        deleted: false,
        blobs,
        recipe_id,
        prepared: Some(prepared),
    })
}

fn prepared_photo(prepared: &PreparedKind) -> Option<String> {
    match prepared {
        PreparedKind::Recipe { photo, .. } | PreparedKind::Note { photo, .. } => photo.clone(),
        _ => None,
    }
}

/// Validates and prepares one push batch. Every document is checked with the
/// same validators as JSON import before the write transaction starts.
pub(crate) fn prepare_push_docs(docs: Vec<PushDoc>) -> Result<Vec<PreparedDoc>> {
    if docs.len() > PUSH_DOC_LIMIT {
        return Err(AppError::SyncInvalidRequest(format!(
            "A push may hold at most {PUSH_DOC_LIMIT} documents."
        )));
    }
    let mut seen = HashSet::new();
    let mut prepared = Vec::with_capacity(docs.len());
    for doc in docs {
        let doc = prepare_doc(doc)?;
        if !seen.insert(doc.id.clone()) {
            return Err(invalid(&doc.id, "the same document appears twice"));
        }
        prepared.push(doc);
    }
    Ok(prepared)
}

/// Result of applying a prepared batch into local tables.
pub(crate) struct ApplyOutcome {
    /// The local `sync_docs.seq` each document ended up with.
    pub(crate) revs: HashMap<String, i64>,
    /// The account's highest local sequence after the batch.
    pub(crate) next: i64,
    /// Recipes whose step moments should be refreshed after commit.
    pub(crate) refresh_recipes: Vec<String>,
}

/// Applies prepared documents inside the caller's transaction, updating
/// `sync_docs` (and the local sequence) exactly as the hub's triggers do, and
/// returning the local sequence each document produced. Used by both the
/// self-hosted hub's push handler and the cloud client's pull/merge writes.
pub(crate) async fn apply_prepared_in_tx(
    tx: &mut sqlx::Transaction<'_, sqlx::Sqlite>,
    user_id: &str,
    prepared: Vec<PreparedDoc>,
) -> Result<ApplyOutcome> {
    let mut old_revs: HashMap<String, i64> = HashMap::new();
    for doc in &prepared {
        let old: Option<i64> =
            sqlx::query_scalar("SELECT seq FROM sync_docs WHERE doc_id = ? AND user_id = ?")
                .bind(&doc.id)
                .bind(user_id)
                .fetch_optional(&mut **tx)
                .await?;
        old_revs.insert(doc.id.clone(), old.unwrap_or(0));
    }
    // Every referenced blob must already be present (uploaded, or decrypted
    // into sync_blobs by the cloud client).
    let mut needed: Vec<String> = Vec::new();
    for doc in &prepared {
        if doc.deleted {
            continue;
        }
        for blob in doc.blobs.iter().map(String::as_str).chain(doc.photo_id()) {
            if !needed.iter().any(|seen| seen == blob) {
                needed.push(blob.to_string());
            }
        }
    }
    let mut loaded_blobs = HashMap::new();
    let mut missing = Vec::new();
    for blob_id in needed {
        match find_blob(tx, user_id, &blob_id).await? {
            Some(bytes) => {
                loaded_blobs.insert(blob_id, bytes);
            }
            None => missing.push(blob_id),
        }
    }
    if !missing.is_empty() {
        return Err(AppError::SyncMissingBlob(missing));
    }
    // Apply recipes first, then versions, chats, and notes; tombstones last,
    // with recipe tombstones after their cascaded children.
    let mut order: Vec<usize> = (0..prepared.len()).collect();
    order.sort_by_key(|&index| {
        let doc = &prepared[index];
        if doc.deleted {
            if doc.kind == "recipe" { 5 } else { 4 }
        } else {
            match doc.kind {
                "recipe" => 0,
                "version" => 1,
                "chat" => 2,
                "note" => 3,
                _ => 6,
            }
        }
    });
    let mut refresh_recipes = Vec::new();
    let mut applied_photo_blobs: Vec<String> = Vec::new();
    for index in order {
        let doc = &prepared[index];
        if doc.deleted {
            match doc.kind {
                "recipe" => {
                    sqlx::query(
                        "DELETE FROM sync_photo_index
                         WHERE user_id=? AND kind='note'
                           AND doc_id IN (SELECT id FROM recipe_notes WHERE recipe_id=?)",
                    )
                    .bind(user_id)
                    .bind(&doc.id)
                    .execute(&mut **tx)
                    .await?;
                    set_photo_index(tx, user_id, "recipe", &doc.id, None).await?;
                    delete_synced_recipe(tx, user_id, &doc.id).await?;
                }
                "version" => {
                    delete_synced_version(tx, user_id, &doc.id).await?;
                }
                "note" => {
                    set_photo_index(tx, user_id, "note", &doc.id, None).await?;
                    delete_synced_note(tx, user_id, &doc.id).await?;
                }
                "chat" => {
                    delete_synced_chat(tx, user_id, &doc.id).await?;
                }
                _ => {}
            }
            continue;
        }
        match doc.prepared.as_ref() {
            Some(PreparedKind::Recipe {
                content,
                ingredient_ids,
                step_ids,
                chart_json,
                photo,
                created_at,
                updated_at,
            }) => {
                let photo_bytes = match photo {
                    Some(photo) => Some(
                        loaded_blobs
                            .get(photo)
                            .map(Vec::as_slice)
                            .ok_or_else(|| AppError::SyncMissingBlob(vec![photo.clone()]))?,
                    ),
                    None => None,
                };
                let synced = SyncedRecipe {
                    id: &doc.id,
                    content,
                    ingredient_ids,
                    step_ids,
                    chart_json,
                    photo: photo_bytes,
                    created_at,
                    updated_at,
                };
                recipes::apply_synced_recipe(tx, user_id, &synced).await?;
                set_photo_index(tx, user_id, "recipe", &doc.id, photo.as_deref()).await?;
                if let Some(photo) = photo {
                    applied_photo_blobs.push(photo.clone());
                }
                refresh_recipes.push(doc.id.clone());
            }
            Some(PreparedKind::Version {
                recipe_id,
                number,
                label,
                snapshot_json,
                created_at,
            }) => {
                recipes::apply_synced_version(
                    tx,
                    user_id,
                    &doc.id,
                    recipe_id,
                    *number,
                    label,
                    snapshot_json,
                    created_at,
                )
                .await?;
            }
            Some(PreparedKind::Note {
                recipe_id,
                version,
                body,
                photo,
                chat_message_id,
                created_at,
                updated_at,
            }) => {
                let photo_bytes = match photo {
                    Some(photo) => Some(
                        loaded_blobs
                            .get(photo)
                            .map(Vec::as_slice)
                            .ok_or_else(|| AppError::SyncMissingBlob(vec![photo.clone()]))?,
                    ),
                    None => None,
                };
                let synced = SyncedNote {
                    id: &doc.id,
                    recipe_id,
                    version: *version,
                    body,
                    photo: photo_bytes,
                    chat_message_id: chat_message_id.as_deref(),
                    created_at,
                    updated_at,
                };
                recipes::apply_synced_note(tx, user_id, &synced).await?;
                set_photo_index(tx, user_id, "note", &doc.id, photo.as_deref()).await?;
                if let Some(photo) = photo {
                    applied_photo_blobs.push(photo.clone());
                }
            }
            Some(PreparedKind::Chat {
                recipe_id,
                role,
                content,
                status,
                change_label,
                change_state,
                proposal_json,
                proposal_base,
                sources,
                created_at,
            }) => {
                let synced = SyncedChat {
                    id: &doc.id,
                    recipe_id,
                    role,
                    content,
                    status,
                    change_label,
                    change_state,
                    proposal_json,
                    proposal_base,
                    sources,
                    created_at,
                };
                recipes::apply_synced_chat(tx, user_id, &synced).await?;
            }
            None => {
                return Err(invalid(&doc.id, "a live document has no prepared body"));
            }
        }
    }
    // The applied photo bytes now live in the recipe/note rows; temporary
    // upload rows are no longer needed.
    for blob_id in applied_photo_blobs {
        sqlx::query("DELETE FROM sync_blobs WHERE user_id=? AND id=?")
            .bind(user_id)
            .bind(&blob_id)
            .execute(&mut **tx)
            .await?;
    }
    // Every document in the batch gets a fresh rev. Triggers normally did
    // that already; a tombstone for a row that was not there, or a table
    // write that fired no trigger, is bumped here.
    let mut revs = HashMap::new();
    for doc in &prepared {
        let old = old_revs.get(&doc.id).copied().unwrap_or(0);
        let current: Option<(String, String, i64, i64)> = sqlx::query_as(
            "SELECT kind,recipe_id,seq,deleted FROM sync_docs
             WHERE doc_id = ? AND user_id = ?",
        )
        .bind(&doc.id)
        .bind(user_id)
        .fetch_optional(&mut **tx)
        .await?;
        let matches = current.as_ref().is_some_and(|(kind, _, seq, deleted)| {
            *seq > old && kind == doc.kind && ((*deleted != 0) == doc.deleted)
        });
        let rev = if matches {
            current.as_ref().map_or(0, |(_, _, seq, _)| *seq)
        } else {
            sqlx::query("UPDATE sync_counter SET seq = seq + 1 WHERE id = 1")
                .execute(&mut **tx)
                .await?;
            let seq: i64 = sqlx::query_scalar("SELECT seq FROM sync_counter WHERE id = 1")
                .fetch_one(&mut **tx)
                .await?;
            let recipe_id = current
                .as_ref()
                .map(|(_, recipe_id, _, _)| recipe_id.clone())
                .unwrap_or_else(|| doc.recipe_id.clone());
            let deleted_at = doc.deleted.then(sql_now);
            sqlx::query(
                "INSERT INTO sync_docs(doc_id,user_id,kind,recipe_id,seq,deleted,deleted_at)
                 VALUES(?,?,?,?,?,?,?)
                 ON CONFLICT(doc_id) DO UPDATE SET
                   user_id=excluded.user_id,
                   kind=excluded.kind,
                   recipe_id=excluded.recipe_id,
                   seq=excluded.seq,
                   deleted=excluded.deleted,
                   deleted_at=excluded.deleted_at",
            )
            .bind(&doc.id)
            .bind(user_id)
            .bind(doc.kind)
            .bind(recipe_id)
            .bind(seq)
            .bind(doc.deleted)
            .bind(deleted_at)
            .execute(&mut **tx)
            .await?;
            seq
        };
        revs.insert(doc.id.clone(), rev);
    }
    let next: i64 =
        sqlx::query_scalar("SELECT COALESCE(MAX(seq), 0) FROM sync_docs WHERE user_id = ?")
            .bind(user_id)
            .fetch_one(&mut **tx)
            .await?;
    Ok(ApplyOutcome {
        revs,
        next,
        refresh_recipes,
    })
}

async fn push(
    State(state): State<Arc<AppState>>,
    device: SyncDevice,
    Json(request): Json<PushRequest>,
) -> Result<Json<Value>> {
    let prepared = prepare_push_docs(request.docs)?;
    let doc_count = prepared.len();
    let user_id = device.user_id.as_str();
    let mut tx = begin_write(&state.db).await?;
    // Check every base revision before writing anything.
    let mut conflicts = Vec::new();
    for doc in &prepared {
        let row: Option<SyncDocRow> = sqlx::query_as(
            "SELECT doc_id,kind,seq,deleted FROM sync_docs
             WHERE doc_id = ? AND user_id = ?",
        )
        .bind(&doc.id)
        .bind(user_id)
        .fetch_optional(&mut *tx)
        .await?;
        let current_rev = row.as_ref().map_or(0, |row| row.seq);
        let current_deleted = row.as_ref().is_some_and(|row| row.deleted != 0);
        if doc.base_rev != current_rev && !(doc.base_rev == 0 && current_deleted) {
            let envelope = match row {
                Some(row) => build_envelope(&mut tx, &row, user_id).await?,
                None => tombstone_envelope(&doc.id, doc.kind, 0),
            };
            conflicts.push(
                serde_json::to_value(envelope)
                    .map_err(|error| AppError::Internal(format!("sync conflict: {error}")))?,
            );
        }
    }
    if !conflicts.is_empty() {
        tx.rollback().await?;
        return Err(AppError::SyncConflict(conflicts));
    }
    let outcome = apply_prepared_in_tx(&mut tx, user_id, prepared).await?;
    tx.commit().await?;
    for recipe_id in outcome.refresh_recipes {
        crate::moments::spawn_recipe_refresh(&state, user_id, &recipe_id);
    }
    info!(device_id = %device.id, docs = doc_count, next = outcome.next, "Sync push applied");
    let revs: Map<String, Value> = outcome
        .revs
        .into_iter()
        .map(|(id, rev)| (id, json!(rev)))
        .collect();
    Ok(Json(
        json!({ "revs": Value::Object(revs), "next": outcome.next }),
    ))
}

// ---------------------------------------------------------------------------
// /v1/blobs
// ---------------------------------------------------------------------------

async fn get_blob(
    State(state): State<Arc<AppState>>,
    device: SyncDevice,
    Path(id): Path<String>,
) -> Result<Response> {
    if !is_blob_id(&id) {
        return Err(AppError::SyncNotFound("That blob was not found.".into()));
    }
    let mut conn = state.db.acquire().await?;
    let Some(jpeg) = find_blob(&mut conn, &device.user_id, &id).await? else {
        return Err(AppError::SyncNotFound("That blob was not found.".into()));
    };
    Ok((
        [
            (header::CONTENT_TYPE, "image/jpeg".to_string()),
            (header::CONTENT_LENGTH, jpeg.len().to_string()),
        ],
        jpeg,
    )
        .into_response())
}

async fn put_blob(
    State(state): State<Arc<AppState>>,
    device: SyncDevice,
    Path(id): Path<String>,
    body: Bytes,
) -> Result<Json<Value>> {
    if !is_blob_id(&id) {
        return Err(AppError::SyncInvalidRequest(
            "A blob id must be 64 lowercase hex characters.".into(),
        ));
    }
    if body.len() > MAX_BLOB_BYTES {
        return Err(AppError::SyncTooLarge(
            "A blob may be at most 10 MiB.".into(),
        ));
    }
    let digest = jpeg_blob_id(&body);
    if digest != id {
        return Err(AppError::SyncInvalidRequest(
            "The blob id does not match the uploaded bytes.".into(),
        ));
    }
    sqlx::query(
        "INSERT INTO sync_blobs(user_id,id,jpeg,created_at) VALUES(?,?,?,?)
         ON CONFLICT(user_id,id) DO NOTHING",
    )
    .bind(&device.user_id)
    .bind(&id)
    .bind(body.as_ref())
    .bind(stamp())
    .execute(&state.db)
    .await?;
    Ok(Json(json!({})))
}

// ---------------------------------------------------------------------------
// /v1/live (SSE)
// ---------------------------------------------------------------------------

async fn current_rev(db: &SqlitePool, user_id: &str) -> Result<i64> {
    Ok(
        sqlx::query_scalar("SELECT COALESCE(MAX(seq), 0) FROM sync_docs WHERE user_id = ?")
            .bind(user_id)
            .fetch_one(db)
            .await?,
    )
}

async fn live(State(state): State<Arc<AppState>>, device: SyncDevice) -> Result<Response> {
    let (tx, rx) = tokio::sync::mpsc::channel::<std::result::Result<Event, Infallible>>(4);
    let db = state.db.clone();
    let user_id = device.user_id.clone();
    tokio::spawn(async move {
        let mut ticker = tokio::time::interval(LIVE_POLL);
        ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
        let mut last: Option<i64> = None;
        loop {
            match current_rev(&db, &user_id).await {
                Ok(next) if last != Some(next) => {
                    let event = Event::default().data(format!("{{\"next\":{next}}}"));
                    if tx.send(Ok(event)).await.is_err() {
                        break;
                    }
                    last = Some(next);
                }
                Ok(_) => {}
                Err(error) => warn!(%error, "Sync live revision check failed"),
            }
            ticker.tick().await;
        }
    });
    Ok(Sse::new(ReceiverStream::new(rx))
        .keep_alive(KeepAlive::default())
        .into_response())
}

// ---------------------------------------------------------------------------
// Pruning old tombstones and expired pairing codes
// ---------------------------------------------------------------------------

/// Prunes tombstones older than 180 days and records each account's highest
/// pruned rev in `sync_tombstone_horizon`, so a replica behind that point is
/// told to reset. Also removes expired pairing codes and client uploads that
/// no applied push consumed within 24 hours. Runs hourly.
pub(crate) async fn prune(db: &SqlitePool, now: &str) -> Result<u64> {
    let cutoff = chrono::DateTime::parse_from_rfc3339(now)
        .map(|time| {
            (time.with_timezone(&Utc) - Duration::days(TOMBSTONE_DAYS))
                .format("%Y-%m-%dT%H:%M:%S+00:00")
                .to_string()
        })
        .unwrap_or_else(|_| {
            (Utc::now() - Duration::days(TOMBSTONE_DAYS))
                .format("%Y-%m-%dT%H:%M:%S+00:00")
                .to_string()
        });
    let upload_cutoff = chrono::DateTime::parse_from_rfc3339(now)
        .map(|time| (time.with_timezone(&Utc) - Duration::hours(24)).to_rfc3339())
        .unwrap_or_else(|_| (Utc::now() - Duration::hours(24)).to_rfc3339());
    let mut tx = begin_write(db).await?;
    let rows: Vec<(String, i64)> = sqlx::query_as(
        "SELECT user_id, MAX(seq) FROM sync_docs
         WHERE deleted = 1 AND deleted_at IS NOT NULL AND deleted_at < ?
         GROUP BY user_id",
    )
    .bind(&cutoff)
    .fetch_all(&mut *tx)
    .await?;
    for (user_id, seq) in rows {
        sqlx::query(
            "INSERT INTO sync_tombstone_horizon(user_id,seq) VALUES(?,?)
             ON CONFLICT(user_id) DO UPDATE SET seq = MAX(seq, excluded.seq)",
        )
        .bind(&user_id)
        .bind(seq)
        .execute(&mut *tx)
        .await?;
    }
    let removed = sqlx::query(
        "DELETE FROM sync_docs
         WHERE deleted = 1 AND deleted_at IS NOT NULL AND deleted_at < ?",
    )
    .bind(&cutoff)
    .execute(&mut *tx)
    .await?
    .rows_affected();
    sqlx::query("DELETE FROM sync_pair_codes WHERE expires_at <= ?")
        .bind(now)
        .execute(&mut *tx)
        .await?;
    sqlx::query("DELETE FROM sync_blobs WHERE created_at < ?")
        .bind(&upload_cutoff)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(removed)
}

// ---------------------------------------------------------------------------
// Router
// ---------------------------------------------------------------------------

pub(crate) fn v1_router(state: Arc<AppState>) -> Router {
    let authenticated = Router::new()
        .route("/v1/account", get(account))
        .route("/v1/devices", get(devices))
        .route("/v1/devices/{id}", axum::routing::delete(delete_device))
        .route("/v1/device", axum::routing::delete(revoke_self))
        .route("/v1/changes", get(changes))
        .route(
            "/v1/push",
            post(push).layer(DefaultBodyLimit::max(5 * 1024 * 1024)),
        )
        .route(
            "/v1/blobs/{id}",
            get(get_blob)
                .put(put_blob)
                .layer(DefaultBodyLimit::max(MAX_BLOB_BYTES + 1)),
        )
        .route("/v1/live", get(live))
        .route_layer(middleware::from_fn_with_state(state.clone(), bearer_auth));
    Router::new()
        .route("/v1/pair", post(pair))
        .route("/v1/login", post(login))
        .merge(authenticated)
        .with_state(state)
}
