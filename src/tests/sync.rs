//! Self-hosted sync hub: triggers, changes/push protocol, blobs, pairing,
//! login limits, device revocation, pruning, Settings Devices block, and
//! account deletion.

use super::{body_text, user};
use crate::auth::{self, Limit};
use crate::htmx::Flash;
use crate::recipes::begin_write;
use crate::sync;
use crate::{AuthUser, RecipeSnapshot, ResetPasswordForm, SnapshotIngredient, SnapshotStep, stamp};
use axum::{
    body::Body,
    extract::{ConnectInfo, Path, State},
    http::{HeaderMap, Method, Request, StatusCode, header},
    response::Response,
};
use chrono::{Duration, Utc};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use sqlx::SqlitePool;
use std::collections::HashSet;
use std::net::SocketAddr;
use tower::ServiceExt;
use uuid::Uuid;

use super::memory_db as database;
use super::test_state as state;

const USER: &str = "u1";
const OTHER: &str = "u2";

async fn create_user_row(db: &SqlitePool, id: &str, username: &str, password: Option<&str>) {
    let hash = match password {
        Some(password) => auth::hash_password(password).unwrap(),
        None => String::new(),
    };
    sqlx::query("INSERT INTO users(id,username,password_hash,created_at) VALUES(?,?,?,?)")
        .bind(id)
        .bind(username)
        .bind(hash)
        .bind(stamp())
        .execute(db)
        .await
        .unwrap();
}

async fn device_token(db: &SqlitePool, user_id: &str, name: &str) -> String {
    let token = auth::new_token();
    sqlx::query(
        "INSERT INTO sync_devices(id,user_id,token_hash,name,created_at,last_seen_at)
         VALUES(?,?,?,?,?,?)",
    )
    .bind(Uuid::new_v4().to_string())
    .bind(user_id)
    .bind(auth::token_hash(&token))
    .bind(name)
    .bind(stamp())
    .bind(stamp())
    .execute(db)
    .await
    .unwrap();
    token
}

fn request(method: Method, path: &str, token: Option<&str>, body: Option<&Value>) -> Request<Body> {
    let mut builder = Request::builder().method(method).uri(path);
    if let Some(token) = token {
        builder = builder.header(header::AUTHORIZATION, format!("Bearer {token}"));
    }
    match body {
        Some(body) => builder
            .header(header::CONTENT_TYPE, "application/json")
            .body(Body::from(body.to_string()))
            .unwrap(),
        None => builder.body(Body::empty()).unwrap(),
    }
}

fn post_json(path: &str, token: Option<&str>, body: &Value) -> Request<Body> {
    request(Method::POST, path, token, Some(body))
}

async fn send(app: &axum::Router, request: Request<Body>) -> Response {
    app.clone().oneshot(request).await.unwrap()
}

async fn response_json(response: Response) -> Value {
    serde_json::from_str(&body_text(response).await).unwrap()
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

fn doc(id: &str, kind: &str, base_rev: i64, body: Value) -> Value {
    json!({
        "id": id,
        "kind": kind,
        "baseRev": base_rev,
        "deleted": false,
        "blobs": [],
        "body": body
    })
}

async fn sync_doc(db: &SqlitePool, id: &str) -> Option<(String, i64, bool)> {
    sqlx::query_as("SELECT kind, seq, deleted FROM sync_docs WHERE doc_id = ?")
        .bind(id)
        .fetch_optional(db)
        .await
        .unwrap()
        .map(|(kind, seq, deleted): (String, i64, i64)| (kind, seq, deleted != 0))
}

// ---------------------------------------------------------------------------
// Triggers
// ---------------------------------------------------------------------------

#[tokio::test]
async fn triggers_track_recipes_children_and_cascade_tombstones() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    let now = "2026-01-01T00:00:00+00:00";
    sqlx::query(
        "INSERT INTO recipes(id,title,created_at,updated_at,user_id)
         VALUES('r1','Soup',?1,?1,?2)",
    )
    .bind(now)
    .bind(USER)
    .execute(&db)
    .await
    .unwrap();
    let (kind, recipe_seq, deleted) = sync_doc(&db, "r1").await.unwrap();
    assert_eq!((kind.as_str(), deleted), ("recipe", false));

    // Updating filing without touching updated_at still bumps the counter.
    sqlx::query("UPDATE recipes SET folder='soups' WHERE id='r1'")
        .execute(&db)
        .await
        .unwrap();
    let (_, bumped, _) = sync_doc(&db, "r1").await.unwrap();
    assert!(bumped > recipe_seq);

    // Block, step-ingredient, and source changes bump the recipe document.
    sqlx::query(
        "INSERT INTO recipe_blocks(id,recipe_id,section,position,text)
         VALUES('i1','r1','ingredient',0,'salt')",
    )
    .execute(&db)
    .await
    .unwrap();
    let (_, after_block, _) = sync_doc(&db, "r1").await.unwrap();
    assert!(after_block > bumped);
    sqlx::query(
        "INSERT INTO recipe_blocks(id,recipe_id,section,position,text)
         VALUES('s1','r1','step',0,'stir')",
    )
    .execute(&db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_step_ingredients(id,step_id,position,text)
         VALUES('u1','s1',0,'salt')",
    )
    .execute(&db)
    .await
    .unwrap();
    let (_, after_step, _) = sync_doc(&db, "r1").await.unwrap();
    assert!(after_step > after_block);
    sqlx::query(
        "INSERT INTO recipe_sources(id,recipe_id,position,title,url)
         VALUES('src1','r1',0,'Web','https://example.com')",
    )
    .execute(&db)
    .await
    .unwrap();
    let (_, after_source, _) = sync_doc(&db, "r1").await.unwrap();
    assert!(after_source > after_step);
    assert!(sync_doc(&db, "i1").await.is_none());

    // Version, note, and settled chat each get their own documents.
    sqlx::query(
        "INSERT INTO recipe_versions(id,recipe_id,version,label,snapshot,created_at)
         VALUES('v1','r1',1,'Original','{}',?1)",
    )
    .bind(now)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_notes(id,user_id,recipe_id,body,created_at,updated_at)
         VALUES('n1',?1,'r1','Good',?2,?2)",
    )
    .bind(USER)
    .bind(now)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_chat_messages(id,user_id,recipe_id,role,content,status,created_at)
         VALUES('c1',?1,'r1','user','Question?','done',?2)",
    )
    .bind(USER)
    .bind(now)
    .execute(&db)
    .await
    .unwrap();
    assert_eq!(sync_doc(&db, "v1").await.unwrap().0, "version");
    assert_eq!(sync_doc(&db, "n1").await.unwrap().0, "note");
    assert_eq!(sync_doc(&db, "c1").await.unwrap().0, "chat");

    // Pending answers and drafting changes are skipped until they settle.
    sqlx::query(
        "INSERT INTO recipe_chat_messages(id,user_id,recipe_id,role,status,created_at)
         VALUES('pending1',?1,'r1','assistant','pending',?2)",
    )
    .bind(USER)
    .bind(now)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_chat_messages(id,user_id,recipe_id,role,change_state,created_at)
         VALUES('draft1',?1,'r1','change','drafting',?2)",
    )
    .bind(USER)
    .bind(now)
    .execute(&db)
    .await
    .unwrap();
    assert!(sync_doc(&db, "pending1").await.is_none());
    assert!(sync_doc(&db, "draft1").await.is_none());
    sqlx::query(
        "UPDATE recipe_chat_messages SET status='done', content='Answer' WHERE id='pending1'",
    )
    .execute(&db)
    .await
    .unwrap();
    sqlx::query("UPDATE recipe_chat_messages SET change_state='ready' WHERE id='draft1'")
        .execute(&db)
        .await
        .unwrap();
    assert_eq!(sync_doc(&db, "pending1").await.unwrap().0, "chat");
    assert_eq!(sync_doc(&db, "draft1").await.unwrap().0, "chat");

    // Deleting a note leaves a tombstone; deleting the recipe cascades
    // tombstones for it and the recipe's versions, notes, and chat.
    sqlx::query("DELETE FROM recipe_notes WHERE id='n1'")
        .execute(&db)
        .await
        .unwrap();
    assert!(sync_doc(&db, "n1").await.unwrap().2);

    sqlx::query(
        "INSERT INTO recipe_notes(id,user_id,recipe_id,body,created_at,updated_at)
         VALUES('n2',?1,'r1','Keep',?2,?2)",
    )
    .bind(USER)
    .bind(now)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query("DELETE FROM recipes WHERE id='r1'")
        .execute(&db)
        .await
        .unwrap();
    for id in ["r1", "v1", "c1", "n2", "pending1", "draft1"] {
        let (_, _, deleted) = sync_doc(&db, id).await.unwrap();
        assert!(deleted, "{id} should have a tombstone");
    }
    assert!(sync_doc(&db, "n1").await.unwrap().2);
}

