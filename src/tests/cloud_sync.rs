//! Cloud hub client: crypto round-trips, shared merge fixtures, the
//! pull/apply/echo/push/conflict/unlink loop against an in-process fake cloud
//! hub, the Settings Cloud sync block, and the web Delete control.

use super::{memory_db as database, test_state_with_cloud, user};
use crate::cloud_sync::{self, CloudExtras, crypto};
use crate::htmx::Flash;
use axum::{
    Json, Router,
    body::Bytes,
    extract::{Path, State},
    http::{HeaderMap, StatusCode, header},
    response::{IntoResponse, Response},
    routing::{delete, get, post},
};
use parking_lot::Mutex;
use serde_json::{Value, json};
use sqlx::SqlitePool;
use std::{collections::HashMap, fs, path::PathBuf, sync::Arc};
use uuid::Uuid;

const USER: &str = "u1";
const EMAIL: &str = "alice@example.com";
const AUTH_TOKEN: &str = "acct.secret";
const CODE: &str = "123456";

// ---------------------------------------------------------------------------
// Fake cloud hub
// ---------------------------------------------------------------------------

#[derive(Clone)]
struct FakeDoc {
    kind: String,
    rev: i64,
    deleted: bool,
    blobs: Vec<String>,
    body: Option<String>,
}

struct FakeHub {
    token: String,
    gone: bool,
    is_new: bool,
    emails: Vec<String>,
    key: Option<Value>,
    has_passphrase: bool,
    devices: i64,
    device_list: Vec<Value>,
    rev: i64,
    docs: HashMap<String, FakeDoc>,
    blobs: HashMap<String, Vec<u8>>,
    push_calls: usize,
    changes_calls: usize,
    delete_account_calls: usize,
    delete_device_calls: usize,
    fail_delete_account: bool,
}

impl FakeHub {
    fn new() -> Self {
        Self {
            token: AUTH_TOKEN.into(),
            gone: false,
            is_new: true,
            emails: Vec::new(),
            key: None,
            has_passphrase: false,
            devices: 1,
            device_list: vec![json!({
                "id": "dev-server",
                "name": "Recipe Repository server",
                "createdAt": "2026-01-01T00:00:00+00:00",
                "lastSeenAt": "2026-01-01T00:00:00+00:00",
                "current": true,
            })],
            rev: 0,
            docs: HashMap::new(),
            blobs: HashMap::new(),
            push_calls: 0,
            changes_calls: 0,
            delete_account_calls: 0,
            delete_device_calls: 0,
            fail_delete_account: false,
        }
    }
}

fn json_error(status: StatusCode, code: &str, message: &str) -> Response {
    (status, Json(json!({ "code": code, "message": message }))).into_response()
}

#[allow(clippy::result_large_err)]
fn require_auth(hub: &FakeHub, headers: &HeaderMap) -> std::result::Result<(), Response> {
    if hub.gone {
        return Err(json_error(
            StatusCode::GONE,
            "account_deleted",
            "Your cloud account was deleted.",
        ));
    }
    let expected = format!("Bearer {}", hub.token);
    if headers
        .get(header::AUTHORIZATION)
        .and_then(|value| value.to_str().ok())
        == Some(expected.as_str())
    {
        Ok(())
    } else {
        Err(json_error(
            StatusCode::UNAUTHORIZED,
            "unauthorized",
            "Sign in again to sync.",
        ))
    }
}

fn doc_json(id: &str, doc: &FakeDoc) -> Value {
    json!({
        "id": id,
        "kind": doc.kind,
        "rev": doc.rev,
        "deleted": doc.deleted,
        "blobs": doc.blobs,
        "body": if doc.deleted { Value::Null } else { doc.body.clone().map_or(Value::Null, Value::String) },
    })
}

async fn hub_auth_start(
    State(hub): State<Arc<Mutex<FakeHub>>>,
    Json(body): Json<Value>,
) -> Response {
    let mut hub = hub.lock();
    if let Some(email) = body.get("email").and_then(Value::as_str) {
        hub.emails.push(email.to_string());
    }
    (StatusCode::ACCEPTED, Json(json!({}))).into_response()
}

async fn hub_auth_verify(
    State(hub): State<Arc<Mutex<FakeHub>>>,
    Json(body): Json<Value>,
) -> Response {
    let code = body.get("code").and_then(Value::as_str).unwrap_or("");
    if code != CODE {
        return json_error(
            StatusCode::UNAUTHORIZED,
            "bad_code",
            "That code is not valid or has expired.",
        );
    }
    let hub = hub.lock();
    (
        StatusCode::OK,
        Json(json!({ "token": hub.token, "isNew": hub.is_new })),
    )
        .into_response()
}

async fn hub_account(State(hub): State<Arc<Mutex<FakeHub>>>, headers: HeaderMap) -> Response {
    let hub = hub.lock();
    if let Err(response) = require_auth(&hub, &headers) {
        return response;
    }
    Json(json!({
        "devices": hub.devices,
        "hasPassphrase": hub.has_passphrase,
        "notice": Value::Null,
    }))
    .into_response()
}

async fn hub_delete_account(
    State(hub): State<Arc<Mutex<FakeHub>>>,
    headers: HeaderMap,
) -> Response {
    let mut hub = hub.lock();
    if let Err(response) = require_auth(&hub, &headers) {
        return response;
    }
    if hub.fail_delete_account {
        return json_error(StatusCode::INTERNAL_SERVER_ERROR, "internal", "boom");
    }
    hub.gone = true;
    hub.docs.clear();
    hub.blobs.clear();
    hub.key = None;
    hub.device_list.clear();
    hub.delete_account_calls += 1;
    Json(json!({})).into_response()
}

async fn hub_get_key(State(hub): State<Arc<Mutex<FakeHub>>>, headers: HeaderMap) -> Response {
    let hub = hub.lock();
    if let Err(response) = require_auth(&hub, &headers) {
        return response;
    }
    Json(json!({ "wrapped": hub.key.clone().unwrap_or(Value::Null) })).into_response()
}

async fn hub_put_key(
    State(hub): State<Arc<Mutex<FakeHub>>>,
    headers: HeaderMap,
    Json(body): Json<Value>,
) -> Response {
    let mut hub = hub.lock();
    if let Err(response) = require_auth(&hub, &headers) {
        return response;
    }
    let wrapped = body.get("wrapped").cloned().unwrap_or(Value::Null);
    if wrapped.is_null() {
        hub.key = None;
        hub.has_passphrase = false;
    } else {
        hub.key = Some(wrapped);
        hub.has_passphrase = true;
    }
    Json(json!({})).into_response()
}

async fn hub_devices(State(hub): State<Arc<Mutex<FakeHub>>>, headers: HeaderMap) -> Response {
    let hub = hub.lock();
    if let Err(response) = require_auth(&hub, &headers) {
        return response;
    }
    Json(json!({ "devices": hub.device_list })).into_response()
}

async fn hub_delete_device(State(hub): State<Arc<Mutex<FakeHub>>>, headers: HeaderMap) -> Response {
    let mut hub = hub.lock();
    if let Err(response) = require_auth(&hub, &headers) {
        return response;
    }
    hub.delete_device_calls += 1;
    Json(json!({})).into_response()
}

async fn hub_changes(
    State(hub): State<Arc<Mutex<FakeHub>>>,
    headers: HeaderMap,
    axum::extract::Query(params): axum::extract::Query<HashMap<String, String>>,
) -> Response {
    let mut hub = hub.lock();
    if let Err(response) = require_auth(&hub, &headers) {
        return response;
    }
    hub.changes_calls += 1;
    let since: i64 = params
        .get("since")
        .and_then(|value| value.parse().ok())
        .unwrap_or(0);
    let limit: usize = params
        .get("limit")
        .and_then(|value| value.parse().ok())
        .unwrap_or(500)
        .min(500);
    let mut rows: Vec<(&String, &FakeDoc)> =
        hub.docs.iter().filter(|(_, doc)| doc.rev > since).collect();
    rows.sort_by_key(|(_, doc)| doc.rev);
    let more = rows.len() > limit;
    let page: Vec<Value> = rows
        .into_iter()
        .take(limit)
        .map(|(id, doc)| doc_json(id, doc))
        .collect();
    let next = page
        .last()
        .and_then(|doc| doc.get("rev"))
        .and_then(Value::as_i64)
        .unwrap_or(since);
    Json(json!({ "docs": page, "next": next, "more": more, "reset": false })).into_response()
}

async fn hub_push(
    State(hub): State<Arc<Mutex<FakeHub>>>,
    headers: HeaderMap,
    Json(body): Json<Value>,
) -> Response {
    let mut hub = hub.lock();
    if let Err(response) = require_auth(&hub, &headers) {
        return response;
    }
    hub.push_calls += 1;
    let docs = body
        .get("docs")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    // Missing blobs first (all-or-nothing).
    let mut missing = Vec::new();
    for doc in &docs {
        if doc.get("deleted").and_then(Value::as_bool).unwrap_or(false) {
            continue;
        }
        for blob in doc
            .get("blobs")
            .and_then(Value::as_array)
            .into_iter()
            .flatten()
            .filter_map(Value::as_str)
        {
            if !hub.blobs.contains_key(blob) && !missing.iter().any(|id| id == blob) {
                missing.push(blob.to_string());
            }
        }
    }
    if !missing.is_empty() {
        return (
            StatusCode::UNPROCESSABLE_ENTITY,
            Json(json!({ "code": "missing_blob", "blobs": missing })),
        )
            .into_response();
    }
    let mut conflicts = Vec::new();
    for doc in &docs {
        let id = doc.get("id").and_then(Value::as_str).unwrap_or("");
        let kind = doc.get("kind").and_then(Value::as_str).unwrap_or("recipe");
        let base_rev = doc.get("baseRev").and_then(Value::as_i64).unwrap_or(0);
        let current = hub.docs.get(id);
        let current_rev = current.map_or(0, |doc| doc.rev);
        let current_deleted = current.is_some_and(|doc| doc.deleted);
        let matches =
            base_rev == current_rev || (base_rev == 0 && (current.is_none() || current_deleted));
        if !matches {
            conflicts.push(match current {
                Some(existing) => doc_json(id, existing),
                None => json!({
                    "id": id,
                    "kind": kind,
                    "rev": 0,
                    "deleted": false,
                    "blobs": [],
                    "body": Value::Null,
                }),
            });
        }
    }
    if !conflicts.is_empty() {
        return (
            StatusCode::CONFLICT,
            Json(json!({ "code": "conflict", "conflicts": conflicts })),
        )
            .into_response();
    }
    let mut revs = serde_json::Map::new();
    for doc in docs {
        let id = doc
            .get("id")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        let kind = doc
            .get("kind")
            .and_then(Value::as_str)
            .unwrap_or("recipe")
            .to_string();
        let deleted = doc.get("deleted").and_then(Value::as_bool).unwrap_or(false);
        let blobs: Vec<String> = doc
            .get("blobs")
            .and_then(Value::as_array)
            .into_iter()
            .flatten()
            .filter_map(Value::as_str)
            .map(String::from)
            .collect();
        let body = if deleted {
            None
        } else {
            doc.get("body").and_then(Value::as_str).map(String::from)
        };
        hub.rev += 1;
        let rev = hub.rev;
        hub.docs.insert(
            id.clone(),
            FakeDoc {
                kind,
                rev,
                deleted,
                blobs,
                body,
            },
        );
        revs.insert(id, json!(rev));
    }
    Json(json!({ "revs": Value::Object(revs), "next": hub.rev })).into_response()
}