// ---------------------------------------------------------------------------
// Changes, push, blobs, and round trip
// ---------------------------------------------------------------------------

#[tokio::test]
async fn changes_pages_documents_in_revision_order() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    let token = device_token(&db, USER, "Phone").await;
    let app = crate::routes(state(db.clone()));
    for (index, title) in ["One", "Two", "Three"].iter().enumerate() {
        let id = Uuid::new_v4().to_string();
        let updated = format!("2026-01-0{}T00:00:00+00:00", index + 1);
        let response = send(
            &app,
            post_json(
                "/v1/push",
                Some(&token),
                &json!({ "docs": [doc(&id, "recipe", 0, recipe_body(title, &updated))] }),
            ),
        )
        .await;
        assert_eq!(response.status(), StatusCode::OK);
    }
    let first = response_json(
        send(
            &app,
            request(
                Method::GET,
                "/v1/changes?since=0&limit=2",
                Some(&token),
                None,
            ),
        )
        .await,
    )
    .await;
    let docs = first["docs"].as_array().unwrap();
    assert_eq!(docs.len(), 2);
    assert_eq!(first["more"], true);
    assert_eq!(first["reset"], false);
    let first_next = first["next"].as_i64().unwrap();
    assert!(first_next > 0);
    assert!(docs[0]["rev"].as_i64().unwrap() < docs[1]["rev"].as_i64().unwrap());
    assert_eq!(docs[0]["kind"], "recipe");
    assert!(docs[0].get("baseRev").is_none());

    let second = response_json(
        send(
            &app,
            request(
                Method::GET,
                &format!("/v1/changes?since={first_next}&limit=2"),
                Some(&token),
                None,
            ),
        )
        .await,
    )
    .await;
    let docs = second["docs"].as_array().unwrap();
    assert_eq!(docs.len(), 1);
    assert_eq!(second["more"], false);
    assert_eq!(docs[0]["body"]["title"], "Three");
    let last_next = second["next"].as_i64().unwrap();
    assert_eq!(last_next, docs[0]["rev"].as_i64().unwrap());

    let empty = response_json(
        send(
            &app,
            request(
                Method::GET,
                &format!("/v1/changes?since={last_next}"),
                Some(&token),
                None,
            ),
        )
        .await,
    )
    .await;
    assert_eq!(empty["docs"].as_array().unwrap().len(), 0);
    assert_eq!(empty["next"].as_i64().unwrap(), last_next);
    assert_eq!(empty["more"], false);

    // No token is a JSON 401, and /v1/live is SSE.
    let unauthorized = send(
        &app,
        request(Method::GET, "/v1/changes?since=0", None, None),
    )
    .await;
    assert_eq!(unauthorized.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(response_json(unauthorized).await["code"], "unauthorized");
    let live = send(&app, request(Method::GET, "/v1/live", Some(&token), None)).await;
    assert_eq!(live.status(), StatusCode::OK);
    assert!(
        live.headers()[header::CONTENT_TYPE]
            .to_str()
            .unwrap()
            .starts_with("text/event-stream")
    );
}

#[tokio::test]
async fn push_is_all_or_nothing_with_conflicts_and_missing_blobs() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    let token = device_token(&db, USER, "Phone").await;
    let app = crate::routes(state(db.clone()));
    let id1 = Uuid::new_v4().to_string();
    let id2 = Uuid::new_v4().to_string();

    // A malformed document is refused before anything is written.
    let bad = response_json(send(
        &app,
        post_json(
            "/v1/push",
            Some(&token),
            &json!({ "docs": [
                doc(&id1, "recipe", 0, recipe_body("Good", "2026-01-01T00:00:00+00:00")),
                doc(&id2, "recipe", 0, { let mut b = recipe_body("", "2026-01-01T00:00:00+00:00"); b["title"] = json!(""); b })
            ] }),
        ),
    )
    .await)
    .await;
    assert_eq!(bad["code"], "invalid_request");
    let count: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM recipes")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(count, 0);

    // First push creates the recipe with the body's updatedAt.
    let created = response_json(send(
        &app,
        post_json(
            "/v1/push",
            Some(&token),
            &json!({ "docs": [doc(&id1, "recipe", 0, recipe_body("Soup", "2026-01-02T00:00:00+00:00"))] }),
        ),
    )
    .await)
    .await;
    let rev1 = created["revs"][&id1].as_i64().unwrap();
    assert!(rev1 > 0);
    assert!(
        created["next"].as_i64().unwrap() >= rev1,
        "next is at least the new rev"
    );
    let updated_at: String = sqlx::query_scalar("SELECT updated_at FROM recipes WHERE id=?")
        .bind(&id1)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(updated_at, "2026-01-02T00:00:00+00:00");

    // Updating with the matching baseRev succeeds.
    let updated = response_json(send(
        &app,
        post_json(
            "/v1/push",
            Some(&token),
            &json!({ "docs": [doc(&id1, "recipe", rev1, recipe_body("Stew", "2026-01-03T00:00:00+00:00"))] }),
        ),
    )
    .await)
    .await;
    let rev2 = updated["revs"][&id1].as_i64().unwrap();
    assert!(rev2 > rev1);

    // A stale baseRev conflicts; the concurrent new doc is not written.
    let conflict = send(
        &app,
        post_json(
            "/v1/push",
            Some(&token),
            &json!({ "docs": [
                doc(&id1, "recipe", rev1, recipe_body("Old", "2026-01-04T00:00:00+00:00")),
                doc(&id2, "recipe", 0, recipe_body("New", "2026-01-04T00:00:00+00:00"))
            ] }),
        ),
    )
    .await;
    assert_eq!(conflict.status(), StatusCode::CONFLICT);
    let conflict = response_json(conflict).await;
    assert_eq!(conflict["code"], "conflict");
    let conflicts = conflict["conflicts"].as_array().unwrap();
    assert_eq!(conflicts.len(), 1);
    assert_eq!(conflicts[0]["id"], id1);
    assert_eq!(conflicts[0]["rev"].as_i64().unwrap(), rev2);
    assert_eq!(conflicts[0]["body"]["title"], "Stew");
    assert!(!conflicts[0].as_object().unwrap().contains_key("baseRev"));
    let title: String = sqlx::query_scalar("SELECT title FROM recipes WHERE id=?")
        .bind(&id1)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(title, "Stew");
    let other_count: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM recipes WHERE id=?")
        .bind(&id2)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(other_count, 0);

    // A missing blob refuses the whole batch with 422.
    let missing_id = "a".repeat(64);
    let mut with_photo = recipe_body("Photo", "2026-01-05T00:00:00+00:00");
    with_photo["photo"] = json!(missing_id);
    let missing = send(
        &app,
        post_json(
            "/v1/push",
            Some(&token),
            &json!({ "docs": [
                { "id": id2, "kind": "recipe", "baseRev": 0, "deleted": false, "blobs": [], "body": recipe_body("New", "2026-01-04T00:00:00+00:00") },
                { "id": id1, "kind": "recipe", "baseRev": rev2, "deleted": false, "blobs": [missing_id], "body": with_photo }
            ] }),
        ),
    )
    .await;
    assert_eq!(missing.status(), StatusCode::UNPROCESSABLE_ENTITY);
    let missing = response_json(missing).await;
    assert_eq!(missing["code"], "missing_blob");
    assert_eq!(missing["blobs"], json!([missing_id]));
    let other_count: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM recipes WHERE id=?")
        .bind(&id2)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(other_count, 0);
}

fn jpeg_bytes(tag: u8) -> Vec<u8> {
    vec![0xff, 0xd8, 0xff, 0xe0, 1, 2, 3, tag, 0xff, 0xd9]
}