async fn hub_head_blob(
    State(hub): State<Arc<Mutex<FakeHub>>>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> Response {
    let hub = hub.lock();
    if let Err(response) = require_auth(&hub, &headers) {
        return response;
    }
    if hub.blobs.contains_key(&id) {
        StatusCode::OK.into_response()
    } else {
        StatusCode::NOT_FOUND.into_response()
    }
}

async fn hub_get_blob(
    State(hub): State<Arc<Mutex<FakeHub>>>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> Response {
    let hub = hub.lock();
    if let Err(response) = require_auth(&hub, &headers) {
        return response;
    }
    match hub.blobs.get(&id) {
        Some(bytes) => (
            [(header::CONTENT_TYPE, "application/octet-stream")],
            bytes.clone(),
        )
            .into_response(),
        None => json_error(StatusCode::NOT_FOUND, "not_found", "Blob not found."),
    }
}

async fn hub_put_blob(
    State(hub): State<Arc<Mutex<FakeHub>>>,
    headers: HeaderMap,
    Path(id): Path<String>,
    body: Bytes,
) -> Response {
    let mut hub = hub.lock();
    if let Err(response) = require_auth(&hub, &headers) {
        return response;
    }
    hub.blobs.insert(id, body.to_vec());
    Json(json!({})).into_response()
}

fn fake_router(hub: Arc<Mutex<FakeHub>>) -> Router {
    Router::new()
        .route("/v1/auth/start", post(hub_auth_start))
        .route("/v1/auth/verify", post(hub_auth_verify))
        .route("/v1/account", get(hub_account).delete(hub_delete_account))
        .route("/v1/key", get(hub_get_key).put(hub_put_key))
        .route("/v1/devices", get(hub_devices))
        .route("/v1/device", delete(hub_delete_device))
        .route("/v1/changes", get(hub_changes))
        .route("/v1/push", post(hub_push))
        .route(
            "/v1/blobs/{id}",
            get(hub_get_blob).head(hub_head_blob).put(hub_put_blob),
        )
        .with_state(hub)
}

async fn start_hub(hub: Arc<Mutex<FakeHub>>) -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let app = fake_router(hub);
    tokio::spawn(async move {
        axum::serve(listener, app).await.unwrap();
    });
    format!("http://{addr}")
}

// ---------------------------------------------------------------------------
// Fixtures and helpers
// ---------------------------------------------------------------------------

async fn create_user(db: &SqlitePool, id: &str, username: &str) {
    sqlx::query("INSERT INTO users(id,username,password_hash,created_at) VALUES(?,?,?,?)")
        .bind(id)
        .bind(username)
        .bind("")
        .bind(crate::stamp())
        .execute(db)
        .await
        .unwrap();
}

fn recipe_body(title: &str, updated_at: &str) -> Value {
    json!({
        "title": title,
        "plateName": "",
        "description": "Eggs in sauce",
        "servings": 4,
        "servingChoices": [2, 4, 8],
        "prepMinutes": 10,
        "cookMinutes": 20,
        "folder": "",
        "cuisine": "",
        "ingredients": [{
            "id": Uuid::new_v4().to_string(),
            "name": "eggs",
            "quantity": "4",
            "unit": "",
            "optional": false
        }],
        "steps": [{
            "id": Uuid::new_v4().to_string(),
            "text": "Cook.",
            "ingredients": ["4 eggs"]
        }],
        "sources": [],
        "chartJson": "",
        "photo": null,
        "createdAt": "2026-01-01T00:00:00+00:00",
        "updatedAt": updated_at
    })
}

async fn insert_local_recipe(
    db: &SqlitePool,
    id: &str,
    title: &str,
    updated_at: &str,
    photo: Option<&[u8]>,
) {
    sqlx::query(
        "INSERT INTO recipes(id,title,plate_name,description,servings,serving_choices_json,
                             prep_minutes,cook_minutes,chart_json,folder,cuisine,user_id,
                             created_at,updated_at,thumbnail_jpeg)
         VALUES(?,?,?,'Eggs',4,'[2,4,8]',10,20,'','','',?,'2026-01-01T00:00:00+00:00',?,?)",
    )
    .bind(id)
    .bind(title)
    .bind(title)
    .bind(USER)
    .bind(updated_at)
    .bind(photo)
    .execute(db)
    .await
    .unwrap();
    let block_id = Uuid::new_v4().to_string();
    sqlx::query(
        "INSERT INTO recipe_blocks(id,recipe_id,section,position,text,quantity,unit,optional)
         VALUES(?,?, 'ingredient',0,'eggs','4','',0)",
    )
    .bind(&block_id)
    .bind(id)
    .execute(db)
    .await
    .unwrap();
    let step_id = Uuid::new_v4().to_string();
    sqlx::query(
        "INSERT INTO recipe_blocks(id,recipe_id,section,position,text)
         VALUES(?,?, 'step',0,'Cook.')",
    )
    .bind(&step_id)
    .bind(id)
    .execute(db)
    .await
    .unwrap();
}

async fn insert_link(db: &SqlitePool, hub_url: &str, key: &[u8; 32]) {
    sqlx::query(
        "INSERT INTO cloud_links(user_id,hub_url,token,library_key,email,last_rev,status,
                                 last_error,synced_at,devices,has_passphrase,notice)
         VALUES(?,?,?,?,?,0,'idle','',NULL,1,0,'')",
    )
    .bind(USER)
    .bind(hub_url)
    .bind(AUTH_TOKEN)
    .bind(crypto::encode_library_key(key))
    .bind(EMAIL)
    .execute(db)
    .await
    .unwrap();
}

fn host_headers() -> HeaderMap {
    let mut headers = HeaderMap::new();
    headers.insert(header::HOST, "recipes.local:8080".parse().unwrap());
    headers
}

// ---------------------------------------------------------------------------
// Crypto
// ---------------------------------------------------------------------------

#[test]
fn crypto_round_trips_with_fixed_vectors() {
    let key = [7u8; 32];
    let id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    let plaintext = br#"{"title":"Soup","updatedAt":"2026-01-01T00:00:00+00:00"}"#;
    let encoded = crypto::seal_document_body(&key, id, "recipe", plaintext).unwrap();
    assert_ne!(encoded, String::from_utf8_lossy(plaintext));
    assert_eq!(
        crypto::open_document_body(&key, id, "recipe", &encoded).unwrap(),
        plaintext
    );
    // A body cannot be moved to another id or kind (AAD binding).
    assert!(
        crypto::open_document_body(
            &key,
            "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
            "recipe",
            &encoded
        )
        .is_err()
    );
    assert!(crypto::open_document_body(&key, id, "note", &encoded).is_err());

    let jpeg = b"\xff\xd8\xff\xe0fixed-jpeg-bytes";
    let blob_id = crypto::blob_id(&key, jpeg);
    assert_eq!(blob_id.len(), 64);
    assert!(
        blob_id
            .bytes()
            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
    );
    assert_eq!(
        crypto::hmac_sha256_hex(b"key", b"The quick brown fox jumps over the lazy dog"),
        "f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8"
    );
    let sealed = crypto::seal_blob(&key, &blob_id, jpeg).unwrap();
    assert_eq!(sealed.len(), 12 + jpeg.len() + 16);
    assert_eq!(crypto::open_blob(&key, &blob_id, &sealed).unwrap(), jpeg);
    assert!(crypto::open_blob(&key, "another-id", &sealed).is_err());
    let mut tampered = sealed.clone();
    let last = tampered.len() - 1;
    tampered[last] ^= 1;
    assert!(crypto::open_blob(&key, &blob_id, &tampered).is_err());

    let wrapped = crypto::wrap_key(&key, "correct horse battery staple").unwrap();
    assert_eq!(wrapped.alg, "argon2id-aes256gcm");
    assert_eq!((wrapped.m, wrapped.t, wrapped.p), (65536, 3, 1));
    assert_eq!(
        crypto::unwrap_key(&wrapped, "correct horse battery staple").unwrap(),
        key
    );
    assert!(crypto::unwrap_key(&wrapped, "wrong").is_err());
    let json = serde_json::to_value(&wrapped).unwrap();
    assert_eq!(crypto::parse_wrapped_key(&json).unwrap(), Some(wrapped));

    let qr = crypto::encode_key_qr(&key);
    assert!(qr.starts_with("rrkey:1:"));
    assert_eq!(crypto::parse_key_qr(&qr), Some(key));
    assert_eq!(crypto::parse_key_qr("rrkey:1:not-a-key"), None);
}

// ---------------------------------------------------------------------------
// Merge fixtures
// ---------------------------------------------------------------------------

fn fixture_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("sync/fixtures/merge")
}

fn expected_doc(value: Option<&Value>) -> merge_expected::ExpectedDoc {
    merge_expected::ExpectedDoc::from_value(value)
}

mod merge_expected {
    use super::*;
    use crate::sync::merge::DocState;

    pub(super) enum ExpectedDoc {
        Tombstone,
        Body(Value),
    }

    impl ExpectedDoc {
        pub(super) fn from_value(value: Option<&Value>) -> Self {
            match value {
                None | Some(Value::Null) => Self::Tombstone,
                Some(body) => Self::Body(body.clone()),
            }
        }

        pub(super) fn matches(&self, state: &DocState) -> bool {
            match (self, state) {
                (Self::Tombstone, DocState::Tombstone) => true,
                (Self::Body(expected), DocState::Live(actual)) => expected == actual,
                _ => false,
            }
        }
    }
}

use crate::sync::merge;

#[test]
fn every_shared_merge_fixture_passes() {
    let dir = fixture_dir();
    let mut files: Vec<PathBuf> = fs::read_dir(&dir)
        .unwrap()
        .filter_map(|entry| entry.ok().map(|entry| entry.path()))
        .filter(|path| path.extension().and_then(|ext| ext.to_str()) == Some("json"))
        .collect();
    files.sort();
    assert!(!files.is_empty(), "no merge fixtures in {}", dir.display());
    for path in files {
        let root: Value = serde_json::from_str(&fs::read_to_string(&path).unwrap()).unwrap();
        let file = path.file_name().unwrap().to_string_lossy().to_string();
        let name = root
            .get("name")
            .and_then(Value::as_str)
            .unwrap_or(&file)
            .to_string();
        let kind = root.get("kind").and_then(Value::as_str).unwrap();
        let base = merge::doc_state_of(root.get("base"));
        let local = merge::doc_state_of(root.get("local"));
        let remote =
            merge::doc_state_of(root.get("remote")).unwrap_or_else(|| panic!("{name}: remote"));
        let expected = root.get("expected").and_then(Value::as_object).unwrap();
        let expected_winner = expected_doc(expected.get("winner"));
        let expected_extra: Vec<Value> = expected
            .get("extraVersions")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let local_changed = !merge::same_doc(base.as_ref(), local.as_ref());
        match kind {
            "recipe" => {
                let recipe_id = root
                    .get("recipeId")
                    .and_then(Value::as_str)
                    .unwrap_or("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
                let next_version = root.get("nextVersion").and_then(Value::as_i64).unwrap();
                let now = root
                    .get("now")
                    .and_then(Value::as_str)
                    .unwrap_or("2026-12-17T00:00:00.000000Z");
                let result = merge::merge_recipe(
                    local.as_ref(),
                    &remote,
                    local_changed,
                    recipe_id,
                    next_version,
                    now,
                );
                assert!(expected_winner.matches(&result.winner), "{name}: winner");
                assert_eq!(
                    result.extra_version.into_iter().collect::<Vec<_>>(),
                    expected_extra,
                    "{name}: extraVersions"
                );
                if let Some(push) = expected.get("pushLocal").and_then(Value::as_bool) {
                    assert_eq!(result.push_local, push, "{name}: pushLocal");
                }
            }
            "note" => {
                let result = merge::merge_note(local.as_ref(), &remote, local_changed);
                assert!(expected_winner.matches(&result.winner), "{name}: winner");
                assert!(expected_extra.is_empty(), "{name}: extraVersions");
                if let Some(push) = expected.get("pushLocal").and_then(Value::as_bool) {
                    assert_eq!(result.push_local, push, "{name}: pushLocal");
                }
            }
            "chat" => {
                let result = merge::merge_chat(local.as_ref(), &remote, local_changed);
                assert!(expected_winner.matches(&result.winner), "{name}: winner");
                assert!(expected_extra.is_empty(), "{name}: extraVersions");
                if let Some(push) = expected.get("pushLocal").and_then(Value::as_bool) {
                    assert_eq!(result.push_local, push, "{name}: pushLocal");
                }
            }
            "version" => {
                let local_envelope = root.get("local").and_then(Value::as_object).unwrap();
                let local_body = local.as_ref().unwrap().body().unwrap();
                let remote_body = remote.body().unwrap();
                let local_id = local_envelope.get("id").and_then(Value::as_str).unwrap();
                let local_number = local_body.get("number").and_then(Value::as_i64).unwrap();
                let remote_number = remote_body.get("number").and_then(Value::as_i64).unwrap();
                let max_version = root
                    .get("maxVersion")
                    .and_then(Value::as_i64)
                    .unwrap_or(local_number.max(remote_number));
                let notes: Vec<merge::NoteVersionRef> = root
                    .get("localNotes")
                    .and_then(Value::as_array)
                    .into_iter()
                    .flatten()
                    .map(|note| merge::NoteVersionRef {
                        id: note.get("id").and_then(Value::as_str).unwrap().to_string(),
                        version: note.get("version").and_then(Value::as_i64),
                    })
                    .collect();
                let plan = merge::plan_version_clash(
                    &[merge::VersionRef {
                        id: local_id.to_string(),
                        number: local_number,
                        created_at: local_body
                            .get("createdAt")
                            .and_then(Value::as_str)
                            .unwrap_or("")
                            .to_string(),
                        body: local_body.clone(),
                    }],
                    &[remote_number].into_iter().collect(),
                    max_version,
                    &notes,
                );
                assert_eq!(
                    remote_body,
                    expected.get("winner").unwrap(),
                    "{name}: hub version stays"
                );
                assert_eq!(
                    plan.renumbered
                        .iter()
                        .map(|renumber| renumber.body.clone())
                        .collect::<Vec<_>>(),
                    expected_extra,
                    "{name}: renumbered local version"
                );
                let expected_updates: Vec<(String, i64)> = expected
                    .get("noteUpdates")
                    .and_then(Value::as_array)
                    .into_iter()
                    .flatten()
                    .map(|note| {
                        (
                            note.get("id").and_then(Value::as_str).unwrap().to_string(),
                            note.get("version").and_then(Value::as_i64).unwrap(),
                        )
                    })
                    .collect();
                let actual_updates: Vec<(String, i64)> = plan
                    .note_updates
                    .into_iter()
                    .map(|update| (update.id, update.version))
                    .collect();
                assert_eq!(actual_updates, expected_updates, "{name}: noteUpdates");
            }
            other => panic!("{name}: unknown kind {other}"),
        }
    }
}

// ---------------------------------------------------------------------------
// Link flow and Settings block
// ---------------------------------------------------------------------------

#[tokio::test]
async fn cloud_link_flow_creates_key_shows_qr_and_links() {
    let db = database().await;
    create_user(&db, USER, "alice").await;
    let hub = Arc::new(Mutex::new(FakeHub::new()));
    let url = start_hub(hub.clone()).await;
    let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));

    // The block is hidden when CLOUD_SYNC_URL is unset.
    let plain_state =
        crate::tests::test_state_with_cloud(database().await, crate::mail::Mail::default(), None);
    let plain_html = crate::settings_view(
        &plain_state,
        &user(USER),
        &Flash::default(),
        crate::groups::GroupExtras::default(),
        crate::sync::DeviceExtras::default(),
        CloudExtras::default(),
        &host_headers(),
    )
    .await
    .unwrap()
    .0;
    assert!(!plain_html.contains("id=\"cloud\""), "{plain_html}");

    let html = cloud_sync::start_link(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::EmailForm {
            email: "Alice@Example.COM ".into(),
        }),
    )
    .await
    .unwrap()
    .0;
    assert!(html.contains("id=\"cloud\""), "{html}");
    assert!(html.contains("Code from the email"), "{html}");
    assert_eq!(hub.lock().emails, vec![EMAIL.to_string()]);

    let html = cloud_sync::verify_code(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::CodeForm { code: CODE.into() }),
    )
    .await
    .unwrap()
    .0;
    assert!(html.contains("Create cloud sync"), "{html}");
    assert!(
        html.contains("Without it, losing all your devices loses the cloud copy."),
        "{html}"
    );

    let response = cloud_sync::link_new_key(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::PassphraseForm {
            passphrase: "my passphrase".into(),
        }),
    )
    .await
    .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(response.headers()[header::LOCATION], "/settings#cloud");
    assert!(
        response.headers()[header::SET_COOKIE]
            .to_str()
            .unwrap()
            .starts_with("recipe_flash=cloud_linked;")
    );
    let link: (String, String) =
        sqlx::query_as("SELECT token, library_key FROM cloud_links WHERE user_id = ?")
            .bind(USER)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(link.0, AUTH_TOKEN);
    let stored_key = crypto::decode_library_key(&link.1).unwrap();
    let wrapped = hub.lock().key.clone().unwrap();
    let parsed = crypto::parse_wrapped_key(&wrapped).unwrap().unwrap();
    let key = crypto::unwrap_key(&parsed, "my passphrase").unwrap();
    assert_eq!(key, stored_key);
    let has_passphrase: i64 =
        sqlx::query_scalar("SELECT has_passphrase FROM cloud_links WHERE user_id = ?")
            .bind(USER)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(has_passphrase, 1);

    let settings = crate::settings_view(
        &state,
        &user(USER),
        &Flash::default(),
        crate::groups::GroupExtras::default(),
        crate::sync::DeviceExtras::default(),
        CloudExtras::default(),
        &host_headers(),
    )
    .await
    .unwrap()
    .0;
    assert!(
        settings.contains("Signed in as alice@example.com"),
        "{settings}"
    );
    assert!(settings.contains("Recipe Repository server"), "{settings}");
    assert!(settings.contains("Sync now"), "{settings}");
    assert!(settings.contains("Delete…"), "{settings}");

    let key_page = cloud_sync::show_key(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
    )
    .await
    .unwrap()
    .0;
    assert!(key_page.contains("rrkey:1:"), "{key_page}");
    assert!(key_page.contains("class=\"pairing-qr\""), "{key_page}");
    assert!(key_page.contains("<path d=\"M"), "{key_page}");
    assert!(key_page.contains("Show key"), "{key_page}");
}