fn blob_id(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}

async fn put_blob(app: &axum::Router, token: &str, bytes: &[u8]) -> String {
    let id = blob_id(bytes);
    let response = send(
        app,
        Request::builder()
            .method(Method::PUT)
            .uri(format!("/v1/blobs/{id}"))
            .header(header::AUTHORIZATION, format!("Bearer {token}"))
            .header(header::CONTENT_TYPE, "image/jpeg")
            .body(Body::from(bytes.to_vec()))
            .unwrap(),
    )
    .await;
    assert_eq!(response.status(), StatusCode::OK);
    id
}

#[tokio::test]
async fn blobs_round_trip_between_documented_tables_and_a_fresh_replica() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    create_user_row(&db, OTHER, "bob", None).await;
    let alice_token = device_token(&db, USER, "Alice phone").await;
    let bob_token = device_token(&db, OTHER, "Bob phone").await;
    let app = crate::routes(state(db.clone()));

    let dish = jpeg_bytes(1);
    let note_photo = jpeg_bytes(2);
    let dish_id = blob_id(&dish);
    let note_id = blob_id(&note_photo);
    let recipe_id = "11111111-1111-4111-8111-111111111111";
    let version_id = "22222222-2222-4222-8222-222222222222";
    let note_row_id = "33333333-3333-4333-8333-333333333333";
    let chat_id = "44444444-4444-4444-8444-444444444444";
    let ingredient_id = "55555555-5555-4555-8555-555555555555";
    let step_id = "66666666-6666-4666-8666-666666666666";
    let created = "2026-01-01T00:00:00+00:00";
    let updated = "2026-01-02T00:00:00+00:00";

    sqlx::query(
        "INSERT INTO recipes(id,title,plate_name,description,servings,serving_choices_json,
                             prep_minutes,cook_minutes,chart_json,folder,cuisine,user_id,created_at,
                             updated_at,thumbnail_jpeg)
         VALUES(?1,'Soup','', 'Eggs',2,'[1,2,4]',5,10,'{\"version\":1,\"steps\":[]}','','',?2,?3,?4,?5)",
    )
    .bind(recipe_id)
    .bind(USER)
    .bind(created)
    .bind(updated)
    .bind(&dish)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_blocks(id,recipe_id,section,position,text,quantity,unit,optional)
         VALUES(?1,?2,'ingredient',0,'eggs','2','',0)",
    )
    .bind(ingredient_id)
    .bind(recipe_id)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_blocks(id,recipe_id,section,position,text)
         VALUES(?1,?2,'step',0,'Cook the eggs.')",
    )
    .bind(step_id)
    .bind(recipe_id)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_step_ingredients(id,step_id,position,text)
         VALUES(?1,?2,0,'2 eggs')",
    )
    .bind(Uuid::new_v4().to_string())
    .bind(step_id)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_sources(id,recipe_id,position,title,url)
         VALUES(?1,?2,0,'Web','https://example.com/soup')",
    )
    .bind(Uuid::new_v4().to_string())
    .bind(recipe_id)
    .execute(&db)
    .await
    .unwrap();
    let snapshot = RecipeSnapshot {
        schema_version: 1,
        title: "Soup".into(),
        plate_name: Some(String::new()),
        description: "Eggs".into(),
        servings: Some(2),
        prep_minutes: Some(5),
        cook_minutes: Some(10),
        ingredients: vec![SnapshotIngredient {
            name: "eggs".into(),
            quantity: "2".into(),
            unit: String::new(),
            optional: false,
        }],
        steps: vec![SnapshotStep {
            text: "Cook the eggs.".into(),
            ingredients: vec!["2 eggs".into()],
        }],
    };
    sqlx::query(
        "INSERT INTO recipe_versions(id,recipe_id,version,label,snapshot,created_at)
         VALUES(?1,?2,1,'Original',?3,?4)",
    )
    .bind(version_id)
    .bind(recipe_id)
    .bind(serde_json::to_string(&snapshot).unwrap())
    .bind(created)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_chat_messages(id,user_id,recipe_id,role,content,status,
                                          change_label,change_state,proposal_json,proposal_base,
                                          sources_json,created_at)
         VALUES(?1,?2,?3,'assistant','Try this.','done','Spicy','ready',
                '{\"before\":{\"title\":\"Soup\"},\"after\":{\"title\":\"Spicy Soup\"}}',
                ?4,'[{\"title\":\"Web\",\"url\":\"https://example.com\"}]',?5)",
    )
    .bind(chat_id)
    .bind(USER)
    .bind(recipe_id)
    .bind(updated)
    .bind(created)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO recipe_notes(id,user_id,recipe_id,version,body,photo_jpeg,chat_message_id,created_at,updated_at)
         VALUES(?1,?2,?3,1,'',?4,?5,?6,?7)",
    )
    .bind(note_row_id)
    .bind(USER)
    .bind(recipe_id)
    .bind(&note_photo)
    .bind(chat_id)
    .bind(created)
    .bind(updated)
    .execute(&db)
    .await
    .unwrap();

    // Alice's pull has all four documents, each with the blob metadata.
    let pulled = response_json(
        send(
            &app,
            request(
                Method::GET,
                "/v1/changes?since=0&limit=500",
                Some(&alice_token),
                None,
            ),
        )
        .await,
    )
    .await;
    let docs = pulled["docs"].as_array().unwrap();
    assert_eq!(docs.len(), 4);
    let recipe_doc = docs.iter().find(|doc| doc["id"] == recipe_id).unwrap();
    assert_eq!(recipe_doc["body"]["photo"], dish_id);
    assert_eq!(recipe_doc["blobs"], json!([dish_id]));
    assert_eq!(recipe_doc["body"]["ingredients"][0]["id"], ingredient_id);
    assert_eq!(recipe_doc["body"]["steps"][0]["id"], step_id);
    assert_eq!(
        recipe_doc["body"]["chartJson"],
        "{\"version\":1,\"steps\":[]}"
    );
    let note_doc = docs.iter().find(|doc| doc["id"] == note_row_id).unwrap();
    assert_eq!(note_doc["body"]["photo"], note_id);
    assert_eq!(note_doc["body"]["chatMessageId"], chat_id);
    assert_eq!(note_doc["blobs"], json!([note_id]));
    let chat_doc = docs.iter().find(|doc| doc["id"] == chat_id).unwrap();
    assert!(chat_doc["body"].get("changeRequest").is_none());
    assert_eq!(chat_doc["body"]["proposal"]["after"]["title"], "Spicy Soup");
    let version_doc = docs.iter().find(|doc| doc["id"] == version_id).unwrap();
    assert_eq!(version_doc["body"]["number"], 1);
    assert_eq!(version_doc["body"]["snapshot"]["title"], "Soup");

    // Another account cannot read Alice's blob.
    let foreign = send(
        &app,
        request(
            Method::GET,
            &format!("/v1/blobs/{dish_id}"),
            Some(&bob_token),
            None,
        ),
    )
    .await;
    assert_eq!(foreign.status(), StatusCode::NOT_FOUND);

    // A fresh replica of the same account (a new database) pulls the same
    // documents and applies them after uploading their blobs.
    let target_db = database().await;
    create_user_row(&target_db, USER, "alice", None).await;
    let target_token = device_token(&target_db, USER, "New phone").await;
    let target_app = crate::routes(state(target_db.clone()));

    // Without the blob on the target hub, the push is refused.
    let mut first_recipe = recipe_doc.clone();
    first_recipe.as_object_mut().unwrap().remove("rev");
    first_recipe["baseRev"] = json!(0);
    let missing = send(
        &target_app,
        post_json(
            "/v1/push",
            Some(&target_token),
            &json!({ "docs": [first_recipe.clone()] }),
        ),
    )
    .await;
    assert_eq!(missing.status(), StatusCode::UNPROCESSABLE_ENTITY);
    assert_eq!(response_json(missing).await["blobs"], json!([dish_id]));

    // PUT checks the hash; GET/HEAD serve the stored bytes.
    let bad_put = send(
        &target_app,
        Request::builder()
            .method(Method::PUT)
            .uri(format!("/v1/blobs/{dish_id}"))
            .header(header::AUTHORIZATION, format!("Bearer {target_token}"))
            .body(Body::from(b"wrong".to_vec()))
            .unwrap(),
    )
    .await;
    assert_eq!(bad_put.status(), StatusCode::BAD_REQUEST);
    assert_eq!(put_blob(&target_app, &target_token, &dish).await, dish_id);
    assert_eq!(
        put_blob(&target_app, &target_token, &note_photo).await,
        note_id
    );
    let got = send(
        &target_app,
        request(
            Method::GET,
            &format!("/v1/blobs/{dish_id}"),
            Some(&target_token),
            None,
        ),
    )
    .await;
    assert_eq!(got.status(), StatusCode::OK);
    assert_eq!(got.headers()[header::CONTENT_TYPE], "image/jpeg");
    let bytes = axum::body::to_bytes(got.into_body(), usize::MAX)
        .await
        .unwrap();
    assert_eq!(bytes.as_ref(), dish.as_slice());
    let head = send(
        &target_app,
        request(
            Method::HEAD,
            &format!("/v1/blobs/{dish_id}"),
            Some(&target_token),
            None,
        ),
    )
    .await;
    assert_eq!(head.status(), StatusCode::OK);
    let head_bytes = axum::body::to_bytes(head.into_body(), usize::MAX)
        .await
        .unwrap();
    assert!(head_bytes.is_empty());

    // Push children before the recipe in the JSON batch to prove the hub
    // applies the recipe first.
    let mut batch = Vec::new();
    for id in [note_row_id, version_id, chat_id, recipe_id] {
        let mut doc = docs.iter().find(|doc| doc["id"] == id).unwrap().clone();
        doc.as_object_mut().unwrap().remove("rev");
        doc["baseRev"] = json!(0);
        batch.push(doc);
    }
    let pushed = response_json(
        send(
            &target_app,
            post_json("/v1/push", Some(&target_token), &json!({ "docs": batch })),
        )
        .await,
    )
    .await;
    assert!(pushed.get("revs").is_some(), "push failed: {pushed}");
    assert_eq!(pushed["revs"].as_object().unwrap().len(), 4);
    let uploads: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM sync_blobs WHERE user_id=?")
        .bind(USER)
        .fetch_one(&target_db)
        .await
        .unwrap();
    assert_eq!(uploads, 0, "applied uploads are consumed");
    let indexed: Vec<(String, String, String)> = sqlx::query_as(
        "SELECT blob_id,kind,doc_id FROM sync_photo_index WHERE user_id=? ORDER BY blob_id",
    )
    .bind(USER)
    .fetch_all(&target_db)
    .await
    .unwrap();
    assert_eq!(
        indexed,
        vec![
            (dish_id.clone(), "recipe".to_string(), recipe_id.to_string()),
            (note_id.clone(), "note".to_string(), note_row_id.to_string())
        ]
    );
    let indexed_get = send(
        &target_app,
        request(
            Method::GET,
            &format!("/v1/blobs/{dish_id}"),
            Some(&target_token),
            None,
        ),
    )
    .await;
    assert_eq!(indexed_get.status(), StatusCode::OK);
    let indexed_bytes = axum::body::to_bytes(indexed_get.into_body(), usize::MAX)
        .await
        .unwrap();
    assert_eq!(indexed_bytes.as_ref(), dish.as_slice());

    let target_recipe: (String, String, String, Vec<u8>) = sqlx::query_as(
        "SELECT title,updated_at,chart_json,thumbnail_jpeg FROM recipes WHERE id=? AND user_id=?",
    )
    .bind(recipe_id)
    .bind(USER)
    .fetch_one(&target_db)
    .await
    .unwrap();
    assert_eq!(target_recipe.0, "Soup");
    assert_eq!(target_recipe.1, updated);
    assert_eq!(target_recipe.2, "{\"version\":1,\"steps\":[]}");
    assert_eq!(target_recipe.3, dish);
    let blocks: Vec<(String, String)> = sqlx::query_as(
        "SELECT id,section FROM recipe_blocks WHERE recipe_id=? ORDER BY section,position",
    )
    .bind(recipe_id)
    .fetch_all(&target_db)
    .await
    .unwrap();
    assert_eq!(
        blocks,
        vec![
            (ingredient_id.to_string(), "ingredient".to_string()),
            (step_id.to_string(), "step".to_string())
        ]
    );
    let chat_proposal: String = sqlx::query_scalar(
        "SELECT proposal_json FROM recipe_chat_messages WHERE id=? AND user_id=?",
    )
    .bind(chat_id)
    .bind(USER)
    .fetch_one(&target_db)
    .await
    .unwrap();
    assert!(chat_proposal.contains("Spicy Soup"));
    let target_note: (String, Vec<u8>, Option<String>) = sqlx::query_as(
        "SELECT body,photo_jpeg,chat_message_id FROM recipe_notes WHERE id=? AND user_id=?",
    )
    .bind(note_row_id)
    .bind(USER)
    .fetch_one(&target_db)
    .await
    .unwrap();
    assert_eq!(target_note.0, "");
    assert_eq!(target_note.1, note_photo);
    assert_eq!(target_note.2.as_deref(), Some(chat_id));

    // The rebuilt documents match the source account's documents.
    let target_pulled = response_json(
        send(
            &target_app,
            request(
                Method::GET,
                "/v1/changes?since=0&limit=500",
                Some(&target_token),
                None,
            ),
        )
        .await,
    )
    .await;
    let target_docs = target_pulled["docs"].as_array().unwrap();
    for original in docs {
        let id = original["id"].as_str().unwrap();
        let rebuilt = target_docs.iter().find(|doc| doc["id"] == id).unwrap();
        assert_eq!(rebuilt["body"], original["body"], "{id}");
        assert_eq!(rebuilt["blobs"], original["blobs"], "{id}");
    }

    // Pushing the recipe tombstone removes it and cascades tombstones.
    let recipe_rev = pushed["revs"][recipe_id].as_i64().unwrap();
    let deleted = response_json(
        send(
            &target_app,
            post_json(
                "/v1/push",
                Some(&target_token),
                &json!({ "docs": [{
                    "id": recipe_id, "kind": "recipe", "baseRev": recipe_rev,
                    "deleted": true, "blobs": [], "body": null
                }] }),
            ),
        )
        .await,
    )
    .await;
    assert!(deleted["revs"][recipe_id].as_i64().unwrap() > recipe_rev);
    let remaining: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM recipes WHERE id=?")
        .bind(recipe_id)
        .fetch_one(&target_db)
        .await
        .unwrap();
    assert_eq!(remaining, 0);
    for id in [recipe_id, version_id, chat_id, note_row_id] {
        let count: i64 =
            sqlx::query_scalar("SELECT COUNT(*) FROM sync_docs WHERE doc_id=? AND deleted=1")
                .bind(id)
                .fetch_one(&target_db)
                .await
                .unwrap();
        assert_eq!(count, 1, "{id} tombstone");
    }
}

// ---------------------------------------------------------------------------
// Pairing, login, devices, settings
// ---------------------------------------------------------------------------

fn host_headers() -> HeaderMap {
    let mut headers = HeaderMap::new();
    headers.insert(header::HOST, "recipes.local:8080".parse().unwrap());
    headers
}

async fn settings_html(state: &std::sync::Arc<crate::AppState>, user_id: &str) -> String {
    crate::settings_view(
        state,
        &user(user_id),
        &Flash::default(),
        crate::groups::GroupExtras::default(),
        sync::DeviceExtras::default(),
        crate::cloud_sync::CloudExtras::default(),
        &host_headers(),
    )
    .await
    .unwrap()
    .0
}

fn extract_pair_code(html: &str) -> String {
    let marker = "<p class=\"pairing-code\"><code>";
    let start = html.find(marker).unwrap() + marker.len();
    let end = start + html[start..].find("</code>").unwrap();
    html[start..end].to_string()
}

async fn new_pair_code_html(
    state: &std::sync::Arc<crate::AppState>,
    user_id: &str,
) -> (String, String) {
    let html = sync::pair_settings(
        State(state.clone()),
        user(user_id),
        host_headers(),
        Flash::default(),
    )
    .await
    .unwrap()
    .0;
    let code = extract_pair_code(&html);
    (code, html)
}