#[tokio::test]
async fn cloud_link_flow_unlocks_with_passphrase_or_pasted_key() {
    let db = database().await;
    create_user(&db, USER, "alice").await;
    let key = [9u8; 32];
    let hub = Arc::new(Mutex::new(FakeHub::new()));
    {
        let mut h = hub.lock();
        h.is_new = false;
        h.has_passphrase = true;
        let wrapped = crypto::wrap_key(&key, "open sesame").unwrap();
        h.key = Some(serde_json::to_value(wrapped).unwrap());
    }
    let url = start_hub(hub.clone()).await;
    let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));
    let _ = cloud_sync::start_link(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::EmailForm {
            email: EMAIL.into(),
        }),
    )
    .await
    .unwrap();
    let html = cloud_sync::verify_code(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::CodeForm { code: CODE.into() }),
    )
    .await
    .unwrap()
    .0;
    assert!(html.contains("Unlock and link"), "{html}");
    let wrong = cloud_sync::unlock_key(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::PassphraseForm {
            passphrase: "wrong".into(),
        }),
    )
    .await
    .unwrap();
    let body = super::body_text(wrong).await;
    assert!(body.contains("unlock your cloud key"), "{body}");
    assert!(
        cloud_sync::panel(&state, USER, &Flash::default(), CloudExtras::default())
            .await
            .unwrap()
            .is_some()
    );
    let linked = cloud_sync::unlock_key(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::PassphraseForm {
            passphrase: "open sesame".into(),
        }),
    )
    .await
    .unwrap();
    assert_eq!(linked.status(), StatusCode::SEE_OTHER);
    let stored: String =
        sqlx::query_scalar("SELECT library_key FROM cloud_links WHERE user_id = ?")
            .bind(USER)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(stored, crypto::encode_library_key(&key));

    // Pasting an rrkey also works, after linking again from scratch.
    sqlx::query("DELETE FROM cloud_links WHERE user_id = ?")
        .bind(USER)
        .execute(&db)
        .await
        .unwrap();
    let _ = cloud_sync::start_link(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::EmailForm {
            email: EMAIL.into(),
        }),
    )
    .await
    .unwrap();
    let _ = cloud_sync::verify_code(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::CodeForm { code: CODE.into() }),
    )
    .await
    .unwrap();
    let pasted = cloud_sync::link_with_key(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::KeyForm {
            key: crypto::encode_key_qr(&[1u8; 32]),
        }),
    )
    .await
    .unwrap();
    assert_eq!(pasted.status(), StatusCode::SEE_OTHER);
    let stored: String =
        sqlx::query_scalar("SELECT library_key FROM cloud_links WHERE user_id = ?")
            .bind(USER)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(stored, crypto::encode_library_key(&[1u8; 32]));
}

// ---------------------------------------------------------------------------
// Pull / apply / echo suppression, push, conflicts, 410
// ---------------------------------------------------------------------------