fn wrong_code(live: &[&str]) -> String {
    for candidate in ["0000", "0001", "0002", "0003"] {
        if !live.contains(&candidate) {
            return candidate.into();
        }
    }
    unreachable!("the live codes cannot cover every candidate")
}

fn pair_request_from(code: &str, peer: Option<&str>) -> Request<Body> {
    let mut request = post_json(
        "/v1/pair",
        None,
        &json!({ "code": code, "deviceName": "Phone" }),
    );
    if let Some(peer) = peer {
        request
            .extensions_mut()
            .insert(ConnectInfo(peer.parse::<SocketAddr>().unwrap()));
    }
    request
}

#[tokio::test]
async fn pairing_code_is_single_use_and_settings_shows_qr_and_devices() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    let state = state(db.clone());
    let app = crate::routes(state.clone());

    let (code, html) = new_pair_code_html(&state, USER).await;
    assert!(html.contains("id=\"devices\""), "{html}");
    assert!(html.contains("class=\"pairing-qr\""), "{html}");
    assert!(html.contains("<path d=\"M"), "{html}");
    assert!(html.contains("class=\"pairing-address\""), "{html}");
    assert!(html.contains("recipes.local:8080"), "{html}");
    assert_eq!(code.len(), 4);
    assert!(
        code.bytes().all(|byte| byte.is_ascii_digit()),
        "pairing code should be 4 digits: {code}"
    );
    assert!(
        html.contains(&format!("rrhub:1:http://recipes.local:8080#{code}")),
        "QR payload in the SVG title"
    );

    let paired = response_json(send(&app, pair_request_from(&code, None)).await).await;
    let token = paired["token"].as_str().unwrap().to_string();
    assert_eq!(token.len(), 43);
    let (name, stored_hash): (String, String) =
        sqlx::query_as("SELECT name, token_hash FROM sync_devices WHERE user_id=?")
            .bind(USER)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(name, "Phone");
    assert_eq!(stored_hash, auth::token_hash(&token));
    assert_ne!(stored_hash, token);

    // Second use of the same code is refused.
    let again = send(&app, pair_request_from(&code, None)).await;
    assert_eq!(again.status(), StatusCode::UNAUTHORIZED);
    let body = response_json(again).await;
    assert_eq!(body["code"], "bad_code");

    // Expired codes are refused too.
    let expired_code = "0000";
    sqlx::query("INSERT INTO sync_pair_codes(code_hash,user_id,expires_at) VALUES(?,?,?)")
        .bind(auth::token_hash(expired_code))
        .bind(USER)
        .bind("2000-01-01T00:00:00+00:00")
        .execute(&db)
        .await
        .unwrap();
    let expired = send(&app, pair_request_from(expired_code, None)).await;
    assert_eq!(expired.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(response_json(expired).await["code"], "bad_code");

    // Settings lists the device with its last sync and exposes Remove.
    let settings = settings_html(&state, USER).await;
    assert!(settings.contains("Phone"), "{settings}");
    assert!(settings.contains("Last synced"), "{settings}");
    assert!(settings.contains("Remove Phone"), "{settings}");
    assert!(!settings.contains("class=\"pairing-qr\""), "{settings}");

    // The paired token works and account/devices report it as current.
    let account = response_json(
        send(
            &app,
            request(Method::GET, "/v1/account", Some(&token), None),
        )
        .await,
    )
    .await;
    assert_eq!(account["devices"], 1);
    assert_eq!(account["hasPassphrase"], true);
    assert_eq!(account["notice"], Value::Null);
    let devices = response_json(
        send(
            &app,
            request(Method::GET, "/v1/devices", Some(&token), None),
        )
        .await,
    )
    .await;
    assert_eq!(devices["devices"][0]["name"], "Phone");
    assert_eq!(devices["devices"][0]["current"], true);
    let device_id = devices["devices"][0]["id"].as_str().unwrap().to_string();

    let removed =
        sync::remove_device_settings(State(state.clone()), user(USER), Path(device_id.clone()))
            .await
            .unwrap();
    assert_eq!(removed.status(), StatusCode::SEE_OTHER);
    assert_eq!(removed.headers()[header::LOCATION], "/settings#devices");
    assert!(
        removed.headers()[header::SET_COOKIE]
            .to_str()
            .unwrap()
            .starts_with("recipe_flash=device_removed;")
    );
    let after = send(
        &app,
        request(Method::GET, "/v1/account", Some(&token), None),
    )
    .await;
    assert_eq!(after.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(response_json(after).await["code"], "unauthorized");
}

#[test]
fn pairing_codes_are_four_uniform_digits_and_regenerate_on_a_clash() {
    for _ in 0..500 {
        let code = sync::new_pair_code();
        assert_eq!(code.len(), 4);
        assert!(code.bytes().all(|byte| byte.is_ascii_digit()), "{code}");
    }
    let mut taken = HashSet::new();
    taken.insert(auth::token_hash("1234"));
    let mut candidates = ["1234", "0007", "1234", "9876"].into_iter();
    let chosen = sync::choose_pair_code(&taken, || candidates.next().unwrap().to_string());
    assert_eq!(chosen, "0007");
}

#[tokio::test]
async fn a_new_pairing_code_replaces_the_accounts_old_code() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    create_user_row(&db, OTHER, "bob", None).await;
    let state = state(db.clone());
    let app = crate::routes(state.clone());

    let (first, _) = new_pair_code_html(&state, USER).await;
    let (bob_code, _) = new_pair_code_html(&state, OTHER).await;
    assert_ne!(first, bob_code, "live codes across accounts must differ");
    let mut second = new_pair_code_html(&state, USER).await.0;
    while second == first {
        second = new_pair_code_html(&state, USER).await.0;
    }
    let rows: Vec<(String, String)> =
        sqlx::query_as("SELECT code_hash,user_id FROM sync_pair_codes ORDER BY user_id")
            .fetch_all(&db)
            .await
            .unwrap();
    assert_eq!(
        rows,
        vec![
            (auth::token_hash(&second), USER.to_string()),
            (auth::token_hash(&bob_code), OTHER.to_string()),
        ]
    );

    // The replaced code no longer works; the new one does.
    let old = send(&app, pair_request_from(&first, None)).await;
    assert_eq!(old.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(response_json(old).await["code"], "bad_code");
    let ok = send(&app, pair_request_from(&second, None)).await;
    assert_eq!(ok.status(), StatusCode::OK);
    assert!(response_json(ok).await["token"].is_string());
}

#[tokio::test]
async fn wrong_pairing_codes_are_limited_to_five_per_address_in_ten_minutes() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    let state = state(db.clone());
    let app = crate::routes(state.clone());
    let (code, _) = new_pair_code_html(&state, USER).await;
    let wrong = wrong_code(&[&code]);
    let peer = "198.51.100.7:40000";

    for _ in 0..Limit::PairAddress.allowance() {
        let response = send(&app, pair_request_from(&wrong, Some(peer))).await;
        assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
        assert_eq!(response_json(response).await["code"], "bad_code");
    }
    let limited = send(&app, pair_request_from(&wrong, Some(peer))).await;
    assert_eq!(limited.status(), StatusCode::TOO_MANY_REQUESTS);
    let body = response_json(limited).await;
    assert_eq!(body["code"], "rate_limited");
    assert!(body["message"].as_str().unwrap().contains("Try again in"));

    // Even the right code is blocked from that address until the window moves.
    let blocked_good = send(&app, pair_request_from(&code, Some(peer))).await;
    assert_eq!(blocked_good.status(), StatusCode::TOO_MANY_REQUESTS);

    // Another address is not limited, and the code is still live.
    let other_peer = "198.51.100.8:40000";
    let ok = send(&app, pair_request_from(&code, Some(other_peer))).await;
    assert_eq!(ok.status(), StatusCode::OK);
    assert!(response_json(ok).await["token"].is_string());
}