#[tokio::test]
async fn pull_applies_documents_and_suppresses_the_echo() {
    let db = database().await;
    create_user(&db, USER, "alice").await;
    let key = [3u8; 32];
    let hub = Arc::new(Mutex::new(FakeHub::new()));
    let url = start_hub(hub.clone()).await;
    let doc_id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    let body = recipe_body("Remote soup", "2026-03-01T10:00:00+00:00");
    let encoded =
        crypto::seal_document_body(&key, doc_id, "recipe", &serde_json::to_vec(&body).unwrap())
            .unwrap();
    {
        let mut h = hub.lock();
        h.rev = 1;
        h.docs.insert(
            doc_id.into(),
            FakeDoc {
                kind: "recipe".into(),
                rev: 1,
                deleted: false,
                blobs: vec![],
                body: Some(encoded),
            },
        );
    }
    insert_link(&db, &url, &key).await;
    let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));

    cloud_sync::run_now(state.clone(), USER.into())
        .await
        .unwrap();

    let (title, updated): (String, String) =
        sqlx::query_as("SELECT title,updated_at FROM recipes WHERE id = ?")
            .bind(doc_id)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(title, "Remote soup");
    assert_eq!(updated, "2026-03-01T10:00:00+00:00");
    let local_seq: i64 =
        sqlx::query_scalar("SELECT seq FROM sync_docs WHERE doc_id = ? AND user_id = ?")
            .bind(doc_id)
            .bind(USER)
            .fetch_one(&db)
            .await
            .unwrap();
    let (applied_seq, hub_rev, base_body): (i64, i64, Option<String>) = sqlx::query_as(
        "SELECT applied_seq,hub_rev,base_body FROM cloud_link_docs WHERE user_id = ? AND doc_id = ?",
    )
    .bind(USER)
    .bind(doc_id)
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(applied_seq, local_seq);
    assert_eq!(hub_rev, 1);
    assert!(base_body.unwrap().contains("Remote soup"));
    let last_rev: i64 = sqlx::query_scalar("SELECT last_rev FROM cloud_links WHERE user_id = ?")
        .bind(USER)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(last_rev, 1);
    assert_eq!(
        hub.lock().push_calls,
        0,
        "pulled doc must not echo as a push"
    );

    // A second run is idle too.
    cloud_sync::run_now(state.clone(), USER.into())
        .await
        .unwrap();
    assert_eq!(hub.lock().push_calls, 0);
    let dirty: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM sync_docs d
         LEFT JOIN cloud_link_docs l ON l.user_id=d.user_id AND l.doc_id=d.doc_id
         WHERE d.user_id = ? AND d.seq > COALESCE(l.applied_seq,0)",
    )
    .bind(USER)
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(dirty, 0);
}

#[tokio::test]
async fn push_uploads_encrypted_blobs_and_documents() {
    let db = database().await;
    create_user(&db, USER, "alice").await;
    let key = [5u8; 32];
    let hub = Arc::new(Mutex::new(FakeHub::new()));
    let url = start_hub(hub.clone()).await;
    insert_link(&db, &url, &key).await;
    let jpeg = b"\xff\xd8\xff\xe0push-photo-bytes".to_vec();
    let doc_id = "11111111-1111-4111-8111-111111111111";
    insert_local_recipe(
        &db,
        doc_id,
        "Local soup",
        "2026-02-01T10:00:00+00:00",
        Some(&jpeg),
    )
    .await;
    let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));

    cloud_sync::run_now(state.clone(), USER.into())
        .await
        .unwrap();
    assert_eq!(hub.lock().push_calls, 1);
    let hub_doc = hub.lock().docs.get(doc_id).cloned().unwrap();
    assert_eq!(hub_doc.rev, 1);
    assert!(!hub_doc.deleted);
    let cloud_blob_id = crypto::blob_id(&key, &jpeg);
    assert_eq!(hub_doc.blobs, vec![cloud_blob_id.clone()]);
    let encrypted_blob = hub.lock().blobs.get(&cloud_blob_id).cloned().unwrap();
    assert_ne!(encrypted_blob, jpeg);
    assert_eq!(
        crypto::open_blob(&key, &cloud_blob_id, &encrypted_blob).unwrap(),
        jpeg
    );
    let plain =
        crypto::open_document_body(&key, doc_id, "recipe", hub_doc.body.as_deref().unwrap())
            .unwrap();
    let body: Value = serde_json::from_slice(&plain).unwrap();
    assert_eq!(body["title"], "Local soup");
    assert_eq!(body["photo"], cloud_blob_id);

    let (link_rev, applied_seq): (i64, i64) = sqlx::query_as(
        "SELECT hub_rev,applied_seq FROM cloud_link_docs WHERE user_id = ? AND doc_id = ?",
    )
    .bind(USER)
    .bind(doc_id)
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(link_rev, 1);
    let local_seq: i64 =
        sqlx::query_scalar("SELECT seq FROM sync_docs WHERE doc_id = ? AND user_id = ?")
            .bind(doc_id)
            .bind(USER)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(applied_seq, local_seq);
    // Second run pushes nothing.
    cloud_sync::run_now(state.clone(), USER.into())
        .await
        .unwrap();
    assert_eq!(hub.lock().push_calls, 1);
}

#[tokio::test]
async fn conflict_merges_remote_newer_recipe_and_creates_version() {
    let db = database().await;
    create_user(&db, USER, "alice").await;
    let key = [11u8; 32];
    let hub = Arc::new(Mutex::new(FakeHub::new()));
    let url = start_hub(hub.clone()).await;
    let doc_id = "22222222-2222-4222-8222-222222222222";
    insert_link(&db, &url, &key).await;
    insert_local_recipe(
        &db,
        doc_id,
        "Local older",
        "2026-02-02T10:00:00+00:00",
        None,
    )
    .await;
    let remote_body = recipe_body("Remote newer", "2026-02-03T10:00:00+00:00");
    let encoded = crypto::seal_document_body(
        &key,
        doc_id,
        "recipe",
        &serde_json::to_vec(&remote_body).unwrap(),
    )
    .unwrap();
    {
        let mut h = hub.lock();
        h.rev = 1;
        h.docs.insert(
            doc_id.into(),
            FakeDoc {
                kind: "recipe".into(),
                rev: 1,
                deleted: false,
                blobs: vec![],
                body: Some(encoded),
            },
        );
    }
    let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));

    cloud_sync::run_now(state.clone(), USER.into())
        .await
        .unwrap();

    let (title, updated): (String, String) =
        sqlx::query_as("SELECT title,updated_at FROM recipes WHERE id = ?")
            .bind(doc_id)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(title, "Remote newer");
    assert_eq!(updated, "2026-02-03T10:00:00+00:00");
    let versions: Vec<(i64, String)> = sqlx::query_as(
        "SELECT version,label FROM recipe_versions WHERE recipe_id = ? ORDER BY version",
    )
    .bind(doc_id)
    .fetch_all(&db)
    .await
    .unwrap();
    assert_eq!(versions.len(), 1, "losing local recipe kept as a version");
    assert_eq!(versions[0].1, "From another device");
    let snapshot: String =
        sqlx::query_scalar("SELECT snapshot FROM recipe_versions WHERE recipe_id = ?")
            .bind(doc_id)
            .fetch_one(&db)
            .await
            .unwrap();
    assert!(snapshot.contains("Local older"), "{snapshot}");
    // The new version was pushed to the hub (two hub docs now).
    assert_eq!(hub.lock().docs.len(), 2);
    our_assert_local_recipe_clean(&db, doc_id).await;
}

async fn our_assert_local_recipe_clean(db: &SqlitePool, doc_id: &str) {
    let dirty: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM sync_docs d
         LEFT JOIN cloud_link_docs l ON l.user_id=d.user_id AND l.doc_id=d.doc_id
         WHERE d.user_id = ? AND d.doc_id = ? AND d.seq > COALESCE(l.applied_seq,0)",
    )
    .bind(USER)
    .bind(doc_id)
    .fetch_one(db)
    .await
    .unwrap();
    assert_eq!(dirty, 0);
}