#[tokio::test]
async fn twenty_wrong_codes_server_wide_invalidate_every_live_code_and_show_the_notice() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    create_user_row(&db, OTHER, "bob", None).await;
    let state = state(db.clone());
    let app = crate::routes(state.clone());
    let (alice_code, _) = new_pair_code_html(&state, USER).await;
    let (bob_code, _) = new_pair_code_html(&state, OTHER).await;
    let wrong = wrong_code(&[&alice_code, &bob_code]);

    // Two addresses per address limit (5 each); four addresses reach the
    // server-wide limit of 20 without any one address hitting its own limit.
    let mut attempts = 0;
    for subnet in 1..=4 {
        let peer = format!("203.0.113.{subnet}:45000");
        for _ in 0..5 {
            let response = send(&app, pair_request_from(&wrong, Some(&peer))).await;
            assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
            assert_eq!(response_json(response).await["code"], "bad_code");
            attempts += 1;
        }
    }
    assert_eq!(attempts, Limit::PairGlobal.allowance());
    let live: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM sync_pair_codes")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(live, 0, "every live code is invalidated");
    let marked: Vec<String> =
        sqlx::query_scalar("SELECT user_id FROM sync_pair_invalidations ORDER BY user_id")
            .fetch_all(&db)
            .await
            .unwrap();
    assert_eq!(
        marked,
        vec![USER.to_string(), OTHER.to_string()],
        "both accounts are told their code was invalidated"
    );

    // Old codes are dead (401 bad_code), and Settings shows the notice.
    for old in [&alice_code, &bob_code] {
        let response = send(&app, pair_request_from(old, Some("203.0.113.9:45000"))).await;
        assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
        assert_eq!(response_json(response).await["code"], "bad_code");
    }
    let settings = settings_html(&state, USER).await;
    assert!(
        settings.contains("Too many wrong codes were tried. Make a new one."),
        "{settings}"
    );

    // Making a new code clears the notice for that account; the other still
    // shows it, and the new code works.
    let (fresh, fresh_html) = new_pair_code_html(&state, USER).await;
    assert!(!fresh_html.contains("Too many wrong codes were tried. Make a new one."));
    assert!(
        !settings_html(&state, USER)
            .await
            .contains("Too many wrong codes were tried. Make a new one.")
    );
    assert!(
        settings_html(&state, OTHER)
            .await
            .contains("Too many wrong codes were tried. Make a new one.")
    );
    let ok = send(&app, pair_request_from(&fresh, Some("203.0.113.10:45000"))).await;
    assert_eq!(ok.status(), StatusCode::OK);
    assert!(response_json(ok).await["token"].is_string());
}

#[tokio::test]
async fn login_uses_signin_rate_limits_and_issues_a_device_token() {
    let db = database().await;
    create_user_row(&db, USER, "alice", Some("password-1")).await;
    let state = state(db.clone());
    let app = crate::routes(state.clone());

    // A cross-origin JSON login is still accepted: /v1 is outside
    // same_origin_only.
    let mut login_request = post_json(
        "/v1/login",
        None,
        &json!({ "username": "alice", "password": "password-1", "deviceName": "Pixel" }),
    );
    login_request
        .headers_mut()
        .insert(header::ORIGIN, "http://evil.example".parse().unwrap());
    login_request
        .headers_mut()
        .insert("sec-fetch-site", "cross-site".parse().unwrap());
    let ok = send(&app, login_request).await;
    assert_eq!(ok.status(), StatusCode::OK);
    let token = response_json(ok).await["token"]
        .as_str()
        .unwrap()
        .to_string();
    assert_eq!(token.len(), 43);
    let devices = response_json(
        send(
            &app,
            request(Method::GET, "/v1/devices", Some(&token), None),
        )
        .await,
    )
    .await;
    assert_eq!(devices["devices"][0]["name"], "Pixel");
    assert_eq!(devices["devices"][0]["current"], true);

    let wrong = send(
        &app,
        post_json(
            "/v1/login",
            None,
            &json!({ "username": "alice", "password": "wrong", "deviceName": "X" }),
        ),
    )
    .await;
    assert_eq!(wrong.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(response_json(wrong).await["code"], "bad_credentials");
    let unknown = send(
        &app,
        post_json(
            "/v1/login",
            None,
            &json!({ "username": "nobody", "password": "x", "deviceName": "X" }),
        ),
    )
    .await;
    assert_eq!(unknown.status(), StatusCode::UNAUTHORIZED);

    // Ten failed attempts hit the per-username sign-in limit; the next is 429
    // before the password is checked.
    // Clear the two attempts above so the count starts cleanly.
    state.rate_limits.clear(&auth::username_key("alice"));
    for _ in 0..Limit::LoginUsername.allowance() {
        let response = send(
            &app,
            post_json(
                "/v1/login",
                None,
                &json!({ "username": "alice", "password": "wrong", "deviceName": "X" }),
            ),
        )
        .await;
        assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    }
    let limited = send(
        &app,
        post_json(
            "/v1/login",
            None,
            &json!({ "username": "alice", "password": "password-1", "deviceName": "X" }),
        ),
    )
    .await;
    assert_eq!(limited.status(), StatusCode::TOO_MANY_REQUESTS);
    let body = response_json(limited).await;
    assert_eq!(body["code"], "rate_limited");
    assert!(body["message"].as_str().unwrap().contains("Try again in"));
}

#[tokio::test]
async fn device_tokens_are_revoked_by_endpoints_password_change_and_logout_all() {
    let db = database().await;
    let state = state(db.clone());
    let app = crate::routes(state.clone());
    create_user_row(&db, USER, "alice", Some("old-secret")).await;
    create_user_row(&db, OTHER, "bob", None).await;

    // DELETE /v1/device revokes only the calling token.
    let first = device_token(&db, USER, "Phone 1").await;
    let second = device_token(&db, USER, "Phone 2").await;
    let bob = device_token(&db, OTHER, "Bob phone").await;
    let removed = send(
        &app,
        request(Method::DELETE, "/v1/device", Some(&first), None),
    )
    .await;
    assert_eq!(removed.status(), StatusCode::OK);
    assert_eq!(
        send(
            &app,
            request(Method::GET, "/v1/account", Some(&first), None)
        )
        .await
        .status(),
        StatusCode::UNAUTHORIZED
    );
    assert_eq!(
        send(
            &app,
            request(Method::GET, "/v1/account", Some(&second), None)
        )
        .await
        .status(),
        StatusCode::OK
    );

    // DELETE /v1/devices/{id} removes one device, scoped to the account.
    let devices = response_json(
        send(
            &app,
            request(Method::GET, "/v1/devices", Some(&second), None),
        )
        .await,
    )
    .await;
    let second_id = devices["devices"]
        .as_array()
        .unwrap()
        .iter()
        .find(|device| device["name"] == "Phone 2")
        .unwrap()["id"]
        .as_str()
        .unwrap()
        .to_string();
    let bob_devices =
        response_json(send(&app, request(Method::GET, "/v1/devices", Some(&bob), None)).await)
            .await;
    let bob_device_id = bob_devices["devices"][0]["id"].as_str().unwrap();
    // Alice cannot delete Bob's device.
    send(
        &app,
        request(
            Method::DELETE,
            &format!("/v1/devices/{bob_device_id}"),
            Some(&second),
            None,
        ),
    )
    .await;
    assert_eq!(
        send(&app, request(Method::GET, "/v1/account", Some(&bob), None))
            .await
            .status(),
        StatusCode::OK
    );
    let deleted = send(
        &app,
        request(
            Method::DELETE,
            &format!("/v1/devices/{second_id}"),
            Some(&second),
            None,
        ),
    )
    .await;
    assert_eq!(deleted.status(), StatusCode::OK);
    assert_eq!(
        send(
            &app,
            request(Method::GET, "/v1/account", Some(&second), None)
        )
        .await
        .status(),
        StatusCode::UNAUTHORIZED
    );

    // Changing the password revokes every linked device and pairing code.
    let third = device_token(&db, USER, "Phone 3").await;
    sqlx::query("INSERT INTO sync_pair_codes(code_hash,user_id,expires_at) VALUES(?,?,?)")
        .bind("pair-hash")
        .bind(USER)
        .bind((Utc::now() + Duration::minutes(10)).to_rfc3339())
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO sync_pair_invalidations(user_id,invalidated_at) VALUES(?,?)")
        .bind(USER)
        .bind(stamp())
        .execute(&db)
        .await
        .unwrap();
    let response = auth::reset_password(
        State(state.clone()),
        AuthUser { id: USER.into() },
        axum::extract::Form(ResetPasswordForm {
            current_password: "old-secret".into(),
            new_password: "new-secret".into(),
            confirm_password: "new-secret".into(),
        }),
    )
    .await
    .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    let devices: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM sync_devices WHERE user_id=?")
        .bind(USER)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(devices, 0);
    let pair_codes: i64 =
        sqlx::query_scalar("SELECT COUNT(*) FROM sync_pair_codes WHERE user_id=?")
            .bind(USER)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(pair_codes, 0);
    let invalidations: i64 =
        sqlx::query_scalar("SELECT COUNT(*) FROM sync_pair_invalidations WHERE user_id=?")
            .bind(USER)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(invalidations, 0);
    assert_eq!(
        send(
            &app,
            request(Method::GET, "/v1/account", Some(&third), None)
        )
        .await
        .status(),
        StatusCode::UNAUTHORIZED
    );

    // Sign out of all accounts revokes the device tokens of the accounts
    // whose browser sessions were ended.
    let fourth = device_token(&db, USER, "Phone 4").await;
    let session = auth::new_token();
    sqlx::query("INSERT INTO sessions(token_hash,user_id,created_at,expires_at) VALUES(?,?,?,?)")
        .bind(auth::token_hash(&session))
        .bind(USER)
        .bind(stamp())
        .bind((Utc::now() + Duration::days(1)).to_rfc3339())
        .execute(&db)
        .await
        .unwrap();
    let mut headers = HeaderMap::new();
    headers.insert(
        header::COOKIE,
        format!("recipe_session={session}").parse().unwrap(),
    );
    let response = auth::logout_all(State(state.clone()), headers)
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    let devices: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM sync_devices WHERE user_id=?")
        .bind(USER)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(devices, 0);
    assert_eq!(
        send(
            &app,
            request(Method::GET, "/v1/account", Some(&fourth), None)
        )
        .await
        .status(),
        StatusCode::UNAUTHORIZED
    );
    // Bob's device is untouched.
    assert_eq!(
        send(&app, request(Method::GET, "/v1/account", Some(&bob), None))
            .await
            .status(),
        StatusCode::OK
    );
}

// ---------------------------------------------------------------------------
// Pruning, reset, and account deletion
// ---------------------------------------------------------------------------

#[tokio::test]
async fn pruning_old_tombstones_sets_the_horizon_and_reset_flag() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    let token = device_token(&db, USER, "Phone").await;
    let app = crate::routes(state(db.clone()));
    let id = Uuid::new_v4().to_string();
    send(
        &app,
        post_json(
            "/v1/push",
            Some(&token),
            &json!({ "docs": [doc(&id, "recipe", 0, recipe_body("Soup", "2026-01-01T00:00:00+00:00"))] }),
        ),
    )
    .await;
    // Delete it through the API to get a real tombstone.
    let changes = response_json(
        send(
            &app,
            request(Method::GET, "/v1/changes?since=0", Some(&token), None),
        )
        .await,
    )
    .await;
    let rev = changes["docs"][0]["rev"].as_i64().unwrap();
    let deleted = response_json(
        send(
            &app,
            post_json(
                "/v1/push",
                Some(&token),
                &json!({ "docs": [{
                "id": id, "kind": "recipe", "baseRev": rev,
                "deleted": true, "blobs": [], "body": null
            }] }),
            ),
        )
        .await,
    )
    .await;
    let tombstone_seq = deleted["revs"][&id].as_i64().unwrap();
    sqlx::query("UPDATE sync_docs SET deleted_at='2020-01-01T00:00:00+00:00' WHERE doc_id=?")
        .bind(&id)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO sync_pair_codes(code_hash,user_id,expires_at) VALUES('old',?,?)")
        .bind(USER)
        .bind("2020-01-01T00:00:00+00:00")
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO sync_blobs(user_id,id,jpeg,created_at) VALUES(?,?,x'ffd8',?)")
        .bind(USER)
        .bind("old-upload")
        .bind("2020-01-01T00:00:00+00:00")
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO sync_blobs(user_id,id,jpeg,created_at) VALUES(?,?,x'ffd8',?)")
        .bind(USER)
        .bind("fresh-upload")
        .bind(stamp())
        .execute(&db)
        .await
        .unwrap();

    let removed = sync::prune(&db, &stamp()).await.unwrap();
    assert_eq!(removed, 1);
    assert!(sync_doc(&db, &id).await.is_none());
    let horizon: i64 = sqlx::query_scalar("SELECT seq FROM sync_tombstone_horizon WHERE user_id=?")
        .bind(USER)
        .fetch_optional(&db)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(horizon, tombstone_seq);
    let old_codes: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM sync_pair_codes WHERE user_id=?")
        .bind(USER)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(old_codes, 0);
    let uploads: Vec<String> = sqlx::query_scalar("SELECT id FROM sync_blobs WHERE user_id=?")
        .bind(USER)
        .fetch_all(&db)
        .await
        .unwrap();
    assert_eq!(uploads, vec!["fresh-upload".to_string()]);

    let reset = response_json(
        send(
            &app,
            request(Method::GET, "/v1/changes?since=0", Some(&token), None),
        )
        .await,
    )
    .await;
    assert_eq!(reset["reset"], true);
    let not_reset = response_json(
        send(
            &app,
            request(
                Method::GET,
                &format!("/v1/changes?since={horizon}"),
                Some(&token),
                None,
            ),
        )
        .await,
    )
    .await;
    assert_eq!(not_reset["reset"], false);
}