#[tokio::test]
async fn gone_cloud_account_unlinks_and_keeps_local_data() {
    let db = database().await;
    create_user(&db, USER, "alice").await;
    let key = [13u8; 32];
    let hub = Arc::new(Mutex::new(FakeHub::new()));
    let url = start_hub(hub.clone()).await;
    insert_link(&db, &url, &key).await;
    insert_local_recipe(
        &db,
        "33333333-3333-4333-8333-333333333333",
        "Keep me",
        "2026-02-01T10:00:00+00:00",
        None,
    )
    .await;
    hub.lock().gone = true;
    let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));

    cloud_sync::run_now(state.clone(), USER.into())
        .await
        .unwrap();

    let links: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM cloud_links")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(links, 0);
    let docs: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM cloud_link_docs")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(docs, 0);
    let recipes: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM recipes")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(recipes, 1);
    let notice: String = sqlx::query_scalar(
        "SELECT value FROM app_settings WHERE user_id = ? AND key = 'cloud_sync_notice'",
    )
    .bind(USER)
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(
        notice,
        "Your cloud account was deleted. Recipes on this device are kept."
    );
}

// ---------------------------------------------------------------------------
// Delete control
// ---------------------------------------------------------------------------

async fn seed_wipe_targets(db: &SqlitePool) {
    insert_local_recipe(
        db,
        "44444444-4444-4444-8444-444444444444",
        "Wipe me",
        "2026-02-01T10:00:00+00:00",
        Some(b"\xff\xd8\xff\xe0photo"),
    )
    .await;
    let recipe_id = "44444444-4444-4444-8444-444444444444";
    sqlx::query(
        "INSERT INTO recipe_versions(id,recipe_id,version,label,snapshot,created_at)
         VALUES('v1',? ,1,'v','{}','2026-01-01T00:00:00+00:00')",
    )
    .bind(recipe_id)
    .execute(db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_notes(id,user_id,recipe_id,body,created_at,updated_at)
         VALUES('n1',?,?,'Note','2026-01-01T00:00:00+00:00','2026-01-01T00:00:00+00:00')",
    )
    .bind(USER)
    .bind(recipe_id)
    .execute(db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_chat_messages(id,user_id,recipe_id,role,content,status,created_at)
         VALUES('c1',?,?,'user','Hi','done','2026-01-01T00:00:00+00:00')",
    )
    .bind(USER)
    .bind(recipe_id)
    .execute(db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO ai_drafts(id,recipe_json,sources_json,created_at,expires_at,user_id)
         VALUES('d1','{}','[]',? ,?,?)",
    )
    .bind(crate::stamp())
    .bind(crate::stamp())
    .bind(USER)
    .execute(db)
    .await
    .unwrap();
    sqlx::query("INSERT INTO draft_thumbnails(draft_id,idx,seconds,jpeg) VALUES('d1',0,1,x'ffd8')")
        .execute(db)
        .await
        .unwrap();
    sqlx::query(
        "INSERT INTO app_settings(user_id,key,value,updated_at) VALUES(?,'recipe_chat','on',?)",
    )
    .bind(USER)
    .bind(crate::stamp())
    .execute(db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO pi_credentials(user_id,provider,credential_json,updated_at)
         VALUES(?,'openai-codex','{}',?)",
    )
    .bind(USER)
    .bind(crate::stamp())
    .execute(db)
    .await
    .unwrap();
}

async fn local_counts(db: &SqlitePool) -> (i64, i64, i64, i64, i64, i64) {
    let recipes: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM recipes WHERE user_id = ?")
        .bind(USER)
        .fetch_one(db)
        .await
        .unwrap();
    let versions: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM recipe_versions")
        .fetch_one(db)
        .await
        .unwrap();
    let notes: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM recipe_notes WHERE user_id = ?")
        .bind(USER)
        .fetch_one(db)
        .await
        .unwrap();
    let chat: i64 =
        sqlx::query_scalar("SELECT COUNT(*) FROM recipe_chat_messages WHERE user_id = ?")
            .bind(USER)
            .fetch_one(db)
            .await
            .unwrap();
    let drafts: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM ai_drafts WHERE user_id = ?")
        .bind(USER)
        .fetch_one(db)
        .await
        .unwrap();
    let sync_docs: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM sync_docs WHERE user_id = ?")
        .bind(USER)
        .fetch_one(db)
        .await
        .unwrap();
    (recipes, versions, notes, chat, drafts, sync_docs)
}

#[tokio::test]
async fn delete_control_panel_has_three_stops_and_bad_scope_is_400() {
    let db = database().await;
    create_user(&db, USER, "alice").await;
    let key = [17u8; 32];
    let hub = Arc::new(Mutex::new(FakeHub::new()));
    let url = start_hub(hub.clone()).await;
    insert_link(&db, &url, &key).await;
    let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));

    let page = cloud_sync::delete_settings_page(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
    )
    .await
    .unwrap()
    .0;
    assert!(page.contains("id=\"cloud\""), "{page}");
    let cloud_at = page
        .find("value=\"cloud\" id=\"cloud-scope-cloud\" checked")
        .unwrap();
    let local_at = page
        .find("value=\"local\" id=\"cloud-scope-local\"")
        .unwrap();
    let all_at = page.find("value=\"all\" id=\"cloud-scope-all\"").unwrap();
    assert!(cloud_at < local_at && local_at < all_at, "slider order");
    assert!(page.contains("Unlink and delete cloud"), "{page}");
    assert!(page.contains("Wipe this device only"), "{page}");
    assert!(page.contains("Wipe this device and cloud"), "{page}");
    assert!(
        page.contains(
            "Recipes on this device are kept. The cloud copy is deleted for all your devices."
        ),
        "{page}"
    );
    assert!(page.contains(">Confirm</button>"), "{page}");
    assert!(
        page.contains("href=\"/settings#cloud\">Cancel</a>"),
        "{page}"
    );

    let error = cloud_sync::delete_settings(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::DeleteForm {
            scope: "bogus".into(),
        }),
    )
    .await
    .unwrap_err();
    assert_eq!(error.into_response().status(), StatusCode::BAD_REQUEST);
    let links: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM cloud_links")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(links, 1);
}

#[tokio::test]
async fn delete_stop_one_deletes_cloud_and_keeps_local() {
    let db = database().await;
    create_user(&db, USER, "alice").await;
    let key = [19u8; 32];
    let hub = Arc::new(Mutex::new(FakeHub::new()));
    let url = start_hub(hub.clone()).await;
    insert_link(&db, &url, &key).await;
    seed_wipe_targets(&db).await;
    let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));

    let response = cloud_sync::delete_settings(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::DeleteForm {
            scope: "cloud".into(),
        }),
    )
    .await
    .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(response.headers()[header::LOCATION], "/settings#cloud");
    assert!(
        response.headers()[header::SET_COOKIE]
            .to_str()
            .unwrap()
            .starts_with("recipe_flash=deleted_cloud;")
    );
    assert_eq!(hub.lock().delete_account_calls, 1);
    let links: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM cloud_links")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(links, 0);
    let (recipes, versions, notes, chat, drafts, _) = local_counts(&db).await;
    assert!(recipes > 0 && versions > 0 && notes > 0 && chat > 0 && drafts > 0);
}

#[tokio::test]
async fn delete_stop_two_guard_refuses_to_strand_the_cloud_copy() {
    let db = database().await;
    create_user(&db, USER, "alice").await;
    let key = [23u8; 32];
    let hub = Arc::new(Mutex::new(FakeHub::new()));
    let url = start_hub(hub.clone()).await;
    {
        let mut h = hub.lock();
        h.devices = 1;
        h.has_passphrase = false;
    }
    insert_link(&db, &url, &key).await;
    sqlx::query("UPDATE cloud_links SET devices = 1, has_passphrase = 0 WHERE user_id = ?")
        .bind(USER)
        .execute(&db)
        .await
        .unwrap();
    seed_wipe_targets(&db).await;
    let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));

    let page = cloud_sync::delete_settings_page(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
    )
    .await
    .unwrap()
    .0;
    assert!(page.contains("id=\"cloud-scope-local\" disabled"), "{page}");
    assert!(page.contains(cloud_sync::GUARD_MESSAGE), "{page}");
    assert!(page.contains("Set a sync passphrase"), "{page}");

    let response = cloud_sync::delete_settings(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::DeleteForm {
            scope: "local".into(),
        }),
    )
    .await
    .unwrap();
    let body = super::body_text(response).await;
    assert!(body.contains(cloud_sync::GUARD_MESSAGE), "{body}");
    let links: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM cloud_links")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(links, 1);
    let (recipes, _, _, _, _, _) = local_counts(&db).await;
    assert_eq!(recipes, 1);
    assert_eq!(hub.lock().delete_device_calls, 0);
    assert_eq!(hub.lock().delete_account_calls, 0);
}

#[tokio::test]
async fn delete_stop_two_and_three_wipe_local_after_unlinking() {
    for scope in ["local", "all"] {
        let db = database().await;
        create_user(&db, USER, "alice").await;
        let key = [29u8; 32];
        let hub = Arc::new(Mutex::new(FakeHub::new()));
        let url = start_hub(hub.clone()).await;
        {
            let mut h = hub.lock();
            h.devices = 2;
            h.has_passphrase = false;
        }
        insert_link(&db, &url, &key).await;
        sqlx::query("UPDATE cloud_links SET devices = 2, has_passphrase = 0 WHERE user_id = ?")
            .bind(USER)
            .execute(&db)
            .await
            .unwrap();
        seed_wipe_targets(&db).await;
        let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));

        let response = cloud_sync::delete_settings(
            State(state.clone()),
            user(USER),
            host_headers(),
            Flash::default(),
            axum::Form(cloud_sync::DeleteForm {
                scope: scope.into(),
            }),
        )
        .await
        .unwrap();
        assert_eq!(response.status(), StatusCode::SEE_OTHER, "{scope}");
        let expected_flash = if scope == "local" {
            "recipe_flash=deleted_local;"
        } else {
            "recipe_flash=deleted_all;"
        };
        assert!(
            response.headers()[header::SET_COOKIE]
                .to_str()
                .unwrap()
                .starts_with(expected_flash),
            "{scope}"
        );
        let (delete_device_calls, delete_account_calls) = {
            let h = hub.lock();
            (h.delete_device_calls, h.delete_account_calls)
        };
        if scope == "local" {
            assert_eq!(delete_device_calls, 1);
            assert_eq!(delete_account_calls, 0);
        } else {
            assert_eq!(delete_account_calls, 1);
        }
        let links: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM cloud_links")
            .fetch_one(&db)
            .await
            .unwrap();
        assert_eq!(links, 0, "{scope}");
        let docs: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM cloud_link_docs")
            .fetch_one(&db)
            .await
            .unwrap();
        assert_eq!(docs, 0, "{scope}");
        let (recipes, versions, notes, chat, drafts, sync_docs) = local_counts(&db).await;
        assert_eq!(
            (recipes, versions, notes, chat, drafts, sync_docs),
            (0, 0, 0, 0, 0, 0),
            "{scope}"
        );
        let settings_kept: String = sqlx::query_scalar(
            "SELECT value FROM app_settings WHERE user_id = ? AND key = 'recipe_chat'",
        )
        .bind(USER)
        .fetch_one(&db)
        .await
        .unwrap();
        assert_eq!(settings_kept, "on", "{scope}: settings kept");
        let credentials: i64 =
            sqlx::query_scalar("SELECT COUNT(*) FROM pi_credentials WHERE user_id = ?")
                .bind(USER)
                .fetch_one(&db)
                .await
                .unwrap();
        assert_eq!(credentials, 1, "{scope}: AI logins kept");
    }
}

#[tokio::test]
async fn delete_cloud_failure_changes_nothing_locally() {
    let db = database().await;
    create_user(&db, USER, "alice").await;
    let key = [31u8; 32];
    let hub = Arc::new(Mutex::new(FakeHub::new()));
    let url = start_hub(hub.clone()).await;
    hub.lock().fail_delete_account = true;
    insert_link(&db, &url, &key).await;
    seed_wipe_targets(&db).await;
    let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));

    let response = cloud_sync::delete_settings(
        State(state.clone()),
        user(USER),
        host_headers(),
        Flash::default(),
        axum::Form(cloud_sync::DeleteForm {
            scope: "all".into(),
        }),
    )
    .await
    .unwrap();
    let body = super::body_text(response).await;
    assert!(body.contains("Nothing was deleted."), "{body}");
    let links: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM cloud_links")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(links, 1);
    let (recipes, _, _, _, _, _) = local_counts(&db).await;
    assert_eq!(recipes, 1);
}

#[tokio::test]
async fn sync_now_and_unlink_settings_work() {
    let db = database().await;
    create_user(&db, USER, "alice").await;
    let key = [37u8; 32];
    let hub = Arc::new(Mutex::new(FakeHub::new()));
    let url = start_hub(hub.clone()).await;
    insert_link(&db, &url, &key).await;
    insert_local_recipe(
        &db,
        "55555555-5555-4555-8555-555555555555",
        "Sync me",
        "2026-02-01T10:00:00+00:00",
        None,
    )
    .await;
    let state = test_state_with_cloud(db.clone(), crate::mail::Mail::default(), Some(url));

    let response = cloud_sync::sync_now_settings(State(state.clone()), user(USER))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(response.headers()[header::LOCATION], "/settings#cloud");
    assert_eq!(hub.lock().docs.len(), 1);

    let response = cloud_sync::unlink_settings(State(state.clone()), user(USER))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(response.headers()[header::LOCATION], "/settings#cloud");
    let links: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM cloud_links")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(links, 0);
    let recipes: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM recipes")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(recipes, 1, "unlink keeps local data");
    assert_eq!(hub.lock().delete_device_calls, 1);
}