#[tokio::test]
async fn deleting_an_account_empties_all_sync_tables() {
    let db = database().await;
    let user_id = auth::create_user(&db, "alice", "password-1", "password-1")
        .await
        .unwrap();
    let token = device_token(&db, &user_id, "Phone").await;
    assert_eq!(token.len(), 43);
    sqlx::query("INSERT INTO sync_pair_codes(code_hash,user_id,expires_at) VALUES('h',?,?)")
        .bind(&user_id)
        .bind((Utc::now() + Duration::minutes(10)).to_rfc3339())
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO sync_blobs(user_id,id,jpeg,created_at) VALUES(?,?,x'ffd8',?)")
        .bind(&user_id)
        .bind("b".repeat(64))
        .bind(stamp())
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO sync_tombstone_horizon(user_id,seq) VALUES(?,7)")
        .bind(&user_id)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO sync_photo_index(user_id,blob_id,kind,doc_id) VALUES(?,?,'recipe',?)")
        .bind(&user_id)
        .bind("c".repeat(64))
        .bind("r-delete")
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO sync_pair_invalidations(user_id,invalidated_at) VALUES(?,?)")
        .bind(&user_id)
        .bind(stamp())
        .execute(&db)
        .await
        .unwrap();
    let mut tx = begin_write(&db).await.unwrap();
    sqlx::query(
        "INSERT INTO recipes(id,title,created_at,updated_at,user_id)
         VALUES('r-delete','Soup',?1,?1,?2)",
    )
    .bind(stamp())
    .bind(&user_id)
    .execute(&mut *tx)
    .await
    .unwrap();
    tx.commit().await.unwrap();
    assert!(sync_doc(&db, "r-delete").await.is_some());

    auth::delete_user(&db, &user_id).await.unwrap();
    for table in [
        "sync_docs",
        "sync_devices",
        "sync_pair_codes",
        "sync_pair_invalidations",
        "sync_blobs",
        "sync_photo_index",
        "sync_tombstone_horizon",
    ] {
        let count: i64 =
            sqlx::query_scalar(&format!("SELECT COUNT(*) FROM {table} WHERE user_id = ?"))
                .bind(&user_id)
                .fetch_one(&db)
                .await
                .unwrap();
        assert_eq!(count, 0, "{table} still holds rows after deletion");
    }
}

/// Pushing a recipe replaces its sources instead of colliding with the old
/// rows. Duplicate URLs in one document keep the first occurrence.
#[tokio::test]
async fn push_replaces_recipe_sources_and_keeps_first_duplicate() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    let token = device_token(&db, USER, "Phone").await;
    let app = crate::routes(state(db.clone()));
    let id = Uuid::new_v4().to_string();
    let a = "https://example.com/a";
    let b = "https://example.com/b";
    let body_with_sources = |title: &str, rev_updated: &str, sources: Value| {
        let mut body = recipe_body(title, rev_updated);
        body["sources"] = sources;
        body
    };
    let pushed = |body: Value, base_rev: i64| {
        post_json(
            "/v1/push",
            Some(&token),
            &json!({ "docs": [doc(&id, "recipe", base_rev, body)] }),
        )
    };
    let source_rows = || async {
        sqlx::query_as::<_, (String, String)>(
            "SELECT title,url FROM recipe_sources WHERE recipe_id=? ORDER BY position",
        )
        .bind(&id)
        .fetch_all(&db)
        .await
        .unwrap()
    };

    // Create with two sources.
    let created = send(
        &app,
        pushed(
            body_with_sources(
                "Soup",
                "2026-01-02T00:00:00+00:00",
                json!([{"title": "A", "url": a}, {"title": "B", "url": b}]),
            ),
            0,
        ),
    )
    .await;
    assert_eq!(created.status(), StatusCode::OK);
    let rev = response_json(created).await["revs"][&id].as_i64().unwrap();
    assert_eq!(
        source_rows().await,
        vec![("A".into(), a.into()), ("B".into(), b.into())]
    );

    // A change to the recipe while the two sources stay the same replaces
    // them (this used to fail on UNIQUE(recipe_id, url)).
    let changed = send(
        &app,
        pushed(
            body_with_sources(
                "Stew",
                "2026-01-03T00:00:00+00:00",
                json!([{"title": "A", "url": a}, {"title": "B", "url": b}]),
            ),
            rev,
        ),
    )
    .await;
    assert_eq!(changed.status(), StatusCode::OK);
    assert_eq!(
        source_rows().await,
        vec![("A".into(), a.into()), ("B".into(), b.into())]
    );
    let rev = response_json(changed).await["revs"][&id].as_i64().unwrap();

    // Change both source titles and URLs.
    let changed = send(
        &app,
        pushed(
            body_with_sources(
                "Stew",
                "2026-01-04T00:00:00+00:00",
                json!([
                    {"title": "A2", "url": "https://example.com/a2"},
                    {"title": "B2", "url": "https://example.com/b2"}
                ]),
            ),
            rev,
        ),
    )
    .await;
    assert_eq!(changed.status(), StatusCode::OK);
    assert_eq!(
        source_rows().await,
        vec![
            ("A2".into(), "https://example.com/a2".into()),
            ("B2".into(), "https://example.com/b2".into())
        ]
    );
    let rev = response_json(changed).await["revs"][&id].as_i64().unwrap();

    // Remove one source.
    let changed = send(
        &app,
        pushed(
            body_with_sources(
                "Stew",
                "2026-01-05T00:00:00+00:00",
                json!([{"title": "B2", "url": "https://example.com/b2"}]),
            ),
            rev,
        ),
    )
    .await;
    assert_eq!(changed.status(), StatusCode::OK);
    assert_eq!(
        source_rows().await,
        vec![("B2".into(), "https://example.com/b2".into())]
    );
    let rev = response_json(changed).await["revs"][&id].as_i64().unwrap();

    // Reorder and repeat the same source URL: keep the first occurrence.
    let repeated = body_with_sources(
        "Stew",
        "2026-01-06T00:00:00+00:00",
        json!([
            {"title": "B3", "url": "https://example.com/b2"},
            {"title": "A", "url": a},
            {"title": "B first", "url": "https://example.com/b2"}
        ]),
    );
    let changed = send(&app, pushed(repeated.clone(), rev)).await;
    assert_eq!(changed.status(), StatusCode::OK);
    assert_eq!(
        source_rows().await,
        vec![
            ("B3".into(), "https://example.com/b2".into()),
            ("A".into(), a.into())
        ]
    );
    let rev = response_json(changed).await["revs"][&id].as_i64().unwrap();

    // Pushing the same document again succeeds and keeps the same sources.
    let repeated_push = send(&app, pushed(repeated, rev)).await;
    assert_eq!(repeated_push.status(), StatusCode::OK);
    assert_eq!(
        source_rows().await,
        vec![
            ("B3".into(), "https://example.com/b2".into()),
            ("A".into(), a.into())
        ]
    );
}

#[tokio::test]
async fn sync_photo_blobs_must_be_real_images() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    let token = device_token(&db, USER, "Phone").await;
    let app = crate::routes(state(db.clone()));

    let mut accepted = 0i64;
    for (extension, optional) in [
        ("jpg", false),
        ("png", false),
        ("webp", false),
        ("gif", false),
        ("avif", true),
        ("heic", true),
    ] {
        let sample = match super::ffmpeg_image(extension) {
            Some(sample) => sample,
            None if optional => continue,
            None => panic!("ffmpeg could not make a {extension} sample"),
        };
        let id = put_blob(&app, &token, &sample).await;
        let stored: Vec<u8> =
            sqlx::query_scalar("SELECT jpeg FROM sync_blobs WHERE user_id=? AND id=?")
                .bind(USER)
                .bind(&id)
                .fetch_one(&db)
                .await
                .unwrap();
        assert_eq!(stored, sample, "{extension}");
        accepted += 1;
    }
    assert!(accepted >= 4);

    let secret = super::secret_image(&super::sample_png());
    let cases = super::malicious_images(&secret);
    for (name, bytes) in &cases {
        let id = blob_id(bytes);
        let response = send(
            &app,
            Request::builder()
                .method(Method::PUT)
                .uri(format!("/v1/blobs/{id}"))
                .header(header::AUTHORIZATION, format!("Bearer {token}"))
                .body(Body::from(bytes.clone()))
                .unwrap(),
        )
        .await;
        assert_eq!(response.status(), StatusCode::BAD_REQUEST, "{name}");
        let body = response_json(response).await;
        assert_eq!(body["code"], "invalid_request", "{name}");
        assert_eq!(body["message"], crate::recipes::PHOTO_REFUSED, "{name}");
    }
    let stored: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM sync_blobs WHERE user_id=?")
        .bind(USER)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(stored, accepted);

    // A blob written by the cloud client bypasses PUT, so push refuses it too.
    let (name, bad) = &cases[0];
    let bad_id = blob_id(bad);
    sqlx::query("INSERT INTO sync_blobs(user_id,id,jpeg,created_at) VALUES(?,?,?,?)")
        .bind(USER)
        .bind(&bad_id)
        .bind(bad)
        .bind(stamp())
        .execute(&db)
        .await
        .unwrap();
    let recipe_id = Uuid::new_v4().to_string();
    let mut body = recipe_body("Bad photo", "2026-01-02T00:00:00+00:00");
    body["photo"] = json!(bad_id);
    let refused = send(
        &app,
        post_json(
            "/v1/push",
            Some(&token),
            &json!({ "docs": [doc(&recipe_id, "recipe", 0, body)] }),
        ),
    )
    .await;
    assert_eq!(refused.status(), StatusCode::BAD_REQUEST, "{name}");
    let body = response_json(refused).await;
    assert_eq!(body["code"], "invalid_request", "{name}");
    assert_eq!(body["message"], crate::recipes::PHOTO_REFUSED, "{name}");
    let recipes: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM recipes WHERE id=?")
        .bind(&recipe_id)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(recipes, 0);
    let _ = std::fs::remove_file(secret);
}

#[tokio::test]
async fn sync_photos_with_trailing_bytes_or_no_end_marker_are_accepted() {
    let db = database().await;
    create_user_row(&db, USER, "alice", None).await;
    let token = device_token(&db, USER, "Phone").await;
    let app = crate::routes(state(db.clone()));
    for (name, bytes) in super::edge_images() {
        let blob_id = put_blob(&app, &token, &bytes).await;
        let recipe_id = Uuid::new_v4().to_string();
        let mut body = recipe_body(name, "2026-01-02T00:00:00+00:00");
        body["photo"] = json!(blob_id);
        let response = send(
            &app,
            post_json(
                "/v1/push",
                Some(&token),
                &json!({ "docs": [doc(&recipe_id, "recipe", 0, body)] }),
            ),
        )
        .await;
        assert_eq!(response.status(), StatusCode::OK, "{name}");
        let stored: Vec<u8> = sqlx::query_scalar("SELECT thumbnail_jpeg FROM recipes WHERE id=?")
            .bind(&recipe_id)
            .fetch_one(&db)
            .await
            .unwrap();
        assert_eq!(stored, bytes, "{name}");
    }
}
